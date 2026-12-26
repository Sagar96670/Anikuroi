package com.example.music

import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.YouTubeMusicClient
import kotlinx.coroutines.delay

/** A resolved, genuinely playable stream with truthful source, bitrate, codec and provider ID. */
data class ResolvedMusicStream(
    val url: String,
    val actualKbps: Int?,
    val source: MusicSource,
    val codec: String,
    val format: String,
    val label: String,
    val matchedTrack: MusicTrack? = null,
    val playbackId: String = "",
    val canonicalRecordingId: String = "",
    val attemptsUsed: Int = 1
)

/** Per-provider retry budget: 1 initial attempt + at most 2 retries per enabled provider. */
data class ResolveAttemptBudget(
    var jioAttemptsUsed: Int = 0,
    var ytAttemptsUsed: Int = 0
) {
    val maxPerProvider: Int = 3 // 1 initial + 2 retries
    private var youtubeRefreshUsed = false

    /** Resolving a fresh URL for a running track must not restart the provider retry loop. */
    internal fun takeYouTubeRefresh(): Boolean {
        if (youtubeRefreshUsed || remainingFor(MusicSource.YTMUSIC) == 0) return false
        youtubeRefreshUsed = true
        ytAttemptsUsed++
        return true
    }

    fun remainingFor(source: MusicSource): Int = when (source) {
        MusicSource.JIOSAAVN -> (maxPerProvider - jioAttemptsUsed).coerceAtLeast(0)
        MusicSource.YTMUSIC -> (maxPerProvider - ytAttemptsUsed).coerceAtLeast(0)
        MusicSource.LOCAL -> 0
    }
}

/**
 * Resolves playback across the enabled music sources (Issue 08):
 * - Offline Only mode (`MusicCatalogChoice.OFFLINE`) makes zero network requests.
 * - Disabled providers receive zero requests.
 * - Enabled JioSaavn first for a reliably matched recording, exhausting up to 1+2 retries
 *   before falling back to enabled YouTube Music with its own 1+2 retry budget.
 * - Preserves discovery ID, canonical recording ID and actual playback provider/ID separately.
 * - Shares [ResolveAttemptBudget] cleanly when promoting a preloaded stream to playback.
 */
object MusicSourceResolver {
    const val MAX_ATTEMPTS_PER_PROVIDER = 3

    fun canonicalIdFor(track: MusicTrack): String {
        if (track.canonicalRecordingId.isNotBlank()) return track.canonicalRecordingId
        return AutoQueuePlanner.recordingIdentity(track)
    }

    suspend fun resolve(
        track: MusicTrack,
        preferredKbps: Int,
        enabledSourceIds: Set<String>,
        qualitySteps: List<Int> = listOf(preferredKbps),
        budget: ResolveAttemptBudget = ResolveAttemptBudget(),
        allowRetries: Boolean = true
    ): ResolvedMusicStream? {
        if (track.isRadioStream || track.isPodcast) return null
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) return null

        val jioEnabled = MusicSource.JIOSAAVN.id in enabledSourceIds && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
        val ytEnabled = MusicSource.YTMUSIC.id in enabledSourceIds && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
        if (!jioEnabled && !ytEnabled) return null

        val target = MusicMatching.Target(track.title, track.artist, track.durationSec)
        val canonicalId = canonicalIdFor(track)
        val steps = qualitySteps.ifEmpty { listOf(preferredKbps) }

        // 1. Always try enabled JioSaavn first (even for YouTube Music discoveries).
        if (jioEnabled && budget.remainingFor(MusicSource.JIOSAAVN) > 0) {
            val maxTry = if (allowRetries) budget.remainingFor(MusicSource.JIOSAAVN) else 1
            val jioTrack = when (track.source) {
                MusicSource.JIOSAAVN -> track
                MusicSource.YTMUSIC -> findJioMatch(track, target)
                MusicSource.LOCAL -> null
            }
            for (retryIdx in 0 until maxTry) {
                if (jioTrack == null) break
                val kbps = steps.getOrElse(budget.jioAttemptsUsed) { steps.last() }
                budget.jioAttemptsUsed++
                val res = resolveJioTrack(jioTrack, kbps)
                if (res != null) {
                    return res.copy(
                        canonicalRecordingId = canonicalId,
                        matchedTrack = jioTrack.takeIf { track.source != MusicSource.JIOSAAVN },
                        playbackId = jioTrack.id,
                        attemptsUsed = budget.jioAttemptsUsed + budget.ytAttemptsUsed
                    )
                }
                if (allowRetries && retryIdx < maxTry - 1) delay(450L * (retryIdx + 1))
            }
        }

