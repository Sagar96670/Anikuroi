package com.example.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.model.RadioCountry
import com.example.data.model.RadioStation
import com.example.music.MusicPlayerController
import com.example.music.MusicPreferences
import com.example.ui.theme.*
import com.example.ui.viewmodel.ForYouMix
import com.example.ui.viewmodel.MusicViewModel

/**
 * Worldwide Internet Radio powered by Radio Browser.
 *
 * - Top tabs: Live Radio (default) and For you. Stream (YouTube Music) search stays
 *   available through the main Search surface filter.
 * - Country, Language, Genre and search are always visible, coherent and independent;
 *   no state/region selector or persisted region restriction exists.
 * - Favorites / Recently played stay above the full, server-paginated station list.
 * - For you builds genuine personalized mixes/stations from enabled sources and local data.
 */
@Composable
fun RadioScreen(
    viewModel: MusicViewModel,
    bottomPadding: Dp
) {
    val context = LocalContext.current
    val palette = Appearance.palette
    val currentTrack by MusicPlayerController.currentTrack.collectAsState()
    val isPlaying by MusicPlayerController.isPlaying.collectAsState()
    val radioFavs by viewModel.radioFavorites.collectAsState()
    val radioHistory by viewModel.radioHistory.collectAsState()

    var showCountryDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showGenreDialog by remember { mutableStateOf(false) }
    var showRadioSearch by remember { mutableStateOf(false) }
    var menuStation by remember { mutableStateOf<RadioStation?>(null) }
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }

    // "radio" (default) or "podcasts".
    val pageChoice = viewModel.radioPageChoice

    LaunchedEffect(Unit) {
        viewModel.initRadioIfNeeded()
    }

    LaunchedEffect(viewModel.radioStations) {
        if (viewModel.radioStations.isNotEmpty()) {
            MusicPlayerController.setRadioContext(viewModel.radioStations)
        }
    }

    LaunchedEffect(showCountryDialog, showLanguageDialog, showGenreDialog) {
        val needsCountries = showCountryDialog && viewModel.radioCountries.isEmpty()
        val needsLanguages = showLanguageDialog && viewModel.radioLanguageOptions.isEmpty()
        val needsGenres = showGenreDialog && viewModel.radioGenreOptions.isEmpty()
        if (needsCountries || needsLanguages || needsGenres) viewModel.loadRadioReferenceData()
    }

    Column(modifier = Modifier.fillMaxSize().cineVaultScreenBackground()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Radio",
                color = TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (pageChoice != "podcasts") {
                // Dedicated compact radio search (radio stations only, no hardware FM tuner).
                IconButton(
                    onClick = {
                        showRadioSearch = !showRadioSearch
                        if (!showRadioSearch) viewModel.updateRadioSearchQuery("")
                    },
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        if (showRadioSearch) Icons.Filled.Close else Icons.Filled.Search,
                        contentDescription = if (showRadioSearch) "Close radio search" else "Search radio stations",
                        tint = if (showRadioSearch || viewModel.radioSearchQuery.isNotBlank()) AccentContent else TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                TextButton(onClick = {
                    val nextOrder = if (viewModel.radioSortOrder == "clickcount") "name" else "clickcount"
                    viewModel.selectRadioSort(nextOrder)
                }) {
                    Text(
                        if (viewModel.radioSortOrder == "clickcount") "Popular" else "A–Z",
                        color = AccentContent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Two selection cards: Radio (default) | Podcasts.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RadioPageChoiceButton(
                label = "Radio",
                icon = Icons.Filled.Radio,
                selected = pageChoice != "podcasts",
                onClick = {
                    showRadioSearch = false
                    viewModel.selectRadioPageChoice("radio")
                },
                modifier = Modifier.weight(1f)
            )
            RadioPageChoiceButton(
                label = "Podcasts",
                icon = Icons.Filled.Podcasts,
                selected = pageChoice == "podcasts",
                onClick = {
                    showRadioSearch = false
                    viewModel.updateRadioSearchQuery("")
                    viewModel.selectRadioPageChoice("podcasts")
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (pageChoice == "podcasts") {
            PodcastSection(bottomPadding = bottomPadding)
        } else {
            LiveRadioContent(
                viewModel = viewModel,
                bottomPadding = bottomPadding,
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                radioFavs = radioFavs,
                radioHistory = radioHistory,
                searchExpanded = showRadioSearch,
                onCloseSearch = {
                    showRadioSearch = false
                    viewModel.updateRadioSearchQuery("")
                },
                onOpenCountry = { showCountryDialog = true },
                onOpenLanguage = { showLanguageDialog = true },
                onOpenGenre = { showGenreDialog = true },
                onOpenStationMenu = { menuStation = it }
            )
        }
    }

    if (showCountryDialog) {
        CountryPickerDialog(
            countries = viewModel.radioCountries,
            selectedCode = MusicPreferences.radioCountryCode,
            isLoading = viewModel.isRadioReferenceLoading,
            error = viewModel.radioReferenceError,
            onRetry = { viewModel.loadRadioReferenceData(force = true) },
            onSelect = { code, name ->
                viewModel.selectRadioCountry(code, name)
                showCountryDialog = false
            },
            onDismiss = { showCountryDialog = false }
        )
    }

    if (showLanguageDialog) {
        RadioPickerDialog(
            title = "Choose language",
            allLabel = "All languages",
            options = viewModel.radioLanguageOptions,
            selected = viewModel.radioSelectedLanguage,
            isLoading = viewModel.isRadioReferenceLoading,
            error = viewModel.radioReferenceError,
            onRetry = { viewModel.loadRadioReferenceData(force = true) },
            onSelect = {
                viewModel.selectRadioLanguage(it)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showGenreDialog) {
        RadioPickerDialog(
            title = "Choose genre",
            allLabel = "All genres",
            options = viewModel.radioGenreOptions,
            selected = viewModel.radioSelectedGenre,
            isLoading = viewModel.isRadioReferenceLoading,
            error = viewModel.radioReferenceError,
            onRetry = { viewModel.loadRadioReferenceData(force = true) },
            onSelect = {
                viewModel.selectRadioGenre(it)
                showGenreDialog = false
            },
            onDismiss = { showGenreDialog = false }
        )
    }

    menuStation?.let { st ->
        RadioStationMenuSheet(station = st, viewModel = viewModel, onDismiss = { menuStation = null })
    }

    menuTrack?.let { tr ->
        MusicTrackMenuSheet(
            track = tr,
            viewModel = viewModel,
            onDismiss = { menuTrack = null },
            onOpenLyrics = {},
            onOpenKaraoke = {},
            onOpenEqualizer = {}
        )
    }
}

@Composable
private fun LiveRadioContent(
    viewModel: MusicViewModel,
    bottomPadding: Dp,
    currentTrack: MusicTrack?,
    isPlaying: Boolean,
    radioFavs: List<com.example.data.local.RadioFavoriteStationEntity>,
    radioHistory: List<com.example.data.local.RadioHistoryEntity>,
    searchExpanded: Boolean,
    onCloseSearch: () -> Unit,
    onOpenCountry: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenGenre: () -> Unit,
    onOpenStationMenu: (RadioStation) -> Unit
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val stations = viewModel.radioStations
    val query = viewModel.radioSearchQuery
    val lang = viewModel.radioSelectedLanguage
    val genre = viewModel.radioSelectedGenre
    val countryName = MusicPreferences.radioCountryName.ifBlank { "Worldwide" }
    val countryCode = MusicPreferences.radioCountryCode

    fun contextListFor(station: RadioStation): List<RadioStation> {
        if (stations.any { it.stationUuid == station.stationUuid }) return stations
        return (listOf(station) + stations).distinctBy { it.stationUuid }
    }

    fun togglePlay(station: RadioStation) {
        if (currentTrack?.radioStationUuid == station.stationUuid && isPlaying) {
            MusicPlayerController.stop(context)
        } else {
            MusicPlayerController.playStation(context, station, contextListFor(station))
        }
    }

    val hasActiveFilters = countryCode.isNotBlank() || lang != "All" || genre != "All" || query.isNotBlank()

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact radio-only search, opened from the Radio header search icon.
        if (searchExpanded || query.isNotBlank()) {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(searchExpanded) {
                if (searchExpanded) runCatching { focusRequester.requestFocus() }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RadioSearchField(
                    value = query,
                    onValueChange = { viewModel.updateRadioSearchQuery(it) },
                    modifier = Modifier.weight(1f),
                    placeholder = "Search radio stations",
                    focusRequester = focusRequester
                )
                TextButton(onClick = onCloseSearch) {
                    Text("Close", color = TextSecondary, fontSize = 12.sp)
                }
            }
        }

        // Always-visible independent filter row: [Country v] [Language v] [Genre v].
        // No state/region selector exists.
        // Issue 12: Independent filters + single theme-accented info icon beside them.
        var showRadioInfo by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompactFilterPill(
                label = if (countryCode.isBlank()) "Worldwide" else countryName,
                active = countryCode.isNotBlank(),
                onClick = onOpenCountry,
                modifier = Modifier.weight(1f)
            )
            CompactFilterPill(
                label = if (lang == "All") "Language" else lang,
                active = lang != "All",
                onClick = onOpenLanguage,
                modifier = Modifier.weight(1f)
            )
            CompactFilterPill(
                label = if (genre == "All") "Genre" else genre,
                active = genre != "All",
                onClick = onOpenGenre,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { showRadioInfo = true },
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "Radio search tip",
                    tint = AccentContent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (showRadioInfo) {
            AlertDialog(
                onDismissRequest = { showRadioInfo = false },
                containerColor = Appearance.palette.surface,
                shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 18.dp),
                title = { Text("Finding stations", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Text(
                        "Can't find your station? Some stations may be missing from filtered results. Try searching by station name, language or location.",
                        color = TextSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showRadioInfo = false }) { Text("Got it", color = AccentContent) }
                }
            )
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
            modifier = Modifier.fillMaxSize()
        ) {
            if (radioFavs.isNotEmpty()) {
                item(key = "radio_favs_hdr") {
                    Text(
                        "Favorites",
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                    )
                }
                item(key = "radio_favs_rail") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(radioFavs, key = { "rf_${it.stationUuid}" }) { entity ->
                            val st = entity.toStation()
                            Column(
                                modifier = Modifier.width(86.dp).clickable { togglePlay(st) },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                MusicArtwork(st.favicon, st.name, 68.dp, shape = RoundedCornerShape(12.dp), isRadio = true)
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    st.name,
                                    color = if (currentTrack?.radioStationUuid == st.stationUuid) BrandMusicGreen else TextPrimary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (radioHistory.isNotEmpty()) {
                item(key = "radio_rec_hdr") {
                    Text(
                        "Recently played",
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)
                    )
                }
                items(radioHistory.take(3), key = { "rh_${it.stationUuid}" }) { rh ->
                    val st = rh.toStation()
                    val isFav = radioFavs.any { it.stationUuid == st.stationUuid }
                    RadioStationRow(
                        station = st,
                        isCurrent = currentTrack?.radioStationUuid == st.stationUuid,
                        isPlaying = isPlaying && currentTrack?.radioStationUuid == st.stationUuid,
                        isFavorite = isFav,
                        onToggleFavorite = { viewModel.toggleFavoriteStation(st) },
                        onPlayStop = { togglePlay(st) },
                        onMore = { onOpenStationMenu(st) }
                    )
                }
            }

            item(key = "radio_list_hdr") {
                val heading = when {
                    query.isNotBlank() -> "Search results"
                    lang != "All" || genre != "All" -> "Live channels"
                    countryCode.isNotBlank() -> "Popular in $countryName"
                    else -> "Popular worldwide"
                }
                Text(
                    heading,
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp)
                )
            }

            when {
                viewModel.isRadioLoading -> item(key = "radio_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = BrandMusicGreen,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                stations.isEmpty() -> item(key = "radio_empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            viewModel.radioError ?: "No stations available.",
                            color = TextSecondary,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextButton(onClick = {
                                viewModel.loadRadioStations()
                                if (viewModel.radioCountries.isEmpty() || viewModel.radioLanguageOptions.isEmpty()) {
                                    viewModel.loadRadioReferenceData()
                                }
                            }) { Text("Retry", color = BrandMusicGreen) }
                            if (hasActiveFilters && !viewModel.radioErrorIsNetwork) {
                                TextButton(onClick = { viewModel.clearRadioFilters() }) {
                                    Text("Clear filters", color = AccentContent)
                                }
                            }
                        }
                    }
                }
                else -> {
                    items(stations, key = { "st_${it.stationUuid}" }) { st ->
                        val isFav = radioFavs.any { it.stationUuid == st.stationUuid }
                        RadioStationRow(
                            station = st,
                            isCurrent = currentTrack?.radioStationUuid == st.stationUuid,
                            isPlaying = isPlaying && currentTrack?.radioStationUuid == st.stationUuid,
                            isFavorite = isFav,
                            onToggleFavorite = { viewModel.toggleFavoriteStation(st) },
                            onPlayStop = { togglePlay(st) },
                            onMore = { onOpenStationMenu(st) }
                        )
                    }
                    item(key = "radio_footer") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                viewModel.isLoadingMoreRadio -> CircularProgressIndicator(
                                    color = BrandMusicGreen,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                                viewModel.radioLoadMoreError != null -> TextButton(
                                    onClick = { viewModel.loadMoreRadioStations() }
                                ) {
                                    Text(viewModel.radioLoadMoreError ?: "Retry", color = BrandMusicGreen, fontSize = 13.sp)
                                }
                                viewModel.radioHasMore -> TextButton(
                                    onClick = { viewModel.loadMoreRadioStations() }
                                ) {
                                    Text("Load more stations", color = AccentContent, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ForYouContent(
    viewModel: MusicViewModel,
    bottomPadding: Dp,
    onOpenTrackMenu: (MusicTrack) -> Unit
) {
    val context = LocalContext.current
    val palette = Appearance.palette
    val mixes = viewModel.forYouMixes
    val offline = MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE
    val jioOn = !offline && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
    val ytOn = !offline && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)

    LazyColumn(
        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "for_you_header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Made for you", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Personalized from your listening, favorites and enabled sources",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshForYou() },
                    enabled = !viewModel.isForYouLoading,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "Refresh For you",
                        tint = if (viewModel.isForYouLoading) TextSecondary else AccentContent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        when {
            viewModel.isForYouLoading && mixes.isEmpty() -> item(key = "for_you_loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = BrandMusicGreen,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            mixes.isEmpty() -> item(key = "for_you_empty") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        viewModel.forYouError ?: if (!jioOn && !ytOn) {
                            "Enable JioSaavn or YouTube Music, or like and play local songs, to build personalized mixes."
                        } else {
                            "No mixes yet. Like or play songs, then refresh to build your mixes."
                        },
                        color = TextSecondary,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { viewModel.refreshForYou() }) {
                        Text("Try again", color = BrandMusicGreen)
                    }
                }
            }
            else -> {
                items(mixes, key = { it.id }) { mix ->
                    ForYouMixSection(
                        mix = mix,
                        onOpenTrackMenu = onOpenTrackMenu
                    )
                }
                if (viewModel.forYouError != null) {
                    item(key = "for_you_footer_error") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                viewModel.forYouError ?: "",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.refreshForYou() }) {
                                Text("Retry", color = BrandMusicGreen)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ForYouMixSection(
    mix: ForYouMix,
    onOpenTrackMenu: (MusicTrack) -> Unit
) {
    val context = LocalContext.current
    val palette = Appearance.palette
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    mix.title,
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    mix.subtitle,
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (mix.tracks.isNotEmpty()) {
                IconButton(
                    onClick = {
                        MusicPlayerController.playTrack(
                            context,
                            mix.tracks.first(),
                            mix.tracks,
                            "For you · ${mix.title}"
                        )
                    },
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = "Play ${mix.title}",
                        tint = BrandMusicGreen,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            if (mix.radioSeed != null) {
                TextButton(onClick = { MusicPlayerController.startSongRadio(context, mix.radioSeed) }) {
                    Text("Radio", color = AccentContent, fontSize = 12.sp)
                }
            }
        }

        if (mix.tracks.isEmpty() && mix.radioSeed != null) {
            val seed = mix.radioSeed
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .clickable { MusicPlayerController.startSongRadio(context, seed) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MusicArtwork(seed.artworkUrl, seed.title, 54.dp, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        seed.title,
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        seed.artist,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text("Tap to start uninterrupted radio", color = TextSecondary, fontSize = 11.sp)
                }
                Icon(
                    Icons.Filled.PlayCircle,
                    contentDescription = "Start radio",
                    tint = BrandMusicGreen,
                    modifier = Modifier.size(30.dp)
                )
            }
        } else if (mix.tracks.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(mix.tracks.take(15), key = { "${mix.id}_${it.stableKey}" }) { tr ->
                    SquareMusicCard(
                        title = tr.title,
                        subtitle = tr.artist,
                        artworkUrl = tr.artworkUrl,
                        onClick = {
                            MusicPlayerController.playTrack(
                                context,
                                tr,
                                mix.tracks,
                                "For you · ${mix.title}"
                            )
                        },
                        onLongClick = { onOpenTrackMenu(tr) }
                    )
                }
            }
        }
    }
}

@Composable
private fun RadioPageChoiceButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(if (selected) AccentContent else Appearance.palette.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) Appearance.onAccent else TextSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            color = if (selected) Appearance.onAccent else TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun CompactFilterPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (active) BrandMusicGreen.copy(alpha = 0.16f) else Appearance.palette.surface
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            label,
            color = if (active) AccentContent else TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = if (active) AccentContent else TextSecondary,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun RadioSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    focusRequester: FocusRequester? = null
) {
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Appearance.palette.surface)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(4.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = TextPrimary, fontSize = 12.sp),
                cursorBrush = SolidColor(BrandMusicGreen),
                modifier = Modifier.fillMaxWidth().then(
                    if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
                )
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Clear radio search",
                tint = TextSecondary,
                modifier = Modifier.size(16.dp).clickable { onValueChange("") }
            )
        }
    }
}

@Composable
private fun CountryPickerDialog(
    countries: List<RadioCountry>,
    selectedCode: String,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onSelect: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(countries, search) {
        if (search.isBlank()) countries
        else countries.filter { it.name.contains(search, ignoreCase = true) || it.code.contains(search, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Appearance.palette.surface,
        title = { Text("Choose country", color = TextPrimary) },
        text = {
            Column {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search countries", color = TextSecondary) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = AccentContent,
                        unfocusedBorderColor = Appearance.palette.outline
                    ),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
                if (isLoading && countries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = BrandMusicGreen, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    }
                } else if (countries.isEmpty() && error != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(error, color = TextSecondary, fontSize = 13.sp)
                        TextButton(onClick = onRetry) { Text("Retry", color = BrandMusicGreen) }
                    }
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        item(key = "country_worldwide") {
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect("", "Worldwide") }
                                    .padding(vertical = 12.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Worldwide",
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = if (selectedCode.isBlank()) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selectedCode.isBlank()) {
                                    Icon(Icons.Filled.Check, null, tint = BrandMusicGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        items(filtered, key = { it.code }) { c ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect(c.code, c.name) }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    c.name,
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = if (c.code.equals(selectedCode, true)) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${c.stationCount}", color = TextSecondary, fontSize = 12.sp)
                                if (c.code.equals(selectedCode, true)) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Filled.Check, null, tint = BrandMusicGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = TextSecondary) } }
    )
}

@Composable
private fun RadioPickerDialog(
    title: String,
    allLabel: String,
    options: List<String>,
    selected: String,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val display = remember(options, search) {
        val base = listOf("All") + options
        if (search.isBlank()) base
        else base.filter { (if (it == "All") allLabel else it).contains(search, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Appearance.palette.surface,
        title = { Text(title, color = TextPrimary) },
        text = {
            Column {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search", color = TextSecondary) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = AccentContent,
                        unfocusedBorderColor = Appearance.palette.outline
                    ),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
                if (isLoading && options.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = BrandMusicGreen, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    }
                } else if (options.isEmpty() && error != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(error, color = TextSecondary, fontSize = 13.sp)
                        TextButton(onClick = onRetry) { Text("Retry", color = BrandMusicGreen) }
                    }
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(display, key = { it }) { opt ->
                            val isSelected = opt.equals(selected, ignoreCase = true) ||
                                (opt == "All" && selected.equals("All", ignoreCase = true))
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect(opt) }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (opt == "All") allLabel else opt,
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected) {
                                    Icon(Icons.Filled.Check, null, tint = BrandMusicGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = TextSecondary) } }
    )
}

@Composable
fun RadioStationRow(
    station: RadioStation,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlayStop: () -> Unit,
    onMore: () -> Unit,
    isFavorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null
) {
    val sub = listOfNotNull(
        station.language.split(",", ";", "/")
            .map { com.example.data.network.RadioBrowserClient.normalizeLanguage(it) }
            .firstOrNull { it.isNotBlank() },
        station.tags.split(",").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
            ?: station.country.takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlayStop)
            .padding(start = 16.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MusicArtwork(station.favicon, station.name, 48.dp, shape = RoundedCornerShape(10.dp), isRadio = true)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                station.name,
                color = if (isCurrent) BrandMusicGreen else TextPrimary,
                fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (sub.isNotBlank()) {
                Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (isFavorite != null && onToggleFavorite != null) {
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(44.dp)) {
                Icon(
                    if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = "Favorite station",
                    tint = if (isFavorite) BrandMusicGreen else TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        IconButton(onClick = onPlayStop, modifier = Modifier.size(44.dp)) {
            Icon(
                if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Stop" else "Play",
                tint = if (isCurrent) BrandMusicGreen else TextPrimary,
                modifier = Modifier.size(22.dp)
            )
        }
        IconButton(onClick = onMore, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = TextSecondary, modifier = Modifier.size(19.dp))
        }
    }
}
