package com.example.music

import com.example.data.model.MusicArtist
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.YouTubeMusicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.Calendar
import java.util.Locale

/**
 * Clean-room Bichord recommendation engine for CineVault Music Home.
 *
 * Builds seven strictly ordered sections using only genuine provider responses
 * (YouTube Music & JioSaavn) and the listener's real favorites, likes, and history:
 * 1. Trending Now
 * 2. Popular Songs
 * 3. Recommended For You
 * 4. Similar Songs & Artists
 * 5. Recently Released
 * 6. Regional Music
 * 7. Soundtracks & BGM
 *
 * A single shared seen-set enforces global deduplication across all sections by
 * both stable ID and canonical recording key. Empty sections are omitted rather
 * than populated with placeholder items.
 */
object BichordRecommendations {

    const val ID_TRENDING_NOW = "bichord_trending_now"
    const val ID_POPULAR_SONGS = "bichord_popular_songs"
    const val ID_RECOMMENDED_FOR_YOU = "bichord_recommended_for_you"
    const val ID_SIMILAR_SONGS_ARTISTS = "bichord_similar_songs_artists"
    const val ID_RECENTLY_RELEASED = "bichord_recently_released"
    const val ID_REGIONAL_MUSIC = "bichord_regional_music"
    const val ID_SOUNDTRACKS_BGM = "bichord_soundtracks_bgm"

    const val TITLE_TRENDING_NOW = "Trending Now"
    const val TITLE_POPULAR_SONGS = "Popular Songs"
    const val TITLE_RECOMMENDED_FOR_YOU = "Recommended For You"
    const val TITLE_SIMILAR_SONGS_ARTISTS = "Similar Songs & Artists"
    const val TITLE_RECENTLY_RELEASED = "Recently Released"
    const val TITLE_REGIONAL_MUSIC = "Regional Music"
    const val TITLE_SOUNDTRACKS_BGM = "Soundtracks & BGM"

    const val FAVORITE_ARTIST_WEIGHT = 3.0
    const val LIKED_ARTIST_WEIGHT = 2.0
    const val HISTORY_ARTIST_WEIGHT = 1.0

    data class TasteArtist(
        val name: String,
        val artistId: String = "",
        val source: MusicSource = MusicSource.JIOSAAVN
    )

    data class WeightedArtist(
        val name: String,
        val artistId: String,
        val source: MusicSource,
        val weight: Double
    )

    data class Request(
        val languages: List<String>,
        val jioEnabled: Boolean,
        val ytEnabled: Boolean,
        val history: List<MusicTrack> = emptyList(),
        val liked: List<MusicTrack> = emptyList(),
        val favoriteArtists: List<TasteArtist> = emptyList(),
        val currentTrack: MusicTrack? = null,
        val refreshNonce: Int = 0,
        val year: Int = Calendar.getInstance().get(Calendar.YEAR),
        val maxItemsPerSection: Int = 16,
        val isHidden: (MusicTrack) -> Boolean = { false }
    )

    interface DataSource {
        suspend fun ytExploreTrending(limit: Int): List<MusicTrack>
        suspend fun ytSignedInHome(limit: Int): List<MusicTrack> = emptyList()
        suspend fun ytSignedInHistory(limit: Int): List<MusicTrack> = emptyList()
        suspend fun ytSearchSongs(query: String, limit: Int): List<MusicTrack>
        suspend fun ytUpNext(videoId: String, limit: Int): List<MusicTrack>
        suspend fun jioTrendingSongs(language: String, limit: Int): List<MusicTrack>
        suspend fun jioTrendingAlbums(language: String, limit: Int): List<MusicPlaylist>
        suspend fun jioSearchSongs(query: String, limit: Int): List<MusicTrack>
        suspend fun jioUpNext(songId: String): List<MusicTrack>
        suspend fun jioArtistDetails(artistId: String): MusicArtist?
    }

    object LiveDataSource : DataSource {
        override suspend fun ytExploreTrending(limit: Int): List<MusicTrack> =
            YouTubeMusicClient.getExploreTrending(limit)

        override suspend fun ytSignedInHome(limit: Int): List<MusicTrack> =
            YouTubeMusicClient.getSignedInHomeTracks(limit)

        override suspend fun ytSignedInHistory(limit: Int): List<MusicTrack> =
            YouTubeMusicClient.getSignedInHistory(limit)

        override suspend fun ytSearchSongs(query: String, limit: Int): List<MusicTrack> =
            YouTubeMusicClient.searchSongs(query, limit)