        // 2. Fallback to enabled YouTube Music for the same recording.
        if (ytEnabled && budget.remainingFor(MusicSource.YTMUSIC) > 0) {
            val maxTry = if (allowRetries) budget.remainingFor(MusicSource.YTMUSIC) else 1
            var matchedYtId: String? = if (track.source == MusicSource.YTMUSIC) track.id else null
            repeat(maxTry) { retryIdx ->
                val kbps = steps.getOrElse(budget.ytAttemptsUsed) { steps.last() }
                budget.ytAttemptsUsed++
                if (matchedYtId == null) {
                    matchedYtId = YouTubeMusicClient.matchVideoId(track.title, track.artist, track.durationSec)
                    if (matchedYtId == null && retryIdx == 0) return null
                }
                val id = matchedYtId ?: return null
                val res = resolveYtId(id, kbps)
                if (res != null) {
                    return res.copy(
                        canonicalRecordingId = canonicalId,
                        playbackId = id,
                        attemptsUsed = budget.jioAttemptsUsed + budget.ytAttemptsUsed
                    )
                }
                if (allowRetries && retryIdx < maxTry - 1) delay(450L * (retryIdx + 1))
            }
        }

        return null
    }

    /** Resolves a JioSaavn track by id at the requested genuine tier. */
    suspend fun resolveJioTrack(track: MusicTrack, preferredKbps: Int): ResolvedMusicStream? {
        if (track.source != MusicSource.JIOSAAVN) return null
        val stream = JioSaavnNetworkClient.resolveStream(track.id, preferredKbps) ?: return null
        val format = stream.format.lowercase().ifBlank { "m4a" }
        val codec = if (format == "mp3") "MP3" else "AAC"
        val kbps = stream.actualKbps
        val label = if (kbps != null) "$kbps kbps · $codec · JioSaavn" else "Streaming · $codec · JioSaavn"
        return ResolvedMusicStream(
            url = stream.url,
            actualKbps = kbps,
            source = MusicSource.JIOSAAVN,
            codec = codec,
            format = format,
            label = label,
            playbackId = track.id
        )
    }

    /** Resolves a YouTube Music video id to a direct audio stream. */
    suspend fun resolveYtId(videoId: String, preferredKbps: Int): ResolvedMusicStream? {
        val stream = YouTubeMusicClient.resolveStream(videoId, preferredKbps) ?: return null
        return ResolvedMusicStream(
            url = stream.url,
            actualKbps = stream.kbps,
            source = MusicSource.YTMUSIC,
            codec = stream.codec,
            format = stream.format,
            label = "${stream.kbps} kbps · ${stream.codec} · YouTube Music",
            playbackId = videoId
        )
    }

    /** Reuse playback's recording match for offline quality selection, including library rows
     * that only retained the discovery ID. Never infer 320 from the requested quality. */
    internal suspend fun downloadTarget(track: MusicTrack): MusicTrack {
        if (track.isRadioStream || track.isPodcast || !track.source.supportsOfflineDownload ||
            MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE ||
            !MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)) return track

        val current = MusicPlayerController.currentTrack.value?.takeIf { it.stableKey == track.stableKey }
        val playing = current ?: track
        val match = when {
            track.source == MusicSource.JIOSAAVN -> track
            playing.playbackProvider == MusicSource.JIOSAAVN && playing.playbackId.isNotBlank() ->
                track.copy(id = playing.playbackId, source = MusicSource.JIOSAAVN, availableBitrates = emptyList())
            else -> findJioMatch(track, MusicMatching.Target(track.title, track.artist, track.durationSec)) ?: return track
        }
        val high = match.supports320 || 320 in match.availableBitrates ||
            (current?.playbackProvider == MusicSource.JIOSAAVN && current.playbackId == match.id &&
                current.supports320) ||
            JioSaavnNetworkClient.getSongDetails(match.id)?.supports320 == true
        return match.copy(supports320 = high, availableBitrates = JioSaavnNetworkClient.availableBitrates(high))
    }

    private suspend fun findJioMatch(track: MusicTrack, target: MusicMatching.Target): MusicTrack? {
        val cleanTitle = MusicMatching.normalizeTitle(track.title)
        val allArtists = MusicMatching.artistTokens(track.artist).take(3).joinToString(" ")
        val primary = MusicMatching.primaryArtist(track.artist)
        val fullQuery = listOf(cleanTitle.ifBlank { track.title }, allArtists.ifBlank { primary })
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (fullQuery.isBlank()) return null

        // Strict cross-source matching: never substitute a solo/Punjabi/different-language
        // recording for a collaboration like "Jalebi Baby (Tesher x Jason Derulo)".
        // If JioSaavn lacks the exact recording, return null so YouTube Music plays it directly.
        val candidates = JioSaavnNetworkClient.searchSongs(fullQuery, limit = 12)
        MusicMatching.bestStrictMatch(candidates, target)?.let { return it }

        val titleOnly = cleanTitle.ifBlank { MusicMatching.normalizeTitle(track.title) }
        if (titleOnly.isBlank() || titleOnly.equals(fullQuery, true)) return null
        val byTitle = JioSaavnNetworkClient.searchSongs(titleOnly, limit = 12)
        return MusicMatching.bestStrictMatch(byTitle, target, threshold = 0.92)
    }
}
