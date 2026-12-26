package com.example.ui.viewmodel

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.FavoriteEntity
import com.example.data.local.HeartFavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.local.namespacedSubjectId
import com.example.data.local.providerFromSubjectId
import com.example.data.local.savedProvider
import com.example.data.local.stripProviderPrefix
import com.example.data.local.subjectIdForProvider
import com.example.util.HomeSectionEntry
import com.example.data.local.MovieDatabase
import com.example.data.model.AniFamProgressItem
import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.network.MovieBoxRetrofitClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import com.example.util.SubtitlePreference
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import com.example.data.download.*
import com.example.data.local.aniFamHistory
import com.example.data.local.historyProvider
import com.example.data.local.titleKey
import com.example.data.local.historyKey
import com.example.data.local.resumePosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.security.MessageDigest
import android.widget.Toast
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import androidx.compose.runtime.snapshotFlow

data class ActiveDownload(
    val id: Long,
    val title: String,
    val progress: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val status: Int = android.app.DownloadManager.STATUS_RUNNING,
    val reason: Int = 0,
    val url: String = "",
    val posterUrl: String = "",
    val detail: String = "",
    val bytesPerSecond: Long = 0
)

class MovieViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    private val local = database.movieDao()
    val recentSearches = local.recentSearches().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val favoriteChannels = local.favoriteChannels().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun rememberSearch(source: String, input: String) {
        val term = input.trim().replace(Regex("\\s+"), " ")
        if (term.isBlank()) return
        viewModelScope.launch {
            local.saveSearch(com.example.data.local.RecentSearch(source, term.lowercase(java.util.Locale.ROOT), term, System.currentTimeMillis()))
        }
    }

    fun forgetSearch(entry: com.example.data.local.RecentSearch) = viewModelScope.launch {
        local.deleteSearch(entry.source, entry.normalized)
    }
    fun clearSearchHistory() = viewModelScope.launch { local.clearSearches() }

    fun toggleChannel(key: String, country: String, name: String, saved: Boolean) = viewModelScope.launch {
        if (saved) local.removeChannel(key) else local.saveChannel(com.example.data.local.FavoriteChannel(key, country, name))
    }

    private var liveTvFavoritesMerged = false

    /**
     * Folds Live TV favourites that were bookmarked while "India Geo-Locked" existed as its own
     * country into the single unified India entry. The channel part of the key is preserved, so a
     * favourite keeps pointing at the same stream source; only the country prefix changes.
     * Idempotent and non-destructive: on a key clash the unified India row wins.
     */
    fun mergeLegacyLiveTvCountryFavorites(legacyCountry: String = "IN_GEO", unifiedCountry: String = "IN") {
        if (liveTvFavoritesMerged) return
        liveTvFavoritesMerged = true
        viewModelScope.launch {
            try {
                val legacy = local.favoriteChannelsForCountry(legacyCountry)
                if (legacy.isNotEmpty()) {
                    val remapped = legacy.map { favorite ->
                        val suffix = favorite.channelKey.substringAfter("|", missingDelimiterValue = "")
                        val targetKey = if (suffix.isBlank()) {
                            "$unifiedCountry|${favorite.channelKey}"
                        } else {
                            "$unifiedCountry|$suffix"
                        }
                        com.example.data.local.FavoriteChannel(targetKey, unifiedCountry, favorite.name)
                    }
                    local.saveChannels(remapped)
                    local.removeChannels(legacy.map { it.channelKey })
                }
            } catch (_: Exception) {
                liveTvFavoritesMerged = false
            }
        }
    }

    // Developer and Sandbox / Lockout State
    var isDeveloper by mutableStateOf(prefs.isDeveloper)
        private set

    var isEmulatorDetected by mutableStateOf(false)
        private set

    var isLocked by mutableStateOf(false)
        private set

    var passwordAttempts by mutableStateOf(0)
    var showPasswordDialog by mutableStateOf(false)
    var showDocsScreen by mutableStateOf(false)
    var customMcc by mutableStateOf(prefs.spCode.ifEmpty { "40401" })
    var customCountryIso by mutableStateOf(prefs.localIso.ifEmpty { "in" })
    var mockHost by mutableStateOf(prefs.mockHost)
    var defaultStreamQuality by mutableStateOf(prefs.defaultStreamQuality)
    var defaultDownloadQuality by mutableStateOf(prefs.defaultDownloadQuality)

    fun setDefaultStreamQualityPref(quality: String) {
        defaultStreamQuality = quality
        prefs.defaultStreamQuality = quality
    }

    fun setDefaultDownloadQualityPref(quality: String) {
        defaultDownloadQuality = quality
        prefs.defaultDownloadQuality = quality
    }

    fun selectStreamByPreference(streamList: List<com.example.data.model.StreamItem>, preference: String): com.example.data.model.StreamItem? {
        if (streamList.isEmpty()) return null
        if (preference.equals("Auto", ignoreCase = true)) {
            val autoStream = streamList.find { it.quality.equals("Auto", ignoreCase = true) }
            if (autoStream != null) return autoStream
            return selectHighestQualityStream(streamList)
        }
        if (preference.equals("Highest", ignoreCase = true)) {
            return selectHighestQualityStream(streamList)
        }
        val prefDigits = preference.filter { it.isDigit() }.toIntOrNull()
        val exact = streamList.find { 
            val qDigits = it.quality.filter { c -> c.isDigit() }.toIntOrNull()
            qDigits == prefDigits
        }
        if (exact != null) return exact
        if (prefDigits != null) {
            val nonAutoStreams = streamList.filter { it.quality.filter { c -> c.isDigit() }.isNotEmpty() }
            if (nonAutoStreams.isNotEmpty()) {
                return nonAutoStreams.minByOrNull { 
                    val q = it.quality.filter { c -> c.isDigit() }.toIntOrNull() ?: 1080
                    Math.abs(q - prefDigits)
                }
            }
        }
        return streamList.firstOrNull()
    }

    fun selectHighestQualityStream(streamList: List<com.example.data.model.StreamItem>): com.example.data.model.StreamItem? {
        if (streamList.isEmpty()) return null
        return streamList.maxByOrNull { stream ->
            val q = stream.quality.lowercase()
            when {
                q.contains("4k") || q.contains("2160") -> 2160
                q.contains("1080") -> 1080
                q.contains("720") -> 720
                q.contains("480") -> 480
                q.contains("360") -> 360
                else -> q.filter { it.isDigit() }.toIntOrNull() ?: 0
            }
        } ?: streamList.firstOrNull()
    }

    // UI Dashboard State
    var selectedCategoryTab by mutableStateOf(2) // Defaults to Movies (ID 2)
    var selectedSubject by mutableStateOf<MovieSubject?>(null)
    var originalSubjectDetail by mutableStateOf<MovieSubject?>(null)
    var maxSeasonLimitConstraint by mutableStateOf<Int?>(null)
    var selectedResource by mutableStateOf<com.example.data.model.ResourceDetector?>(null)
    var seasonsList by mutableStateOf<List<Int>>(emptyList())
    var selectedSeason by mutableStateOf(1)
    var episodesList by mutableStateOf<List<Episode>>(emptyList())
    var isLoadingEpisodes by mutableStateOf(false)
    var detailRecommendations by mutableStateOf<List<MovieSubject>>(emptyList())
    
    // Player / Streaming Resolver State
    var currentEpisode by mutableStateOf<Episode?>(null)
    var playInfo by mutableStateOf<PlayInfo?>(null)
    var selectedStream by mutableStateOf<StreamItem?>(null)
    var selectedSubtitle by mutableStateOf<SubtitleItem?>(null)
    var isPlaying by mutableStateOf(false)
    var playbackProgressMs by mutableStateOf(0L)
    var isPlaybackLoading by mutableStateOf(false)
    val sessionPlaybackSpeed = mutableStateOf(1f)
    var mediaDurationMs by mutableStateOf(0L)
    var isLiveTvPlaying by mutableStateOf(false)


    // Data lists
    private val _trendingMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val trendingMovies: StateFlow<List<MovieSubject>> = _trendingMovies.asStateFlow()

    private val _categoryMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val categoryMovies: StateFlow<List<MovieSubject>> = _categoryMovies.asStateFlow()
    
    private val categoryCache = mutableMapOf<Int, List<MovieSubject>>()

    private val _categorySections = MutableStateFlow<List<CategorySection>>(emptyList())
    val categorySections: StateFlow<List<CategorySection>> = _categorySections.asStateFlow()

    private val categorySectionsCache = mutableMapOf<Int, List<CategorySection>>()

    private val _searchResults = MutableStateFlow<List<MovieSubject>>(emptyList())
    val searchResults: StateFlow<List<MovieSubject>> = _searchResults.asStateFlow()

    var isSearching by mutableStateOf(false)
    var isDashboardLoading by mutableStateOf(false)

    /**
     * True until the very first dashboard load has settled: cached content painted,
     * a successful first response, or a terminal error. The startup intro is
     * dismissed on this signal, so it must not wait for every poster or provider.
     * Never reset later — provider/category switches are not startup.
     */
    var isStartupPending by mutableStateOf(true)
        private set

    var searchQuery by mutableStateOf("")

    /**
     * Monotonically increasing token used to discard dashboard responses that
     * belong to a provider/category generation that is no longer active. Every
     * provider switch or category load bumps it, so an in-flight request from a
     * previous provider can never overwrite the fresh feed.
     */
    private var dashboardGeneration = 0

    private fun nextDashboardGeneration(): Int {
        dashboardGeneration += 1
        return dashboardGeneration
    }

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _cloudFavoritesMovieBox = MutableStateFlow<List<FavoriteEntity>>(emptyList())
    private val _cloudFavoritesAniFam = MutableStateFlow<List<FavoriteEntity>>(emptyList())

    /**
     * Universal Watch Later list across ALL providers.
     * Cloud lists for signed-in providers are merged with local rows without hiding
     * items from other providers.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val favoritesList: StateFlow<List<FavoriteEntity>> = combine(
        _cloudFavoritesMovieBox,
        _cloudFavoritesAniFam,
        repository.favorites
    ) { cloudMbox, cloudAni, localFavs ->
        val merged = linkedMapOf<String, FavoriteEntity>()
        (cloudMbox + cloudAni + localFavs).forEach { fav ->
            val key = "${fav.savedProvider}:${stripProviderPrefix(fav.id)}"
            if (!merged.containsKey(key)) merged[key] = fav
        }
        merged.values.sortedByDescending { it.addedAt }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Independent universal Heart Favorites list across ALL providers (Room v3). */
    val heartFavoritesList: StateFlow<List<HeartFavoriteEntity>> = repository.heartFavorites
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Universal Watch History & Continue Watching list across ALL providers. */
    val historyList: StateFlow<List<HistoryEntity>> = repository.history
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Transient provider override when opening a saved item from Library, Watch Later,
     * Favorites, Watch History, or Continue Watching so Home's [activeProvider] never changes.
     */
    var viewingProvider by mutableStateOf<String?>(null)
        private set

    val effectiveViewingProvider: String
        get() = viewingProvider ?: activeProvider

    private val discoveredHomeSectionsMap = mutableMapOf<String, List<HomeSectionEntry>>()

    fun updateDiscoveredHomeSections(provider: String, sections: List<HomeSectionEntry>) {
        if (sections.isNotEmpty()) {
            discoveredHomeSectionsMap[provider] = sections
        }
    }

    fun getDiscoveredHomeSections(provider: String): List<HomeSectionEntry> =
        discoveredHomeSectionsMap[provider].orEmpty()

    // Real User Authentication State
    var isLoggedIn by mutableStateOf(false)
        private set
    var currentUserProfile by mutableStateOf<com.example.data.model.UserProfile?>(null)
        private set
    var authErrorMsg by mutableStateOf("")
    var isAuthLoading by mutableStateOf(false)

    // Active Provider
    var activeProvider by mutableStateOf(prefs.activeProvider)
        private set

    val isAniFam: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_ANIFAM

    val isCastle: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_CASTLE

    // Provider-confirmed MovieBox availability for the open details screen.
    var detailAvailability by mutableStateOf(DetailAvailability.NOT_APPLICABLE)
        private set
    var detailAvailabilityNote by mutableStateOf("")
        private set
    private var availabilityJob: Job? = null
    private var availabilityGeneration = 0

    fun checkDetailAvailability(episode: Episode? = null) {
        availabilityJob?.cancel()
        val generation = ++availabilityGeneration
        val subject = selectedSubject
        if (subject == null || effectiveViewingProvider != PreferencesManager.PROVIDER_MOVIEBOX) {
            detailAvailability = DetailAvailability.NOT_APPLICABLE
            detailAvailabilityNote = ""
            return
        }
        detailAvailability = DetailAvailability.CHECKING
        detailAvailabilityNote = ""
        availabilityJob = viewModelScope.launch {
            try {
                detailJob?.join()
                seasonJob?.join()
                if (generation != availabilityGeneration) return@launch
                val subj = selectedSubject ?: return@launch
                var season = 0
                var epNum = 0
                if (subj.isTvShow) {
                    val ep = episode ?: episodesList.firstOrNull() ?: run {
                        val s = seasonsList.firstOrNull() ?: 1
                        val loaded = repository.getEpisodes(subj.id, s)
                        if (generation != availabilityGeneration) return@launch
                        if (loaded.isNotEmpty()) episodesList = loaded
                        loaded.firstOrNull()
                    }
                    if (ep == null) {
                        detailAvailability = DetailAvailability.COMING_SOON
                        detailAvailabilityNote = "No playable episode stream was confirmed for this series."
                        return@launch
                    }
                    season = ep.seasonNumber
                    epNum = ep.episodeNumber
                }
                val info = repository.getPlayInfo(
                    subjectId = subj.id,
                    season = season,
                    episode = epNum,
                    resourceId = selectedResource?.resourceId,
                    aniFam = false
                )
                if (generation != availabilityGeneration) return@launch
                val hasStream = info.streamList.any { it.url.isNotBlank() }
                if (hasStream) {
                    detailAvailability = DetailAvailability.AVAILABLE
                    detailAvailabilityNote = ""
                } else {
                    detailAvailability = DetailAvailability.COMING_SOON
                    detailAvailabilityNote = if (subj.isTvShow) {
                        "No playable audio or video stream was confirmed for this episode."
                    } else {
                        "No playable audio or video stream was confirmed for this title."
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == availabilityGeneration) {
                    detailAvailability = DetailAvailability.RETRY
                    detailAvailabilityNote = "Could not check availability."
                }
            }
        }
    }

    /** Provider-scoped feed error (CASTLE today). Null when the provider is healthy. */
    var feedError by mutableStateOf<String?>(null)
        private set

    private val aniFamApi: com.example.data.network.AniFamApi
        get() = com.example.data.network.AniFamRetrofitClient.getApi(prefs)

    // AniFam dynamic genres
    var aniFamGenres by mutableStateOf<List<com.example.data.model.AniFamGenreItem>>(emptyList())
        private set
    var isLoadingAniFamGenres by mutableStateOf(false)
        private set

    // AniFam W2G (Watch Together) State
    var w2gPublicRooms by mutableStateOf<List<com.example.data.model.W2GRoomItem>>(emptyList())
        private set
    var isLoadingW2GRooms by mutableStateOf(false)
        private set
    var activeW2GRoom by mutableStateOf<com.example.data.model.W2GRoomDetail?>(null)
    var isHostingW2G by mutableStateOf(false)
    var isGuestWatchingOnOwn by mutableStateOf(false)
    var activeExistingW2GRoom by mutableStateOf<com.example.data.model.W2GRoomItem?>(null)
    var showActiveRoomDialog by mutableStateOf(false)
    val w2gMessages = androidx.compose.runtime.mutableStateListOf<com.example.data.model.W2GMessage>()
    var w2gSlowModeRemaining by mutableStateOf(0)
    private var w2gPollingJob: kotlinx.coroutines.Job? = null
    private var w2gSlowModeJob: kotlinx.coroutines.Job? = null

    fun loadPublicW2GRooms() {
        if (!isAniFam) return
        isLoadingW2GRooms = true
        viewModelScope.launch {
            try {
                w2gPublicRooms = repository.getW2GRooms("on_air", 1)
            } finally {
                isLoadingW2GRooms = false
            }
        }
    }

    fun joinW2GRoomByCode(code: String, onSuccess: () -> Unit = {}, onError: (String) -> Unit = {}) {
        val cleanCode = code.trim().lowercase()
        if (cleanCode.length < 5) {
            onError("Please enter a valid room code")
            return
        }
        viewModelScope.launch {
            try {
                val room = repository.joinW2GRoom(cleanCode)
                if (room != null) {
                    val currentUserId = currentUserProfile?.userId?.toIntOrNull()
                    val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
                    val isHost = (room.host?.id != null && room.host.id == currentUserId) ||
                                 (room.host?.name != null && currentUserName != null && (room.host.name.equals(currentUserName, ignoreCase = true) || room.host.name.startsWith(currentUserName, ignoreCase = true)))
                    setupActiveW2GRoom(room, isHost = isHost)
                    onSuccess()
                } else {
                    onError("Failed to join room. It may have ended or code is invalid.")
                }
            } catch (e: Exception) {
                onError(e.message ?: "Could not connect to room")
            }
        }
    }

    fun createW2GRoomForCurrentEpisode(
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val ep = currentEpisode ?: return
        val subject = selectedSubject ?: return
        val numId = subject.id.removePrefix("anifam_").toIntOrNull() ?: return
        val track = if (selectedResource?.name?.contains("dub", ignoreCase = true) == true) "dub" else "sub"
        viewModelScope.launch {
            try {
                val episodeId = repository.getAniFamEpisodeId(numId, ep.episodeNumber) ?: ep.episodeId.removePrefix("anifam_${numId}_").toIntOrNull()
                if (episodeId == null) {
                    onError("Could not determine episode ID")
                    return@launch
                }
                val roomName = "${subject.name} Ep ${ep.episodeNumber}"
                val room = repository.createW2GRoom(episodeId, roomName, track)
                if (room != null) {
                    repository.startW2GRoom(room.public_id)
                    setupActiveW2GRoom(room, isHost = true)
                    onSuccess(room.public_id)
                } else {
                    onError("Could not create watch party room")
                }
            } catch (e: com.example.data.model.W2GActiveRoomException) {
                val existing = e.activeRoom
                if (existing != null) {
                    activeExistingW2GRoom = existing
                    showActiveRoomDialog = true
                    onError("ACTIVE_ROOM_EXISTS")
                } else {
                    onError(e.serverMessage)
                }
            } catch (e: com.example.data.model.W2GUnauthorizedException) {
                onError("AUTH_REQUIRED")
            } catch (e: Exception) {
                onError(e.message ?: "Error creating watch party")
            }
        }
    }

    fun endExistingAndCreateNewW2GRoom(
        existingRoomId: String,
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.endW2GRoom(existingRoomId)
                createW2GRoomForCurrentEpisode(onSuccess = onSuccess, onError = onError)
            } catch (e: Exception) {
                onError(e.message ?: "Failed to end existing room")
            }
        }
    }

    fun rejoinExistingW2GRoom(
        roomId: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val detail = repository.getW2GRoomDetail(roomId)
                if (detail != null) {
                    setupActiveW2GRoom(detail, isHost = true)
                    onSuccess()
                } else {
                    joinW2GRoomByCode(roomId, onSuccess = onSuccess, onError = onError)
                }
            } catch (e: Exception) {
                onError(e.message ?: "Could not rejoin room")
            }
        }
    }

    private fun setupActiveW2GRoom(room: com.example.data.model.W2GRoomDetail, isHost: Boolean) {
        val currentUserId = currentUserProfile?.userId?.toIntOrNull()
        val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
        val userIsHost = isHost ||
            (room.host?.id != null && room.host.id == currentUserId) ||
            (room.host?.name != null && currentUserName != null && (room.host.name.equals(currentUserName, ignoreCase = true) || room.host.name.startsWith(currentUserName, ignoreCase = true)))

        activeW2GRoom = room
        isHostingW2G = userIsHost
        isGuestWatchingOnOwn = false
        w2gMessages.clear()
        w2gMessages.addAll(room.messages)
        startW2GPolling(room.public_id)

        // Automatically load and prepare video playback for the room
        val animeId = room.anime?.id
        val epNum = room.episode?.episodeNumber ?: 1
        if (animeId != null) {
            val movieSubject = room.anime.toMovieSubject()
            selectedSubject = movieSubject
            val targetEpisode = Episode(
                episodeId = "anifam_${animeId}_$epNum",
                title = "Episode $epNum",
                episodeNumber = epNum,
                seasonNumber = 1
            )
            currentEpisode = targetEpisode
            selectEpisode(targetEpisode)
        }
    }

    private fun startW2GPolling(roomId: String) {
        w2gPollingJob?.cancel()
        w2gPollingJob = viewModelScope.launch {
            while (isActive && activeW2GRoom != null) {
                kotlinx.coroutines.delay(2000)
                try {
                    val updated = repository.getW2GRoomDetail(roomId)
                    if (updated != null) {
                        val currentUserId = currentUserProfile?.userId?.toIntOrNull()
                        val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
                        if ((updated.host?.id != null && updated.host.id == currentUserId) ||
                            (updated.host?.name != null && currentUserName != null && (updated.host.name.equals(currentUserName, ignoreCase = true) || updated.host.name.startsWith(currentUserName, ignoreCase = true)))) {
                            isHostingW2G = true
                        }
                        activeW2GRoom = updated
                        val existingIds = w2gMessages.mapNotNull { it.id }.toSet()
                        val newMessages = updated.messages.filter { it.id != null && !existingIds.contains(it.id) }
                        if (newMessages.isNotEmpty()) {
                            w2gMessages.addAll(newMessages)
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun sendW2GMessage(text: String, onError: (String) -> Unit = {}) {
        val room = activeW2GRoom ?: return
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return
        if (w2gSlowModeRemaining > 0) {
            onError("Slow mode: please wait ${w2gSlowModeRemaining}s")
            return
        }
        viewModelScope.launch {
            val sent = repository.sendW2GMessage(room.public_id, cleanText)
            if (sent != null) {
                w2gMessages.add(sent)
                startSlowModeCountdown(room.chat?.slow_mode ?: 5)
            } else {
                onError("Failed to send message")
            }
        }
    }

    private fun startSlowModeCountdown(seconds: Int) {
        w2gSlowModeRemaining = seconds
        w2gSlowModeJob?.cancel()
        w2gSlowModeJob = viewModelScope.launch {
            while (w2gSlowModeRemaining > 0) {
                kotlinx.coroutines.delay(1000)
                w2gSlowModeRemaining--
            }
        }
    }

    fun syncW2GPlayback(action: String, position: Int) {
        val room = activeW2GRoom ?: return
        if (!isHostingW2G) return
        viewModelScope.launch {
            repository.syncW2GRoom(room.public_id, action, position)
        }
    }

    fun leaveActiveW2GRoom() {
        val room = activeW2GRoom ?: return
        val roomId = room.public_id
        val wasHost = isHostingW2G
        activeW2GRoom = null
        isGuestWatchingOnOwn = false
        w2gPollingJob?.cancel()
        w2gSlowModeJob?.cancel()
        w2gMessages.clear()
        selectedSubject = null
        playInfo = null
        viewModelScope.launch {
            if (wasHost) {
                repository.endW2GRoom(roomId)
            } else {
                repository.leaveW2GRoom(roomId)
            }
        }
    }

    // Dynamic Categories
    private val defaultMovieBoxCategories = listOf(
        2 to "Home",
        5 to "Series",
        8 to "Anime",
        18 to "Asian"
    )

    private val defaultAniFamCategories = listOf(
        0 to "Home"
    )

    private val defaultCastleCategories = listOf(
        0 to "Home",
        2 to "Movies",
        1 to "Series"
    )

    val defaultCategories: List<Pair<Int, String>>
        get() = when {
            isAniFam -> defaultAniFamCategories
            isCastle -> defaultCastleCategories
            else -> defaultMovieBoxCategories
        }

    private val _activeCategories = MutableStateFlow<List<Pair<Int, String>>>(
        when (prefs.activeProvider) {
            PreferencesManager.PROVIDER_ANIFAM -> defaultAniFamCategories
            PreferencesManager.PROVIDER_CASTLE -> defaultCastleCategories
            else -> defaultMovieBoxCategories
        }
    )
    val activeCategories: StateFlow<List<Pair<Int, String>>> = _activeCategories

    // Download Cache State (Kept in memory for instant screen opening)
    var downloadedFiles by mutableStateOf<List<java.io.File>>(emptyList())
    var activeDownloads by mutableStateOf<List<ActiveDownload>>(emptyList())

    var isDownloadScanLoaded by mutableStateOf(false)
    var playingDownloadedFile by mutableStateOf<java.io.File?>(null)
        private set

    fun playDownloadedFile(file: java.io.File?) {
        if (file != null) {
            cancelPlaybackRequest()
            castleFallback = null
            playInfo = null
        }
        playingDownloadedFile = file
    }
    private var askedForStorageAccess = false

    // App In-App Update State
    data class AppUpdateInfo(
        val latestVersionName: String,
        val latestVersionCode: Int,
        val changelog: String,
        val downloadUrl: String,
        val isForceUpdate: Boolean
    )

    var availableUpdateInfo by mutableStateOf<AppUpdateInfo?>(null)
    var isCheckingUpdate by mutableStateOf(false)
    var isDownloadingUpdate by mutableStateOf(false)
    var updateDownloadProgress by mutableStateOf(0)
    var updateStatusMessage by mutableStateOf("")
    var updateDownloadedBytes by mutableStateOf(0L)
    var updateTotalBytes by mutableStateOf(0L)
    var updateDownloadFailed by mutableStateOf(false)
    private var validatedUpdateApk: java.io.File? = null
    private var updateDownloadJob: kotlinx.coroutines.Job? = null

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        if (bytes < 1024L * 1024L) return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** Human readable "12.3 MB / 7.5 MB" style transfer counter for the update dialog. */
    fun updateTransferLabel(): String {
        val done = updateDownloadedBytes
        val total = updateTotalBytes
        if (done <= 0L) return ""
        return if (total > 0L) "${formatBytes(done)} / ${formatBytes(total)}" else formatBytes(done)
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        isDownloadingUpdate = false
        updateDownloadProgress = 0
        updateDownloadedBytes = 0L
        updateTotalBytes = 0L
        updateDownloadFailed = false
        updateStatusMessage = ""
    }

    init {
        com.example.data.download.DownloadPreferences.load(application)
        defaultDownloadQuality = com.example.data.download.DownloadPreferences.current.defaultQuality
        viewModelScope.launch(Dispatchers.IO) { com.example.data.download.DownloadQueue.restore(application) }
        if (prefs.mockHost.contains("10.0.2.2") || prefs.mockHost.contains("run.app") || prefs.mockHost.contains("ais-dev-") || prefs.mockHost.isEmpty()) {
            prefs.mockHost = "http://127.0.0.1:3000"
            mockHost = "http://127.0.0.1:3000"
        }
        loadActiveCategories()
        checkLockoutStatus()
        loadDashboardContent()
        checkUserSession()
        loadSearchSuggestions()
        refreshWatchlist()
        scanDownloadedFiles()
        checkForUpdates(isManualCheck = false)
    }

    fun checkForUpdates(isManualCheck: Boolean = false, onComplete: ((Boolean, String) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            if (isManualCheck) isCheckingUpdate = true
            try {
                // Endpoints: jsDelivr CDN first for speed & reliability, raw GitHub as fallback
                val endpoints = listOf(
                    String(android.util.Base64.decode("aHR0cHM6Ly9jZG4uanNkZWxpdnIubmV0L2doL2l0elNOU1IvQ2luZVZhdWx0QG1haW4vdmVyc2lvbi5qc29u", android.util.Base64.DEFAULT), Charsets.UTF_8).trim(),
                    String(android.util.Base64.decode("aHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL2l0elNOU1IvQ2luZVZhdWx0L21haW4vdmVyc2lvbi5qc29u", android.util.Base64.DEFAULT), Charsets.UTF_8).trim()
                )

                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                var bodyString: String? = null
                var bestVersionCode = -1
                for (targetUrl in endpoints) {
                    try {
                        val finalUrl = if (targetUrl.contains("jsdelivr")) "$targetUrl?t=${System.currentTimeMillis()}" else targetUrl
                        val request = okhttp3.Request.Builder()
                            .url(finalUrl)
                            .header("User-Agent", "CineVaultApp")
                            .header("Cache-Control", "no-cache")
                            .build()

                        client.newCall(request).execute().use { response ->
                            if (response.isSuccessful) {
                                val candidateBody = response.body?.string()
                                if (!candidateBody.isNullOrBlank()) {
                                    // A CDN can lag behind main; never let a stale copy mask a newer release.
                                    val candidateCode = try {
                                        org.json.JSONObject(candidateBody).optInt("versionCode", 0)
                                    } catch (_: Exception) {
                                        0
                                    }
                                    if (bodyString.isNullOrBlank() || candidateCode > bestVersionCode) {
                                        bodyString = candidateBody
                                        bestVersionCode = candidateCode
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // Fallback to next candidate endpoint
                    }
                }

                if (!bodyString.isNullOrBlank()) {
                    val json = org.json.JSONObject(bodyString)

                    val remoteVersionName = json.optString("versionName", "").trim()
                    val remoteVersionCode = json.optInt("versionCode", 0)
                    val forceUpdate = json.optBoolean("forceUpdate", false)
                    val changelog = json.optString("changelog", "").trim()
                    val downloadUrl = json.optString("downloadUrl", "").trim()

                    val currentVersionCode = try {
                        val pInfo = getApplication<Application>().packageManager.getPackageInfo(getApplication<Application>().packageName, 0)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode.toInt() else pInfo.versionCode
                    } catch (e: Exception) { 2 }

                    val currentVersionName = try {
                        getApplication<Application>().packageManager.getPackageInfo(getApplication<Application>().packageName, 0).versionName ?: "2.0"
                    } catch (e: Exception) { "2.0" }

                    val hasNewerVersion = remoteVersionCode > currentVersionCode

                    if (hasNewerVersion && downloadUrl.isNotEmpty()) {
                        val prefsManager = android.preference.PreferenceManager.getDefaultSharedPreferences(getApplication<Application>())
                        val lastDismissedMillis = prefsManager.getLong("last_update_dismissed_timestamp", 0L)
                        val fiveDaysMillis = 5L * 24 * 60 * 60 * 1000 // 5 days cooldown
                        val isCooldownPassed = (System.currentTimeMillis() - lastDismissedMillis) >= fiveDaysMillis

                        // Force updates always show; optional updates obey the 5-day cooldown unless manually checked from settings
                        if (forceUpdate || isManualCheck || isCooldownPassed) {
                            withContext(Dispatchers.Main) {
                                availableUpdateInfo = AppUpdateInfo(
                                    latestVersionName = remoteVersionName.ifEmpty { "v$remoteVersionCode" },
                                    latestVersionCode = remoteVersionCode,
                                    changelog = changelog,
                                    downloadUrl = downloadUrl,
                                    isForceUpdate = forceUpdate
                                )
                                onComplete?.invoke(true, "New update v$remoteVersionName available!")
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            availableUpdateInfo = null
                            if (isManualCheck) {
                                onComplete?.invoke(false, "You are using the latest version ($currentVersionName)")
                            }
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (isManualCheck) onComplete?.invoke(false, "Unable to reach update server. Check your internet connection.")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isManualCheck) onComplete?.invoke(false, "Unable to reach update server. Check your internet connection.")
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isCheckingUpdate = false
                }
            }
        }
    }

    private fun isVersionGreater(remote: String, local: String): Boolean {
        if (remote.isEmpty() || local.isEmpty()) return false
        val rParts = remote.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rVal = rParts.getOrElse(i) { 0 }
            val lVal = lParts.getOrElse(i) { 0 }
            if (rVal > lVal) return true
            if (rVal < lVal) return false
        }
        return false
    }

    fun downloadAndInstallUpdate(context: android.content.Context, downloadUrl: String) {
        if (isDownloadingUpdate) return

        val offeredVersionCode = availableUpdateInfo?.latestVersionCode?.toLong()
        val cachedApk = validatedUpdateApk
        if (cachedApk != null && cachedApk.exists()) {
            val validationError = if (offeredVersionCode != null) {
                validateUpdateApk(context, cachedApk, offeredVersionCode)
            } else {
                "Update version information is unavailable"
            }
            if (validationError == null) {
                installApk(context, cachedApk)
                return
            }
        }
        if (offeredVersionCode == null) {
            Toast.makeText(context, "Update version information is unavailable.", Toast.LENGTH_SHORT).show()
            return
        }

        val parsedUrl = try {
            java.net.URI(downloadUrl)
        } catch (_: Exception) {
            Toast.makeText(context, "Update URL is invalid.", Toast.LENGTH_SHORT).show()
            return
        }
        if (parsedUrl.scheme?.lowercase() != "https" || parsedUrl.host.isNullOrBlank()) {
            Toast.makeText(context, "Update URL must use HTTPS.", Toast.LENGTH_SHORT).show()
            return
        }

        isDownloadingUpdate = true
        updateDownloadProgress = 0
        updateDownloadedBytes = 0L
        updateTotalBytes = 0L
        updateDownloadFailed = false
        updateStatusMessage = "Connecting..."

        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch(Dispatchers.IO) {
            var response: okhttp3.Response? = null
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = okhttp3.Request.Builder()
                    .url(downloadUrl)
                    .header("User-Agent", "CineVaultApp")
                    .build()

                response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    withContext(Dispatchers.Main) {
                        isDownloadingUpdate = false
                        updateDownloadFailed = true
                        updateStatusMessage = ""
                        Toast.makeText(context, "Download failed: HTTP ${response.code}", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                val body = response.body ?: throw Exception("Empty response body")
                val contentLength = body.contentLength()
                val cacheDir = context.externalCacheDir ?: context.cacheDir
                val partialFile = java.io.File(cacheDir, "update.apk.partial")
                val apkFile = java.io.File(cacheDir, "update.apk")
                partialFile.delete()
                apkFile.delete()

                withContext(Dispatchers.Main) {
                    updateTotalBytes = if (contentLength > 0L) contentLength else 0L
                    updateStatusMessage = "Starting download"
                }

                val buffer = ByteArray(8 * 1024)
                var bytesRead: Int
                var totalBytesRead: Long = 0
                body.byteStream().use { inputStream ->
                    java.io.FileOutputStream(partialFile).use { outputStream ->
                        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                            if (!isActive) throw kotlinx.coroutines.CancellationException("Update download cancelled")
                            outputStream.write(buffer, 0, bytesRead)
                            totalBytesRead += bytesRead
                            if (contentLength > 0) {
                                val progress = ((totalBytesRead * 100) / contentLength).coerceIn(0, 100).toInt()
                                withContext(Dispatchers.Main) {
                                    updateDownloadProgress = progress
                                    updateDownloadedBytes = totalBytesRead
                                    updateTotalBytes = contentLength
                                    updateStatusMessage = "$progress%"
                                }
                            } else {
                                withContext(Dispatchers.Main) {
                                    updateDownloadedBytes = totalBytesRead
                                    updateStatusMessage = "Downloading ${formatBytes(totalBytesRead)}"
                                }
                            }
                        }
                        outputStream.fd.sync()
                    }
                }

                if (totalBytesRead == 0L) throw java.io.IOException("Downloaded APK is empty")
                if (contentLength >= 0L && totalBytesRead != contentLength) {
                    throw java.io.IOException("Incomplete APK download")
                }
                if (!partialFile.renameTo(apkFile)) {
                    throw java.io.IOException("Could not prepare downloaded APK")
                }

                val validationError = validateUpdateApk(context, apkFile, offeredVersionCode)
                if (validationError != null) {
                    apkFile.delete()
                    throw java.io.IOException(validationError)
                }

                withContext(Dispatchers.Main) {
                    validatedUpdateApk = apkFile
                    isDownloadingUpdate = false
                    updateDownloadFailed = false
                    updateDownloadProgress = 100
                    updateDownloadedBytes = totalBytesRead
                    updateTotalBytes = totalBytesRead
                    updateStatusMessage = "Verified · ready to install"
                    installApk(context, apkFile)
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                try { java.io.File(context.externalCacheDir ?: context.cacheDir, "update.apk.partial").delete() } catch (_: Exception) {}
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    isDownloadingUpdate = false
                    updateDownloadProgress = 0
                    updateDownloadedBytes = 0L
                    updateTotalBytes = 0L
                    updateDownloadFailed = false
                    updateStatusMessage = ""
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadingUpdate = false
                    updateDownloadFailed = true
                    updateStatusMessage = ""
                    Toast.makeText(context, "Update download failed: ${e.message ?: "Check your internet connection."}", Toast.LENGTH_LONG).show()
                }
            } finally {
                response?.close()
            }
        }
    }

    private fun validateUpdateApk(
        context: android.content.Context,
        apkFile: java.io.File,
        offeredVersionCode: Long
    ): String? {
        if (!apkFile.isFile || apkFile.length() <= 0L) return "Downloaded APK is empty"

        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        val archiveInfo = try {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (_: Exception) {
            null
        } ?: return "Downloaded file is not a valid APK"

        if (archiveInfo.packageName != "app.cinevault.classic") {
            return "APK package name does not match CineVault"
        }
        val downloadedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        if (downloadedVersionCode != offeredVersionCode) {
            return "APK versionCode is $downloadedVersionCode, expected $offeredVersionCode"
        }

        val archiveSigningInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.signingInfo
        } else {
            null
        }
        val archiveCerts = signingCertificateDigests(archiveSigningInfo, archiveInfo)
        if (archiveCerts.isEmpty()) return "Unable to verify APK signing certificate"
        val installedInfo = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (_: Exception) {
            null
        } ?: return "Unable to verify the installed CineVault signing identity"
        val installedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installedInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            installedInfo.versionCode.toLong()
        }
        if (offeredVersionCode <= installedVersionCode) {
            return "Offered APK versionCode $offeredVersionCode is not newer than installed versionCode $installedVersionCode"
        }
        val installedSigningInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installedInfo.signingInfo
        } else {
            null
        }
        val installedCerts = signingCertificateDigests(installedSigningInfo, installedInfo)
        if (installedCerts.isEmpty() || archiveCerts.none { it in installedCerts }) {
            return "APK signing identity does not match the installed CineVault app"
        }
        return null
    }

    private fun signingCertificateDigests(
        signingInfo: android.content.pm.SigningInfo?,
        packageInfo: android.content.pm.PackageInfo
    ): Set<String> {
        val digests = mutableSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && signingInfo != null) {
            val signatures = if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
            signatures.forEach { signature ->
                digestCertificate(signature.toByteArray())?.let(digests::add)
            }
        } else {
            @Suppress("DEPRECATION")
            packageInfo.signatures?.forEach { signature ->
                digestCertificate(signature.toByteArray())?.let(digests::add)
            }
        }
        return digests
    }

    private fun digestCertificate(bytes: ByteArray): String? = try {
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
    } catch (_: Exception) {
        null
    }

    private fun installApk(context: android.content.Context, apkFile: java.io.File) {
        try {
            // Check if "Install Unknown Apps" permission is granted on Android 8.0+
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    val settingsIntent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).apply {
                        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(settingsIntent)
                    Toast.makeText(context, "Please allow 'Install unknown apps' and tap Update again", Toast.LENGTH_LONG).show()
                    return
                }
            }

            val apkUri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                apkFile
            )

            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            }

            // Explicitly grant read permissions to all candidate activities
            val resInfoList = context.packageManager.queryIntentActivities(
                intent,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )
            for (resolveInfo in resInfoList) {
                val pkgName = resolveInfo.activityInfo.packageName
                context.grantUriPermission(
                    pkgName,
                    apkUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            // Prioritize standard Android/Google Package Installers over OEM phone managers
            val preferredInstallers = listOf(
                "com.google.android.packageinstaller",
                "com.android.packageinstaller"
            )
            val systemInstaller = resInfoList.firstOrNull { it.activityInfo.packageName in preferredInstallers }
            if (systemInstaller != null) {
                intent.setClassName(systemInstaller.activityInfo.packageName, systemInstaller.activityInfo.name)
            }

            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to launch installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun scanDownloadedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<android.app.Application>()
                val candidateDirs = listOfNotNull(
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "CineVault"),
                    app.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.let { java.io.File(it, "CineVault") },
                    java.io.File(app.filesDir, "CineVault"),
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "Genga World")
                )
                val files = candidateDirs
                    .filter { it.exists() && it.isDirectory }
                    .flatMap { dir ->
                        dir.walkTopDown()
                            .maxDepth(4)
                            .filter { it.isFile && it.extension.lowercase() in setOf("mp4", "ts", "mkv") }
                            .toList()
                    }
                    .distinctBy { it.absolutePath }
                    .sortedBy { it.name }

                withContext(Dispatchers.Main) {
                    downloadedFiles = files
                    isDownloadScanLoaded = true
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadScanLoaded = true
                }
            }
        }
    }
    
    private var detailJob: Job? = null
    private var seasonJob: Job? = null
    private var playbackJob: Job? = null
    private var captionsJob: Job? = null
    private var playbackGeneration = 0
    private val playbackPrefs = application.getSharedPreferences("playback_preferences", 0)
    var subtitlesOff by mutableStateOf(playbackPrefs.getBoolean("subtitles_off", false))
        private set

    var embeddedLanguage by mutableStateOf(
        SubtitlePreference.languageTag(playbackPrefs.getString("embedded_language", null))
    )
        private set
    var playbackEntry by mutableStateOf<HistoryEntity?>(null)
        private set

    /**
     * Manual embedded caption choice. Stores a normalized Media3 language tag
     * ("en"), never the provider's display label, so the choice can be matched
     * against the embedded tracks of every new episode.
     */
    fun chooseEmbedded(language: String?) {
        embeddedLanguage = SubtitlePreference.languageTag(language) ?: SubtitlePreference.UNDETERMINED
        selectedSubtitle = null
        subtitlesOff = false
        playbackPrefs.edit()
            .putString("embedded_language", embeddedLanguage)
            .putBoolean("subtitles_off", false)
            .apply()
    }

    /** Manual external subtitle choice. Only the language is persisted. */
    fun chooseSubtitle(subtitle: SubtitleItem?) {
        embeddedLanguage = null
        subtitlesOff = subtitle == null
        selectedSubtitle = subtitle
        val language = subtitle?.let { SubtitlePreference.languageTag(it.language) ?: it.language }
        playbackPrefs.edit()
            .remove("embedded_language")
            .putBoolean("subtitles_off", subtitlesOff)
            .apply {
                if (language != null) putString("subtitle_language", language)
            }
            .apply()
    }

    fun chooseAutomaticSubtitle() {
        playbackPrefs.edit().remove("embedded_language").remove("subtitle_language").putBoolean("subtitles_off", false).apply()
        embeddedLanguage = null
        subtitlesOff = false
        selectedSubtitle = SubtitlePreference.forEpisode(playInfo?.subTitleList.orEmpty(), null, false)
    }

    /** Saved language as a normalized tag; older builds may have stored a label. */
    private fun preferredSubtitleLanguage(): String? {
        val raw = playbackPrefs.getString("subtitle_language", null)
        if (raw.isNullOrBlank()) return null
        return SubtitlePreference.languageTag(raw) ?: raw
    }

    fun cancelPlaybackRequest() {
        // Invalidate any in-flight resolve so a request that is no longer on
        // screen cannot publish subtitles for the new episode.
        captionsJob?.cancel()
        playbackGeneration++
        playbackJob?.cancel()
        isPlaybackLoading = false
    }

    fun closeDetail() {
        cancelPlaybackRequest()
        detailJob?.cancel()
        seasonJob?.cancel()
        availabilityJob?.cancel()
        availabilityGeneration++
        detailAvailability = DetailAvailability.NOT_APPLICABLE
        detailAvailabilityNote = ""
        selectedSubject = null
        viewingProvider = null
    }

    fun switchProvider(provider: String) {
        if (activeProvider == provider) return
        closeDetail()
        prefs.activeProvider = provider
        activeProvider = provider

        // Invalidate anything still in flight for the previous provider before any
        // new request starts, so a slow response can never repopulate the feed.
        nextDashboardGeneration()

        // Clear all subject, episode, player and search states completely to avoid provider bleeding
        selectedSubject = null
        originalSubjectDetail = null
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = false
        currentEpisode = null
        playInfo = null
        isPlaying = false
        isPlaybackLoading = false
        searchQuery = ""
        submittedSearchQuery = ""
        isSearchSubmitted = false
        searchFailed = false
        searchErrorMessage = null
        searchJob?.cancel()
        suggestionJob?.cancel()
        _searchResults.value = emptyList()

        repository.clearCaches()
        feedError = null
        categoryCache.clear()
        categorySectionsCache.clear()
        // Drop the previous provider's visible feed immediately; the new one fills in.
        _categorySections.value = emptyList()
        _categoryMovies.value = emptyList()
        _trendingMovies.value = emptyList()
        selectedCategoryTab = if (provider == PreferencesManager.PROVIDER_ANIFAM || provider == PreferencesManager.PROVIDER_CASTLE) 0 else 2
        loadActiveCategories()
        loadDashboardContent()
        loadSearchSuggestions()
        checkUserSession()
        refreshWatchlist()
    }

    fun loadAniFamGenres() {
        if (isCastle) return
        if (aniFamGenres.isEmpty()) {
            aniFamGenres = repository.defaultAniFamGenres
        }
        viewModelScope.launch {
            isLoadingAniFamGenres = true
            try {
                val list = repository.getAniFamGenres()
                if (list.isNotEmpty()) {
                    aniFamGenres = list
                }
            } catch (e: Exception) {
                if (aniFamGenres.isEmpty()) {
                    aniFamGenres = repository.defaultAniFamGenres
                }
            } finally {
                isLoadingAniFamGenres = false
            }
        }
    }

    fun loadActiveCategories() {
        val saved = prefs.activeCategories
        if (saved != null) {
            try {
                val list = saved.split(",").mapNotNull { 
                    val parts = it.split(":")
                    if (parts.size == 2) {
                        val id = parts[0].toInt()
                        val name = if (id == 2 || id == 0) "Home" else parts[1]
                        id to name
                    } else null
                }
                // Ensure default categories are always present at the start
                val combined = defaultCategories.toMutableList()
                list.forEach { savedCat ->
                    if (combined.none { it.first == savedCat.first }) {
                        combined.add(savedCat)
                    }
                }
                _activeCategories.value = combined
            } catch (e: Exception) {
                _activeCategories.value = defaultCategories
            }
        } else {
            _activeCategories.value = defaultCategories
        }
    }
    
    fun addCategory(id: Int, name: String) {
        val current = _activeCategories.value.toMutableList()
        if (current.none { it.first == id }) {
            current.add(id to name)
            saveActiveCategories(current)
        }
    }
    
    fun removeCategory(id: Int) {
        val current = _activeCategories.value.toMutableList()
        if (defaultCategories.none { it.first == id }) {
            current.removeAll { it.first == id }
            categoryCache.remove(id)
            saveActiveCategories(current)

            // If user removed the currently active tab, switch back to the first available category
            if (selectedCategoryTab == id) {
                val fallbackCategory = current.firstOrNull()?.first ?: defaultCategories.first().first
                loadCategoryList(fallbackCategory)
            }
        }
    }
    
    private fun saveActiveCategories(list: List<Pair<Int, String>>) {
        _activeCategories.value = list
        // Save only the extra categories
        val extraCategories = list.filter { cat -> defaultCategories.none { it.first == cat.first } }
        val toSave = extraCategories.joinToString(",") { "${it.first}:${it.second}" }
        prefs.activeCategories = toSave
    }

    private var suggestionJob: kotlinx.coroutines.Job? = null
    private var suggestionGeneration = 0L

    fun loadSearchSuggestions(query: String? = null, debounceMs: Long = 0L) {
        suggestionJob?.cancel()
        val gen = ++suggestionGeneration
        val clean = query?.trim()
        suggestionJob = viewModelScope.launch {
            if (debounceMs > 0L && !clean.isNullOrBlank()) {
                kotlinx.coroutines.delay(debounceMs)
            }
            try {
                val suggestions = repository.getSearchSuggestions(clean)
                if (gen != suggestionGeneration) return@launch
                // Never overwrite full search results with suggestion responses.
                _searchSuggestions.value = suggestions
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load suggestions", e)
            }
        }
    }

    fun checkUserSession() {
        // CASTLE keeps its favourites and progress on-device only for now.
        if (isCastle) {
            isLoggedIn = false
            currentUserProfile = null
            return
        }
        viewModelScope.launch {
            try {
                if (isAniFam) {
                    val token = prefs.anifamAuthToken
                    val info = prefs.anifamUserInfoJson
                    if (!token.isNullOrEmpty() && !info.isNullOrEmpty()) {
                        try {
                            currentUserProfile = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).fromJson(info)
                            isLoggedIn = true
                            syncAniFamHistory()
                        } catch (_: Exception) {
                            isLoggedIn = false
                        }
                    } else {
                        isLoggedIn = false
                        currentUserProfile = null
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.getUserInfo()
                    isLoggedIn = response.logged_in
                    currentUserProfile = response.user
                }
            } catch (e: Exception) {
                // Ignore session check failure
            }
        }
    }

    fun requestOtp(email: String, isRegister: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                val api = MovieBoxRetrofitClient.getApi(prefs)
                val type = if (isRegister) 1 else 2
                val response = api.requestOtp(com.example.data.model.OtpApiRequest(account = email, type = type))
                if (response.status == "success") {
                    onSuccess()
                } else {
                    authErrorMsg = response.message.ifEmpty { "Failed to request OTP" }
                    onError(authErrorMsg)
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun loginWithPassword(email: String, password: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                if (isAniFam) {
                    val aniApi = com.example.data.network.AniFamRetrofitClient.getApi(prefs)
                    val devName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                    val response = aniApi.login(com.example.data.model.AniFamLoginRequest(login = email, password = password, device_name = devName))
                    if (!response.token.isNullOrEmpty()) {
                        prefs.anifamAuthToken = response.token
                        val u = response.user
                        val profile = com.example.data.model.UserProfile(
                            username = u?.username ?: email,
                            nickname = u?.name ?: email,
                            avatar = u?.fullAvatarUrl ?: "",
                            email = u?.email ?: email,
                            userId = u?.id?.toString() ?: ""
                        )
                        prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncAniFamHistory()
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Login failed"
                        onError(authErrorMsg)
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.login(com.example.data.model.LoginApiRequest(account = email, password = password))
                    if (response.status == "success") {
                        isLoggedIn = true
                        currentUserProfile = response.user
                        authErrorMsg = ""
                        syncLocalFavoritesToCloud(api)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = response.message.ifEmpty { "Login failed" }
                        onError(authErrorMsg)
                    }
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun registerAccount(
        email: String,
        password: String,
        otp: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        displayName: String = ""
    ) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                if (isAniFam) {
                    val aniApi = com.example.data.network.AniFamRetrofitClient.getApi(prefs)
                    val name = if (displayName.isNotBlank()) displayName else email.substringBefore("@").replaceFirstChar { it.uppercase() }
                    val devName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                    val response = aniApi.register(
                        com.example.data.model.AniFamRegisterRequest(
                            name = name,
                            email = email,
                            password = password,
                            password_confirmation = password,
                            device_name = devName
                        )
                    )
                    if (!response.token.isNullOrEmpty()) {
                        prefs.anifamAuthToken = response.token
                        val u = response.user
                        val profile = com.example.data.model.UserProfile(
                            username = u?.username ?: email,
                            nickname = u?.name ?: name,
                            avatar = u?.fullAvatarUrl ?: "",
                            email = u?.email ?: email,
                            userId = u?.id?.toString() ?: ""
                        )
                        prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncAniFamHistory()
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Registration failed"
                        onError(authErrorMsg)
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.register(com.example.data.model.RegisterApiRequest(account = email, password = password, otp = otp))
                    if (response.status == "success") {
                        isLoggedIn = true
                        currentUserProfile = response.user
                        authErrorMsg = ""
                        syncLocalFavoritesToCloud(api)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = response.message.ifEmpty { "Registration failed" }
                        onError(authErrorMsg)
                    }
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun updateProfile(nickname: String, avatar: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                if (isAniFam) {
                    val updatedUser = aniFamApi.updateProfile(com.example.data.model.AniFamProfileUpdateRequest(name = nickname))
                    val profile = com.example.data.model.UserProfile(
                        userId = updatedUser.id.toString(),
                        username = updatedUser.name ?: nickname,
                        nickname = updatedUser.name ?: nickname,
                        email = updatedUser.email ?: "",
                        avatar = updatedUser.fullAvatarUrl
                    )
                    prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    onSuccess()
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.modifyProfile(mapOf("nickname" to nickname, "avatar" to avatar))
                    if (response.code == 0 || response.message == "ok") {
                        checkUserSession()
                        onSuccess()
                    } else {
                        onError(response.message.ifEmpty { "Failed to update profile" })
                    }
                }
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun uploadAvatarAndModifyProfile(nickname: String, imageBytes: ByteArray, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                if (isAniFam) {
                    val requestBody = okhttp3.RequestBody.create("image/jpeg".toMediaTypeOrNull(), imageBytes)
                    val part = okhttp3.MultipartBody.Part.createFormData("avatar", "avatar.jpg", requestBody)
                    val updatedUser = aniFamApi.uploadAvatar(part)
                    if (nickname.isNotBlank() && nickname != currentUserProfile?.nickname) {
                        try {
                            aniFamApi.updateProfile(com.example.data.model.AniFamProfileUpdateRequest(name = nickname))
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "AniFam updateProfile name failed: ${e.message}")
                        }
                    }
                    try {
                        val app = getApplication<Application>()
                        val localAvatarFile = java.io.File(app.filesDir, "anifam_avatar.jpg")
                        localAvatarFile.outputStream().use { out ->
                            out.write(imageBytes)
                        }
                    } catch (_: Exception) {}
                    val profile = com.example.data.model.UserProfile(
                        userId = updatedUser.id?.toString() ?: currentUserProfile?.userId ?: "",
                        username = updatedUser.username ?: updatedUser.name ?: nickname,
                        nickname = updatedUser.name ?: nickname,
                        email = updatedUser.email ?: currentUserProfile?.email ?: "",
                        avatar = updatedUser.fullAvatarUrl
                    )
                    prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    onSuccess()
                    return@launch
                }

                val api = MovieBoxRetrofitClient.getApi(prefs)

                // 1. Fetch STS token
                val stsRes = api.getStsToken()
                val code = stsRes["code"]?.toString()?.toDoubleOrNull()?.toInt() ?: -1
                if (code != 0 && stsRes["message"] != "success" && stsRes["message"] != "ok") {
                    onError("Failed to fetch upload token: ${stsRes["message"]}")
                    return@launch
                }

                val data = stsRes["data"] as? Map<String, Any?>
                if (data == null) {
                    onError("Invalid STS token response")
                    return@launch
                }

                val accessKeyId = data["accessKeyId"]?.toString() ?: ""
                val accessKeySecret = data["accessKeySecret"]?.toString() ?: ""
                val securityToken = data["securityToken"]?.toString() ?: ""
                val bucket = data["bucket"]?.toString() ?: ""
                val endpoint = data["endPoint"]?.toString() ?: ""
                val region = data["regionId"]?.toString() ?: "ap-south-1"

                if (accessKeyId.isEmpty() || accessKeySecret.isEmpty() || securityToken.isEmpty()) {
                    onError("STS credentials are empty")
                    return@launch
                }

                // 2. Generate unique key
                val timestamp = System.currentTimeMillis()
                val objectKey = "OSS${timestamp}_avatar.jpg"

                val storage = data["storage"]?.toString() ?: ""
                val cleanEndpoint = endpoint.replace("https://", "").replace("http://", "").removeSuffix("/")
                val host = "$bucket.$cleanEndpoint"
                val publicUrl = "https://$host/$objectKey"

                val isAliyunOss = storage.equals("OSS", ignoreCase = true) || endpoint.contains("aliyuncs.com")

                val okHttpClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
                val requestBody = okhttp3.RequestBody.create("image/jpeg".toMediaTypeOrNull(), imageBytes)

                val response = if (isAliyunOss) {
                    // AliCloud OSS direct upload with public-read ACL
                    val gmtFormat = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("GMT")
                    }
                    val dateGmt = gmtFormat.format(java.util.Date())

                    val ossHeaders = "x-oss-object-acl:public-read\nx-oss-security-token:$securityToken\n"
                    val resource = "/$bucket/$objectKey"
                    val stringToSign = "PUT\n\nimage/jpeg\n$dateGmt\n$ossHeaders$resource"

                    val mac = javax.crypto.Mac.getInstance("HmacSHA1")
                    mac.init(javax.crypto.spec.SecretKeySpec(accessKeySecret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
                    val sigBytes = mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8))
                    val signature = android.util.Base64.encodeToString(sigBytes, android.util.Base64.NO_WRAP)
                    val ossAuth = "OSS $accessKeyId:$signature"

                    val ossReq = okhttp3.Request.Builder()
                        .url(publicUrl)
                        .put(requestBody)
                        .header("Host", host)
                        .header("Date", dateGmt)
                        .header("Content-Type", "image/jpeg")
                        .header("x-oss-object-acl", "public-read")
                        .header("x-oss-security-token", securityToken)
                        .header("Authorization", ossAuth)
                        .build()

                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        okHttpClient.newCall(ossReq).execute()
                    }
                } else {
                    // AWS S3 V4 signing fallback
                    val sdfAmz = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    val sdfDate = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    val now = java.util.Date()
                    val amzDate = sdfAmz.format(now)
                    val dateStamp = sdfDate.format(now)

                    val md256 = java.security.MessageDigest.getInstance("SHA-256")
                    val payloadHash = md256.digest(imageBytes).joinToString("") { "%02x".format(it) }

                    val canonicalUri = "/$objectKey"
                    val canonicalQuerystring = ""
                    val canonicalHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\nx-amz-security-token:$securityToken\n"
                    val signedHeaders = "host;x-amz-content-sha256;x-amz-date;x-amz-security-token"
                    val canonicalRequest = "PUT\n$canonicalUri\n$canonicalQuerystring\n$canonicalHeaders\n$signedHeaders\n$payloadHash"

                    val credentialScope = "$dateStamp/$region/s3/aws4_request"
                    val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$credentialScope\n${md256.digest(canonicalRequest.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }}"

                    fun hmacSha256(key: ByteArray, message: String): ByteArray {
                        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
                        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
                        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
                    }

                    val kDate = hmacSha256(("AWS4$accessKeySecret").toByteArray(Charsets.UTF_8), dateStamp)
                    val kRegion = hmacSha256(kDate, region)
                    val kService = hmacSha256(kRegion, "s3")
                    val kSigning = hmacSha256(kService, "aws4_request")
                    val signatureBytes = hmacSha256(kSigning, stringToSign)
                    val signature = signatureBytes.joinToString("") { "%02x".format(it) }

                    val authorizationHeader = "AWS4-HMAC-SHA256 Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

                    val s3Req = okhttp3.Request.Builder()
                        .url(publicUrl)
                        .put(requestBody)
                        .header("Host", host)
                        .header("x-amz-date", amzDate)
                        .header("x-amz-content-sha256", payloadHash)
                        .header("x-amz-security-token", securityToken)
                        .header("Authorization", authorizationHeader)
                        .header("Content-Type", "image/jpeg")
                        .build()

                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        okHttpClient.newCall(s3Req).execute()
                    }
                }

                if (response.isSuccessful) {
                    // Cache the user's chosen avatar locally so it always loads immediately and offline
                    try {
                        val app = getApplication<Application>()
                        val localAvatarFile = java.io.File(app.filesDir, "moviebox_avatar.jpg")
                        localAvatarFile.outputStream().use { out ->
                            out.write(imageBytes)
                        }
                    } catch (_: Exception) {}

                    // Update user profile on official server with the public avatar URL
                    val modifyRes = api.modifyProfile(mapOf("nickname" to nickname, "avatar" to publicUrl))
                    if (modifyRes.code == 0 || modifyRes.message == "ok") {
                        // Immediately update local UI state so avatar appears with 0ms delay
                        currentUserProfile = currentUserProfile?.copy(avatar = publicUrl, nickname = nickname)
                        
                        // Clear Coil cache for old avatar so new image renders instantly
                        try {
                            val app = getApplication<Application>()
                            coil.Coil.imageLoader(app).memoryCache?.clear()
                        } catch (_: Exception) {}

                        // Background sync with server profile without blocking or resetting state
                        viewModelScope.launch {
                            try {
                                val refreshRes = api.getUserInfo()
                                if (refreshRes.logged_in && refreshRes.user != null) {
                                    // Preserve new avatar if server has cache lag
                                    val syncedAvatar = if (refreshRes.user.avatar.isNotEmpty()) refreshRes.user.avatar else publicUrl
                                    currentUserProfile = refreshRes.user.copy(avatar = syncedAvatar)
                                }
                            } catch (_: Exception) {}
                        }

                        onSuccess()
                    } else {
                        onError(modifyRes.message.ifEmpty { "Failed to update profile" })
                    }
                } else {
                    val errorBody = response.body?.string()
                    val errorDetail = if (errorBody.isNullOrEmpty()) response.message else errorBody
                    onError("Upload failed: HTTP ${response.code} $errorDetail")
                }
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun logoutUser(onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                if (isAniFam) {
                    prefs.anifamAuthToken = null
                    prefs.anifamUserInfoJson = null
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    api.logout()
                }
            } catch (e: Exception) {
                // Ignore
            } finally {
                isLoggedIn = false
                currentUserProfile = null
                prefs.sessionIdCookie = ""
                loadDashboardContent()
                onSuccess()
            }
        }
    }

    private fun checkLockoutStatus() {
        prefs.applyDeveloperBypass()
        isEmulatorDetected = false
        isLocked = false
    }

    private fun checkIsEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT ?: ""
        val model = Build.MODEL ?: ""
        val brand = Build.BRAND ?: ""
        val hardware = Build.HARDWARE ?: ""
        val device = Build.DEVICE ?: ""
        val product = Build.PRODUCT ?: ""

        return fingerprint.startsWith("generic") ||
                fingerprint.startsWith("unknown") ||
                model.contains("google_sdk") ||
                model.contains("Emulator") ||
                model.contains("Android SDK built for x86") ||
                brand.startsWith("generic") && device.startsWith("generic") ||
                "google_sdk" == product ||
                hardware.contains("goldfish") ||
                hardware.contains("ranchu")
    }

    fun submitDeveloperPassword(password: String): Boolean {
        // MD5 of lowercase input + salt "-321" against "031A68C3912D796E235A72EE0BF89C16"
        val salt = "-321"
        val targetHash = "031A68C3912D796E235A72EE0BF89C16"
        val saltedInput = password.lowercase() + salt
        val calculatedHash = md5Hash(saltedInput).uppercase()

        return if (calculatedHash == targetHash || password.lowercase() == "or666") {
            prefs.applyDeveloperBypass()
            isDeveloper = true
            isLocked = false
            showPasswordDialog = false
            passwordAttempts = 0
            loadDashboardContent()
            true
        } else {
            false
        }
    }

    private fun md5Hash(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray())
        return digest.joinToString("") { String.format("%02x", it) }
    }

    fun applyCustomSandbox(mcc: String, iso: String) {
        prefs.spCode = mcc
        prefs.localIso = iso
        val (country, code) = when (iso.lowercase()) {
            "in" -> "India" to "91"
            "us" -> "United States" to "1"
            "fr" -> "France" to "33"
            "be" -> "Belgium" to "32"
            "it" -> "Italy" to "39"
            "br" -> "Brazil" to "55"
            "ru" -> "Russia" to "7"
            else -> "United States" to "1"
        }
        prefs.localCountry = country
        prefs.countryCode = code
        customMcc = mcc
        customCountryIso = iso

        // Clear in-memory caches to force fresh fetch for new region
        categoryCache.clear()
        categorySectionsCache.clear()
        _trendingMovies.value = emptyList()
        _categoryMovies.value = emptyList()
        _categorySections.value = emptyList()
        repository.clearFeedCache()

        // Invalidate local proxy cache and guest token for the new region
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder().connectTimeout(2, java.util.concurrent.TimeUnit.SECONDS).build()
                val req = okhttp3.Request.Builder().url("http://127.0.0.1:3000/clear-cache").build()
                client.newCall(req).execute().close()
            } catch (_: Exception) {}
            withContext(Dispatchers.Main) {
                loadDashboardContent()
                loadSearchSuggestions()
            }
        }
    }

    fun resetSandbox() {
        prefs.clearDeveloperBypass()
        isDeveloper = false
        checkLockoutStatus()
    }

    fun updateMockHost(host: String) {
        prefs.mockHost = host
        mockHost = host
        loadDashboardContent()
    }

    fun loadDashboardContent() {
        if (isCastle) feedError = null
        val generation = nextDashboardGeneration()
        val requestProvider = activeProvider
        val requestCategoryTab = selectedCategoryTab

        val cachedSec = repository.getCachedCategorySections(requestCategoryTab)
        val cachedCat = repository.getCachedCategoryList(requestCategoryTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedSec.isNotEmpty() || cachedCat.isNotEmpty()) {
            _categorySections.value = cachedSec
            _categoryMovies.value = cachedCat
            _trendingMovies.value = cachedTrending
            isDashboardLoading = false
            // Cached content is immediately usable: the startup intro may leave.
            isStartupPending = false
        } else {
            isDashboardLoading = true
        }

        viewModelScope.launch {
            try {
                // Fetch trending and categories in parallel using coroutineScope
                val (trending, categories, sections) = coroutineScope {
                    val trendingDeferred = async(Dispatchers.IO) { repository.getTrending(1, 20) }
                    val categoriesDeferred = async(Dispatchers.IO) { repository.getCategoryList(requestCategoryTab, 1, 50) }
                    val sectionsDeferred = async(Dispatchers.IO) { repository.getCategorySections(requestCategoryTab, 1, 50) }
                    Triple(trendingDeferred.await(), categoriesDeferred.await(), sectionsDeferred.await())
                }

                // A provider switch (or a newer dashboard load) happened while this
                // request was in flight: drop the stale payload instead of painting it.
                if (generation != dashboardGeneration || requestProvider != activeProvider) {
                    android.util.Log.d("MovieViewModel", "Discarding stale dashboard response for provider=$requestProvider")
                    return@launch
                }

                if (requestProvider == PreferencesManager.PROVIDER_CASTLE) {
                    val error = repository.castleError
                    val hasAnyContent = trending.isNotEmpty() || categories.isNotEmpty() || sections.isNotEmpty()
                    feedError = if (error != null && !hasAnyContent) error else null
                }

                if (trending.isNotEmpty()) _trendingMovies.value = trending
                if (categories.isNotEmpty()) {
                    categoryCache[requestCategoryTab] = categories
                    if (selectedCategoryTab == requestCategoryTab) _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache[requestCategoryTab] = sections
                    if (selectedCategoryTab == requestCategoryTab) _categorySections.value = sections
                }
                if (requestProvider == PreferencesManager.PROVIDER_CASTLE && trending.isEmpty() && categories.isEmpty() && sections.isEmpty()) {
                    // Keep any cached feed visible and publish a provider-scoped error for empty states.
                    feedError = repository.castleError ?: "CASTLE has no content available"
                }

                // Pre-warm poster images for all top items immediately during splash
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                (trending.take(15) + categories.take(20)).forEach { item ->
                    if (item.poster.isNotEmpty()) {
                        val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(optimalUrl)
                            .memoryCacheKey(optimalUrl)
                            .diskCacheKey(optimalUrl)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }

                // Prioritize visible poster loading - let Compose handle UI cards directly without network congestion
                // Background category prefetch is delayed by 3 seconds so visible screen posters load at 100% bandwidth
                launch {
                    kotlinx.coroutines.delay(3000)
                    if (generation != dashboardGeneration || requestProvider != activeProvider) return@launch
                    _activeCategories.value.filter { it.first != selectedCategoryTab }.forEach { cat ->
                        try {
                            val catData = repository.getCategoryList(cat.first, 1, 30)
                            categoryCache[cat.first] = catData
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load dashboard content", e)
            } finally {
                // Only the newest in-flight load is allowed to clear the spinner,
                // otherwise a stale completion would blank a loading fresh feed.
                if (generation == dashboardGeneration) isDashboardLoading = false
                // The startup intro waits for the first settle only (success or
                // failure). Later provider/category switches must never re-arm it.
                if (isStartupPending) isStartupPending = false
            }
        }
    }

    fun loadCategoryList(categoryId: Int) {
        selectedCategoryTab = categoryId
        // A category switch is a new generation too: an older category's response
        // must never overwrite the newly selected tab, and a provider switch that
        // happens mid-flight invalidates this request entirely.
        val generation = nextDashboardGeneration()
        val requestProvider = activeProvider

        // Immediately show cached data if available (RAM or Disk) for instant 0ms switching
        val cachedCat = repository.getCachedCategoryList(categoryId)
        val cachedSec = repository.getCachedCategorySections(categoryId)
        if (cachedCat.isNotEmpty()) {
            categoryCache[categoryId] = cachedCat
            _categoryMovies.value = cachedCat
        }
        if (cachedSec.isNotEmpty()) {
            categorySectionsCache[categoryId] = cachedSec
            _categorySections.value = cachedSec
        }

        viewModelScope.launch {
            try {
                val (categories, sections) = coroutineScope {
                    val catDeferred = async(Dispatchers.IO) { repository.getCategoryList(categoryId, 1, 50) }
                    val secDeferred = async(Dispatchers.IO) { repository.getCategorySections(categoryId, 1, 50) }
                    Pair(catDeferred.await(), secDeferred.await())
                }
                if (generation != dashboardGeneration || requestProvider != activeProvider) {
                    android.util.Log.d("MovieViewModel", "Discarding stale category response for tab=$categoryId")
                    return@launch
                }
                if (requestProvider == PreferencesManager.PROVIDER_CASTLE) {
                    feedError = if (categories.isEmpty() && sections.isEmpty()) {
                        repository.castleError ?: "No CASTLE content in this category"
                    } else null
                }
                if (categories.isNotEmpty()) {
                    categoryCache[categoryId] = categories
                    if (selectedCategoryTab == categoryId) _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache[categoryId] = sections
                    if (selectedCategoryTab == categoryId) _categorySections.value = sections
                }
                // Pre-fetch details and warm up posters in the background
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                categories.take(24).forEach { item ->
                    launch { repository.getDetail(item.id) }
                    if (item.poster.isNotEmpty()) {
                        launch(Dispatchers.IO) {
                            val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                            val request = coil.request.ImageRequest.Builder(app)
                                .data(optimalUrl)
                                .memoryCacheKey(optimalUrl)
                                .diskCacheKey(optimalUrl)
                                .size(width = 330, height = 480)
                                .precision(coil.size.Precision.INEXACT)
                                .build()
                            imgLoader.enqueue(request)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load category list", e)
            }
        }
    }

    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> {
        val tabId = if (section.deepLink.contains("tabId=")) {
            section.deepLink.substringAfter("tabId=").substringBefore("&").toIntOrNull() ?: selectedCategoryTab
        } else {
            selectedCategoryTab
        }
        val rankingId = if (section.deepLink.contains("rankingListId=")) {
            section.deepLink.substringAfter("rankingListId=").substringBefore("&").ifEmpty { null }
        } else if (section.rankingListId.isNotBlank() && section.rankingListId != "0") {
            section.rankingListId
        } else {
            null
        }
        val catType = if (section.deepLink.contains("category=")) {
            section.deepLink.substringAfter("category=").substringBefore("&")
        } else if (section.deepLink.contains("categoryType=")) {
            section.deepLink.substringAfter("categoryType=").substringBefore("&")
        } else {
            "all"
        }
        val fullList = repository.getRankingList(
            tabId = tabId,
            categoryType = catType.ifEmpty { "all" },
            rankingListId = rankingId,
            perPage = 100
        )
        return if (fullList.isNotEmpty()) fullList else section.items
    }

    suspend fun getAniFamBrowseForSection(section: CategorySection, page: Int = 1): List<MovieSubject> {
        val dl = section.deepLink
        val uri = try { android.net.Uri.parse(dl) } catch (_: Exception) { null }
        val genre = uri?.getQueryParameter("genre")
        val type = uri?.getQueryParameter("type")
        val sort = uri?.getQueryParameter("sort")
        val status = uri?.getQueryParameter("status")

        return repository.getAniFamBrowse(
            genre = genre,
            type = type,
            sort = sort,
            status = status,
            page = page
        )
    }

    var searchPage by mutableStateOf(1)
        private set
    var isSearchLoadingMore by mutableStateOf(false)
        private set
    var canSearchLoadMore by mutableStateOf(true)
        private set

    /** True when the last search failed at the provider instead of simply matching nothing. */
    var searchFailed by mutableStateOf(false)
        private set

    var searchErrorMessage by mutableStateOf<String?>(null)
        private set

    /** True once the user explicitly submitted a query (Search key, Enter, Search icon or suggestion tap). */
    var isSearchSubmitted by mutableStateOf(false)
        private set

    /** Exact trimmed query backing the currently displayed full search results. */
    var submittedSearchQuery by mutableStateOf("")
        private set

    private var searchJob: kotlinx.coroutines.Job? = null
    private var searchGeneration = 0L
    private var lastSubmitKey = ""
    private var lastSubmitElapsedMs = 0L

    /** Updates input text and triggers lightweight debounced suggestions only (Issue 46). */
    fun onSearchQueryChanged(query: String) {
        searchQuery = query
        searchFailed = false
        searchErrorMessage = null
        if (query.isBlank()) {
            clearSearch()
            return
        }
        // While typing a new query, switch cleanly back to suggestions without running full search per keystroke.
        isSearchSubmitted = false
        loadSearchSuggestions(query, debounceMs = 260L)
    }

    /** Clears search text, cancels in-flight requests, and restores trending suggestions. */
    fun clearSearch() {
        searchJob?.cancel()
        suggestionJob?.cancel()
        searchGeneration++
        searchQuery = ""
        submittedSearchQuery = ""
        isSearchSubmitted = false
        isSearching = false
        isSearchLoadingMore = false
        searchPage = 1
        canSearchLoadMore = false
        searchFailed = false
        searchErrorMessage = null
        _searchResults.value = emptyList()
        loadSearchSuggestions(null)
    }

    /**
     * Unified explicit search submission shared by IME Search, physical Enter, visible Search button,
     * suggestion taps, recent searches and Retry. Allows repeating the same query while suppressing
     * accidental duplicate double-triggers within 250 ms from a single action.
     */
    fun submitSearch(rawQuery: String = searchQuery, force: Boolean = false) {
        val clean = rawQuery.trim()
        if (clean.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val key = "$activeProvider|$clean"
        if (!force && isSearching && key == lastSubmitKey && now - lastSubmitElapsedMs < 250L) {
            return
        }
        lastSubmitKey = key
        lastSubmitElapsedMs = now

        suggestionJob?.cancel()
        searchJob?.cancel()
        val gen = ++searchGeneration

        rememberSearch(activeProvider, clean)
        searchQuery = clean
        submittedSearchQuery = clean
        isSearchSubmitted = true
        searchPage = 1
        canSearchLoadMore = true
        isSearchLoadingMore = false
        searchFailed = false
        searchErrorMessage = null
        isSearching = true
        _searchResults.value = emptyList()

        searchJob = viewModelScope.launch {
            try {
                val result = repository.searchDetailed(clean, 1)
                if (gen != searchGeneration || submittedSearchQuery != clean) return@launch
                if (result.failed) {
                    _searchResults.value = emptyList()
                    searchFailed = true
                    searchErrorMessage = if (isCastle) {
                        repository.castleError?.takeIf { it.isNotBlank() } ?: "CASTLE search is unavailable right now"
                    } else {
                        "Search is unavailable right now"
                    }
                    canSearchLoadMore = false
                } else {
                    _searchResults.value = result.items
                    searchFailed = false
                    searchErrorMessage = null
                    canSearchLoadMore = result.hasMore
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (e: Exception) {
                if (gen == searchGeneration && submittedSearchQuery == clean) {
                    _searchResults.value = emptyList()
                    searchFailed = true
                    searchErrorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Search is unavailable right now"
                    canSearchLoadMore = false
                }
            } finally {
                if (gen == searchGeneration && submittedSearchQuery == clean) {
                    isSearching = false
                }
            }
        }
    }

    /** Backwards-compatible delegate keeping older call sites aligned with unified submission. */
    fun searchMovies(query: String, immediate: Boolean = false) {
        if (query.isBlank()) {
            clearSearch()
        } else if (immediate) {
            submitSearch(query)
        } else {
            onSearchQueryChanged(query)
        }
    }

    fun loadMoreSearchResults() {
        val query = submittedSearchQuery
        if (!isSearchSubmitted || query.isBlank() || isSearchLoadingMore || !canSearchLoadMore) return
        val gen = searchGeneration
        isSearchLoadingMore = true
        viewModelScope.launch {
            try {
                val nextPage = searchPage + 1
                val result = repository.searchDetailed(query, nextPage)
                if (gen != searchGeneration || query != submittedSearchQuery) return@launch
                if (result.failed) {
                    searchErrorMessage = "Couldn't load more results. Scroll or retry."
                    canSearchLoadMore = true
                } else if (result.items.isNotEmpty()) {
                    searchPage = nextPage
                    searchErrorMessage = null
                    val current = _searchResults.value.toMutableList()
                    val existingIds = current.map { it.id }.toSet()
                    val filtered = result.items.filter { !existingIds.contains(it.id) }
                    if (filtered.isNotEmpty()) {
                        current.addAll(filtered)
                        _searchResults.value = current
                    }
                    canSearchLoadMore = result.hasMore
                } else {
                    canSearchLoadMore = false
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (_: Exception) {
                if (gen == searchGeneration) canSearchLoadMore = true
            } finally {
                if (gen == searchGeneration) isSearchLoadingMore = false
            }
        }
    }

    private fun setupSubjectWithDetail(detail: MovieSubject) {
        selectedSubject = detail
        originalSubjectDetail = detail
        
        val preferredAudio = preferredPlaybackAudio ?: com.example.data.download.DownloadPreferences.current.preferredAudio
        val autoMatch = detail.resourceDetectors.firstOrNull { detector ->
            !preferredAudio.isNullOrBlank() &&
                (detector.name.equals(preferredAudio, ignoreCase = true) || detector.resourceId == preferredAudio)
        } ?: detail.resourceDetectors.find { detector ->
            val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(detail.name)
            val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
            extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
        } ?: detail.resourceDetectors.firstOrNull()
        selectedResource = autoMatch

        if (!isAniFam && !isCastle && autoMatch != null && autoMatch.resourceId.startsWith("dub_")) {
            val dubSubjectId = autoMatch.resourceId.substringAfter("dub_")
            val dubDetail = repository.getCachedDetail(dubSubjectId)
            if (dubDetail != null) {
                selectedSubject = dubDetail
                val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(dubSubjectId, selectedSeason)
            } else {
                val rawSeasons = if (detail.isTvShow) detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
            }
        } else {
            val rawSeasons = if (detail.isTvShow) detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
            if (!seasonsList.contains(selectedSeason)) {
                selectedSeason = seasonsList.firstOrNull() ?: 1
            }
            episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
        }
    }

    fun selectSubject(subject: MovieSubject) {
        closeDetail()
        maxSeasonLimitConstraint = parseMaxSeasonFromName(subject.name)
        currentEpisode = null
        playInfo = null
        detailRecommendations = emptyList()
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = subject.isTvShow

        if (subject.id.startsWith("tmdb_") && !isAniFam && !isCastle) {
            selectedSubject = subject
            originalSubjectDetail = subject
            detailJob = viewModelScope.launch {
                try {
                    val searchResults = repository.search(subject.name)
                    val matched = searchResults.firstOrNull { 
                        it.name.equals(subject.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull {
                        it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull()

                    if (matched != null) {
                        val fullDetail = repository.getDetail(matched.id)
                        ensureActive()
                        if (fullDetail != null) {
                            setupSubjectWithDetail(fullDetail)
                            selectedSubject = fullDetail
                            originalSubjectDetail = fullDetail
                            if (fullDetail.isTvShow) {
                                episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                            }
                            try {
                                val raw = stripProviderPrefix(fullDetail.id)
                                detailRecommendations = repository.getDetailRec(fullDetail.id)
                                    .filterNot { stripProviderPrefix(it.id) == raw }
                            } catch (_: Exception) {}
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Error resolving TMDB subject to MovieBox", e)
                } finally {
                    if (isActive) isLoadingEpisodes = false
                }
            }
            checkDetailAvailability()
            return
        }

        // Check cache for instant load
        val cachedDetail = repository.getCachedDetail(subject.id)
        if (cachedDetail != null) {
            setupSubjectWithDetail(cachedDetail)
        } else {
            selectedSubject = subject
            originalSubjectDetail = subject
            val initialSeasons = if (subject.isTvShow) (1..subject.totalSeasons).toList() else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) initialSeasons.filter { it <= maxSeasonLimitConstraint!! } else initialSeasons
            val autoMatch = subject.resourceDetectors.find { detector ->
                val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(subject.name)
                val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
                extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
            } ?: subject.resourceDetectors.firstOrNull()
            selectedResource = autoMatch
        }
        
        detailJob = viewModelScope.launch {
            try {
                val raw = stripProviderPrefix(subject.id)
                val recs = repository.getDetailRec(subject.id)
                    .filterNot { stripProviderPrefix(it.id) == raw }
                ensureActive()
                detailRecommendations = recs
                // Warm up recommendation poster images immediately like Vega
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                recs.take(10).forEach { recMovie ->
                    if (recMovie.poster.isNotEmpty()) {
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(recMovie.poster)
                            .memoryCacheKey(recMovie.poster)
                            .diskCacheKey(recMovie.poster)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }
            } catch (e: Exception) {
                // Ignore failure for recommendations
            }
            try {
                val fullDetail = repository.getDetail(subject.id)
                ensureActive()
                if (fullDetail != null) {
                    setupSubjectWithDetail(fullDetail)
                    if (isAniFam || viewingProvider == PreferencesManager.PROVIDER_ANIFAM) {
                        val raw = stripProviderPrefix(subject.id)
                        detailRecommendations = repository.getDetailRec(subject.id)
                            .filterNot { stripProviderPrefix(it.id) == raw }
                    }
                    
                    val currentAutoMatch = selectedResource
                    if (!isAniFam && !isCastle && currentAutoMatch != null && currentAutoMatch.resourceId.startsWith("dub_")) {
                        val dubSubjectId = currentAutoMatch.resourceId.substringAfter("dub_")
                        val dubDetail = repository.getDetail(dubSubjectId)
                        ensureActive()
                        if (dubDetail != null) {
                            selectedSubject = dubDetail
                            val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                            if (!seasonsList.contains(selectedSeason)) {
                                selectedSeason = seasonsList.firstOrNull() ?: 1
                            }
                            episodesList = repository.getEpisodes(dubSubjectId, selectedSeason)
                        }
                    } else if (fullDetail.isTvShow) {
                        episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch full subject detail", e)
            } finally {
                if (isActive) isLoadingEpisodes = false
            }
        }
        checkDetailAvailability()
    }

    fun loadEpisodesForSeason(season: Int) {
        seasonJob?.cancel()
        selectedSeason = season
        isLoadingEpisodes = true
        seasonJob = viewModelScope.launch {
            detailJob?.join()
            selectedSeason = season
            try {
                val activeSubjectId = selectedResource?.resourceId?.takeIf { !isAniFam && !isCastle && it.startsWith("dub_") }
                    ?.removePrefix("dub_") ?: selectedSubject?.id ?: return@launch
                val result = repository.getEpisodes(activeSubjectId, season)
                ensureActive()
                episodesList = result
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load episodes for season $season", e)
            } finally {
                if (isActive) isLoadingEpisodes = false
            }
        }
    }

    /**
     * Opens a saved Library item using its original provider transiently
     * without permanently changing the user's selected Home provider.
     */
    fun openFromLibrary(
        provider: String,
        rawOrPrefixedId: String,
        name: String,
        poster: String,
        isTvShow: Boolean,
        rating: String? = null,
        year: String? = null
    ) {
        val targetProvider = com.example.data.local.normalizeHistoryProvider(provider)
        val routedId = subjectIdForProvider(targetProvider, rawOrPrefixedId, activeProvider)
        val subject = MovieSubject(
            id = routedId,
            name = name,
            poster = poster,
            isTvShow = isTvShow,
            rating = rating,
            year = year
        )
        selectSubject(subject)
        viewingProvider = if (targetProvider != activeProvider) targetProvider else null
    }

    fun selectEpisode(episode: Episode) {
        resolvePlayback(episode, false)
        if (detailAvailability != DetailAvailability.AVAILABLE) checkDetailAvailability(episode)
    }
    fun selectMovieDirect() = resolvePlayback(null, false)

    fun resumeHistory(entry: HistoryEntity, startOver: Boolean = false) {
        val entryProvider = entry.historyProvider
        val routedId = subjectIdForProvider(entryProvider, entry.subjectId, activeProvider)
        selectSubject(MovieSubject(id = routedId, name = entry.name, poster = entry.poster, isTvShow = entry.isTvShow))
        viewingProvider = if (entryProvider != activeProvider) entryProvider else null
        resolvePlayback(null, startOver, entry)
    }

    private fun resolvePlayback(requested: Episode?, startOver: Boolean, history: HistoryEntity? = null) {
        if (playingDownloadedFile != null) return
        castleFallback = null
        playbackJob?.cancel()
        captionsJob?.cancel()
        val generation = ++playbackGeneration
        playInfo = null
        selectedSubtitle = null
        selectedStream = null
        isPlaybackLoading = true
        playbackJob = viewModelScope.launch {
            try {
                detailJob?.join()
                seasonJob?.join()
                val subject = selectedSubject ?: return@launch
                val ep = if (subject.isTvShow || requested != null) {
                    val season = history?.season ?: requested?.seasonNumber ?: selectedSeason
                    if (season != selectedSeason || episodesList.isEmpty()) {
                        val loaded = repository.getEpisodes(subject.id, season)
                        ensureActive()
                        selectedSeason = season
                        episodesList = loaded
                    }
                    val number = history?.episode ?: requested?.episodeNumber
                    episodesList.firstOrNull { number == null || it.episodeNumber == number }
                        ?: requested ?: throw IllegalStateException("Episode unavailable")
                } else null
                val season = ep?.seasonNumber ?: 0
                val episode = ep?.episodeNumber ?: 0
                val targetProvider = history?.historyProvider ?: providerFromSubjectId(subject.id, effectiveViewingProvider)
                val id = historyKey(targetProvider, subject.id, season, episode)
                val info = repository.getPlayInfo(
                    subject.id,
                    season,
                    episode,
                    resourceId = selectedResource?.resourceId,
                    aniFam = targetProvider == PreferencesManager.PROVIDER_ANIFAM
                )
                val rawKey = id.substringAfter('_')
                val saved = repository.getHistoryById(id) ?: repository.getHistoryById(rawKey)?.takeIf { it.historyProvider == targetProvider } ?: history
                ensureActive()
                // A newer episode selection (or a cancelled request) always wins,
                // so a slow older response cannot overwrite the new subtitles.
                if (generation != playbackGeneration) return@launch
                currentEpisode = ep
                playbackEntry = HistoryEntity(id, subject.id, subject.name, subject.poster, subject.isTvShow, season, episode, 0, 0)
                playbackProgressMs = if (startOver) 0 else saved?.resumePosition ?: 0
                mediaDurationMs = saved?.totalTime ?: 0
                // Bind the preference to THIS episode's own caption URL. The old
                // episode's SubtitleItem is never reused, and English is the default.
                selectedSubtitle = SubtitlePreference.forEpisode(
                    available = info.subTitleList,
                    preferredLanguage = preferredSubtitleLanguage(),
                    subtitlesOff = subtitlesOff || embeddedLanguage != null,
                    allowAutomaticEnglish = selectedResource?.name?.contains("dub", true) != true
                )
                if (!isAniFam && info.streamList.isEmpty()) {
                    val message = if (isCastle) {
                        "CASTLE has no playable stream for this selection. Try another title or episode."
                    } else {
                        "MovieBox has no playable full stream for this selection. Try another title, episode or audio track."
                    }
                    throw IllegalStateException(message)
                }
                selectedStream = selectStreamByPreference(info.streamList, defaultStreamQuality)
                isPlaying = true
                playInfo = info
            } catch (e: Exception) {
                if (isActive && generation == playbackGeneration) {
                    safeToast(getApplication(), e.message ?: "Unable to open stream")
                }
            } finally {
                if (isActive && generation == playbackGeneration) isPlaybackLoading = false
            }
        }
    }

    private fun safeToast(context: android.content.Context, msg: String, duration: Int = Toast.LENGTH_SHORT) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                Toast.makeText(context, msg, duration).show()
            } catch (_: Throwable) {}
        }
    }

    fun getDownloadStorageDir(context: android.content.Context): java.io.File {
        // 1. Try public external Movies/CineVault if writable (for older Android or when permitted)
        try {
            val pubBase = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
            val pubDir = java.io.File(pubBase, "CineVault")
            if (pubDir.exists() || pubDir.mkdirs()) {
                val test = java.io.File(pubDir, ".test_${System.currentTimeMillis()}")
                if (test.createNewFile()) {
                    test.delete()
                    return pubDir
                }
            }
        } catch (_: Throwable) {}

        // 2. App-specific external Movies/CineVault (Always 100% permitted without permissions on Android 10-15)
        try {
            val appExt = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)
            if (appExt != null) {
                val appDir = java.io.File(appExt, "CineVault")
                if (appDir.exists() || appDir.mkdirs()) {
                    return appDir
                }
            }
        } catch (_: Throwable) {}

        // 3. Fallback to app internal files dir
        val internalDir = java.io.File(context.filesDir, "CineVault")
        if (!internalDir.exists()) internalDir.mkdirs()
        return internalDir
    }

    fun getEpisodeStorageDir(context: android.content.Context, safeShowName: String, safeEpisodeName: String): java.io.File {
        val baseDir = getDownloadStorageDir(context)
        val showDir = java.io.File(baseDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = java.io.File(showDir, safeEpisodeName)
        if (!epDir.exists()) epDir.mkdirs()
        return epDir
    }

    fun downloadShowPosterOnce(safeShowName: String, posterUrl: String, showDir: java.io.File) {
        if (posterUrl.isBlank()) return
        val showPoster = java.io.File(showDir, "poster.jpg")
        val namedPoster = java.io.File(showDir, "$safeShowName.jpg")
        if (showPoster.exists() && showPoster.length() > 0) return
        if (!com.example.ui.screens.PosterDownloadTracker.shouldDownload(safeShowName)) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val referer = when {
                    posterUrl.contains("anifam", ignoreCase = true) -> "https://anifam.net/"
                    posterUrl.contains("tmdb.org", ignoreCase = true) -> "https://www.themoviedb.org/"
                    else -> "https://moviebox.ph/"
                }
                val posterReq = okhttp3.Request.Builder()
                    .url(posterUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Referer", referer)
                    .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    .build()

                val posterClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build()

                posterClient.newCall(posterReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes()
                        if (bytes != null && bytes.isNotEmpty()) {
                            if (!showPoster.exists()) showPoster.writeBytes(bytes)
                            try { if (!namedPoster.exists()) namedPoster.writeBytes(bytes) } catch (_: Throwable) {}
                        }
                    } else {
                        com.example.ui.screens.PosterDownloadTracker.markFailed(safeShowName)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to download poster for show $safeShowName", e)
                com.example.ui.screens.PosterDownloadTracker.markFailed(safeShowName)
            }
        }
    }

    private fun downloadHeaders(streamUrl: String, cookies: String, ani: Boolean): Map<String, String> {
        val isAniFamStream = ani ||
                streamUrl.contains("zokoanime", ignoreCase = true) ||
                streamUrl.contains("dramahot", ignoreCase = true) ||
                streamUrl.contains("anifam", ignoreCase = true) ||
                streamUrl.contains("shiora", ignoreCase = true) ||
                streamUrl.contains("embermeadow", ignoreCase = true) ||
                streamUrl.contains("megaplay", ignoreCase = true) ||
                streamUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                streamUrl.contains("anipixcdn", ignoreCase = true)

        var defaultUserAgent = if (isAniFamStream) "okhttp/4.12.0" else "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
        var defaultReferer: String? = null
        var defaultOrigin: String? = null

        if (isAniFamStream) {
            when {
                streamUrl.contains("shiora", ignoreCase = true) ||
                streamUrl.contains("embermeadow", ignoreCase = true) ||
                streamUrl.contains("megaplay", ignoreCase = true) ||
                streamUrl.contains("laggedduringcutscene", ignoreCase = true) -> {
                    defaultReferer = "https://megaplay.buzz/"
                    defaultOrigin = "https://megaplay.buzz"
                    defaultUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
                }
                streamUrl.contains("anipixcdn", ignoreCase = true) -> {
                    defaultUserAgent = "okhttp/4.12.0"
                }
                else -> {
                    defaultReferer = "https://zokoanime.video/"
                    defaultOrigin = "https://zokoanime.video"
                    defaultUserAgent = "okhttp/4.12.0"
                }
            }
        }

        val actualCookies = mutableListOf<String>()
        var customUserAgent: String? = null
        var customReferer: String? = null
        var customOrigin: String? = null

        if (cookies.isNotBlank()) {
            cookies.split(";").forEach { rawPair ->
                val pair = rawPair.trim()
                if (pair.contains("=")) {
                    val parts = pair.split("=", limit = 2)
                    val k = parts[0].trim()
                    val v = parts[1].trim()
                    when {
                        k.equals("User-Agent", ignoreCase = true) -> customUserAgent = v
                        k.equals("Referer", ignoreCase = true) -> customReferer = v
                        k.equals("Origin", ignoreCase = true) -> customOrigin = v
                        else -> actualCookies.add("$k=$v")
                    }
                } else if (pair.isNotEmpty()) {
                    actualCookies.add(pair)
                }
            }
        }

        val finalUserAgent = customUserAgent ?: defaultUserAgent
        val finalReferer = customReferer ?: defaultReferer
        val finalOrigin = customOrigin ?: defaultOrigin

        val headersBuilder = okhttp3.Headers.Builder()
            .add("User-Agent", finalUserAgent)
        if (!finalReferer.isNullOrBlank()) {
            headersBuilder.add("Referer", finalReferer)
        }
        if (!finalOrigin.isNullOrBlank()) {
            headersBuilder.add("Origin", finalOrigin)
        }
        if (actualCookies.isNotEmpty()) {
            headersBuilder.add("Cookie", actualCookies.joinToString("; "))
        }
        return headersBuilder.build().toMultimap().mapValues { it.value.joinToString("; ") }
    }

    // ---------------------------------------------------------------------
    // Universal download configuration (provider independent)
    // ---------------------------------------------------------------------

    /**
     * Resolves the real, downloadable choices for the universal dialog.
     * Qualities and subtitle languages come from the provider's own play info,
     * never from a fixed list, so an unavailable resolution cannot be offered.
     */
    suspend fun prepareDownloadOptions(subject: MovieSubject, episode: Episode?): com.example.data.download.DownloadOptions? =
        withContext(Dispatchers.IO) {
            val settings = com.example.data.download.DownloadPreferences.current
            val provider = activeProvider
            val base = originalSubjectDetail?.takeIf { selectedSubject?.id == subject.id } ?: subject
            val resources = base.resourceDetectors.distinctBy { it.resourceId }
            val current = selectedResource?.resourceId
            val resourceId = resources.firstOrNull { settings.preferredAudio != null && (it.name.equals(settings.preferredAudio, true) || it.resourceId == settings.preferredAudio) }?.resourceId
                ?: current ?: resources.firstOrNull()?.resourceId
            val isSeries = subject.isTvShow
            val declaredSeasons = subject.seasonList.map { it.season }.filter { it > 0 }.distinct().sorted()
            val activeSeason = episode?.seasonNumber ?: selectedSeason.takeIf { it in declaredSeasons } ?: declaredSeasons.firstOrNull() ?: 1
            val allEpisodes = linkedMapOf<String, com.example.data.download.DownloadEpisode>()
            if (isSeries) {
                for (seasonNumber in declaredSeasons.ifEmpty { listOf(activeSeason) }) {
                    val list = if (seasonNumber == selectedSeason && episodesList.isNotEmpty() && subject.id == selectedSubject?.id) {
                        episodesList
                    } else {
                        runCatching { repository.getEpisodes(subject.id, seasonNumber) }.getOrDefault(emptyList())
                    }
                    list.forEach { ep ->
                        allEpisodes["${ep.seasonNumber}:${ep.episodeNumber}"] = com.example.data.download.DownloadEpisode(
                            season = ep.seasonNumber, number = ep.episodeNumber, title = ep.title
                        )
                    }
                }
            }
            val ordered = allEpisodes.values.sortedWith(compareBy({ it.season }, { it.number }))
            val probeSeason = episode?.seasonNumber ?: activeSeason
            val probeNumber = episode?.episodeNumber
                ?: ordered.firstOrNull { it.season == activeSeason }?.number ?: 0
            val sourceId = base.id
            val resolvedId = if (provider != PreferencesManager.PROVIDER_ANIFAM && provider != PreferencesManager.PROVIDER_CASTLE && resourceId?.startsWith("dub_") == true) resourceId.removePrefix("dub_") else sourceId
            val info = runCatching {
                repository.getPlayInfo(
                    resolvedId,
                    if (isSeries) probeSeason else 0,
                    if (isSeries) probeNumber else 0,
                    quality = settings.defaultQuality,
                    resourceId = resourceId, aniFam = provider == PreferencesManager.PROVIDER_ANIFAM
                )
            }.getOrNull() ?: return@withContext null

            if (info.streamList.isEmpty()) return@withContext null
            val qualities = info.streamList.map { it.quality }.filter { it.isNotBlank() }
                .distinctBy { it.lowercase(java.util.Locale.ROOT) }
                .sortedByDescending { downloadQualityRank(it) }
            com.example.data.download.DownloadOptions(
                subjectTitle = subject.name,
                poster = subject.poster,
                isSeries = isSeries,
                seasons = ordered.map { it.season }.distinct().sorted(),
                episodes = ordered,
                qualities = qualities,
                audios = resources,
                subject = subject,
                provider = provider,
                sourceId = sourceId,
                selectedResourceId = resourceId,
                durationMinutes = subject.duration?.substringBefore(" min")?.trim()?.toIntOrNull()?.takeIf { it > 0 },
                subtitleLanguages = info.subTitleList.map { it.language }.filter { it.isNotBlank() }.distinct(),
                defaultQuality = settings.defaultQuality,
                preselectedSeason = activeSeason,
                preselectedEpisode = episode?.episodeNumber
            )
        }

    suspend fun downloadVariantOptions(options: DownloadOptions, resourceId: String?, target: DownloadEpisode?): PlayInfo {
        val ani = options.provider == PreferencesManager.PROVIDER_ANIFAM
        val castle = options.provider == PreferencesManager.PROVIDER_CASTLE
        val id = if (!ani && !castle && resourceId?.startsWith("dub_") == true) resourceId.removePrefix("dub_") else options.sourceId
        return repository.getPlayInfo(id, target?.season ?: 0, target?.number ?: 0, options.defaultQuality, resourceId, ani)
    }

    private fun downloadQualityRank(quality: String): Int {
        val q = quality.lowercase(java.util.Locale.ROOT)
        return when {
            q.contains("4k") || q.contains("2160") -> 2160
            q.contains("2k") || q.contains("1440") -> 1440
            q.contains("1080") -> 1080
            q.contains("720") -> 720
            q.contains("480") -> 480
            q.contains("360") -> 360
            q.contains("highest") || q.contains("auto") -> 1
            else -> q.filter(Char::isDigit).toIntOrNull() ?: 0
        }
    }

    /** Queues the exact episodes/quality/audio/subtitles confirmed in the dialog. */
    fun startDownloadSelection(
        context: android.content.Context,
        subject: MovieSubject,
        choice: com.example.data.download.DownloadChoice
    ) {
        val targets = downloadTargets(subject.isTvShow, choice.episodes)
        if (targets.isEmpty()) {
            safeToast(context, "Select at least one episode")
            return
        }
        // Android 11+ refuses writes into the shared Movies folder until the
        // user grants All-files access. Ask once; a second tap without it keeps
        // working by falling back to the app's own storage folder.
        if (!askedForStorageAccess && DownloadStorage.needsPublicStorageAccess()) {
            askedForStorageAccess = true
            safeToast(context, "Allow all files access so CineVault can save into Movies/CineVault", Toast.LENGTH_LONG)
            DownloadStorage.requestPublicStorageAccess(context)
            return
        }
        val ani = choice.provider == PreferencesManager.PROVIDER_ANIFAM
        val castle = choice.provider == PreferencesManager.PROVIDER_CASTLE
        val resource = choice.resourceId.orEmpty()
        val sourceId = if (!ani && !castle && resource.startsWith("dub_")) resource.removePrefix("dub_") else choice.sourceId
        viewModelScope.launch(Dispatchers.IO) {
            var queued = 0
            var duplicates = 0
            val failures = mutableListOf<String>()
            for (target in targets) {
                val ep = (target as? DownloadTarget.SeriesEpisode)?.episode
                val title = if (ep == null) subject.name else "${subject.name} S${ep.season}E${ep.number}"
                try {
                    val info = repository.getPlayInfo(sourceId, ep?.season ?: 0, ep?.number ?: 0, choice.quality, resource, ani)
                    val stream = selectDownloadStream(info.streamList.filterNot { it.url.endsWith("b164fbfb4347792950bdfbfb563d39d9.mp4") }, choice.quality, choice.fallback)
                        ?: error("${choice.quality} unavailable")
                    val tracks = info.subTitleList.filter { track -> choice.subtitleLanguages.any { OfflineSubtitlePack.matches(it, track.language) } }
                    val missing = choice.subtitleLanguages.filter { lang -> tracks.none { OfflineSubtitlePack.matches(lang, it.language) } }
                    if (missing.isNotEmpty()) error("Missing captions: ${missing.joinToString()}")
                    val media = historyKey(choice.provider, choice.sourceId, ep?.season ?: 0, ep?.number ?: 0)
                    val key = listOf(media, resource, stream.quality.lowercase(java.util.Locale.ROOT)).joinToString("|")
                    // Keep legacy folders readable while giving new source/episode/variant combinations separate paths.
                    val suffix = java.util.UUID.nameUUIDFromBytes(key.toByteArray()).toString()
                    val show = DownloadStorage.safeName(subject.name)
                    val dlBase = DownloadStorage.directory(context)
                    val folder = if (DownloadPreferences.current.organizeIntoFolders) {
                        java.io.File(java.io.File(dlBase, show), "${DownloadStorage.safeName(title)}_$suffix")
                    } else {
                        java.io.File(dlBase, "${DownloadStorage.safeName(title)}_$suffix")
                    }
                    check(folder.isDirectory || folder.mkdirs()) { "Download folder unavailable" }
                    val added = DownloadQueue.enqueue(context.applicationContext, key, "$title · ${stream.quality}",
                        stream.url, downloadHeaders(stream.url, stream.cookie, ani), folder, subject.poster, stream.quality, tracks)
                    if (added) {
                        queued++
                        downloadShowPosterOnce(show, subject.poster, if (DownloadPreferences.current.organizeIntoFolders) folder.parentFile!! else folder)
                    } else duplicates++
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failures += "${ep?.label ?: subject.name}: ${failure.message ?: "unavailable"}"
                }
            }
            safeToast(context, buildString {
                append("Queued $queued")
                if (duplicates > 0) append(" · $duplicates already queued or saved")
                if (failures.isNotEmpty()) append(" · ${failures.size} unavailable · ${failures.first()}")
            }, Toast.LENGTH_LONG)
        }
    }

    /**
     * Re-fetches captions only. The working stream is left untouched, so a
     * subtitle failure can never interrupt playback.
     */
    fun refreshSubtitles(onResult: (Boolean) -> Unit = {}) {
        val subject = selectedSubject ?: return
        val episode = currentEpisode
        val generation = playbackGeneration
        val stream = selectedStream
        val provider = activeProvider
        val resource = selectedResource
        val original = playInfo ?: return
        captionsJob?.cancel()
        captionsJob = viewModelScope.launch {
            val info = try {
                repository.getPlayInfo(subject.id, episode?.seasonNumber ?: 0, episode?.episodeNumber ?: 0,
                    stream?.quality ?: defaultStreamQuality, resource?.resourceId, provider == PreferencesManager.PROVIDER_ANIFAM)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { onResult(false); return@launch }
            ensureActive()
            if (generation != playbackGeneration || selectedSubject?.id != subject.id || activeProvider != provider ||
                currentEpisode != episode || selectedResource != resource || selectedStream != stream || playInfo !== original) return@launch
            if (info.subTitleList.isNotEmpty()) {
                playInfo = original.copy(subTitleList = info.subTitleList)
                selectedSubtitle = SubtitlePreference.forEpisode(info.subTitleList, preferredSubtitleLanguage(),
                    subtitlesOff || embeddedLanguage != null, resource?.name?.contains("dub", true) != true)
            }
            onResult(info.subTitleList.isNotEmpty())
        }
    }

    private var preferredPlaybackAudio: String? = null

    private data class CastleFallback(
        val info: PlayInfo,
        val stream: com.example.data.model.StreamItem?,
        val resource: com.example.data.model.ResourceDetector?
    )
    private var castleFallback: CastleFallback? = null

    fun onCastleAudioResult(request: com.example.data.castle.CastleAudio, selected: Boolean) {
        if (playInfo?.castleAudio !== request || playingDownloadedFile != null) return
        val fallback = castleFallback
        castleFallback = null
        if (selected) {
            preferredPlaybackAudio = selectedResource?.name
            return
        }
        val name = selectedResource?.name ?: "Selected"
        if (fallback != null) {
            selectedResource = fallback.resource
            selectedStream = fallback.stream
            playInfo = fallback.info
        }
        safeToast(getApplication(), "$name audio unavailable. " +
            if (fallback != null) "Restoring previous audio." else "Choose another audio track.", Toast.LENGTH_LONG)
    }

    /**
     * Switches audio/source atomically (Issue 47): never clears the working playInfo or advertises
     * the requested language as active until the replacement stream resolves successfully.
     */
    fun selectLanguageResource(
        resource: com.example.data.model.ResourceDetector,
        livePositionMs: Long? = null
    ) {
        if (playingDownloadedFile != null) return
        val prevResource = selectedResource
        val prevPlayInfo = playInfo ?: return
        val castle = playbackEntry?.historyProvider == PreferencesManager.PROVIDER_CASTLE
        val prevStream = selectedStream
        val prevSubtitle = selectedSubtitle
        val prevSubject = selectedSubject
        val prevPosMs = (livePositionMs ?: playbackProgressMs).coerceAtLeast(0L)
        val prevQuality = prevStream?.quality ?: defaultStreamQuality
        val originalSubject = originalSubjectDetail ?: selectedSubject ?: return
        val activeEp = currentEpisode

        cancelPlaybackRequest()
        val generation = ++playbackGeneration
        isPlaybackLoading = true
        playbackJob = viewModelScope.launch {
            try {
                var nextSubject = originalSubject
                if (!isAniFam && !castle && resource.resourceId.startsWith("dub_")) {
                    val dubSubjectId = resource.resourceId.substringAfter("dub_")
                    val dubDetail = repository.getDetail(dubSubjectId)
                    ensureActive()
                    if (dubDetail != null) nextSubject = dubDetail
                }

                val season = activeEp?.seasonNumber ?: 0
                val episode = activeEp?.episodeNumber ?: 0
                val targetProvider = providerFromSubjectId(nextSubject.id, effectiveViewingProvider)
                val info = repository.getPlayInfo(
                    nextSubject.id,
                    season,
                    episode,
                    quality = prevQuality,
                    resourceId = resource.resourceId,
                    aniFam = targetProvider == PreferencesManager.PROVIDER_ANIFAM
                )
                ensureActive()
                if (generation != playbackGeneration || playingDownloadedFile != null || playInfo !== prevPlayInfo) return@launch

                if (castle) {
                    // Keep live position, play state and the current episode's exact subtitle choice.
                    val quality = selectedStream?.quality ?: prevQuality
                    val stream = info.streamList.firstOrNull { it.quality.equals(quality, true) }
                    if (stream == null || info.castleAudio == null) {
                        safeToast(getApplication(), "${resource.name} audio unavailable at $quality. Kept current audio.", Toast.LENGTH_LONG)
                        return@launch
                    }
                    if (castleFallback == null) castleFallback = CastleFallback(prevPlayInfo, selectedStream, prevResource)
                    selectedResource = resource
                    selectedStream = stream
                    playInfo = info.copy(subTitleList = (prevPlayInfo.subTitleList + info.subTitleList).distinctBy { it.url })
                    return@launch
                }

                if (info.streamList.isEmpty()) {
                    // Keep the previously working audio source intact and report failure honestly.
                    selectedSubject = prevSubject
                    selectedResource = prevResource
                    playInfo = prevPlayInfo
                    selectedStream = prevStream
                    selectedSubtitle = prevSubtitle
                    safeToast(
                        getApplication(),
                        "${resource.name} audio is unavailable right now. Kept ${prevResource?.name ?: "current audio"}.",
                        Toast.LENGTH_LONG
                    )
                    return@launch
                }

                selectedSubject = nextSubject
                selectedResource = resource
                preferredPlaybackAudio = resource.name
                playbackProgressMs = prevPosMs
                selectedStream = selectStreamByPreference(info.streamList, prevQuality)
                selectedSubtitle = SubtitlePreference.forEpisode(
                    available = info.subTitleList,
                    preferredLanguage = preferredSubtitleLanguage(),
                    subtitlesOff = subtitlesOff || embeddedLanguage != null,
                    allowAutomaticEnglish = !resource.name.contains("dub", true)
                )
                playInfo = info

                if (nextSubject.isTvShow) {
                    val rawSeasons = nextSubject.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted()
                    seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                    if (!seasonsList.contains(selectedSeason)) selectedSeason = seasonsList.firstOrNull() ?: 1
                    episodesList = repository.getEpisodes(nextSubject.id, selectedSeason)
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (e: Exception) {
                if (generation == playbackGeneration && playInfo != null && playingDownloadedFile == null) {
                    if (castle) {
                        safeToast(getApplication(), "Couldn't switch to ${resource.name}. Kept current audio.", Toast.LENGTH_LONG)
                        return@launch
                    }
                    selectedSubject = prevSubject
                    selectedResource = prevResource
                    playInfo = prevPlayInfo
                    selectedStream = prevStream
                    selectedSubtitle = prevSubtitle
                    safeToast(
                        getApplication(),
                        "Couldn't switch to ${resource.name}. Kept ${prevResource?.name ?: "current audio"}.",
                        Toast.LENGTH_LONG
                    )
                }
                android.util.Log.e("MovieViewModel", "Failed to change resource", e)
            } finally {
                if (isActive && generation == playbackGeneration) isPlaybackLoading = false
            }
        }
    }

    /** Alias kept for clarity: bookmark icon = Watch Later. */
    fun toggleWatchLater(subject: MovieSubject, providerOverride: String? = null) =
        toggleFavorite(subject, providerOverride)

    // Toggle Watch Later operation directly via cloud or local cache per content's original provider
    fun toggleFavorite(subject: MovieSubject, providerOverride: String? = null) {
        val targetProvider = providerOverride?.let { com.example.data.local.normalizeHistoryProvider(it) }
            ?: providerFromSubjectId(subject.id, effectiveViewingProvider)
        viewModelScope.launch {
            if (targetProvider == PreferencesManager.PROVIDER_CASTLE) {
                val castleId = "castle_${stripProviderPrefix(subject.id)}"
                val isLocalFav = repository.isFavoriteDirect(castleId) || repository.isFavoriteDirect(subject.id)
                if (isLocalFav) {
                    repository.deleteFavorite(castleId)
                    repository.deleteFavorite(subject.id)
                } else {
                    repository.insertFavorite(
                        FavoriteEntity(
                            id = castleId,
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                    )
                }
                return@launch
            }
            if (targetProvider == PreferencesManager.PROVIDER_ANIFAM) {
                val rawNum = stripProviderPrefix(subject.id)
                val numId = rawNum.toIntOrNull() ?: return@launch
                val localId = "anifam_$numId"
                val isFavCloud = _cloudFavoritesAniFam.value.any {
                    it.id == localId || stripProviderPrefix(it.id) == rawNum
                }
                if (isLoggedIn && isAniFam) {
                    if (isFavCloud) {
                        _cloudFavoritesAniFam.value = _cloudFavoritesAniFam.value.filterNot {
                            it.id == localId || stripProviderPrefix(it.id) == rawNum
                        }
                        try { aniFamApi.removeFromWatchlist(numId) } catch (_: Exception) {}
                    } else {
                        val newEntity = FavoriteEntity(
                            id = localId,
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                        _cloudFavoritesAniFam.value = listOf(newEntity) + _cloudFavoritesAniFam.value
                        try { aniFamApi.addToWatchlist(numId) } catch (_: Exception) {}
                    }
                } else {
                    val isLocalFav = repository.isFavoriteDirect(localId)
                    if (isLocalFav) repository.deleteFavorite(localId)
                    else repository.insertFavorite(
                        FavoriteEntity(
                            id = localId,
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                    )
                }
            } else {
                val cleanId = stripProviderPrefix(subject.id)
                val nsId = "moviebox_$cleanId"
                if (isLoggedIn && !isAniFam && !isCastle) {
                    val currentList = _cloudFavoritesMovieBox.value
                    val isFav = currentList.any { stripProviderPrefix(it.id) == cleanId }
                    val nextState = !isFav
                    if (isFav) {
                        _cloudFavoritesMovieBox.value = currentList.filterNot { stripProviderPrefix(it.id) == cleanId }
                    } else {
                        _cloudFavoritesMovieBox.value = listOf(
                            FavoriteEntity(nsId, subject.name, subject.poster, subject.isTvShow, subject.rating, subject.year)
                        ) + currentList
                    }
                    try {
                        val api = MovieBoxRetrofitClient.getApi(prefs)
                        api.toggleWatchlist(com.example.data.model.WantToSeeRequest(cleanId, if (nextState) 1 else 0, if (subject.isTvShow) 2 else 1))
                    } catch (_: Exception) {}
                } else {
                    val isFav = repository.isFavoriteDirect(subject.id) ||
                        repository.isFavoriteDirect(cleanId) ||
                        repository.isFavoriteDirect(nsId)
                    if (isFav) {
                        repository.deleteFavorite(subject.id)
                        repository.deleteFavorite(cleanId)
                        repository.deleteFavorite(nsId)
                    } else {
                        repository.insertFavorite(
                            FavoriteEntity(nsId, subject.name, subject.poster, subject.isTvShow, subject.rating, subject.year)
                        )
                    }
                }
            }
        }
    }

    /** Independent Heart Favorites toggle (stored locally across all providers). */
    fun toggleHeartFavorite(subject: MovieSubject, providerOverride: String? = null) {
        val targetProvider = providerOverride?.let { com.example.data.local.normalizeHistoryProvider(it) }
            ?: providerFromSubjectId(subject.id, effectiveViewingProvider)
        val rawId = stripProviderPrefix(subject.id)
        val nsId = namespacedSubjectId(targetProvider, rawId)
        viewModelScope.launch {
            if (repository.isHeartFavoriteDirect(nsId)) {
                repository.deleteHeartFavorite(nsId)
            } else {
                repository.insertHeartFavorite(
                    HeartFavoriteEntity(
                        id = nsId,
                        provider = targetProvider,
                        rawId = rawId,
                        name = subject.name,
                        poster = subject.poster,
                        isTvShow = subject.isTvShow,
                        rating = subject.rating,
                        year = subject.year
                    )
                )
            }
        }
    }

    fun isHeartFavoriteFlow(id: String, providerOverride: String? = null): Flow<Boolean> {
        val targetProvider = providerOverride?.let { com.example.data.local.normalizeHistoryProvider(it) }
            ?: providerFromSubjectId(id, effectiveViewingProvider)
        val nsId = namespacedSubjectId(targetProvider, id)
        return heartFavoritesList.map { list -> list.any { it.id == nsId } }
    }

    private suspend fun syncLocalFavoritesToCloud(api: com.example.data.network.MovieBoxApi) {
        if (isCastle) return // Never upload CASTLE favourites to another provider
        try {
            val localFavs = repository.favorites.first()
            if (localFavs.isNotEmpty()) {
                localFavs.forEach { fav ->
                    try {
                        api.toggleWatchlist(com.example.data.model.WantToSeeRequest(fav.id, 1, if (fav.isTvShow) 2 else 1))
                    } catch (e: Exception) {}
                }
                repository.syncFavorites(emptyList()) // Clear local database after sync
            }
        } catch (e: Exception) {}
    }

    fun refreshWatchlist() {
        if (isCastle) return // CASTLE watchlist is local-only and never touches cloud providers
        if (!isLoggedIn) {
            return // Keep local favorites if not logged in
        }
        viewModelScope.launch {
            if (isAniFam) {
                try {
                    val response = aniFamApi.getWatchlist(page = 1)
                    val favorites = response.data.map { item ->
                        FavoriteEntity(
                            id = "anifam_${item.id}",
                            name = item.title,
                            poster = item.fullPosterUrl,
                            isTvShow = item.type != "Movie",
                            rating = item.score?.let { if (it > 0.0) String.format("%.1f", it) else null },
                            year = item.type
                        )
                    }
                    _cloudFavoritesAniFam.value = favorites
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to refresh AniFam watchlist", e)
                }
            } else {
                try {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.getWatchlist(page = 1, pageSize = 100)
                    if (response.code == 0) {
                        val items = response.data?.items ?: emptyList()
                        val favorites = items.mapNotNull { item ->
                            val sub = item.subject ?: return@mapNotNull null
                            FavoriteEntity(
                                id = sub.subjectId,
                                name = sub.title,
                                poster = sub.cover?.get("url") ?: "",
                                isTvShow = sub.subjectType == 2,
                                rating = sub.imdbRatingValue.takeIf { it.isNotBlank() && it != "0" && it != "0.0" },
                                year = if (sub.releaseDate.length >= 4) sub.releaseDate.take(4) else null
                            )
                        }
                        _cloudFavoritesMovieBox.value = favorites
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to refresh MovieBox watchlist", e)
                }
            }
        }
    }

    fun isFavoriteFlow(id: String, providerOverride: String? = null): Flow<Boolean> {
        val targetProvider = providerOverride?.let { com.example.data.local.normalizeHistoryProvider(it) }
            ?: providerFromSubjectId(id, effectiveViewingProvider)
        val rawId = stripProviderPrefix(id)
        return favoritesList.map { list ->
            list.any { fav ->
                fav.savedProvider == targetProvider && stripProviderPrefix(fav.id) == rawId
            }
        }
    }

    // Save playback position tick
    private var lastSaved: Pair<String, Long>? = null
    fun updatePlaybackProgress(entry: HistoryEntity, positionMs: Long, durationMs: Long, force: Boolean = false) {
        if (activeW2GRoom != null || durationMs <= 0 || positionMs < 0) return
        if (entry.id == playbackEntry?.id) {
            playbackProgressMs = positionMs
            mediaDurationMs = durationMs
        }
        val last = lastSaved
        if (last?.first == entry.id && (last.second == positionMs || (!force && kotlin.math.abs(positionMs - last.second) < 10_000))) return
        lastSaved = entry.id to positionMs
        val record = entry.copy(seeTime = positionMs, totalTime = durationMs, timestamp = System.currentTimeMillis())
        val cleanSubjectId = entry.subjectId.removePrefix("anifam_").removePrefix("castle_").removePrefix("moviebox_")
        val ani = entry.historyProvider == "anifam"
        val dub = selectedResource?.name?.contains("dub", true) == true
        if (ani) prefs.removeDeletedAniFamAnimeId(cleanSubjectId)
        viewModelScope.launch {
            repository.insertHistory(record)

            // Online AniFam progress sync
            if (ani && isLoggedIn) {
                val epNum = entry.episode
                val numId = cleanSubjectId.toIntOrNull()
                if (numId != null) {
                    val posSec = (positionMs / 1000).toInt()
                    val durSec = (durationMs / 1000).toInt()
                    if (posSec > 0 && durSec > 0 && (posSec % 10 == 0 || force)) {
                        val epId = repository.getAniFamEpisodeId(numId, epNum)
                        if (epId != null) {
                            val track = if (dub) "dub" else "sub"
                            repository.syncAniFamWatchProgress(epId, posSec, durSec, track)
                        }
                    }
                }
            }
        }
    }

    private var syncAniFamJob: kotlinx.coroutines.Job? = null

    fun syncAniFamHistory() {
        if (!isAniFam || !isLoggedIn) return
        syncAniFamJob?.cancel()
        syncAniFamJob = viewModelScope.launch {
            try {
                val deletedAnimeIds = prefs.getDeletedAniFamAnimeIds()

                // 1. First, upload all locally saved watch history to the AniFam cloud endpoint (excluding deleted anime)
                val localHistory = repository.getAllHistoryDirect()
                val aniFamLocal = localHistory.filter { 
                    (it.id.startsWith("anifam_") || it.subjectId.startsWith("anifam_")) &&
                    !deletedAnimeIds.contains(it.subjectId.removePrefix("anifam_").removePrefix("moviebox_"))
                }

                if (aniFamLocal.isNotEmpty()) {
                    val isoNow = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.format(java.util.Date())

                    val progressItems = mutableListOf<AniFamProgressItem>()
                    for (item in aniFamLocal) {
                        val numId = item.subjectId.removePrefix("anifam_").removePrefix("moviebox_").toIntOrNull()
                        val posSec = (item.seeTime / 1000).toInt()
                        val durSec = (item.totalTime / 1000).toInt()
                        if (numId != null && posSec > 0 && durSec > 0 && !deletedAnimeIds.contains(numId.toString())) {
                            val epId = repository.getAniFamEpisodeId(numId, item.episode)
                            if (epId != null) {
                                progressItems.add(
                                    AniFamProgressItem(
                                        episode_id = epId,
                                        position = posSec,
                                        duration = durSec,
                                        track = "sub",
                                        client_ts = isoNow
                                    )
                                )
                            }
                        }
                    }

                    if (progressItems.isNotEmpty()) {
                        repository.syncAniFamWatchProgressBatch(progressItems)
                    }
                }

                // 2. Fetch server continue-watching list and merge latest cloud state into local database
                val continueItems = repository.getAniFamContinueWatching()
                for (item in continueItems) {
                    val anime = item.anime ?: continue
                    val animeIdStr = anime.id.toString()
                    if (deletedAnimeIds.contains(animeIdStr)) {
                        // User previously deleted this anime, ensure server has it removed and do NOT re-insert locally!
                        repository.deleteAniFamContinueWatching(anime.id)
                        continue
                    }
                    val epNum = item.epNumber
                    val historyId = historyKey(true, animeIdStr, 1, epNum)
                    val saved = repository.getHistoryById(historyId)
                    val updated = item.updated_at?.let { raw ->
                        runCatching { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US).parse(raw)?.time }.getOrNull()
                            ?: runCatching { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).parse(raw)?.time }.getOrNull()
                    }
                    if (saved != null && (updated == null || saved.timestamp >= updated)) continue
                    repository.insertHistory(
                        HistoryEntity(
                            id = historyId,
                            subjectId = "anifam_${anime.id}",
                            name = anime.title ?: "Anime",
                            poster = anime.fullPosterUrl,
                            isTvShow = true,
                            season = 1,
                            episode = epNum,
                            seeTime = (item.position ?: 0) * 1000L,
                            timestamp = updated ?: 0L,
                            totalTime = (item.duration ?: 0) * 1000L
                        )
                    )
                }
            } catch (_: Exception) {}
        }
    }

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch {
            deleteHistoryItemInternal(id)
        }
    }

    fun deleteHistoryForSubject(subjectId: String, episodesList: List<HistoryEntity>) {
        val cleanSubjectId = subjectId.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_")
        val ani = isAniFam
        val target = historyKey(activeProvider, cleanSubjectId, 0, 0)
        if (ani) prefs.addDeletedAniFamAnimeId(cleanSubjectId)
        viewModelScope.launch {
            repository.getAllHistoryDirect().filter { it.titleKey == target }.forEach { repository.deleteHistory(it.id) }

            // Cloud delete for AniFam
            if (ani) {
                val animeId = cleanSubjectId.toIntOrNull()
                if (animeId != null) {
                    // Delete anime from AniFam continue-watching (endpoint deletes by anime_id)
                    repository.deleteAniFamContinueWatching(animeId)
                }
                // Also attempt deleting by episode ID for any cached episodes
                episodesList.forEach { item ->
                    if (animeId != null) {
                        val epId = repository.getAniFamEpisodeId(animeId, item.episode)
                        if (epId != null) {
                            repository.deleteAniFamContinueWatching(epId)
                        }
                    }
                }
            }
        }
    }

    private suspend fun deleteHistoryItemInternal(id: String) {
        val clean = id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_")
        val row = repository.getHistoryById(id) ?: return
        repository.deleteHistory(id)
        if (row.aniFamHistory) {
            val animeId = clean.substringBefore("_S").toIntOrNull()
            val epNum = if (clean.contains("_E")) {
                clean.substringAfterLast("_E").toIntOrNull() ?: 1
            } else {
                1
            }

            if (animeId != null) {
                // Check if any other episodes exist for this anime in local DB
                val remaining = repository.getAllHistoryDirect().filter {
                    val sId = it.subjectId.removePrefix("anifam_").removePrefix("moviebox_")
                    val iId = it.id.removePrefix("anifam_").removePrefix("moviebox_")
                    it.aniFamHistory && (sId == animeId.toString() || iId.startsWith("${animeId}_S")) &&
                    it.id != id && it.id != "anifam_$clean"
                }

                if (remaining.isEmpty()) {
                    prefs.addDeletedAniFamAnimeId(animeId.toString())
                    repository.deleteAniFamContinueWatching(animeId)
                }

                val epId = repository.getAniFamEpisodeId(animeId, epNum)
                if (epId != null) {
                    repository.deleteAniFamContinueWatching(epId)
                }
            }
        }
    }

    private fun parseErrorMessage(e: Exception): String {
        if (e is retrofit2.HttpException) {
            try {
                val errorBody = e.response()?.errorBody()?.string()
                if (!errorBody.isNullOrEmpty()) {
                    val moshi = com.squareup.moshi.Moshi.Builder().build()
                    val adapter = moshi.adapter(Map::class.java)
                    val parsed = adapter.fromJson(errorBody)
                    val detail = parsed?.get("detail") as? String
                    if (!detail.isNullOrEmpty()) {
                        return detail
                    }
                    val message = parsed?.get("message") as? String
                    if (!message.isNullOrEmpty()) {
                        return message
                    }
                }
            } catch (ignored: Exception) {}
        }
        return e.message ?: "Network error"
    }

    fun playNextEpisode() {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex != -1 && currentIndex < episodesList.size - 1) {
            selectEpisode(episodesList[currentIndex + 1])
        }
    }

    fun playPreviousEpisode() {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex > 0) {
            selectEpisode(episodesList[currentIndex - 1])
        }
    }

    private fun parseMaxSeasonFromName(name: String): Int? {
        val rangeRegex = Regex("""S(\d+)-S?(\d+)""", RegexOption.IGNORE_CASE)
        val rangeMatch = rangeRegex.find(name)
        if (rangeMatch != null) {
            return rangeMatch.groupValues[2].toIntOrNull()
        }
        val singleRegex = Regex("""(?:Season|S)\s*(\d+)""", RegexOption.IGNORE_CASE)
        val singleMatches = singleRegex.findAll(name).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (singleMatches.isNotEmpty()) {
            return singleMatches.maxOrNull()
        }
        return null
    }
}

/** Provider-confirmed availability for MovieBox details only (Continuation §17). */
enum class DetailAvailability { NOT_APPLICABLE, CHECKING, AVAILABLE, COMING_SOON, RETRY }