        override suspend fun ytUpNext(videoId: String, limit: Int): List<MusicTrack> =
            YouTubeMusicClient.getUpNext(videoId, limit)

        override suspend fun jioTrendingSongs(language: String, limit: Int): List<MusicTrack> =
            JioSaavnNetworkClient.getLanguageTrending(language, limit)

        override suspend fun jioTrendingAlbums(language: String, limit: Int): List<MusicPlaylist> =
            JioSaavnNetworkClient.getTrendingAlbums(language, limit)

        override suspend fun jioSearchSongs(query: String, limit: Int): List<MusicTrack> =
            JioSaavnNetworkClient.searchSongs(query, limit)

        override suspend fun jioUpNext(songId: String): List<MusicTrack> =
            JioSaavnNetworkClient.getUpNext(songId)

        override suspend fun jioArtistDetails(artistId: String): MusicArtist? =
            JioSaavnNetworkClient.getArtistDetails(artistId)
    }

    private suspend fun <T> safeCall(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Ranks listener artists with weights: favorites > likes > history, decaying with recency. */
    fun rankTasteArtists(
        favoriteArtists: List<TasteArtist>,
        liked: List<MusicTrack>,
        history: List<MusicTrack>,
        limit: Int = 8
    ): List<WeightedArtist> {
        data class Acc(var name: String, var artistId: String, var source: MusicSource, var weight: Double)

        val byKey = LinkedHashMap<String, Acc>()

        fun add(name: String, artistId: String, source: MusicSource, amount: Double) {
            val clean = name.trim()
            if (clean.isBlank() || MusicMatching.isPlaceholderArtist(clean)) return
            val key = MusicSearchIntelligence.foldLatinPhonetics(MusicSearchIntelligence.normalizeText(clean))
            if (key.isBlank()) return
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = Acc(clean, artistId, source, amount)
            } else {
                existing.weight += amount
                if (existing.artistId.isBlank() && artistId.isNotBlank()) {
                    existing.artistId = artistId
                    existing.source = source
                }
            }
        }

        fun displayPrimaryArtist(raw: String): String {
            val split = Regex("\\s*(?:,|&|/|;|\\bfeat\\.?|\\bft\\.?|\\bwith\\b|\\band\\b|\\bx\\b|\\u00d7)\\s*", RegexOption.IGNORE_CASE)
            return raw.split(split).map { it.trim() }.firstOrNull { it.isNotBlank() && !it.equals("Unknown Artist", true) }.orEmpty()
        }

        favoriteArtists.take(12).forEachIndexed { idx, a ->
            val decay = 1.0 / (1.0 + idx * 0.12)
            add(a.name, a.artistId, a.source, FAVORITE_ARTIST_WEIGHT * decay)
        }
        liked.take(20).forEachIndexed { idx, t ->
            val primary = displayPrimaryArtist(t.artist)
            val decay = 1.0 / (1.0 + idx * 0.10)
            add(primary, t.artistId, t.source, LIKED_ARTIST_WEIGHT * decay)
        }
        history.take(25).forEachIndexed { idx, t ->
            val primary = displayPrimaryArtist(t.artist)
            val decay = 1.0 / (1.0 + idx * 0.08)
            add(primary, t.artistId, t.source, HISTORY_ARTIST_WEIGHT * decay)
        }

        return byKey.values
            .sortedByDescending { it.weight }
            .take(limit)
            .map { WeightedArtist(it.name, it.artistId, it.source, it.weight) }
    }

    /** Deterministically rotates items without inventing or altering content. */
    fun <T> rotate(items: List<T>, nonce: Int): List<T> {
        if (nonce <= 0 || items.size <= 1) return items
        val shift = ((nonce * 3) % items.size).let { if (it == 0) 1 else it }
        return items.drop(shift) + items.take(shift)
    }

    private fun isPlayableMusicTrack(track: MusicTrack, request: Request): Boolean {
        if (track.title.isBlank()) return false
        if (track.isUnavailable || track.isRadioStream || track.isPodcast) return false
        if (track.musicVideoType.equals("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", ignoreCase = true)) return false
        if (request.isHidden(track)) return false
        return true
    }

    private fun <T> roundRobin(buckets: List<List<T>>, maxItems: Int): List<T> {
        if (buckets.isEmpty() || maxItems <= 0) return emptyList()
        val out = mutableListOf<T>()
        var round = 0
        while (out.size < maxItems) {
            var progressed = false
            for (bucket in buckets) {
                if (round < bucket.size) {
                    out.add(bucket[round])
                    progressed = true
                    if (out.size >= maxItems) return out
                }
            }
            if (!progressed) break
            round++
        }
        return out
    }

