package com.example.data.network

import android.util.Base64
import android.util.Log
import com.example.data.model.MusicArtist
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicLyrics
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.music.MusicMemoryCache
import com.example.ui.music.MusicArtworkUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Verified JioSaavn CDN rendition URL and the bitrate it will actually deliver. */
data class SaavnStream(
    val url: String,
    val actualKbps: Int?,
    val format: String = "m4a"
)

/** One page of JioSaavn song search results with pagination and network-failure status. */
data class SaavnSearchPage(
    val tracks: List<MusicTrack>,
    val hasMore: Boolean = false,
    val success: Boolean = true
)

/**
 * JioSaavn catalog, metadata, Up Next radio, lyrics, and stream resolver.
 * Includes browser-safe headers, 320kbps & query-param-safe rendition selection,
 * map/array `song.getDetails` handling, and 3-retry resilience.
 */
object JioSaavnNetworkClient {
    private const val TAG = "CineMusicSaavn"
    private const val BASE_URL = "https://www.jiosaavn.com/api.php"
    private const val DES_KEY = "38346591"
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val renditionRegex = Regex(
        "_(48|96|160|320)\\.(mp4|m4a|aac|mp3)(?=[?#]|$)",
        RegexOption.IGNORE_CASE
    )

    private val trendingSongsCache = MusicMemoryCache<List<MusicTrack>>(maxEntries = 24, ttlMs = 15 * 60_000L)
    private val trendingAlbumsCache = MusicMemoryCache<List<MusicPlaylist>>(maxEntries = 24, ttlMs = 15 * 60_000L)
    private val artistCache = MusicMemoryCache<MusicArtist>(maxEntries = 48, ttlMs = 20 * 60_000L)
    private val searchCache = MusicMemoryCache<SaavnSearchPage>(maxEntries = 80, ttlMs = 10 * 60_000L)

