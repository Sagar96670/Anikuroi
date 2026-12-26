package com.example.data.network

import android.util.Log
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.music.MusicMemoryCache
import com.example.music.MusicSearchIntelligence
import com.example.music.MusicStreamWindow
import com.example.music.YouTubeMediaTransport
import com.example.music.YouTubeMusicAuth
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** A verified YouTube audio stream rendition with its real codec and bitrate. */
data class YouTubeStream(
    val url: String,
    val kbps: Int,
    val codec: String,
    val format: String,
    val itag: Int,
    val contentLength: Long = -1L,
    val isHls: Boolean = false
)

/** One page of YouTube Music search results with its continuation token and fetch status. */
data class YouTubeSearchPage(
    val tracks: List<MusicTrack>,
    val continuation: String? = null,
    val success: Boolean = true
)

/** A real YouTube Music mix/playlist card from signed-in `FEmusic_home`. */
data class YouTubeMixCard(
    val playlistId: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String
)

/**
 * Clean-room YouTube Music discovery and stream client (CineVault 6.0).
 *
 * Uses the public InnerTube JSON endpoints directly:
 * - WEB_REMIX `music.youtube.com/youtubei/v1/search` and `/next` for discovery / radio.
 * - ANDROID_VR `www.youtube.com/youtubei/v1/player` for direct audio stream URLs.
 *
 * Written from observed request/response shapes (no third-party GPL source copied).
 */
object YouTubeMusicClient {
    private const val TAG = "CineMusicYT"
    private const val MUSIC_BASE = "https://music.youtube.com/youtubei/v1"
    private const val WEB_REMIX_VERSION = "1.20261213.16.00"
    private const val WEB_UA = YouTubeMediaTransport.WEB_UA
    private const val VISITOR_TTL_MS = 6 * 60 * 60 * 1000L

    // Live-verified InnerTube WEB_REMIX search filter params (refreshed dynamically when chips appear).
    const val FILTER_SONGS = "EgWKAQIIAWoSEAMQBBAKEAUQCRAQEBUQDhAR"
    const val FILTER_VIDEOS = "EgWKAQIQAWoSEAMQBBAKEAUQCRAQEBUQDhAR"
    const val FILTER_ALBUMS = "EgWKAQIYAWoSEAMQBBAKEAUQCRAQEBUQDhAR"
    const val FILTER_ARTISTS = "EgWKAQIgAWoSEAMQBBAKEAUQCRAQEBUQDhAR"
    const val FILTER_PLAYLISTS = "EgWKAQIoAWoSEAMQBBAKEAUQCRAQEBUQDhAR"

    @Volatile
    private var liveSongsParams: String = FILTER_SONGS
    @Volatile
    private var liveVideosParams: String = FILTER_VIDEOS
    @Volatile
    private var cachedClientVersion: String? = null

    private val searchCache = MusicMemoryCache<YouTubeSearchPage>(maxEntries = 80, ttlMs = 10 * 60_000L)
    private val suggestionCache = MusicMemoryCache<List<String>>(maxEntries = 100, ttlMs = 5 * 60_000L)
    private val exploreCache = MusicMemoryCache<List<MusicTrack>>(maxEntries = 12, ttlMs = 15 * 60_000L)

    private data class PlayerClientSpec(
        val clientName: String,
        val clientId: String,
        val clientVersion: String,
        val userAgent: String,
        val endpoint: String,
        val origin: String? = null,
        val androidSdkVersion: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null
    )

    // Ordered supported InnerTube player clients (VISIONOS 1.02 verified live 200 OK across direct & HLS audio).
    private val PLAYER_CLIENTS = listOf(
        PlayerClientSpec(
            clientName = "VISIONOS",
            clientId = "101",
            clientVersion = "1.02",
            userAgent = YouTubeMediaTransport.VISIONOS_UA,
            endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
            deviceMake = "Apple",
            deviceModel = "RealityDevice14,1",
            osName = "visionOS",
            osVersion = "2.0"
        ),
        PlayerClientSpec(
            clientName = "ANDROID_VR",
            clientId = "28",
            clientVersion = "1.65.10",
            userAgent = YouTubeMediaTransport.ANDROID_VR_1_65_UA,
            endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
            androidSdkVersion = 32,
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            osName = "Android",
            osVersion = "12L"
        ),
        PlayerClientSpec(
            clientName = "IOS",
            clientId = "5",
            clientVersion = "20.10.4",
            userAgent = YouTubeMediaTransport.IOS_20_UA,
            endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82"
        )
    )

    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var visitorFetchedAtMs: Long = 0L

    /** Genuine audio tiers exposed by YouTube player streams (actual kbps is always reported). */
    val AVAILABLE_BITRATES: List<Int> = listOf(48, 130, 160)

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val visitorDataRegex = Regex("\"VISITOR_DATA\"\\s*:\\s*\"([^\"]+)\"")
    private val clientVersionRegex = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")

    /** Clears cached discovery pages/suggestions when YouTube Music sign-in state changes. */
    fun clearDiscoveryCaches() {
        searchCache.clear()
        suggestionCache.clear()
        exploreCache.clear()
    }

    private fun deviceHl(): String =
        java.util.Locale.getDefault().language.lowercase().takeIf { it.isNotBlank() } ?: "en"

    private fun effectiveClientVersion(auth: YouTubeMusicAuth.Session?): String =
        cachedClientVersion?.takeIf { it.isNotBlank() }
            ?: auth?.clientVersion?.takeIf { it.isNotBlank() }
            ?: WEB_REMIX_VERSION

    private fun remixHeaders(visitorData: String? = cachedVisitorData, includeAuth: Boolean = true): Map<String, String> = buildMap {
        val auth = if (includeAuth) YouTubeMusicAuth.session else null
        val version = effectiveClientVersion(auth)
        val effectiveVisitor = auth?.visitorData?.takeIf { it.isNotBlank() } ?: visitorData
        val hl = deviceHl()
        put("X-YouTube-Client-Name", "67")
        put("X-YouTube-Client-Version", version)
        put("Accept-Language", if (hl == "en") "en-US,en;q=0.9" else "$hl,en-US;q=0.8,en;q=0.7")
        put("X-Origin", "https://music.youtube.com")
        put("Origin", "https://music.youtube.com")
        put("Referer", "https://music.youtube.com/")
        if (auth != null) {
            put("Cookie", auth.cookie)
            YouTubeMusicAuth.buildAuthorizationHeader(auth.cookie, YouTubeMusicAuth.MUSIC_ORIGIN)?.let {
                put("Authorization", it)
            }
            put("X-Goog-AuthUser", auth.authUser.ifBlank { "0" })
            auth.pageId?.takeIf { it.isNotBlank() }?.let { put("X-Goog-PageId", it) }
        } else {
            put("Cookie", "SOCS=CAI; CONSENT=YES+1")
        }
        if (!effectiveVisitor.isNullOrBlank()) put("X-Goog-Visitor-Id", effectiveVisitor)
    }

