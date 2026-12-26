package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.MovieDatabase
import com.example.data.local.MusicDownloadEntity
import com.example.data.local.MusicFavoriteAlbumEntity
import com.example.data.local.MusicFavoriteArtistEntity
import com.example.data.local.MusicHistoryEntity
import com.example.data.local.MusicLikedTrackEntity
import com.example.data.local.MusicPlaylistEntity
import com.example.data.local.MusicPlaylistTrackEntity
import com.example.data.local.PlaylistCountRow
import com.example.data.local.RadioFavoriteStationEntity
import com.example.data.local.RadioHistoryEntity
import com.example.data.local.RecentSearch
import com.example.data.model.KaraokeRecording
import com.example.data.model.MusicArtist
import com.example.data.model.MusicAudioQuality
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicDownloadState
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.model.PlaylistImportRow
import com.example.data.model.RadioCountry
import com.example.data.model.RadioStation
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.RadioBrowserClient
import com.example.data.network.RadioStationPage
import com.example.data.network.SaavnSearchPage
import com.example.data.network.YouTubeMusicClient
import com.example.data.network.YouTubeSearchPage
import com.example.music.BichordRecommendations
import com.example.music.LocalMusicManager
import com.example.music.MusicBatchEnqueueResult
import com.example.music.MusicDownloadEngine
import com.example.music.MusicHiddenTracksStore
import com.example.music.MusicMatching
import com.example.music.MusicPlayerController
import com.example.music.MusicPreferences
import com.example.music.MusicSearchIntelligence
import com.example.music.YouTubeMusicAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One real For you card: local picks, discovery mix, or uninterrupted song/artist radio. */
data class ForYouMix(
    val id: String,
    val title: String,
    val subtitle: String,
    val tracks: List<MusicTrack> = emptyList(),
    val radioSeed: MusicTrack? = null,
    val source: MusicSource? = null,
    val artworkUrl: String = "",
    val ytPlaylistId: String = ""
) {
    val canPlay: Boolean get() = tracks.isNotEmpty() || radioSeed != null || ytPlaylistId.isNotBlank()
}

private val DEFAULT_RADIO_GENRES = listOf(
    "Music", "News", "Talk", "Sports", "Classical", "Devotional", "Pop", "Rock",
    "Bollywood", "Filmi", "Jazz", "Dance", "Chill", "Instrumental", "Oldies"
)

private const val RADIO_PAGE_SIZE = 60

/**
 * Dedicated ViewModel for CineMusic and Internet Radio.
 * - Supports only the permitted sources (JioSaavn, YouTube Music and local/offline).
 * - Radio country, language and genre filters are independent; no state/region selector.
 * - Live Radio is paginated with cross-page dedupe and favorites/recent kept above the list.
 * - For you builds genuine personalized mixes from enabled sources and local listening data.
 */
class MusicViewModel(application: Application) : AndroidViewModel(application) {
    private val appCtx = application.applicationContext
    private val db = MovieDatabase.getDatabase(appCtx)
    private val musicDao = db.musicDao()
    private val movieDao = db.movieDao()

    val likedTracks: StateFlow<List<MusicLikedTrackEntity>> =
        musicDao.observeLikedTracks().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val historyTracks: StateFlow<List<MusicHistoryEntity>> =
        musicDao.observeHistory().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val playlists: StateFlow<List<MusicPlaylistEntity>> =
        musicDao.observePlaylists().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val playlistCounts: StateFlow<List<PlaylistCountRow>> =
        musicDao.observePlaylistCounts().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val favoriteArtists: StateFlow<List<MusicFavoriteArtistEntity>> =
        musicDao.observeFavoriteArtists().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val favoriteAlbums: StateFlow<List<MusicFavoriteAlbumEntity>> =
        musicDao.observeFavoriteAlbums().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloads: StateFlow<List<MusicDownloadEntity>> =
        musicDao.observeDownloads().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val radioFavorites: StateFlow<List<RadioFavoriteStationEntity>> =
        musicDao.observeRadioFavorites().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val radioHistory: StateFlow<List<RadioHistoryEntity>> =
        musicDao.observeRadioHistory().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recentMusicSearches: StateFlow<List<RecentSearch>> =
        movieDao.recentSearches().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // --- Music Home ---
    var homeSections by mutableStateOf<List<MusicHomeSection>>(emptyList())
        private set
    var isHomeLoading by mutableStateOf(false)
        private set
    var homeError by mutableStateOf<String?>(null)
        private set
    private var homeLoadedKey: String = ""
    private var homeJob: Job? = null
    private var homeGeneration: Long = 0L
    private var homeRefreshNonce: Int = 0

    // --- Offline device audio & Karaoke recordings ---
    var deviceTracks by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var isScanningDevice by mutableStateOf(false)
        private set
    var karaokeRecordings by mutableStateOf<List<KaraokeRecording>>(emptyList())
        private set

    // --- Playlist import review state ---
    var importPreviewName by mutableStateOf("")
    var importPreviewRows by mutableStateOf<List<PlaylistImportRow>>(emptyList())
    var isImporting by mutableStateOf(false)
        private set

    // --- Music Search ---
    var searchQuery by mutableStateOf("")
    var searchFilter by mutableStateOf("All")
    var isSearching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var searchErrorIsNetwork by mutableStateOf(false)
        private set
    var searchSongs by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var searchArtists by mutableStateOf<List<MusicArtist>>(emptyList())
        private set
    var searchAlbums by mutableStateOf<List<MusicPlaylist>>(emptyList())
        private set
    var searchPlaylists by mutableStateOf<List<MusicPlaylist>>(emptyList())
        private set
    var searchStations by mutableStateOf<List<RadioStation>>(emptyList())
        private set
    var searchStream by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var searchRemixes by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var searchSuggestions by mutableStateOf<List<String>>(emptyList())
        private set
    var isLoadingSuggestions by mutableStateOf(false)
        private set
    var searchSuggestionUsed by mutableStateOf<String?>(null)
        private set
    var hasMoreSearch by mutableStateOf(false)
        private set
    var isLoadingMoreSearch by mutableStateOf(false)
        private set
    private var searchJob: Job? = null
    private var suggestionsJob: Job? = null
    private var loadMoreJob: Job? = null
    private var searchGeneration: Long = 0L
    private var ytContinuationToken: String? = null
    private var jioSearchPage: Int = 1
    private var jioHasMore: Boolean = false
    private var activeSearchQuery: String = ""
    private var activeNetworkQuery: String = ""

    // --- Detail navigation state ---
    var selectedArtist by mutableStateOf<MusicArtist?>(null)
        private set
    var isArtistLoading by mutableStateOf(false)
        private set
    var selectedPlaylist by mutableStateOf<MusicPlaylist?>(null)
        private set
    var isPlaylistLoading by mutableStateOf(false)
        private set

    // --- Radio (NO state filter!) ---
    var radioCountries by mutableStateOf<List<RadioCountry>>(emptyList())
        private set
    var radioLanguageOptions by mutableStateOf<List<String>>(emptyList())
        private set
    var radioGenreOptions by mutableStateOf(DEFAULT_RADIO_GENRES)
        private set
    var isRadioReferenceLoading by mutableStateOf(false)
        private set
    var radioReferenceError by mutableStateOf<String?>(null)
        private set
    var radioStations by mutableStateOf<List<RadioStation>>(emptyList())
        private set
    var radioSelectedLanguage by mutableStateOf("All")
        private set
    var radioSelectedGenre by mutableStateOf("All")
        private set
    var radioSortOrder by mutableStateOf("clickcount")
        private set
    var radioSearchQuery by mutableStateOf("")
        private set
    var isRadioLoading by mutableStateOf(false)
        private set
    var isLoadingMoreRadio by mutableStateOf(false)
        private set
    var radioHasMore by mutableStateOf(false)
        private set
    var radioError by mutableStateOf<String?>(null)
        private set
    var radioErrorIsNetwork by mutableStateOf(false)
        private set
    var radioLoadMoreError by mutableStateOf<String?>(null)
        private set
    private var radioJob: Job? = null
    private var radioSearchJob: Job? = null
    private var radioReferenceJob: Job? = null
    private var radioPage = 0
    private var radioRequestKey = ""
    private val radioSeenUuids = LinkedHashSet<String>()
    private var radioInitialized = false