    suspend fun build(
        request: Request,
        dataSource: DataSource = LiveDataSource
    ): List<MusicHomeSection> = coroutineScope {
        if (!request.jioEnabled && !request.ytEnabled) return@coroutineScope emptyList()
        val langs = request.languages.map { it.trim() }.filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .ifEmpty { listOf("Malayalam", "Tamil", "Hindi", "English") }
        val primaryLang = langs.first()
        val secondaryLang = langs.getOrNull(1)
        val perSection = request.maxItemsPerSection.coerceAtLeast(1)

        val tasteArtists = rankTasteArtists(request.favoriteArtists, request.liked, request.history, limit = 6)
        val heardStable = (request.history + request.liked).map { it.stableKey }.toSet()
        val heardCanonical = (request.history + request.liked).map { MusicSearchIntelligence.canonicalRecordingKey(it) }.toSet()

        val similarSeed = request.currentTrack
            ?.takeIf { isPlayableMusicTrack(it, request) }
            ?: request.history.firstOrNull { isPlayableMusicTrack(it, request) }
            ?: request.liked.firstOrNull { isPlayableMusicTrack(it, request) }

        // Fetch genuine inputs concurrently for snappy Home load.
        val ytExploreDeferred = async {
            if (request.ytEnabled) safeCall { dataSource.ytExploreTrending(perSection + 8) }.orEmpty() else emptyList()
        }
        val ytSignedInHomeDeferred = async {
            if (request.ytEnabled) safeCall { dataSource.ytSignedInHome(perSection + 8) }.orEmpty() else emptyList()
        }
        val ytSignedInHistoryDeferred = async {
            if (request.ytEnabled) safeCall { dataSource.ytSignedInHistory(20) }.orEmpty() else emptyList()
        }
        val jioTrendingByLangDeferred = langs.take(6).map { lang ->
            lang to async {
                if (request.jioEnabled) safeCall { dataSource.jioTrendingSongs(lang, perSection + 8) }.orEmpty() else emptyList()
            }
        }
        val ytPopularPrimaryDeferred = async {
            if (request.ytEnabled) safeCall { dataSource.ytSearchSongs("top $primaryLang songs", perSection + 8) }.orEmpty() else emptyList()
        }
        val ytNewReleasesDeferred = async {
            if (request.ytEnabled) {
                val p1 = safeCall { dataSource.ytSearchSongs("new $primaryLang songs ${request.year}", perSection + 6) }.orEmpty()
                val p2 = if (p1.size < perSection && secondaryLang != null) {
                    safeCall { dataSource.ytSearchSongs("new $secondaryLang songs ${request.year}", perSection) }.orEmpty()
                } else emptyList()
                p1 + p2
            } else emptyList()
        }
        val jioNewAlbumsDeferred = async {
            if (request.jioEnabled && !request.ytEnabled) {
                safeCall { dataSource.jioTrendingAlbums(primaryLang, perSection) }.orEmpty()
            } else emptyList()
        }
        val ytRegionalDeferred = langs.take(6).map { lang ->
            lang to async {
                if (request.ytEnabled) safeCall { dataSource.ytSearchSongs("popular $lang songs", 10) }.orEmpty() else emptyList()
            }
        }
        val bgmDeferred = async {
            val ytBgm = if (request.ytEnabled) {
                val a = safeCall { dataSource.ytSearchSongs("$primaryLang BGM", perSection) }.orEmpty()
                val b = safeCall { dataSource.ytSearchSongs("$primaryLang movie soundtrack", perSection) }.orEmpty()
                a + b
            } else emptyList()
            val jioBgm = if (request.jioEnabled) {
                val rawA = safeCall { dataSource.jioSearchSongs("$primaryLang soundtrack", perSection) }.orEmpty()
                val rawB = safeCall { dataSource.jioSearchSongs("$primaryLang BGM", perSection) }.orEmpty()
                MusicSearchIntelligence.rankAndFilter(rawA + rawB, "$primaryLang soundtrack BGM", request.year)
            } else emptyList()
            ytBgm + jioBgm
        }
        val tasteSongsDeferred = async {
            if (tasteArtists.isEmpty()) return@async emptyList<MusicTrack>()
            tasteArtists.take(3).map { artist ->
                async {
                    val out = mutableListOf<MusicTrack>()
                    if (request.jioEnabled && artist.source == MusicSource.JIOSAAVN && artist.artistId.isNotBlank()) {
                        val details = safeCall { dataSource.jioArtistDetails(artist.artistId) }
                        if (details != null) {
                            out.addAll(details.topSongs)
                            details.relatedArtists.take(2).forEach { rel ->
                                val relDetails = safeCall { dataSource.jioArtistDetails(rel.id) }
                                if (relDetails != null) out.addAll(relDetails.topSongs.take(4))
                            }
                        }
                    }
                    if (out.isEmpty() && request.ytEnabled) {
                        out.addAll(safeCall { dataSource.ytSearchSongs(artist.name, 10) }.orEmpty())
                    }
                    if (out.isEmpty() && request.jioEnabled) {
                        out.addAll(safeCall { dataSource.jioSearchSongs(artist.name, 10) }.orEmpty())
                    }
                    out
                }
            }.awaitAll().flatten()
        }
        val similarDeferred = async {
            if (similarSeed == null) return@async emptyList<MusicTrack>()
            val ytSim = async {
                if (request.ytEnabled && similarSeed.source == MusicSource.YTMUSIC && similarSeed.id.length == 11) {
                    safeCall { dataSource.ytUpNext(similarSeed.id, perSection + 6) }.orEmpty()
                } else emptyList()
            }
            val jioSim = async {
                if (request.jioEnabled && similarSeed.source == MusicSource.JIOSAAVN && similarSeed.id.isNotBlank()) {
                    safeCall { dataSource.jioUpNext(similarSeed.id) }.orEmpty()
                } else emptyList()
            }
            val relatedArtistSongs = async {
                val relArtistId = similarSeed.artistId.takeIf { similarSeed.source == MusicSource.JIOSAAVN && it.isNotBlank() }
                    ?: tasteArtists.firstOrNull { it.source == MusicSource.JIOSAAVN && it.artistId.isNotBlank() }?.artistId
                    ?: return@async emptyList<MusicTrack>()
                if (!request.jioEnabled) return@async emptyList<MusicTrack>()
                val details = safeCall { dataSource.jioArtistDetails(relArtistId) } ?: return@async emptyList<MusicTrack>()
                details.relatedArtists.take(3).map { rel ->
                    async { safeCall { dataSource.jioArtistDetails(rel.id) }?.topSongs?.take(5).orEmpty() }
                }.awaitAll().flatten()
            }
            ytSim.await() + jioSim.await() + relatedArtistSongs.await()
        }

        val ytExplore = ytExploreDeferred.await()
        val ytSignedInHome = ytSignedInHomeDeferred.await()
        val ytSignedInHistory = ytSignedInHistoryDeferred.await()
        val jioTrendingByLang = jioTrendingByLangDeferred.map { (lang, def) -> lang to def.await() }
        val jioPrimaryTrending = jioTrendingByLang.firstOrNull()?.second.orEmpty()
        val jioSecondaryTrending = jioTrendingByLang.getOrNull(1)?.second.orEmpty()
        val ytPopularPrimary = ytPopularPrimaryDeferred.await()
        val ytNewReleases = ytNewReleasesDeferred.await()
        val jioNewAlbums = jioNewAlbumsDeferred.await()
        val ytRegionalByLang = ytRegionalDeferred.map { (lang, def) -> lang to def.await() }
        val bgmPool = bgmDeferred.await()
        val tasteSongs = tasteSongsDeferred.await()
        val similarPool = similarDeferred.await()

        // One shared seen-set across ALL sections so no song repeats across sections.
        val seenStable = LinkedHashSet<String>()
        val seenCanonical = LinkedHashSet<String>()

        fun takeUnique(candidates: List<MusicTrack>, limit: Int, excludeHeard: Boolean = false): List<MusicTrack> {
            val out = mutableListOf<MusicTrack>()
            for (track in candidates) {
                if (!isPlayableMusicTrack(track, request)) continue
                val canon = MusicSearchIntelligence.canonicalRecordingKey(track)
                if (excludeHeard && (track.stableKey in heardStable || canon in heardCanonical)) continue
                if (track.stableKey in seenStable) continue
                if (canon.isNotBlank() && !canon.startsWith("|") && canon in seenCanonical) continue
                seenStable.add(track.stableKey)
                if (canon.isNotBlank() && !canon.startsWith("|")) seenCanonical.add(canon)
                out.add(track)
                if (out.size >= limit) break
            }
            return out
        }

        val sections = mutableListOf<MusicHomeSection>()

        // 1. Trending Now: YouTube Explore Trending shelf; fill from JioSaavn language trending when needed.
        val trendingRaw = if (request.ytEnabled) ytExplore + jioPrimaryTrending else jioPrimaryTrending
        val trendingTracks = rotate(takeUnique(trendingRaw, perSection), request.refreshNonce)
        if (trendingTracks.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_TRENDING_NOW,
                title = TITLE_TRENDING_NOW,
                items = trendingTracks.map { MusicBrowseItem.TrackItem(it) },
                isQuickPicks = true
            )
        }

