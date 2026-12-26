package com.example.data.castle

import android.util.Base64
import android.util.Log
import com.example.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object CastleNetworkClient {

    private const val TAG = "CastleNetworkClient"

    private val BASE_URLS = listOf(
        "https://api.hwnou.com",
        "https://api.flucn.com",
        "https://api.fszcxy.com",
        "https://api.castlemov.in"
    )

    private const val CHANNEL = "IndiaA"
    private const val CLIENT_TYPE = "1"
    private const val LANG = "en-US"
    private const val PACKAGE_NAME = "com.external.castle"
    private const val APK_SIGN_KEY = "ED0955EB04E67A1D9F3305B95454FED485261475"
    private val JNI_SUFFIX = "T!BgJB".toByteArray(Charsets.UTF_8)
    private val JNI_SUFFIX_TV = "w4rQ=n".toByteArray(Charsets.UTF_8)

    private val httpClient = OkHttpClient.Builder()
        .dns(CastleDohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeBaseUrl: String? = null

    @Volatile
    private var activeAesKey: ByteArray? = null

    @Volatile
    private var activeTvAesKey: ByteArray? = null

    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, MovieSubject>()

    private val inMemoryPlaylists = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** Bytes of a CASTLE playlist built in memory; served by the local server. */
    fun castlePlaylistBytes(token: String): ByteArray? = inMemoryPlaylists[token]

    fun clearCache() {
        detailCache.clear()
    }

    // ── Key Resolution & AES Decryption ──────────────────────────────────────────

    @Synchronized
    private fun ensureKeysInitialized(): Boolean {
        if (activeBaseUrl != null && activeAesKey != null && activeTvAesKey != null) return true

        for (host in BASE_URLS) {
            try {
                // 1. Mobile Security Key (clientType 1)
                val urlMobile = "$host/v0.1/system/getSecurityKey/1?channel=$CHANNEL&clientType=$CLIENT_TYPE&lang=$LANG"
                val reqMobile = Request.Builder()
                    .url(urlMobile)
                    .header("User-Agent", "okhttp/4.9.0")
                    .build()

                val respMobile = httpClient.newCall(reqMobile).execute()
                if (respMobile.isSuccessful) {
                    val bodyMobile = respMobile.body?.string() ?: continue
                    val jsonMobile = JSONObject(bodyMobile)
                    if (jsonMobile.optInt("code") == 200) {
                        val keyB64Mobile = jsonMobile.getString("data")
                        val rawKeyMobile = Base64.decode(keyB64Mobile, Base64.DEFAULT)
                        val fullMobile = ByteArray(rawKeyMobile.size + JNI_SUFFIX.size)
                        System.arraycopy(rawKeyMobile, 0, fullMobile, 0, rawKeyMobile.size)
                        System.arraycopy(JNI_SUFFIX, 0, fullMobile, rawKeyMobile.size, JNI_SUFFIX.size)

                        val derivedMobile = ByteArray(16)
                        System.arraycopy(fullMobile, 0, derivedMobile, 0, minOf(16, fullMobile.size))

                        activeBaseUrl = host
                        activeAesKey = derivedMobile
                    }
                }

                // 2. TV Security Key (clientType 6)
                try {
                    val urlTv = "$host/v0.1/system/getSecurityKey/6?channel=$CHANNEL&clientType=6&lang=$LANG"
                    val reqTv = Request.Builder()
                        .url(urlTv)
                        .header("User-Agent", "okhttp/4.9.0")
                        .build()

                    val respTv = httpClient.newCall(reqTv).execute()
                    if (respTv.isSuccessful) {
                        val bodyTv = respTv.body?.string()
                        if (bodyTv != null) {
                            val jsonTv = JSONObject(bodyTv)
                            if (jsonTv.optInt("code") == 200) {
                                val keyB64Tv = jsonTv.getString("data")
                                val rawKeyTv = Base64.decode(keyB64Tv, Base64.DEFAULT)
                                val fullTv = ByteArray(rawKeyTv.size + JNI_SUFFIX_TV.size)
                                System.arraycopy(rawKeyTv, 0, fullTv, 0, rawKeyTv.size)
                                System.arraycopy(JNI_SUFFIX_TV, 0, fullTv, rawKeyTv.size, JNI_SUFFIX_TV.size)

                                val derivedTv = ByteArray(16)
                                System.arraycopy(fullTv, 0, derivedTv, 0, minOf(16, fullTv.size))
                                activeTvAesKey = derivedTv
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed TV key on $host: ${e.message}")
                }

                if (activeBaseUrl != null && activeAesKey != null) {
                    Log.i(TAG, "Castle connected to host: $host (tvKey: ${activeTvAesKey != null})")
                    return true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed host $host: ${e.message}")
            }
        }
        return false
    }

    private fun decryptPayload(encryptedB64: String, useTvKey: Boolean = false): JSONObject? {
        val primaryKey = (if (useTvKey) activeTvAesKey else activeAesKey) ?: activeAesKey ?: activeTvAesKey ?: return null
        val fallbackKey = if (primaryKey == activeTvAesKey) activeAesKey else activeTvAesKey

        val trimmed = encryptedB64.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return try { JSONObject(trimmed) } catch (_: Exception) { null }
        }

        try {
            val ct = Base64.decode(trimmed, Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val keySpec = SecretKeySpec(primaryKey, "AES")
            val ivSpec = IvParameterSpec(primaryKey)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val pt = cipher.doFinal(ct)
            return JSONObject(String(pt, Charsets.UTF_8))
        } catch (e: Exception) {
            if (fallbackKey != null) {
                try {
                    val ct = Base64.decode(trimmed, Base64.DEFAULT)
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    val keySpec = SecretKeySpec(fallbackKey, "AES")
                    val ivSpec = IvParameterSpec(fallbackKey)
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
                    val pt = cipher.doFinal(ct)
                    return JSONObject(String(pt, Charsets.UTF_8))
                } catch (_: Exception) {}
            }
            Log.e(TAG, "Decryption error: ${e.message}")
            return null
        }
    }

    private val movieSegmentCountCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun expandPreviewPlaylistInMemory(previewUrl: String): ByteArray? {
        return try {
            val req = Request.Builder()
                .url(previewUrl)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val rawContent = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()
            } ?: return null
            val lines = rawContent.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val segLines = lines.filter { !it.startsWith("#") }
            if (segLines.isEmpty()) return null

            val lastSegUrl = segLines.last()
            val pattern = java.util.regex.Pattern.compile("""(\d+)\.(jpg|ts|mp4|aac)(\?.*)?$""")
            val matcher = pattern.matcher(lastSegUrl)
            if (!matcher.find()) return null

            val lastNum = matcher.group(1).toInt()
            val ext = matcher.group(2)
            val query = matcher.group(3) ?: ""
            val baseUrlPart = lastSegUrl.substring(0, matcher.start(1))

            // Extract movie hash key (e.g. /hls_mps/<hash>/...)
            val movieKey = if (baseUrlPart.contains("/hls_mps/")) {
                baseUrlPart.substringAfter("/hls_mps/").substringBefore("/")
            } else {
                baseUrlPart.substringBeforeLast("/").substringAfterLast("/")
            }

            fun segmentExists(num: Int): Boolean {
                val segUrl = "$baseUrlPart$num.$ext$query"
                return try {
                    val headReq = Request.Builder()
                        .url(segUrl)
                        .head()
                        .header("User-Agent", "okhttp/4.9.0")
                        .build()
                    httpClient.newCall(headReq).execute().use { it.isSuccessful }
                } catch (_: Exception) {
                    false
                }
            }

            var finalSeg = movieSegmentCountCache[movieKey]
            if (finalSeg == null) {
                // If last_num + 1 does not exist, content truly ends here
                if (!segmentExists(lastNum + 1)) return null

                // Fast exponential search for upper bound
                val step = 500
                var low = lastNum
                var high = lastNum + step
                while (segmentExists(high)) {
                    low = high
                    high += step
                }

                // Binary search between low and high
                while (low < high) {
                    val mid = (low + high + 1) / 2
                    if (segmentExists(mid)) {
                        low = mid
                    } else {
                        high = mid - 1
                    }
                }
                finalSeg = low
                movieSegmentCountCache[movieKey] = finalSeg
            }

            // Calculate average segment duration from existing #EXTINF tags
            var sumDur = 0.0
            var countDur = 0
            for (line in lines) {
                if (line.startsWith("#EXTINF:")) {
                    try {
                        val durStr = line.substringAfter(":").substringBefore(",")
                        sumDur += durStr.toDouble()
                        countDur++
                    } catch (_: Exception) {}
                }
            }
            val avgDur = if (countDur > 0) sumDur / countDur else 3.018
            val extinfLine = String.format(Locale.US, "#EXTINF:%.6f,", avgDur)

            val reconstructed = mutableListOf<String>()
            for (line in lines) {
                if (line == "#EXT-X-ENDLIST") continue
                reconstructed.add(line)
            }
            for (n in (lastNum + 1)..finalSeg) {
                reconstructed.add(extinfLine)
                reconstructed.add("$baseUrlPart$n.$ext$query")
            }
            reconstructed.add("#EXT-X-ENDLIST")

            val fullM3u8 = reconstructed.joinToString("\n")
            val bytes = fullM3u8.toByteArray(Charsets.UTF_8)
            Log.i(TAG, "Successfully expanded preview m3u8 in RAM: ${segLines.size} -> ${finalSeg + 1} segments (${bytes.size} bytes)")
            bytes
        } catch (e: Exception) {
            Log.e(TAG, "Error expanding preview m3u8 in RAM: ${e.message}")
            null
        }
    }

    private fun publishCastlePlaylist(playlist: String): String? {
        return try {
            val bytes = playlist.toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("MD5").digest(bytes)
            val token = digest.joinToString("") { String.format(Locale.US, "%02x", it) }
            if (inMemoryPlaylists.size >= 32 && !inMemoryPlaylists.containsKey(token)) inMemoryPlaylists.clear()
            inMemoryPlaylists[token] = bytes
            "http://127.0.0.1:3000/castle-playlist/$token.m3u8"
        } catch (e: Exception) {
            Log.e(TAG, "Could not store CASTLE playlist: ${e.message}")
            null
        }
    }

    /**
     * Builds a real 1080p HLS playlist from the working 720p playlist. The `/1080/`
     * playlist file is signature-locked, but its `/1080/` segment files load. One
     * rewritten segment is checked before the playlist is offered, so a 1080p option
     * never appears when the CDN has no 1080p segments.
     */
    private fun buildCastleFullHdPlaylist(base720Url: String): String? {
        if (!base720Url.contains("/720/")) return null
        return try {
            val req = Request.Builder()
                .url(base720Url)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val content = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return null
            val rewritten = castleFullHdPlaylistFrom(content) ?: return null
            val firstSegment = castleFirstFullHdSegment(rewritten) ?: return null
            val resolved = base720Url.toHttpUrlOrNull()?.resolve(firstSegment)?.toString() ?: firstSegment
            if (!castleSegmentReachable(resolved)) return null
            publishCastlePlaylist(rewritten)
        } catch (e: Exception) {
            Log.e(TAG, "Could not build CASTLE 1080p playlist: ${e.message}")
            null
        }
    }

    private fun castleSegmentReachable(segmentUrl: String): Boolean {
        return try {
            val head = Request.Builder()
                .url(segmentUrl)
                .head()
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val headOk = httpClient.newCall(head).execute().use { it.isSuccessful }
            if (headOk) return true
            val range = Request.Builder()
                .url(segmentUrl)
                .header("User-Agent", "okhttp/4.9.0")
                .header("Range", "bytes=0-1023")
                .build()
            httpClient.newCall(range).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun executeGet(endpoint: String, params: Map<String, String>): JSONObject {
        if (!ensureKeysInitialized()) {
            throw CastleUnavailableException("CASTLE service is unreachable. Check your connection and try again.")
        }
        val base = activeBaseUrl
            ?: throw CastleUnavailableException("CASTLE service is unreachable. Check your connection and try again.")

        val httpUrlBuilder = "$base/$endpoint".toHttpUrlOrNull()?.newBuilder()
            ?: throw CastleUnavailableException("CASTLE request could not be built")
        val allParams = params + mapOf(
            "channel" to CHANNEL,
            "clientType" to CLIENT_TYPE,
            "lang" to LANG,
            "packageName" to PACKAGE_NAME
        )
        for ((k, v) in allParams) {
            val encK = java.net.URLEncoder.encode(k, "UTF-8")
            val encV = java.net.URLEncoder.encode(v, "UTF-8")
            httpUrlBuilder.addEncodedQueryParameter(encK, encV)
        }
        val httpUrl = httpUrlBuilder.build()

        return try {
            val req = Request.Builder()
                .url(httpUrl)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw CastleUnavailableException("CASTLE request failed (HTTP ${resp.code})")
                }
                val body = resp.body?.string()
                    ?: throw CastleUnavailableException("CASTLE returned an empty response")
                decryptPayload(body)
                    ?: throw CastleUnavailableException("CASTLE response could not be read")
            }
        } catch (e: CastleUnavailableException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GET $endpoint failed: ${e.javaClass.simpleName}")
            throw CastleUnavailableException("CASTLE is unavailable right now. Check your connection and try again.")
        }
    }

    private fun executePost(endpoint: String, params: Map<String, String>, bodyJson: JSONObject): JSONObject {
        if (!ensureKeysInitialized()) {
            throw CastleUnavailableException("CASTLE service is unreachable. Check your connection and try again.")
        }
        val base = activeBaseUrl
            ?: throw CastleUnavailableException("CASTLE service is unreachable. Check your connection and try again.")

        val httpUrlBuilder = "$base/$endpoint".toHttpUrlOrNull()?.newBuilder()
            ?: throw CastleUnavailableException("CASTLE request could not be built")
        val allParams = params + mapOf(
            "channel" to CHANNEL,
            "clientType" to CLIENT_TYPE,
            "lang" to LANG,
            "packageName" to PACKAGE_NAME
        )
        for ((k, v) in allParams) {
            val encK = java.net.URLEncoder.encode(k, "UTF-8")
            val encV = java.net.URLEncoder.encode(v, "UTF-8")
            httpUrlBuilder.addEncodedQueryParameter(encK, encV)
        }
        val httpUrl = httpUrlBuilder.build()

        return try {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val body = bodyJson.toString().toRequestBody(mediaType)
            val req = Request.Builder()
                .url(httpUrl)
                .post(body)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw CastleUnavailableException("CASTLE playback request failed (HTTP ${resp.code})")
                }
                val respBody = resp.body?.string()
                    ?: throw CastleUnavailableException("CASTLE returned an empty response")
                decryptPayload(respBody)
                    ?: throw CastleUnavailableException("CASTLE response could not be read")
            }
        } catch (e: CastleUnavailableException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "POST $endpoint failed: ${e.javaClass.simpleName}")
            throw CastleUnavailableException("CASTLE is unavailable right now. Check your connection and try again.")
        }
    }

    // ── Public Provider Methods ──────────────────────────────────────────────────

    suspend fun getHomeSections(page: Int = 1): List<CategorySection> = withContext(Dispatchers.IO) {
        val params = mapOf(
            "locationId" to "1001",
            "mode" to "1",
            "page" to page.toString(),
            "size" to "30"
        )
        val json = executeGet("film-api/v0.1/category/home", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val sections = mutableListOf<CategorySection>()
        val bannerCandidates = mutableListOf<MovieSubject>()

        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val rowName = row.optString("name", "Trending")
            val contents = row.optJSONArray("contents") ?: JSONArray()
            val items = mutableListOf<MovieSubject>()

            for (j in 0 until contents.length()) {
                val item = contents.optJSONObject(j) ?: continue
                val movie = mapContentItem(item) ?: continue
                items.add(movie)
                if (bannerCandidates.size < 6 && !movie.poster.isNullOrEmpty()) {
                    bannerCandidates.add(movie)
                }
            }

            if (items.isNotEmpty()) {
                sections.add(
                    CategorySection(
                        title = rowName,
                        type = "CASTLE_SECTION",
                        items = items
                    )
                )
            }
        }

        // Add hero banner at index 0
        if (bannerCandidates.isNotEmpty()) {
            sections.add(
                0,
                CategorySection(
                    title = "Banner",
                    type = "BANNER",
                    items = bannerCandidates
                )
            )
        }

        sections
    }

    suspend fun getCategorySections(categoryId: Int, page: Int = 1): List<CategorySection> = withContext(Dispatchers.IO) {
        if (categoryId == 0) {
            return@withContext getHomeSections(page)
        }

        when (categoryId) {
            2 -> { // Movies
                val movieTitles = listOf(
                    "Watch Popular Movies",
                    "Bollywood Movie",
                    "Tollywood Movies",
                    "Hottest International Film",
                    "Marvel Universe",
                    "Fantasy and Adventure",
                    "Horror, Supernatural & Thriller",
                    "Popular Comedy",
                    "Crime, Investigation & Mystery",
                    "Most Romantic Movie&Series"
                )
                val homeSec = getHomeSections(1)
                val filtered = homeSec.filter { sec ->
                    sec.type != "BANNER" && movieTitles.any { title -> sec.title.contains(title, ignoreCase = true) }
                }
                val allMovies = getCategoryList(2, page = 1, size = 60)
                val bannerCandidates = (filtered.firstOrNull()?.items ?: allMovies).take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allMovies.isNotEmpty()) {
                    sections.add(CategorySection(title = "Trending Movies", type = "CASTLE_SECTION", items = allMovies.take(20)))
                }
                sections.addAll(filtered)
                sections
            }
            1 -> { // Series
                val seriesTitles = listOf(
                    "Popular WebSeries",
                    "Hot Erotic Series",
                    "Reality Shows",
                    "Crazy Short Shows",
                    "Most Watching Trending Now"
                )
                val homeSec = getHomeSections(1)
                val filtered = homeSec.filter { sec ->
                    sec.type != "BANNER" && seriesTitles.any { title -> sec.title.contains(title, ignoreCase = true) }
                }
                val allSeries = getCategoryList(1, page = 1, size = 60)
                val bannerCandidates = (filtered.firstOrNull()?.items ?: allSeries).take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allSeries.isNotEmpty()) {
                    sections.add(CategorySection(title = "Popular Web Series", type = "CASTLE_SECTION", items = allSeries.take(20)))
                }
                sections.addAll(filtered)
                sections
            }
            5 -> { // Anime
                val allAnime = getCategoryList(5, page = 1, size = 80)
                val bannerCandidates = allAnime.take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Trending Anime", type = "CASTLE_SECTION", items = allAnime.take(15)))
                }
                val topRated = allAnime.sortedByDescending { it.rating?.toDoubleOrNull() ?: 0.0 }.take(15)
                if (topRated.isNotEmpty()) {
                    sections.add(CategorySection(title = "Top Rated Anime", type = "CASTLE_SECTION", items = topRated))
                }
                val actionAnime = allAnime.filter { a -> a.genres.any { it.contains("action", ignoreCase = true) || it.contains("adventure", ignoreCase = true) } }
                if (actionAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Action & Adventure Anime", type = "CASTLE_SECTION", items = actionAnime))
                }
                val comedyAnime = allAnime.filter { a -> a.genres.any { it.contains("comedy", ignoreCase = true) } }
                if (comedyAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Comedy & Slice of Life", type = "CASTLE_SECTION", items = comedyAnime))
                }
                val fantasyAnime = allAnime.filter { a -> a.genres.any { it.contains("fantasy", ignoreCase = true) || it.contains("science fiction", ignoreCase = true) || it.contains("sci-fi", ignoreCase = true) } }
                if (fantasyAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Fantasy & Sci-Fi Anime", type = "CASTLE_SECTION", items = fantasyAnime))
                }
                val romanceAnime = allAnime.filter { a -> a.genres.any { it.contains("romance", ignoreCase = true) || it.contains("drama", ignoreCase = true) } }
                if (romanceAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Romance & Drama Anime", type = "CASTLE_SECTION", items = romanceAnime))
                }
                sections
            }
            else -> {
                val items = getCategoryList(categoryId, page = page, size = 40)
                val bannerCandidates = items.take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                sections.add(CategorySection(title = "Featured", type = "CASTLE_SECTION", items = items))
                sections
            }
        }
    }

    suspend fun getCategoryList(typeId: Int, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString()
        )
        if (typeId > 0) {
            params["items[0].level"] = "1"
            params["items[0].value"] = typeId.toString()
        }

        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getOttContent(platformId: Int, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString(),
            "items[0].level" to "8",
            "items[0].value" to platformId.toString()
        )
        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getOttFilteredContent(platformId: Int, typeId: Int? = null, genreId: Int? = null, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString(),
            "items[0].level" to "8",
            "items[0].value" to platformId.toString()
        )
        var idx = 1
        if (typeId != null) {
            params["items[$idx].level"] = "1"
            params["items[$idx].value"] = typeId.toString()
            idx++
        }
        if (genreId != null) {
            params["items[$idx].level"] = "4"
            params["items[$idx].value"] = genreId.toString()
            idx++
        }
        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getRecommendations(movieId: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val params = mapOf(
            "movieId" to cleanId,
            "mode" to "1",
            "rating" to "0"
        )
        val json = executeGet("film-api/v0.1/movie/getRecommend", params) ?: return@withContext emptyList()
        val dataArr = json.optJSONArray("data") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until dataArr.length()) {
            val item = dataArr.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            if (movie.id != "castle_$cleanId" && movie.id != cleanId) {
                list.add(movie)
            }
        }
        list
    }

    suspend fun search(query: String, page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val params = mapOf(
            "keyword" to query,
            "mode" to "1",
            "page" to page.toString(),
            "size" to "30"
        )
        val json = executeGet("film-api/v1.1.0/movie/searchByKeyword", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getDetail(movieId: String): MovieSubject? = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val cached = detailCache[cleanId] ?: detailCache["castle_$cleanId"]
        if (cached != null) return@withContext cached

        val params = mapOf("movieId" to cleanId)
        val json = executeGet("film-api/v1.9.9/movie", params) ?: return@withContext null
        val dataObj = json.optJSONObject("data") ?: return@withContext null

        val idStr = dataObj.optString("id", cleanId)
        val title = dataObj.optString("title", dataObj.optString("name", "Unknown"))
        val score = dataObj.optDouble("score", 0.0)
        val scoreStr = if (score > 0) String.format(Locale.US, "%.1f", score) else null
        val brief = dataObj.optString("briefIntroduction", dataObj.optString("introduction", ""))
        val movieType = dataObj.optInt("movieType", 2)
        val isTv = movieType in listOf(1, 3, 5)

        val coverV = dataObj.optString("coverVerticalImage", dataObj.optString("coverImage", ""))
        val coverH = dataObj.optString("coverHorizontalImage", coverV)

        val publishTime = dataObj.optLong("publishTime", 0L)
        val yearStr = if (publishTime > 0) {
            try {
                SimpleDateFormat("yyyy", Locale.US).format(Date(publishTime))
            } catch (_: Exception) { null }
        } else null

        // Genres
        val tagsArr = dataObj.optJSONArray("tags")
        val genres = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tagObj = tagsArr.optJSONObject(i)
                val tagName = tagObj?.optString("name")
                if (!tagName.isNullOrBlank()) genres.add(tagName)
            }
        }

        // Cast
        val castList = mutableListOf<CastMember>()
        val actorsArr = dataObj.optJSONArray("actors")
        if (actorsArr != null) {
            for (i in 0 until minOf(8, actorsArr.length())) {
                val act = actorsArr.optJSONObject(i) ?: continue
                val name = act.optString("name")
                val avatar = act.optString("avatar", "")
                if (!name.isNullOrBlank()) castList.add(CastMember(name = name, role = "Actor", avatar = avatar))
            }
        }

        // Seasons & Episodes
        val seasonsArr = dataObj.optJSONArray("seasons")
        val episodesArr = dataObj.optJSONArray("episodes")
        val seasonInfoList = mutableListOf<SeasonInfo>()

        if (episodesArr != null && episodesArr.length() > 0) {
            val epList = mutableListOf<EpisodeInfo>()
            for (i in 0 until episodesArr.length()) {
                val epObj = episodesArr.optJSONObject(i) ?: continue
                val epNum = epObj.optInt("number", i + 1)
                val epTitle = epObj.optString("title", "Episode $epNum")
                val epStill = epObj.optString("coverImage", coverH)
                epList.add(
                    EpisodeInfo(
                        episode = epNum,
                        title = epTitle,
                        stillPath = epStill,
                        duration = "45 min"
                    )
                )
            }
            seasonInfoList.add(SeasonInfo(season = 1, episodeList = epList))
        } else if (seasonsArr != null && seasonsArr.length() > 0) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                val sNum = sObj.optInt("number", i + 1)
                val sMovieId = sObj.optString("movieId")
                // Single placeholder episode per season until selected
                seasonInfoList.add(
                    SeasonInfo(
                        season = sNum,
                        episodeList = listOf(EpisodeInfo(episode = 1, title = "Episode 1", stillPath = coverH))
                    )
                )
            }
        }

        // Available audio / language tracks & ResourceDetectors
        val detectorsList = mutableListOf<ResourceDetector>()
        val dubsList = mutableListOf<String>()

        val firstEpObj = episodesArr?.optJSONObject(0)
        val tracksArr = firstEpObj?.optJSONArray("tracks")
        if (tracksArr != null && tracksArr.length() > 0) {
            for (i in 0 until tracksArr.length()) {
                val tObj = tracksArr.optJSONObject(i) ?: continue
                val lId = tObj.optString("languageId")
                val lName = tObj.optString("languageName")
                if (lId.isNotBlank() && lName.isNotBlank() && detectorsList.none { it.resourceId == lId || it.name.equals(lName, ignoreCase = true) }) {
                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                    dubsList.add(lName)
                }
            }
        }

        // Only advertise the metadata language list when no episode tracks exist.
        // When tracks exist, those are the languages the stream can really play;
        // showing extra metadata-only languages made playback fall back to the
        // default audio (for example playing Hindi after selecting Malayalam).
        val languagesArr = dataObj.optJSONArray("languages")
        if (detectorsList.isEmpty() && languagesArr != null && languagesArr.length() > 0) {
            for (i in 0 until languagesArr.length()) {
                val lName = languagesArr.optString(i)
                if (lName.isNotBlank() && detectorsList.none { it.name.equals(lName, ignoreCase = true) }) {
                    val lId = CastleAudio.ids[lName.lowercase()] ?: lName
                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                    dubsList.add(lName)
                }
            }
        }

        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (sIdx in 0 until minOf(seasonsArr.length(), 4)) {
                val sObj = seasonsArr.optJSONObject(sIdx) ?: continue
                val sMovieId = sObj.optString("movieId")
                if (!sMovieId.isNullOrBlank() && sMovieId != cleanId) {
                    try {
                        val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to sMovieId))
                        val sData = sJson?.optJSONObject("data")
                        val sEps = sData?.optJSONArray("episodes")
                        val sEp0 = sEps?.optJSONObject(0)
                        val sTracks = sEp0?.optJSONArray("tracks")
                        if (sTracks != null && sTracks.length() > 0) {
                            for (i in 0 until sTracks.length()) {
                                val tObj = sTracks.optJSONObject(i) ?: continue
                                val lId = tObj.optString("languageId")
                                val lName = tObj.optString("languageName")
                                if (lId.isNotBlank() && lName.isNotBlank() && detectorsList.none { it.resourceId == lId || it.name.equals(lName, ignoreCase = true) }) {
                                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                                    dubsList.add(lName)
                                }
                            }
                        } else {
                            val sLangs = sData?.optJSONArray("languages")
                            if (detectorsList.isEmpty() && sLangs != null) {
                                for (i in 0 until sLangs.length()) {
                                    val lName = sLangs.optString(i)
                                    if (lName.isNotBlank() && detectorsList.none { it.name.equals(lName, ignoreCase = true) }) {
                                        val lId = CastleAudio.ids[lName.lowercase()] ?: lName
                                        detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                                        dubsList.add(lName)
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        val subject = MovieSubject(
            id = "castle_$idStr",
            name = title,
            poster = coverV,
            backdrop = coverH,
            description = brief,
            rating = scoreStr,
            year = yearStr,
            genres = genres,
            isTvShow = isTv,
            totalSeasons = if (seasonInfoList.isNotEmpty()) seasonInfoList.size else 1,
            cast = castList,
            dubs = dubsList,
            seasonList = seasonInfoList,
            resourceDetectors = detectorsList
        )

        detailCache[idStr] = subject
        detailCache["castle_$idStr"] = subject
        subject
    }

    suspend fun getEpisodes(movieId: String, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val params = mapOf("movieId" to cleanId)
        val json = executeGet("film-api/v1.9.9/movie", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()

        var targetMovieId = cleanId
        val seasonsArr = dataObj.optJSONArray("seasons")
        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                if (sObj.optInt("number") == season) {
                    targetMovieId = sObj.optString("movieId", cleanId)
                    break
                }
            }
        }

        // Fetch detail for that season if different
        val targetDataObj = if (targetMovieId != cleanId) {
            val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to targetMovieId))
            sJson?.optJSONObject("data") ?: dataObj
        } else dataObj

        val episodesArr = targetDataObj.optJSONArray("episodes") ?: return@withContext emptyList()
        val coverH = targetDataObj.optString("coverHorizontalImage", "")
        val result = mutableListOf<Episode>()

        // Discover and update audio tracks/languages from episodes for the subject
        try {
            val cachedSub = detailCache[cleanId] ?: detailCache["castle_$cleanId"]
            if (cachedSub != null && episodesArr.length() > 0) {
                val ep0 = episodesArr.optJSONObject(0)
                val epTracks = ep0?.optJSONArray("tracks")
                if (epTracks != null && epTracks.length() > 0) {
                    val currentDets = cachedSub.resourceDetectors.toMutableList()
                    var added = false
                    for (tIdx in 0 until epTracks.length()) {
                        val tObj = epTracks.optJSONObject(tIdx) ?: continue
                        val lId = tObj.optString("languageId")
                        val lName = tObj.optString("languageName")
                        if (lId.isNotBlank() && lName.isNotBlank() && currentDets.none { it.resourceId == lId || it.name.equals(lName, ignoreCase = true) }) {
                            currentDets.add(ResourceDetector(resourceId = lId, name = lName))
                            added = true
                        }
                    }
                    if (added) {
                        val updated = cachedSub.copy(resourceDetectors = currentDets)
                        detailCache[cleanId] = updated
                        detailCache["castle_$cleanId"] = updated
                    }
                }
            }
        } catch (_: Exception) {}

        for (i in 0 until episodesArr.length()) {
            val epObj = episodesArr.optJSONObject(i) ?: continue
            val epNum = epObj.optInt("number", i + 1)
            val epId = epObj.optString("id")
            val epTitle = epObj.optString("title", "Episode $epNum")
            val epStill = epObj.optString("coverImage", coverH)

            result.add(
                Episode(
                    episodeId = "castle_${targetMovieId}_$epId",
                    title = epTitle,
                    episodeNumber = epNum,
                    seasonNumber = season,
                    stillPath = epStill,
                    duration = "45 min"
                )
            )
        }
        result
    }

    suspend fun getPlayInfo(
        movieId: String,
        episodeNumber: Int = 1,
        seasonNumber: Int = 1,
        resourceId: String? = null
    ): PlayInfo = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val detailParams = mapOf("movieId" to cleanId)
        val detailJson = executeGet("film-api/v1.9.9/movie", detailParams)
        val dataObj = detailJson?.optJSONObject("data")

        var targetMovieId = cleanId
        val seasonsArr = dataObj?.optJSONArray("seasons")
        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                if (sObj.optInt("number") == seasonNumber) {
                    targetMovieId = sObj.optString("movieId", cleanId)
                    break
                }
            }
        }

        val targetDataObj = if (targetMovieId != cleanId) {
            val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to targetMovieId))
            sJson?.optJSONObject("data") ?: dataObj
        } else dataObj

        val episodesArr = targetDataObj?.optJSONArray("episodes")
        var epId = targetMovieId
        var foundEp: JSONObject? = null
        if (episodesArr != null && episodesArr.length() > 0) {
            foundEp = (0 until episodesArr.length()).mapNotNull { episodesArr.optJSONObject(it) }
                .find { it.optInt("number") == episodeNumber }
                ?: if (episodeNumber == 0) episodesArr.optJSONObject(0) else return@withContext PlayInfo()
            epId = foundEp?.optString("id", targetMovieId) ?: targetMovieId
        }

        // Downloads and streaming send the same episode + language pair.
        val tracks = foundEp?.optJSONArray("tracks")
        val requested = resourceId?.takeIf { it.isNotBlank() }
        val selection = requested?.let { CastleAudio.resolve(tracks, it) ?: return@withContext PlayInfo() }
        val langId = selection?.id
        val matchedTrackObj = (0 until (tracks?.length() ?: 0)).mapNotNull { tracks?.optJSONObject(it) }
            .firstOrNull { it.optString("languageId").trim() == langId }

        // CASTLE publishes per-episode resolution metadata (`episodes[].videos[]`).
        // Only non-premium resolutions are requested directly: premium entries answer
        // `permissionDenied` for a guest session. A real 1080p stream is still built
        // below from the working 720p playlist's `/1080/` segment files when they load.
        val publishedOptions = castleVideoOptions(foundEp?.optJSONArray("videos"))
        val playableOptions = if (publishedOptions.isEmpty()) {
            listOf(CastleVideoOption(2, "HD 720P", false), CastleVideoOption(1, "SD 480P", false))
        } else {
            publishedOptions.filter { !it.premium }
        }
        if (playableOptions.isEmpty()) {
            Log.w(TAG, "No playable CASTLE resolution for movie=$cleanId (all listed resolutions are premium)")
            return@withContext PlayInfo()
        }
        val orderedOptions = buildList {
            playableOptions.firstOrNull { it.code == 2 }?.let { add(it) }
            playableOptions.filter { it.code != 2 }.forEach { add(it) }
        }

        val streams = mutableListOf<StreamItem>()
        val subtitles = mutableListOf<SubtitleItem>()
        val playlists = mutableMapOf<String, ByteArray>()
        var primaryData: JSONObject? = null
        var primaryUrl = ""

        for (option in orderedOptions) {
            val body = JSONObject().apply {
                put("mode", "1")
                put("appMarket", "GuanWang")
                put("clientType", CLIENT_TYPE)
                put("woolUser", "false")
                put("apkSignKey", APK_SIGN_KEY)
                put("androidVersion", "13")
                put("movieId", targetMovieId)
                put("episodeId", epId)
                put("isNewUser", "true")
                put("resolution", option.code.toString())
                put("packageName", PACKAGE_NAME)
                if (!langId.isNullOrBlank()) {
                    val numeric = langId.toIntOrNull()
                    put("languageId", numeric ?: langId)
                }
            }

            // Retry once on transient HTTP/code 500 bursts observed when switching audio rapidly.
            var vidJson = executePost("film-api/v2.0.1/movie/getVideo2", emptyMap(), body)
            var apiCode = vidJson.optInt("code", 200)
            if (apiCode != 200) {
                kotlinx.coroutines.delay(750)
                vidJson = executePost("film-api/v2.0.1/movie/getVideo2", emptyMap(), body)
                apiCode = vidJson.optInt("code", 200)
            }
            if (apiCode != 200) {
                Log.w(TAG, "getVideo2 returned code=$apiCode for movie=$cleanId lang=$langId resolution=${option.code}")
                continue
            }
            val streamDataForOption = vidJson.optJSONObject("data") ?: continue
            if (streamDataForOption.optBoolean("inBlacklist", false) || streamDataForOption.optBoolean("permissionDenied", false)) {
                Log.w(TAG, "getVideo2 blocked/denied for movie=$cleanId lang=$langId resolution=${option.code}")
                continue
            }
            val videoUrl = streamDataForOption.optString("videoUrl")
            if (videoUrl.isBlank()) continue

            val isPreview = streamDataForOption.optBoolean("isPreview", false) || videoUrl.contains("index_preview")
            if (isPreview) expandPreviewPlaylistInMemory(videoUrl)?.let { playlists[videoUrl] = it }

            if (streams.none { it.url == videoUrl }) {
                streams.add(StreamItem(quality = castleQualityLabel(videoUrl, option.label, option.code), url = videoUrl))
            }
            if (option.code == 2 || primaryData == null) {
                primaryData = streamDataForOption
                primaryUrl = videoUrl
            }
        }

        // CASTLE marks 1080p as Pro-only, so getVideo2 answers `permissionDenied` for the
        // 1080p entry and the `/1080/` playlist file itself is signature-locked (HTTP 403).
        // The `/1080/` segment files load with the 720p playlist's timestamp token. Fetch
        // the working 720p playlist, rewrite its segment paths to `/1080/`, check one
        // segment, and serve the new playlist from the local server.
        val fullHdOption = publishedOptions.firstOrNull { it.code == 3 || it.label.contains("1080") }
        if (fullHdOption != null && streams.none { (castleResolutionFromUrl(it.url) ?: 0) >= 1080 }) {
            val base720 = streams.firstOrNull { it.url.contains("/720/") }
            if (base720 != null) {
                buildCastleFullHdPlaylist(base720.url)?.let { localUrl ->
                    streams.add(
                        0,
                        StreamItem(
                            quality = castleQualityLabel(localUrl, fullHdOption.label, fullHdOption.code),
                            url = localUrl
                        )
                    )
                }
            }
        }

        val streamData: JSONObject = primaryData ?: run {
            Log.w(TAG, "CASTLE returned no playable stream for movie=$cleanId lang=$langId")
            return@withContext PlayInfo()
        }
        val orderedStreams = streams.sortedWith(
            compareByDescending<StreamItem> { stream -> stream.quality.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        )

        // Subtitles (merge stream-level + track-level subtitles when available).
        val subsArr = streamData.optJSONArray("subtitles")
            ?: matchedTrackObj?.optJSONArray("subtitles")
            ?: foundEp?.optJSONArray("subtitles")
        if (subsArr != null) {
            for (i in 0 until subsArr.length()) {
                val s = subsArr.optJSONObject(i) ?: continue
                val subUrl = s.optString("url")
                val langTitle = s.optString("title")
                    .ifBlank { s.optString("language") }
                    .ifBlank { s.optString("lanName") }
                    .ifBlank { s.optString("abbreviate") }
                    .ifBlank { "English" }
                val cleanPath = subUrl.substringBefore('?').lowercase(Locale.ROOT)
                val subFormat = when {
                    cleanPath.endsWith(".srt") -> "srt"
                    cleanPath.endsWith(".ass") || cleanPath.endsWith(".ssa") -> "ass"
                    else -> "vtt"
                }
                if (subUrl.isNotBlank() && subtitles.none { it.url == subUrl }) {
                    subtitles.add(SubtitleItem(language = langTitle, url = subUrl, format = subFormat))
                }
            }
        }

        val audio = selection?.let {
            val url = (it.audioUrl ?: streamData.audioUrl())?.takeUnless { url -> url == primaryUrl }
            val responseId = streamData.optString("languageId").takeIf { value -> value.isNotBlank() && value != "null" }
            if (it.individual && responseId != null && responseId != it.id && url == null) {
                return@withContext PlayInfo()
            }
            it.copy(audioUrl = url, individual = it.individual || (it.embeddedCount == 0 && responseId == it.id))
        }
        PlayInfo(streamList = orderedStreams, subTitleList = subtitles, castleAudio = audio, castlePlaylists = playlists)
    }

    private fun mapContentItem(item: JSONObject): MovieSubject? {
        val idVal = if (item.has("movieId") && item.optString("movieId").isNotBlank() && item.optString("movieId") != "null" && item.optString("movieId") != "0") {
            item.optString("movieId")
        } else {
            item.optString("id", item.optString("redirectId", ""))
        }
        if (idVal.isBlank() || idVal == "null") return null

        val title = item.optString("title", item.optString("name", "Unknown"))
        val cover = item.optString("coverVerticalImage").ifBlank {
            item.optString("coverImage").ifBlank { "" }
        }
        val coverH = item.optString("coverHorizontalImage").ifBlank { cover }
        val score = item.optDouble("score", 0.0)
        val scoreStr = if (score > 0) String.format(Locale.US, "%.1f", score) else null
        val movieType = item.optInt("movieType", 2)
        val isTv = movieType in listOf(1, 3, 5)

        val pubTime = item.optLong("publishTime", 0L)
        val yearStr = if (pubTime > 0) {
            try {
                SimpleDateFormat("yyyy", Locale.US).format(Date(pubTime))
            } catch (_: Exception) { null }
        } else {
            item.optString("movieTypeName").takeIf { it.isNotBlank() }
        }

        val tagsArr = item.optJSONArray("tags")
        val genres = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tObj = tagsArr.optJSONObject(i)
                val tName = tObj?.optString("name") ?: tagsArr.optString(i)
                if (!tName.isNullOrBlank()) genres.add(tName.trim())
            }
        }

        return MovieSubject(
            id = "castle_$idVal",
            name = title,
            poster = cover,
            backdrop = coverH,
            rating = scoreStr,
            year = yearStr,
            genres = genres,
            isTvShow = isTv
        )
    }

    /** Flattened home feed for the trending row. */
    suspend fun getTrending(page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        val sections = runCatching { getHomeSections(page) }.getOrDefault(emptyList())
        val fromHome = sections
            .flatMap { it.items }
            .distinctBy { it.id }
            .take(20)
        if (fromHome.isNotEmpty()) return@withContext fromHome
        getCategoryList(0, page, 20)
    }



}
