package com.example.music

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import com.example.data.local.MovieDatabase
import com.example.data.local.MusicDownloadEntity
import com.example.data.model.MusicAudioQuality
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicDownloadState
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.MusicHttpClient
import com.example.data.network.YouTubeMusicClient
import com.example.ui.music.MusicArtworkUrls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class MusicBatchEnqueueResult(
    val enqueued: Int,
    val skippedExisting: Int,
    val unsupported: Int
)

data class ResolvedQualityPlan(
    val quality: MusicAudioQuality,
    val actualKbps: Int,
    val fellBack: Boolean,
    val message: String? = null
)

/**
 * Pure validation & quality-selection helpers exposed for JVM unit testing.
 * Rejects HTML/JSON error bodies, truncated downloads, and empty files so a
 * broken response is never recorded as a completed offline song.
 */
object MusicDownloadValidator {
    const val MIN_VALID_BYTES = 4096L
    const val MAX_AUTO_RETRIES = 3

    fun looksLikeErrorPayload(header: ByteArray, length: Int): Boolean {
        if (length <= 0) return true
        val prefix = String(header, 0, minOf(length, 96), Charsets.UTF_8).trimStart().lowercase()
        return prefix.startsWith("<!doctype") ||
            prefix.startsWith("<html") ||
            prefix.startsWith("<?xml") ||
            prefix.startsWith("{") ||
            prefix.startsWith("[") ||
            prefix.startsWith("error")
    }

    fun validateBasicIntegrity(
        actualBytes: Long,
        expectedBytes: Long,
        header: ByteArray,
        headerLength: Int
    ): String? {
        if (actualBytes < MIN_VALID_BYTES) {
            return "Downloaded file is too small ($actualBytes bytes)"
        }
        if (looksLikeErrorPayload(header, headerLength)) {
            return "Server returned an error page instead of audio"
        }
        if (expectedBytes > 0L && actualBytes != expectedBytes) {
            return "Download incomplete ($actualBytes of $expectedBytes bytes)"
        }
        return null
    }

    /**
     * Picks the exact requested tier if offered, otherwise the nearest genuine
     * available tier favoring the lower tier on a tie.
     */
    fun chooseNearestQuality(
        requested: MusicAudioQuality,
        availableBitrates: List<Int>,
        sourceLabel: String = "JioSaavn"
    ): ResolvedQualityPlan {
        val unique = availableBitrates.filter { it > 0 }.distinct().sorted()
        if (unique.isEmpty()) {
            return ResolvedQualityPlan(requested, requested.targetKbps, fellBack = false)
        }
        if (requested.targetKbps in unique) {
            return ResolvedQualityPlan(requested, requested.targetKbps, fellBack = false)
        }
        // Tier-aware nearest genuine quality: Low prefers the highest available tier at or
        // below the Low target (data saver); other tiers prefer the highest at/below the
        // request, falling back to the lowest available when everything is higher.
        // On an equidistant tie this still chooses the lower tier.
        val nearest = when {
            requested == MusicAudioQuality.LOW -> unique.lastOrNull { it <= requested.targetKbps } ?: unique.first()
            else -> unique.lastOrNull { it <= requested.targetKbps } ?: unique.first()
        }
        val nearestEnum = when {
            nearest >= 256 -> MusicAudioQuality.HIGH
            nearest >= 128 -> MusicAudioQuality.STANDARD
            else -> MusicAudioQuality.LOW
        }
        return ResolvedQualityPlan(
            quality = nearestEnum,
            actualKbps = nearest,
            fellBack = true,
            message = "${requested.shortLabel} unavailable. Downloading ${nearestEnum.shortLabel} · $sourceLabel."
        )
    }

    // Only retry a rejected temporary URL once, through a new stream resolution.
    fun canRefreshDownloadUrl(source: MusicSource, status: Int, attempt: Int): Boolean =
        source == MusicSource.YTMUSIC && attempt == 0 && (status == 403 || status == 410)

    fun isRetryableError(httpCode: Int?, errorMessage: String): Boolean {
        if (httpCode != null) {
            if (httpCode in setOf(401, 403, 404, 410, 451)) return false
            if (httpCode == 408 || httpCode == 429 || httpCode in 500..599 || httpCode == 416) return true
        }
        val lower = errorMessage.lowercase()
        if ("not enough storage" in lower || "no space" in lower) return false
        if ("does not permit offline" in lower || "unavailable for this source" in lower) return false
        return true
    }

    fun shouldResetPartOnError(errorMessage: String, httpCode: Int? = null): Boolean {
        if (httpCode == 416) return true
        val lower = errorMessage.lowercase()
        return "no readable samples" in lower ||
            "no playable audio" in lower ||
            "error page" in lower ||
            "too small" in lower ||
            "incomplete" in lower ||
            "unexpectedly short" in lower
    }
}

/** A 206 may contain only a prefix of the requested window. Validate it before appending. */
internal data class YouTubeDownloadRange(val endExclusive: Long, val totalBytes: Long) {
    companion object {
        private const val MAX_REQUEST_BYTES = MusicStreamWindow.YOUTUBE_BYTES
        private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        fun header(offset: Long, totalBytes: Long): String {
            val remaining = if (totalBytes > 0L) totalBytes - offset else MAX_REQUEST_BYTES
            require(offset >= 0L && remaining > 0L)
            val last = offset + MusicStreamWindow.requestSize(remaining) - 1
            return "bytes=$offset-$last"
        }

        fun parse(value: String?, offset: Long, knownSize: Long, bodyLength: Long): YouTubeDownloadRange? {
            val fields = contentRange.matchEntire(value?.trim() ?: return null)?.groupValues ?: return null
            val start = fields[1].toLongOrNull() ?: return null
            val end = fields[2].toLongOrNull() ?: return null
            val total = if (fields[3] == "*") knownSize else fields[3].toLongOrNull() ?: return null
            if (start != offset || end < start || end >= total) return null
            if (knownSize > 0L && total != knownSize) return null
            val size = end - start + 1L
            if (size > MAX_REQUEST_BYTES || (bodyLength >= 0L && size != bodyLength)) return null
            return YouTubeDownloadRange(end + 1L, total)
        }
    }
}