        // 2. Popular Songs: JioSaavn language trending + YouTube popular-language search.
        val popularPool = roundRobin(
            listOf(jioPrimaryTrending, ytPopularPrimary).filter { it.isNotEmpty() },
            perSection * 3
        )
        val popularTracks = rotate(takeUnique(popularPool, perSection), request.refreshNonce)
        if (popularTracks.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_POPULAR_SONGS,
                title = TITLE_POPULAR_SONGS,
                items = popularTracks.map { MusicBrowseItem.TrackItem(it) }
            )
        }

        // 3. Recommended For You: weighted favorites > likes > history + signed-in YT Music Home picks.
        val recPool = ytSignedInHome + tasteSongs
        val recUnheard = takeUnique(recPool, perSection, excludeHeard = true)
        val recTracks = if (recUnheard.isNotEmpty()) {
            recUnheard
        } else {
            // Fallback to real popular/trending songs when no taste history exists or all taste picks were already heard.
            val fallbackPool = if (tasteArtists.isEmpty() && ytSignedInHome.isEmpty()) {
                jioPrimaryTrending + ytPopularPrimary + jioSecondaryTrending
            } else {
                recPool + jioPrimaryTrending + ytPopularPrimary
            }
            takeUnique(fallbackPool, perSection, excludeHeard = false)
        }
        val recRotated = rotate(recTracks, request.refreshNonce)
        if (recRotated.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_RECOMMENDED_FOR_YOU,
                title = TITLE_RECOMMENDED_FOR_YOU,
                items = recRotated.map { MusicBrowseItem.TrackItem(it) }
            )
        }

        // 4. Similar Songs & Artists: Up Next radio + related artists from seed + signed-in YT history fallback.
        val similarTracks = rotate(takeUnique(similarPool + ytSignedInHistory, perSection), request.refreshNonce)
        if (similarTracks.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_SIMILAR_SONGS_ARTISTS,
                title = TITLE_SIMILAR_SONGS_ARTISTS,
                items = similarTracks.map { MusicBrowseItem.TrackItem(it) }
            )
        }

        // 5. Recently Released: YT filtered new-release songs; if YT off, JioSaavn trending albums.
        if (request.ytEnabled) {
            val newTracks = rotate(takeUnique(ytNewReleases, perSection), request.refreshNonce)
            if (newTracks.isNotEmpty()) {
                sections += MusicHomeSection(
                    id = ID_RECENTLY_RELEASED,
                    title = TITLE_RECENTLY_RELEASED,
                    items = newTracks.map { MusicBrowseItem.TrackItem(it) }
                )
            }
        } else if (jioNewAlbums.isNotEmpty()) {
            val albums = rotate(jioNewAlbums.distinctBy { it.stableKey }.take(perSection), request.refreshNonce)
            if (albums.isNotEmpty()) {
                sections += MusicHomeSection(
                    id = ID_RECENTLY_RELEASED,
                    title = TITLE_RECENTLY_RELEASED,
                    items = albums.map { MusicBrowseItem.PlaylistItem(it) }
                )
            }
        }

        // 6. Regional Music: round-robin real trending/search songs across selected languages.
        val ytMap = ytRegionalByLang.toMap()
        val langBuckets = jioTrendingByLang.map { (lang, jioList) ->
            val ytList = ytMap[lang].orEmpty()
            roundRobin(listOf(jioList, ytList).filter { it.isNotEmpty() }, perSection)
        }.filter { it.isNotEmpty() }
        val regionalCandidates = roundRobin(langBuckets, perSection * 3)
        val regionalTracks = rotate(takeUnique(regionalCandidates, perSection), request.refreshNonce)
        if (regionalTracks.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_REGIONAL_MUSIC,
                title = TITLE_REGIONAL_MUSIC,
                items = regionalTracks.map { MusicBrowseItem.TrackItem(it) }
            )
        }

        // 7. Soundtracks & BGM: real YT BGM/soundtrack searches + JioSaavn fallback.
        val bgmTracks = rotate(takeUnique(bgmPool, perSection), request.refreshNonce)
        if (bgmTracks.isNotEmpty()) {
            sections += MusicHomeSection(
                id = ID_SOUNDTRACKS_BGM,
                title = TITLE_SOUNDTRACKS_BGM,
                items = bgmTracks.map { MusicBrowseItem.TrackItem(it) }
            )
        }

        sections
    }
}