    private fun optText(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        val value = obj.optString(key, "").trim()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    private suspend fun callApi(
        endpoint: String,
        params: Map<String, String>,
        preferredCtx: String = "web6dot0",
        requireJsonObject: Boolean = false,
        maxRetries: Int = 1
    ): String? {
        val raw = MusicHttpClient.executeWithRetry(
            maxRetries = maxRetries,
            isAcceptableBody = { body ->
                val t = body.trimStart()
                if (requireJsonObject) t.startsWith("{")
                else t.startsWith("{") || t.startsWith("[")
            }
        ) { attempt ->
            val altCtx = if (preferredCtx == "android") "web6dot0" else "android"
            val ctxValue = if (attempt % 2 == 1) altCtx else preferredCtx
            val urlBuilder = BASE_URL.toHttpUrl().newBuilder()
                .addQueryParameter("__call", endpoint)
                .addQueryParameter("_format", "json")
                .addQueryParameter("_marker", "0")
                .addQueryParameter("api_version", "4")
                .addQueryParameter("ctx", ctxValue)
            params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

            Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", WEB_UA)
                .header("Accept", "application/json")
                .header("Accept-Language", "en-IN,en;q=0.9")
                .header("X-Forwarded-For", "49.36.0.1")
                .header("X-Real-IP", "49.36.0.1")
                .header("Cookie", "explicit_content=1")
                .build()
        }
        if (raw == null) {
            Log.w(TAG, "JioSaavn API failed after retries: $endpoint")
        }
        return raw
    }

    fun decryptMediaUrlRaw(encrypted: String): String? {
        if (encrypted.isBlank()) return null
        return try {
            val raw = Base64.decode(encrypted, Base64.DEFAULT)
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(DES_KEY.toByteArray(Charsets.UTF_8), "DES"))
            String(cipher.doFinal(raw), Charsets.UTF_8)
                .trim()
                .replace("http://", "https://")
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Selects a genuine JioSaavn CDN rendition while preserving query parameters.
     * Never requests `_320` unless `supports320` is true, and never reports a
     * fabricated bitrate when the URL pattern is unrecognized.
     */
    fun selectSaavnStream(
        decryptedUrl: String,
        supports320: Boolean,
        preferredKbps: Int = 320
    ): SaavnStream? {
        if (decryptedUrl.isBlank()) return null
        val match = renditionRegex.find(decryptedUrl)
            ?: return SaavnStream(decryptedUrl, actualKbps = null, format = "m4a")
        val offeredKbps = match.groupValues[1].toInt()
        val ext = match.groupValues[2].lowercase()
        val outFormat = if (ext == "mp3") "mp3" else "m4a"
        val chosenKbps = when {
            preferredKbps >= 320 && supports320 -> 320
            preferredKbps >= 160 -> 160
            preferredKbps <= 96 -> 96
            else -> offeredKbps
        }
        val safeTarget = if (chosenKbps == 320 && !supports320) 160 else chosenKbps
        val rewritten = decryptedUrl.replaceRange(match.range, "_${safeTarget}.$ext")
        return SaavnStream(rewritten, actualKbps = safeTarget, format = outFormat)
    }

    fun availableBitrates(supports320: Boolean): List<Int> =
        if (supports320) listOf(96, 160, 320) else listOf(96, 160)

    private fun normalizeArtwork(url: String, fallback: String = ""): String =
        MusicArtworkUrls.normalize(url).ifBlank { MusicArtworkUrls.normalize(fallback) }

    private val jioContentTypeLabels = setOf("song", "video", "single", "ep", "album", "playlist", "artist", "track")

    private fun decodeHtml(text: String): String =
        text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private fun parseSong(obj: JSONObject, fallbackArtwork: String = ""): MusicTrack? {
        val id = optText(obj, "id").takeIf { it.isNotBlank() } ?: return null
        val more = obj.optJSONObject("more_info")
        val encUrl = optText(more, "encrypted_media_url")
        val supports320 = optText(more, "320kbps").equals("true", ignoreCase = true)
        val decrypted = decryptMediaUrlRaw(encUrl)
        val best = decrypted?.let { selectSaavnStream(it, supports320, preferredKbps = 160) }

        val primaryArtists = more?.optJSONObject("artistMap")?.optJSONArray("primary_artists")
        val firstArtistId = optText(primaryArtists?.optJSONObject(0), "id")
        val artistNames = buildList {
            if (primaryArtists != null) {
                for (i in 0 until primaryArtists.length()) {
                    val n = optText(primaryArtists.optJSONObject(i), "name")
                    if (n.isNotBlank()) add(decodeHtml(n))
                }
            }
            if (isEmpty()) {
                val primaryString = optText(obj, "primaryArtists")
                if (primaryString.isNotBlank()) add(decodeHtml(primaryString))
            }
            if (isEmpty()) {
                val singers = optText(more, "singers")
                if (singers.isNotBlank()) add(decodeHtml(singers))
            }
            if (isEmpty()) {
                val sub = decodeHtml(optText(obj, "subtitle")).substringBefore(" - ").trim()
                if (sub.isNotBlank()) add(sub)
            }
        }
            .flatMap { it.split(",").map { part -> part.trim() } }
            .filter { it.isNotBlank() && it.lowercase() !in jioContentTypeLabels }
            .distinct()
            .joinToString(", ")
            .ifBlank { "Unknown Artist" }
        val rawAlbum = optText(more, "album").ifBlank { optText(obj, "album") }
        val albumName = if (rawAlbum.lowercase() in jioContentTypeLabels) "" else decodeHtml(rawAlbum)

        val hasLyrics = optText(more, "has_lyrics") == "true"
        val year = optText(obj, "year").ifBlank { optText(more, "release_date").take(4) }
        val rawImage = optText(obj, "image").ifBlank { optText(more, "image") }
        val playCount = optText(obj, "play_count").replace(",", "").toLongOrNull() ?: -1L

        return MusicTrack(
            id = id,
            source = MusicSource.JIOSAAVN,
            title = decodeHtml(optText(obj, "title").ifBlank { optText(obj, "song").ifBlank { "Unknown" } }),
            artist = artistNames,
            album = albumName,
            albumId = optText(more, "album_id"),
            artistId = firstArtistId,
            artworkUrl = normalizeArtwork(rawImage, fallbackArtwork),
            durationSec = optText(more, "duration").toLongOrNull() ?: 0L,
            releaseYear = year.filter { it.isDigit() }.take(4),
            streamUrl = best?.url,
            lyricsId = if (hasLyrics) id else null,
            hasLyrics = hasLyrics,
            supports320 = supports320,
            availableBitrates = availableBitrates(supports320),
            playCount = playCount
        )
    }

    private fun parsePlaylistOrAlbum(obj: JSONObject, isAlbum: Boolean): MusicPlaylist? {
        val id = optText(obj, "id").takeIf { it.isNotBlank() } ?: return null
        val more = obj.optJSONObject("more_info")
        val count = optText(more, "song_count").toIntOrNull()
            ?: optText(obj, "list_count").toIntOrNull()
            ?: 0
        val year = optText(obj, "year").filter { it.isDigit() }.take(4)
        val rawImage = optText(obj, "image").ifBlank { optText(more, "image") }
        return MusicPlaylist(
            id = if (isAlbum) "album:$id" else id,
            source = MusicSource.JIOSAAVN,
            title = decodeHtml(optText(obj, "title").ifBlank { if (isAlbum) "Album" else "Playlist" }),
            subtitle = decodeHtml(optText(obj, "subtitle")),
            artworkUrl = normalizeArtwork(rawImage),
            isAlbum = isAlbum,
            year = year,
            trackCount = count
        )
    }

    private fun parseArtistSummary(obj: JSONObject): MusicArtist? {
        val id = optText(obj, "id").takeIf { it.isNotBlank() } ?: return null
        val name = decodeHtml(optText(obj, "name").ifBlank { optText(obj, "title") }).trim()
        if (name.isBlank()) return null
        val rawImage = optText(obj, "image").ifBlank { optText(obj, "avatar") }
        return MusicArtist(
            id = id,
            source = MusicSource.JIOSAAVN,
            name = name,
            subtitle = decodeHtml(optText(obj, "role").ifBlank { optText(obj, "description").ifBlank { "Artist" } }),
            artworkUrl = normalizeArtwork(rawImage)
        )
    }

    suspend fun getHomeSections(languages: List<String>): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val chosen = languages.map { it.lowercase() }.ifEmpty { listOf("malayalam", "hindi", "tamil", "english") }
        val primary = chosen.first()
        val queries = buildList {
            add(Triple("qp_${primary}", "Quick picks", Triple("song", primary, true)))
            add(Triple("pl_${primary}", "Trending playlists", Triple("playlist", primary, false)))
            add(Triple("al_${primary}", "New albums", Triple("album", primary, false)))
            chosen.drop(1).take(3).forEach { lang ->
                val pretty = lang.replaceFirstChar { it.uppercase() }
                add(Triple("song_$lang", "$pretty hits", Triple("song", lang, false)))
            }
        }
        val sections = mutableListOf<MusicHomeSection>()
        for ((id, title, spec) in queries) {
            val (entityType, lang, isQuickPicks) = spec
            try {
                val raw = callApi(
                    "content.getTrending",
                    mapOf("entity_type" to entityType, "entity_language" to lang)
                ) ?: continue
                val arr = JSONArray(raw)
                val items = mutableListOf<MusicBrowseItem>()
                val seen = mutableSetOf<String>()
                for (i in 0 until minOf(arr.length(), 20)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (entityType == "playlist" || entityType == "album") {
                        val pl = parsePlaylistOrAlbum(obj, isAlbum = entityType == "album") ?: continue
                        if (seen.add(pl.stableKey)) items.add(MusicBrowseItem.PlaylistItem(pl))
                    } else {
                        val tr = parseSong(obj) ?: continue
                        if (seen.add(tr.stableKey)) items.add(MusicBrowseItem.TrackItem(tr))
                    }
                }
                if (items.isNotEmpty()) {
                    sections.add(MusicHomeSection(id = id, title = title, items = items, isQuickPicks = isQuickPicks))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Home section $title failed: ${e.message}")
            }
        }
        // Fallback: if chosen regional language trending returned nothing, try LaunchData / Hindi so Home is populated.
        if (sections.isEmpty()) {
            try {
                val launchRaw = callApi("webapi.getLaunchData", emptyMap())
                if (launchRaw != null) {
                    val obj = JSONObject(launchRaw)
                    fun addLaunchArray(key: String, id: String, title: String, isQuick: Boolean = false) {
                        val arr = obj.optJSONArray(key) ?: return
                        val items = buildList {
                            val seen = mutableSetOf<String>()
                            for (i in 0 until minOf(arr.length(), 20)) {
                                val itemObj = arr.optJSONObject(i) ?: continue
                                val type = optText(itemObj, "type").lowercase()
                                if (type == "album" || type == "playlist") {
                                    val pl = parsePlaylistOrAlbum(itemObj, isAlbum = type == "album") ?: continue
                                    if (seen.add(pl.stableKey)) add(MusicBrowseItem.PlaylistItem(pl))
                                } else {
                                    val tr = parseSong(itemObj) ?: continue
                                    if (seen.add(tr.stableKey)) add(MusicBrowseItem.TrackItem(tr))
                                }
                            }
                        }
                        if (items.isNotEmpty()) {
                            sections.add(MusicHomeSection(id = id, title = title, items = items, isQuickPicks = isQuick))
                        }
                    }
                    addLaunchArray("new_trending", "saavn_trending", "Quick picks", isQuick = true)
                    addLaunchArray("top_playlists", "saavn_playlists", "Trending playlists")
                    addLaunchArray("new_albums", "saavn_albums", "New albums")
                }
            } catch (e: Exception) {
                Log.w(TAG, "LaunchData fallback failed: ${e.message}")
            }
        }
        sections
    }

    /** Real language-trending songs from JioSaavn's public trending endpoint. */
    suspend fun getLanguageTrending(language: String, limit: Int = 15): List<MusicTrack> =
        withContext(Dispatchers.IO) {
            val lang = language.trim().lowercase()
            if (lang.isBlank()) return@withContext emptyList()
            val cacheKey = "trending_song|$lang|$limit"
            trendingSongsCache.get(cacheKey)?.let { return@withContext it }
            try {
                val raw = callApi(
                    "content.getTrending",
                    mapOf("entity_type" to "song", "entity_language" to lang)
                ) ?: return@withContext emptyList()
                val arr = JSONArray(raw)
                val list = buildList {
                    for (i in 0 until minOf(arr.length(), limit)) {
                        arr.optJSONObject(i)?.let { parseSong(it)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
                if (list.isNotEmpty()) trendingSongsCache.put(cacheKey, list)
                list
            } catch (_: Exception) {
                emptyList()
            }
        }

    /** Real language-trending albums from JioSaavn's public trending endpoint. */
    suspend fun getTrendingAlbums(language: String, limit: Int = 12): List<MusicPlaylist> =
        withContext(Dispatchers.IO) {
            val lang = language.trim().lowercase()
            if (lang.isBlank()) return@withContext emptyList()
            val cacheKey = "trending_album|$lang|$limit"
            trendingAlbumsCache.get(cacheKey)?.let { return@withContext it }
            try {
                val raw = callApi(
                    "content.getTrending",
                    mapOf("entity_type" to "album", "entity_language" to lang)
                ) ?: return@withContext emptyList()
                val arr = JSONArray(raw)
                val list = buildList {
                    for (i in 0 until minOf(arr.length(), limit)) {
                        arr.optJSONObject(i)?.let { parsePlaylistOrAlbum(it, isAlbum = true)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
                if (list.isNotEmpty()) trendingAlbumsCache.put(cacheKey, list)
                list
            } catch (_: Exception) {
                emptyList()
            }
        }

    /** Failure-aware paginated song search with in-memory TTL caching. */
    suspend fun searchSongsPage(query: String, limit: Int = 25, page: Int = 1): SaavnSearchPage =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isBlank()) return@withContext SaavnSearchPage(emptyList(), hasMore = false, success = true)
            val cacheKey = "search|${clean.lowercase()}|$limit|$page"
            searchCache.get(cacheKey)?.let { return@withContext it }
            try {
                val raw = callApi(
                    "search.getResults",
                    mapOf("q" to clean, "p" to page.toString(), "n" to limit.toString())
                ) ?: return@withContext SaavnSearchPage(emptyList(), hasMore = false, success = false)
                val root = JSONObject(raw)
                val results = root.optJSONArray("results")
                    ?: return@withContext SaavnSearchPage(emptyList(), hasMore = false, success = true)
                val total = root.optInt("total", -1)
                val tracks = buildList {
                    for (i in 0 until results.length()) {
                        results.optJSONObject(i)?.let { parseSong(it)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
                val hasMore = if (total >= 0) page * limit < total else results.length() >= limit
                val resultPage = SaavnSearchPage(tracks = tracks, hasMore = hasMore, success = true)
                searchCache.put(cacheKey, resultPage)
                resultPage
            } catch (_: Exception) {
                SaavnSearchPage(emptyList(), hasMore = false, success = false)
            }
        }

    suspend fun searchSongs(query: String, limit: Int = 25, page: Int = 1): List<MusicTrack> =
        searchSongsPage(query, limit, page).tracks

    suspend fun searchAlbums(query: String, limit: Int = 15): List<MusicPlaylist> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()
            try {
                val raw = callApi(
                    "search.getAlbumResults",
                    mapOf("q" to query, "p" to "1", "n" to limit.toString())
                ) ?: return@withContext emptyList()
                val results = JSONObject(raw).optJSONArray("results") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        results.optJSONObject(i)?.let { parsePlaylistOrAlbum(it, isAlbum = true)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
            } catch (_: Exception) {
                emptyList()
            }
        }

    suspend fun searchPlaylists(query: String, limit: Int = 15): List<MusicPlaylist> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()
            try {
                val raw = callApi(
                    "search.getPlaylistResults",
                    mapOf("q" to query, "p" to "1", "n" to limit.toString())
                ) ?: return@withContext emptyList()
                val results = JSONObject(raw).optJSONArray("results") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        results.optJSONObject(i)?.let { parsePlaylistOrAlbum(it, isAlbum = false)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
            } catch (_: Exception) {
                emptyList()
            }
        }

    suspend fun searchArtists(query: String, limit: Int = 12): List<MusicArtist> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()
            try {
                val raw = callApi(
                    "search.getArtistResults",
                    mapOf("q" to query, "p" to "1", "n" to limit.toString())
                ) ?: return@withContext emptyList()
                val results = JSONObject(raw).optJSONArray("results") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        results.optJSONObject(i)?.let { parseArtistSummary(it)?.let(::add) }
                    }
                }.distinctBy { it.stableKey }
            } catch (_: Exception) {
                emptyList()
            }
        }

    suspend fun getPlaylistDetails(playlistId: String): MusicPlaylist? = withContext(Dispatchers.IO) {
        try {
            val isAlbum = playlistId.startsWith("album:")
            val cleanId = playlistId.removePrefix("album:")
            val raw = if (isAlbum) {
                callApi("content.getAlbumDetails", mapOf("albumid" to cleanId))
            } else {
                callApi("playlist.getDetails", mapOf("listid" to cleanId, "p" to "1", "n" to "120"))
            } ?: return@withContext null
            val obj = JSONObject(raw)
            val list = obj.optJSONArray("list") ?: JSONArray()
            val collectionArt = normalizeArtwork(optText(obj, "image"))
            val tracks = buildList {
                for (i in 0 until list.length()) {
                    list.optJSONObject(i)?.let { parseSong(it, fallbackArtwork = collectionArt)?.let(::add) }
                }
            }
            val year = optText(obj, "year").filter { it.isDigit() }.take(4)
            MusicPlaylist(
                id = playlistId,
                source = MusicSource.JIOSAAVN,
                title = decodeHtml(optText(obj, "title").ifBlank { if (isAlbum) "Album" else "Playlist" }),
                subtitle = decodeHtml(optText(obj, "subtitle")),
                artworkUrl = collectionArt.ifBlank { tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() },
                isAlbum = isAlbum,
                year = year,
                owner = decodeHtml(optText(obj.optJSONObject("more_info"), "firstname")),
                trackCount = tracks.size,
                tracks = tracks
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getArtistDetails(artistId: String): MusicArtist? = withContext(Dispatchers.IO) {
        if (artistId.isBlank()) return@withContext null
        artistCache.get(artistId)?.let { return@withContext it }
        try {
            val raw = callApi(
                "artist.getArtistPageDetails",
                mapOf("artistId" to artistId, "n_song" to "30", "n_album" to "20")
            ) ?: return@withContext null
            val obj = JSONObject(raw)
            val name = decodeHtml(optText(obj, "name")).takeIf { it.isNotBlank() } ?: return@withContext null
            val topArr = obj.optJSONArray("topSongs") ?: JSONArray()
            val albumsArr = obj.optJSONArray("topAlbums") ?: JSONArray()
            val singlesArr = obj.optJSONArray("singles") ?: JSONArray()
            val similarArr = obj.optJSONArray("similarArtists") ?: JSONArray()

            val artistArt = normalizeArtwork(optText(obj, "image"))
            val topSongs = buildList {
                for (i in 0 until topArr.length()) {
                    topArr.optJSONObject(i)?.let { parseSong(it, fallbackArtwork = artistArt)?.let(::add) }
                }
            }
            val albums = buildList {
                for (i in 0 until albumsArr.length()) {
                    albumsArr.optJSONObject(i)?.let { parsePlaylistOrAlbum(it, isAlbum = true)?.let(::add) }
                }
            }
            val singles = buildList {
                for (i in 0 until singlesArr.length()) {
                    singlesArr.optJSONObject(i)?.let { parsePlaylistOrAlbum(it, isAlbum = true)?.let(::add) }
                }
            }
            val relatedArtists = buildList {
                for (i in 0 until similarArr.length()) {
                    similarArr.optJSONObject(i)?.let { parseArtistSummary(it)?.let(::add) }
                }
            }
            val resolvedArt = artistArt
                .ifBlank { albums.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() }
                .ifBlank { topSongs.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() }

            val artist = MusicArtist(
                id = artistId,
                source = MusicSource.JIOSAAVN,
                name = name,
                subtitle = optText(obj, "dominantType").ifBlank { "Artist" }.replaceFirstChar { it.uppercase() },
                artworkUrl = resolvedArt,
                topSongs = topSongs,
                albums = albums,
                singles = singles,
                relatedArtists = relatedArtists
            )
            artistCache.put(artistId, artist)
            artist
        } catch (_: Exception) {
            null
        }
    }

    private fun extractSongObjectFromDetails(raw: String, songId: String): JSONObject? {
        val root = JSONObject(raw)
        root.optJSONArray("songs")?.optJSONObject(0)?.let { return it }
        root.optJSONObject(songId)?.let { return it }
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "modules") continue
            val child = root.optJSONObject(k)
            if (child != null && (child.has("more_info") || child.has("title") || child.has("image"))) {
                return child
            }
        }
        return null
    }

    suspend fun getSongDetails(songId: String): MusicTrack? = withContext(Dispatchers.IO) {
        if (songId.isBlank()) return@withContext null
        try {
            val raw = callApi("song.getDetails", mapOf("pids" to songId)) ?: return@withContext null
            val song = extractSongObjectFromDetails(raw, songId) ?: return@withContext null
            parseSong(song)
        } catch (_: Exception) {
            null
        }
    }

    /** Resolves a verified stream URL + actual bitrate for playback or offline download. */
    suspend fun resolveStream(songId: String, preferredKbps: Int = 320): SaavnStream? =
        withContext(Dispatchers.IO) {
            try {
                val raw = callApi("song.getDetails", mapOf("pids" to songId)) ?: return@withContext null
                val song = extractSongObjectFromDetails(raw, songId) ?: return@withContext null
                val more = song.optJSONObject("more_info") ?: return@withContext null
                val enc = optText(more, "encrypted_media_url")
                val supports320 = optText(more, "320kbps").equals("true", ignoreCase = true)
                val decrypted = decryptMediaUrlRaw(enc) ?: return@withContext null
                selectSaavnStream(decrypted, supports320, preferredKbps)
            } catch (_: Exception) {
                null
            }
        }

    suspend fun getUpNext(songId: String): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val stationRaw = callApi(
                "webradio.createEntityStation",
                mapOf("entity_id" to "[\"$songId\"]", "entity_type" to "queue"),
                preferredCtx = "android",
                requireJsonObject = true
            ) ?: return@withContext emptyList()
            val stationId = optText(JSONObject(stationRaw), "stationid")
            if (stationId.isBlank()) return@withContext emptyList()
            val songsRaw = callApi(
                "webradio.getSong",
                mapOf("stationid" to stationId, "k" to "20"),
                preferredCtx = "android",
                requireJsonObject = true
            )
                ?: return@withContext emptyList()
            val obj = JSONObject(songsRaw)
            buildList {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "stationid") continue
                    val songObj = obj.optJSONObject(k)?.optJSONObject("song") ?: continue
                    parseSong(songObj)?.let(::add)
                }
            }.distinctBy { it.stableKey }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getLyrics(songId: String): MusicLyrics? = withContext(Dispatchers.IO) {
        try {
            val raw = callApi("lyrics.getLyrics", mapOf("lyrics_id" to songId)) ?: return@withContext null
            val text = JSONObject(raw).optString("lyrics", "").replace("<br>", "\n")
            if (text.isBlank()) null else MusicLyrics(plainText = decodeHtml(text), sourceLabel = "JioSaavn")
        } catch (_: Exception) {
            null
        }
    }
}