/**
 * Durable offline music download engine.
 *
 * Root-cause fixes applied after Angu Vaana Konilu (9.2 MB) & Peelings (10.0 MB):
 * 1. Opens `.part` files via `FileInputStream.fd` in [MediaExtractor] instead of
 *    passing a `.part` filename path (fixes OEM container sniffing quirks).
 * 2. Calls `seekTo(0, SEEK_TO_CLOSEST_SYNC)` when initial `sampleTime < 0`
 *    (handles AAC edit-list `elst` priming offsets like Lavc `media_time=1024`)
 *    and reads real sample bytes via `readSampleData(...)` at start and ~10%.
 * 3. Deletes corrupt `.part` files and clears validator/offset on integrity
 *    failure or HTTP 416 so Retry never sends an invalid `Range: bytes=FULL-`.
 * 4. Runs initial attempt + up to 3 automatic retries with bounded backoff on
 *    recoverable errors. A rejected temporary YouTube URL gets one fresh resolution.
 * 5. Emits a single foreground toast notice whenever fallback quality is chosen.
 * 6. Retired karaoke providers removed; JioSaavn is primary at every tier.
 */
object MusicDownloadEngine {
    private const val TAG = "CineMusicDL"
    private const val NOTIF_ID_OFFSET = 50000
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val concurrency = Semaphore(2)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val artworkRestoreInFlight = AtomicBoolean(false)

    /** Live speed (bytes/sec) per active trackKey for UI display without bloating Room writes. */
    private val _liveSpeeds = MutableStateFlow<Map<String, Long>>(emptyMap())
    val liveSpeeds: StateFlow<Map<String, Long>> = _liveSpeeds.asStateFlow()

    /** Single app-wide foreground fallback toast message (consumed by MainContent). */
    private val _fallbackNotice = MutableStateFlow<String?>(null)
    val fallbackNotice: StateFlow<String?> = _fallbackNotice.asStateFlow()

    fun consumeFallbackNotice() {
        _fallbackNotice.value = null
    }

    fun observeDownloads(context: Context): Flow<List<MusicDownloadEntity>> =
        MovieDatabase.getDatabase(context).musicDao().observeDownloads()

    private fun downloadsDir(context: Context): File =
        File(context.applicationContext.filesDir, "CineMusic/downloads").apply { mkdirs() }

    private fun partsDir(context: Context): File =
        File(downloadsDir(context), ".parts").apply { mkdirs() }

    private fun artworkDir(context: Context): File =
        File(downloadsDir(context), "artwork").apply { mkdirs() }

    private fun safeFileKey(trackKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackKey.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }


    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun availableStorageBytes(context: Context): Long =
        runCatching { downloadsDir(context).usableSpace }.getOrDefault(0L)

    suspend fun localFileForTrack(context: Context, trackKey: String): File? {
        val dao = MovieDatabase.getDatabase(context).musicDao()
        val entity = dao.getDownload(trackKey) ?: return null
        if (entity.downloadState != MusicDownloadState.COMPLETED) return null
        val file = File(entity.localPath)
        return if (file.isFile && file.length() >= MusicDownloadValidator.MIN_VALID_BYTES) {
            file
        } else {
            dao.upsertDownload(
                entity.copy(
                    state = MusicDownloadState.MISSING.dbValue,
                    errorMessage = "File not found on device",
                    updatedAt = System.currentTimeMillis()
                )
            )
            null
        }
    }

