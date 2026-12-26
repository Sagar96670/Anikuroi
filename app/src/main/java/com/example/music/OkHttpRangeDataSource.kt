package com.example.music

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.example.data.network.MusicHttpClient
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Shared OkHttp client identity helper for YouTube Music / googlevideo.com streams.
 *
 * googlevideo binds each minted URL to the client recorded in its `c=` / `cver=`
 * query parameters. Keep byte ranges finite when the media length is known.
 *
 * Adapted from the user's BitChord `PlayerClient` + `ChunkedDataSource` pattern
 * without adding any new Gradle dependency (reuses existing OkHttp3).
 */
object YouTubeMediaTransport {
    const val RANGE_BYTES_DEFAULT = 1024L * 1024L
    const val RANGE_BYTES_NARROW = 512L * 1024L

    const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    const val ANDROID_VR_1_62_UA =
        "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1) gzip"
    const val ANDROID_VR_1_65_UA =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    const val ANDROID_VR_1_43_UA =
        "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"
    const val ANDROID_VR_1_60_UA =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1) gzip"
    const val IOS_UA =
        "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val IOS_20_UA =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val IOS_21_29_UA =
        "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
    const val ANDROID_MUSIC_UA =
        "com.google.android.apps.youtube.music/8.39.42 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip"
    const val ANDROID_UA =
        "com.google.android.youtube/21.26.364 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip"
    const val VISIONOS_UA =
        "com.google.visionos.youtube/1.02 (RealityDevice14,1; U; CPU visionOS 2_0 like Mac OS X;)"
    const val TVHTML5_UA =
        "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 (KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15"

    fun isGoogleVideo(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        return host.endsWith("googlevideo.com")
    }

    fun isHlsUrl(url: String): Boolean =
        url.contains(".m3u8", ignoreCase = true) ||
            url.contains("/api/manifest/hls_", ignoreCase = true) ||
            url.contains("/hls_playlist/", ignoreCase = true)

    fun isChunkedGoogleVideo(url: String): Boolean =
        isGoogleVideo(url) &&
            !isHlsUrl(url) &&
            !url.contains("/hls_chunk_host/", ignoreCase = true) &&
            !url.contains("/sq/", ignoreCase = true)

    /** Returns the headers required to fetch media bytes from [url]. */
    fun headersFor(url: String): Map<String, String> {
        val parsed = url.toHttpUrlOrNull() ?: return mapOf("User-Agent" to MusicHttpClient.USER_AGENT)
        if (!parsed.host.lowercase(Locale.ROOT).endsWith("googlevideo.com")) {
            return mapOf("User-Agent" to MusicHttpClient.USER_AGENT)
        }
        val client = parsed.queryParameter("c")?.uppercase(Locale.ROOT)
            ?: return mapOf("User-Agent" to if (isHlsUrl(url) || url.contains("/sq/", true)) VISIONOS_UA else IOS_UA)
        val version = parsed.queryParameter("cver").orEmpty()
        val ua: String
        val origin: String?
        when {
            client == "ANDROID_VR" -> {
                ua = when {
                    version.startsWith("1.65") -> ANDROID_VR_1_65_UA
                    version.startsWith("1.60") -> ANDROID_VR_1_60_UA
                    version.startsWith("1.43") -> ANDROID_VR_1_43_UA
                    else -> ANDROID_VR_1_62_UA
                }
                origin = null
            }
            client.startsWith("IOS") -> {
                ua = when {
                    version.startsWith("21.29") -> IOS_21_29_UA
                    version.startsWith("20.") -> IOS_20_UA
                    else -> IOS_UA
                }
                origin = null
            }
            client == "ANDROID_MUSIC" -> {
                ua = ANDROID_MUSIC_UA
                origin = null
            }
            client.startsWith("ANDROID") -> {
                ua = ANDROID_UA
                origin = null
            }
            client == "VISIONOS" -> {
                ua = VISIONOS_UA
                origin = null
            }
            client.startsWith("TVHTML5") -> {
                ua = TVHTML5_UA
                origin = "https://www.youtube.com"
            }
            client == "WEB_REMIX" -> {
                ua = WEB_UA
                origin = "https://music.youtube.com"
            }
            else -> {
                ua = WEB_UA
                origin = "https://www.youtube.com"
            }
        }
        return buildMap {
            put("User-Agent", ua)
            if (origin != null) {
                put("Origin", origin)
                put("Referer", "$origin/")
            }
        }
    }

    /** Legacy chunk sizes for callers that explicitly need a short window. */
    fun rangeBytesFor(url: String): Long {
        val parsed = url.toHttpUrlOrNull() ?: return Long.MAX_VALUE
        if (!parsed.host.lowercase(Locale.ROOT).endsWith("googlevideo.com")) return Long.MAX_VALUE
        val client = parsed.queryParameter("c")?.uppercase(Locale.ROOT).orEmpty()
        return if (client == "ANDROID_VR" || client.startsWith("TVHTML5_SIMPLY")) {
            RANGE_BYTES_NARROW
        } else {
            RANGE_BYTES_DEFAULT
        }
    }

    /** Parses googlevideo's `expire=` epoch-seconds parameter, or null if absent. */
    fun expiryEpochMs(url: String): Long? {
        val raw = url.toHttpUrlOrNull()?.queryParameter("expire")?.toLongOrNull() ?: return null
        return if (raw > 1_000_000_000L) raw * 1000L else null
    }

    /** True when the URL has an expiry timestamp and is within [safetyMarginMs] of expiring. */
    fun isNearExpiry(url: String, nowEpochMs: Long = System.currentTimeMillis(), safetyMarginMs: Long = 90_000L): Boolean {
        val exp = expiryEpochMs(url) ?: return false
        return exp - nowEpochMs <= safetyMarginMs
    }

    /** Redacts query secrets/signatures for safe diagnostic logs. */
    fun redactHost(url: String): String =
        url.toHttpUrlOrNull()?.let { u ->
            val c = u.queryParameter("c")
            if (c != null) "${u.host} (c=$c)" else u.host
        } ?: "invalid-url"
}

