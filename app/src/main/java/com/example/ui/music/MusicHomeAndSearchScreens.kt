package com.example.ui.music

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicDownloadState
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicTrack
import com.example.data.model.RadioStation
import com.example.music.MusicPlayerController
import com.example.music.MusicPreferences
import com.example.ui.theme.*
import com.example.ui.viewmodel.ForYouMix
import com.example.ui.viewmodel.MusicViewModel

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MusicHomeScreen(
    viewModel: MusicViewModel,
    bottomPadding: Dp,
    listState: LazyListState = rememberLazyListState(),
    onOpenFullPlayer: () -> Unit = {},
    onOpenKaraoke: () -> Unit = {},
    onOpenEqualizer: () -> Unit = {},
    onOpenDownloads: () -> Unit = {}
) {
    val context = LocalContext.current
    val currentTrack by MusicPlayerController.currentTrack.collectAsState()
    val isPlaying by MusicPlayerController.isPlaying.collectAsState()
    val history by viewModel.historyTracks.collectAsState()
    val favoriteArtists by viewModel.favoriteArtists.collectAsState()
    val downloads by viewModel.downloads.collectAsState()
    val downloadedKeys = remember(downloads) {
        downloads.filter { it.downloadState == MusicDownloadState.COMPLETED }.map { it.trackKey }.toSet()
    }
    val forYouMixes = viewModel.forYouMixes

    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var menuSource by remember { mutableStateOf("Home") }
    var menuCollection by remember { mutableStateOf<MusicPlaylist?>(null) }

    LaunchedEffect(Unit) {
        viewModel.loadHomeIfNeeded()
        viewModel.loadForYouIfNeeded()
        if (com.example.music.YouTubeMusicAuth.isSignedIn) {
            viewModel.syncSignedInYouTubeLikedSongs()
        }
    }
    // Issue 44: Keep Home & For You synchronized with Music Settings / Sources / YT Sign-in changes.
    LaunchedEffect(MusicPreferences.enabledSources, MusicPreferences.catalogChoice, com.example.music.YouTubeMusicAuth.isSignedIn) {
        viewModel.loadHomeIfNeeded(force = true)
        viewModel.loadForYouIfNeeded(force = true)
        if (com.example.music.YouTubeMusicAuth.isSignedIn) {
            viewModel.syncSignedInYouTubeLikedSongs()
        }
    }

    val sections = viewModel.homeSections
    val isLoading = viewModel.isHomeLoading
    val error = viewModel.homeError
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val refreshScope = rememberCoroutineScope()
    val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    var isRefreshingUi by remember { mutableStateOf(false) }

    // Issue 36: Shared pull-to-refresh starting network immediately with a minimum 2 s spin.
    fun triggerRefresh() {
        if (isRefreshingUi) return
        isRefreshingUi = true
        val startMs = android.os.SystemClock.elapsedRealtime()
        refreshScope.launch {
            try {
                viewModel.refreshMusicHome()
            } finally {
                val elapsed = android.os.SystemClock.elapsedRealtime() - startMs
                val remain = (2_000L - elapsed).coerceAtLeast(0L)
                if (remain > 0L) delay(remain)
                isRefreshingUi = false
            }
        }
    }

    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = isRefreshingUi,
        onRefresh = { triggerRefresh() },
        state = pullState,
        indicator = {
            val fraction = pullState.distanceFraction.coerceIn(0f, 1.35f)
            val showIndicator = isRefreshingUi || fraction > 0.04f
            if (showIndicator) {
                val indicatorShape = if (Appearance.isLegacy) RoundedCornerShape(8.dp) else CircleShape
                val surfaceFill = when {
                    Appearance.isLegacy -> Appearance.palette.surfaceElevated
                    Appearance.isMinimal -> Appearance.palette.surfaceElevated
                    else -> Appearance.palette.surface.copy(alpha = if (Appearance.resolvedDark) 0.72f else 0.84f)
                }
                val targetScale = when {
                    isRefreshingUi -> 1f
                    else -> (0.55f + 0.45f * fraction.coerceAtMost(1f))
                }
                val animatedScale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = if (Appearance.animationsEnabled) tween(160) else tween(0),
                    label = "music_ptr_scale"
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = statusTop + 66.dp)
                        .graphicsLayer {
                            translationY = if (isRefreshingUi) 18f else fraction * 44f
                            scaleX = animatedScale
                            scaleY = animatedScale
                            alpha = if (isRefreshingUi) 1f else fraction.coerceIn(0f, 1f)
                        }
                        .size(36.dp)
                        .clip(indicatorShape)
                        .background(surfaceFill)
                        .border(0.75.dp, Appearance.palette.outline.copy(alpha = 0.65f), indicatorShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isRefreshingUi) {
                        if (Appearance.animationsEnabled) {
                            CircularProgressIndicator(
                                color = AccentContent,
                                strokeWidth = 2.2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = "Refreshing",
                                tint = AccentContent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        CircularProgressIndicator(
                            progress = { fraction.coerceIn(0f, 1f) },
                            color = AccentContent,
                            trackColor = Appearance.palette.outline.copy(alpha = 0.25f),
                            strokeWidth = 2.2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize().cineVaultScreenBackground()
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = statusTop + 68.dp,
                bottom = bottomPadding + navBottom
            ),
            modifier = Modifier.fillMaxSize()
        ) {
        item(key = "music_lang_row") {
            MusicLanguageFilters(MusicPreferences.supportedLanguages, MusicPreferences.selectedLanguages) { lang ->
                MusicPreferences.toggleLanguage(lang)
                viewModel.loadHomeIfNeeded(force = true)
                viewModel.refreshForYou()
            }
        }

        if (isLoading && sections.isEmpty()) {
            item(key = "music_loading") {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BrandMusicGreen, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                }
            }
        } else if (error != null && sections.isEmpty()) {
            item(key = "music_error") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Filled.WifiOff, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(error, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { viewModel.loadHomeIfNeeded(force = true) }) {
                            Text("Retry", color = BrandMusicGreen, fontWeight = FontWeight.SemiBold)
                        }
                        if (downloadedKeys.isNotEmpty()) {
                            TextButton(onClick = onOpenDownloads) {
                                Text("Open Downloads", color = AccentContent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // Issue 43: Personalized Made for You Mix shelf right at the top (no placeholder badges).
        if (forYouMixes.isNotEmpty()) {
            item(key = "hdr_made_for_you") { SectionHeader("Made for you") }
            item(key = "rail_made_for_you") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(forYouMixes, key = { it.id }) { mix ->
                        ForYouMixHomeCard(
                            mix = mix,
                            onClick = {
                                val seed = mix.radioSeed
                                when {
                                    mix.ytPlaylistId.isNotBlank() -> viewModel.playYouTubeMix(context, mix)
                                    mix.tracks.isNotEmpty() -> MusicPlayerController.playTrack(context, mix.tracks.first(), mix.tracks, "For You · ${mix.title}")
                                    seed != null -> MusicPlayerController.startSongRadio(context, seed)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Tall editorial "Top picks for you" shelf (HTML board 01 + Section 6).
        sections.filter { it.isEditorialHero }.forEach { section ->
            val pls = section.items.filterIsInstance<MusicBrowseItem.PlaylistItem>().map { it.playlist }
            if (pls.isNotEmpty()) {
                item(key = "hdr_${section.id}") { SectionHeader(section.title) }
                item(key = "hero_${section.id}") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(pls, key = { it.stableKey }) { pl ->
                            EditorialPickCard(
                                playlist = pl,
                                onClick = { viewModel.openPlaylistOrAlbum(pl) },
                                onLongClick = { menuCollection = pl }
                            )
                        }
                    }
                }
            }
        }

        // Recently played right below Top picks.
        if (history.isNotEmpty()) {
            item(key = "music_recent_hdr") { SectionHeader("Recently played") }
            if (history.size == 1) {
                val track = history.first().toMusicTrack()
                item(key = "music_recent_single") {
                    MusicSongRow(
                        track = track,
                        isCurrent = currentTrack?.stableKey == track.stableKey,
                        isPlaying = isPlaying,
                        isDownloaded = track.stableKey in downloadedKeys,
                        onPlay = { MusicPlayerController.playTrack(context, track, listOf(track), "Recently played") },
                        onMore = { menuSource = "Recently played"; menuTrack = track }
                    )
                }
            } else {
                item(key = "music_recent_rail") {
                    val tracks = remember(history) { history.take(12).map { it.toMusicTrack() } }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(tracks, key = { it.stableKey }) { track ->
                            SquareMusicCard(
                                title = track.title,
                                subtitle = track.artist,
                                artworkUrl = track.artworkUrl,
                                onClick = { MusicPlayerController.playTrack(context, track, tracks, "Recently played") }
                            )
                        }
                    }
                }
            }
        }

        // Remaining sections (compact 4-row Quick picks carousel + favorite artists + albums + hits).
        sections.filterNot { it.isEditorialHero }.forEach { section ->
            if (section.isQuickPicks) {
                val quickTracks = section.items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track }.take(12)
                if (quickTracks.isNotEmpty()) {
                    item(key = "hdr_${section.id}") { SectionHeader(section.title) }
                    item(key = "qp_carousel_${section.id}") {
                        val columns = remember(quickTracks) { quickTracks.chunked(4) }
                        LazyRow(
                            contentPadding = PaddingValues(end = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(columns.indices.toList(), key = { "${section.id}_col_$it" }) { colIdx ->
                                val col = columns[colIdx]
                                Column(modifier = Modifier.fillParentMaxWidth(.88f)) {
                                    col.forEach { track ->
                                        MusicSongRow(
                                            track = track,
                                            isCurrent = currentTrack?.stableKey == track.stableKey,
                                            isPlaying = isPlaying,
                                            isDownloaded = track.stableKey in downloadedKeys,
                                            onPlay = { MusicPlayerController.playTrack(context, track, quickTracks, section.title) },
                                            onMore = { menuSource = section.title; menuTrack = track }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val tracks = section.items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track }
                val playlists = section.items.filterIsInstance<MusicBrowseItem.PlaylistItem>().map { it.playlist }
                if (tracks.isNotEmpty()) {
                    item(key = "hdr_${section.id}") { SectionHeader(section.title) }
                    if (tracks.size == 1) {
                        val tr = tracks.first()
                        item(key = "single_${section.id}") {
                            MusicSongRow(
                                track = tr,
                                isCurrent = currentTrack?.stableKey == tr.stableKey,
                                isPlaying = isPlaying,
                                isDownloaded = tr.stableKey in downloadedKeys,
                                onPlay = { MusicPlayerController.playTrack(context, tr, tracks, section.title) },
                                onMore = { menuSource = section.title; menuTrack = tr }
                            )
                        }
                    } else {
                        item(key = "rail_${section.id}") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(tracks, key = { "${section.id}_${it.stableKey}" }) { tr ->
                                    SquareMusicCard(
                                        title = tr.title,
                                        subtitle = tr.artist,
                                        artworkUrl = tr.artworkUrl,
                                        onClick = { MusicPlayerController.playTrack(context, tr, tracks, section.title) }
                                    )
                                }
                            }
                        }
                    }
                } else if (playlists.isNotEmpty()) {
                    item(key = "hdr_${section.id}") { SectionHeader(section.title) }
                    item(key = "pl_rail_${section.id}") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(playlists, key = { "${section.id}_${it.stableKey}" }) { pl ->
                                SquareMusicCard(
                                    title = pl.title,
                                    subtitle = pl.subtitle.ifBlank { if (pl.isAlbum) "Album" else "Playlist" },
                                    artworkUrl = pl.artworkUrl,
                                    onClick = { viewModel.openPlaylistOrAlbum(pl) },
                                    onLongClick = { menuCollection = pl }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Issue 43: Favorite artists circular portrait shelf when populated.
        if (favoriteArtists.isNotEmpty()) {
            item(key = "hdr_fav_artists") { SectionHeader("Favorite artists") }
            item(key = "rail_fav_artists") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(favoriteArtists, key = { it.artistKey }) { artist ->
                        Column(
                            modifier = Modifier
                                .width(88.dp)
                                .clickable {
                                    viewModel.openArtistById(
                                        artist.rawId,
                                        artist.name,
                                        com.example.data.model.MusicSource.fromId(artist.source)
                                    )
                                },
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            MusicArtwork(
                                url = artist.artworkUrl,
                                fallbackLabel = artist.name,
                                size = 76.dp,
                                shape = CircleShape,
                                targetPx = MusicArtworkUrls.CARD_ART_PX
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                artist.name,
                                color = TextPrimary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
    }

    menuTrack?.let { tr ->
        MusicTrackMenuSheet(
            track = tr,
            viewModel = viewModel,
            onDismiss = { menuTrack = null },
            onOpenLyrics = {
                MusicPlayerController.playTrack(context, tr, listOf(tr), menuSource)
                onOpenFullPlayer()
            },
            onOpenKaraoke = {
                MusicPlayerController.playTrack(context, tr, listOf(tr), menuSource)
                onOpenKaraoke()
            },
            onOpenEqualizer = onOpenEqualizer,
            onOpenArtist = { viewModel.openArtistById(tr.artistId, tr.artist, tr.source) },
            onOpenAlbum = { viewModel.openAlbumById(tr.albumId, tr.album, tr.artworkUrl, tr.source) }
        )
    }

    menuCollection?.let { pl ->
        MusicCollectionMenuSheet(playlist = pl, viewModel = viewModel, onDismiss = { menuCollection = null })
    }
}

@Composable
private fun ForYouMixHomeCard(
    mix: ForYouMix,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(if (Appearance.isLegacy) 5.dp else 12.dp)
    val coverUrl = mix.artworkUrl.ifBlank {
        mix.tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
            ?: mix.radioSeed?.artworkUrl.orEmpty()
    }
    val badgeRes = when (mix.source) {
        com.example.data.model.MusicSource.JIOSAAVN -> com.example.R.drawable.ic_music_jiosaavn
        com.example.data.model.MusicSource.YTMUSIC -> com.example.R.drawable.ic_music_ytmusic
        else -> null
    }
    Column(
        modifier = Modifier
            .width(154.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(154.dp)
                .clip(shape)
                .background(Appearance.palette.surfaceElevated)
        ) {
            MusicArtwork(
                url = coverUrl,
                fallbackLabel = mix.title,
                size = 154.dp,
                shape = shape,
                fill = true,
                targetPx = MusicArtworkUrls.CARD_ART_PX,
                modifier = Modifier.fillMaxSize()
            )
            if (badgeRes != null) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(badgeRes),
                    contentDescription = mix.source?.displayName,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)))
                    )
            )
            Text(
                text = mix.title,
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = mix.subtitle,
            color = TextSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 16.sp
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorialPickCard(
    playlist: MusicPlaylist,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val shape = if (Appearance.isLegacy) RoundedCornerShape(5.dp) else RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .size(232.dp)
            .clip(shape)
            .background(Appearance.palette.surfaceElevated)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        MusicArtwork(
            url = playlist.artworkUrl,
            fallbackLabel = playlist.title,
            size = 232.dp,
            shape = shape,
            fill = true,
            targetPx = MusicArtworkUrls.HEADER_ART_PX,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.32f to Color.Transparent, 1f to Color.Black.copy(alpha = .86f)
                    )
                )
        )
        Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = playlist.title,
                color = Color.White,
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = playlist.subtitle.ifBlank { playlist.source.displayName },
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = TextPrimary,
        fontSize = 19.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 10.dp)
    )
}

/** Search section title with an optional See all action (Section 13). */
@Composable
private fun SearchSectionHeader(title: String, showSeeAll: Boolean, onSeeAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = if (showSeeAll) 10.dp else 20.dp, bottom = if (showSeeAll) 2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = TextPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        if (showSeeAll) {
            TextButton(onClick = onSeeAll, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("See all", color = AccentContent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SquareMusicCard(
    title: String,
    subtitle: String,
    artworkUrl: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val shape = if (Appearance.isLegacy) RoundedCornerShape(5.dp) else RoundedCornerShape(11.dp)
    Column(
        modifier = modifier
            .width(136.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        MusicArtwork(url = artworkUrl, fallbackLabel = title, size = 136.dp, shape = shape, targetPx = MusicArtworkUrls.CARD_ART_PX)
        Spacer(Modifier.height(7.dp))
        Text(text = title, color = TextPrimary, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Text(text = subtitle, color = TextSecondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun MusicSearchScreen(
    viewModel: MusicViewModel,
    bottomPadding: Dp,
    useInlineSearchField: Boolean,
    onOpenFullPlayer: () -> Unit = {},
    onOpenKaraoke: () -> Unit = {},
    onOpenEqualizer: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val currentTrack by MusicPlayerController.currentTrack.collectAsState()
    val isPlaying by MusicPlayerController.isPlaying.collectAsState()
    val downloads by viewModel.downloads.collectAsState()
    val recentAll by viewModel.recentMusicSearches.collectAsState()
    val recentMusic = remember(recentAll) { recentAll.filter { it.source == "CineMusic" }.take(12) }

    val downloadedKeys = remember(downloads) {
        downloads.filter { it.downloadState == MusicDownloadState.COMPLETED }.map { it.trackKey }.toSet()
    }
    val localMatches = remember(downloads, viewModel.searchQuery) {
        val q = viewModel.searchQuery.trim()
        if (q.isEmpty()) emptyList()
        else downloads.filter {
            it.downloadState == MusicDownloadState.COMPLETED &&
                (it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true))
        }.map { it.toMusicTrack() }
    }

    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var menuStation by remember { mutableStateOf<RadioStation?>(null) }
    var menuCollection by remember { mutableStateOf<MusicPlaylist?>(null) }

    val filters = listOf("All", "Songs", "Remixes", "Artists", "Albums", "Playlists", "Radio", "Podcasts")

    Column(modifier = Modifier.fillMaxSize().cineVaultScreenBackground()) {
        if (useInlineSearchField) {
            OutlinedTextField(
                value = viewModel.searchQuery,
                onValueChange = { viewModel.onSearchQueryChanged(it) },
                placeholder = { Text("Search songs, artists, albums, radio", color = TextSecondary) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = TextSecondary) },
                trailingIcon = {
                    if (viewModel.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear", tint = TextSecondary)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    viewModel.onSearchQueryChanged(viewModel.searchQuery, immediate = true)
                    focusManager.clearFocus()
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedContainerColor = Appearance.palette.surface,
                    unfocusedContainerColor = Appearance.palette.surface,
                    focusedBorderColor = BrandMusicGreen.copy(alpha = 0.7f),
                    unfocusedBorderColor = Appearance.palette.outline
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }

        if (useInlineSearchField && viewModel.searchQuery.isNotBlank() && viewModel.searchSuggestions.isNotEmpty()) {
            MusicSearchSuggestionsList(
                suggestions = viewModel.searchSuggestions,
                onSelect = { suggestion ->
                    viewModel.onSearchQueryChanged(suggestion, immediate = true)
                    focusManager.clearFocus()
                }
            )
        }

        if (viewModel.searchQuery.isNotBlank()) {
            MusicFilterRow(filters, viewModel.searchFilter) { viewModel.searchFilter = it }
        }

        LazyColumn(contentPadding = PaddingValues(top = 6.dp, bottom = bottomPadding), modifier = Modifier.fillMaxSize()) {
            if (viewModel.searchQuery.isBlank()) {
                if (recentMusic.isNotEmpty()) {
                    item(key = "music_recent_search_hdr") {
                        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Recent searches", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { viewModel.clearRecentMusicSearches() }) { Text("Clear", color = TextSecondary, fontSize = 12.sp) }
                        }
                    }
                    items(recentMusic, key = { "rs_${it.normalized}" }) { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.onSearchQueryChanged(entry.term, immediate = true) }.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.History, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(entry.term, color = TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { viewModel.removeRecentMusicSearch(entry.term) }, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Remove", tint = TextSecondary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                } else {
                    item(key = "music_search_empty") {
                        Column(modifier = Modifier.fillMaxWidth().padding(top = 72.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(10.dp))
                            Text("Search songs, artists, albums, playlists or live radio.", color = TextSecondary, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                if (!useInlineSearchField && viewModel.searchSuggestions.isNotEmpty()) {
                    item(key = "search_suggestions_inline") {
                        MusicSearchSuggestionsList(
                            suggestions = viewModel.searchSuggestions,
                            onSelect = { suggestion ->
                                viewModel.onSearchQueryChanged(suggestion, immediate = true)
                                focusManager.clearFocus()
                            }
                        )
                    }
                }
                val usedSuggestion = viewModel.searchSuggestionUsed
                if (!usedSuggestion.isNullOrBlank()) {
                    item(key = "search_suggestion_used") {
                        Text(
                            text = "Showing results for \"$usedSuggestion\"",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }
                if (localMatches.isNotEmpty() && viewModel.searchFilter in setOf("All", "Songs")) {
                    item(key = "local_hdr") { SectionHeader("Downloaded on device") }
                    items(localMatches, key = { "loc_${it.stableKey}" }) { tr ->
                        MusicSongRow(
                            track = tr,
                            isCurrent = currentTrack?.stableKey == tr.stableKey,
                            isPlaying = isPlaying,
                            isDownloaded = true,
                            onPlay = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Offline library") },
                            onMore = { menuTrack = tr }
                        )
                    }
                }
                if (viewModel.isSearching) {
                    item(key = "search_loading") {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = BrandMusicGreen, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                        }
                    }
                }
                // Section order: respects "Show YouTube Music results first" setting (default: JioSaavn first).
                // Each shows 7 rows on "All" with working "See all", followed by Remixes & Videos, Artists, Albums, Playlists, Radio, Podcasts.
                val ytFirst = MusicPreferences.youtubeResultsFirst
                val orderedProviders = if (ytFirst) listOf("yt", "saavn") else listOf("saavn", "yt")
                orderedProviders.forEach { providerKey ->
                    if (providerKey == "saavn") {
                        if (viewModel.searchFilter in setOf("All", "Songs", "JioSaavn") && viewModel.searchSongs.isNotEmpty()) {
                            item(key = "saavn_songs_hdr") {
                                SearchSectionHeader(
                                    title = "JioSaavn Songs",
                                    showSeeAll = viewModel.searchFilter == "All" && viewModel.searchSongs.size > 7,
                                    onSeeAll = { viewModel.searchFilter = "JioSaavn" }
                                )
                            }
                            val list = if (viewModel.searchFilter == "All") viewModel.searchSongs.take(7) else viewModel.searchSongs
                            items(list, key = { "s_${it.stableKey}" }) { tr ->
                                MusicSongRow(
                                    track = tr,
                                    isCurrent = currentTrack?.stableKey == tr.stableKey,
                                    isPlaying = isPlaying,
                                    isDownloaded = tr.stableKey in downloadedKeys,
                                    onPlay = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Search · JioSaavn") },
                                    onMore = { menuTrack = tr }
                                )
                            }
                        }
                    } else {
                        if (viewModel.searchFilter in setOf("All", "Songs", "YouTube Music") && viewModel.searchStream.isNotEmpty()) {
                            item(key = "yt_songs_hdr") {
                                SearchSectionHeader(
                                    title = "YouTube Music Songs",
                                    showSeeAll = viewModel.searchFilter == "All" && (viewModel.searchStream.size > 7 || viewModel.searchRemixes.isNotEmpty()),
                                    onSeeAll = { viewModel.searchFilter = "YouTube Music" }
                                )
                            }
                            val list = if (viewModel.searchFilter == "All") viewModel.searchStream.take(7) else viewModel.searchStream
                            items(list, key = { "yt_${it.stableKey}" }) { tr ->
                                MusicSongRow(
                                    track = tr,
                                    isCurrent = currentTrack?.stableKey == tr.stableKey,
                                    isPlaying = isPlaying,
                                    isDownloaded = tr.stableKey in downloadedKeys,
                                    onPlay = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Search · YouTube Music") },
                                    onMore = { menuTrack = tr }
                                )
                            }
                        }
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Songs", "YouTube Music", "Remixes") && viewModel.searchRemixes.isNotEmpty()) {
                    item(key = "yt_remixes_hdr") {
                        SearchSectionHeader(
                            title = "Remixes & Videos",
                            showSeeAll = viewModel.searchFilter == "All" && viewModel.searchRemixes.size > 7,
                            onSeeAll = { viewModel.searchFilter = "Remixes" }
                        )
                    }
                    val list = if (viewModel.searchFilter == "All") viewModel.searchRemixes.take(7) else viewModel.searchRemixes
                    items(list, key = { "ytr_${it.stableKey}" }) { tr ->
                        MusicSongRow(
                            track = tr,
                            isCurrent = currentTrack?.stableKey == tr.stableKey,
                            isPlaying = isPlaying,
                            isDownloaded = tr.stableKey in downloadedKeys,
                            onPlay = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Search · Remixes") },
                            onMore = { menuTrack = tr }
                        )
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Artists") && viewModel.searchArtists.isNotEmpty()) {
                    item(key = "artists_hdr") { SectionHeader("Artists") }
                    item(key = "artists_rail") {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(viewModel.searchArtists, key = { it.stableKey }) { artist ->
                                Column(modifier = Modifier.width(88.dp).clickable { viewModel.openArtist(artist) }, horizontalAlignment = Alignment.CenterHorizontally) {
                                    MusicArtwork(url = artist.artworkUrl, fallbackLabel = artist.name, size = 76.dp, shape = CircleShape, targetPx = MusicArtworkUrls.CARD_ART_PX)
                                    Spacer(Modifier.height(6.dp))
                                    Text(artist.name, color = TextPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Albums") && viewModel.searchAlbums.isNotEmpty()) {
                    item(key = "albums_hdr") { SectionHeader("Albums") }
                    item(key = "albums_rail") {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(viewModel.searchAlbums, key = { it.stableKey }) { al ->
                                SquareMusicCard(al.title, al.subtitle.ifBlank { al.year }, al.artworkUrl, onClick = { viewModel.openPlaylistOrAlbum(al) }, onLongClick = { menuCollection = al })
                            }
                        }
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Playlists") && viewModel.searchPlaylists.isNotEmpty()) {
                    item(key = "pl_hdr") { SectionHeader("Playlists") }
                    item(key = "pl_rail") {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(viewModel.searchPlaylists, key = { it.stableKey }) { pl ->
                                SquareMusicCard(pl.title, pl.subtitle, pl.artworkUrl, onClick = { viewModel.openPlaylistOrAlbum(pl) }, onLongClick = { menuCollection = pl })
                            }
                        }
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Radio") && viewModel.searchStations.isNotEmpty()) {
                    item(key = "radio_hdr") { SectionHeader("Live Radio") }
                    items(viewModel.searchStations, key = { "st_${it.stationUuid}" }) { st ->
                        RadioStationRow(
                            station = st,
                            isCurrent = currentTrack?.radioStationUuid == st.stationUuid,
                            isPlaying = isPlaying && currentTrack?.radioStationUuid == st.stationUuid,
                            onPlayStop = {
                                if (currentTrack?.radioStationUuid == st.stationUuid && isPlaying) MusicPlayerController.stop(context)
                                else MusicPlayerController.playStation(context, st)
                            },
                            onMore = { menuStation = st }
                        )
                    }
                }
                if (viewModel.searchFilter == "Podcasts") {
                    item(key = "podcasts_pending") {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Podcasts have their own page. Open Radio, then tap Podcasts to search and play free podcasts, or search for songs, artists and albums here.", color = TextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
                if (viewModel.searchFilter in setOf("All", "Songs", "JioSaavn", "YouTube Music") && !viewModel.isSearching &&
                    (viewModel.searchSongs.isNotEmpty() || viewModel.searchStream.isNotEmpty()) &&
                    (viewModel.hasMoreSearch || viewModel.isLoadingMoreSearch)
                ) {
                    item(key = "search_load_more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (viewModel.isLoadingMoreSearch) {
                                CircularProgressIndicator(
                                    color = BrandMusicGreen,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.loadMoreSearchResults() },
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Text("Load more", color = AccentContent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
                if (!viewModel.isSearching && viewModel.searchError != null && localMatches.isEmpty() && viewModel.searchFilter != "Podcasts") {
                    item(key = "search_err") {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (viewModel.searchErrorIsNetwork) {
                                Icon(Icons.Filled.WifiOff, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(34.dp))
                                Spacer(Modifier.height(10.dp))
                            }
                            Text(viewModel.searchError.orEmpty(), color = TextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
                            TextButton(onClick = { viewModel.onSearchQueryChanged(viewModel.searchQuery, immediate = true) }) { Text("Retry", color = BrandMusicGreen) }
                        }
                    }
                }
            }
        }
    }

    menuTrack?.let { tr ->
        MusicTrackMenuSheet(
            track = tr,
            viewModel = viewModel,
            onDismiss = { menuTrack = null },
            onOpenLyrics = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Search"); onOpenFullPlayer() },
            onOpenKaraoke = { MusicPlayerController.playTrack(context, tr, listOf(tr), "Search"); onOpenKaraoke() },
            onOpenEqualizer = onOpenEqualizer,
            onOpenArtist = { viewModel.openArtistById(tr.artistId, tr.artist, tr.source) },
            onOpenAlbum = { viewModel.openAlbumById(tr.albumId, tr.album, tr.artworkUrl, tr.source) }
        )
    }

    menuStation?.let { st ->
        RadioStationMenuSheet(station = st, viewModel = viewModel, onDismiss = { menuStation = null })
    }

    menuCollection?.let { pl ->
        MusicCollectionMenuSheet(playlist = pl, viewModel = viewModel, onDismiss = { menuCollection = null })
    }
}

@Composable
private fun MusicSearchSuggestionsList(
    suggestions: List<String>,
    onSelect: (String) -> Unit
) {
    val shape = RoundedCornerShape(if (Appearance.isLegacy) 8.dp else 14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(Appearance.palette.surface.copy(alpha = if (Appearance.resolvedDark) 0.92f else 0.98f))
            .border(0.75.dp, Appearance.palette.outline.copy(alpha = 0.55f), shape)
    ) {
        suggestions.take(5).forEachIndexed { idx, suggestion ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(suggestion) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = suggestion,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            if (idx < suggestions.take(5).lastIndex) {
                HorizontalDivider(
                    color = Appearance.palette.outline.copy(alpha = 0.25f),
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
        }
    }
}