    suspend fun verifyCompletedFiles(context: Context) {
        val appCtx = context.applicationContext
        val dao = MovieDatabase.getDatabase(appCtx).musicDao()
        val completed = dao.getCompletedDownloadsSync()
        var needsArtworkRestore = false
        for (entity in completed) {
            val f = File(entity.localPath)
            if (!f.isFile || f.length() < MusicDownloadValidator.MIN_VALID_BYTES) {
                dao.upsertDownload(
                    entity.copy(
                        state = MusicDownloadState.MISSING.dbValue,
                        errorMessage = "Offline file missing",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            } else if (!isValidArtworkFile(entity.validArtworkLocalFile())) {
                needsArtworkRestore = true
            }
        }
        if (needsArtworkRestore && isNetworkAvailable(appCtx)) {
            scope.launch { restoreMissingArtworkForDownloads(appCtx) }
        }
    }

    /**
     * Backfills missing or corrupted artwork files for already-downloaded offline songs
     * without ever re-downloading the audio files. Safe to call repeatedly.
     */
    suspend fun restoreMissingArtworkForDownloads(context: Context) {
        val appCtx = context.applicationContext
        if (!isNetworkAvailable(appCtx)) return
        if (!artworkRestoreInFlight.compareAndSet(false, true)) return
        try {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val completed = dao.getCompletedDownloadsSync()
            for (entity in completed) {
                val audioFile = File(entity.localPath)
                if (!audioFile.isFile || audioFile.length() < MusicDownloadValidator.MIN_VALID_BYTES) continue
                if (isValidArtworkFile(entity.validArtworkLocalFile())) continue

                var resolvedUrl = MusicArtworkUrls.normalize(entity.artworkUrl)
                var savedPath = if (resolvedUrl.isNotBlank() && !MusicArtworkUrls.isLocalUri(resolvedUrl)) {
                    downloadArtworkOffline(appCtx, entity.trackKey, resolvedUrl)
                } else ""

                // If existing artworkUrl was blank or stale/failing, look up fresh metadata without touching audio.
                if (savedPath.isBlank()) {
                    val freshUrl = lookupFreshArtworkUrl(entity)
                    if (freshUrl.isNotBlank() && freshUrl != resolvedUrl) {
                        resolvedUrl = freshUrl
                        savedPath = downloadArtworkOffline(appCtx, entity.trackKey, freshUrl)
                    }
                }

                val latest = dao.getDownload(entity.trackKey) ?: continue
                if (latest.downloadState != MusicDownloadState.COMPLETED) continue
                if (savedPath.isNotBlank() || (resolvedUrl.isNotBlank() && resolvedUrl != latest.artworkUrl)) {
                    dao.upsertDownload(
                        latest.copy(
                            artworkUrl = resolvedUrl.ifBlank { latest.artworkUrl },
                            artworkLocalPath = savedPath.ifBlank { latest.artworkLocalPath },
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        } finally {
            artworkRestoreInFlight.set(false)
        }
    }

    private suspend fun lookupFreshArtworkUrl(entity: MusicDownloadEntity): String {
        val source = MusicSource.fromId(entity.source)
        val target = MusicMatching.Target(entity.title, entity.artist, entity.durationSec)
        val query = listOf(entity.title, MusicMatching.primaryArtist(entity.artist))
            .filter { it.isNotBlank() && !MusicMatching.isPlaceholderArtist(it) }
            .joinToString(" ")
        return when (source) {
            MusicSource.JIOSAAVN -> {
                val direct = runCatching { JioSaavnNetworkClient.getSongDetails(entity.rawId)?.artworkUrl.orEmpty() }
                    .getOrDefault("")
                if (direct.isNotBlank()) direct
                else if (query.isNotBlank()) {
                    val hits = runCatching { JioSaavnNetworkClient.searchSongs(query, limit = 8) }.getOrDefault(emptyList())
                    MusicMatching.bestMatch(hits, target)?.artworkUrl.orEmpty()
                } else ""
            }
            MusicSource.YTMUSIC -> {
                if (entity.rawId.length == 11) {
                    "https://i.ytimg.com/vi/${entity.rawId}/hqdefault.jpg"
                } else if (query.isNotBlank()) {
                    val hits = runCatching { YouTubeMusicClient.searchSongs(query, limit = 8) }.getOrDefault(emptyList())
                    MusicMatching.bestMatch(hits, target)?.artworkUrl.orEmpty()
                } else ""
            }
            else -> ""
        }
    }

    /** Issue 15: optional album-based folder path when enabled (default OFF keeps flat layout). */
    private fun targetDownloadFile(context: Context, trackKey: String, album: String, title: String, safeExt: String): File {
        val baseDir = downloadsDir(context)
        if (!MusicPreferences.organizeMusicFolders) {
            return File(baseDir, "${safeFileKey(trackKey)}.$safeExt")
        }
        val rawFolder = album.ifBlank { title.ifBlank { "Music" } }
        val safeFolder = rawFolder.replace(Regex("[^\\p{L}\\p{N}\\s._-]"), "_")
            .trim().take(60).ifBlank { "Music" }
        val dir = File(baseDir, safeFolder).apply { mkdirs() }
        return File(dir, "${safeFileKey(trackKey)}.$safeExt")
    }

    fun enqueue(
        context: Context,
        track: MusicTrack,
        quality: MusicAudioQuality = MusicPreferences.downloadQuality,
        groupLabel: String = track.album,
        fromRememberedPreference: Boolean = false,
        downloadTarget: MusicTrack? = null
    ) {
        if (track.isRadioStream || !track.source.supportsOfflineDownload) return
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) return
        if (!MusicPreferences.isSourceEnabled(track.source)) return
        val appCtx = context.applicationContext
        MusicPlayerController.requestNotificationPermissionPrompt()
        scope.launch {
            enqueueInternal(appCtx, track, quality, groupLabel, fromRememberedPreference, downloadTarget)
        }
    }

    suspend fun enqueueBatch(
        context: Context,
        tracks: List<MusicTrack>,
        quality: MusicAudioQuality = MusicPreferences.downloadQuality,
        groupLabel: String = ""
    ): MusicBatchEnqueueResult {
        val appCtx = context.applicationContext
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) {
            return MusicBatchEnqueueResult(0, 0, tracks.size)
        }
        MusicPlayerController.requestNotificationPermissionPrompt()
        var enqueued = 0
        var skipped = 0
        var unsupported = 0
        for (track in tracks.distinctBy { it.stableKey }) {
            if (track.isRadioStream || !track.source.supportsOfflineDownload || !MusicPreferences.isSourceEnabled(track.source)) {
                unsupported++
                continue
            }
            val added = enqueueInternal(
                appCtx,
                track,
                quality,
                groupLabel.ifBlank { track.album },
                fromRememberedPreference = MusicPreferences.downloadQualityRemembered
            )
            if (added) enqueued++ else skipped++
        }
        return MusicBatchEnqueueResult(enqueued, skipped, unsupported)
    }

    private suspend fun enqueueInternal(
        context: Context,
        track: MusicTrack,
        requestedQuality: MusicAudioQuality,
        groupLabel: String,
        fromRememberedPreference: Boolean,
        downloadTarget: MusicTrack? = null
    ): Boolean {
        val dao = MovieDatabase.getDatabase(context).musicDao()
        val existing = dao.getDownload(track.stableKey)
        if (existing != null) {
            val st = existing.downloadState
            if (st == MusicDownloadState.COMPLETED && File(existing.localPath).isFile) return false
            if (st.isActive && activeJobs.containsKey(track.stableKey)) return false
        }

        // Keep trackKey tied to discovery so the same row is visible from the original
        // queue. Persist the actual provider and its own ID for transfer and resume.
        val target = downloadTarget ?: MusicSourceResolver.downloadTarget(track)
        if (!MusicPreferences.isSourceEnabled(target.source)) return false
        val bitrates = when (target.source) {
            MusicSource.JIOSAAVN -> JioSaavnNetworkClient.availableBitrates(target.supports320)
            MusicSource.YTMUSIC -> YouTubeMusicClient.AVAILABLE_BITRATES
            else -> emptyList()
        }
        val plan = MusicDownloadValidator.chooseNearestQuality(requestedQuality, bitrates, target.source.displayName)
        if (plan.fellBack && plan.message != null && fromRememberedPreference) {
            _fallbackNotice.value = plan.message
        }

        val partFile = File(partsDir(context), "${safeFileKey(track.stableKey)}.part")
        // Never splice two providers, recordings or quality tiers into one file.
        val differentStream = existing != null && (existing.source != target.source.id ||
            existing.rawId != target.id || existing.bitrateKbps != plan.actualKbps)
        if (differentStream || (existing != null && existing.downloadState == MusicDownloadState.FAILED &&
            MusicDownloadValidator.shouldResetPartOnError(existing.errorMessage))
        ) {
            if (partFile.exists() && !partFile.delete()) return false
        }

        val waitingWifi = MusicPreferences.wifiOnlyDownloads && !isOnWifi(context)
        val waitingNet = !isNetworkAvailable(context)
        val initialState = if (waitingNet || waitingWifi) {
            MusicDownloadState.WAITING_NETWORK
        } else {
            MusicDownloadState.QUEUED
        }

        val entity = MusicDownloadEntity(
            trackKey = track.stableKey,
            source = target.source.id,
            rawId = target.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            albumId = track.albumId,
            artistId = track.artistId,
            artworkUrl = track.artworkUrl,
            durationSec = track.durationSec,
            qualityLabel = "${plan.actualKbps} kbps",
            bitrateKbps = plan.actualKbps,
            format = "m4a",
            localPath = "",
            artworkLocalPath = existing?.artworkLocalPath.orEmpty(),
            tempPartPath = partFile.absolutePath,
            expectedBytes = if (partFile.isFile) existing?.expectedBytes ?: -1L else -1L,
            downloadedBytes = partFile.takeIf { it.isFile }?.length() ?: 0L,
            validator = if (partFile.isFile) existing?.validator.orEmpty() else "",
            supportsRange = if (partFile.isFile) existing?.supportsRange ?: false else false,
            state = initialState.dbValue,
            retryCount = 0,
            errorMessage = if (waitingWifi) "Waiting for Wi-Fi" else if (waitingNet) "Waiting for network" else "",
            groupLabel = groupLabel,
            updatedAt = System.currentTimeMillis()
        )
        // Persist BEFORE launching any transfer coroutine (Section 9.3).
        dao.upsertDownload(entity)
        MusicDownloadNotifier.refresh(context)
        launchTransfer(context, track.stableKey, plan.quality)
        return true
    }

    fun pause(context: Context, trackKey: String) {
        val appCtx = context.applicationContext
        activeJobs.remove(trackKey)?.cancel()
        activeCalls.remove(trackKey)?.cancel()
        _liveSpeeds.value = _liveSpeeds.value - trackKey
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val cur = dao.getDownload(trackKey) ?: return@launch
            if (cur.downloadState == MusicDownloadState.COMPLETED) return@launch
            val savedBytes = File(cur.tempPartPath).takeIf { it.isFile }?.length() ?: cur.downloadedBytes
            dao.upsertDownload(
                cur.copy(
                    state = MusicDownloadState.PAUSED.dbValue,
                    downloadedBytes = savedBytes,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis()
                )
            )
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    fun resume(context: Context, trackKey: String) {
        val appCtx = context.applicationContext
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val cur = dao.getDownload(trackKey) ?: return@launch
            if (cur.downloadState == MusicDownloadState.COMPLETED && File(cur.localPath).isFile) return@launch
            // Failed rows created by older versions may still point at the discovery
            // provider even when playback found the same recording on JioSaavn.
            if (cur.downloadState == MusicDownloadState.FAILED && cur.source == MusicSource.YTMUSIC.id &&
                MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE) {
                val original = cur.toMusicTrack()
                val target = MusicSourceResolver.downloadTarget(original)
                if (target.source == MusicSource.JIOSAAVN) {
                    val quality = if (MusicPreferences.downloadQualityRemembered) MusicPreferences.downloadQuality
                        else if (cur.bitrateKbps in 1..96) MusicAudioQuality.LOW else MusicAudioQuality.STANDARD
                    enqueueInternal(appCtx, original, quality, cur.groupLabel,
                        MusicPreferences.downloadQualityRemembered, target)
                    return@launch
                }
            }
            val resetPart = MusicDownloadValidator.shouldResetPartOnError(cur.errorMessage)
            if (resetPart && cur.tempPartPath.isNotBlank()) {
                runCatching { File(cur.tempPartPath).delete() }
            }
            dao.upsertDownload(
                cur.copy(
                    state = MusicDownloadState.QUEUED.dbValue,
                    errorMessage = "",
                    retryCount = 0,
                    downloadedBytes = if (resetPart) 0L else cur.downloadedBytes,
                    expectedBytes = if (resetPart) -1L else cur.expectedBytes,
                    validator = if (resetPart) "" else cur.validator,
                    supportsRange = if (resetPart) false else cur.supportsRange,
                    updatedAt = System.currentTimeMillis()
                )
            )
            val quality = when {
                cur.bitrateKbps >= 256 -> MusicAudioQuality.HIGH
                cur.bitrateKbps >= 128 -> MusicAudioQuality.STANDARD
                cur.bitrateKbps > 0 -> MusicAudioQuality.LOW
                else -> MusicPreferences.downloadQuality
            }
            launchTransfer(appCtx, trackKey, quality)
        }
    }

    fun retryAllFailed(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val failed = dao.getFailedDownloadsSync()
            failed.forEach { resume(appCtx, it.trackKey) }
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    /** Pause every active/queued music download (notification action). */
    fun pauseAll(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val active = dao.getActiveDownloadsSync()
            active.forEach { entity ->
                activeJobs.remove(entity.trackKey)?.cancel()
                activeCalls.remove(entity.trackKey)?.cancel()
            }
            active.forEach { entity ->
                val savedBytes = File(entity.tempPartPath).takeIf { it.isFile }?.length() ?: entity.downloadedBytes
                dao.upsertDownload(
                    entity.copy(
                        state = MusicDownloadState.PAUSED.dbValue,
                        downloadedBytes = savedBytes,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            _liveSpeeds.value = emptyMap()
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    /** Resume every paused / waiting music download (notification action). */
    fun resumeAll(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val all = dao.getAllDownloadsSync()
            all.filter { it.downloadState == MusicDownloadState.PAUSED || it.downloadState == MusicDownloadState.WAITING_NETWORK }
                .forEach { resume(appCtx, it.trackKey) }
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    fun cancel(context: Context, trackKey: String) {
        val appCtx = context.applicationContext
        activeJobs.remove(trackKey)?.cancel()
        activeCalls.remove(trackKey)?.cancel()
        _liveSpeeds.value = _liveSpeeds.value - trackKey
        scope.launch {
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val cur = dao.getDownload(trackKey)
            if (cur != null) {
                runCatching { File(cur.tempPartPath).takeIf { it.isFile }?.delete() }
                if (cur.downloadState != MusicDownloadState.COMPLETED) {
                    dao.deleteDownload(trackKey)
                }
            }
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    /** Deletes only the app-managed downloaded file & record; never touches favorites/playlists. */
    fun removeCompletedDownload(context: Context, trackKey: String, deleteFile: Boolean = true) {
        val appCtx = context.applicationContext
        activeJobs.remove(trackKey)?.cancel()
        activeCalls.remove(trackKey)?.cancel()
        _liveSpeeds.value = _liveSpeeds.value - trackKey
        MusicPlayerController.onDownloadRemoved(trackKey)
        scope.launch {
            removeCompletedSingle(appCtx, trackKey, deleteFile)
            MusicDownloadNotifier.refresh(appCtx, immediate = true)
        }
    }

    /** Issue 38: Safe bulk deletion returning per-item failures without affecting other tracks. */
    suspend fun removeCompletedDownloadsBulk(
        context: Context,
        trackKeys: Collection<String>,
        deleteFile: Boolean = true
    ): Pair<Long, List<String>> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        var reclaimed = 0L
        val failures = mutableListOf<String>()
        for (trackKey in trackKeys.distinct()) {
            activeJobs.remove(trackKey)?.cancel()
            activeCalls.remove(trackKey)?.cancel()
            _liveSpeeds.value = _liveSpeeds.value - trackKey
            MusicPlayerController.onDownloadRemoved(trackKey)
            val result = removeCompletedSingle(appCtx, trackKey, deleteFile)
            if (result.second != null) failures.add(result.second!!)
            reclaimed += result.first
        }
        MusicDownloadNotifier.refresh(appCtx, immediate = true)
        reclaimed to failures
    }

    private suspend fun removeCompletedSingle(appCtx: Context, trackKey: String, deleteFile: Boolean): Pair<Long, String?> {
        val dao = MovieDatabase.getDatabase(appCtx).musicDao()
        val cur = dao.getDownload(trackKey) ?: return 0L to null
        var reclaimed = 0L
        if (deleteFile) {
            listOf(cur.localPath, cur.tempPartPath, cur.artworkLocalPath).forEach { path ->
                if (path.isNotBlank()) {
                    val f = File(path)
                    if (f.exists()) {
                        val len = f.length()
                        val deleted = runCatching { f.delete() }.getOrDefault(false)
                        if (deleted) {
                            reclaimed += len
                            // Clean up an empty album folder if Issue 15 organized layout was used.
                            val parent = f.parentFile
                            val base = downloadsDir(appCtx)
                            if (parent != null && parent != base &&
                                parent.absolutePath.startsWith(base.absolutePath + File.separator) &&
                                parent.listFiles().isNullOrEmpty()
                            ) {
                                runCatching { parent.delete() }
                            }
                        } else if (path == cur.localPath) {
                            return reclaimed to cur.title
                        }
                    }
                }
            }
        }
        dao.deleteDownload(trackKey)
        return reclaimed to null
    }

    /** Recover interrupted active records after process recreation. */
    fun recoverPending(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            verifyCompletedFiles(appCtx)
            val dao = MovieDatabase.getDatabase(appCtx).musicDao()
            val pending = dao.getActiveDownloadsSync()
            pending.forEach { entity ->
                if (!activeJobs.containsKey(entity.trackKey)) {
                    val savedBytes = File(entity.tempPartPath).takeIf { it.isFile }?.length() ?: 0L
                    dao.upsertDownload(
                        entity.copy(
                            state = MusicDownloadState.PAUSED.dbValue,
                            downloadedBytes = savedBytes,
                            errorMessage = "Paused after restart — tap Resume",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }

    private fun launchTransfer(context: Context, trackKey: String, quality: MusicAudioQuality) {
        if (activeJobs.containsKey(trackKey)) return
        val job = scope.launch {
            try {
                concurrency.withPermit {
                    performTransferWithRetries(context, trackKey, quality)
                }
            } finally {
                activeJobs.remove(trackKey)
                activeCalls.remove(trackKey)
                _liveSpeeds.value = _liveSpeeds.value - trackKey
            }
        }
        activeJobs[trackKey] = job
    }

    /** Initial attempt + up to [MusicDownloadValidator.MAX_AUTO_RETRIES] automatic retries. */
    private suspend fun performTransferWithRetries(
        context: Context,
        trackKey: String,
        quality: MusicAudioQuality
    ) {
        val dao = MovieDatabase.getDatabase(context).musicDao()
        var lastError = ""

        for (attempt in 0..MusicDownloadValidator.MAX_AUTO_RETRIES) {
            val checkRow = dao.getDownload(trackKey) ?: return
            if (checkRow.downloadState == MusicDownloadState.PAUSED || checkRow.downloadState == MusicDownloadState.CANCELLED) {
                return
            }
            if (attempt > 0) {
                val waitMs = 1500L * attempt
                dao.upsertDownload(
                    checkRow.copy(
                        state = MusicDownloadState.PREPARING.dbValue,
                        retryCount = attempt,
                        errorMessage = "Retrying ($attempt/${MusicDownloadValidator.MAX_AUTO_RETRIES})…",
                        updatedAt = System.currentTimeMillis()
                    )
                )
                delay(waitMs)
                val afterDelay = dao.getDownload(trackKey) ?: return
                if (afterDelay.downloadState == MusicDownloadState.PAUSED || afterDelay.downloadState == MusicDownloadState.CANCELLED) {
                    return
                }
            }

            val result = performSingleTransfer(context, trackKey, quality, attempt)
            when (result) {
                is TransferResult.Success -> return
                is TransferResult.Stopped -> return
                is TransferResult.Failure -> {
                    lastError = result.message
                    val cur = dao.getDownload(trackKey) ?: return
                    if (cur.downloadState == MusicDownloadState.PAUSED || cur.downloadState == MusicDownloadState.CANCELLED) {
                        return
                    }
                    if (result.resetPart && cur.tempPartPath.isNotBlank()) {
                        runCatching { File(cur.tempPartPath).delete() }
                    }
                    if (!result.retryable || attempt >= MusicDownloadValidator.MAX_AUTO_RETRIES) {
                        val savedBytes = if (result.resetPart) 0L else File(cur.tempPartPath).takeIf { it.isFile }?.length() ?: 0L
                        dao.upsertDownload(
                            cur.copy(
                                state = MusicDownloadState.FAILED.dbValue,
                                downloadedBytes = savedBytes,
                                expectedBytes = if (result.resetPart) -1L else cur.expectedBytes,
                                validator = if (result.resetPart) "" else cur.validator,
                                supportsRange = if (result.resetPart) false else cur.supportsRange,
                                retryCount = attempt,
                                errorMessage = lastError,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        MusicDownloadNotifier.refresh(context, immediate = true)
                        return
                    }
                }
            }
        }
    }

    private sealed class TransferResult {
        data object Success : TransferResult()
        data object Stopped : TransferResult()
        data class Failure(val message: String, val retryable: Boolean, val resetPart: Boolean) : TransferResult()
    }

    private suspend fun performSingleTransfer(
        context: Context,
        trackKey: String,
        quality: MusicAudioQuality,
        attempt: Int
    ): TransferResult {
        val dao = MovieDatabase.getDatabase(context).musicDao()
        var row = dao.getDownload(trackKey) ?: return TransferResult.Stopped

        if (!isNetworkAvailable(context)) {
            dao.upsertDownload(
                row.copy(
                    state = MusicDownloadState.WAITING_NETWORK.dbValue,
                    errorMessage = "Waiting for network",
                    updatedAt = System.currentTimeMillis()
                )
            )
            return TransferResult.Stopped
        }
        if (MusicPreferences.wifiOnlyDownloads && !isOnWifi(context)) {
            dao.upsertDownload(
                row.copy(
                    state = MusicDownloadState.WAITING_NETWORK.dbValue,
                    errorMessage = "Waiting for Wi-Fi",
                    updatedAt = System.currentTimeMillis()
                )
            )
            return TransferResult.Stopped
        }

        var lastHttpCode: Int? = null
        try {
            row = row.copy(
                state = MusicDownloadState.PREPARING.dbValue,
                errorMessage = "",
                retryCount = attempt,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertDownload(row)
            MusicDownloadNotifier.refresh(context, immediate = true)

            val source = MusicSource.fromId(row.source)
            if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) {
                return TransferResult.Failure(
                    message = "Offline Only mode is on",
                    retryable = false,
                    resetPart = false
                )
            }
            if (!MusicPreferences.isSourceEnabled(source)) {
                return TransferResult.Failure(
                    message = "${source.displayName} is turned off in Sources",
                    retryable = false,
                    resetPart = false
                )
            }
            val desiredKbps = row.bitrateKbps.takeIf { it > 0 } ?: quality.targetKbps
            var streamSize = -1L
            val (streamUrl, actualKbps, ext) = when (source) {
                MusicSource.JIOSAAVN -> {
                    val resolved = JioSaavnNetworkClient.resolveStream(row.rawId, desiredKbps)
                        ?: return TransferResult.Failure(
                            message = "Audio source did not return a downloadable stream",
                            retryable = true,
                            resetPart = false
                        )
                    Triple(resolved.url, resolved.actualKbps ?: 0, resolved.format)
                }
                MusicSource.YTMUSIC -> {
                    val resolved = YouTubeMusicClient.resolveStream(row.rawId, desiredKbps, allowHls = false)
                        ?: return TransferResult.Failure(
                            message = "YouTube Music did not return a downloadable audio stream",
                            retryable = true,
                            resetPart = false
                        )
                    streamSize = resolved.contentLength.takeIf { it > 0L }
                        ?: resolved.url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L }
                        ?: -1L
                    Triple(resolved.url, resolved.kbps, resolved.format)
                }
                else -> return TransferResult.Failure(
                    message = "Downloads are unavailable for ${source.displayName}",
                    retryable = false,
                    resetPart = false
                )
            }

            val partFile = File(row.tempPartPath.ifBlank {
                File(partsDir(context), "${safeFileKey(trackKey)}.part").absolutePath
            })
            partFile.parentFile?.mkdirs()

            val existingBytes = if (partFile.isFile) partFile.length() else 0L
            val youtube = source == MusicSource.YTMUSIC
            val safeToResume = existingBytes > 0L && row.supportsRange && row.validator.isNotBlank() &&
                (row.expectedBytes <= 0L || existingBytes < row.expectedBytes) &&
                (!youtube || streamSize <= 0L || (existingBytes < streamSize && row.expectedBytes == streamSize))

            // Keep the same OkHttp pool, client headers and finite range semantics as the
            // successful YouTube probe. Continue short 206s on the same resolved URL.
            val client = if (youtube) MusicHttpClient.client else MusicHttpClient.downloadClient
            val headers = YouTubeMediaTransport.headersFor(streamUrl)
            var finalExpectedBytes = streamSize
            var offset = if (safeToResume) existingBytes else 0L
            var validator = if (safeToResume) row.validator else ""
            var lastReportMs = SystemClock.elapsedRealtime()
            var lastReportBytes = offset
            while (true) {
                currentCoroutineContext().ensureActive()
                val reqBuilder = Request.Builder().url(streamUrl).header("Accept-Encoding", "identity")
                headers.forEach { (key, value) -> reqBuilder.header(key, value) }
                if (youtube) {
                    reqBuilder.header("Range", YouTubeDownloadRange.header(offset, finalExpectedBytes))
                } else if (offset > 0L) {
                    reqBuilder.header("Range", "bytes=$offset-")
                }
                if (offset > 0L && validator.isNotBlank()) reqBuilder.header("If-Range", validator)

                val call = client.newCall(reqBuilder.build())
                activeCalls[trackKey] = call
                currentCoroutineContext().ensureActive()
                val more = call.execute().use { resp ->
                    lastHttpCode = resp.code
                    if (resp.code == 416) {
                        runCatching { partFile.delete() }
                        return TransferResult.Failure(
                            message = "Restarting stale partial download",
                            retryable = true,
                            resetPart = true
                        )
                    }
                    if (!resp.isSuccessful) {
                        // Resolve a new temporary URL once. Never loop on a persistent refusal.
                        val refresh = youtube && attempt == 0 && (resp.code == 403 || resp.code == 410)
                        Log.w(TAG, "Download ${source.id} HTTP ${resp.code} offset=$offset refresh=$refresh")
                        return TransferResult.Failure(
                            message = "Server refused download (HTTP ${resp.code})",
                            retryable = refresh || MusicDownloadValidator.isRetryableError(resp.code, ""),
                            resetPart = false
                        )
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (contentType.contains("text/html") || contentType.contains("application/json")) {
                        return TransferResult.Failure(
                            message = "Server returned non-audio response ($contentType)",
                            retryable = true,
                            resetPart = true
                        )
                    }

                    val contentLen = resp.body?.contentLength() ?: -1L
                    val contentRange = resp.header("Content-Range")
                    val range = if (youtube && resp.code == 206) {
                        YouTubeDownloadRange.parse(contentRange, offset, finalExpectedBytes, contentLen)
                            ?: return TransferResult.Failure("Invalid YouTube audio range", retryable = true, resetPart = true)
                    } else null
                    val responseValidator = resp.header("ETag") ?: resp.header("Last-Modified").orEmpty()
                    val isResumed = offset > 0L && resp.code == 206
                    if (youtube && isResumed && validator.isNotBlank() && responseValidator.isNotBlank() &&
                        validator != responseValidator) {
                        return TransferResult.Failure("Audio source changed", retryable = true, resetPart = true)
                    }
                    // A 200 on resume means the server sent the entire file. Truncate instead of appending.
                    val startOffset = if (isResumed) offset else 0L
                    if (!isResumed) lastReportBytes = 0L
                    validator = if (youtube && isResumed && responseValidator.isBlank()) validator else responseValidator
                    val supportsRange = resp.code == 206 || resp.header("Accept-Ranges").equals("bytes", ignoreCase = true)
                    val rangeTotal = contentRange?.substringAfter('/')?.toLongOrNull() ?: -1L
                    finalExpectedBytes = when {
                        range != null -> range.totalBytes
                        youtube && streamSize > 0L -> streamSize
                        rangeTotal > 0L -> rangeTotal
                        contentLen > 0L -> startOffset + contentLen
                        else -> -1L
                    }

                    val needed = if (finalExpectedBytes > 0) (finalExpectedBytes - startOffset).coerceAtLeast(0L) else 8L * 1024 * 1024
                    if (availableStorageBytes(context) < needed + 2L * 1024 * 1024) {
                        return TransferResult.Failure(
                            message = "Not enough storage space to finish download",
                            retryable = false,
                            resetPart = false
                        )
                    }

                    row = row.copy(
                        state = MusicDownloadState.TRANSFERRING.dbValue,
                        qualityLabel = if (actualKbps > 0) "$actualKbps kbps" else row.qualityLabel,
                        bitrateKbps = actualKbps,
                        format = ext,
                        expectedBytes = finalExpectedBytes,
                        downloadedBytes = startOffset,
                        validator = validator,
                        supportsRange = supportsRange,
                        tempPartPath = partFile.absolutePath,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.upsertDownload(row)

                    val body = resp.body ?: return TransferResult.Failure("Empty audio response", retryable = true, resetPart = true)
                    var totalWritten = startOffset
                    FileOutputStream(partFile, isResumed).use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (range != null && totalWritten + read > range.endExclusive) {
                                    return TransferResult.Failure("Invalid audio range length", retryable = true, resetPart = true)
                                }
                                out.write(buffer, 0, read)
                                totalWritten += read
                                val now = SystemClock.elapsedRealtime()
                                val elapsed = now - lastReportMs
                                if (elapsed >= 550L) {
                                    val speedBps = ((totalWritten - lastReportBytes).coerceAtLeast(0L) * 1000L) / elapsed.coerceAtLeast(1L)
                                    lastReportMs = now
                                    lastReportBytes = totalWritten
                                    _liveSpeeds.value = _liveSpeeds.value + (trackKey to speedBps)
                                    row = row.copy(downloadedBytes = totalWritten, updatedAt = System.currentTimeMillis())
                                    dao.upsertDownload(row)
                                    MusicDownloadNotifier.requestThrottled(context)
                                }
                            }
                        }
                        out.flush()
                        if (range == null || totalWritten == finalExpectedBytes) out.fd.sync()
                    }
                    if (range != null && totalWritten != range.endExclusive) {
                        return TransferResult.Failure("Audio transfer interrupted", retryable = true, resetPart = false)
                    }
                    offset = totalWritten
                    range != null && offset < range.totalBytes
                }
                if (!more) break
            }

            // 2. Validating: reject HTML/error payloads, truncation, and undecodable containers.
            row = row.copy(state = MusicDownloadState.VALIDATING.dbValue, downloadedBytes = partFile.length(), updatedAt = System.currentTimeMillis())
            dao.upsertDownload(row)
            MusicDownloadNotifier.refresh(context, immediate = true)

            val header = ByteArray(96)
            val headerLen = partFile.inputStream().use { it.read(header) }
            val basicErr = MusicDownloadValidator.validateBasicIntegrity(
                actualBytes = partFile.length(),
                expectedBytes = finalExpectedBytes,
                header = header,
                headerLength = headerLen
            )
            if (basicErr != null) {
                return TransferResult.Failure(basicErr, retryable = true, resetPart = true)
            }

            // Validate using FileDescriptor (immune to .part extension quirks) + real sample read.
            val detected = verifyAudioDecodable(partFile)
            Log.i(
                TAG,
                "Validated id=${row.rawId} bytes=${partFile.length()} expected=$finalExpectedBytes mime=${detected.mime} durMs=${detected.durationUs / 1000} sampleBytes=${detected.sampleBytes}"
            )

            // 3. Finalize file atomically keeping its genuine container extension (never relabel AAC as MP3).
            val safeExt = when {
                detected.mime.contains("mpeg", true) -> "mp3"
                detected.mime.contains("flac", true) -> "flac"
                detected.mime.contains("opus", true) || detected.mime.contains("vorbis", true) -> if (ext == "webm") "webm" else "ogg"
                detected.mime.contains("webm", true) -> "webm"
                else -> ext.ifBlank { "m4a" }
            }
            val finalFile = targetDownloadFile(context, trackKey, row.album, row.title, safeExt)
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val artLocalPath = downloadArtworkOffline(context, trackKey, row.artworkUrl)

            val completed = row.copy(
                localPath = finalFile.absolutePath,
                artworkLocalPath = artLocalPath,
                format = safeExt,
                durationSec = if (detected.durationUs > 0L) detected.durationUs / 1_000_000L else row.durationSec,
                downloadedBytes = finalFile.length(),
                expectedBytes = finalFile.length(),
                state = MusicDownloadState.COMPLETED.dbValue,
                errorMessage = "",
                updatedAt = System.currentTimeMillis(),
                completedAt = System.currentTimeMillis()
            )
            dao.upsertDownload(completed)
            _liveSpeeds.value = _liveSpeeds.value - trackKey
            MusicDownloadNotifier.refresh(context, immediate = true)
            return TransferResult.Success
        } catch (_: CancellationException) {
            return TransferResult.Stopped
        } catch (e: Exception) {
            val message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            Log.w(TAG, "Transfer error attempt=$attempt http=$lastHttpCode reason=$message")
            return TransferResult.Failure(
                message = message,
                retryable = MusicDownloadValidator.isRetryableError(lastHttpCode, message),
                resetPart = MusicDownloadValidator.shouldResetPartOnError(message, lastHttpCode)
            )
        }
    }

    private data class AudioProbe(val mime: String, val durationUs: Long, val sampleBytes: Int)

    /**
     * Opens the finalized temporary audio file via [FileInputStream.fd] (avoids
     * OEM extension sniffing issues with `.part`), handles positive edit-list
     * priming offsets via `seekTo(0)`, and confirms real readable audio bytes.
     */
    private fun verifyAudioDecodable(file: File): AudioProbe {
        val extractor = MediaExtractor()
        try {
            FileInputStream(file).use { fis ->
                extractor.setDataSource(fis.fd, 0L, file.length())
                var audioTrackIdx = -1
                var detectedMime = ""
                for (i in 0 until extractor.trackCount) {
                    val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        audioTrackIdx = i
                        detectedMime = mime
                        break
                    }
                }
                if (audioTrackIdx < 0) {
                    throw IllegalStateException("File contains no playable audio track")
                }
                val format = extractor.getTrackFormat(audioTrackIdx)
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else 0L

                extractor.selectTrack(audioTrackIdx)
                val buf = ByteBuffer.allocate(256 * 1024)
                var bytesRead = extractor.readSampleData(buf, 0)
                if (bytesRead <= 0) {
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    buf.clear()
                    bytesRead = extractor.readSampleData(buf, 0)
                }
                if (bytesRead <= 0) {
                    repeat(4) {
                        if (bytesRead <= 0 && extractor.advance()) {
                            buf.clear()
                            bytesRead = extractor.readSampleData(buf, 0)
                        }
                    }
                }
                if (bytesRead <= 0) {
                    throw IllegalStateException("Audio track contains no readable samples")
                }
                if (durationUs in 1L..500_000L) {
                    throw IllegalStateException("Audio file is unexpectedly short")
                }
                // Spot-check ~10% mid-file to catch truncated bodies without false-failing VBR tails.
                if (durationUs > 2_000_000L) {
                    extractor.seekTo(durationUs / 10L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    buf.clear()
                    val midRead = extractor.readSampleData(buf, 0)
                    if (midRead <= 0) {
                        extractor.advance()
                        buf.clear()
                        if (extractor.readSampleData(buf, 0) <= 0) {
                            throw IllegalStateException("Audio track appears truncated or unreadable mid-file")
                        }
                    }
                }
                return AudioProbe(mime = detectedMime, durationUs = durationUs, sampleBytes = bytesRead)
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun isValidArtworkFile(file: File?): Boolean {
        if (file == null || !file.isFile || file.length() <= 128L) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    private fun isDecodableImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 64) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    private suspend fun downloadArtworkOffline(context: Context, trackKey: String, artworkUrl: String): String {
        if (artworkUrl.isBlank() || MusicArtworkUrls.isLocalUri(artworkUrl)) return ""
        val target = File(artworkDir(context), "${safeFileKey(trackKey)}.jpg")
        for (candidate in MusicArtworkUrls.playbackCandidates(artworkUrl, isRadio = false)) {
            for (attempt in 0..1) {
                val httpClient = if (attempt == 0) MusicHttpClient.imageClient else MusicHttpClient.dohClient
                val saved = runCatching {
                    val req = Request.Builder()
                        .url(candidate)
                        .header("User-Agent", MusicHttpClient.USER_AGENT)
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use ""
                        val ct = resp.header("Content-Type").orEmpty().lowercase()
                        if (ct.startsWith("text/") || ct.contains("json")) return@use ""
                        val bytes = resp.body?.bytes() ?: return@use ""
                        // Always store the durable offline artwork as bounded JPEG bytes so
                        // the .jpg file extension is truthful even when the provider served PNG/WebP.
                        val validBytes = MusicArtworkCache.shrinkForNotification(bytes) ?: return@use ""
                        val tmp = File(target.parentFile, "${target.name}.tmp")
                        tmp.writeBytes(validBytes)
                        if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true).also { tmp.delete() }
                        if (isValidArtworkFile(target)) target.absolutePath else ""
                    }
                }.getOrDefault("")
                if (saved.isNotBlank()) return saved
                delay(180L)
            }
        }
        // Fallback through MusicArtworkCache (handles SVG/ICO or cached copies).
        val cachedPayload = MusicArtworkCache.ensureCached(context, artworkUrl)
        val cachedFile = cachedPayload?.fileUri
            ?.let { runCatching { android.net.Uri.parse(it).path }.getOrNull() }
            ?.let { File(it) }
        if (cachedFile != null && isValidArtworkFile(cachedFile)) {
            val copied = runCatching {
                cachedFile.copyTo(target, overwrite = true)
                target.absolutePath
            }.getOrDefault("")
            if (copied.isNotBlank() && isValidArtworkFile(target)) return copied
        }
        return ""
    }
}