    /**
     * Deliberately omits hardcoded `gl` so YouTube Music ranks by the listener's
     * current IP region (matching music.youtube.com in the browser) and signed-in
     * account preferences when authenticated.
     */
    private fun remixContext(visitorData: String? = cachedVisitorData, includeAuth: Boolean = true): JSONObject {
        val auth = if (includeAuth) YouTubeMusicAuth.session else null
        val version = effectiveClientVersion(auth)
        val effectiveVisitor = auth?.visitorData?.takeIf { it.isNotBlank() } ?: visitorData
        return JSONObject()
            .put(
                "client",
                JSONObject()
                    .put("clientName", "WEB_REMIX")
                    .put("clientVersion", version)
                    .put("hl", deviceHl())
                    .apply { effectiveVisitor?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) } }
            )
            .put(
                "user",
                JSONObject()
                    .put("lockedSafetyMode", false)
                    .apply {
                        if (auth != null) {
                            val onBehalf = auth.pageId?.takeIf { it.isNotBlank() } ?: auth.dataSyncId?.takeIf { it.isNotBlank() }
                            if (!onBehalf.isNullOrBlank()) {
                                put("onBehalfOfUser", onBehalf)
                            }
                        }
                    }
            )
            .put("request", JSONObject().put("useSsl", true))
    }

    private suspend fun ensureVisitorData(): String? {
        val now = System.currentTimeMillis()
        cachedVisitorData?.takeIf { it.isNotBlank() && now - visitorFetchedAtMs < VISITOR_TTL_MS }?.let {
            return it
        }
        return withContext(Dispatchers.IO) {
            var foundVisitor: String? = null
            var foundVersion: String? = null
            runCatching {
                val req = Request.Builder()
                    .url("https://music.youtube.com/")
                    .header("User-Agent", WEB_UA)
                    .header("Accept", "text/html")
                    .header("Cookie", "SOCS=CAI; CONSENT=YES+1")
                    .build()
                MusicHttpClient.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    foundVisitor = visitorDataRegex.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.length > 8 }
                    foundVersion = clientVersionRegex.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.startsWith("1.") }
                }
            }
            if (foundVersion != null) cachedClientVersion = foundVersion
            if (foundVisitor != null) {
                cachedVisitorData = foundVisitor
                visitorFetchedAtMs = System.currentTimeMillis()
            }
            foundVisitor ?: cachedVisitorData
        }
    }

    private fun refreshLiveChipParams(json: JSONObject) {
        val chips = mutableListOf<JSONObject>()
        collect(json, "chipCloudChipRenderer", chips)
        for (chip in chips) {
            val label = runsText(chip.optJSONObject("text")).trim().lowercase()
            val param = chip.optJSONObject("navigationEndpoint")
                ?.optJSONObject("searchEndpoint")
                ?.optString("params", "")
                .orEmpty()
                .trim()
            if (param.isBlank()) continue
            when (label) {
                "songs" -> liveSongsParams = param
                "videos" -> liveVideosParams = param
            }
        }
    }

    private suspend fun postJson(
        url: String,
        body: JSONObject,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        maxRetries: Int = 1
    ): JSONObject? {
        val attempts = 1 + maxRetries.coerceAtLeast(0)
        for (attempt in 0 until attempts) {
            val client = if (attempt >= 1) MusicHttpClient.dohClient else MusicHttpClient.client
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .post(body.toString().toRequestBody(JSON_MEDIA))
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }
            try {
                client.newCall(builder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string()
                        if (!raw.isNullOrBlank()) return JSONObject(raw)
                    } else {
                        Log.w(TAG, "InnerTube HTTP ${resp.code} attempt=${attempt + 1}/$attempts")
                        if (resp.code !in setOf(408, 429, 500, 502, 503, 504)) return null
                    }
                }
            } catch (e: IOException) {
                Log.w(TAG, "InnerTube IO failure attempt=${attempt + 1}/$attempts: ${e.javaClass.simpleName}")
            } catch (e: Exception) {
                Log.w(TAG, "InnerTube parse/error: ${e.javaClass.simpleName}")
                return null
            }
            if (attempt < attempts - 1) delay(250L * (attempt + 1))
        }
        return null
    }

    private fun collect(node: Any?, key: String, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(key)?.let { out.add(it) }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == key) continue
                    collect(node.opt(k), key, out)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), key, out)
        }
    }

    private fun runsText(obj: JSONObject?): String {
        val runs = obj?.optJSONArray("runs") ?: return obj?.optString("simpleText", "").orEmpty()
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        return sb.toString().trim()
    }

    private fun columnRuns(column: JSONObject?): List<String> {
        val renderer = column?.optJSONObject("musicResponsiveListItemFlexColumnRenderer") ?: return emptyList()
        val text = renderer.optJSONObject("text") ?: return emptyList()
        val runs = text.optJSONArray("runs") ?: return listOfNotNull(text.optString("simpleText", "").takeIf { it.isNotBlank() })
        val out = mutableListOf<String>()
        for (i in 0 until runs.length()) {
            val t = runs.optJSONObject(i)?.optString("text", "").orEmpty().trim()
            if (t.isNotEmpty()) out.add(t)
        }
        return out
    }

    private fun findVideoId(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf { it.length == 11 }?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) {
                    findVideoId(node.opt(keys.next()))?.let { return it }
                }
            }
            is JSONArray -> for (i in 0 until node.length()) findVideoId(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun musicVideoType(item: JSONObject): String {
        val out = mutableListOf<JSONObject>()
        collect(item, "watchEndpointMusicConfig", out)
        return out.firstOrNull()?.optString("musicVideoType", "").orEmpty()
    }

    private fun bestThumbnail(videoId: String, thumbnails: MutableList<JSONObject>): String {
        // Prefer real square lh3.googleusercontent.com / YT Music artwork over 4:3 letterboxed
        // i.ytimg.com/vi/<id>/hqdefault.jpg so covers fill square frames without black bars.
        var bestSquareUrl = ""
        var bestSquareWidth = 0
        var bestAnyUrl = ""
        var bestAnyWidth = 0
        for (t in thumbnails) {
            val arr = t.optJSONArray("thumbnails") ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val w = o.optInt("width", 0)
                val h = o.optInt("height", 0)
                val u = o.optString("url", "")
                if (u.isBlank()) continue
                val normalized = upgradeYtThumbUrl(u)
                val isSquare = w > 0 && h > 0 && kotlin.math.abs(w - h) <= (maxOf(w, h) * 0.08f)
                if (isSquare && w >= bestSquareWidth) {
                    bestSquareWidth = w
                    bestSquareUrl = normalized
                }
                if (w >= bestAnyWidth) {
                    bestAnyWidth = w
                    bestAnyUrl = normalized
                }
            }
        }
        if (bestSquareUrl.isNotBlank()) return bestSquareUrl
        if (bestAnyUrl.isNotBlank() && !bestAnyUrl.contains("/hqdefault.jpg")) return bestAnyUrl
        if (videoId.length == 11) return "https://i.ytimg.com/vi/$videoId/sddefault.jpg"
        return bestAnyUrl
    }

    private fun upgradeYtThumbUrl(url: String): String {
        // Upscale tiny googleusercontent square thumbnails (e.g. w120-h120) to crisp 544x544.
        val clean = url.trim().let { if (it.startsWith("//")) "https:$it" else it }
        return if (clean.contains("googleusercontent.com", ignoreCase = true)) {
            clean.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
                .replace(Regex("=s\\d+"), "=s544")
        } else clean
    }

    private fun thumbnailUrlFor(item: JSONObject, videoId: String): String {
        val holders = mutableListOf<JSONObject>()
        item.opt("thumbnail")?.let { collect(it, "musicThumbnailRenderer", holders) }
        val thumbs = mutableListOf<JSONObject>()
        for (h in holders) {
            h.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                thumbs.add(JSONObject().put("thumbnails", arr))
            }
        }
        return bestThumbnail(videoId, thumbs)
    }

    /** Parses `mm:ss` or `h:mm:ss`. Returns 0 when not a duration. */
    fun parseDurationSeconds(text: String): Long {
        val clean = text.trim()
        if (clean.isEmpty()) return 0L
        val parts = clean.split(":")
        if (parts.size !in 2..3) return 0L
        val nums = parts.map { it.trim().toLongOrNull() ?: return 0L }
        return when (nums.size) {
            2 -> nums[0] * 60 + nums[1]
            3 -> nums[0] * 3600 + nums[1] * 60 + nums[2]
            else -> 0L
        }
    }

    private val durationRegex = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")

    private val ytContentTypeLabels = setOf(
        "song", "video", "single", "ep", "album", "playlist", "artist", "profile", "chart",
        "podcast", "episode", "podcast episode", "live", "mix", "radio", "upload",
        "music video", "lyric video", "audio", "deluxe", "compilation", "released"
    )
    private val ytStatsRegex = Regex(
        "^[\\d.,]+\\s*[KMB]?\\s*(views|plays|subscribers|monthly audience)$",
        RegexOption.IGNORE_CASE
    )
    private val ytCountExtractRegex = Regex(
        "^([\\d.,]+)\\s*([KMB])?\\s*(views|plays)$",
        RegexOption.IGNORE_CASE
    )
    private val ytYearRegex = Regex("^(19[5-9]\\d|20[0-3]\\d)$")
    private val ytSeparatorChars = setOf('•', '·', '|', ',', '&', '/')

    /** Parses play/view strings such as "12M plays", "1.4B views", "520K plays", "12,345 views". */
    fun parsePlayCount(text: String): Long {
        val match = ytCountExtractRegex.find(text.trim()) ?: return -1L
        val number = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return -1L
        val multiplier = when (match.groupValues[2].uppercase()) {
            "K" -> 1_000.0
            "M" -> 1_000_000.0
            "B" -> 1_000_000_000.0
            else -> 1.0
        }
        return (number * multiplier).toLong().takeIf { it >= 0L } ?: -1L
    }

    private fun isSeparatorText(text: String): Boolean {
        val t = text.trim()
        return t.isEmpty() || t.all { it in ytSeparatorChars || it.isWhitespace() }
    }

    private fun browsePageType(run: JSONObject): String =
        run.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType", "")
            .orEmpty()

    private fun browseIdOf(run: JSONObject): String =
        run.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId", "")
            .orEmpty()

    private data class ParsedSongMeta(
        val artist: String,
        val artistId: String,
        val album: String,
        val albumId: String,
        val durationSec: Long,
        val releaseYear: String,
        val playCount: Long
    )

    private fun columnRunObjects(column: JSONObject?): List<JSONObject> {
        val renderer = column?.optJSONObject("musicResponsiveListItemFlexColumnRenderer") ?: return emptyList()
        val runs = renderer.optJSONObject("text")?.optJSONArray("runs") ?: return emptyList()
        return buildList {
            for (i in 0 until runs.length()) {
                runs.optJSONObject(i)?.let(::add)
            }
        }
    }

    private fun parseFixedDuration(item: JSONObject): Long {
        val fixed = item.optJSONArray("fixedColumns") ?: return 0L
        for (i in 0 until fixed.length()) {
            val textObj = fixed.optJSONObject(i)
                ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                ?.optJSONObject("text")
            val text = runsText(textObj).trim()
            if (durationRegex.matches(text)) return parseDurationSeconds(text)
        }
        return 0L
    }

    /**
     * Parses YouTube Music song metadata runs into artist names, artistId, album,
     * albumId, duration, release year, and play count while never letting content-type
     * labels, view counts, durations, or years leak into the artist field.
     */
    private fun parseRichMeta(item: JSONObject): ParsedSongMeta {
        val columns = item.optJSONArray("flexColumns")
        val metaRuns = mutableListOf<JSONObject>()
        val rawTextRuns = mutableListOf<String>()
        if (columns != null) {
            for (i in 1 until columns.length()) {
                val col = columns.optJSONObject(i)
                val objs = columnRunObjects(col)
                if (objs.isNotEmpty()) metaRuns.addAll(objs)
                rawTextRuns.addAll(columnRuns(col))
            }
        }

        val artists = mutableListOf<String>()
        var artistId = ""
        var album = ""
        var albumId = ""
        var durationSec = parseFixedDuration(item)
        var releaseYear = ""
        var playCount = -1L
        val unannotated = mutableListOf<String>()

        for (run in metaRuns) {
            val text = run.optString("text", "").trim()
            if (isSeparatorText(text)) continue
            val lower = text.lowercase()
            val pageType = browsePageType(run)
            val bId = browseIdOf(run)

            when {
                pageType == "MUSIC_PAGE_TYPE_ARTIST" || (bId.startsWith("UC") && pageType.isEmpty()) -> {
                    if (lower !in ytContentTypeLabels && !ytStatsRegex.matches(text)) {
                        artists.add(text)
                        if (artistId.isBlank() && bId.isNotBlank()) artistId = bId
                    }
                }
                pageType == "MUSIC_PAGE_TYPE_ALBUM" || bId.startsWith("MPRE") -> {
                    if (album.isBlank() && lower !in ytContentTypeLabels) {
                        album = text
                        albumId = bId
                    }
                }
                durationRegex.matches(text) -> {
                    durationSec = parseDurationSeconds(text)
                }
                ytStatsRegex.matches(text) -> {
                    val parsed = parsePlayCount(text)
                    if (parsed >= 0L) playCount = parsed
                }
                ytYearRegex.matches(text) -> {
                    if (releaseYear.isBlank()) releaseYear = text
                }
                lower in ytContentTypeLabels -> Unit
                else -> {
                    unannotated.add(text)
                }
            }
        }

        // Fallback when YouTube omits browseEndpoint pageType annotations (or in simple fixtures).
        if (artists.isEmpty()) {
            val (fallbackArtist, fallbackDur) = parseSearchMetaRuns(
                if (unannotated.isNotEmpty()) unannotated else rawTextRuns
            )
            if (durationSec <= 0L) durationSec = fallbackDur
            if (releaseYear.isBlank()) {
                releaseYear = unannotated.firstOrNull { ytYearRegex.matches(it) }.orEmpty()
            }
            val cleanedArtist = fallbackArtist
                .split(Regex("\\s*[•·|]\\s*"))
                .map { it.trim() }
                .firstOrNull {
                    it.isNotBlank() &&
                        it.lowercase() !in ytContentTypeLabels &&
                        !durationRegex.matches(it) &&
                        !ytStatsRegex.matches(it) &&
                        !ytYearRegex.matches(it)
                }
                .orEmpty()
                .ifBlank { "Unknown Artist" }
            return ParsedSongMeta(cleanedArtist, artistId, album, albumId, durationSec, releaseYear, playCount)
        }

        // Check simpleText-only runs for duration/plays if not found above.
        if (durationSec <= 0L || playCount < 0L) {
            for (raw in rawTextRuns) {
                val t = raw.trim()
                if (durationSec <= 0L && durationRegex.matches(t)) durationSec = parseDurationSeconds(t)
                if (playCount < 0L && ytStatsRegex.matches(t)) {
                    val p = parsePlayCount(t)
                    if (p >= 0L) playCount = p
                }
            }
        }

        val joinedArtists = artists.distinctBy { it.lowercase() }.joinToString(", ").ifBlank { "Unknown Artist" }
        return ParsedSongMeta(joinedArtists, artistId, album, albumId, durationSec, releaseYear, playCount)
    }

    /**
     * Parses YouTube Music metadata runs into artist text + duration seconds.
     * Strips content-type labels ("Song", "Video") and view/play counters so they
     * never become artist or album names.
     */
    fun parseSearchMetaRuns(runs: List<String>): Pair<String, Long> {
        var durationSec = 0L
        val kept = mutableListOf<String>()
        for (raw in runs) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (durationRegex.matches(t)) {
                durationSec = parseDurationSeconds(t)
                continue
            }
            if (ytStatsRegex.matches(t)) continue
            if (ytYearRegex.matches(t)) continue
            if (t.all { it in "•·|" }) continue
            if (kept.isEmpty() && t.lowercase() in ytContentTypeLabels) continue
            kept.add(raw)
        }
        val artist = kept.joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim(',')
            .trim()
        return artist.ifBlank { "Unknown Artist" } to durationSec
    }

    private fun isSongLike(item: JSONObject): Boolean {
        val type = musicVideoType(item)
        return type == "MUSIC_VIDEO_TYPE_ATV" || type == "MUSIC_VIDEO_TYPE_OMV"
    }

    private fun parseResponsiveSong(item: JSONObject): MusicTrack? {
        val videoType = musicVideoType(item)
        if (videoType.equals("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", ignoreCase = true)) return null
        val videoId = item.optJSONObject("playlistItemData")?.optString("videoId", "")
            ?.takeIf { it.length == 11 }
            ?: findVideoId(item) ?: return null
        val columns = item.optJSONArray("flexColumns")
        val title = columns?.optJSONObject(0)?.let { columnRuns(it).joinToString(" ").trim() }.orEmpty()
        if (title.isBlank()) return null
        val meta = parseRichMeta(item)
        return MusicTrack(
            id = videoId,
            source = MusicSource.YTMUSIC,
            title = title,
            artist = meta.artist,
            album = meta.album,
            albumId = meta.albumId,
            artistId = meta.artistId,
            artworkUrl = thumbnailUrlFor(item, videoId),
            durationSec = meta.durationSec,
            releaseYear = meta.releaseYear,
            availableBitrates = AVAILABLE_BITRATES,
            supports320 = false,
            musicVideoType = videoType,
            playCount = meta.playCount
        )
    }

    /** Extracts a search continuation token from `continuations[].nextContinuationData` or `continuationItemRenderer`. */
    fun parseContinuationToken(json: JSONObject): String? {
        val nextData = mutableListOf<JSONObject>()
        collect(json, "nextContinuationData", nextData)
        nextData.firstOrNull()?.optString("continuation", "")?.takeIf { it.isNotBlank() }?.let { return it }

        val contRenderers = mutableListOf<JSONObject>()
        collect(json, "continuationItemRenderer", contRenderers)
        for (renderer in contRenderers) {
            val endpoint = renderer.optJSONObject("continuationEndpoint") ?: continue
            endpoint.optJSONObject("continuationCommand")
                ?.optString("token", "")
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
            val commands = endpoint.optJSONObject("commandExecutorCommand")?.optJSONArray("commands")
            if (commands != null) {
                for (i in 0 until commands.length()) {
                    commands.optJSONObject(i)
                        ?.optJSONObject("continuationCommand")
                        ?.optString("token", "")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { return it }
                }
            }
        }
        return null
    }

    /** Parses `music/get_search_suggestions` response into clean distinct query strings. */
    fun parseSearchSuggestions(json: JSONObject, limit: Int = 8): List<String> {
        val renderers = mutableListOf<JSONObject>()
        val sections = mutableListOf<JSONObject>()
        collect(json, "searchSuggestionsSectionRenderer", sections)
        if (sections.isNotEmpty()) {
            sections.forEach { section ->
                collect(section.opt("contents"), "searchSuggestionRenderer", renderers)
            }
        } else {
            collect(json, "searchSuggestionRenderer", renderers)
        }
        val raw = renderers.mapNotNull { renderer ->
            val fromEndpoint = renderer.optJSONObject("navigationEndpoint")
                ?.optJSONObject("searchEndpoint")
                ?.optString("query", "")
                .orEmpty()
                .trim()
            val fromRuns = runsText(renderer.optJSONObject("suggestion")).trim()
            fromEndpoint.ifBlank { fromRuns }.takeIf { it.isNotBlank() }
        }
        return MusicSearchIntelligence.cleanSuggestions(raw, limit)
    }

    /** Parses the real `Trending` song shelf from `FEmusic_explore` browse JSON. */
    fun parseExploreTrending(json: JSONObject, limit: Int = 20): List<MusicTrack> {
        val shelves = mutableListOf<JSONObject>()
        collect(json.opt("contents"), "musicCarouselShelfRenderer", shelves)
        collect(json.opt("contents"), "musicShelfRenderer", shelves)

        fun shelfTitle(shelf: JSONObject): String {
            val header = shelf.optJSONObject("header")
                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                ?.optJSONObject("title")
                ?: shelf.optJSONObject("title")
            return runsText(header)
        }

        val trendingShelf = shelves.firstOrNull { shelfTitle(it).contains("trending", ignoreCase = true) }
        val renderers = mutableListOf<JSONObject>()
        if (trendingShelf != null) {
            collect(trendingShelf.opt("contents"), "musicResponsiveListItemRenderer", renderers)
        } else {
            for (shelf in shelves) {
                collect(shelf.opt("contents"), "musicResponsiveListItemRenderer", renderers)
                if (renderers.isNotEmpty()) break
            }
        }
        val out = mutableListOf<MusicTrack>()
        val seen = mutableSetOf<String>()
        for (item in renderers) {
            val track = parseResponsiveSong(item) ?: continue
            if (seen.add(track.stableKey)) out.add(track)
            if (out.size >= limit) break
        }
        return MusicSearchIntelligence.deduplicateTracks(out).take(limit)
    }

    private fun parseCardShelfTopSong(json: JSONObject): MusicTrack? {
        val cards = mutableListOf<JSONObject>()
        collect(json.opt("contents"), "musicCardShelfRenderer", cards)
        val card = cards.firstOrNull() ?: return null
        val title = runsText(card.optJSONObject("title")).trim()
        if (title.isBlank()) return null
        val videoId = card.optJSONObject("title")
            ?.optJSONArray("runs")
            ?.optJSONObject(0)
            ?.optJSONObject("navigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optString("videoId", "")
            ?.takeIf { it.length == 11 }
            ?: card.optJSONObject("buttons")
                ?.let { findVideoId(it) }
            ?: findVideoId(card.optJSONObject("onTap"))
            ?: return null
        val subRuns = card.optJSONObject("subtitle")?.optJSONArray("runs")
        val artists = mutableListOf<String>()
        var artistId = ""
        var durationSec = 0L
        var cardType = ""
        if (subRuns != null) {
            for (i in 0 until subRuns.length()) {
                val run = subRuns.optJSONObject(i) ?: continue
                val t = run.optString("text", "").trim()
                if (t.isEmpty() || isSeparatorText(t)) continue
                val lower = t.lowercase()
                val pt = browsePageType(run)
                val bId = browseIdOf(run)
                if (i == 0 && lower in setOf("artist", "album", "playlist", "profile", "podcast", "episode", "single", "ep", "channel")) {
                    return null
                }
                when {
                    lower == "song" -> cardType = "MUSIC_VIDEO_TYPE_ATV"
                    lower == "video" || lower == "music video" -> cardType = "MUSIC_VIDEO_TYPE_OMV"
                    pt == "MUSIC_PAGE_TYPE_ARTIST" || (bId.startsWith("UC") && pt.isEmpty()) -> {
                        artists.add(t)
                        if (artistId.isBlank()) artistId = bId
                    }
                    durationRegex.matches(t) -> durationSec = parseDurationSeconds(t)
                    lower in ytContentTypeLabels || ytStatsRegex.matches(t) -> Unit
                    else -> if (artists.isEmpty()) artists.add(t)
                }
            }
        }
        val thumbs = mutableListOf<JSONObject>()
        card.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { arr -> thumbs.add(JSONObject().put("thumbnails", arr)) }
        val resolvedType = cardType.ifBlank { musicVideoType(card) }.ifBlank { "MUSIC_VIDEO_TYPE_OMV" }
        return MusicTrack(
            id = videoId,
            source = MusicSource.YTMUSIC,
            title = title,
            artist = artists.distinctBy { it.lowercase() }.joinToString(", ").ifBlank { "Unknown Artist" },
            artistId = artistId,
            artworkUrl = bestThumbnail(videoId, thumbs),
            durationSec = durationSec,
            availableBitrates = AVAILABLE_BITRATES,
            musicVideoType = resolvedType
        )
    }

    fun parseSearchItems(json: JSONObject, limit: Int = 20, preserveOrder: Boolean = false): List<MusicTrack> {
        val renderers = mutableListOf<JSONObject>()
        collect(json.opt("contents"), "musicResponsiveListItemRenderer", renderers)
        collect(json.opt("continuationContents"), "musicResponsiveListItemRenderer", renderers)
        val parsed = mutableListOf<Pair<Int, MusicTrack>>()
        val seen = mutableSetOf<String>()
        parseCardShelfTopSong(json)?.let { top ->
            if (seen.add(top.stableKey)) parsed.add(-1 to top)
        }
        for (item in renderers) {
            val track = parseResponsiveSong(item) ?: continue
            if (!seen.add(track.stableKey)) continue
            val priority = if (preserveOrder) 0 else when (track.musicVideoType.uppercase()) {
                "MUSIC_VIDEO_TYPE_ATV" -> 0
                "MUSIC_VIDEO_TYPE_OMV" -> 1
                "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC" -> 1
                "MUSIC_VIDEO_TYPE_UGC" -> 3
                else -> 2
            }
            parsed.add(priority to track)
        }
        val ordered = if (preserveOrder) parsed.map { it.second } else parsed.sortedBy { it.first }.map { it.second }
        // Deduplicate ONLY by videoId (stableKey) here so distinct collaborations
        // (e.g. "Jalebi Baby" solo vs "Jalebi Baby" feat. Jason Derulo) survive into the ranker.
        return ordered.take(limit)
    }

    private fun parsePanelItems(json: JSONObject, seedVideoId: String, limit: Int): List<MusicTrack> {
        val panels = mutableListOf<JSONObject>()
        collect(json.opt("contents"), "playlistPanelVideoRenderer", panels)
        val out = mutableListOf<MusicTrack>()
        val seen = mutableSetOf<String>(seedVideoId)
        for (item in panels) {
            val videoId = item.optString("videoId", "").takeIf { it.length == 11 } ?: continue
            if (!seen.add(videoId)) continue
            val title = runsText(item.optJSONObject("title"))
            if (title.isBlank()) continue
            val byline = runsText(item.optJSONObject("longBylineText")).ifBlank { runsText(item.optJSONObject("shortBylineText")) }
            val bylineParts = byline.split(" • ", " · ")
                .map { it.trim() }
                .filter { it.isNotEmpty() && it.lowercase() !in ytContentTypeLabels && !ytStatsRegex.matches(it) }
            val artist = bylineParts.firstOrNull().orEmpty().ifBlank { "Unknown Artist" }
            val durText = item.optJSONObject("lengthText")?.optString("simpleText", "").orEmpty()
            val durationSec = parseDurationSeconds(durText)
            val thumbs = mutableListOf<JSONObject>()
            item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                thumbs.add(JSONObject().put("thumbnails", arr))
            }
            out.add(
                MusicTrack(
                    id = videoId,
                    source = MusicSource.YTMUSIC,
                    title = title,
                    artist = artist,
                    artworkUrl = bestThumbnail(videoId, thumbs),
                    durationSec = durationSec,
                    availableBitrates = AVAILABLE_BITRATES
                )
            )
            if (out.size >= limit) break
        }
        return out
    }

    /** Filtered YouTube Music search page with continuation token and failure status. */
    suspend fun searchPage(
        query: String,
        params: String? = FILTER_SONGS,
        limit: Int = 25
    ): YouTubeSearchPage = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext YouTubeSearchPage(emptyList(), null, success = true)
        val effectiveParams = when (params) {
            FILTER_SONGS -> liveSongsParams
            FILTER_VIDEOS -> liveVideosParams
            else -> params
        }
        val authFlag = if (YouTubeMusicAuth.session != null) "1" else "0"
        val hl = deviceHl()
        val cacheKey = "search|$authFlag|$hl|${effectiveParams.orEmpty()}|${clean.lowercase()}|$limit"
        searchCache.get(cacheKey)?.let { return@withContext it }

        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("query", clean)
            .apply { if (!effectiveParams.isNullOrBlank()) put("params", effectiveParams) }
        val json = postJson(
            "$MUSIC_BASE/search?prettyPrint=false&hl=$hl",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext YouTubeSearchPage(emptyList(), null, success = false)

        runCatching { refreshLiveChipParams(json) }
        val tracks = runCatching { parseSearchItems(json, limit, preserveOrder = true) }.getOrDefault(emptyList())
        val cver = effectiveClientVersion(YouTubeMusicAuth.session)
        Log.i(
            TAG,
            "search q=\"$clean\" signedIn=${authFlag == "1"} cver=$cver raw=${tracks.size} top3=${tracks.take(3).map { "${it.title} — ${it.artist}" }}"
        )
        val continuation = runCatching { parseContinuationToken(json) }.getOrNull()
        val page = YouTubeSearchPage(tracks = tracks, continuation = continuation, success = true)
        if (tracks.isNotEmpty() || continuation != null) {
            searchCache.put(cacheKey, page)
        }
        page
    }

    /** Fetches the next page of YouTube Music search results using a continuation token. */
    suspend fun searchContinuation(token: String, limit: Int = 25): YouTubeSearchPage =
        withContext(Dispatchers.IO) {
            val clean = token.trim()
            if (clean.isBlank()) return@withContext YouTubeSearchPage(emptyList(), null, success = true)
            val cacheKey = "cont|$clean|$limit"
            searchCache.get(cacheKey)?.let { return@withContext it }

            val visitorData = ensureVisitorData()
            val hl = deviceHl()
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val body = JSONObject()
                .put("context", remixContext(visitorData))
                .put("continuation", clean)
            val json = postJson(
                "$MUSIC_BASE/search?ctoken=$encoded&continuation=$encoded&type=next&prettyPrint=false&hl=$hl",
                body,
                WEB_UA,
                remixHeaders(visitorData)
            ) ?: return@withContext YouTubeSearchPage(emptyList(), null, success = false)

            val tracks = runCatching { parseSearchItems(json, limit, preserveOrder = true) }.getOrDefault(emptyList())
            val nextToken = runCatching { parseContinuationToken(json) }.getOrNull()
                ?.takeIf { it != clean }
            val page = YouTubeSearchPage(tracks = tracks, continuation = nextToken, success = true)
            if (tracks.isNotEmpty()) searchCache.put(cacheKey, page)
            page
        }

    /** Real YouTube Music typeahead suggestions for a partial or misspelled query. */
    suspend fun getSearchSuggestions(query: String, limit: Int = 8): List<String> =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isBlank()) return@withContext emptyList()
            val authFlag = if (YouTubeMusicAuth.session != null) "1" else "0"
            val hl = deviceHl()
            val cacheKey = "sug|$authFlag|$hl|${clean.lowercase()}|$limit"
            suggestionCache.get(cacheKey)?.let { return@withContext it }

            val visitorData = ensureVisitorData()
            val body = JSONObject()
                .put("context", remixContext(visitorData))
                .put("input", clean)
            val json = postJson(
                "$MUSIC_BASE/music/get_search_suggestions?prettyPrint=false&hl=$hl",
                body,
                WEB_UA,
                remixHeaders(visitorData),
                maxRetries = 0
            ) ?: return@withContext emptyList()

            val suggestions = runCatching { parseSearchSuggestions(json, limit) }.getOrDefault(emptyList())
            if (suggestions.isNotEmpty()) suggestionCache.put(cacheKey, suggestions)
            suggestions
        }

    /** Real Trending shelf from YouTube Music's `FEmusic_explore` feed. */
    suspend fun getExploreTrending(limit: Int = 20): List<MusicTrack> = withContext(Dispatchers.IO) {
        val authFlag = if (YouTubeMusicAuth.session != null) "1" else "0"
        val cacheKey = "explore_trending|$authFlag|$limit"
        exploreCache.get(cacheKey)?.let { return@withContext it }

        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("browseId", "FEmusic_explore")
        val json = postJson(
            "$MUSIC_BASE/browse?prettyPrint=false",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext emptyList()

        val tracks = runCatching { parseExploreTrending(json, limit) }.getOrDefault(emptyList())
        if (tracks.isNotEmpty()) exploreCache.put(cacheKey, tracks)
        tracks
    }

    /** Personalized tracks from the signed-in user's YouTube Music `FEmusic_home` feed. */
    suspend fun getSignedInHomeTracks(limit: Int = 24): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (YouTubeMusicAuth.session == null) return@withContext emptyList()
        val cacheKey = "signed_home|$limit"
        exploreCache.get(cacheKey)?.let { return@withContext it }

        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("browseId", "FEmusic_home")
        val json = postJson(
            "$MUSIC_BASE/browse?prettyPrint=false",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext emptyList()

        val tracks = runCatching { parseSearchItems(json, limit = limit, preserveOrder = true) }.getOrDefault(emptyList())
        if (tracks.isNotEmpty()) exploreCache.put(cacheKey, tracks)
        tracks
    }

    /** Signed-in user's real YouTube Music Liked Songs (`VLLM` / `FEmusic_liked_videos`). */
    suspend fun getSignedInLikedSongs(limit: Int = 50): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (YouTubeMusicAuth.session == null) return@withContext emptyList()
        val cacheKey = "signed_liked|$limit"
        exploreCache.get(cacheKey)?.let { return@withContext it }

        val visitorData = ensureVisitorData()
        for (browseId in listOf("VLLM", "FEmusic_liked_videos")) {
            val body = JSONObject()
                .put("context", remixContext(visitorData))
                .put("browseId", browseId)
            val json = postJson(
                "$MUSIC_BASE/browse?prettyPrint=false",
                body,
                WEB_UA,
                remixHeaders(visitorData)
            ) ?: continue
            val tracks = runCatching { parseSearchItems(json, limit = limit, preserveOrder = true) }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                exploreCache.put(cacheKey, tracks)
                return@withContext tracks
            }
        }
        emptyList()
    }

    /** Real mix playlist cards (e.g. My Supermix, Discover Mix, New Release Mix) from signed-in `FEmusic_home`. */
    suspend fun getSignedInMixPlaylists(limit: Int = 8): List<YouTubeMixCard> = withContext(Dispatchers.IO) {
        if (YouTubeMusicAuth.session == null) return@withContext emptyList()
        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("browseId", "FEmusic_home")
        val json = postJson(
            "$MUSIC_BASE/browse?prettyPrint=false",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext emptyList()

        val cards = mutableListOf<JSONObject>()
        collect(json.opt("contents"), "musicTwoRowItemRenderer", cards)
        val out = mutableListOf<YouTubeMixCard>()
        val seen = mutableSetOf<String>()
        for (card in cards) {
            val nav = card.optJSONObject("navigationEndpoint")
            val overlayPlay = card.optJSONObject("thumbnailOverlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
            val playlistId = nav?.optJSONObject("watchEndpoint")?.optString("playlistId", "").orEmpty()
                .ifBlank { nav?.optJSONObject("browseEndpoint")?.optString("browseId", "").orEmpty() }
                .ifBlank { overlayPlay?.optJSONObject("watchEndpoint")?.optString("playlistId", "").orEmpty() }
            if (playlistId.isBlank()) continue
            val isMixLike = playlistId.startsWith("RD") || playlistId.startsWith("VL") || playlistId.startsWith("PL")
            if (!isMixLike) continue
            if (!seen.add(playlistId)) continue
            val title = runsText(card.optJSONObject("title")).trim()
            if (title.isBlank()) continue
            val subtitle = runsText(card.optJSONObject("subtitle")).trim()
            val thumbs = mutableListOf<JSONObject>()
            card.optJSONObject("thumbnailRenderer")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
                ?.let { arr -> thumbs.add(JSONObject().put("thumbnails", arr)) }
            out.add(
                YouTubeMixCard(
                    playlistId = playlistId,
                    title = title,
                    subtitle = subtitle.ifBlank { "YouTube Music Mix" },
                    artworkUrl = bestThumbnail("", thumbs)
                )
            )
            if (out.size >= limit) break
        }
        out
    }

    /** Loads playable tracks for a YouTube Music playlist / mix ID. */
    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 30): List<MusicTrack> = withContext(Dispatchers.IO) {
        val clean = playlistId.trim()
        if (clean.isBlank()) return@withContext emptyList()
        val visitorData = ensureVisitorData()
        // RDCLAK*, RDTMAK*, RDAMPL*, VL*, and PL* are browseable playlists; only plain RD<vid> uses /next.
        val isBrowsePlaylist = clean.startsWith("VL") ||
            clean.startsWith("PL") ||
            clean.startsWith("RDCLAK") ||
            clean.startsWith("RDTMAK") ||
            clean.startsWith("RDAMPL")
        if (isBrowsePlaylist) {
            val browseId = if (clean.startsWith("VL")) clean else "VL$clean"
            val body = JSONObject()
                .put("context", remixContext(visitorData))
                .put("browseId", browseId)
            val json = postJson("$MUSIC_BASE/browse?prettyPrint=false", body, WEB_UA, remixHeaders(visitorData))
            val browsed = json?.let { runCatching { parseSearchItems(it, limit, preserveOrder = true) }.getOrDefault(emptyList()) }.orEmpty()
            if (browsed.isNotEmpty()) return@withContext browsed
        }
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("playlistId", clean.removePrefix("VL"))
        val json = postJson("$MUSIC_BASE/next?prettyPrint=false", body, WEB_UA, remixHeaders(visitorData))
            ?: return@withContext emptyList()
        runCatching { parsePanelItems(json, "", limit) }.getOrDefault(emptyList())
    }

    /** Listening history tracks from the signed-in user's YouTube Music `FEmusic_history` feed. */
    suspend fun getSignedInHistory(limit: Int = 25): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (YouTubeMusicAuth.session == null) return@withContext emptyList()
        val cacheKey = "signed_history|$limit"
        exploreCache.get(cacheKey)?.let { return@withContext it }

        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("browseId", "FEmusic_history")
        val json = postJson(
            "$MUSIC_BASE/browse?prettyPrint=false",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext emptyList()

        val tracks = runCatching { parseSearchItems(json, limit = limit, preserveOrder = true) }.getOrDefault(emptyList())
        if (tracks.isNotEmpty()) exploreCache.put(cacheKey, tracks)
        tracks
    }

    suspend fun searchTrendingByLanguage(language: String, limit: Int = 15): List<MusicTrack> =
        searchSongs("top ${language.trim()} songs", limit = limit)

    suspend fun searchNewReleases(language: String, year: Int = 2026, limit: Int = 15): List<MusicTrack> =
        searchSongs("new ${language.trim()} songs $year", limit = limit)

    suspend fun searchSoundtracksAndBgm(language: String, limit: Int = 15): List<MusicTrack> =
        searchSongs("${language.trim()} BGM soundtrack", limit = limit)

    suspend fun searchRegionalPopular(language: String, limit: Int = 15): List<MusicTrack> =
        searchSongs("popular ${language.trim()} songs", limit = limit)

    suspend fun searchSongs(query: String, limit: Int = 20): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val analysis = MusicSearchIntelligence.analyzeQuery(query)
        val primary = searchPage(analysis.networkQuery, params = FILTER_SONGS, limit = maxOf(limit, 25))
        var ranked = MusicSearchIntelligence.rankAndFilter(primary.tracks, query)
        if (ranked.isEmpty()) {
            for (fallback in analysis.fallbackQueries.take(1)) {
                val fbPage = searchPage(fallback, params = FILTER_SONGS, limit = maxOf(limit, 20))
                ranked = MusicSearchIntelligence.rankAndFilter(fbPage.tracks, query)
                if (ranked.isNotEmpty()) break
            }
        }
        ranked.take(limit)
    }

    /**
     * Anonymous public watch-page `/next` response for a video id. Used only to
     * read YouTube's genuine "Most replayed" heat markers; no account or cookies.
     */
    suspend fun webNext(videoId: String): JSONObject? = withContext(Dispatchers.IO) {
        if (!Regex("[A-Za-z0-9_-]{11}").matches(videoId)) return@withContext null
        val clientVersion = "2.20260708.00.00"
        val body = JSONObject()
            .put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", clientVersion)
                        .put("hl", "en")
                        .put("gl", "IN")
                )
            )
            .put("videoId", videoId)
        postJson(
            "https://www.youtube.com/youtubei/v1/next?prettyPrint=false",
            body,
            WEB_UA,
            mapOf(
                "X-YouTube-Client-Name" to "1",
                "X-YouTube-Client-Version" to clientVersion,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )
        )
    }

    /** YouTube Music "radio" / up-next queue for a video id, excluding the seed itself. */
    suspend fun getUpNext(videoId: String, limit: Int = 30): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (videoId.length != 11) return@withContext emptyList()
        val visitorData = ensureVisitorData()
        val body = JSONObject()
            .put("context", remixContext(visitorData))
            .put("videoId", videoId)
            .put("playlistId", "RD$videoId")
        val json = postJson(
            "$MUSIC_BASE/next?prettyPrint=false",
            body,
            WEB_UA,
            remixHeaders(visitorData)
        ) ?: return@withContext emptyList()
        runCatching { parsePanelItems(json, videoId, limit) }.getOrDefault(emptyList())
    }

    /**
     * Finds the YouTube video id for an arbitrary seed song (JioSaavn/local/radio history)
     * using strict collab/version/duration matching. Returns null when nothing matches cleanly.
     */
    suspend fun matchVideoId(title: String, artist: String, durationSec: Long = 0L): String? {
        val allArtists = com.example.music.MusicMatching.artistTokens(artist).take(3).joinToString(" ")
        val query = listOf(com.example.music.MusicMatching.normalizeTitle(title).ifBlank { title }, allArtists.ifBlank { artist.substringBefore(",") })
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", true) }
            .joinToString(" ")
        if (query.isBlank()) return null
        val hits = searchSongs(query, limit = 10)
        val target = com.example.music.MusicMatching.Target(title, artist, durationSec)
        return com.example.music.MusicMatching.bestStrictMatch(hits, target, threshold = 0.85)?.id
            ?: com.example.music.MusicMatching.bestMatch(hits, target, threshold = 0.78)?.id
    }

    /**
     * Selects the highest genuine perceptual audio quality available for the requested tier.
     * - High / Medium (preferredKbps >= 128): prefer AAC >= 256 kbps if offered, else
     *   Opus (itag 251 ~160 kbps, 48 kHz) over lower-bitrate AAC (itag 140 ~128 kbps),
     *   since Opus 160 sounds substantially cleaner and fuller than AAC 128.
     * - Low (preferredKbps <= 96): pick the highest rendition <= 96 kbps (or lowest available).
     */
    fun selectAudioFormat(formats: List<YouTubeStream>, preferredKbps: Int): YouTubeStream? {
        if (formats.isEmpty()) return null
        val byKbps = formats.sortedBy { it.kbps }
        if (preferredKbps <= 96) {
            return byKbps.lastOrNull { it.kbps <= 96 } ?: byKbps.first()
        }
        val highAac = formats.filter { it.codec.equals("AAC", true) && it.kbps >= 240 }
            .maxByOrNull { it.kbps }
        if (preferredKbps >= 240 && highAac != null) return highAac

        val opusHigh = formats.filter { it.codec.equals("Opus", true) && it.kbps in 128..256 }
            .maxByOrNull { it.kbps }
        if (opusHigh != null) return opusHigh

        val bestAac = formats.filter { it.codec.equals("AAC", true) && it.kbps <= maxOf(preferredKbps, 256) }
            .maxByOrNull { it.kbps }
        if (bestAac != null) return bestAac

        return byKbps.lastOrNull { it.kbps <= maxOf(preferredKbps, 192) } ?: byKbps.last()
    }

    private fun codecForMime(mime: String): Pair<String, String> = when {
        mime.contains("opus", true) -> "Opus" to "webm"
        mime.contains("mp4a", true) || mime.contains("audio/mp4", true) -> "AAC" to "m4a"
        mime.contains("mpeg", true) -> "MP3" to "mp3"
        mime.contains("webm", true) -> "Opus" to "webm"
        else -> "Audio" to "m4a"
    }

    // A successful 1 KiB prefix doesn't establish that the recording is playable.
    // Check an actual opening window and the last window before choosing a format.
    private fun probeStream(stream: YouTubeStream): Boolean = runCatching {
        val url = stream.url
        val size = stream.contentLength.takeIf { it > 0L }
            ?: url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L }
            ?: -1L
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        YouTubeMediaTransport.headersFor(url).forEach { (k, v) -> request.header(k, v) }

        fun checkWindow(start: Long, total: Long): Long? {
            val end = start + MusicStreamWindow.requestSize(total - start) - 1L
            val req = request.header("Range", "bytes=$start-$end").build()
            return MusicHttpClient.client.newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                val okType = ct.isBlank() || ct.startsWith("audio/") || ct.startsWith("video/") ||
                    ct.startsWith("application/octet-stream")
                if ((resp.code != 200 && resp.code != 206) || !okType) {
                    Log.w(TAG, "Audio check failed code=${resp.code} itag=${stream.itag} offset=$start")
                    return@use null
                }
                val body = resp.body ?: return@use null
                val range = resp.header("Content-Range")
                if (resp.code == 206 && range?.startsWith("bytes $start-", ignoreCase = true) != true) return@use null
                val actual = if (resp.code == 200) body.contentLength()
                    else range?.substringAfter('/')?.toLongOrNull() ?: total
                if (actual <= start || (total > 0L && actual != total)) return@use null
                if (body.byteStream().read(ByteArray(256)) <= 0) return@use null
                actual
            }
        }

        val total = checkWindow(0L, size) ?: return@runCatching false
        val lastStart = (total - 1L) / MusicStreamWindow.YOUTUBE_BYTES * MusicStreamWindow.YOUTUBE_BYTES
        lastStart == 0L || checkWindow(lastStart, total) != null
    }.getOrElse { e ->
        Log.w(TAG, "Stream probe IO error: ${e.javaClass.simpleName}")
        false
    }

    /** Extracts the best audio-only HLS sub-playlist from a YouTube master `.m3u8` manifest. */
    fun extractHlsAudioPlaylistUrl(masterM3u8: String, preferredKbps: Int = 160): Pair<String, Int>? {
        val mediaLines = masterM3u8.lineSequence()
            .filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO", ignoreCase = true) }
            .toList()
        val uriRegex = Regex("URI=\"([^\"]+)\"")
        val group234 = mediaLines.firstOrNull { it.contains("GROUP-ID=\"234\"") || it.contains("/itag/234/") }
            ?.let { uriRegex.find(it)?.groupValues?.getOrNull(1) }
        val group233 = mediaLines.firstOrNull { it.contains("GROUP-ID=\"233\"") || it.contains("/itag/233/") }
            ?.let { uriRegex.find(it)?.groupValues?.getOrNull(1) }
        val fallbackAny = mediaLines.firstNotNullOfOrNull { uriRegex.find(it)?.groupValues?.getOrNull(1) }
        return if (preferredKbps <= 96) {
            group233?.let { it to 233 } ?: group234?.let { it to 234 } ?: fallbackAny?.let { it to 233 }
        } else {
            group234?.let { it to 234 } ?: group233?.let { it to 233 } ?: fallbackAny?.let { it to 234 }
        }
    }

    private fun probeHlsAudioPlaylist(masterUrl: String, userAgent: String, preferredKbps: Int): YouTubeStream? =
        runCatching {
            val masterReq = Request.Builder().url(masterUrl).header("User-Agent", userAgent).build()
            val masterBody = MusicHttpClient.client.newCall(masterReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            } ?: return@runCatching null
            val (audioUrl, itag) = extractHlsAudioPlaylistUrl(masterBody, preferredKbps) ?: return@runCatching null
            val plReq = Request.Builder().url(audioUrl).header("User-Agent", userAgent).build()
            val plBody = MusicHttpClient.client.newCall(plReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            } ?: return@runCatching null
            val segs = plBody.lineSequence().map { it.trim() }.filter { it.startsWith("http") }.toList()
            if (segs.isEmpty()) return@runCatching null
            // Verify both first and last segment are genuinely served (HTTP 200).
            val toCheck = if (segs.size > 1) listOf(segs.first(), segs.last()) else listOf(segs.first())
            for (seg in toCheck) {
                val sr = Request.Builder().url(seg).header("User-Agent", userAgent).build()
                val ok = MusicHttpClient.client.newCall(sr).execute().use { resp ->
                    resp.isSuccessful && (resp.body?.byteStream()?.read(ByteArray(64)) ?: 0) > 0
                }
                if (!ok) {
                    Log.w(TAG, "HLS segment check failed for itag=$itag")
                    return@runCatching null
                }
            }
            YouTubeStream(
                url = audioUrl,
                kbps = if (itag == 234) 130 else 48,
                codec = "AAC",
                format = "m3u8",
                itag = itag,
                isHls = true
            )
        }.getOrElse { e ->
            Log.w(TAG, "HLS probe error: ${e.javaClass.simpleName}")
            null
        }

    /** Resolves a playable audio URL (direct first; audio-only HLS fallback when direct ranges are restricted). */
    suspend fun resolveStream(
        videoId: String,
        preferredKbps: Int = 160,
        allowHls: Boolean = true
    ): YouTubeStream? = withContext(Dispatchers.IO) {
        if (videoId.length != 11) return@withContext null
        val visitorData = ensureVisitorData()
        var pendingHls: Pair<String, String>? = null
        for (spec in PLAYER_CLIENTS) {
            val clientObj = JSONObject()
                .put("clientName", spec.clientName)
                .put("clientVersion", spec.clientVersion)
                .put("hl", "en")
                .put("gl", "IN")
            spec.androidSdkVersion?.let { clientObj.put("androidSdkVersion", it) }
            spec.deviceMake?.let { clientObj.put("deviceMake", it) }
            spec.deviceModel?.let { clientObj.put("deviceModel", it) }
            spec.osName?.let { clientObj.put("osName", it) }
            spec.osVersion?.let { clientObj.put("osVersion", it) }
            if (!visitorData.isNullOrBlank()) clientObj.put("visitorData", visitorData)

            val body = JSONObject()
                .put("context", JSONObject().put("client", clientObj))
                .put("videoId", videoId)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)

            val extraHeaders = buildMap {
                put("X-YouTube-Client-Name", spec.clientId)
                put("X-YouTube-Client-Version", spec.clientVersion)
                put("X-Goog-Api-Format-Version", "1")
                if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
                spec.origin?.let {
                    put("Origin", it)
                    put("Referer", "$it/")
                }
            }
            val json = postJson(spec.endpoint, body, spec.userAgent, extraHeaders, maxRetries = 0) ?: continue
            val playability = json.optJSONObject("playabilityStatus")
            val status = playability?.optString("status", "").orEmpty()
            if (!status.equals("OK", ignoreCase = true)) {
                val reason = playability?.optString("reason", "").orEmpty()
                Log.w(TAG, "Client ${spec.clientName}/${spec.clientVersion} status=$status reason=$reason")
                continue
            }
            val streaming = json.optJSONObject("streamingData") ?: continue
            val hlsManifest = streaming.optString("hlsManifestUrl", "")
            if (allowHls && hlsManifest.isNotBlank() && pendingHls == null) {
                pendingHls = hlsManifest to spec.userAgent
            }
            val adaptive = streaming.optJSONArray("adaptiveFormats")
            if (adaptive != null) {
                val formats = mutableListOf<YouTubeStream>()
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val mime = f.optString("mimeType", "")
                    if (!mime.contains("audio", ignoreCase = true)) continue
                    val url = f.optString("url", "")
                    if (url.isBlank()) continue
                    val itag = f.optInt("itag", 0)
                    val kbps = ((f.optLong("averageBitrate", 0L).takeIf { it > 0L } ?: f.optLong("bitrate", 0L)) / 1000L).toInt()
                    if (kbps <= 0) continue
                    val (codec, format) = codecForMime(mime)
                    formats.add(YouTubeStream(url = url, kbps = kbps, codec = codec, format = format, itag = itag, contentLength = f.optLong("contentLength", -1L)))
                }
                val picked = selectAudioFormat(formats, preferredKbps)
                if (picked != null) {
                    val other = formats.filter { it.url != picked.url }
                    val alternative = selectAudioFormat(other.filter { it.codec != picked.codec }, preferredKbps)
                    val sameCodec = selectAudioFormat(other.filter { it.codec == picked.codec }, preferredKbps)
                    for (candidate in listOfNotNull(picked, alternative, sameCodec)) {
                        currentCoroutineContext().ensureActive()
                        if (!probeStream(candidate)) continue
                        Log.i(TAG, "Resolved YT direct via ${spec.clientName}/${spec.clientVersion} itag=${candidate.itag} ${candidate.kbps}kbps ${candidate.codec}")
                        return@withContext candidate
                    }
                }
            }
            if (allowHls && hlsManifest.isNotBlank()) {
                currentCoroutineContext().ensureActive()
                probeHlsAudioPlaylist(hlsManifest, spec.userAgent, preferredKbps)?.let { hlsStream ->
                    Log.i(TAG, "Resolved YT HLS via ${spec.clientName}/${spec.clientVersion} itag=${hlsStream.itag} ${hlsStream.kbps}kbps AAC")
                    return@withContext hlsStream
                }
            }
        }
        if (allowHls && pendingHls != null) {
            currentCoroutineContext().ensureActive()
            probeHlsAudioPlaylist(pendingHls.first, pendingHls.second, preferredKbps)?.let { return@withContext it }
        }
        null
    }

    /** Real language-based discovery shelves for Music Home when YouTube Music is enabled. */
    suspend fun getHomeSections(languages: List<String>, limitPerSection: Int = 12): List<MusicHomeSection> {
        val langs = languages.ifEmpty { listOf("Malayalam", "Hindi", "Tamil", "English") }
        val sections = mutableListOf<MusicHomeSection>()
        val seen = mutableSetOf<String>()
        val primary = langs.first()
        val explore = runCatching { getExploreTrending(limit = limitPerSection + 4) }.getOrDefault(emptyList())
            .filter { seen.add(it.stableKey) }
            .take(limitPerSection)
        if (explore.isNotEmpty()) {
            sections.add(
                MusicHomeSection(
                    id = "yt_trending_${primary.lowercase()}",
                    title = "Trending on YouTube Music",
                    items = explore.map { MusicBrowseItem.TrackItem(it) }
                )
            )
        } else {
            val fallback = runCatching { searchTrendingByLanguage(primary, limit = limitPerSection + 4) }.getOrDefault(emptyList())
                .filter { seen.add(it.stableKey) }
                .take(limitPerSection)
            if (fallback.isNotEmpty()) {
                sections.add(
                    MusicHomeSection(
                        id = "yt_trending_${primary.lowercase()}",
                        title = "Trending on YouTube Music",
                        items = fallback.map { MusicBrowseItem.TrackItem(it) }
                    )
                )
            }
        }
        val mixTracks = runCatching { searchNewReleases(primary, limit = limitPerSection + 4) }.getOrDefault(emptyList())
            .filter { seen.add(it.stableKey) }
            .take(limitPerSection)
        if (mixTracks.isNotEmpty()) {
            sections.add(
                MusicHomeSection(
                    id = "yt_mix_${primary.lowercase()}",
                    title = "Fresh on YouTube Music",
                    items = mixTracks.map { MusicBrowseItem.TrackItem(it) }
                )
            )
        }
        return sections
    }
}