    // Radio top cards: "radio" (default) or "podcasts".
    var radioPageChoice by mutableStateOf("radio")

    // --- For you mixes ---
    var forYouMixes by mutableStateOf<List<ForYouMix>>(emptyList())
        private set
    var isForYouLoading by mutableStateOf(false)
        private set
    var forYouError by mutableStateOf<String?>(null)
        private set
    private var forYouLoadedKey = ""
    private var forYouJob: Job? = null

    fun loadHomeIfNeeded(force: Boolean = false) {
        val key = "${MusicPreferences.catalogChoice.id}|${MusicPreferences.selectedLanguages.joinToString(",")}|${MusicPreferences.enabledSources.sorted().joinToString(",")}"
        if (!force && homeSections.isNotEmpty() && homeLoadedKey == key) return
        if (isHomeLoading && !force) return
        homeJob?.cancel()
        val gen = ++homeGeneration
        val nonce = if (force) ++homeRefreshNonce else homeRefreshNonce
        homeLoadedKey = key
        isHomeLoading = true
        homeError = null

        homeJob = viewModelScope.launch {
            val choice = MusicPreferences.catalogChoice
            val sections = mutableListOf<MusicHomeSection>()

            when (choice) {
                MusicCatalogChoice.OFFLINE -> {
                    // Offline mode loads completed downloads without network calls.
                    val completed = downloads.value.filter { it.state == "completed" }.map { it.toMusicTrack() }
                    if (completed.isNotEmpty()) {
                        sections.add(MusicHomeSection("offline_saved", "Saved offline", completed.map { MusicBrowseItem.TrackItem(it) }, isQuickPicks = true))
                    }
                    if (gen == homeGeneration) {
                        isHomeLoading = false
                        homeSections = sections
                    }
                    return@launch
                }
                else -> {
                    val enabled = MusicPreferences.enabledSources
                    val jioOn = MusicSource.JIOSAAVN.id in enabled &&
                        MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN) &&
                        choice in setOf(MusicCatalogChoice.AUTO, MusicCatalogChoice.JIOSAAVN)
                    val ytOn = MusicSource.YTMUSIC.id in enabled &&
                        MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC) &&
                        choice in setOf(MusicCatalogChoice.AUTO, MusicCatalogChoice.YTMUSIC)
                    if (!jioOn && !ytOn) {
                        // Both sources off: local saved music stays usable, no hidden provider request.
                        val completed = downloads.value.filter { it.state == "completed" }.map { it.toMusicTrack() }
                        if (completed.isNotEmpty()) {
                            sections.add(MusicHomeSection("offline_saved", "Saved offline", completed.map { MusicBrowseItem.TrackItem(it) }, isQuickPicks = true))
                        }
                        if (gen == homeGeneration) {
                            isHomeLoading = false
                            homeSections = sections
                            homeError = if (completed.isEmpty()) "Online discovery is off. Turn on JioSaavn or YouTube Music in Sources." else null
                        }
                        return@launch
                    }
                    val bichord = runCatching {
                        BichordRecommendations.build(
                            BichordRecommendations.Request(
                                languages = MusicPreferences.selectedLanguages,
                                jioEnabled = jioOn,
                                ytEnabled = ytOn,
                                history = historyTracks.value.map { it.toMusicTrack() },
                                liked = likedTracks.value.map { it.toMusicTrack() },
                                favoriteArtists = favoriteArtists.value.map {
                                    BichordRecommendations.TasteArtist(
                                        name = it.name,
                                        artistId = it.rawId,
                                        source = MusicSource.fromId(it.source)
                                    )
                                },
                                currentTrack = MusicPlayerController.currentTrack.value,
                                refreshNonce = nonce,
                                isHidden = { MusicHiddenTracksStore.isHidden(it) }
                            )
                        )
                    }.getOrDefault(emptyList())
                    sections.addAll(bichord)
                }
            }