/** A rejected media URL needs a fresh resolution, not repeated loads of the same URL. */
@UnstableApi
internal class MusicLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val failure = loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException
        if (failure != null && (failure.responseCode == 403 || failure.responseCode == 410) &&
            YouTubeMediaTransport.isGoogleVideo(failure.dataSpec.uri.toString())
        ) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

/** The player streams the response directly. A byte window is not a buffer allocation. */
internal object MusicStreamWindow {
    // Keep the resolver, both playback decks and offline transfers on identical windows.
    const val YOUTUBE_BYTES = 256L * 1024L

    fun requestSize(remaining: Long): Long =
        if (remaining < 0L) YOUTUBE_BYTES else minOf(remaining, YOUTUBE_BYTES)


    fun remaining(size: Long, start: Long, requestLength: Long): Long {
        val available = (size - start).coerceAtLeast(0L)
        return if (requestLength < 0L) available else minOf(available, requestLength)
    }

    // A server can ignore a Range request and send a 200 from byte zero. Never
    // splice those bytes onto a partial recording or play the intro again on seek.
    fun bytesToSkip(status: Int, contentRange: String?, start: Long): Long {
        if (contentRange == null) return if (status == 200) start else 0L
        val first = contentRange.substringAfter(' ').substringBefore('-').toLongOrNull()
        if (first != start) throw IOException("Unexpected audio response offset")
        return 0L
    }
}

/**
 * Media3 [DataSource] backed by CineVault's shared [OkHttpClient] (same DNS,
 * connection pool, and IP address family as [com.example.data.network.YouTubeMusicClient]
 * and [com.example.data.network.JioSaavnNetworkClient]).
 *
 * Automatically:
 * - Applies per-request client headers for `googlevideo.com` URLs.
 * - Reads YouTube media in bounded ranges without changing the logical Media3 length.
 * - Passes through regular HTTP/HTTPS URLs (JioSaavn, podcasts, live radio) seamlessly.
 */
@UnstableApi
class OkHttpRangeDataSource(
    private val client: OkHttpClient
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val client: OkHttpClient = MusicHttpClient.client) : DataSource.Factory {
        override fun createDataSource(): DataSource = OkHttpRangeDataSource(client)
    }

    private var currentDataSpec: DataSpec? = null
    private var currentUri: Uri? = null
    private var activeCall: Call? = null
    private var response: Response? = null
    private var body: ResponseBody? = null
    private var inputStream: InputStream? = null
    private var opened = false

    private var chunked = false
    private var position = 0L
    private var totalRemaining = 0L
    private var chunkRemaining = 0L

    override fun getUri(): Uri? = currentUri

    override fun open(dataSpec: DataSpec): Long {
        currentDataSpec = dataSpec
        currentUri = dataSpec.uri
        position = dataSpec.position
        transferInitializing(dataSpec)

        val urlStr = dataSpec.uri.toString()
        chunked = YouTubeMediaTransport.isChunkedGoogleVideo(urlStr)
        val clen = if (chunked) {
            dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L }
        } else null

        try {
            if (clen != null) {
                totalRemaining = MusicStreamWindow.remaining(clen, position, dataSpec.length)
                if (totalRemaining > 0L) openRangeChunk(dataSpec, position, totalRemaining)
            } else if (chunked) {
                // Some stream URLs only advertise their size in the first response.
                openRangeChunk(dataSpec, position, dataSpec.length)
                val size = response?.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: response?.takeIf { it.code == 200 }?.body?.contentLength()
                    ?: throw IOException("Missing YouTube audio length")
                if (size <= position) throw EOFException("Invalid YouTube audio length")
                totalRemaining = MusicStreamWindow.remaining(size, position, dataSpec.length)
            } else {
                totalRemaining = openHttpRequest(dataSpec, position, dataSpec.length)
                chunkRemaining = totalRemaining
            }
        } catch (failure: IOException) {
            closeActiveResponse()
            throw failure
        }
        // BaseDataSource only has a DataSpec after transferStarted. Media3 calls close()
        // even when open() fails, so never send transferEnded for a rejected request.
        transferStarted(dataSpec)
        opened = true
        return totalRemaining
    }

    private fun openRangeChunk(baseSpec: DataSpec, start: Long, length: Long) {
        closeActiveResponse()
        val window = MusicStreamWindow.requestSize(length)
        chunkRemaining = openHttpRequest(baseSpec, start, window)
        if (chunkRemaining == C.LENGTH_UNSET.toLong()) chunkRemaining = window
        if (chunkRemaining <= 0L) throw EOFException("Empty audio range at $start")
    }

    private fun openHttpRequest(dataSpec: DataSpec, start: Long, length: Long): Long {
        val urlStr = dataSpec.uri.toString()
        val builder = Request.Builder().url(urlStr)

        val headersMap = linkedMapOf<String, String>()
        // Default client headers first; caller DataSpec headers override if explicitly supplied.
        headersMap.putAll(YouTubeMediaTransport.headersFor(urlStr))
        dataSpec.httpRequestHeaders.forEach { (k, v) -> headersMap[k] = v }

        val needsRange = start > 0L || length != C.LENGTH_UNSET.toLong()
        if (chunked) headersMap.keys.removeAll { it.equals("Range", ignoreCase = true) }
        if (needsRange && headersMap.keys.none { it.equals("Range", ignoreCase = true) }) {
            val end = if (length != C.LENGTH_UNSET.toLong()) start + length - 1L else null
            headersMap["Range"] = if (end != null) "bytes=$start-$end" else "bytes=$start-"
        }
        if (headersMap.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
            builder.header("Accept-Encoding", "identity")
        }
        headersMap.forEach { (k, v) -> builder.header(k, v) }

        val call = client.newCall(builder.build())
        activeCall = call
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        response = resp
        currentUri = Uri.parse(resp.request.url.toString())
        val respBody = resp.body
        body = respBody

        if (!resp.isSuccessful) {
            val statusCode = resp.code
            val headerMap = headersToMap(resp.headers)
            Log.w(TAG, "HTTP $statusCode from ${YouTubeMediaTransport.redactHost(urlStr)} start=$start len=$length")
            val bodyBytes = runCatching { respBody?.bytes() ?: ByteArray(0) }.getOrDefault(ByteArray(0))
            closeActiveResponse()
            throw HttpDataSource.InvalidResponseCodeException(
                statusCode,
                resp.message,
                null,
                headerMap,
                dataSpec,
                bodyBytes
            )
        }

        val contentType = respBody?.contentType()?.toString().orEmpty().lowercase(Locale.ROOT)
        if (contentType.startsWith("text/html") || contentType.startsWith("application/json")) {
            val snippet = YouTubeMediaTransport.redactHost(urlStr)
            closeActiveResponse()
            throw HttpDataSource.InvalidContentTypeException(contentType, dataSpec)
                .also { Log.w(TAG, "Unexpected content-type=$contentType from $snippet") }
        }

        inputStream = respBody?.byteStream()
        val contentLength = respBody?.contentLength() ?: -1L
        if (!chunked) return contentLength
        val skip = MusicStreamWindow.bytesToSkip(resp.code, resp.header("Content-Range"), start)
        if (skip > 0L) {
            val stream = inputStream ?: throw EOFException("Missing audio response")
            val scratch = ByteArray(8192)
            var left = skip
            while (left > 0L) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val count = stream.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (count <= 0) throw EOFException("Audio response ended before requested offset")
                left -= count
            }
        }
        return if (contentLength < 0L) length else minOf(length, contentLength - skip)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (totalRemaining == 0L) return C.RESULT_END_OF_INPUT

        val spec = currentDataSpec ?: return C.RESULT_END_OF_INPUT
        if (chunked && chunkRemaining <= 0L) {
            if (totalRemaining <= 0L) return C.RESULT_END_OF_INPUT
            openRangeChunk(spec, position, totalRemaining)
        }

        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val maxRead = when {
            chunked -> minOf(length.toLong(), chunkRemaining, totalRemaining).toInt()
            totalRemaining != C.LENGTH_UNSET.toLong() -> minOf(length.toLong(), totalRemaining).toInt()
            else -> length
        }
        if (maxRead <= 0) return C.RESULT_END_OF_INPUT

        val bytesRead = try {
            stream.read(buffer, offset, maxRead)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }

        if (bytesRead == -1) {
            if (chunked && totalRemaining > 0L) {
                throw HttpDataSource.HttpDataSourceException(
                    EOFException("Unexpected EOF in range chunk pos=$position rem=$totalRemaining"),
                    spec,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSource.HttpDataSourceException.TYPE_READ
                )
            }
            return C.RESULT_END_OF_INPUT
        }

        position += bytesRead
        if (chunked) {
            chunkRemaining -= bytesRead
            totalRemaining -= bytesRead
            if (chunkRemaining <= 0L) {
                closeActiveResponse()
            }
        } else if (totalRemaining != C.LENGTH_UNSET.toLong()) {
            totalRemaining -= bytesRead
        }

        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun close() {
        closeActiveResponse()
        currentDataSpec = null
        currentUri = null
        chunked = false
        totalRemaining = 0L
        chunkRemaining = 0L
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun closeActiveResponse() {
        runCatching { inputStream?.close() }
        runCatching { body?.close() }
        runCatching { response?.close() }
        activeCall?.cancel()
        inputStream = null
        body = null
        response = null
        activeCall = null
    }

    private fun headersToMap(headers: Headers): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        for (i in 0 until headers.size) {
            map.getOrPut(headers.name(i)) { mutableListOf() }.add(headers.value(i))
        }
        return map
    }

    companion object {
        private const val TAG = "CineMusicHttp"
    }
}