            if (gen != homeGeneration) return@launch
            if (sections.isNotEmpty() || homeSections.isEmpty()) {
                homeSections = sections
            }
            isHomeLoading = false
            homeError = if (homeSections.isEmpty()) {
                "Unable to load music catalog. Check connection or try another provider."
            } else null
        }
    }

    /**
     * Single shared refresh action for pull-to-refresh and manual refresh (Issue 36).
     * Never touches playback, queue, preloading, crossfade, favorites, downloads, or history.
     * Suspends until both Home and For You finish (or timeout) so the UI can enforce its >= 2 s spin.
     */
    suspend fun refreshMusicHome(timeoutMs: Long = 20_000L) {
        loadHomeIfNeeded(force = true)
        loadForYouIfNeeded(force = true)
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            homeJob?.join()
            forYouJob?.join()
        }
    }

    private fun <T> rotateForRefresh(items: List<T>, nonce: Int): List<T> {
        if (nonce <= 0 || items.size <= 2) return items
        val shift = (nonce * 3) % items.size
        if (shift == 0) return items
        return items.drop(shift) + items.take(shift)
    }

    fun scanDeviceMusic() {
        if (isScanningDevice) return
        isScanningDevice = true
        viewModelScope.launch {
            val scanned = LocalMusicManager.scanDeviceAudio(appCtx)
            // Deduplicate against downloaded songs already known in Room.
            val knownTitles = downloads.value.map { "${it.title.lowercase()}|${it.artist.lowercase()}" }.toSet()
            deviceTracks = scanned.filterNot { "${it.title.lowercase()}|${it.artist.lowercase()}" in knownTitles }
            isScanningDevice = false
        }
    }

    fun addPickedAudioFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val added = uris.mapNotNull { LocalMusicManager.trackFromPickedUri(appCtx, it) }
        val existingKeys = deviceTracks.map { it.stableKey }.toSet()
        deviceTracks = added.filterNot { it.stableKey in existingKeys } + deviceTracks
    }

    fun refreshKaraokeRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = LocalMusicManager.listKaraokeRecordings(appCtx)
            withContext(Dispatchers.Main) { karaokeRecordings = list }
        }
    }

    fun importCsvFile(uri: Uri, listName: String = "Imported playlist") {
        isImporting = true
        importPreviewName = listName
        importPreviewRows = emptyList()
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    appCtx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
            }
            val parsed = LocalMusicManager.parsePlaylistCsv(raw).take(60)
            val seen = mutableSetOf<String>()
            val rows = parsed.map { (title, artist) ->
                val dedupKey = "${title.lowercase()}|${artist.lowercase()}"
                val isDup = !seen.add(dedupKey)
                val q = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
                val hits = if (MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)) {
                    runCatching { JioSaavnNetworkClient.searchSongs(q, limit = 3) }.getOrDefault(emptyList())
                } else emptyList()
                PlaylistImportRow(
                    title = title,
                    artist = artist,
                    matchedTrack = hits.firstOrNull(),
                    isDuplicate = isDup,
                    candidates = hits,
                    selected = !isDup && hits.isNotEmpty()
                )
            }
            importPreviewRows = rows
            isImporting = false
        }
    }

    fun commitImportedPlaylist(onDone: (Int) -> Unit) {
        val chosen = importPreviewRows.filter { it.selected && it.matchedTrack != null }.mapNotNull { it.matchedTrack }
        if (chosen.isEmpty()) {
            onDone(0)
            return
        }
        val name = importPreviewName.ifBlank { "Imported playlist" }
        viewModelScope.launch(Dispatchers.IO) {
            val pid = musicDao.insertPlaylist(MusicPlaylistEntity(name = name))
            chosen.forEachIndexed { idx, track ->
                musicDao.insertTrackIntoPlaylist(
                    MusicPlaylistTrackEntity(
                        playlistId = pid,
                        trackKey = track.stableKey,
                        source = track.source.id,
                        rawId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        albumId = track.albumId,
                        artistId = track.artistId,
                        artworkUrl = track.artworkUrl,
                        durationSec = track.durationSec,
                        position = idx
                    )
                )
            }
            withContext(Dispatchers.Main) {
                importPreviewRows = emptyList()
                onDone(chosen.size)
            }
        }
    }

    fun clearImportPreview() {
        importPreviewRows = emptyList()
    }

    fun dismissSearchSuggestions() {
        suggestionsJob?.cancel()
        searchSuggestions = emptyList()
        isLoadingSuggestions = false
    }

    private fun recentSuggestionsFor(query: String): List<String> {
        val q = query.trim().lowercase()
        return recentMusicSearches.value
            .asSequence()
            .filter { it.source == "CineMusic" }
            .map { it.term.trim() }
            .filter { it.isNotBlank() && (q.isEmpty() || it.lowercase().contains(q)) && !it.equals(query.trim(), ignoreCase = true) }
            .distinctBy { it.lowercase() }
            .take(6)
            .toList()
    }

    private fun fetchSuggestionsDebounced(trimmed: String, generation: Long) {
        suggestionsJob?.cancel()
        val ytAllowed = MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC) &&
            MusicSource.YTMUSIC.id in MusicPreferences.enabledSources &&
            MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE
        suggestionsJob = viewModelScope.launch {
            delay(180)
            if (generation != searchGeneration || searchQuery.trim() != trimmed) return@launch
            isLoadingSuggestions = true
            val remote = if (ytAllowed) {
                runCatching { YouTubeMusicClient.getSearchSuggestions(trimmed, limit = 8) }
                    .getOrDefault(emptyList())
            } else emptyList()
            if (generation != searchGeneration || searchQuery.trim() != trimmed) return@launch
            val combined = if (remote.isNotEmpty()) {
                MusicSearchIntelligence.cleanSuggestions(
                    remote.filterNot { it.equals(trimmed, ignoreCase = true) },
                    limit = 6
                )
            } else {
                recentSuggestionsFor(trimmed)
            }
            searchSuggestions = combined
            isLoadingSuggestions = false
        }
    }

    fun onSearchQueryChanged(query: String, immediate: Boolean = false) {
        searchQuery = query
        searchJob?.cancel()
        loadMoreJob?.cancel()
        suggestionsJob?.cancel()
        val gen = ++searchGeneration
        val trimmed = query.trim()
        isLoadingMoreSearch = false
        if (trimmed.isEmpty()) {
            searchSongs = emptyList()
            searchArtists = emptyList()
            searchAlbums = emptyList()
            searchPlaylists = emptyList()
            searchStations = emptyList()
            searchStream = emptyList()
            searchRemixes = emptyList()
            searchSuggestions = emptyList()
            searchSuggestionUsed = null
            searchError = null
            searchErrorIsNetwork = false
            isSearching = false
            isLoadingSuggestions = false
            hasMoreSearch = false
            ytContinuationToken = null
            jioSearchPage = 1
            jioHasMore = false
            activeSearchQuery = ""
            activeNetworkQuery = ""
            return
        }
        if (immediate) {
            searchSuggestions = emptyList()
            isLoadingSuggestions = false
        } else {
            fetchSuggestionsDebounced(trimmed, gen)
        }
        searchJob = viewModelScope.launch {
            if (!immediate) delay(300)
            if (gen != searchGeneration) return@launch
            isSearching = true
            searchError = null
            searchErrorIsNetwork = false
            searchSuggestionUsed = null
            ytContinuationToken = null
            jioSearchPage = 1
            jioHasMore = false
            hasMoreSearch = false
            activeSearchQuery = trimmed

            if (immediate) {
                launch(Dispatchers.IO) {
                    runCatching {
                        movieDao.saveSearch(
                            RecentSearch(
                                source = "CineMusic",
                                normalized = trimmed.lowercase(),
                                term = trimmed,
                                searchedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }
            val saavnAllowed = MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN) &&
                MusicSource.JIOSAAVN.id in MusicPreferences.enabledSources &&
                MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE
            val ytAllowed = MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC) &&
                MusicSource.YTMUSIC.id in MusicPreferences.enabledSources &&
                MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE

            val analysis = MusicSearchIntelligence.analyzeQuery(trimmed)
            activeNetworkQuery = analysis.networkQuery

            val bundle = coroutineScope {
                val s = async {
                    if (saavnAllowed) {
                        runCatching { JioSaavnNetworkClient.searchSongsPage(analysis.networkQuery, 25, page = 1) }
                            .getOrElse { SaavnSearchPage(emptyList(), hasMore = false, success = false) }
                    } else SaavnSearchPage(emptyList(), hasMore = false, success = true)
                }
                val ar = async { if (saavnAllowed) runCatching { JioSaavnNetworkClient.searchArtists(trimmed, 12) }.getOrDefault(emptyList()) else emptyList() }
                val al = async { if (saavnAllowed) runCatching { JioSaavnNetworkClient.searchAlbums(trimmed, 12) }.getOrDefault(emptyList()) else emptyList() }
                val pl = async { if (saavnAllowed) runCatching { JioSaavnNetworkClient.searchPlaylists(trimmed, 12) }.getOrDefault(emptyList()) else emptyList() }
                val st = async { if (MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE) runCatching { RadioBrowserClient.searchStations(name = trimmed, limit = 20) }.getOrDefault(emptyList()) else emptyList() }
                val yt = async {
                    if (ytAllowed) {
                        runCatching {
                            YouTubeMusicClient.searchPage(
                                analysis.networkQuery,
                                params = YouTubeMusicClient.FILTER_SONGS,
                                limit = 30
                            )
                        }.getOrElse { YouTubeSearchPage(emptyList(), null, success = false) }
                    } else YouTubeSearchPage(emptyList(), null, success = true)
                }
                val ytVids = async {
                    if (ytAllowed) {
                        runCatching {
                            YouTubeMusicClient.searchPage(
                                analysis.networkQuery,
                                params = YouTubeMusicClient.FILTER_VIDEOS,
                                limit = 20
                            )
                        }.getOrElse { YouTubeSearchPage(emptyList(), null, success = true) }
                    } else YouTubeSearchPage(emptyList(), null, success = true)
                }
                SearchBundle(s.await(), ar.await(), al.await(), pl.await(), st.await(), yt.await(), ytVids.await())
            }
            if (gen != searchGeneration || searchQuery.trim() != trimmed) return@launch

            var saavnPage = bundle.songsPage
            var ytPage = bundle.ytPage
            var rankedSaavn = MusicSearchIntelligence.rankProviderResults(
                MusicHiddenTracksStore.filterVisible(saavnPage.tracks),
                trimmed
            )
            val visibleYt = MusicHiddenTracksStore.filterVisible(ytPage.tracks)
            val hiddenDropped = ytPage.tracks.size - visibleYt.size
            var rankedYt = MusicSearchIntelligence.rankProviderResults(
                visibleYt,
                trimmed
            )
            android.util.Log.i(
                "CineMusicYT",
                "searchResult q=\"$trimmed\" rawYt=${ytPage.tracks.size} hiddenStore=${MusicHiddenTracksStore.entities.value.size} hiddenDropped=$hiddenDropped rankedYt=${rankedYt.size} top5=${rankedYt.take(5).map { "${it.title} — ${it.artist}" }}"
            )
            val ytSongKeys = rankedYt.map { it.stableKey }.toSet()
            var rankedRemixes = MusicSearchIntelligence.rankProviderResults(
                MusicHiddenTracksStore.filterVisible(bundle.ytVideosPage.tracks),
                trimmed,
                allowRemixesAndEdits = true
            ).filterNot { it.stableKey in ytSongKeys }
            var usedSuggestion: String? = null

            val allOnlineFailed = (saavnAllowed || ytAllowed) &&
                (!saavnAllowed || !saavnPage.success) &&
                (!ytAllowed || !ytPage.success)

            // Fallback once to the top real search suggestion when results are genuinely empty.
            if (!allOnlineFailed && rankedSaavn.isEmpty() && rankedYt.isEmpty() &&
                bundle.artists.isEmpty() && bundle.albums.isEmpty() && bundle.playlists.isEmpty()
            ) {
                val sugCandidates = if (searchSuggestions.isNotEmpty()) searchSuggestions
                else if (ytAllowed) runCatching { YouTubeMusicClient.getSearchSuggestions(trimmed, 5) }.getOrDefault(emptyList())
                else emptyList()
                val correction = MusicSearchIntelligence.bestSuggestionFallback(trimmed, sugCandidates)
                if (correction != null) {
                    val corrAnalysis = MusicSearchIntelligence.analyzeQuery(correction)
                    coroutineScope {
                        val s2 = async {
                            if (saavnAllowed) {
                                runCatching { JioSaavnNetworkClient.searchSongsPage(corrAnalysis.networkQuery, 25, page = 1) }
                                    .getOrElse { SaavnSearchPage(emptyList(), hasMore = false, success = false) }
                            } else SaavnSearchPage(emptyList(), hasMore = false, success = true)
                        }
                        val y2 = async {
                            if (ytAllowed) {
                                runCatching {
                                    YouTubeMusicClient.searchPage(
                                        corrAnalysis.networkQuery,
                                        params = YouTubeMusicClient.FILTER_SONGS,
                                        limit = 25
                                    )
                                }.getOrElse { YouTubeSearchPage(emptyList(), null, success = false) }
                            } else YouTubeSearchPage(emptyList(), null, success = true)
                        }
                        val sp = s2.await()
                        val yp = y2.await()
                        val rs = MusicSearchIntelligence.rankProviderResults(MusicHiddenTracksStore.filterVisible(sp.tracks), correction)
                        val ry = MusicSearchIntelligence.rankProviderResults(MusicHiddenTracksStore.filterVisible(yp.tracks), correction)
                        if (gen == searchGeneration && (rs.isNotEmpty() || ry.isNotEmpty())) {
                            saavnPage = sp
                            ytPage = yp
                            rankedSaavn = rs
                            rankedYt = ry
                            usedSuggestion = correction
                            activeNetworkQuery = corrAnalysis.networkQuery
                        }
                    }
                }
            }

            if (gen != searchGeneration || searchQuery.trim() != trimmed) return@launch
            searchSongs = rankedSaavn
            searchArtists = bundle.artists
            searchAlbums = bundle.albums
            searchPlaylists = bundle.playlists
            searchStations = bundle.stations
            searchStream = rankedYt
            searchRemixes = rankedRemixes
            searchSuggestionUsed = usedSuggestion
            ytContinuationToken = ytPage.continuation
            jioSearchPage = 1
            jioHasMore = saavnPage.hasMore && saavnAllowed
            hasMoreSearch = ytContinuationToken != null || jioHasMore
            isSearching = false

            if (rankedSaavn.isEmpty() && bundle.artists.isEmpty() && bundle.albums.isEmpty() &&
                bundle.playlists.isEmpty() && bundle.stations.isEmpty() && rankedYt.isEmpty()
            ) {
                when {
                    !saavnAllowed && !ytAllowed -> {
                        searchErrorIsNetwork = false
                        searchError = "Online sources are off. Turn them on in Sources, or search your offline library."
                    }
                    allOnlineFailed -> {
                        searchErrorIsNetwork = true
                        searchError = "Network error: unable to reach enabled music sources. Check your connection and retry."
                    }
                    else -> {
                        searchErrorIsNetwork = false
                        searchError = "No results found for \"$trimmed\""
                    }
                }
            }
        }
    }

    /** Loads the next page of YouTube Music continuation and/or JioSaavn search results. */
    fun loadMoreSearchResults() {
        if (!hasMoreSearch || isSearching || isLoadingMoreSearch) return
        val gen = searchGeneration
        val query = activeSearchQuery
        val netQuery = activeNetworkQuery.ifBlank { query }
        val ytToken = ytContinuationToken
        val fetchJio = jioHasMore
        val nextJioPage = jioSearchPage + 1
        if (ytToken == null && !fetchJio) {
            hasMoreSearch = false
            return
        }
        isLoadingMoreSearch = true
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            val (saavnNext, ytNext) = coroutineScope {
                val s = async {
                    if (fetchJio) {
                        runCatching { JioSaavnNetworkClient.searchSongsPage(netQuery, 25, page = nextJioPage) }
                            .getOrElse { SaavnSearchPage(emptyList(), hasMore = false, success = false) }
                    } else null
                }
                val y = async {
                    if (!ytToken.isNullOrBlank()) {
                        runCatching { YouTubeMusicClient.searchContinuation(ytToken, limit = 25) }
                            .getOrElse { YouTubeSearchPage(emptyList(), null, success = false) }
                    } else null
                }
                s.await() to y.await()
            }
            if (gen != searchGeneration) return@launch

            if (saavnNext != null) {
                if (saavnNext.success) {
                    jioSearchPage = nextJioPage
                    jioHasMore = saavnNext.hasMore
                    val existingKeys = searchSongs.map { it.stableKey }.toSet()
                    val existingDisp = searchSongs.map { MusicSearchIntelligence.searchDisplayKey(it) }.toSet()
                    val more = MusicSearchIntelligence.rankProviderResults(
                        MusicHiddenTracksStore.filterVisible(saavnNext.tracks),
                        searchSuggestionUsed ?: query
                    ).filterNot { it.stableKey in existingKeys || MusicSearchIntelligence.searchDisplayKey(it) in existingDisp }
                    if (more.isNotEmpty()) searchSongs = searchSongs + more
                } else {
                    jioHasMore = false
                }
            }
            if (ytNext != null) {
                ytContinuationToken = if (ytNext.success) ytNext.continuation else null
                if (ytNext.success) {
                    val existingKeys = searchStream.map { it.stableKey }.toSet()
                    val existingDisp = searchStream.map { MusicSearchIntelligence.searchDisplayKey(it) }.toSet()
                    val more = MusicSearchIntelligence.rankProviderResults(
                        MusicHiddenTracksStore.filterVisible(ytNext.tracks),
                        searchSuggestionUsed ?: query
                    ).filterNot { it.stableKey in existingKeys || MusicSearchIntelligence.searchDisplayKey(it) in existingDisp }
                    if (more.isNotEmpty()) searchStream = searchStream + more
                }
            }
            hasMoreSearch = ytContinuationToken != null || jioHasMore
            isLoadingMoreSearch = false
        }
    }

    private data class SearchBundle(
        val songsPage: SaavnSearchPage,
        val artists: List<MusicArtist>,
        val albums: List<MusicPlaylist>,
        val playlists: List<MusicPlaylist>,
        val stations: List<RadioStation>,
        val ytPage: YouTubeSearchPage,
        val ytVideosPage: YouTubeSearchPage = YouTubeSearchPage(emptyList(), null, success = true)
    )

    fun removeRecentMusicSearch(term: String) {
        viewModelScope.launch(Dispatchers.IO) { movieDao.deleteSearch("CineMusic", term.trim().lowercase()) }
    }

    fun clearRecentMusicSearches() {
        viewModelScope.launch(Dispatchers.IO) {
            recentMusicSearches.value.filter { it.source == "CineMusic" }.forEach {
                movieDao.deleteSearch("CineMusic", it.normalized)
            }
        }
    }

    // --- Detail Loaders ---
    fun openArtist(artist: MusicArtist) {
        if (artist.source != MusicSource.JIOSAAVN || artist.id.isBlank()) return
        selectedArtist = artist
        isArtistLoading = true
        viewModelScope.launch {
            val loaded = JioSaavnNetworkClient.getArtistDetails(artist.id)
            if (loaded != null && selectedArtist?.id == artist.id) {
                selectedArtist = loaded.copy(artworkUrl = loaded.artworkUrl.ifBlank { artist.artworkUrl })
            }
            isArtistLoading = false
        }
    }

    fun openArtistById(
        artistId: String,
        name: String,
        source: MusicSource = MusicSource.JIOSAAVN,
        artworkUrl: String = ""
    ) {
        if (artistId.isBlank() || source != MusicSource.JIOSAAVN) return
        openArtist(MusicArtist(id = artistId, source = source, name = name, artworkUrl = artworkUrl))
    }

    fun closeArtist() { selectedArtist = null }

    fun openPlaylistOrAlbum(playlist: MusicPlaylist) {
        selectedPlaylist = playlist
        if (playlist.localPlaylistId != null) {
            isPlaylistLoading = true
            viewModelScope.launch {
                val rows = musicDao.getPlaylistTracksSync(playlist.localPlaylistId)
                val tracks = rows.map { it.toMusicTrack() }
                selectedPlaylist = playlist.copy(
                    artworkUrl = playlist.artworkUrl.ifBlank { tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() },
                    trackCount = tracks.size,
                    tracks = tracks
                )
                isPlaylistLoading = false
            }
            return
        }
        if (playlist.source == MusicSource.JIOSAAVN && playlist.id.isNotBlank()) {
            isPlaylistLoading = true
            viewModelScope.launch {
                val loaded = JioSaavnNetworkClient.getPlaylistDetails(playlist.id)
                if (loaded != null && selectedPlaylist?.id == playlist.id) {
                    selectedPlaylist = loaded.copy(artworkUrl = loaded.artworkUrl.ifBlank { playlist.artworkUrl })
                }
                isPlaylistLoading = false
            }
        }
    }

    fun openAlbumById(albumId: String, title: String, artworkUrl: String = "", source: MusicSource = MusicSource.JIOSAAVN) {
        if (albumId.isBlank() || source != MusicSource.JIOSAAVN) return
        val prefixed = if (albumId.startsWith("album:")) albumId else "album:$albumId"
        openPlaylistOrAlbum(MusicPlaylist(id = prefixed, source = source, title = title, artworkUrl = artworkUrl, isAlbum = true))
    }

    fun closePlaylist() { selectedPlaylist = null }

    // --- Favorites & Playlists ---
    fun toggleLikeTrack(track: MusicTrack) {
        if (track.isRadioStream) return
        viewModelScope.launch(Dispatchers.IO) {
            val exists = likedTracks.value.any { it.trackKey == track.stableKey }
            if (exists) {
                musicDao.unlikeTrack(track.stableKey)
            } else {
                musicDao.likeTrack(
                    MusicLikedTrackEntity(
                        trackKey = track.stableKey,
                        source = track.source.id,
                        rawId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        albumId = track.albumId,
                        artistId = track.artistId,
                        artworkUrl = track.artworkUrl,
                        durationSec = track.durationSec
                    )
                )
                if (MusicPreferences.smartDownloadLiked && track.source.supportsOfflineDownload) {
                    runCatching {
                        MusicDownloadEngine.enqueueBatch(
                            appCtx,
                            listOf(track),
                            MusicPreferences.downloadQuality,
                            "Liked Songs"
                        )
                    }
                }
            }
        }
    }

    /** Merges signed-in YouTube Music Liked Songs into CineVault's local Liked Songs library. */
    fun syncSignedInYouTubeLikedSongs() {
        if (!YouTubeMusicAuth.isSignedIn) return
        viewModelScope.launch(Dispatchers.IO) {
            val ytLiked = runCatching { YouTubeMusicClient.getSignedInLikedSongs(limit = 50) }.getOrDefault(emptyList())
            if (ytLiked.isEmpty()) return@launch
            val added = mutableListOf<MusicTrack>()
            ytLiked.forEach { track ->
                // Check Room directly instead of a lazy StateFlow that may still be empty at startup.
                if (musicDao.countLikedTrack(track.stableKey) == 0) {
                    musicDao.likeTrack(
                        MusicLikedTrackEntity(
                            trackKey = track.stableKey,
                            source = track.source.id,
                            rawId = track.id,
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            albumId = track.albumId,
                            artistId = track.artistId,
                            artworkUrl = track.artworkUrl,
                            durationSec = track.durationSec
                        )
                    )
                    added.add(track)
                }
            }
            if (added.isNotEmpty() && MusicPreferences.smartDownloadLiked) {
                runCatching {
                    MusicDownloadEngine.enqueueBatch(
                        appCtx,
                        added,
                        MusicPreferences.downloadQuality,
                        "Liked Songs"
                    )
                }
            }
        }
    }

    /** Plays a signed-in YouTube Music Mix playlist card by loading its tracks on demand. */
    fun playYouTubeMix(context: android.content.Context, mix: ForYouMix) {
        if (mix.ytPlaylistId.isBlank()) return
        viewModelScope.launch {
            val tracks = runCatching { YouTubeMusicClient.getPlaylistTracks(mix.ytPlaylistId, limit = 30) }
                .getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                MusicPlayerController.playTrack(context, tracks.first(), tracks, mix.title)
            }
        }
    }

    fun toggleFavoriteArtist(artist: MusicArtist) {
        viewModelScope.launch(Dispatchers.IO) {
            val exists = favoriteArtists.value.any { it.artistKey == artist.stableKey }
            if (exists) musicDao.removeFavoriteArtist(artist.stableKey)
            else musicDao.saveFavoriteArtist(
                MusicFavoriteArtistEntity(
                    artistKey = artist.stableKey,
                    source = artist.source.id,
                    rawId = artist.id,
                    name = artist.name,
                    artworkUrl = artist.artworkUrl
                )
            )
        }
    }

    fun toggleFavoriteAlbum(album: MusicPlaylist) {
        viewModelScope.launch(Dispatchers.IO) {
            val exists = favoriteAlbums.value.any { it.albumKey == album.stableKey }
            if (exists) musicDao.removeFavoriteAlbum(album.stableKey)
            else musicDao.saveFavoriteAlbum(
                MusicFavoriteAlbumEntity(
                    albumKey = album.stableKey,
                    source = album.source.id,
                    rawId = album.id,
                    title = album.title,
                    artist = album.subtitle,
                    artworkUrl = album.artworkUrl,
                    year = album.year,
                    trackCount = album.trackCount
                )
            )
        }
    }

    fun createPlaylist(name: String, initialTrack: MusicTrack? = null, onCreated: (Long) -> Unit = {}) {
        createPlaylistWithTracks(name, listOfNotNull(initialTrack), onCreated)
    }

    /** Creates a local playlist and inserts every track in display order. */
    fun createPlaylistWithTracks(name: String, tracks: List<MusicTrack>, onCreated: (Long) -> Unit = {}) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val id = musicDao.insertPlaylist(MusicPlaylistEntity(name = clean))
            val now = System.currentTimeMillis()
            tracks.forEachIndexed { idx, track ->
                musicDao.insertTrackIntoPlaylist(
                    MusicPlaylistTrackEntity(
                        playlistId = id,
                        trackKey = track.stableKey,
                        source = track.source.id,
                        rawId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        albumId = track.albumId,
                        artistId = track.artistId,
                        artworkUrl = track.artworkUrl,
                        durationSec = track.durationSec,
                        position = idx,
                        addedAt = now
                    )
                )
            }
            withContext(Dispatchers.Main) { onCreated(id) }
        }
    }

    suspend fun countInPlaylist(playlistId: Long, trackKey: String): Int =
        withContext(Dispatchers.IO) { musicDao.countTrackInPlaylist(playlistId, trackKey) }

    fun addTrackToPlaylist(playlistId: Long, track: MusicTrack) {
        viewModelScope.launch(Dispatchers.IO) {
            val nextPos = musicDao.maxPositionInPlaylist(playlistId) + 1
            musicDao.insertTrackIntoPlaylist(
                MusicPlaylistTrackEntity(
                    playlistId = playlistId,
                    trackKey = track.stableKey,
                    source = track.source.id,
                    rawId = track.id,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    albumId = track.albumId,
                    artistId = track.artistId,
                    artworkUrl = track.artworkUrl,
                    durationSec = track.durationSec,
                    position = nextPos
                )
            )
            musicDao.touchPlaylist(playlistId)
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            musicDao.renamePlaylist(playlistId, clean)
            if (selectedPlaylist?.localPlaylistId == playlistId) selectedPlaylist = selectedPlaylist?.copy(title = clean)
        }
    }

    fun duplicatePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val sourcePl = playlists.value.firstOrNull { it.id == playlistId } ?: return@launch
            val rows = musicDao.getPlaylistTracksSync(playlistId)
            val newId = musicDao.insertPlaylist(MusicPlaylistEntity(name = "${sourcePl.name} (Copy)"))
            rows.forEachIndexed { idx, row ->
                musicDao.insertTrackIntoPlaylist(row.copy(rowId = 0L, playlistId = newId, position = idx, addedAt = System.currentTimeMillis()))
            }
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            musicDao.deleteAllTracksFromPlaylist(playlistId)
            musicDao.deletePlaylist(playlistId)
            withContext(Dispatchers.Main) { if (selectedPlaylist?.localPlaylistId == playlistId) selectedPlaylist = null }
        }
    }

    fun observePlaylistTrackRows(playlistId: Long) = musicDao.observePlaylistTracks(playlistId)

    fun removeTrackRowFromPlaylist(playlistId: Long, rowId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            musicDao.removePlaylistTrackRow(rowId)
            musicDao.touchPlaylist(playlistId)
        }
    }

    fun removeFromHistory(trackKey: String) {
        viewModelScope.launch(Dispatchers.IO) { musicDao.removeFromHistory(trackKey) }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) { musicDao.clearHistory() }
    }

    fun downloadBatch(
        tracks: List<MusicTrack>,
        quality: MusicAudioQuality = MusicPreferences.downloadQuality,
        groupLabel: String = "",
        onDone: (MusicBatchEnqueueResult) -> Unit = {}
    ) {
        viewModelScope.launch {
            onDone(MusicDownloadEngine.enqueueBatch(appCtx, tracks, quality, groupLabel))
        }
    }

    // --- Radio (NO state filter!) ---
    fun initRadioIfNeeded() {
        if (radioInitialized) return
        radioInitialized = true
        loadRadioReferenceData()
        loadRadioStations()
    }

    /** Loads real countries, languages and popular genres for the filter dialogs. */
    fun loadRadioReferenceData(force: Boolean = false) {
        if (radioReferenceJob?.isActive == true) return
        if (!force && radioCountries.isNotEmpty() && radioLanguageOptions.isNotEmpty()) return
        radioReferenceJob = viewModelScope.launch {
            isRadioReferenceLoading = true
            radioReferenceError = null
            val countriesDeferred = async(Dispatchers.IO) {
                safeRadioFetch { RadioBrowserClient.getCountries() }.orEmpty()
            }
            val languagesDeferred = async(Dispatchers.IO) {
                safeRadioFetch { RadioBrowserClient.getLanguages() }.orEmpty()
            }
            val tagsDeferred = async(Dispatchers.IO) {
                safeRadioFetch { RadioBrowserClient.getTags(60) }.orEmpty()
            }
            val countriesResult = countriesDeferred.await()
            val languagesResult = languagesDeferred.await()
            val tagsResult = tagsDeferred.await()
            if (countriesResult.isNotEmpty()) radioCountries = countriesResult
            if (languagesResult.isNotEmpty()) radioLanguageOptions = languagesResult
            if (tagsResult.isNotEmpty()) {
                radioGenreOptions = (tagsResult + DEFAULT_RADIO_GENRES)
                    .distinctBy { it.lowercase() }
                    .take(80)
            }
            isRadioReferenceLoading = false
            if (radioCountries.isEmpty() || radioLanguageOptions.isEmpty()) {
                radioReferenceError = "Some radio filters could not be loaded. Check connection and retry."
            }
        }
    }

    fun selectRadioCountry(countryCode: String, countryName: String) {
        // Country is independent from language/genre/search; never reset another filter.
        MusicPreferences.updateRadioCountry(countryCode, countryName)
        loadRadioStations()
    }

    fun selectRadioLanguage(language: String) {
        radioSelectedLanguage = language
        loadRadioStations()
    }

    fun selectRadioGenre(genre: String) {
        radioSelectedGenre = genre
        loadRadioStations()
    }

    fun selectRadioSort(order: String) {
        radioSortOrder = order
        loadRadioStations()
    }

    fun clearRadioFilters() {
        radioSelectedLanguage = "All"
        radioSelectedGenre = "All"
        radioSearchQuery = ""
        radioSearchJob?.cancel()
        loadRadioStations()
    }

    /** Debounced always-visible search combined with the active filters. */
    fun updateRadioSearchQuery(query: String) {
        radioSearchQuery = query
        radioSearchJob?.cancel()
        radioSearchJob = viewModelScope.launch {
            if (query.isNotBlank()) delay(350)
            loadRadioStations()
        }
    }

    fun selectRadioPageChoice(choice: String) {
        radioPageChoice = if (choice == "podcasts") "podcasts" else "radio"
    }

    fun loadRadioStations() {
        radioJob?.cancel()
        radioSearchJob?.cancel()
        radioLoadMoreError = null
        val countryCode = MusicPreferences.radioCountryCode.takeIf { it.isNotBlank() }
        val language = radioSelectedLanguage.takeIf { it != "All" }
        val selectedGenreLabel = radioSelectedGenre.takeIf { it != "All" }
        val tag = selectedGenreLabel?.lowercase()
        val name = radioSearchQuery.trim().takeIf { it.isNotBlank() }
        val order = radioSortOrder
        val reverse = order != "name"
        val requestKey = listOf(
            countryCode.orEmpty(), language.orEmpty(), tag.orEmpty(),
            name.orEmpty(), order, reverse.toString()
        ).joinToString("|")
        radioRequestKey = requestKey
        radioPage = 0
        radioSeenUuids.clear()
        radioStations = emptyList()
        radioHasMore = false
        isRadioLoading = true
        isLoadingMoreRadio = false
        radioError = null
        radioErrorIsNetwork = false

        val activeFilters = listOfNotNull(
            MusicPreferences.radioCountryName.takeIf { countryCode != null },
            language,
            selectedGenreLabel,
            name?.let { "\"$it\"" }
        ).joinToString(" · ")

        radioJob = viewModelScope.launch {
            // Language filter: normalise aliases and scan the full relevant paginated
            // catalogue (fixes Malayalam / "ml" / "mal" / multilingual misses).
            // Radio search (header icon): radio-only search by name, frequency, language
            // and location across the internet station catalogue.
            // Otherwise: the existing country/genre popular paginated list.
            val page = safeRadioFetch {
                when {
                    language != null -> RadioBrowserClient.searchLanguageCatalogue(
                        language = language,
                        countryCode = countryCode,
                        tag = tag,
                        name = name,
                        order = order,
                        reverse = reverse
                    )
                    name != null -> RadioBrowserClient.searchStationsSmart(
                        query = name,
                        countryCode = countryCode,
                        tag = tag,
                        order = order,
                        reverse = reverse,
                        limit = RADIO_PAGE_SIZE
                    )
                    else -> RadioBrowserClient.searchStationPage(
                        countryCode = countryCode,
                        language = null,
                        tag = tag,
                        name = null,
                        order = order,
                        reverse = reverse,
                        offset = 0,
                        limit = RADIO_PAGE_SIZE
                    )
                }
            } ?: RadioStationPage(emptyList(), 0, success = false)
            if (radioRequestKey != requestKey) return@launch
            if (!page.success) {
                radioStations = emptyList()
                radioHasMore = false
                isRadioLoading = false
                radioErrorIsNetwork = true
                radioError = "Unable to load the radio directory. Check connection and retry."
                return@launch
            }
            val fresh = page.stations.filter { radioSeenUuids.add(it.stationUuid) }
            radioStations = fresh
            radioPage = 0
            radioHasMore = language == null && name == null &&
                page.rawCount >= RADIO_PAGE_SIZE && page.stations.isNotEmpty()
            isRadioLoading = false
            radioError = if (fresh.isEmpty()) {
                if (activeFilters.isNotBlank()) "No stations found for $activeFilters." else "No radio stations available right now."
            } else null
            if (radioLanguageOptions.isEmpty()) {
                val discovered = RadioBrowserClient.extractLanguages(page.stations)
                if (discovered.isNotEmpty()) radioLanguageOptions = discovered
            }
        }
    }

    /** Loads the next real Radio Browser page, deduplicating UUIDs across pages. */
    fun loadMoreRadioStations() {
        if (!radioHasMore || isRadioLoading || isLoadingMoreRadio) return
        val requestKey = radioRequestKey
        val countryCode = MusicPreferences.radioCountryCode.takeIf { it.isNotBlank() }
        val language = radioSelectedLanguage.takeIf { it != "All" }
        val tag = radioSelectedGenre.takeIf { it != "All" }?.lowercase()
        val name = radioSearchQuery.trim().takeIf { it.isNotBlank() }
        val order = radioSortOrder
        val reverse = order != "name"
        isLoadingMoreRadio = true
        radioLoadMoreError = null
        radioJob = viewModelScope.launch {
            var nextPage = radioPage + 1
            var lastFetchedPage = radioPage
            var attempts = 0
            var fresh = emptyList<RadioStation>()
            var rawCount = 0
            var apiStations = 0
            var success = true
            while (fresh.isEmpty() && attempts < 3) {
                val page = safeRadioFetch {
                    RadioBrowserClient.searchStationPage(
                        countryCode = countryCode,
                        language = language,
                        tag = tag,
                        name = name,
                        order = order,
                        reverse = reverse,
                        offset = nextPage * RADIO_PAGE_SIZE,
                        limit = RADIO_PAGE_SIZE
                    )
                } ?: RadioStationPage(emptyList(), 0, success = false)
                if (radioRequestKey != requestKey) return@launch
                if (!page.success) {
                    success = false
                    break
                }
                lastFetchedPage = nextPage
                rawCount = page.rawCount
                apiStations = page.stations.size
                fresh = page.stations.filter { radioSeenUuids.add(it.stationUuid) }
                if (fresh.isNotEmpty() || rawCount < RADIO_PAGE_SIZE || page.stations.isEmpty()) break
                nextPage++
                attempts++
            }
            if (radioRequestKey != requestKey) return@launch
            if (!success) {
                isLoadingMoreRadio = false
                radioLoadMoreError = "Couldn't load more stations. Tap to retry."
                return@launch
            }
            if (fresh.isNotEmpty()) radioStations = radioStations + fresh
            radioPage = lastFetchedPage
            radioHasMore = rawCount >= RADIO_PAGE_SIZE && apiStations > 0
            isLoadingMoreRadio = false
        }
    }

    // --- For you ---
    private fun forYouKey(): String {
        val liked = likedTracks.value.take(8).joinToString(",") { it.trackKey }
        val history = historyTracks.value.take(8).joinToString(",") { it.trackKey }
        val favArtists = favoriteArtists.value.take(8).joinToString(",") { it.artistKey }
        val completed = downloads.value
            .filter { it.downloadState == MusicDownloadState.COMPLETED }
            .take(8)
            .joinToString(",") { it.trackKey }
        return listOf(
            MusicPreferences.enabledSources.sorted().joinToString(","),
            MusicPreferences.catalogChoice.id,
            MusicPreferences.selectedLanguages.joinToString(","),
            liked, history, favArtists, completed
        ).joinToString("|")
    }

    fun loadForYouIfNeeded(force: Boolean = false) {
        val key = forYouKey()
        if (!force && forYouLoadedKey == key && (forYouMixes.isNotEmpty() || forYouError != null)) return
        if (isForYouLoading && !force) return
        forYouJob?.cancel()
        forYouLoadedKey = key
        isForYouLoading = true
        forYouError = null
        forYouJob = viewModelScope.launch {
            val (mixes, error) = try {
                buildForYouMixes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList<ForYouMix>() to "Unable to load For you mixes. Check connection and retry."
            }
            if (forYouLoadedKey != key) return@launch
            forYouMixes = mixes
            forYouError = error
            isForYouLoading = false
        }
    }

    fun refreshForYou() = loadForYouIfNeeded(force = true)

    private suspend fun <T> safeRadioFetch(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun fetchDailyMix(language: String, jioOn: Boolean, ytOn: Boolean): ForYouMix? {
        val displayLang = language.replaceFirstChar { it.uppercase() }
        val jioTracks = if (jioOn) {
            safeRadioFetch { JioSaavnNetworkClient.getLanguageTrending(language, 15) }.orEmpty()
        } else emptyList()
        val sourceJio = jioTracks.isNotEmpty()
        val tracks = if (sourceJio) jioTracks else if (ytOn) {
            safeRadioFetch { YouTubeMusicClient.searchSongs("top ${language.lowercase()} songs", 15) }.orEmpty()
        } else emptyList()
        val distinct = tracks
            .filterNot { it.isRadioStream || it.isUnavailable || com.example.music.MusicHiddenTracksStore.isHidden(it) }
            .distinctBy { it.stableKey }
        if (distinct.isEmpty()) return null
        return ForYouMix(
            id = "daily_${language.lowercase()}",
            title = "Daily mix · $displayLang",
            subtitle = if (sourceJio) "Trending in $displayLang on JioSaavn" else "From YouTube Music search",
            tracks = distinct,
            source = if (sourceJio) MusicSource.JIOSAAVN else MusicSource.YTMUSIC
        )
    }

    private suspend fun fetchMoodMix(language: String, jioOn: Boolean, ytOn: Boolean): ForYouMix? {
        val query = "chill ${language.lowercase()} songs"
        val jioTracks = if (jioOn) {
            safeRadioFetch { JioSaavnNetworkClient.searchSongs(query, 15) }.orEmpty()
        } else emptyList()
        val sourceJio = jioTracks.isNotEmpty()
        val tracks = if (sourceJio) jioTracks else if (ytOn) {
            safeRadioFetch { YouTubeMusicClient.searchSongs(query, 15) }.orEmpty()
        } else emptyList()
        val distinct = tracks
            .filterNot { it.isRadioStream || it.isUnavailable || com.example.music.MusicHiddenTracksStore.isHidden(it) }
            .distinctBy { it.stableKey }
        if (distinct.isEmpty()) return null
        return ForYouMix(
            id = "mood_chill_${language.lowercase()}",
            title = "Mood mix · Chill",
            subtitle = if (sourceJio) "Chill $language songs on JioSaavn" else "Chill $language songs on YouTube Music",
            tracks = distinct,
            source = if (sourceJio) MusicSource.JIOSAAVN else MusicSource.YTMUSIC
        )
    }

    private suspend fun fetchArtistMix(artist: String, jioOn: Boolean, ytOn: Boolean): ForYouMix? {
        val jioTracks = if (jioOn) {
            safeRadioFetch { JioSaavnNetworkClient.searchSongs(artist, 15) }.orEmpty()
        } else emptyList()
        val sourceJio = jioTracks.isNotEmpty()
        val tracks = if (sourceJio) jioTracks else if (ytOn) {
            safeRadioFetch { YouTubeMusicClient.searchSongs(artist, 15) }.orEmpty()
        } else emptyList()
        val distinct = tracks
            .filterNot { it.isRadioStream || it.isUnavailable || com.example.music.MusicHiddenTracksStore.isHidden(it) }
            .distinctBy { it.stableKey }
        if (distinct.isEmpty()) return null
        val seed = distinct.firstOrNull { !it.isUnavailable && !it.isRadioStream }
        return ForYouMix(
            id = "artist_${artist.lowercase()}",
            title = "$artist mix",
            subtitle = "Artist radio · ${if (sourceJio) "JioSaavn" else "YouTube Music"}",
            tracks = distinct,
            radioSeed = seed,
            source = if (sourceJio) MusicSource.JIOSAAVN else MusicSource.YTMUSIC
        )
    }

    private suspend fun fetchFreshYtMix(language: String): ForYouMix? {
        val displayLang = language.replaceFirstChar { it.uppercase() }
        val tracks = safeRadioFetch {
            YouTubeMusicClient.searchSongs("new ${language.lowercase()} hits", 12)
        }.orEmpty()
            .filterNot { it.isRadioStream || it.isUnavailable || com.example.music.MusicHiddenTracksStore.isHidden(it) }
            .distinctBy { it.stableKey }
        if (tracks.isEmpty()) return null
        return ForYouMix(
            id = "fresh_yt_${language.lowercase()}",
            title = "Fresh picks · $displayLang",
            subtitle = "New $displayLang hits on YouTube Music",
            tracks = tracks,
            source = MusicSource.YTMUSIC
        )
    }

    private suspend fun buildForYouMixes(): Pair<List<ForYouMix>, String?> {
        val offline = MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE
        val jioOn = !offline && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
        val ytOn = !offline && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
        val liked = likedTracks.value.map { it.toMusicTrack() }
        val history = historyTracks.value.map { it.toMusicTrack() }
        val completed = downloads.value
            .filter { it.downloadState == MusicDownloadState.COMPLETED }
            .map { it.toMusicTrack() }

        val seenLocal = LinkedHashSet<String>()
        val localTracks = (liked + completed + history)
            .filter { !it.isRadioStream && !it.isUnavailable && !com.example.music.MusicHiddenTracksStore.isHidden(it) && seenLocal.add(it.stableKey) }
            .take(25)
        val mixes = mutableListOf<ForYouMix>()
        if (localTracks.isNotEmpty()) {
            mixes += ForYouMix(
                id = "your_mix",
                title = "Your mix",
                subtitle = "From your likes, history and offline library",
                tracks = localTracks
            )
        }
        val seed = (liked + history + completed).firstOrNull { !it.isRadioStream && !it.isUnavailable }
        if (seed != null && (jioOn || ytOn)) {
            mixes += ForYouMix(
                id = "your_station",
                title = "Your station",
                subtitle = "Uninterrupted radio based on ${seed.title}",
                radioSeed = seed
            )
        }

        val languages = MusicPreferences.selectedLanguages
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val primaryLang = languages.firstOrNull() ?: "Malayalam"

        val artistNames = buildList {
            favoriteArtists.value.take(3).forEach { add(it.name) }
            liked.take(5).forEach { add(MusicMatching.primaryArtist(it.artist)) }
            history.take(5).forEach { add(MusicMatching.primaryArtist(it.artist)) }
        }
        val artists = artistNames
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", true) && !MusicMatching.isPlaceholderArtist(it) }
            .distinctBy { it.lowercase() }
            .take(2)

        if (jioOn || ytOn) {
            coroutineScope {
                val ytMixCardsDeferred = if (ytOn && YouTubeMusicAuth.isSignedIn) {
                    async { safeRadioFetch { YouTubeMusicClient.getSignedInMixPlaylists(limit = 6) }.orEmpty() }
                } else null
                val dailyDeferred = async { fetchDailyMix(primaryLang, jioOn, ytOn) }
                val moodDeferred = async { fetchMoodMix(primaryLang, jioOn, ytOn) }
                val artistDeferred = artists.map { name -> async { fetchArtistMix(name, jioOn, ytOn) } }
                val freshDeferred = if (ytOn) async { fetchFreshYtMix(primaryLang) } else null
                val ytMixCards = ytMixCardsDeferred?.await().orEmpty()
                val ytAccountMixes = ytMixCards.map { card ->
                    ForYouMix(
                        id = "yt_mix_${card.playlistId}",
                        title = card.title,
                        subtitle = card.subtitle,
                        source = MusicSource.YTMUSIC,
                        artworkUrl = card.artworkUrl,
                        ytPlaylistId = card.playlistId
                    )
                }
                val onlineMixes = buildList {
                    addAll(ytAccountMixes)
                    dailyDeferred.await()?.let(::add)
                    artistDeferred.forEach { d -> d.await()?.let(::add) }
                    moodDeferred.await()?.let(::add)
                    freshDeferred?.await()?.let(::add)
                }
                val existingIds = mixes.map { it.id }.toSet()
                onlineMixes.forEach { if (it.id !in existingIds) mixes += it }
            }
        }
        val error = if (mixes.isEmpty() && (jioOn || ytOn)) {
            "Couldn't load For you mixes right now. Check connection and retry."
        } else null
        return mixes to error
    }

    fun toggleFavoriteStation(station: RadioStation) {
        viewModelScope.launch(Dispatchers.IO) {
            val exists = radioFavorites.value.any { it.stationUuid == station.stationUuid }
            if (exists) musicDao.removeRadioFavorite(station.stationUuid)
            else musicDao.saveRadioFavorite(
                RadioFavoriteStationEntity(
                    stationUuid = station.stationUuid,
                    name = station.name,
                    streamUrl = station.streamUrl,
                    urlResolved = station.urlResolved,
                    favicon = station.favicon,
                    country = station.country,
                    countryCode = station.countryCode,
                    state = "",
                    language = station.language,
                    tags = station.tags,
                    codec = station.codec,
                    bitrate = station.bitrate
                )
            )
        }
    }
}
