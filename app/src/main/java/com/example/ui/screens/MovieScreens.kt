package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.local.historyProvider
import com.example.data.local.savedProvider
import com.example.data.local.stripProviderPrefix
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.ui.components.BufferingMorphIndicator
import com.example.ui.components.CineVaultMorphLoader
import com.example.ui.components.GlassDensity
import com.example.ui.components.LiquidDots
import com.example.ui.components.LiquidFilterChip
import com.example.ui.components.LiquidGlassButton
import com.example.ui.components.LiquidGlassSecondaryButton
import com.example.ui.components.LiquidGlassSurfaceButton
import com.example.ui.components.EpisodeSearchField
import com.example.ui.components.liquidGlass
import com.example.seasonal.ChristmasGreetingDialog
import com.example.seasonal.SeasonalBrandLogo
import com.example.seasonal.SeasonalFeatureController
import com.example.seasonal.SeasonalNavSanta
import com.example.seasonal.SeasonalSnowLayer
import com.example.ui.glass.CineBackdrop
import com.example.ui.glass.CineGlassHighlight
import com.example.ui.glass.CineGlassShadow
import com.example.ui.glass.LocalGlassBackdrop
import com.example.ui.glass.LocalGlassTier
import com.example.ui.glass.cineBackdropLayer
import com.example.ui.glass.drawCineGlass
import com.example.ui.glass.rememberCineLayerBackdrop
import androidx.compose.ui.unit.DpOffset
import com.example.ui.theme.*
import com.example.ui.viewmodel.MovieViewModel
import com.example.util.EpisodeSearch
import com.example.util.SubtitlePreference
import com.example.data.download.DownloadQueue
import com.example.ui.viewmodel.ActiveDownload
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.net.Uri
import android.content.Intent
import com.example.R
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.input.PasswordVisualTransformation
import android.widget.Toast
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt


object PosterDownloadTracker {
    val downloadingOrDownloadedShows: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun shouldDownload(showPrefix: String): Boolean {
        if (showPrefix.isBlank()) return false
        return downloadingOrDownloadedShows.add(showPrefix)
    }

    fun markFailed(showPrefix: String) {
        downloadingOrDownloadedShows.remove(showPrefix)
    }
}

/**
 * Turns a Media3 failure into something a user can act on. The HTTP status is read
 * from the cause chain because ERROR_CODE_IO_BAD_HTTP_STATUS alone cannot tell an
 * expired token (403) from a removed title (404).
 */
private fun describePlayerError(error: androidx.media3.common.PlaybackException): String {
    var cause: Throwable? = error.cause
    var httpStatus = -1
    while (cause != null) {
        if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            httpStatus = cause.responseCode
            break
        }
        cause = cause.cause
    }
    if (httpStatus != -1) {
        return when (httpStatus) {
            401, 403 -> "The source rejected this session (HTTP $httpStatus). The link may have expired — retry to refresh it."
            404, 410 -> "This video is no longer available from the source (HTTP $httpStatus)."
            416 -> "The source could not serve the requested part of this video (HTTP 416)."
            in 500..599 -> "The source server is temporarily unavailable (HTTP $httpStatus). Try again shortly."
            else -> "The source refused the request (HTTP $httpStatus)."
        }
    }
    return when (error.errorCode) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            "The network connection failed. Check the connection and retry."
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "The video file could not be read. It may have been moved or deleted."
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ->
            "This device could not start a decoder for this video. Try another quality or switch the decoder to Software in playback settings."
        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ->
            "The audio track could not be started on this device. Try another audio track."
        androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
            "The stream uses a format this device cannot parse. Try another quality or stream."
        androidx.media3.common.PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ->
            "The protected stream could not be decrypted."
        else -> error.localizedMessage ?: "Playback failed (${error.errorCodeName})."
    }
}

/**
 * Single source of truth for the providers surfaced by the compact Home header
 * switcher. Adding a future provider only needs a new entry here (and a matching
 * branch in [MovieViewModel.switchProvider]).
 */
internal data class ProviderChip(
    val id: String,
    val label: String,
    @androidx.annotation.DrawableRes val iconRes: Int
)

internal val homeProviderChips: List<ProviderChip> = listOf(
    ProviderChip(
        id = com.example.data.preferences.PreferencesManager.PROVIDER_MOVIEBOX,
        label = "MovieBox",
        iconRes = R.drawable.ic_provider_moviebox
    ),
    ProviderChip(
        id = com.example.data.preferences.PreferencesManager.PROVIDER_ANIFAM,
        label = "AniFam",
        iconRes = R.drawable.ic_provider_anifam
    ),
    ProviderChip(
        id = com.example.data.preferences.PreferencesManager.PROVIDER_CASTLE,
        label = "CASTLE",
        iconRes = R.drawable.ic_provider_castle
    )
)

/**
 * Compact Liquid-Glass provider capsule for the Home header:
 * `CineVault            [ MovieBox v ]`.
 *
 * Tapping it opens a small dropdown listing every provider with its icon and a
 * checkmark on the active one. Selecting a provider delegates to
 * [MovieViewModel.switchProvider], which persists the choice, invalidates any
 * in-flight dashboard response and reloads the Home feed immediately.
 */
@Composable
internal fun ProviderSwitchCapsule(
    viewModel: com.example.ui.viewmodel.MovieViewModel,
    backdrop: CineBackdrop = LocalGlassBackdrop.current
) {
    var expanded by remember { mutableStateOf(false) }
    val active = homeProviderChips.firstOrNull { it.id == viewModel.activeProvider }
        ?: homeProviderChips.first()

    val flatStyle = Appearance.isMinimal || Appearance.isLegacy
    val pillShape = if (Appearance.isLegacy) RoundedCornerShape(8.dp) else CircleShape
    val dark = Appearance.resolvedDark
    val tier = LocalGlassTier.current
    val providerTint = if (dark) {
        Color(0xFF171821).copy(alpha = GlassDensity.PROVIDER_DARK)
    } else {
        Color.White.copy(alpha = GlassDensity.PROVIDER_LIGHT)
    }
    Box {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .then(
                    if (flatStyle) {
                        Modifier
                            .clip(pillShape)
                            .background(Appearance.palette.surfaceElevated)
                            .border(0.75.dp, Appearance.palette.outline.copy(alpha = 0.7f), pillShape)
                    } else {
                        Modifier.drawCineGlass(
                            backdrop = backdrop,
                            shape = { CircleShape },
                            tier = tier,
                            effects = { d ->
                                with(d) {
                                    blurRadiusPx = 4.dp.toPx()
                                    refractionHeightPx = 9.dp.toPx()
                                    refractionAmountPx = 11.dp.toPx()
                                    depthEffect = true
                                    magnification = 0.03f
                                    saturation = 1.06f
                                }
                            },
                            highlight = {
                                CineGlassHighlight(
                                    width = 0.85.dp,
                                    blurRadius = 0.35.dp,
                                    alpha = if (dark) 0.48f else 0.68f,
                                    color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                    angleDegrees = 90f,
                                    falloff = 1.8f
                                )
                            },
                            shadow = null,
                            onDrawSurface = { drawRect(providerTint) },
                            fallbackSurfaceColor = providerTint.copy(alpha = if (dark) 0.72f else 0.82f),
                            fallbackBorderColor = if (dark) Color.White.copy(alpha = 0.16f) else Appearance.palette.outline
                        )
                    }
                )
                .clip(pillShape)
                .clickable { expanded = true }
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(active.iconRes),
                contentDescription = active.label,
                modifier = Modifier
                    .size(16.dp)
                    .clip(RoundedCornerShape(4.dp)),
                contentScale = ContentScale.Fit
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = active.label,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "Switch provider",
                tint = TextSecondary,
                modifier = Modifier.size(15.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = Appearance.palette.surface.copy(alpha = 0.94f),
            tonalElevation = 0.dp,
            shadowElevation = 6.dp
        ) {
            homeProviderChips.forEach { chip ->
                val selected = chip.id == viewModel.activeProvider
                DropdownMenuItem(
                    text = {
                        Text(
                            text = chip.label,
                            color = if (selected) TextPrimary else TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    leadingIcon = {
                        Image(
                            painter = painterResource(chip.iconRes),
                            contentDescription = null,
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(5.dp)),
                            contentScale = ContentScale.Fit
                        )
                    },
                    trailingIcon = {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Active",
                                tint = CinematicRed,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        if (!selected) viewModel.switchProvider(chip.id)
                    }
                )
            }
        }
    }
}

/**
 * Independent Music catalog selector.
 * Never shows MovieBox or cinema providers inside CineMusic mode.
 */
@Composable
internal fun MusicCatalogSwitchCapsule(
    musicViewModel: com.example.ui.viewmodel.MusicViewModel,
    backdrop: CineBackdrop = LocalGlassBackdrop.current
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val active = com.example.music.MusicPreferences.catalogChoice
    val flatStyle = Appearance.isMinimal || Appearance.isLegacy
    val pillShape = if (Appearance.isLegacy) RoundedCornerShape(8.dp) else CircleShape
    val dark = Appearance.resolvedDark
    val tier = LocalGlassTier.current
    val tint = if (dark) {
        Color(0xFF171821).copy(alpha = GlassDensity.PROVIDER_DARK)
    } else {
        Color.White.copy(alpha = GlassDensity.PROVIDER_LIGHT)
    }

    Box {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .then(
                    if (flatStyle) {
                        Modifier
                            .clip(pillShape)
                            .background(Appearance.palette.surfaceElevated)
                            .border(0.75.dp, Appearance.palette.outline.copy(alpha = 0.7f), pillShape)
                    } else {
                        Modifier.drawCineGlass(
                            backdrop = backdrop,
                            shape = { CircleShape },
                            tier = tier,
                            effects = { d ->
                                with(d) {
                                    blurRadiusPx = 4.dp.toPx()
                                    refractionHeightPx = 9.dp.toPx()
                                    refractionAmountPx = 11.dp.toPx()
                                    depthEffect = true
                                    magnification = 0.03f
                                    saturation = 1.06f
                                }
                            },
                            highlight = {
                                CineGlassHighlight(
                                    width = 0.85.dp,
                                    blurRadius = 0.35.dp,
                                    alpha = if (dark) 0.48f else 0.68f,
                                    color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                    angleDegrees = 90f,
                                    falloff = 1.8f
                                )
                            },
                            shadow = null,
                            onDrawSurface = { drawRect(tint) },
                            fallbackSurfaceColor = tint.copy(alpha = if (dark) 0.72f else 0.82f),
                            fallbackBorderColor = if (dark) Color.White.copy(alpha = 0.16f) else Appearance.palette.outline
                        )
                    }
                )
                .clip(pillShape)
                .clickable { expanded = true }
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (active == com.example.data.model.MusicCatalogChoice.OFFLINE) "Offline" else "Sources",
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "Select music sources",
                tint = TextSecondary,
                modifier = Modifier.size(15.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 14.dp),
            containerColor = Appearance.palette.surface.copy(alpha = 0.96f),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp
        ) {
            val isOffline = active == com.example.data.model.MusicCatalogChoice.OFFLINE
            listOf(
                Triple(com.example.data.model.MusicSource.JIOSAAVN, "Playback & downloads", com.example.R.drawable.ic_music_jiosaavn),
                Triple(com.example.data.model.MusicSource.YTMUSIC, "Discovery, search & fallback", com.example.R.drawable.ic_music_ytmusic)
            ).forEach { (source, subtitle, logoRes) ->
                val checked = !isOffline && com.example.music.MusicPreferences.isSourceEnabled(source)
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 232.dp)) {
                            androidx.compose.foundation.Image(
                                painter = painterResource(logoRes),
                                contentDescription = null,
                                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(if (Appearance.isLegacy) 4.dp else 7.dp))
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = source.displayName,
                                    color = if (checked) TextPrimary else TextSecondary,
                                    fontSize = 14.sp,
                                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    if (isOffline) "Offline mode is on" else subtitle,
                                    color = TextSecondary.copy(alpha = 0.88f),
                                    fontSize = 11.sp
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(if (checked) AccentContent else Color.Transparent)
                                    .border(1.5.dp, if (checked) AccentContent else TextSecondary.copy(alpha = 0.7f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (checked) {
                                    Icon(Icons.Filled.Check, contentDescription = "Enabled", tint = Appearance.onAccent, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    },
                    onClick = {
                        val next = !checked
                        com.example.music.MusicPreferences.setSourceEnabled(source, next)
                        musicViewModel.loadHomeIfNeeded(force = true)
                    }
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .height(1.dp)
                    .background(Appearance.palette.outline.copy(alpha = 0.4f))
            )
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 232.dp)) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(if (Appearance.isLegacy) 4.dp else 7.dp))
                                .background(Appearance.palette.surfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.WifiOff, contentDescription = null, tint = if (isOffline) AccentContent else TextSecondary, modifier = Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline Only",
                                color = if (isOffline) TextPrimary else TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = if (isOffline) FontWeight.SemiBold else FontWeight.Normal
                            )
                            Text("Use downloaded music", color = TextSecondary.copy(alpha = 0.88f), fontSize = 11.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(if (isOffline) AccentContent else Color.Transparent)
                                .border(1.5.dp, if (isOffline) AccentContent else TextSecondary.copy(alpha = 0.7f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isOffline) {
                                Icon(Icons.Filled.Check, contentDescription = "Active", tint = Appearance.onAccent, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                },
                onClick = {
                    expanded = false
                    com.example.music.MusicPreferences.setOfflineOnly(!isOffline)
                    musicViewModel.loadHomeIfNeeded(force = true)
                }
            )
        }
    }
}

fun loadMediaOnCast(
    castSession: com.google.android.gms.cast.framework.CastSession?,
    streamUrl: String,
    subject: MovieSubject,
    viewModel: com.example.ui.viewmodel.MovieViewModel,
    context: android.content.Context? = null
) {
    if (castSession == null || !castSession.isConnected || streamUrl.isEmpty()) return
    try {
        val remoteMediaClient = castSession.remoteMediaClient ?: return

        val isAniFam = viewModel.isAniFam ||
                streamUrl.contains("zokoanime", ignoreCase = true) ||
                streamUrl.contains("dramahot", ignoreCase = true) ||
                streamUrl.contains("megaplay", ignoreCase = true) ||
                streamUrl.contains("shiora", ignoreCase = true) ||
                streamUrl.contains("embermeadow", ignoreCase = true) ||
                streamUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                streamUrl.contains("anipixcdn", ignoreCase = true)

        val streamToCast = if (isAniFam) {
            viewModel.selectedStream ?: viewModel.playInfo?.streamList?.firstOrNull()
        } else {
            val availableStreams = viewModel.playInfo?.streamList ?: emptyList()
            availableStreams.find { s ->
                val u = s.url.lowercase()
                u.isNotEmpty() && !u.contains("b164fbfb43477929") && !u.contains("/h265/") && !u.contains("h265") && !u.contains("hevc")
            } ?: viewModel.selectedStream
        }

        val rawTargetUrl = streamToCast?.url?.ifEmpty { streamUrl } ?: streamUrl
        val targetCookie = streamToCast?.cookie ?: viewModel.selectedStream?.cookie ?: ""

        val effectiveIsAniFam = isAniFam ||
                rawTargetUrl.contains("zokoanime", ignoreCase = true) ||
                rawTargetUrl.contains("dramahot", ignoreCase = true) ||
                rawTargetUrl.contains("megaplay", ignoreCase = true) ||
                rawTargetUrl.contains("shiora", ignoreCase = true) ||
                rawTargetUrl.contains("embermeadow", ignoreCase = true) ||
                rawTargetUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                rawTargetUrl.contains("anipixcdn", ignoreCase = true)

        // Resolve phone's LAN IP address for Cast receiver
        val wifiIp = com.example.cast.CastForegroundService.getWifiIpAddress()
        val castUrl = if (wifiIp != "127.0.0.1") {
            val encodedTarget = java.net.URLEncoder.encode(rawTargetUrl, "UTF-8")
            val encodedCookie = java.net.URLEncoder.encode(targetCookie, "UTF-8")
            val aniFamParam = if (effectiveIsAniFam) "&isAniFam=true" else ""
            "http://$wifiIp:3000/cast-proxy?url=$encodedTarget&cookie=$encodedCookie$aniFamParam"
        } else {
            rawTargetUrl
        }

        // If media is already loaded for this url, don't reload
        val currentMedia = remoteMediaClient.mediaInfo
        if (currentMedia?.contentId == castUrl || currentMedia?.contentUrl == castUrl ||
            currentMedia?.contentId == rawTargetUrl || currentMedia?.contentUrl == rawTargetUrl) {
            return
        }

        val movieMetadata = com.google.android.gms.cast.MediaMetadata(
            if (subject.isTvShow) com.google.android.gms.cast.MediaMetadata.MEDIA_TYPE_TV_SHOW
            else com.google.android.gms.cast.MediaMetadata.MEDIA_TYPE_MOVIE
        ).apply {
            val title = if (subject.isTvShow) {
                "${subject.name} - S${viewModel.selectedSeason}E${viewModel.currentEpisode?.episodeNumber ?: 1}"
            } else {
                subject.name
            }
            putString(com.google.android.gms.cast.MediaMetadata.KEY_TITLE, title)
            if (subject.isTvShow) {
                putString(com.google.android.gms.cast.MediaMetadata.KEY_SERIES_TITLE, subject.name)
                putInt(com.google.android.gms.cast.MediaMetadata.KEY_SEASON_NUMBER, viewModel.selectedSeason)
                putInt(com.google.android.gms.cast.MediaMetadata.KEY_EPISODE_NUMBER, viewModel.currentEpisode?.episodeNumber ?: 1)
            }
            if (subject.poster.isNotEmpty()) {
                addImage(com.google.android.gms.common.images.WebImage(android.net.Uri.parse(subject.poster)))
            }
        }

        val isM3u8 = rawTargetUrl.contains(".m3u8", ignoreCase = true)
        val isHevc = rawTargetUrl.contains("/h265/", ignoreCase = true) || rawTargetUrl.contains("hevc", ignoreCase = true)
        val mimeType = when {
            isM3u8 -> "application/x-mpegURL"
            isHevc -> "video/mp4; codecs=\"hev1.1.6.L93.B0, mp4a.40.2\""
            else -> "video/mp4"
        }

        val receiverCaptions = viewModel.playInfo?.subTitleList.orEmpty().distinctBy { it.url }.filter {
            it.url.startsWith("https://", true) && (it.format.equals("vtt", true) || Uri.parse(it.url).path.orEmpty().endsWith(".vtt", true))
        }.mapIndexed { index, item ->
            com.google.android.gms.cast.MediaTrack.Builder(index + 1L, com.google.android.gms.cast.MediaTrack.TYPE_TEXT)
                .setSubtype(com.google.android.gms.cast.MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(item.url).setContentType("text/vtt").setName(item.language)
                .setLanguage(SubtitlePreference.languageTag(item.language) ?: "und").build()
        }
        val mediaInfo = com.google.android.gms.cast.MediaInfo.Builder(castUrl)
            .setStreamType(com.google.android.gms.cast.MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(mimeType)
            .setMetadata(movieMetadata)
            .setMediaTracks(receiverCaptions)
            .build()

        val startPosition = viewModel.playbackProgressMs.coerceAtLeast(0L)
        val loadOptions = com.google.android.gms.cast.MediaLoadOptions.Builder()
            .setAutoplay(true)
            .apply {
                val chosen = receiverCaptions.firstOrNull { it.contentId == viewModel.selectedSubtitle?.url }
                if (!viewModel.subtitlesOff && chosen != null) setActiveTrackIds(longArrayOf(chosen.id))
            }
            .setPlayPosition(startPosition)
            .build()

        val mediaTitle = if (subject.isTvShow) "${subject.name} S${viewModel.selectedSeason}E${viewModel.currentEpisode?.episodeNumber ?: 1}" else subject.name
        if (context != null) {
            com.example.cast.CastForegroundService.start(context, mediaTitle)
        }

        android.util.Log.i("MovieScreens", "Loading media on Cast: mimeType=$mimeType pos=$startPosition")
        val pendingResult = remoteMediaClient.load(mediaInfo, loadOptions)
        pendingResult.setResultCallback { result ->
            if (result.status.isSuccess) {
                android.util.Log.i("MovieScreens", "Cast media load command acknowledged successfully")
                if (context != null) {
                    com.example.cast.CastForegroundService.start(context, mediaTitle)
                }
            } else {
                android.util.Log.w("MovieScreens", "Cast media load rejected: ${result.status.statusCode} ${result.status.statusMessage}")
            }
        }

        // Pause local player since TV is now playing
        viewModel.isPlaying = false
    } catch (e: Exception) {
        android.util.Log.e("MovieScreens", "Failed to cast media to TV", e)
    }
}

object VideoCacheManager {
    @Volatile
    private var simpleCache: androidx.media3.datasource.cache.SimpleCache? = null

    @Synchronized
    fun getCache(context: android.content.Context): androidx.media3.datasource.cache.SimpleCache {
        if (simpleCache == null) {
            val cacheDir = java.io.File(context.cacheDir, "media_video_cache")
            val evictor = androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(300L * 1024 * 1024) // 300MB fast LRU disk cache
            val databaseProvider = androidx.media3.database.StandaloneDatabaseProvider(context)
            simpleCache = androidx.media3.datasource.cache.SimpleCache(cacheDir, evictor, databaseProvider)
        }
        return simpleCache!!
    }

    /**
     * Token-agnostic cache key matching MovieBox's w.h0(url).
     * Extracts only scheme + authority + path, stripping signed token queries (?Expires, ?Signature, ?sign, ?t).
     * Guarantees 100% cache hits even across session token renewals.
     */
    fun getCacheKey(uri: android.net.Uri): String {
        val path = uri.path ?: ""
        return if (uri.scheme != null && uri.authority != null && path.isNotEmpty()) {
            "${uri.scheme}://${uri.authority}$path"
        } else {
            uri.toString()
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun MovieBoxApp(viewModel: MovieViewModel) {
    // The startup intro (CineVaultStartupIntro, hosted in MainActivity) is now the
    // single launch surface. The old in-app SplashScreen gate is intentionally not
    // used: it held the UI for a fixed minimum and would have been a second splash
    // stacked behind the intro.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        MainContent(viewModel)
    }
}

@Composable
fun LockoutScreen(viewModel: MovieViewModel) {
    var passwordInput by remember { mutableStateOf("") }
    var loginError by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ObsidianCard,
                        ObsidianDark
                    )
                )
            )
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Earth/Globe Icon that represents geofencing
            Icon(
                imageVector = Icons.Filled.PublicOff,
                contentDescription = "Geofenced",
                tint = CinematicRed,
                modifier = Modifier
                    .size(96.dp)
                    .padding(bottom = 16.dp)
            )

            Text(
                text = "Service Restriction",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            // Clickable text to unlock developer mode
            Text(
                text = "This application is not available in your current region.",
                fontSize = 15.sp,
                color = TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .clickable(onClick = {
                        viewModel.passwordAttempts++
                        if (viewModel.passwordAttempts >= 10) {
                            viewModel.showPasswordDialog = true
                        }
                    })
                    .testTag("lockout_message")
            )

            Spacer(modifier = Modifier.height(40.dp))

            // User friendly help block for development environments
            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "STUDIO EMULATOR MODE ACTIVE",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentContent,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "To bypass geographic carrier restrictions, tap the message above 10 times and enter security access key or use the Auto-Bypass below.",
                        fontSize = 12.sp,
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = {
                            viewModel.submitDeveloperPassword("or666")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auto_bypass_button")
                    ) {
                        Icon(Icons.Filled.Terminal, contentDescription = "Bypass", modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Auto-Bypass Lockout", fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }

        // Lab password popup dialog
        if (viewModel.showPasswordDialog) {
            AlertDialog(
                onDismissRequest = { viewModel.showPasswordDialog = false },
                title = { Text("Laboratory Security Gateway", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        Text("Enter decryption or bypass developer credentials:", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            label = { Text("Gateway Key") },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                                focusedBorderColor = CinematicRed,
                                unfocusedBorderColor = TextSecondary
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("password_input")
                        )
                        if (loginError) {
                            Text("Invalid security key. Hint: 'or666'", color = AccentContent, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val success = viewModel.submitDeveloperPassword(passwordInput)
                            if (success) {
                                loginError = false
                            } else {
                                loginError = true
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
                    ) {
                        Text("Verify Key")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.showPasswordDialog = false }) {
                        Text("Cancel", color = TextSecondary)
                    }
                },
                containerColor = ObsidianCard
            )
        }
    }
}

@Composable
fun PrivacyWarningDialog(onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .wrapContentHeight(),
            shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 20.dp),
            colors = CardDefaults.cardColors(containerColor = Appearance.palette.surface),
            border = androidx.compose.foundation.BorderStroke(0.75.dp, Appearance.palette.outline.copy(alpha = 0.7f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = "Warning",
                    tint = AccentContent,
                    modifier = Modifier.size(44.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "Important notice",
                    color = TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "AniKuroi uses third-party services for your history, watchlist and profile sync. For your safety, please use a secondary email address \u2014 or use the app without signing in.",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("I understand", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun TelegramJoinDialog(
    onDismiss: () -> Unit,
    telegramUrl: String = "https://t.me/AnimeVerse_Hindi_HD"
) {
    val context = LocalContext.current

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .wrapContentHeight(),
            shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 20.dp),
            colors = CardDefaults.cardColors(containerColor = Appearance.palette.surface),
            border = androidx.compose.foundation.BorderStroke(0.75.dp, Appearance.palette.outline.copy(alpha = 0.7f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Text-only AniKuroi brand mark; do not show the previous CV artwork.
                Text(
                    text = "AniKuroi",
                    color = TextPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    letterSpacing = (-0.8).sp
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Title
                Text(
                    text = buildAnnotatedString {
                        append("Ani")
                        withStyle(SpanStyle(color = AccentContent)) {
                            append("Kuroi")
                        }
                        append(" Community")
                    },
                    color = TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Subtitle / Description
                Text(
                    text = "Join the AniKuroi community \u2014 get updates, share suggestions, and hear about new features first.",
                    color = TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Action Button: Join Telegram
                Button(
                    onClick = {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(telegramUrl))
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            Toast.makeText(context, "Could not open Telegram: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(
                            brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                                colors = listOf(CinematicRed, CrimsonRed)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                    contentPadding = PaddingValues()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = "Telegram",
                            tint = Color.White,
                            modifier = Modifier
                                .size(18.dp)
                                .rotate(-25f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Join Telegram",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Dismiss: Maybe later
                TextButton(
                    onClick = onDismiss
                ) {
                    Text(
                        text = "Maybe later",
                        color = Color(0xFF92929D),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun ForceUpdateFullScreen(
    updateInfo: com.example.ui.viewmodel.MovieViewModel.AppUpdateInfo,
    isDownloading: Boolean,
    progress: Int,
    statusText: String,
    transferLabel: String,
    isDownloadFailed: Boolean,
    onUpdateClick: () -> Unit,
    onCancelClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "AniKuroi",
                color = TextPrimary,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "Update Required to Continue",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Version ${updateInfo.latestVersionName} is now available",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = AccentContent
            )

            Spacer(modifier = Modifier.height(16.dp))

            Card(
                colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    Text(
                        text = "What's New in this update:",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = updateInfo.changelog.ifEmpty { "Critical improvements, stream playback fixes, and security updates." },
                        color = Color(0xFFB0B3B8),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            if (isDownloading) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    LinearProgressIndicator(
                        progress = { if (progress > 0) progress / 100f else 0f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = AccentContent,
                        trackColor = Color(0xFF333338)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (statusText.isNotEmpty()) "Downloading: $statusText" else "Downloading update...",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                        if (transferLabel.isNotEmpty()) {
                            Text(
                                text = transferLabel,
                                color = TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onCancelClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFF3A3B40))
                    ) {
                        Text(
                            text = "Cancel download",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else {
                LiquidGlassButton(
                    text = if (isDownloadFailed) "Retry Update" else "Update Now",
                    icon = if (isDownloadFailed) Icons.Filled.Refresh else Icons.Filled.Download,
                    onClick = onUpdateClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                )

                if (isDownloadFailed) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "The update could not be downloaded. Check your connection and try again.",
                        color = Color(0xFFE57373),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 16.sp
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Mandatory update screen intentionally has no skip/bypass action.
            }
        }
    }
}

@Composable
fun AppUpdateDialog(
    updateInfo: com.example.ui.viewmodel.MovieViewModel.AppUpdateInfo,
    isDownloading: Boolean,
    progress: Int,
    statusText: String,
    transferLabel: String,
    isDownloadFailed: Boolean,
    onUpdateClick: () -> Unit,
    onCancelClick: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading,
            usePlatformDefaultWidth = false
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1F24)),
            elevation = CardDefaults.cardElevation(defaultElevation = 14.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // App Logo / Update Icon
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .background(Color(0xFF0EA2DE).copy(alpha = 0.15f), shape = CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = "Update",
                        tint = Color(0xFF0EA2DE),
                        modifier = Modifier.size(34.dp)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "New Version Available",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "Version ${updateInfo.latestVersionName}",
                    color = AccentContent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )

                if (updateInfo.changelog.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            Text(
                                text = updateInfo.changelog,
                                color = Color(0xFFB0B3B8),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "A new update is available with improvements and fixes.",
                        color = Color(0xFFB0B3B8),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                if (isDownloading) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        LinearProgressIndicator(
                            progress = { if (progress > 0) progress / 100f else 0f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = AccentContent,
                            trackColor = Color(0xFF333338)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (statusText.isNotEmpty()) "Downloading: $statusText" else "Downloading update...",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                            if (transferLabel.isNotEmpty()) {
                                Text(
                                    text = transferLabel,
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onCancelClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, Color(0xFF3A3B40))
                        ) {
                            Text(
                                text = "Cancel download",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onUpdateClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0EA2DE))
                    ) {
                        Icon(
                            imageVector = if (isDownloadFailed) Icons.Filled.Refresh else Icons.Filled.Download,
                            contentDescription = if (isDownloadFailed) "Retry" else "Download",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isDownloadFailed) "Retry Download" else "Download & Install",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (isDownloadFailed) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "The update could not be downloaded. Check your connection and try again.",
                            color = Color(0xFFE57373),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 16.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "Later",
                            color = Color(0xFF8E8E93),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun MainContent(viewModel: MovieViewModel) {
    val musicViewModel: com.example.ui.viewmodel.MusicViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val entertainmentMode = com.example.music.EntertainmentModeStore.current
    val isMusicMode = entertainmentMode == com.example.music.EntertainmentMode.MUSIC

    var cinemaTab by rememberSaveable { mutableStateOf("home") }
    var cinemaPrevTab by rememberSaveable { mutableStateOf("home") }
    var cinemaParentTab by rememberSaveable { mutableStateOf("library") }
    var musicTab by rememberSaveable { mutableStateOf("home") }
    var musicPrevTab by rememberSaveable { mutableStateOf("home") }
    var musicParentTab by rememberSaveable { mutableStateOf("library") }
    var showMusicFullPlayer by rememberSaveable { mutableStateOf(false) }
    var showMusicEq by rememberSaveable { mutableStateOf(false) }
    var showMusicKaraoke by rememberSaveable { mutableStateOf(false) }
    var showMusicHiddenSongs by rememberSaveable { mutableStateOf(false) }
    var showMusicPersonalization by rememberSaveable { mutableStateOf(false) }
    var showMusicSettings by rememberSaveable { mutableStateOf(false) }

    val activeTab = if (isMusicMode) musicTab else cinemaTab
    fun setActiveTab(next: String) {
        if (isMusicMode) {
            if (next == "search" && musicTab != "search") musicPrevTab = musicTab
            musicTab = next
        } else {
            if (next == "search" && cinemaTab != "search") cinemaPrevTab = cinemaTab
            cinemaTab = next
        }
    }

    val updateInfo = viewModel.availableUpdateInfo
    val isForceUpdateActive = updateInfo?.isForceUpdate == true

    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("app_settings_prefs", android.content.Context.MODE_PRIVATE) }
    val lastShownMillis = remember { prefs.getLong("last_telegram_prompt_timestamp", 0L) }
    val cooldownPeriodMillis = 168L * 60 * 60 * 1000 // 168 hours (7 days)
    val shouldPromptTelegram = remember { (System.currentTimeMillis() - lastShownMillis) >= cooldownPeriodMillis }
    var showTelegramDialog by rememberSaveable { mutableStateOf(shouldPromptTelegram) }
    var lastBackPressTime by remember { mutableStateOf(0L) }

    var replaySequence by rememberSaveable { mutableIntStateOf(0) }
    var replayTerm by rememberSaveable { mutableStateOf("") }
    var ottPlatform by rememberSaveable { mutableStateOf("") }
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    val musicCurrentTrack by com.example.music.MusicPlayerController.currentTrack.collectAsState()
    val miniPlayerHidden by com.example.music.MusicPlayerController.miniPlayerHidden.collectAsState()
    val musicFallbackNotice by com.example.music.MusicDownloadEngine.fallbackNotice.collectAsState()

    LaunchedEffect(musicFallbackNotice) {
        val msg = musicFallbackNotice
        if (!msg.isNullOrBlank()) {
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            com.example.music.MusicDownloadEngine.consumeFallbackNotice()
        }
    }

    fun back() {
        if (isMusicMode) {
            musicTab = when (musicTab) {
                "search" -> musicPrevTab.ifBlank { "home" }
                "manage_categories", "customize_home", "notifications" -> "settings"
                "settings" -> musicParentTab
                else -> "home"
            }
        } else {
            cinemaTab = when (cinemaTab) {
                "search" -> cinemaPrevTab.ifBlank { "home" }
                "manage_categories", "customize_home", "notifications" -> "settings"
                "history", "watchlist", "favorites" -> cinemaParentTab
                "settings" -> cinemaParentTab
                "ott_search" -> "library"
                "livetv" -> cinemaParentTab
                else -> "home"
            }
        }
    }
    BackHandler(
        enabled = activeTab != "home" &&
            !showMusicFullPlayer &&
            !showMusicEq &&
            !showMusicKaraoke &&
            !showMusicHiddenSongs &&
            !showMusicPersonalization &&
            !showMusicSettings &&
            musicViewModel.selectedArtist == null &&
            musicViewModel.selectedPlaylist == null
    ) {
        back()
    }

    // Cancel loading stream links on back
    BackHandler(enabled = viewModel.isPlaybackLoading) {
        viewModel.cancelPlaybackRequest()
    }

    // Double-tap back on home screen to exit app safely
    BackHandler(
        enabled = activeTab == "home" &&
            !showMusicFullPlayer &&
            musicViewModel.selectedArtist == null &&
            musicViewModel.selectedPlaylist == null &&
            viewModel.selectedSubject == null &&
            viewModel.playInfo == null &&
            viewModel.playingDownloadedFile == null &&
            !viewModel.isPlaybackLoading
    ) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastBackPressTime < 2000L) {
            (context as? android.app.Activity)?.finish()
        } else {
            lastBackPressTime = currentTime
            android.widget.Toast.makeText(context, "Press back again to exit", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // Audio coordination: starting Cinema video or Live TV pauses active music/radio
    // without auto-restarting it on Back. Mode switching alone never pauses audio.
    LaunchedEffect(viewModel.playInfo != null, viewModel.playingDownloadedFile != null, viewModel.isLiveTvPlaying) {
        if (viewModel.playInfo != null || viewModel.playingDownloadedFile != null || viewModel.isLiveTvPlaying) {
            com.example.music.MusicPlayerController.pauseForCinemaPlayback()
        }
    }

    val contentBackdrop = rememberCineLayerBackdrop()
    val screenBgBackdrop = rememberCineLayerBackdrop()
    val homeListState = rememberLazyListState()
    val musicHomeListState = rememberLazyListState()
    val homeScrolled by remember(isMusicMode) {
        derivedStateOf {
            val st = if (isMusicMode) musicHomeListState else homeListState
            st.firstVisibleItemIndex > 0 || st.firstVisibleItemScrollOffset > 12
        }
    }
    val playbackActive = viewModel.playInfo != null ||
        viewModel.playingDownloadedFile != null ||
        viewModel.isLiveTvPlaying ||
        viewModel.isPlaybackLoading
    val inMusicSubOverlay = showMusicEq || showMusicKaraoke || showMusicSettings || showMusicHiddenSongs || showMusicPersonalization
    val inMusicOverlay = isMusicMode && (musicViewModel.selectedArtist != null || musicViewModel.selectedPlaylist != null)
    val showBottomNav = !playbackActive && !showMusicFullPlayer && !inMusicSubOverlay &&
        activeTab !in listOf("manage_categories", "customize_home", "notifications")
    val showHomeTopBar = activeTab == "home" && viewModel.selectedSubject == null && !playbackActive && !showMusicFullPlayer && !inMusicOverlay && !inMusicSubOverlay
    val flatStyle = Appearance.isMinimal || Appearance.isLegacy
    val showLiquidSearchDock = showBottomNav && !flatStyle && activeTab == "search" && !inMusicOverlay
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val miniPlayerVisible = musicCurrentTrack != null &&
        !miniPlayerHidden &&
        !playbackActive &&
        !showMusicFullPlayer &&
        !inMusicSubOverlay &&
        viewModel.selectedSubject == null &&
        activeTab !in listOf("manage_categories", "customize_home", "notifications") &&
        !(activeTab == "search" && imeVisible)
    val musicBottomPad = when {
        showMusicFullPlayer -> 24.dp
        miniPlayerVisible -> 168.dp
        else -> 98.dp
    }

    // Single layout owner: LiquidSearchDock applies WindowInsets.ime.union(navigationBars)
    // once; the root must NOT consumeWindowInsets(WindowInsets.ime) or descendants get 0px.
    Box(modifier = Modifier.fillMaxSize()) {
        // Non-recursive static background layer for buttons/chips inside tabs.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .cineBackdropLayer(screenBgBackdrop)
                .cineVaultScreenBackground()
        )

        // Full-bleed content layer recorded for floating glass bars.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .cineBackdropLayer(contentBackdrop)
                .then(
                    if (viewModel.isLiveTvPlaying || activeTab == "home") Modifier
                    else Modifier.statusBarsPadding()
                )
        ) {
            CompositionLocalProvider(LocalGlassBackdrop provides screenBgBackdrop) {
                holder.SaveableStateProvider("${entertainmentMode.id}:$activeTab") {
                    if (isMusicMode) {
                        when (activeTab) {
                            "home" -> com.example.ui.music.MusicHomeScreen(
                                viewModel = musicViewModel,
                                bottomPadding = musicBottomPad,
                                listState = musicHomeListState,
                                onOpenFullPlayer = { showMusicFullPlayer = true },
                                onOpenKaraoke = { showMusicKaraoke = true },
                                onOpenEqualizer = { showMusicEq = true },
                                onOpenDownloads = { setActiveTab("download") }
                            )
                            "search" -> com.example.ui.music.MusicSearchScreen(
                                viewModel = musicViewModel,
                                bottomPadding = if (showLiquidSearchDock && imeVisible) 88.dp else if (flatStyle && imeVisible) 16.dp else musicBottomPad,
                                useInlineSearchField = flatStyle,
                                onOpenFullPlayer = { showMusicFullPlayer = true },
                                onOpenKaraoke = { showMusicKaraoke = true },
                                onOpenEqualizer = { showMusicEq = true }
                            )
                            "radio" -> com.example.ui.music.RadioScreen(
                                viewModel = musicViewModel,
                                bottomPadding = musicBottomPad
                            )
                            "download" -> com.example.ui.music.MusicDownloadsScreen(
                                viewModel = musicViewModel,
                                bottomPadding = musicBottomPad,
                                onBrowseMusic = { setActiveTab("home") }
                            )
                            "library" -> com.example.ui.music.MusicLibraryScreen(
                                viewModel = musicViewModel,
                                bottomPadding = musicBottomPad,
                                onOpenFullPlayer = { showMusicFullPlayer = true },
                                onOpenKaraoke = { showMusicKaraoke = true },
                                onOpenEqualizer = { showMusicEq = true },
                                onBrowseMusic = { setActiveTab("home") },
                                onOpenRadio = { setActiveTab("radio") }
                            )
                            "settings" -> com.example.ui.music.MusicSettingsSubScreen(
                                onBack = { back() },
                                onOpenEqualizer = { showMusicEq = true },
                                onOpenKaraoke = { showMusicKaraoke = true },
                                onOpenHiddenSongs = { showMusicHiddenSongs = true },
                                onOpenNotifications = { setActiveTab("notifications") },
                                onOpenPersonalization = { showMusicPersonalization = true },
                                isRootTab = true,
                                bottomPadding = musicBottomPad
                            )
                            "manage_categories" -> ManageCategoriesScreen(viewModel, onBack = { back() })
                            "customize_home" -> CustomizeHomeScreen(viewModel, onBack = { back() })
                            "notifications" -> NotificationsSettingsScreen(onBack = { back() })
                        }
                    } else {
                        when (activeTab) {
                            "home" -> HomeScreen(
                                viewModel = viewModel,
                                listState = homeListState,
                                onCustomizeHome = { cinemaParentTab = "home"; cinemaTab = "customize_home" }
                            )
                            "search" -> key(replaySequence) {
                                SearchScreen(
                                    viewModel = viewModel,
                                    initialQuery = replayTerm,
                                    useExternalQueryBar = !flatStyle
                                )
                            }
                            "livetv" -> key(replaySequence) { LiveTvScreen(viewModel, replayTerm) }
                            "ott_search" -> com.example.data.network.TmdbOttService.allPlatforms.firstOrNull { it.name == ottPlatform }?.let {
                                OttHubScreen(it, viewModel, onBack = { back() }, initialQuery = replayTerm)
                            }
                            "library" -> LibraryScreen(viewModel, { cinemaParentTab = "library"; cinemaTab = it }) { entry ->
                                replaySequence++
                                replayTerm = entry.term
                                viewModel.rememberSearch(entry.source, entry.term)
                                when {
                                    entry.source == "Live TV" -> cinemaTab = "livetv"
                                    entry.source.startsWith("OTT / ") -> { ottPlatform = entry.source.removePrefix("OTT / "); cinemaTab = "ott_search" }
                                    else -> { viewModel.switchProvider(entry.source); cinemaTab = "search" }
                                }
                            }
                            "watchlist" -> WatchlistScreen(viewModel, onBack = { back() })
                            "favorites" -> FavoritesScreen(viewModel, onBack = { back() })
                            "download" -> DownloadScreen(viewModel = viewModel, onExploreContent = { cinemaTab = "home" })
                            "settings" -> SettingsScreen(
                                viewModel,
                                onBack = { back() },
                                onNavigateToHistory = { cinemaParentTab = "settings"; cinemaTab = "history" },
                                onNavigateToWatchlist = { cinemaParentTab = "settings"; cinemaTab = "watchlist" },
                                onNavigateToManageCategories = { cinemaTab = "manage_categories" },
                                onNavigateToCustomizeHome = { cinemaTab = "customize_home" },
                                onNavigateToNotifications = { cinemaTab = "notifications" },
                                onNavigateToMusicSettings = { showMusicSettings = true }
                            )
                            "manage_categories" -> ManageCategoriesScreen(viewModel, onBack = { back() })
                            "customize_home" -> CustomizeHomeScreen(viewModel, onBack = { back() })
                            "notifications" -> NotificationsSettingsScreen(onBack = { back() })
                            "history" -> HistoryScreen(viewModel, onBack = { back() })
                        }
                    }
                }
            }

            // Issue 42: Artist / Album / Playlist overlays sit INSIDE contentBackdrop so floating
            // glass bars refract the active overlay page instead of stale underlying tabs.
            if (isMusicMode && !showMusicFullPlayer && !inMusicSubOverlay) {
                val openArtist = musicViewModel.selectedArtist
                val openPlaylist = musicViewModel.selectedPlaylist
                if (openArtist != null) {
                    com.example.ui.music.MusicArtistDetailScreen(
                        artist = openArtist,
                        viewModel = musicViewModel,
                        bottomPadding = musicBottomPad,
                        onBack = { musicViewModel.closeArtist() },
                        onOpenFullPlayer = { showMusicFullPlayer = true },
                        onOpenKaraoke = { showMusicKaraoke = true },
                        onOpenEqualizer = { showMusicEq = true }
                    )
                } else if (openPlaylist != null) {
                    com.example.ui.music.MusicAlbumPlaylistDetailScreen(
                        playlist = openPlaylist,
                        viewModel = musicViewModel,
                        bottomPadding = musicBottomPad,
                        onBack = { musicViewModel.closePlaylist() },
                        onOpenFullPlayer = { showMusicFullPlayer = true },
                        onOpenKaraoke = { showMusicKaraoke = true },
                        onOpenEqualizer = { showMusicEq = true }
                    )
                }
            }
        }

        // Adaptive floating Home header with two-way [Movie | Music] segmented switch (Issue 35).
        if (showHomeTopBar) {
            val flatHeader = Appearance.isMinimal || Appearance.isLegacy
            val palette = Appearance.palette
            val dark = Appearance.resolvedDark
            val tier = LocalGlassTier.current
            if (flatHeader) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(palette.surface)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.example.music.ModeHeaderWithSwapPill(
                            mode = entertainmentMode,
                            onSelectMode = { com.example.music.EntertainmentModeStore.setMode(context, it) },
                            fontSize = 23.sp
                        )
                        Spacer(Modifier.weight(1f))
                        if (isMusicMode) {
                            MusicCatalogSwitchCapsule(musicViewModel, backdrop = contentBackdrop)
                        } else {
                            ProviderSwitchCapsule(viewModel, backdrop = contentBackdrop)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(palette.outline)
                    )
                }
            } else {
                val headerShape = RoundedCornerShape(23.dp)
                val headerTint = if (homeScrolled) {
                    if (dark) Color(0xFF12131A).copy(alpha = GlassDensity.HEADER_SCROLLED_DARK)
                    else Color(0xFFFFFFFF).copy(alpha = GlassDensity.HEADER_SCROLLED_LIGHT)
                } else {
                    if (dark) Color(0xFF12131A).copy(alpha = GlassDensity.HEADER_DARK)
                    else Color(0xFFFFFFFF).copy(alpha = GlassDensity.HEADER_LIGHT)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .height(46.dp)
                        .drawCineGlass(
                            backdrop = contentBackdrop,
                            shape = { headerShape },
                            tier = tier,
                            effects = { d ->
                                with(d) {
                                    blurRadiusPx = (if (homeScrolled) 9.dp else 5.dp).toPx()
                                    refractionHeightPx = 12.dp.toPx()
                                    refractionAmountPx = 14.dp.toPx()
                                    depthEffect = true
                                    magnification = 0.03f
                                    saturation = if (dark) 1.14f else 1.08f
                                }
                            },
                            highlight = {
                                CineGlassHighlight(
                                    width = 0.9.dp,
                                    blurRadius = 0.45.dp,
                                    alpha = if (dark) 0.60f else 0.80f,
                                    color = Color.White.copy(alpha = if (dark) 0.26f else 0.55f),
                                    angleDegrees = 90f,
                                    falloff = 1.7f
                                )
                            },
                            shadow = {
                                CineGlassShadow(
                                    radius = if (homeScrolled) 10.dp else 6.dp,
                                    offset = DpOffset(0.dp, if (homeScrolled) 3.dp else 2.dp),
                                    color = Color.Black.copy(
                                        alpha = if (dark) {
                                            if (homeScrolled) 0.28f else 0.16f
                                        } else {
                                            if (homeScrolled) 0.14f else 0.08f
                                        }
                                    )
                                )
                            },
                            onDrawSurface = { drawRect(headerTint) },
                            fallbackSurfaceColor = palette.surface,
                            fallbackBorderColor = palette.outline
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.example.music.ModeHeaderWithSwapPill(
                            mode = entertainmentMode,
                            onSelectMode = { com.example.music.EntertainmentModeStore.setMode(context, it) },
                            fontSize = 22.sp
                        )
                        Spacer(Modifier.weight(1f))
                        if (isMusicMode) {
                            MusicCatalogSwitchCapsule(musicViewModel, backdrop = contentBackdrop)
                        } else {
                            ProviderSwitchCapsule(viewModel, backdrop = contentBackdrop)
                        }
                    }
                }
            }
        }

        // Persistent floating mini-player + bottom dock / Liquid Search dock.
        if (showBottomNav || miniPlayerVisible) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
            ) {
                if (miniPlayerVisible) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        com.example.ui.music.MusicMiniPlayer(
                            onExpand = { showMusicFullPlayer = true },
                            backdrop = contentBackdrop,
                            modifier = Modifier.padding(bottom = if (showBottomNav) 0.dp else 12.dp)
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .offset(y = (-24).dp)
                        ) {
                            SeasonalNavSanta(visible = !playbackActive)
                        }
                    }
                    if (showBottomNav && flatStyle) {
                        Spacer(Modifier.height(6.dp))
                    }
                }
                if (showLiquidSearchDock) {
                    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                    val currentQuery = if (isMusicMode) musicViewModel.searchQuery else viewModel.searchQuery
                    com.example.ui.components.LiquidSearchDock(
                        query = currentQuery,
                        placeholder = if (isMusicMode) "Search songs, artists, radio..." else "Search movies, series, anime...",
                        onQueryChange = { next ->
                            if (isMusicMode) musicViewModel.onSearchQueryChanged(next)
                            else viewModel.onSearchQueryChanged(next)
                        },
                        onSubmit = {
                            if (isMusicMode) musicViewModel.onSearchQueryChanged(currentQuery, immediate = true)
                            else viewModel.submitSearch(currentQuery)
                            focusManager.clearFocus()
                        },
                        onClear = {
                            if (isMusicMode) musicViewModel.onSearchQueryChanged("")
                            else viewModel.clearSearch()
                        },
                        onBackClick = {
                            focusManager.clearFocus()
                            back()
                        },
                        onHomeClick = {
                            focusManager.clearFocus()
                            if (isMusicMode) {
                                musicViewModel.closeArtist()
                                musicViewModel.closePlaylist()
                                musicTab = "home"
                            } else {
                                cinemaTab = "home"
                            }
                        },
                        backdrop = contentBackdrop
                    )
                } else if (showBottomNav) {
                    CapsuleNavigation(
                        active = activeTab,
                        restricted = isForceUpdateActive,
                        mode = entertainmentMode,
                        backdrop = contentBackdrop,
                        onSearchClick = {
                            if (isMusicMode) {
                                musicViewModel.closeArtist()
                                musicViewModel.closePlaylist()
                            }
                            setActiveTab("search")
                        },
                        seasonalOverlay = { SeasonalNavSanta(visible = !playbackActive && !miniPlayerVisible) },
                        navigate = { target ->
                            replayTerm = ""
                            if (isMusicMode) {
                                musicViewModel.closeArtist()
                                musicViewModel.closePlaylist()
                                if (target == "settings") musicParentTab = musicTab
                                setActiveTab(target)
                            } else {
                                if (target == "settings") cinemaParentTab = cinemaTab
                                setActiveTab(target)
                            }
                        }
                    )
                }
            }
        }

        // Full music / radio player overlay (hides dock and mini-player).
        AnimatedVisibility(
            visible = showMusicFullPlayer,
            enter = if (Appearance.animationsEnabled) slideInVertically(initialOffsetY = { it }, animationSpec = tween(260))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutVertically(targetOffsetY = { it }, animationSpec = tween(240))
                else androidx.compose.animation.ExitTransition.None
        ) {
            com.example.ui.music.MusicFullPlayerScreen(
                viewModel = musicViewModel,
                onCollapse = { showMusicFullPlayer = false },
                onOpenEqualizer = { showMusicEq = true },
                onOpenKaraoke = { showMusicKaraoke = true }
            )
        }

        // Music Settings sub-screen overlay (fallback)
        AnimatedVisibility(
            visible = showMusicSettings,
            enter = if (Appearance.animationsEnabled) slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(240))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(220))
                else androidx.compose.animation.ExitTransition.None
        ) {
            com.example.ui.music.MusicSettingsSubScreen(
                onBack = { showMusicSettings = false },
                onOpenEqualizer = { showMusicEq = true },
                onOpenKaraoke = { showMusicSettings = false; showMusicKaraoke = true },
                onOpenHiddenSongs = { showMusicHiddenSongs = true },
                onOpenNotifications = { showMusicSettings = false; setActiveTab("notifications") },
                onOpenPersonalization = { showMusicPersonalization = true }
            )
        }

        // Issue 39: Hidden Songs screen (reached directly from Music Settings -> Hidden Songs)
        AnimatedVisibility(
            visible = showMusicHiddenSongs,
            enter = if (Appearance.animationsEnabled) slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(240))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(220))
                else androidx.compose.animation.ExitTransition.None
        ) {
            com.example.ui.music.MusicHiddenSongsScreen(
                onBack = { showMusicHiddenSongs = false }
            )
        }

        // Shared Personalization overlay from Music Settings
        AnimatedVisibility(
            visible = showMusicPersonalization,
            enter = if (Appearance.animationsEnabled) slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(240))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(220))
                else androidx.compose.animation.ExitTransition.None
        ) {
            androidx.activity.compose.BackHandler { showMusicPersonalization = false }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .cineVaultScreenBackground()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showMusicPersonalization = false }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                    Text("Personalization", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    SettingsPersonalizationPage()
                }
            }
        }

        // Music 6-band Equalizer & effects overlay
        AnimatedVisibility(
            visible = showMusicEq,
            enter = if (Appearance.animationsEnabled) slideInVertically(initialOffsetY = { it }, animationSpec = tween(240))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutVertically(targetOffsetY = { it }, animationSpec = tween(220))
                else androidx.compose.animation.ExitTransition.None
        ) {
            com.example.ui.music.MusicEqAndSoundScreen(
                onBack = { showMusicEq = false }
            )
        }

        // Universal Karaoke + Experimental Vocal Remover overlay
        AnimatedVisibility(
            visible = showMusicKaraoke,
            enter = if (Appearance.animationsEnabled) slideInVertically(initialOffsetY = { it }, animationSpec = tween(240))
                else androidx.compose.animation.EnterTransition.None,
            exit = if (Appearance.animationsEnabled) slideOutVertically(targetOffsetY = { it }, animationSpec = tween(220))
                else androidx.compose.animation.ExitTransition.None
        ) {
            com.example.ui.music.MusicKaraokeScreen(
                viewModel = musicViewModel,
                onClose = { showMusicKaraoke = false }
            )
        }

        // Detail screen slide-up overlay
        AnimatedVisibility(
            visible = viewModel.selectedSubject != null,
            enter = slideInVertically(initialOffsetY = { it }, animationSpec = tween(300)),
            exit = slideOutVertically(targetOffsetY = { it }, animationSpec = tween(300))
        ) {
            DetailScreen(viewModel)
        }

        // Seasonal snowfall: hidden during all playback, loading a stream and inside the music player.
        SeasonalSnowLayer(
            visible = !playbackActive && !showMusicFullPlayer && !showMusicKaraoke,
            tabKey = activeTab,
            modifier = Modifier.fillMaxSize()
        )

        if (viewModel.playInfo != null || viewModel.isPlaybackLoading) {
            DisposableEffect(Unit) {
                val activity = context as? android.app.Activity
                val previous = activity?.requestedOrientation
                onDispose { if (previous != null) activity.requestedOrientation = previous }
            }
        }
        // Video player overlay. Hidden while a downloaded file is playing:
        // both overlays have their own gear/lock, so composing them together
        // showed two of each and played two audio tracks at once.
        AnimatedVisibility(
            visible = viewModel.playInfo != null && viewModel.playingDownloadedFile == null,
            enter = fadeIn(animationSpec = tween(250)),
            exit = fadeOut(animationSpec = tween(250))
        ) {
            key(viewModel.playbackEntry?.id) { PlayerScreen(viewModel) }
        }

        // Offline Download Video Player overlay
        AnimatedVisibility(
            visible = viewModel.playingDownloadedFile != null,
            enter = fadeIn(animationSpec = tween(250)),
            exit = fadeOut(animationSpec = tween(250))
        ) {
            val file = viewModel.playingDownloadedFile
            if (file != null) {
                OfflinePlayerScreen(
                    fileToPlay = file,
                    viewModel = viewModel,
                    onDismiss = { viewModel.playDownloadedFile(null) }
                )
            }
        }

        // Playback loading overlay
        if (viewModel.isPlaybackLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable(enabled = false) {}, // block all clicks while loading
                contentAlignment = Alignment.Center
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CineVaultMorphLoader(size = 64.dp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Fetching stream links...",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Check the repository's own update metadata before allowing app use.
        if (viewModel.isCheckingUpdate) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CineVaultMorphLoader(size = 58.dp)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "Checking AniKuroi updates...",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else {
            val updateInfo = viewModel.availableUpdateInfo
            if (updateInfo != null && updateInfo.isForceUpdate) {
                // Mandatory updates cover every tab, including Downloads and Music.
                ForceUpdateFullScreen(
                    updateInfo = updateInfo,
                    isDownloading = viewModel.isDownloadingUpdate,
                    progress = viewModel.updateDownloadProgress,
                    statusText = viewModel.updateStatusMessage,
                    transferLabel = viewModel.updateTransferLabel(),
                    isDownloadFailed = viewModel.updateDownloadFailed,
                    onUpdateClick = {
                        viewModel.downloadAndInstallUpdate(context, updateInfo.downloadUrl)
                    },
                    onCancelClick = {
                        viewModel.cancelUpdateDownload()
                    }
                )
            } else if (updateInfo != null) {
                AppUpdateDialog(
                    updateInfo = updateInfo,
                    isDownloading = viewModel.isDownloadingUpdate,
                    progress = viewModel.updateDownloadProgress,
                    statusText = viewModel.updateStatusMessage,
                    transferLabel = viewModel.updateTransferLabel(),
                    isDownloadFailed = viewModel.updateDownloadFailed,
                    onUpdateClick = {
                        viewModel.downloadAndInstallUpdate(context, updateInfo.downloadUrl)
                    },
                    onCancelClick = {
                        viewModel.cancelUpdateDownload()
                    },
                    onDismiss = {
                        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
                            .edit()
                            .putLong("last_update_dismissed_timestamp", System.currentTimeMillis())
                            .apply()
                        viewModel.availableUpdateInfo = null
                    }
                )
            }
        }

        // Automatic once-only Christmas greeting on December 25 only.
        if (SeasonalFeatureController.shouldShowGreetingToday && viewModel.playInfo == null && updateInfo == null) {
            ChristmasGreetingDialog(
                onDismiss = { SeasonalFeatureController.markGreetingShown(context) }
            )
        }

        // Telegram Channel Welcome Popup on App Open (168-hour cooldown)
        // Note: standalone third-party disclosure popup removed because AuthSheet
        // already displays the third-party service disclosure directly at sign-in.
        if (showTelegramDialog && viewModel.playInfo == null && updateInfo == null && !SeasonalFeatureController.shouldShowGreetingToday) {
            TelegramJoinDialog(
                onDismiss = {
                    prefs.edit().putLong("last_telegram_prompt_timestamp", System.currentTimeMillis()).apply()
                    showTelegramDialog = false
                },
                telegramUrl = "https://t.me/AnimeVerse_Hindi_HD"
            )
        }
    }
}

fun Modifier.shimmerEffect(): Modifier = composed {
    val context = LocalContext.current
    val animate = Appearance.animationsEnabled && remember(context) { systemAnimationsEnabled(context) }
    val base = Appearance.palette.surfaceElevated
    if (!animate) {
        return@composed background(base)
    }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shimmerColors = listOf(
        base,
        Appearance.palette.outline.copy(alpha = 0.75f),
        base
    )
    val startOffsetX by transition.animateFloat(
        initialValue = -2 * size.width.toFloat(),
        targetValue = 2 * size.width.toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_offset"
    )

    background(
        brush = Brush.linearGradient(
            colors = shimmerColors,
            start = Offset(startOffsetX, 0f),
            end = Offset(startOffsetX + size.width.toFloat(), size.height.toFloat())
        )
    ).onGloballyPositioned {
        size = it.size
    }
}

@Composable
fun DashboardShimmerScreen() {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
    ) {
        // Shimmer Hero Banner Placeholder
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(350.dp)
                    .shimmerEffect()
            ) {
                // Bottom shading gradient
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, ObsidianDark)
                            )
                        )
                )
                
                // Text lines placeholders
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(20.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(80.dp)
                            .height(16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .shimmerEffect()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .height(28.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .shimmerEffect()
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.4f)
                            .height(16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .shimmerEffect()
                    )
                }
            }
        }

        // Horizontal Row Placeholder 1
        item {
            Column(modifier = Modifier.padding(top = 16.dp)) {
                Box(
                    modifier = Modifier
                        .padding(start = 16.dp, bottom = 12.dp)
                        .width(140.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .shimmerEffect()
                )
                
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(6) {
                        Column(modifier = Modifier.width(110.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(165.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .shimmerEffect()
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.8f)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .shimmerEffect()
                            )
                        }
                    }
                }
            }
        }

        // Category Filter Chips placeholder
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(4) {
                    Box(
                        modifier = Modifier
                            .width(90.dp)
                            .height(32.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .shimmerEffect()
                    )
                }
            }
        }

        // Grid items placeholder
        items(3) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(3) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .shimmerEffect()
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.7f)
                                .height(14.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .shimmerEffect()
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MovieGridItem(
    movie: MovieSubject,
    modifier: Modifier = Modifier,
    showRating: Boolean = false,
    onWatchLater: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val compact = Appearance.posterLayout == PosterLayout.COMPACT
    val sizedModifier = if (modifier == Modifier) {
        Modifier.width(if (compact) 92.dp else 110.dp)
    } else {
        modifier
    }
    val hasMenu = onWatchLater != null || onShare != null
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = sizedModifier.then(
                if (hasMenu) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = { menuOpen = true }
                    )
                } else {
                    Modifier.clickable { onClick() }
                }
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Appearance.palette.surfaceElevated)
            ) {
                val optimalPosterUrl = androidx.compose.runtime.remember(movie.poster) {
                    com.example.util.ImageOptimizer.getOptimalUrl(movie.poster, 360)
                }
                val placeholderColor = androidx.compose.runtime.remember(movie.averageHue) {
                    com.example.util.ImageOptimizer.parseAverageHue(movie.averageHue)
                }
                val placeholderPainter = androidx.compose.runtime.remember(movie.blurHash, placeholderColor) {
                    com.example.util.ImageOptimizer.getBlurHashPainter(movie.blurHash, 20, 20)
                        ?: androidx.compose.ui.graphics.painter.ColorPainter(placeholderColor)
                }

                AsyncImage(
                    model = coil.request.ImageRequest.Builder(LocalContext.current)
                        .data(optimalPosterUrl)
                        .memoryCacheKey(optimalPosterUrl)
                        .diskCacheKey(optimalPosterUrl)
                        .size(width = 330, height = 480)
                        .precision(coil.size.Precision.INEXACT)
                        .crossfade(false)
                        .build(),
                    contentDescription = movie.name,
                    contentScale = ContentScale.Crop,
                    placeholder = placeholderPainter,
                    error = placeholderPainter,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Spacer(modifier = Modifier.height(if (compact) 3.dp else 6.dp))
            Text(
                text = movie.name,
                fontSize = if (compact) 12.sp else 13.sp,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 1.dp)
            )
            if (!compact && !movie.year.isNullOrBlank() && movie.year != "Not available") {
                Text(
                    text = movie.year,
                    fontSize = 11.sp,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 1.dp)
                )
            }
        }
        if (hasMenu) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = Appearance.palette.surface,
                shape = RoundedCornerShape(12.dp)
            ) {
                if (onWatchLater != null) {
                    DropdownMenuItem(
                        text = { Text("Watch Later", color = TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Filled.BookmarkAdd, null, tint = AccentContent, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuOpen = false
                            onWatchLater()
                        }
                    )
                }
                if (onShare != null) {
                    DropdownMenuItem(
                        text = { Text("Share", color = TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Filled.Share, null, tint = TextSecondary, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuOpen = false
                            onShare()
                        }
                    )
                }
            }
        }
    }
}

/**
 * Maps the selected CASTLE / AniFam / MovieBox audio resource to an ISO audio
 * language code so ExoPlayer prefers the matching track. CASTLE exposes its
 * languages by name and numeric language id (for example Malayalam = 1039).
 */
private fun playerAudioLanguageCode(viewModel: MovieViewModel): String? {
    val resource = viewModel.selectedResource
    if (resource == null) return if (viewModel.isAniFam) "ja" else null
    val key = (resource.name + " " + resource.resourceId).lowercase(java.util.Locale.ROOT)
    return when {
        key.contains("hindi") || key.contains("1018") || key.contains("हिन्दी") || key.contains("हिंदी") -> "hi"
        key.contains("english") || key.contains("1003") -> "en"
        key.contains("tamil") || key.contains("1033") || key.contains("தமிழ்") -> "ta"
        key.contains("telugu") || key.contains("1037") || key.contains("తెలుగు") -> "te"
        key.contains("malayalam") || key.contains("1039") || key.contains("മലയാളം") -> "ml"
        key.contains("kannada") || key.contains("1035") || key.contains("ಕನ್ನಡ") -> "kn"
        key.contains("marathi") || key.contains("1038") -> "mr"
        key.contains("punjabi") || key.contains("1063") -> "pa"
        key.contains("bengali") || key.contains("1041") -> "bn"
        key.contains("japanese") || key.contains("1004") || key.contains("日本語") -> "ja"
        key.contains("korean") || key.contains("1005") -> "ko"
        key.contains("chinese") || key.contains("1002") -> "zh"
        viewModel.isAniFam && key.contains("dub") -> "en"
        viewModel.isAniFam && key.contains("sub") -> "ja"
        key.contains("dub") -> "en"
        key.contains("sub") -> "ja"
        else -> SubtitlePreference.languageTag(resource.name)
    }
}

@Composable
fun SearchScreen(viewModel: MovieViewModel, initialQuery: String = "", useExternalQueryBar: Boolean = false) {
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val results by viewModel.searchResults.collectAsState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val searchInput = viewModel.searchQuery
    val isSearchSubmitted = viewModel.isSearchSubmitted
    var resultFilter by rememberSaveable { mutableStateOf("All") }
    LaunchedEffect(initialQuery) { if (initialQuery.isNotBlank()) viewModel.submitSearch(initialQuery) }
    val searchListState = rememberLazyListState()

    LaunchedEffect(viewModel.customCountryIso, viewModel.activeProvider) {
        viewModel.loadSearchSuggestions()
    }

    // Auto-load more results when scrolling near the bottom of search results
    val shouldLoadMore = remember {
        derivedStateOf {
            val totalItems = searchListState.layoutInfo.totalItemsCount
            val lastVisible = searchListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisible >= totalItems - 4
        }
    }
    LaunchedEffect(shouldLoadMore.value) {
        if (shouldLoadMore.value && viewModel.canSearchLoadMore && !viewModel.isSearchLoadingMore) {
            viewModel.loadMoreSearchResults()
        }
    }

    BackHandler(enabled = searchInput.isNotEmpty() || isSearchSubmitted) {
        viewModel.clearSearch()
        focusManager.clearFocus()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(16.dp)
    ) {
        if (!useExternalQueryBar) {
        OutlinedTextField(
            value = searchInput,
            onValueChange = { viewModel.onSearchQueryChanged(it) },
            placeholder = { Text("Search", color = TextSecondary) },
            leadingIcon = {
                IconButton(onClick = {
                    if (searchInput.isNotBlank()) {
                        viewModel.submitSearch(searchInput)
                        focusManager.clearFocus()
                    }
                }) {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = if (searchInput.isNotBlank()) CinematicRed else TextSecondary)
                }
            },
            trailingIcon = {
                if (searchInput.isNotEmpty()) {
                    IconButton(onClick = { viewModel.clearSearch() }) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear", tint = TextSecondary)
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    if (searchInput.isNotBlank()) {
                        viewModel.submitSearch(searchInput)
                        focusManager.clearFocus()
                    }
                }
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                focusedContainerColor = Appearance.palette.surface,
                unfocusedContainerColor = Appearance.palette.surface,
                focusedBorderColor = AccentContent.copy(alpha = 0.65f),
                unfocusedBorderColor = Appearance.palette.outline
            ),
            shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 24.dp),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyUp &&
                        (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                        searchInput.isNotBlank()
                    ) {
                        viewModel.submitSearch(searchInput)
                        focusManager.clearFocus()
                        true
                    } else false
                }
                .testTag("search_text_input")
        )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (isSearchSubmitted && results.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            ) {
                listOf("All", "Movies", "Series").forEach { filter ->
                    com.example.ui.components.LiquidFilterChip(
                        selected = resultFilter == filter,
                        onClick = { resultFilter = filter },
                        label = filter
                    )
                }
            }
        }

        val suggestions by viewModel.searchSuggestions.collectAsState()
        if (searchInput.isBlank()) {
            RecentSearches(viewModel, viewModel.activeProvider) {
                viewModel.submitSearch(it)
                focusManager.clearFocus()
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        if (viewModel.isSearching) {
            SearchLoadingList()
        } else if (!isSearchSubmitted || viewModel.submittedSearchQuery.isBlank()) {
            val searchBottomPad = if (imeVisible) 88.dp else 118.dp
            LazyColumn(
                contentPadding = PaddingValues(bottom = searchBottomPad),
                verticalArrangement = Arrangement.spacedBy(GlassSpacing),
                modifier = Modifier.fillMaxSize().imePadding()
            ) {
                if (suggestions.isNotEmpty()) {
                    item {
                        Text(
                            text = if (searchInput.isEmpty()) "Trending searches" else "Suggestions",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                }
                
                itemsIndexed(suggestions) { index, suggestion ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.submitSearch(suggestion)
                                focusManager.clearFocus()
                            }
                            .clip(RoundedCornerShape(12.dp))
                            .background(Appearance.palette.surface.copy(alpha = 0.74f))
                            .border(1.dp, Appearance.palette.outline.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (searchInput.isEmpty()) {
                            Text(
                                text = "${index + 1}",
                                color = if (index < 3) CinematicRed else TextSecondary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                modifier = Modifier.width(32.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = "Suggestion",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Text(
                            text = suggestion,
                            color = TextPrimary,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (searchInput.isEmpty()) {
                            Icon(
                                imageVector = Icons.Filled.TrendingUp,
                                contentDescription = "Trending",
                                tint = if (index < 3) CinematicRed else TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        } else if (results.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (viewModel.searchFailed) {
                        Icon(Icons.Filled.CloudOff, contentDescription = "Search Unavailable", tint = TextSecondary, modifier = Modifier.size(64.dp))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(viewModel.searchErrorMessage ?: "Search is unavailable right now", color = TextSecondary, fontSize = 15.sp, textAlign = TextAlign.Center)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Check your connection and try again", color = TextSecondary, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(14.dp))
                        LiquidGlassButton(
                            text = "Retry",
                            icon = Icons.Filled.Refresh,
                            onClick = { viewModel.submitSearch(viewModel.submittedSearchQuery.ifBlank { searchInput }, force = true) }
                        )
                    } else {
                        Icon(Icons.Filled.SearchOff, contentDescription = "No Results", tint = TextSecondary, modifier = Modifier.size(56.dp))
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("No results for \"${viewModel.submittedSearchQuery}\"", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Try a shorter title or check the spelling.", color = TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        } else {
            val filteredResults = when (resultFilter) {
                "Movies" -> results.filter { !it.isTvShow }
                "Series" -> results.filter { it.isTvShow }
                else -> results
            }
            val searchBottomPad = if (imeVisible) 88.dp else 118.dp
            LazyColumn(
                state = searchListState,
                contentPadding = PaddingValues(bottom = searchBottomPad),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().imePadding()
            ) {
                items(filteredResults) { movie ->
                    val cardShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(Appearance.palette.surface)
                            .border(1.dp, Appearance.palette.outline.copy(alpha = 0.55f), cardShape)
                            .clickable {
                                focusManager.clearFocus()
                                viewModel.selectSubject(movie)
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val searchThumb = androidx.compose.runtime.remember(movie.poster) {
                            com.example.util.ImageOptimizer.getOptimalUrl(movie.poster, 180)
                        }
                        AsyncImage(
                            model = searchThumb,
                            contentDescription = movie.name,
                            contentScale = ContentScale.Crop,
                            placeholder = androidx.compose.ui.graphics.painter.ColorPainter(com.example.util.ImageOptimizer.parseAverageHue(movie.averageHue, Appearance.palette.surfaceElevated)),
                            error = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                            modifier = Modifier
                                .size(width = 56.dp, height = 84.dp)
                                .clip(RoundedCornerShape(7.dp))
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                movie.name,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaParts = buildList {
                                val year = movie.year?.takeIf { it.isNotBlank() && it != "Not available" }
                                if (year != null) add(year)
                                if (movie.isTvShow) add("Series") else add("Movie")
                                movie.genres.take(2).forEach { add(it) }
                            }
                            if (metaParts.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    metaParts.joinToString(" • "),
                                    fontSize = 12.sp,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val rating = movie.rating?.takeIf {
                                it.isNotBlank() && it != "Not available" && it != "0" && it != "0.0"
                            }
                            if (rating != null) {
                                Spacer(modifier = Modifier.height(5.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFF5C451), modifier = Modifier.size(13.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(rating, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                                }
                            }
                        }
                    }
                }

                if (viewModel.isSearchLoadingMore) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            LiquidDots(dotSize = 6.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchLoadingList() {
    val palette = Appearance.palette
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        repeat(6) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(palette.surface)
                    .border(1.dp, palette.outline.copy(alpha = 0.45f), cardShape)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 56.dp, height = 84.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .shimmerEffect()
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.72f).height(14.dp).clip(RoundedCornerShape(4.dp)).shimmerEffect())
                    Box(Modifier.fillMaxWidth(0.46f).height(11.dp).clip(RoundedCornerShape(4.dp)).shimmerEffect())
                    Box(Modifier.fillMaxWidth(0.30f).height(10.dp).clip(RoundedCornerShape(4.dp)).shimmerEffect())
                }
            }
        }
    }
}

@Composable
private fun LibraryProviderFilterRow(
    selectedProvider: String?,
    onSelect: (String?) -> Unit
) {
    val filters = listOf(
        null to "All Providers",
        "moviebox" to "MovieBox",
        "anifam" to "AniFam",
        "castle" to "CASTLE"
    )
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(bottom = 12.dp)
    ) {
        items(filters.size) { index ->
            val (id, label) = filters[index]
            LiquidFilterChip(
                selected = selectedProvider == id,
                onClick = { onSelect(id) },
                label = label
            )
        }
    }
}

@Composable
fun WatchlistScreen(viewModel: MovieViewModel, onBack: () -> Unit = {}) {
    val favorites by viewModel.favoritesList.collectAsState()
    var providerFilter by remember { mutableStateOf<String?>(null) }
    val filtered = remember(favorites, providerFilter) {
        if (providerFilter == null) favorites else favorites.filter { it.savedProvider == providerFilter }
    }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        viewModel.refreshWatchlist()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 10.dp)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text("Watch Later", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        }

        LibraryProviderFilterRow(selectedProvider = providerFilter, onSelect = { providerFilter = it })

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.BookmarkAdd, contentDescription = "Watch Later empty", tint = TextSecondary, modifier = Modifier.size(52.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Nothing saved in Watch Later", color = TextSecondary, fontSize = 14.sp)
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { "${it.savedProvider}_${it.id}" }) { movie ->
                    val prov = movie.savedProvider
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianCard)
                            .clickable {
                                viewModel.openFromLibrary(
                                    provider = prov,
                                    rawOrPrefixedId = movie.id,
                                    name = movie.name,
                                    poster = movie.poster,
                                    isTvShow = movie.isTvShow,
                                    rating = movie.rating,
                                    year = movie.year
                                )
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = movie.poster,
                            contentDescription = movie.name,
                            contentScale = ContentScale.Crop,
                            placeholder = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                            error = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                            modifier = Modifier
                                .size(width = 50.dp, height = 75.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(movie.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            val meta = buildList {
                                movie.year?.takeIf { it.isNotBlank() && it != "Not available" }?.let { add(it) }
                                add(if (movie.isTvShow) "Series" else "Movie")
                                add(com.example.util.CineVaultShare.providerLabel(prov))
                            }.joinToString(" · ")
                            Text(meta, fontSize = 12.sp, color = TextSecondary)
                        }
                        IconButton(onClick = {
                            val subject = MovieSubject(
                                id = movie.id,
                                name = movie.name,
                                poster = movie.poster,
                                isTvShow = movie.isTvShow,
                                rating = movie.rating,
                                year = movie.year
                            )
                            viewModel.toggleWatchLater(subject, prov)
                        }) {
                            Icon(Icons.Filled.BookmarkRemove, contentDescription = "Remove", tint = AccentContent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FavoritesScreen(viewModel: MovieViewModel, onBack: () -> Unit = {}) {
    val favorites by viewModel.heartFavoritesList.collectAsState()
    var providerFilter by remember { mutableStateOf<String?>(null) }
    val filtered = remember(favorites, providerFilter) {
        if (providerFilter == null) favorites else favorites.filter { it.provider == providerFilter }
    }

    BackHandler { onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 10.dp)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text("Favorites", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        }

        LibraryProviderFilterRow(selectedProvider = providerFilter, onSelect = { providerFilter = it })

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.FavoriteBorder, contentDescription = "Favorites empty", tint = TextSecondary, modifier = Modifier.size(52.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("No favorite titles yet", color = TextSecondary, fontSize = 14.sp)
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.id }) { movie ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianCard)
                            .clickable {
                                viewModel.openFromLibrary(
                                    provider = movie.provider,
                                    rawOrPrefixedId = movie.rawId,
                                    name = movie.name,
                                    poster = movie.poster,
                                    isTvShow = movie.isTvShow,
                                    rating = movie.rating,
                                    year = movie.year
                                )
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = movie.poster,
                            contentDescription = movie.name,
                            contentScale = ContentScale.Crop,
                            placeholder = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                            error = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                            modifier = Modifier
                                .size(width = 50.dp, height = 75.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(movie.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            val meta = buildList {
                                movie.year?.takeIf { it.isNotBlank() && it != "Not available" }?.let { add(it) }
                                add(if (movie.isTvShow) "Series" else "Movie")
                                add(com.example.util.CineVaultShare.providerLabel(movie.provider))
                            }.joinToString(" · ")
                            Text(meta, fontSize = 12.sp, color = TextSecondary)
                        }
                        IconButton(onClick = {
                            val subject = MovieSubject(
                                id = movie.rawId,
                                name = movie.name,
                                poster = movie.poster,
                                isTvShow = movie.isTvShow,
                                rating = movie.rating,
                                year = movie.year
                            )
                            viewModel.toggleHeartFavorite(subject, movie.provider)
                        }) {
                            Icon(Icons.Filled.Favorite, contentDescription = "Remove favorite", tint = Color(0xFFEF4444))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryScreen(viewModel: MovieViewModel, onBack: () -> Unit = {}) {
    val history by viewModel.historyList.collectAsState()
    var expandedSubjectId by remember { mutableStateOf<String?>(null) }
    var providerFilter by remember { mutableStateOf<String?>(null) }

    val groupedHistory = remember(history, providerFilter) {
        history
            .filter { providerFilter == null || it.historyProvider == providerFilter }
            .groupBy { "${it.historyProvider}:${stripProviderPrefix(it.subjectId)}" }
            .map { entry -> entry.key to (entry.value.first() to entry.value) }
    }

    BackHandler { onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 10.dp)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text("Watch History", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        }

        LibraryProviderFilterRow(selectedProvider = providerFilter, onSelect = { providerFilter = it })

        if (groupedHistory.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.PlayCircleOutline, contentDescription = "History empty", tint = TextSecondary, modifier = Modifier.size(52.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("No playback history yet", color = TextSecondary, fontSize = 14.sp)
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(groupedHistory, key = { it.first }) { (groupKey, pair) ->
                    val (item, episodesList) = pair
                    val isExpanded = expandedSubjectId == groupKey

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianCard)
                            .padding(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (item.isTvShow) {
                                        expandedSubjectId = if (isExpanded) null else groupKey
                                    } else {
                                        viewModel.resumeHistory(item)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = item.poster,
                                contentDescription = item.name,
                                contentScale = ContentScale.Crop,
                                placeholder = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                                error = androidx.compose.ui.graphics.painter.ColorPainter(Appearance.palette.surfaceElevated),
                                modifier = Modifier
                                    .size(width = 56.dp, height = 84.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    com.example.util.CineVaultShare.providerLabel(item.historyProvider),
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                if (item.isTvShow) {
                                    Text(
                                        text = "${episodesList.size} episodes watched",
                                        fontSize = 12.sp,
                                        color = AccentContent,
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    val percentage = if (item.totalTime > 0) (item.seeTime.toFloat() / item.totalTime.toFloat()) else 0f
                                    Text(formatTime(item.seeTime) + " / " + formatTime(item.totalTime), fontSize = 12.sp, color = TextSecondary)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    LinearProgressIndicator(
                                        progress = { percentage.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                                        color = CinematicRed,
                                        trackColor = Appearance.palette.outline
                                    )
                                }
                            }
                            IconButton(onClick = { viewModel.deleteHistoryForSubject(item.subjectId, episodesList) }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                            }
                        }

                        if (item.isTvShow && isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp, start = 8.dp, end = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                episodesList.forEach { epItem ->
                                    val percentage = if (epItem.totalTime > 0) (epItem.seeTime.toFloat() / epItem.totalTime.toFloat()) else 0f
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewModel.resumeHistory(epItem) }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("S${epItem.season} E${epItem.episode}", fontSize = 13.sp, color = AccentContent, fontWeight = FontWeight.Medium)
                                            Text(formatTime(epItem.seeTime) + " / " + formatTime(epItem.totalTime), fontSize = 11.sp, color = TextSecondary)
                                            Spacer(modifier = Modifier.height(4.dp))
                                            LinearProgressIndicator(
                                                progress = { percentage.coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth().height(2.5.dp).clip(CircleShape),
                                                color = CinematicRed,
                                                trackColor = Appearance.palette.outline
                                            )
                                        }
                                        IconButton(onClick = { viewModel.deleteHistoryItem(epItem.id) }, modifier = Modifier.size(34.dp)) {
                                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = TextSecondary, modifier = Modifier.size(18.dp))
                                        }
                                    }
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
fun LabScreen(viewModel: MovieViewModel) {
    var hostText by remember { mutableStateOf(viewModel.mockHost) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Filled.Science, contentDescription = "Laboratory", tint = AccentContent, modifier = Modifier.size(56.dp))
        Spacer(modifier = Modifier.height(8.dp))
        Text("BFF Laboratory Settings", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        Text("Sandbox & geofencing simulator config", fontSize = 13.sp, color = TextSecondary)

        Spacer(modifier = Modifier.height(20.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = ObsidianCard),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Simulate Region Carrier Settings", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Overrides SIM parameters in API handshake headers", fontSize = 12.sp, color = TextSecondary)

                Spacer(modifier = Modifier.height(16.dp))

                // Region choices matching protocol Section 9
                val regions = listOf(
                    Triple("90101", "us", "United States (Global)"),
                    Triple("40401", "in", "India (Hindi Dubs)"),
                    Triple("62101", "ng", "Nigeria (Nollywood)")
                )

                regions.forEach { reg ->
                    val isSelected = viewModel.customMcc == reg.first && viewModel.customCountryIso == reg.second
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.applyCustomSandbox(reg.first, reg.second) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { viewModel.applyCustomSandbox(reg.first, reg.second) },
                            colors = RadioButtonDefaults.colors(selectedColor = CinematicRed)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(reg.third, color = TextPrimary, fontSize = 14.sp)
                            Text("MCC: ${reg.first} | ISO: ${reg.second}", color = TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = ObsidianCard),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("BFF Proxy Host Configuration", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Route API traffic through your custom cloud instance", fontSize = 12.sp, color = TextSecondary)

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = hostText,
                    onValueChange = { hostText = it },
                    label = { Text("Server Host URL") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = CinematicRed,
                        unfocusedBorderColor = Color.Gray.copy(alpha = 0.5f),
                        focusedLabelColor = CinematicRed,
                        cursorColor = CinematicRed
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("mock_host_input")
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val defaultHost = "http://127.0.0.1:3000"
                            hostText = defaultHost
                            viewModel.updateMockHost(defaultHost)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Gray.copy(alpha = 0.2f)),
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Text("Local Server", color = AccentContent, fontSize = 12.sp)
                    }

                    Button(
                        onClick = {
                            hostText = "http://127.0.0.1:3000"
                            viewModel.updateMockHost("http://127.0.0.1:3000")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Gray.copy(alpha = 0.2f)),
                        modifier = Modifier.weight(0.8f)
                    ) {
                        Text("Default Local", color = Color.White, fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = {
                        viewModel.updateMockHost(hostText.trim())
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save & Apply Host", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = { viewModel.resetSandbox() },
            colors = ButtonDefaults.buttonColors(containerColor = Color.Gray.copy(alpha = 0.2f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Re-Lock Sandbox & Exit Lab", color = AccentContent, fontWeight = FontWeight.Bold)
        }
    }
}

fun formatPreviewTime(ms: Long): String {
    val totalSec = maxOf(0L, ms / 1000L)
    val hrs = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hrs > 0) {
        String.format("%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format("%d:%02d", mins, secs)
    }
}

@Composable
fun SeekPreviewPopup(
    seekMs: Long,
    fraction: Float,
    previewPlayer: androidx.media3.exoplayer.ExoPlayer? = null,
    previewSource: Any? = null,
    modifier: Modifier = Modifier
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val previewWidthDp = 136.dp
    val previewHeightDp = 76.dp
    val previewWidthPx = with(density) { previewWidthDp.toPx() }
    val timeBadgeWidthDp = 64.dp
    val timeBadgeWidthPx = with(density) { timeBadgeWidthDp.toPx() }
    var containerWidthPx by remember { mutableStateOf(0f) }

    // Live real-time seeking for preview player
    var lastSeekTriggerTime by remember { mutableStateOf(0L) }
    LaunchedEffect(seekMs, previewPlayer) {
        if (previewPlayer != null) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastSeekTriggerTime > 60L) {
                lastSeekTriggerTime = now
                previewPlayer.seekTo(seekMs)
            } else {
                kotlinx.coroutines.delay(60L)
                lastSeekTriggerTime = android.os.SystemClock.uptimeMillis()
                previewPlayer.seekTo(seekMs)
            }
        }
    }

    // Offline bitmap extraction fallback (for local File)
    val retrieverState = produceState<android.media.MediaMetadataRetriever?>(initialValue = null, key1 = previewSource) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            when (previewSource) {
                is java.io.File -> {
                    if (previewSource.exists()) {
                        try {
                            val r = android.media.MediaMetadataRetriever()
                            r.setDataSource(previewSource.absolutePath)
                            r
                        } catch (_: Throwable) { null }
                    } else null
                }
                else -> null
            }
        }
    }
    val retriever = retrieverState.value

    DisposableEffect(retriever) {
        onDispose {
            try { retriever?.release() } catch (_: Throwable) {}
        }
    }

    val frameCache = remember { android.util.LruCache<Long, android.graphics.Bitmap>(30) }
    var previewBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    val roundedBucket = (seekMs / 1000L) * 1000L
    LaunchedEffect(roundedBucket, retriever) {
        if (retriever != null) {
            val cached = frameCache.get(roundedBucket)
            if (cached != null) {
                previewBitmap = cached
            } else {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        val timeUs = maxOf(1000L, seekMs * 1000L)
                        val bmp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                timeUs,
                                android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                280,
                                158
                            )
                        } else {
                            retriever.getFrameAtTime(timeUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                        if (bmp != null) {
                            frameCache.put(roundedBucket, bmp)
                            withContext(kotlinx.coroutines.Dispatchers.Main) {
                                previewBitmap = bmp
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .onGloballyPositioned { coordinates ->
                containerWidthPx = coordinates.size.width.toFloat()
            }
    ) {
        val effectiveWidth = if (containerWidthPx > 0f) containerWidthPx else with(density) { 360.dp.toPx() }
        val thumbX = effectiveWidth * fraction.coerceIn(0f, 1f)
        val hasPreview = (previewPlayer != null || previewBitmap != null)
        val popupWidthPx = if (hasPreview) previewWidthPx else timeBadgeWidthPx
        val halfWidth = popupWidthPx / 2f
        val rawX = thumbX - halfWidth
        val clampedX = if (effectiveWidth > popupWidthPx) {
            rawX.coerceIn(0f, effectiveWidth - popupWidthPx)
        } else {
            0f
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .offset { androidx.compose.ui.unit.IntOffset(clampedX.roundToInt(), 0) }
        ) {
            // 1. Thumbnail Card (16:9) using TextureView preview_card_player_view
            if (hasPreview) {
                Box(
                    modifier = Modifier
                        .size(previewWidthDp, previewHeightDp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF16161A))
                        .border(1.5.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap!!.asImageBitmap(),
                            contentDescription = "Seek Frame",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (previewPlayer != null) {
                        AndroidView(
                            factory = { ctx ->
                                val view = android.view.LayoutInflater.from(ctx)
                                    .inflate(com.example.R.layout.preview_card_player_view, null) as androidx.media3.ui.PlayerView
                                view.player = previewPlayer
                                view
                            },
                            update = { view ->
                                if (view.player != previewPlayer) {
                                    view.player = previewPlayer
                                }
                            },
                            onRelease = { view ->
                                view.player = null
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }

            // 2. Floating Time Badge Pill (YouTube/Netflix style)
            Box(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.90f), RoundedCornerShape(5.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = formatPreviewTime(seekMs),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun VideoProgressBar(
    currentPositionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    onSeekingChanged: ((Boolean, Long, Float) -> Unit)? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    activeColor: Color = CinematicRed,
    inactiveColor: Color = Color.White.copy(alpha = 0.35f),
    thumbColor: Color = CinematicRed
) {
    val totalMs = maxOf(1L, durationMs)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }

    val currentFraction = if (isDragging) {
        dragFraction
    } else {
        (currentPositionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }

    val currentTotalMs by rememberUpdatedState(totalMs)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnSeekFinished by rememberUpdatedState(onSeekFinished)
    val currentOnSeekingChanged by rememberUpdatedState(onSeekingChanged)

    Box(
        modifier = modifier
            .height(32.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    isDragging = true
                    var fraction = (down.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    dragFraction = fraction
                    var targetMs = (fraction * currentTotalMs).toLong()
                    currentOnSeek(targetMs)
                    currentOnSeekingChanged?.invoke(true, targetMs, fraction)

                    val pointerId = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change == null || !change.pressed) {
                            break
                        }
                        change.consume()
                        fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        dragFraction = fraction
                        targetMs = (fraction * currentTotalMs).toLong()
                        currentOnSeek(targetMs)
                        currentOnSeekingChanged?.invoke(true, targetMs, fraction)
                    }

                    isDragging = false
                    currentOnSeekingChanged?.invoke(false, targetMs, fraction)
                    currentOnSeekFinished(targetMs)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
        ) {
            val centerY = size.height / 2f
            val trackHeight = 2.5.dp.toPx()
            val thumbRadius = if (isDragging) 6.5.dp.toPx() else 4.5.dp.toPx()
            val activeWidth = size.width * currentFraction

            // Inactive (background) Track
            drawLine(
                color = inactiveColor,
                start = Offset(0f, centerY),
                end = Offset(size.width, centerY),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round
            )

            // Active (played) Track
            if (activeWidth > 0f) {
                drawLine(
                    color = if (enabled) activeColor else Color.LightGray.copy(alpha = 0.6f),
                    start = Offset(0f, centerY),
                    end = Offset(activeWidth.coerceAtMost(size.width), centerY),
                    strokeWidth = trackHeight,
                    cap = StrokeCap.Round
                )
            }

            // Single clean circular thumb dot
            if (enabled) {
                drawCircle(
                    color = thumbColor,
                    radius = thumbRadius,
                    center = Offset(activeWidth.coerceIn(0f, size.width), centerY)
                )
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(viewModel: MovieViewModel) {
    val playInfo = viewModel.playInfo ?: return
    val subject = viewModel.selectedSubject ?: return
    val context = LocalContext.current
    val entry = viewModel.playbackEntry ?: return
    // Per-media player-session ledger. Episodes never enter this movie-only controller.
    val movieAdHandled = remember(entry.id) { mutableSetOf<String>() }
    var movieAdShowing by remember(entry.id) { mutableStateOf(false) }

    val selectedStream = viewModel.selectedStream
    val rawUrl = selectedStream?.url ?: ""
    val streamUrl = if (rawUrl == "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4") "" else rawUrl
    val selectedCookie = selectedStream?.cookie ?: ""
    val castle = entry.historyProvider == com.example.data.preferences.PreferencesManager.PROVIDER_CASTLE
    val castleAudio = playInfo.castleAudio
    val inParty = remember(entry) { viewModel.activeW2GRoom != null }
    val subtitleUrl = viewModel.selectedSubtitle?.url

    val previewHeaders = remember(rawUrl, selectedCookie, viewModel.isAniFam, castle) {
        val map = mutableMapOf<String, String>()
        map["User-Agent"] = when {
            castle || rawUrl.contains("fcxmb.com") -> "okhttp/4.9.0"
            viewModel.isAniFam -> "okhttp/4.12.0"
            else -> "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
        }
        if (viewModel.isAniFam || rawUrl.contains("dramahot.top") || rawUrl.contains("zokoanime") || rawUrl.contains("hakunaymatata")) {
            map["Referer"] = "https://zokoanime.video/"
            map["Origin"] = "https://zokoanime.video"
        }
        if (selectedCookie.isNotEmpty()) {
            if (selectedCookie.contains("=") && (selectedCookie.contains("Referer=") || selectedCookie.contains("Origin=") || selectedCookie.contains("User-Agent="))) {
                selectedCookie.split(";").forEach { pair ->
                    val parts = pair.split("=", limit = 2)
                    if (parts.size == 2) map[parts[0].trim()] = parts[1].trim()
                }
            } else {
                map["Cookie"] = selectedCookie
            }
        }
        map
    }

    var activeSheet by remember { mutableStateOf<String?>(null) }
    var captionRetry by remember(entry.id) { mutableIntStateOf(0) }
    var captionFailed by remember(entry.id, subtitleUrl) { mutableStateOf(false) }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val screenWidth = configuration.screenWidthDp.dp
    val screenHeight = configuration.screenHeightDp.dp
    val isFullscreen = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val playerHeight = minOf(screenWidth * (9f / 16f), screenHeight * 0.32f)
    var isControllerVisible by remember { mutableStateOf(true) }
    // Manual fullscreen is its own state: it forces sensor-landscape (so the phone can
    // still flip between the two landscape directions) and survives physical rotation
    // back to portrait. Turning it off returns orientation control to the device.
    var manualFullscreen by rememberSaveable { mutableStateOf(false) }
    var lock by rememberSaveable { mutableStateOf(PlayerLock.UNLOCKED) }
    val seekLocked = lock != PlayerLock.UNLOCKED
    val fullScreenLocked = lock == PlayerLock.FULL
    // Full Lock is deliberately decoupled from the normal controller. While the
    // player is locked the usual controls stay hidden and only this flag decides
    // whether the unlock glyph is on screen, so it can fade out after 3s and
    // still leave the player locked.
    var lockIconVisible by remember { mutableStateOf(false) }
    var lockIconTick by remember { mutableIntStateOf(0) }
    val display = rememberDisplayPreferences()
    var subtitleDelayMs by rememberSaveable(entry.id) { mutableIntStateOf(0) }
    var gestureHud by remember { mutableStateOf<PlayerGestureHud?>(null) }
    // Image-like zoom: 1.0 = Fit, FILL_ZOOM = cropped Fill, up to MAX_ZOOM. Panning is
    // clamped to the magnified content so no empty background can appear.
    var videoZoom by rememberSaveable { mutableStateOf(1f) }
    var videoPanX by rememberSaveable { mutableStateOf(0f) }
    var videoPanY by rememberSaveable { mutableStateOf(0f) }
    var zoomIndicator by remember { mutableStateOf(false) }
    var playerBoxSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    // Universal player state (shared by every provider and by downloaded media).

    // Every Download press opens the shared configuration dialog first.
    var downloadOptions by remember(entry.id, viewModel.activeProvider) { mutableStateOf<com.example.data.download.DownloadOptions?>(null) }
    var isPreparingDownload by remember { mutableStateOf(false) }
    val downloadScope = rememberCoroutineScope()
    fun openDownloadDialog() {
        val target = viewModel.selectedSubject ?: return
        if (isPreparingDownload) return
        isPreparingDownload = true
        downloadScope.launch {
            val options = runCatching { viewModel.prepareDownloadOptions(target, viewModel.currentEpisode) }.getOrNull()
            isPreparingDownload = false
            if (options == null) {
                android.widget.Toast.makeText(context, "Download options are unavailable for this title", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                downloadOptions = options
            }
        }
    }

    // Restore the original Activity brightness when the player leaves.
    DisposableEffect(context) {
        val activity = context as? android.app.Activity
        val originalBrightness = activity?.window?.attributes?.screenBrightness
        onDispose {
            activity?.window?.let { window ->
                val attributes = window.attributes
                attributes.screenBrightness = originalBrightness ?: -1f
                window.attributes = attributes
            }
        }
    }

    // Double-tap Gesture Indicator States
    var doubleTapActionText by remember { mutableStateOf<String?>(null) }
    var doubleTapActionSide by remember { mutableStateOf<String?>(null) } // "left", "center", "right"
    var gestureAnimTrigger by remember { mutableStateOf(0L) }

    LaunchedEffect(manualFullscreen) {
        val activity = context as? android.app.Activity ?: return@LaunchedEffect
        activity.requestedOrientation = if (manualFullscreen) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        applyImmersiveMode(activity, true)
    }

    // While the player is open the system bars stay hidden in both orientations, with
    // swipe-to-reveal still available. They are restored when the player is disposed.
    DisposableEffect(context) {
        val activity = context as? android.app.Activity
        if (activity != null) applyImmersiveMode(activity, true)
        onDispose {
            if (activity != null) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                applyImmersiveMode(activity, false)
            }
        }
    }

    BackHandler {
        if (seekLocked) {
            lock = PlayerLock.UNLOCKED
            isControllerVisible = true
            lockIconVisible = false
        } else if (activeSheet != null) {
            activeSheet = null
        } else if (manualFullscreen) {
            manualFullscreen = false
        } else if (isFullscreen) {
            (context as? android.app.Activity)?.requestedOrientation =
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            if (viewModel.activeW2GRoom != null) {
                viewModel.leaveActiveW2GRoom()
                viewModel.selectedSubject = null
            }
            viewModel.playInfo = null
            val activity = context as? android.app.Activity
            if (activity != null) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                applyImmersiveMode(activity, false)
            }
        }
    }

    // Google Cast Session State & Listener
    var isCastConnected by remember { mutableStateOf(false) }
    val castContext = remember {
        try {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(context)
        } catch (_: Exception) {
            null
        }
    }

    DisposableEffect(castContext, streamUrl) {
        val sessionManager = castContext?.sessionManager
        val castListener = object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
            override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                isCastConnected = true
                loadMediaOnCast(session, streamUrl, subject, viewModel, context)
            }
            override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                isCastConnected = true
                loadMediaOnCast(session, streamUrl, subject, viewModel, context)
            }
            override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
            override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
        }

        // Check current session immediately
        val currentSession = sessionManager?.currentCastSession
        if (currentSession != null && currentSession.isConnected) {
            isCastConnected = true
            loadMediaOnCast(currentSession, streamUrl, subject, viewModel, context)
        }

        sessionManager?.addSessionManagerListener(castListener, com.google.android.gms.cast.framework.CastSession::class.java)
        onDispose {
            sessionManager?.removeSessionManagerListener(castListener, com.google.android.gms.cast.framework.CastSession::class.java)
        }
    }

    LaunchedEffect(viewModel.selectedStream, isCastConnected) {
        if (isCastConnected && castContext != null) {
            val session = castContext.sessionManager?.currentCastSession
            if (session != null && session.isConnected && viewModel.selectedStream != null) {
                loadMediaOnCast(session, viewModel.selectedStream?.url ?: streamUrl, subject, viewModel, context)
            }
        }
    }

    // Real-time surround DSP stage. One instance per player; installed through the audio sink so it
    // can be switched between pass-through / stereo / virtual without rebuilding the player.
    val surroundProcessor = remember { com.example.util.SurroundAudioProcessor() }
    LaunchedEffect(display.surroundMode, display.surroundIntensity) {
        surroundProcessor.intensity = display.surroundIntensity / 100f
        surroundProcessor.mode = com.example.util.SurroundMode.fromKey(display.surroundMode)
    }

    // Custom surround processing is the first thing to drop when a device cannot start
    // its audio path. Rebuilding with the stock Media3 sink keeps video playing on
    // handsets whose AudioTrack rejects the DSP chain.
    var audioSafeMode by remember { mutableStateOf(false) }

    // Initialize Media3 ExoPlayer
    val exoPlayer = remember(display.decoder, audioSafeMode) {
        val audioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
            
        val renderersFactory = renderers(context, display.decoder, if (audioSafeMode) null else surroundProcessor)
        // Device-aware buffering. A low-RAM / 32-bit handset cannot hold a 120 s forward
        // buffer plus a 30 s back buffer without starving the decoder, which is one of the
        // ways a movie ends on a black screen on older phones. Capable devices keep the
        // large buffer so seeking stays instant; constrained ones get a short, bounded one.
        val activityManager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val lowRamDevice = activityManager.isLowRamDevice
        val totalRamBytes = memoryInfo.totalMem
        val heapLimitBytes = activityManager.memoryClass * 1024L * 1024L

        val safeBufferBytes = minOf(
            (heapLimitBytes * 0.35).toLong(),
            (totalRamBytes / 32)
        )
        val targetBufferBytes = if (lowRamDevice) {
            // Never exceed the calculated ceiling; a fixed 32 MB floor is exactly what
            // made the "RAM-based" calculation ineffective on 1–2 GB devices.
            safeBufferBytes.toInt().coerceIn(8 * 1024 * 1024, 48 * 1024 * 1024)
        } else {
            safeBufferBytes.toInt().coerceAtLeast(32 * 1024 * 1024)
        }

        val allocator = androidx.media3.exoplayer.upstream.DefaultAllocator(true, androidx.media3.common.C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setBufferDurationsMs(
                if (lowRamDevice) 8000 else 25000,    // minBufferMs
                if (lowRamDevice) 40000 else 120000,  // maxBufferMs
                500,     // bufferForPlaybackMs (Only 0.5s needed to start instantly)
                1500     // bufferForPlaybackAfterRebufferMs (Only 1.5 seconds needed to recover)
            )
            .setTargetBufferBytes(targetBufferBytes)
            // Time-priority lets the player exceed the byte ceiling; on a constrained
            // heap the size limit must win so the allocator cannot exhaust the process.
            .setPrioritizeTimeOverSizeThresholds(!lowRamDevice)
            .setBackBuffer(if (lowRamDevice) 10000 else 30000, true)
            .build()

        ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false)
            .build().apply {
                volume = 1.0f
                playWhenReady = viewModel.isPlaying
            }
    }

    // Scrubbing preview is created lazily, only while the user is actually dragging the
    // seek bar. Previously a second ExoPlayer was built and prepared for every movie, so
    // two media codec pipelines were open at once; on older devices that exhausts the
    // hardware decoders and the main player never renders its first frame.
    var previewPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var previewItem by remember { mutableStateOf<MediaItem?>(null) }
    var previewSourceFactory by remember { mutableStateOf<androidx.media3.exoplayer.source.MediaSource.Factory?>(null) }
    val previewSupported = remember(context) {
        val manager = context.applicationContext
            .getSystemService(android.app.ActivityManager::class.java)
        (manager != null && !manager.isLowRamDevice) &&
            !android.os.Build.SUPPORTED_ABIS.contains("armeabi")
    }
    DisposableEffect(Unit) {
        onDispose {
            try { previewPlayer?.release() } catch (_: Throwable) {}
            previewPlayer = null
        }
    }

    var reloadTick by remember(entry.id) { mutableIntStateOf(0) }
    val sourceTag = remember(exoPlayer, entry.id, streamUrl, selectedCookie, reloadTick, castleAudio) { Any() }
    val audioReady = rememberCastleAudioReady(exoPlayer, viewModel, castleAudio, sourceTag)
    val activeResource = viewModel.selectedResource.takeIf { audioReady }
    var currentProgressMs by remember { mutableStateOf(viewModel.playbackProgressMs) }
    var durationMs by remember { mutableStateOf(viewModel.mediaDurationMs) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableStateOf(0L) }
    var seekFraction by remember { mutableStateOf(0f) }
    var lastSeekFinishedTime by remember { mutableStateOf(0L) }

    // Lazily create the scrubbing preview only while the seek bar is being dragged.
    // The preview decoder is released again a few seconds after the drag ends.
    LaunchedEffect(isSeeking, previewSupported) {
        if (isSeeking && previewSupported) {
            val factory = previewSourceFactory
            val item = previewItem
            if (previewPlayer == null && factory != null && item != null) {
                previewPlayer = ExoPlayer.Builder(context).build().apply {
                    volume = 0f
                    playWhenReady = false
                    setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                }
                runCatching {
                    previewPlayer?.setMediaSource(factory.createMediaSource(item))
                    previewPlayer?.prepare()
                }.onFailure { android.util.Log.e("PlayerScreen", "Preview unavailable", it) }
            }
        } else if (!isSeeking) {
            delay(4000)
            try { previewPlayer?.release() } catch (_: Throwable) {}
            previewPlayer = null
        }
    }

    fun savePosition() {
        if (!inParty && exoPlayer.currentMediaItem?.mediaId == entry.id) {
            viewModel.updatePlaybackProgress(entry, exoPlayer.currentPosition, exoPlayer.duration, true)
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, exoPlayer, entry.id) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) savePosition()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Sync native playlist next/prev buttons transitions with ViewModel selections & W2G Live Sync
    DisposableEffect(exoPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) savePosition()
                viewModel.isPlaying = playWhenReady
                // Live Sync: If host, broadcast play/pause state and current position
                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                    viewModel.syncW2GPlayback(if (playWhenReady) "play" else "pause", posSec)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_ENDED) savePosition()
                // Live Sync: When video is loaded and ready, set duration and sync initial position
                if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        durationMs = dur
                    }
                    currentProgressMs = exoPlayer.currentPosition

                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null) {
                        val initialPosMs = (viewModel.activeW2GRoom?.state?.positionSeconds ?: 0) * 1000L
                        if (initialPosMs > 0 && exoPlayer.currentPosition < 1000L) {
                            exoPlayer.seekTo(initialPosMs)
                            currentProgressMs = initialPosMs
                        }
                        if (!viewModel.isHostingW2G) {
                            val hostPlaying = viewModel.activeW2GRoom?.state?.playing == true
                            exoPlayer.playWhenReady = hostPlaying
                            viewModel.isPlaying = hostPlaying
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int
            ) {
                if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION && oldPosition.mediaItem?.mediaId == entry.id && durationMs > 0) {
                    viewModel.updatePlaybackProgress(entry, durationMs, durationMs, true)
                }
                // Live Sync: If host manually seeks, broadcast seek position
                if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) {
                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                        val posSec = (newPosition.positionMs / 1000).toInt().coerceAtLeast(0)
                        viewModel.syncW2GPlayback("seek", posSec)
                    }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (castle) return
                val langCode = playerAudioLanguageCode(viewModel)
                if (langCode != null) {
                    val audioTracks = mutableListOf<Pair<androidx.media3.common.Tracks.Group, Int>>()
                    for (group in tracks.groups) {
                        if (group.type == C.TRACK_TYPE_AUDIO) {
                            for (i in 0 until group.length) {
                                if (group.isTrackSupported(i)) audioTracks.add(group to i)
                            }
                        }
                    }
                    if (audioTracks.size > 1) {
                        val chosen = langCode.let { target ->
                            audioTracks.firstOrNull { (g, idx) ->
                                val fLang = g.getTrackFormat(idx).language?.lowercase(java.util.Locale.ROOT).orEmpty()
                                fLang == target || fLang.startsWith("$target-") ||
                                    (target == "ml" && fLang == "mal") || (target == "ta" && fLang == "tam") ||
                                    (target == "te" && fLang == "tel") || (target == "hi" && fLang == "hin") ||
                                    (target == "en" && fLang == "eng") || (target == "kn" && fLang == "kan")
                            }
                        }
                        if (chosen != null) {
                            val (g, idx) = chosen
                            val params = exoPlayer.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, idx))
                                .build()
                            exoPlayer.trackSelectionParameters = params
                        }
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem != null && mediaItem.localConfiguration?.uri?.toString() == "http://dummy.mp4") {
                    val targetEpisodeId = mediaItem.mediaId
                    val targetEpisode = viewModel.episodesList.find { it.episodeId == targetEpisodeId }
                    if (targetEpisode != null) {
                        viewModel.selectEpisode(targetEpisode)
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Live Sync: Guest auto-follows host playback state and position drift
    androidx.compose.runtime.LaunchedEffect(viewModel.activeW2GRoom?.state) {
        val state = viewModel.activeW2GRoom?.state ?: return@LaunchedEffect
        if (viewModel.isAniFam && !viewModel.isHostingW2G && !viewModel.isGuestWatchingOnOwn && exoPlayer.playbackState != androidx.media3.common.Player.STATE_IDLE) {
            val hostPlaying = state.playing == true
            val targetPosMs = (state.positionSeconds * 1000L).coerceAtLeast(0L)

            // Match play/pause
            if (exoPlayer.playWhenReady != hostPlaying) {
                exoPlayer.playWhenReady = hostPlaying
                viewModel.isPlaying = hostPlaying
            }

            // Correct position drift if greater than 2.5 seconds (2500ms)
            val currentPos = exoPlayer.currentPosition
            if (kotlin.math.abs(currentPos - targetPosMs) > 2500L) {
                exoPlayer.seekTo(targetPosMs)
            }
        }
    }

    // Keep text-track selection in sync with this episode's subtitle choice.
    // Embedded-track changes only update track parameters, never the media item.
    var paramsMediaId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(
        exoPlayer, entry.id,
        subtitleUrl,
        viewModel.selectedSubtitle?.language,
        viewModel.subtitlesOff,
        viewModel.embeddedLanguage
    ) {
        val selected = viewModel.selectedSubtitle.takeUnless { viewModel.subtitlesOff }
        val selectedTag = SubtitlePreference.languageTag(selected?.language)
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        // Drop overrides from the previous episode, but keep the exact embedded
        // track the user just picked in this one.
        if (paramsMediaId != entry.id || viewModel.embeddedLanguage == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        }
        paramsMediaId = entry.id
        exoPlayer.trackSelectionParameters = builder
            .setPreferredTextLanguage(viewModel.embeddedLanguage ?: selectedTag ?: SubtitlePreference.ENGLISH)
            .setSelectUndeterminedTextLanguage(viewModel.embeddedLanguage == SubtitlePreference.UNDETERMINED)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, viewModel.subtitlesOff || selected != null)
            .build()
    }

    LaunchedEffect(sourceTag) {
        if (streamUrl.isNotEmpty()) {
            val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setUserAgent(
                    when {
                        castle || streamUrl.contains("fcxmb.com") -> "okhttp/4.9.0"
                        viewModel.isAniFam -> "okhttp/4.12.0"
                        else -> "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
                    }
                )
                .setAllowCrossProtocolRedirects(true)
            
            val requestHeaders = mutableMapOf<String, String>()
            if (viewModel.isAniFam || streamUrl.contains("dramahot.top") || streamUrl.contains("zokoanime")) {
                requestHeaders["Referer"] = "https://zokoanime.video/"
                requestHeaders["Origin"] = "https://zokoanime.video"
            }
            if (selectedCookie.isNotEmpty()) {
                if (selectedCookie.contains("=") && (selectedCookie.contains("Referer=") || selectedCookie.contains("Origin=") || selectedCookie.contains("User-Agent="))) {
                    selectedCookie.split(";").forEach { pair ->
                        val parts = pair.split("=", limit = 2)
                        if (parts.size == 2) {
                            requestHeaders[parts[0].trim()] = parts[1].trim()
                        }
                    }
                    requestHeaders["User-Agent"]?.let { ua ->
                        httpDataSourceFactory.setUserAgent(ua)
                    }
                } else {
                    requestHeaders["Cookie"] = selectedCookie
                }
            }
            if (requestHeaders.isNotEmpty()) {
                httpDataSourceFactory.setDefaultRequestProperties(requestHeaders)
            }

            // Wrap with on-disk LRU media cache for zero-stutter seeks and zero repeated downloads
            val cacheDataSourceFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(VideoCacheManager.getCache(context))
                .setUpstreamDataSourceFactory(httpDataSourceFactory)
                .setCacheKeyFactory {
                    if (castleAudio == null) "${entry.id}|${it.uri}" else "${entry.id}|${castleAudio.id}|${it.uri}"
                }
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

            // CASTLE preview playlists are expanded in memory. Serve those
            // expanded bytes to ExoPlayer without rewriting the stream URL.
            val effectiveDataSourceFactory: androidx.media3.datasource.DataSource.Factory = if (castle && playInfo.castlePlaylists.isNotEmpty()) {
                androidx.media3.datasource.DataSource.Factory {
                    val upstream = cacheDataSourceFactory.createDataSource()
                    object : androidx.media3.datasource.DataSource {
                        private var activeSource: androidx.media3.datasource.DataSource = upstream

                        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                            upstream.addTransferListener(transferListener)
                        }

                        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                            val uriStr = dataSpec.uri.toString()
                            val matchedBytes = playInfo.castlePlaylists[uriStr]
                            activeSource = if (matchedBytes != null) {
                                androidx.media3.datasource.ByteArrayDataSource(matchedBytes)
                            } else {
                                upstream
                            }
                            return activeSource.open(dataSpec)
                        }

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                            activeSource.read(buffer, offset, length)

                        override fun getUri(): android.net.Uri? = activeSource.uri

                        override fun getResponseHeaders(): Map<String, List<String>> = activeSource.responseHeaders

                        override fun close() {
                            activeSource.close()
                        }
                    }
                }
            } else cacheDataSourceFactory

            val mediaItemBuilder = MediaItem.Builder().setMediaId(entry.id).setUri(Uri.parse(streamUrl)).setTag(sourceTag)

            val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                effectiveDataSourceFactory,
                androidx.media3.extractor.DefaultExtractorsFactory()
            )
            val item = mediaItemBuilder.build()
            val mediaSource = if (castleAudio != null) {
                castleMediaSource(item, castleAudio, effectiveDataSourceFactory, mediaSourceFactory)
            } else mediaSourceFactory.createMediaSource(item)
            if (castle) {
                exoPlayer.volume = if (castleAudio == null) 1f else 0f
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setPreferredAudioLanguage(castleAudio?.language)
                    .build()
            }

            // A subtitle/quality change rebuilds the same media item, so keep its
            // live position, speed and play state. A different episode uses its own
            // saved position instead of the outgoing episode's.
            val sameEpisode = exoPlayer.currentMediaItem?.mediaId == entry.id
            val restorePositionMs = (if (sameEpisode) exoPlayer.currentPosition else viewModel.playbackProgressMs)
                .coerceAtLeast(0L)
            val restoreSpeed = if (sameEpisode) exoPlayer.playbackParameters.speed else 1f
            var positionApplied = false

            val currentEpisode = viewModel.currentEpisode
            val episodes = viewModel.episodesList
            if (subject.isTvShow && episodes.isNotEmpty() && currentEpisode != null) {
                val currentIndex = episodes.indexOfFirst { it.episodeId == currentEpisode.episodeId }
                if (currentIndex != -1) {
                    val mediaSources = episodes.map { ep ->
                        if (ep.episodeId == currentEpisode.episodeId) {
                            mediaSource
                        } else {
                            mediaSourceFactory.createMediaSource(
                                MediaItem.Builder()
                                    .setMediaId(ep.episodeId)
                                    .setUri(Uri.parse("http://dummy.mp4"))
                                    .build()
                            )
                        }
                    }
                    exoPlayer.setMediaSources(mediaSources, currentIndex, restorePositionMs)
                    positionApplied = true
                } else {
                    exoPlayer.setMediaSource(mediaSource)
                }
            } else {
                exoPlayer.setMediaSource(mediaSource)
            }
            exoPlayer.prepare()
            if (!positionApplied && restorePositionMs > 0) {
                exoPlayer.seekTo(restorePositionMs)
            }
            if (sameEpisode && restoreSpeed != 1f) {
                exoPlayer.setPlaybackSpeed(restoreSpeed)
            }
            if (!sameEpisode) {
                // Movies autoplay as soon as their player page opens. Keep the opening
                // frame paused only while the pre-roll is being attempted; episodes
                // retain their existing startup behavior.
                if (!subject.isTvShow) viewModel.isPlaying = true
                exoPlayer.playWhenReady = if (!subject.isTvShow && !movieAdHandled.contains("PRE_ROLL")) {
                    false
                } else {
                    viewModel.isPlaying
                }
            }

            // Remember what a scrubbing preview would need. No player or decoder is
            // created here; that happens only if the user opens the seek preview.
            try {
                previewItem = mediaItemBuilder.build()
                previewSourceFactory = mediaSourceFactory
            } catch (e: Throwable) {
                android.util.Log.e("PlayerScreen", "Failed to remember preview source", e)
            }
        }
    }

    // Play/Pause sync. Keep a new movie paused until its pre-roll attempt has
    // finished, and never let state updates restart the movie underneath an ad.
    LaunchedEffect(exoPlayer, viewModel.isPlaying, movieAdShowing) {
        val waitingForMoviePreRoll = !subject.isTvShow &&
            !movieAdHandled.contains("PRE_ROLL")
        if (movieAdShowing || waitingForMoviePreRoll) {
            if (exoPlayer.playWhenReady) exoPlayer.pause()
        } else if (viewModel.isPlaying != exoPlayer.playWhenReady) {
            exoPlayer.playWhenReady = viewModel.isPlaying
        }
    }

    // Buffering listener
    var isBuffering by remember { mutableStateOf(false) }
    var firstFrameRendered by remember(entry.id) { mutableStateOf(false) }
    var playerError by remember(entry.id) { mutableStateOf<String?>(null) }
    var recoveryAttempts by remember(entry.id) { mutableStateOf(0) }
    DisposableEffect(exoPlayer, entry.id) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = (state == androidx.media3.common.Player.STATE_BUFFERING)
            }

            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                isBuffering = false
                val message = describePlayerError(error)
                // One bounded, error-specific retry: transient I/O and decoder
                // initialisation errors can recover on a fresh prepare, but a
                // deterministic failure (bad container, DRM, 404) must not loop.
                val audioFailure = error.errorCode ==
                    androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
                val transient = error.errorCode in listOf(
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                )
                if (audioFailure && !audioSafeMode) {
                    // Retry once with the standard audio sink before showing an error.
                    audioSafeMode = true
                    playerError = null
                    return
                }
                if (transient && recoveryAttempts < 1) {
                    recoveryAttempts++
                    playerError = null
                    reloadTick++
                } else {
                    playerError = message
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // A player that buffers forever never emits an error, so the loading state has to
    // be bounded. This is what turned "slow" into an unexplained blank screen.
    LaunchedEffect(isBuffering, playerError, reloadTick) {
        if (isBuffering && playerError == null) {
            delay(if (firstFrameRendered) 45_000 else 30_000)
            if (isBuffering && playerError == null) {
                playerError = if (firstFrameRendered) {
                    "Playback stopped responding while buffering. Check your connection and try again."
                } else {
                    "This video did not start. The source may be slow, expired, or in a format this device cannot decode."
                }
            }
        }
    }

    // Auto-hide controller when playing
    LaunchedEffect(isControllerVisible, viewModel.isPlaying, isSeeking) {
        if (isControllerVisible && viewModel.isPlaying && !isSeeking) {
            delay(4000)
            isControllerVisible = false
        }
    }

    // Full Lock lifecycle: entering the lock shows the unlock glyph briefly and
    // then hides it; the player stays locked. Re-scheduling on lockIconTick is
    // what makes every reveal restart the 3s countdown.
    LaunchedEffect(fullScreenLocked, lockIconTick) {
        if (!fullScreenLocked) {
            lockIconVisible = false
            return@LaunchedEffect
        }
        lockIconVisible = true
        delay(3000)
        lockIconVisible = false
    }

    // Normal controller and Full Lock are mutually exclusive: while locked, any
    // leftover controller visibility must not keep the control overlay alive.
    LaunchedEffect(fullScreenLocked) {
        if (fullScreenLocked) {
            isControllerVisible = false
            gestureHud = null
        }
    }

    // Speed sync
    var selectedSpeed by viewModel.sessionPlaybackSpeed
    LaunchedEffect(exoPlayer, selectedSpeed) {
        exoPlayer.setPlaybackSpeed(selectedSpeed)
    }

    if (activeSheet == "player_settings") {
        val choices = remember(playInfo.subTitleList) {
            val seen = mutableMapOf<String, Int>()
            playInfo.subTitleList.distinctBy { it.url }.associateBy { track ->
                val label = track.language.ifBlank { "Captions" }
                val number = (seen[label] ?: 0) + 1
                seen[label] = number
                if (number == 1) label else "$label ($number)"
            }
        }
        UniversalPlayerSheet(
            player = exoPlayer,
            speed = selectedSpeed,
            onSpeed = { selectedSpeed = it },
            resizeMode = display.resize,
            onResizeMode = { display.resize = it },
            subtitleLanguages = choices.keys.toList(),
            selectedSubtitleLanguage = choices.entries.firstOrNull { it.value.url == subtitleUrl }?.key,
            subtitlesOff = viewModel.subtitlesOff,
            onSelectSubtitle = { label -> viewModel.chooseSubtitle(choices[label]) },
            onRetrySubtitles = { captionRetry++; viewModel.refreshSubtitles() },
            subtitleScale = display.scale,
            onSubtitleScale = { display.scale = it },
            subtitleColor = display.color,
            onSubtitleColor = { display.color = it },
            subtitleBackground = display.background,
            onSubtitleBackground = { display.background = it },
            subtitlePosition = display.position,
            onSubtitlePosition = { display.position = it },
            subtitleDelayMs = subtitleDelayMs,
            onSubtitleDelay = { subtitleDelayMs = it },
            onDismiss = { activeSheet = null },
            onEmbedded = viewModel::chooseEmbedded,
            onAutoSubtitle = viewModel::chooseAutomaticSubtitle,
            captionFailed = captionFailed,
            display = display,
            surround = surroundProcessor,
            extraPlayback = {
                PlayerPlaybackSettings(viewModel, subject, isCastConnected, display) { activeSheet = null }
            },
            extraVideo = { PlayerVideoSettings(viewModel, playInfo) },
            castleAudio = castleAudio,
            extraAudio = { PlayerAudioSettings(viewModel, subject, { exoPlayer.currentPosition }, activeResource) { activeSheet = null } }
        )
    }

    downloadOptions?.let { options ->
        UniversalDownloadDialog(
            options = options,
            resolveVariant = viewModel::downloadVariantOptions,
            onDismiss = { downloadOptions = null },
            onConfirm = { choice ->
                viewModel.startDownloadSelection(context, options.subject, choice)
                downloadOptions = null
            }
        )
    }

    // Dynamic resolution constraint selector
    LaunchedEffect(exoPlayer, entry.id, selectedStream) {
        val q = selectedStream?.quality ?: "Auto"
        val (maxWidth, maxHeight) = when {
            q.contains("4k", ignoreCase = true) || q.contains("2160") -> Pair(3840, 2160)
            q.contains("2k", ignoreCase = true) || q.contains("1440") -> Pair(2560, 1440)
            q.contains("1080") -> Pair(1920, 1080)
            q.contains("720") -> Pair(1280, 720)
            q.contains("480") -> Pair(854, 480)
            q.contains("360") -> Pair(640, 360)
            q.contains("240") -> Pair(426, 240)
            else -> Pair(Integer.MAX_VALUE, Integer.MAX_VALUE)
        }
        try {
            val builder = exoPlayer.trackSelectionParameters.buildUpon()
            if (q == "Auto") {
                builder.clearVideoSizeConstraints()
                builder.setForceHighestSupportedBitrate(false)
            } else {
                builder.setMaxVideoSize(maxWidth, maxHeight)
                // Force ExoPlayer to pick the highest possible quality within this cap immediately
                // instead of waiting for adaptive bandwidth estimation to trigger a switch
                builder.setForceHighestSupportedBitrate(true)
            }
            exoPlayer.trackSelectionParameters = builder.build()
        } catch (e: Exception) {
            // Log fallback or safety
        }
    }

    // Castle sets its audio parameters together with the media source.
    LaunchedEffect(exoPlayer, entry.id, viewModel.selectedResource) {
        if (!castle) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setPreferredAudioLanguage(playerAudioLanguageCode(viewModel)).build()
        }
    }

    // Movie-only pre-roll: wait for Media3 READY, not ViewModel.isPlaying.
    // The latter is updated by ExoPlayer's pause callback and can otherwise create
    // a deadlock where neither the ad nor the movie ever starts.
    LaunchedEffect(exoPlayer, entry.id, subject.isTvShow) {
        if (subject.isTvShow || movieAdHandled.contains("PRE_ROLL")) return@LaunchedEffect
        while (exoPlayer.playbackState != androidx.media3.common.Player.STATE_READY &&
            exoPlayer.playbackState != androidx.media3.common.Player.STATE_ENDED) {
            delay(100)
        }
        if (exoPlayer.playbackState != androidx.media3.common.Player.STATE_READY ||
            movieAdHandled.contains("PRE_ROLL")) return@LaunchedEffect

        movieAdHandled.add("PRE_ROLL")
        val savedPosition = exoPlayer.currentPosition.coerceAtLeast(0L)
        // Movie screens are configured to autoplay. Do not derive this from isPlaying:
        // it may have been set false by the intentional pre-roll pause.
        val shouldResume = true
        val activity = context as? android.app.Activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            viewModel.isPlaying = true
            exoPlayer.playWhenReady = true
            return@LaunchedEffect
        }

        movieAdShowing = true
        exoPlayer.pause()
        try {
            com.example.ads.UnityMovieAds.showPreRoll(activity)
        } catch (t: Throwable) {
            android.util.Log.w("PlayerScreen", "Movie pre-roll failed open", t)
        } finally {
            if (exoPlayer.currentMediaItem?.mediaId == entry.id) {
                exoPlayer.seekTo(savedPosition)
                movieAdShowing = false
                viewModel.isPlaying = shouldResume
                exoPlayer.playWhenReady = shouldResume
            } else {
                movieAdShowing = false
            }
        }
    }

    // Movie mid-rolls: if a seek jumps across multiple thresholds, mark earlier
    // thresholds as skipped and show only the highest currently crossed slot.
    // The episode path below remains exactly as it was.
    LaunchedEffect(exoPlayer, entry.id, subject.isTvShow) {
        if (subject.isTvShow) return@LaunchedEffect
        while (true) {
            delay(500)
            if (!exoPlayer.playWhenReady || movieAdShowing ||
                exoPlayer.playbackState != androidx.media3.common.Player.STATE_READY) continue
            val duration = exoPlayer.duration
            if (duration <= 0L) continue

            val position = exoPlayer.currentPosition.coerceAtLeast(0L)
            val fraction = position.toDouble() / duration.toDouble()
            val targetSlot = when {
                fraction >= 0.75 && !movieAdHandled.contains("MID_75") -> "MID_75"
                fraction >= 0.50 && !movieAdHandled.contains("MID_50") -> "MID_50"
                fraction >= 0.25 && !movieAdHandled.contains("MID_25") -> "MID_25"
                else -> null
            } ?: continue

            // Mark every earlier crossed slot as handled, but fire only targetSlot.
            if (fraction >= 0.25) movieAdHandled.add("MID_25")
            if (fraction >= 0.50) movieAdHandled.add("MID_50")
            if (fraction >= 0.75) movieAdHandled.add("MID_75")

            val savedPosition = position
            val shouldResume = exoPlayer.playWhenReady
            val activity = context as? android.app.Activity
            if (activity == null || activity.isFinishing || activity.isDestroyed) continue

            movieAdShowing = true
            exoPlayer.pause()
            try {
                com.example.ads.UnityMovieAds.showMidRoll(activity)
            } catch (t: Throwable) {
                android.util.Log.w("PlayerScreen", "Movie $targetSlot failed open", t)
            } finally {
                if (exoPlayer.currentMediaItem?.mediaId == entry.id) {
                    exoPlayer.seekTo(savedPosition)
                    exoPlayer.playWhenReady = shouldResume
                }
                movieAdShowing = false
            }
        }
    }

    // Listen to player progress ticking
    LaunchedEffect(exoPlayer, viewModel.isPlaying) {
        if (viewModel.isPlaying) {
            while (true) {
                if (!isSeeking && System.currentTimeMillis() - lastSeekFinishedTime > 1200L) {
                    val pos = exoPlayer.currentPosition
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        currentProgressMs = pos
                        durationMs = dur
                        if (!inParty && exoPlayer.currentMediaItem?.mediaId == entry.id) viewModel.updatePlaybackProgress(entry, pos, dur)
                    }
                }
                delay(1000)
            }
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            savePosition()
            exoPlayer.release()
        }
    }

    val activity = context as? android.app.Activity
    val isInPip = activity?.isInPictureInPictureMode ?: false

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                // Full-screen touch shield so vertical drags/scrolls never reach underlying screens.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (!isFullscreen) Modifier.statusBarsPadding() else Modifier)
        ) {

            // Top Bar in Portrait W2G Mode (matches AniFam official W2G UI)
            val activeRoom = viewModel.activeW2GRoom
            if (!isFullscreen && !isInPip && viewModel.isAniFam && activeRoom != null) {
                val room = activeRoom
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            viewModel.leaveActiveW2GRoom()
                            viewModel.selectedSubject = null
                            viewModel.playInfo = null
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Leave Watch Party", tint = Color.White)
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = room.name?.ifEmpty { null } ?: room.host?.name ?: "Watch Party",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val epNumber = room.episode?.episodeNumber ?: viewModel.currentEpisode?.episodeNumber ?: 1
                        val subText = "${room.anime?.title ?: subject.name} - Ep $epNumber"
                        Text(
                            text = subText,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    TextButton(
                        onClick = {
                            viewModel.leaveActiveW2GRoom()
                            viewModel.selectedSubject = null
                            viewModel.playInfo = null
                        }
                    ) {
                        Text(
                            text = if (viewModel.isHostingW2G) "End room" else "Leave room",
                            color = Color(0xFFEF4444),
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp
                        )
                    }
                }
            }

            // Player Container (Always present in tree at index 0)
        Box(
            modifier = if (isFullscreen || isInPip) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxWidth()
                    .height(playerHeight)
            }
        ) {
            if (streamUrl.isNotEmpty()) {
                AndroidView(
                    factory = { ctx ->
                        val view = android.view.LayoutInflater.from(ctx).inflate(com.example.R.layout.texture_player_view, null) as androidx.media3.ui.PlayerView
                        view.keepScreenOn = true
                        view.isHapticFeedbackEnabled = false
                        view.isSoundEffectsEnabled = false
                        view.layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        view.apply {
                            subtitleView?.setViewType(androidx.media3.ui.SubtitleView.VIEW_TYPE_CANVAS)
                            val cleanStyle = androidx.media3.ui.CaptionStyleCompat(
                                android.graphics.Color.WHITE,
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                                androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                android.graphics.Color.BLACK,
                                null
                            )
                            subtitleView?.setStyle(cleanStyle)
                        }
                    },
                    update = { view ->
                        if (view.player != exoPlayer) view.player = exoPlayer
                        view.resizeMode = display.resize
                        view.subtitleView?.setStyle(
                            androidx.media3.ui.CaptionStyleCompat(
                                display.color,
                                android.graphics.Color.argb((display.background * 255).toInt(), 0, 0, 0),
                                android.graphics.Color.TRANSPARENT,
                                androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                android.graphics.Color.BLACK,
                                null
                            )
                        )
                        view.subtitleView?.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f * display.scale)
                        view.subtitleView?.setBottomPaddingFraction(display.position)
                    },
                    onRelease = { view ->
                        view.player = null
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = videoZoom
                            scaleY = videoZoom
                            translationX = videoPanX
                            translationY = videoPanY
                        }
                )

                if (subtitleUrl != null && !viewModel.subtitlesOff) {
                    ExternalCaptions(exoPlayer, subtitleUrl, false, captionRetry, subtitleDelayMs, display.scale,
                        display.color, display.background, display.position, headers = previewHeaders) { captionFailed = it }
                }
                // Full-surface gestures sit below the visible controls.
                val density = androidx.compose.ui.platform.LocalDensity.current
                val coroutineScope = rememberCoroutineScope()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .playerDragGestures(
                            player = exoPlayer,
                            seekEnabled = !seekLocked && !fullScreenLocked,
                            enabled = !fullScreenLocked,
                            onHud = { gestureHud = it },
                            onSeekCommit = { target ->
                                currentProgressMs = target
                                exoPlayer.seekTo(target)
                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                    val posSec = (target / 1000).toInt().coerceAtLeast(0)
                                    viewModel.syncW2GPlayback("seek", posSec)
                                }
                            }
                        )
                        .playerPinchZoom(
                            // Zoom is view-only, but it must not be usable while the player
                            // is locked: the lock contract blocks every gesture except reveal.
                            enabled = lock == PlayerLock.UNLOCKED && !fullScreenLocked,
                            onTransform = { factor, pan ->
                                val next = (videoZoom * factor).coerceIn(1f, 3f)
                                videoZoom = when {
                                    next < 1.06f -> 1f
                                    kotlin.math.abs(next - 1.25f) < 0.04f -> 1.25f
                                    else -> next
                                }
                                val maxX = (videoZoom - 1f) * playerBoxSize.width / 2f
                                val maxY = (videoZoom - 1f) * playerBoxSize.height / 2f
                                videoPanX = if (videoZoom <= 1.001f) 0f else (videoPanX + pan.x).coerceIn(-maxX, maxX)
                                videoPanY = if (videoZoom <= 1.001f) 0f else (videoPanY + pan.y).coerceIn(-maxY, maxY)
                                zoomIndicator = true
                            }
                        )
                        .onGloballyPositioned { playerBoxSize = it.size }
                        .pointerInput(exoPlayer, lock) {
                            if (fullScreenLocked) {
                                // Locked: the only accepted gesture is a single tap that
                                // briefly reveals the unlock glyph. The player remains
                                // locked; seeking, double-tap, brightness, volume and
                                // long-press speed stay blocked because no other detector
                                // is installed in this branch.
                                detectTapGestures(onTap = { lockIconTick += 1 })
                                return@pointerInput
                            }
                            progressiveTapGestures(
                                player = exoPlayer,
                                onSingleTap = {
                                    isControllerVisible = !isControllerVisible
                                },
                                onCenterDoubleTap = {
                                    if (exoPlayer.isPlaying) {
                                        exoPlayer.pause()
                                        viewModel.isPlaying = false
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                            val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                            viewModel.syncW2GPlayback("pause", posSec)
                                        }
                                        doubleTapActionSide = "center"
                                        doubleTapActionText = "PAUSE"
                                    } else {
                                        exoPlayer.play()
                                        viewModel.isPlaying = true
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                            val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                            viewModel.syncW2GPlayback("play", posSec)
                                        }
                                        doubleTapActionSide = "center"
                                        doubleTapActionText = "PLAY"
                                    }
                                    gestureAnimTrigger = System.currentTimeMillis()
                                },
                                onSeekStep = { left, accumulatedSeconds ->
                                    // Each tap adds exactly five seconds; `accumulatedSeconds` is
                                    // only the running total shown in the HUD, never an extra seek.
                                    if (seekLocked) {
                                        doubleTapActionSide = if (left) "left" else "right"
                                        doubleTapActionText = "LOCKED"
                                        gestureAnimTrigger = System.currentTimeMillis()
                                    } else {
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                            viewModel.isGuestWatchingOnOwn = true
                                        }
                                        val current = exoPlayer.currentPosition
                                        val dur = exoPlayer.duration
                                        val target = if (left) {
                                            (current - 5_000L).coerceAtLeast(0L)
                                        } else if (dur > 0) {
                                            (current + 5_000L).coerceAtMost(dur)
                                        } else {
                                            current + 5_000L
                                        }
                                        exoPlayer.seekTo(target)
                                        currentProgressMs = target
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                            val posSec = (target / 1000).toInt().coerceAtLeast(0)
                                            viewModel.syncW2GPlayback("seek", posSec)
                                        }
                                        doubleTapActionSide = if (left) "left" else "right"
                                        doubleTapActionText = (if (left) "-" else "+") + "${accumulatedSeconds}s"
                                        gestureAnimTrigger = System.currentTimeMillis()
                                    }
                                }
                            )
                        }
                )

                // Double-Tap Animated Feedback Badges
                LaunchedEffect(gestureAnimTrigger) {
                    if (gestureAnimTrigger > 0L) {
                        delay(750)
                        doubleTapActionSide = null
                        doubleTapActionText = null
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = doubleTapActionSide != null,
                    enter = fadeIn(tween(150)) + scaleIn(tween(150)),
                    exit = fadeOut(tween(250)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (doubleTapActionSide) {
                            "left" -> Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(0.38f)
                                    .align(Alignment.CenterStart),
                                contentAlignment = Alignment.Center
                            ) {
                                PlayerTapBadge(
                                    icon = Icons.Filled.FastRewind,
                                    text = doubleTapActionText ?: "-5s"
                                )
                            }
                            "right" -> Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(0.38f)
                                    .align(Alignment.CenterEnd),
                                contentAlignment = Alignment.Center
                            ) {
                                PlayerTapBadge(
                                    icon = Icons.Filled.FastForward,
                                    text = doubleTapActionText ?: "+5s"
                                )
                            }
                            "center" -> Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                PlayerTapBadge(
                                    icon = if (viewModel.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                    text = doubleTapActionText ?: "",
                                    circular = true
                                )
                            }
                        }
                    }
                }

                // Custom Compose Playback Controller Overlay
                androidx.compose.animation.AnimatedVisibility(
                    visible = isControllerVisible && !isInPip && !fullScreenLocked,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Top Bar: Back button on the left, Settings gear on the right
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopStart)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent)
                                    )
                                )
                                .statusBarsPadding()
                                .clickable(enabled = false) {} // block click-through
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            if (viewModel.activeW2GRoom == null || isFullscreen) {
                                IconButton(onClick = {
                                    if (viewModel.activeW2GRoom != null) {
                                        viewModel.leaveActiveW2GRoom()
                                        viewModel.selectedSubject = null
                                    }
                                    viewModel.playInfo = null
                                    val activity = context as? android.app.Activity
                                    if (activity != null) {
                                        activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                        activity.window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                                    }
                                }) {
                                    Icon(
                                        Icons.Filled.ArrowBack,
                                        contentDescription = "Close Player",
                                        tint = Color.White
                                    )
                                }
                            } else {
                                Spacer(modifier = Modifier.size(36.dp))
                            }
                            
                            // Top Right Icons: Sync with host (if watching on own), Download (hidden in W2G party mode) and Settings Gear
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G && viewModel.isGuestWatchingOnOwn) {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = Color(0xFFEF4444),
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable {
                                                viewModel.isGuestWatchingOnOwn = false
                                                val state = viewModel.activeW2GRoom?.state
                                                val targetPosMs = (state?.positionSeconds ?: 0) * 1000L
                                                exoPlayer.seekTo(targetPosMs)
                                                val hostPlaying = state?.playing == true
                                                exoPlayer.playWhenReady = hostPlaying
                                                viewModel.isPlaying = hostPlaying
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Refresh,
                                                contentDescription = "Sync with host",
                                                tint = Color.White,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "Sync with host",
                                                color = Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }

                                if (viewModel.activeW2GRoom == null) {
                                    IconButton(onClick = { openDownloadDialog() }) {
                                        Icon(
                                            Icons.Filled.Download,
                                            contentDescription = "Download Video",
                                            tint = Color.White
                                        )
                                    }
                                }
                                
                                if (viewModel.activeW2GRoom == null) {
                                    IconButton(onClick = {
                                        activeSheet = "player_settings"
                                    }) {
                                        Icon(
                                            Icons.Filled.Settings,
                                            contentDescription = "Player Settings",
                                            tint = Color.White
                                        )
                                    }
                                }
                            }
                        }

                        // Bottom Controls: Floating Seek Preview + Controls Row
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomStart)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))
                                    )
                                )
                                .then(if (isFullscreen) Modifier.navigationBarsPadding() else Modifier)
                                .clickable(enabled = false) {} // block click-through
                        ) {
                            // Floating Seek Preview Popup (above the seekbar, never clipped!)
                            androidx.compose.animation.AnimatedVisibility(
                                visible = isSeeking,
                                enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                                exit = fadeOut(tween(120))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Spacer(modifier = Modifier.size(32.dp))
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 8.dp)
                                    ) {
                                        SeekPreviewPopup(
                                            seekMs = seekPositionMs,
                                            fraction = seekFraction,
                                            previewPlayer = previewPlayer
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(120.dp))
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Previous episode
                                if (subject.isTvShow) {
                                    val episodeIndex = viewModel.episodesList.indexOfFirst {
                                        it.episodeId == viewModel.currentEpisode?.episodeId
                                    }
                                    IconButton(
                                        onClick = {
                                            viewModel.episodesList.getOrNull(episodeIndex - 1)?.let(viewModel::selectEpisode)
                                        },
                                        enabled = episodeIndex > 0,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.SkipPrevious,
                                            contentDescription = "Previous episode",
                                            tint = if (episodeIndex > 0) Color.White else Color.White.copy(alpha = 0.3f),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                                // Play/Pause Button
                                IconButton(
                                    onClick = {
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                            viewModel.isGuestWatchingOnOwn = true
                                        }
                                        if (exoPlayer.isPlaying) {
                                            exoPlayer.pause()
                                            viewModel.isPlaying = false
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                viewModel.syncW2GPlayback("pause", posSec)
                                            }
                                        } else {
                                            exoPlayer.play()
                                            viewModel.isPlaying = true
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                viewModel.syncW2GPlayback("play", posSec)
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        if (viewModel.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                if (subject.isTvShow) {
                                    val episodeIndex = viewModel.episodesList.indexOfFirst {
                                        it.episodeId == viewModel.currentEpisode?.episodeId
                                    }
                                    IconButton(
                                        onClick = {
                                            viewModel.episodesList.getOrNull(episodeIndex + 1)?.let(viewModel::selectEpisode)
                                        },
                                        enabled = episodeIndex >= 0 && episodeIndex < viewModel.episodesList.lastIndex,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.SkipNext,
                                            contentDescription = "Next episode",
                                            tint = if (episodeIndex in 0 until viewModel.episodesList.lastIndex) Color.White else Color.White.copy(alpha = 0.3f),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }

                                // Video Progress Bar (Thin, crisp line with a single clean circular thumb dot)
                                VideoProgressBar(
                                    currentPositionMs = if (isSeeking) seekPositionMs else currentProgressMs,
                                    durationMs = durationMs,
                                    onSeek = { seekPositionMs = it },
                                    onSeekFinished = { targetMs ->
                                        lastSeekFinishedTime = System.currentTimeMillis()
                                        currentProgressMs = targetMs
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                            viewModel.isGuestWatchingOnOwn = true
                                        }
                                        exoPlayer.seekTo(targetMs)
                                        if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                            val posSec = (targetMs / 1000).toInt().coerceAtLeast(0)
                                            viewModel.syncW2GPlayback("seek", posSec)
                                        }
                                    },
                                    onSeekingChanged = { seeking, ms, frac ->
                                        isSeeking = seeking
                                        if (seeking) {
                                            isControllerVisible = true
                                        }
                                        seekPositionMs = ms
                                        seekFraction = frac
                                    },
                                    enabled = !seekLocked,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp)
                                )

                                // Position / Duration text (e.g. 00:03/02:05)
                                Text(
                                    text = "${formatTime(if (isSeeking) seekPositionMs else currentProgressMs)}/${formatTime(durationMs)}",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )

                            Spacer(modifier = Modifier.width(12.dp))

                            // PIP Button
                            IconButton(
                                onClick = {
                                    val activity = context as? android.app.Activity
                                    if (activity != null) {
                                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                            activity.enterPictureInPictureMode(
                                                android.app.PictureInPictureParams.Builder().build()
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Filled.PictureInPicture,
                                    contentDescription = "PiP Mode",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            // Fullscreen Toggle Button
                            IconButton(
                                onClick = {
                                    // Toggle the explicit landscape lock. Exiting does not
                                    // force portrait: the device orientation takes over again,
                                    // so a held phone stays landscape without a jump.
                                    manualFullscreen = !manualFullscreen
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = if (manualFullscreen || isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                    contentDescription = "Toggle Fullscreen",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }

                // Lock control: shown with the normal controls while unlocked, and
                // driven by its own visibility flag while Full Lock is active so it
                // can disappear without unlocking the player.
                if (!isInPip && (lockIconVisible || (isControllerVisible && !fullScreenLocked))) {
                    PlayerLockControl(
                        lock = lock,
                        preferFull = display.fullLock,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(top = 56.dp, end = 10.dp)
                            // Keep the tiny unlock target comfortably tappable when
                            // the glyph is the only thing on screen.
                            .then(if (fullScreenLocked && lockIconVisible) Modifier.padding(4.dp) else Modifier)
                    ) {
                        lock = it
                        gestureHud = null
                        if (it == PlayerLock.FULL) {
                            // Hide everything else the instant Full Lock engages.
                            isControllerVisible = false
                            lockIconVisible = true
                            lockIconTick += 1
                        } else {
                            isControllerVisible = true
                            lockIconVisible = false
                        }
                    }
                }

                PlayerGestureHud(
                    hud = gestureHud,
                    modifier = Modifier.align(Alignment.Center)
                )

                // Minimal zoom read-out; tapping it returns to Fit immediately.
                if (zoomIndicator && videoZoom > 1.01f && !isInPip) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 14.dp)
                            .liquidGlass(radius = 16.dp, tint = Color.Black, alpha = 0.46f, elevation = 3.dp)
                            .clickable {
                                videoZoom = 1f
                                videoPanX = 0f
                                videoPanY = 0f
                                zoomIndicator = false
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (videoZoom == 1.25f) "Fill · tap for Fit" else "${(videoZoom * 100).toInt()}% · tap for Fit",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                LaunchedEffect(zoomIndicator) {
                    if (zoomIndicator) {
                        delay(1600)
                        zoomIndicator = false
                    }
                }

                // Buffering stays visible even after the controller auto-hides.
                if (isBuffering && !isInPip) {
                    BufferingMorphIndicator(
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                // A fatal playback error must never leave the user on a blank screen with
                // no explanation. The message names the actual failure and offers a retry.
                playerError?.takeIf { !isInPip }?.let { message ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.86f))
                            .clickable(enabled = false) {},
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 28.dp)
                        ) {
                            Icon(
                                Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = "Playback stopped",
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = message,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 13.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(
                                    onClick = {
                                        playerError = null
                                        recoveryAttempts = 0
                                        firstFrameRendered = false
                                        reloadTick++
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.White)
                                ) {
                                    Text("Retry", color = Color.Black)
                                }
                                TextButton(onClick = { viewModel.playInfo = null }) {
                                    Text("Close", color = Color.White)
                                }
                            }
                        }
                    }
                }

                // Transparent click catcher overlay on player view when bottom sheet is active
                if (activeSheet != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { activeSheet = null }
                    )
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CineVaultMorphLoader(size = 56.dp)
                }
            }
        }

        // Portrait Details panel scroll container at bottom (only in portrait mode)
        if (!fullScreenLocked && !isFullscreen && !isInPip) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (viewModel.isAniFam && viewModel.activeW2GRoom != null) {
                    // Dedicated W2G Watch Party Screen (matches image 2)
                    W2GPartyPlayerBottomView(
                        room = viewModel.activeW2GRoom!!,
                        viewModel = viewModel,
                        context = context,
                        onSyncWithHost = {
                            viewModel.isGuestWatchingOnOwn = false
                            val state = viewModel.activeW2GRoom?.state
                            val targetPosMs = (state?.positionSeconds ?: 0) * 1000L
                            exoPlayer.seekTo(targetPosMs)
                            val hostPlaying = state?.playing == true
                            exoPlayer.playWhenReady = hostPlaying
                            viewModel.isPlaying = hostPlaying
                        }
                    )
                } else {
                    // Movies have no episode list. Keep their metadata within a compact card.
                    if (!subject.isTvShow) {
                        Column(Modifier.fillMaxWidth().glass(18.dp).padding(16.dp)) {
                            Text(subject.name, color = TextPrimary, fontWeight = FontWeight.Bold)
                            Text(listOfNotNull(subject.duration, selectedStream?.quality, activeResource?.name,
                                viewModel.selectedSubtitle?.language).filter { it.isNotBlank() }.joinToString(" · "), color = TextSecondary)
                        }
                    } else
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .glass(18.dp)
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        // Resource, Season and Inline Download Trigger
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 16.dp)
                        ) {
                            // Resource trigger button
                            if (subject.resourceDetectors.isNotEmpty()) {
                                Button(
                                    onClick = { activeSheet = "player_settings" },
                                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianCard),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    val currentDub = activeResource?.name ?: if (castle) "Audio" else if (viewModel.isAniFam) "Sub" else "Original Audio"
                                    Text(
                                        text = "$currentDub ▾",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }

                            // Season trigger button (only for TV Shows, hidden for AniFam)
                            if (subject.isTvShow && viewModel.seasonsList.isNotEmpty() && !viewModel.isAniFam) {
                                Button(
                                    onClick = { activeSheet = "player_settings" },
                                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianCard),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "Season ${viewModel.selectedSeason.toString().padStart(2, '0')} ▾",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }


                            // Download Icon / Cancel button
                            if (subject.isTvShow) {
                                IconButton(onClick = ::openDownloadDialog) {
                                    Icon(Icons.Filled.Download, contentDescription = "Download episodes", tint = Color.White)
                                }
                            }

                            // W2G Watch Party Button (AniFam only)
                            if (viewModel.isAniFam) {
                                var showCreateW2GDialog by remember { mutableStateOf(false) }
                                var showAuthSheet by remember { mutableStateOf(false) }
                                var createdRoomCode by remember { mutableStateOf<String?>(null) }
                                var isCreatingW2G by remember { mutableStateOf(false) }

                                androidx.compose.runtime.LaunchedEffect(viewModel.isLoggedIn) {
                                    if (viewModel.isLoggedIn) {
                                        showAuthSheet = false
                                    }
                                }

                                Button(
                                    onClick = {
                                        if (!viewModel.isLoggedIn) {
                                            showAuthSheet = true
                                            return@Button
                                        }
                                        if (viewModel.activeW2GRoom != null) {
                                            Toast.makeText(context, "Already in Watch Party (${viewModel.activeW2GRoom?.public_id})", Toast.LENGTH_SHORT).show()
                                        } else {
                                            isCreatingW2G = true
                                            viewModel.createW2GRoomForCurrentEpisode(
                                                onSuccess = { code ->
                                                    isCreatingW2G = false
                                                    createdRoomCode = code
                                                    showCreateW2GDialog = true
                                                },
                                                onError = { err ->
                                                    isCreatingW2G = false
                                                    if (err == "AUTH_REQUIRED") {
                                                        showAuthSheet = true
                                                    } else if (err != "ACTIVE_ROOM_EXISTS") {
                                                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            )
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (viewModel.activeW2GRoom != null) CinematicRed else ObsidianCard
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    if (isCreatingW2G) {
                                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(16.dp))
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.Groups,
                                            contentDescription = "Watch Together",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (viewModel.activeW2GRoom != null) "In Party" else "W2G",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                if (showAuthSheet) {
                                    androidx.compose.ui.window.Dialog(
                                        onDismissRequest = { showAuthSheet = false },
                                        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
                                    ) {
                                        Surface(
                                            modifier = Modifier.fillMaxSize(),
                                            color = ObsidianDark
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .statusBarsPadding()
                                                    .navigationBarsPadding()
                                                    .padding(16.dp)
                                            ) {
                                                AuthSheet(
                                                    viewModel = viewModel,
                                                    onDismiss = { showAuthSheet = false }
                                                )
                                            }
                                        }
                                    }
                                }

                                if (showCreateW2GDialog && createdRoomCode != null) {
                                    AlertDialog(
                                        onDismissRequest = { showCreateW2GDialog = false },
                                        containerColor = ObsidianCard,
                                        title = {
                                            Text(
                                                text = "Watch Party Created!",
                                                color = TextPrimary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp
                                            )
                                        },
                                        text = {
                                            Column {
                                                Text(
                                                    text = "Share this Room Code with your friends:",
                                                    color = TextSecondary,
                                                    fontSize = 13.sp
                                                )
                                                Spacer(modifier = Modifier.height(12.dp))
                                                Surface(
                                                    color = ObsidianDark,
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = createdRoomCode!!,
                                                            color = AccentContent,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 18.sp,
                                                            letterSpacing = 2.sp
                                                        )
                                                        IconButton(
                                                            onClick = {
                                                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                                val clip = android.content.ClipData.newPlainText("Room Code", createdRoomCode)
                                                                clipboard?.setPrimaryClip(clip)
                                                                Toast.makeText(context, "Room Code copied!", Toast.LENGTH_SHORT).show()
                                                            }
                                                        ) {
                                                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy", tint = TextPrimary)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            Button(
                                                onClick = { showCreateW2GDialog = false },
                                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
                                            ) {
                                                Text("Start Watching", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    )
                                }

                                if (viewModel.showActiveRoomDialog && viewModel.activeExistingW2GRoom != null) {
                                    val existing = viewModel.activeExistingW2GRoom!!
                                    AlertDialog(
                                        onDismissRequest = { viewModel.showActiveRoomDialog = false },
                                        containerColor = ObsidianCard,
                                        title = {
                                            Text(
                                                text = "Active Watch Party Found",
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp
                                            )
                                        },
                                        text = {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = "You already have an active room on the server. AniFam requires ending your previous room before creating a new one.",
                                                    color = Color.White.copy(alpha = 0.8f),
                                                    fontSize = 13.sp
                                                )
                                                Surface(
                                                    color = Color(0xFF1E1E24),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Column(modifier = Modifier.padding(12.dp)) {
                                                        Text(
                                                            text = existing.anime?.title ?: existing.name ?: "My Room",
                                                            color = AccentContent,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 14.sp
                                                        )
                                                        Text(
                                                            text = "Episode ${existing.episode?.episodeNumber ?: 1} • Code: ${existing.public_id}",
                                                            color = Color.White.copy(alpha = 0.6f),
                                                            fontSize = 12.sp
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            Button(
                                                onClick = {
                                                    viewModel.showActiveRoomDialog = false
                                                    isCreatingW2G = true
                                                    viewModel.endExistingAndCreateNewW2GRoom(
                                                        existingRoomId = existing.public_id,
                                                        onSuccess = { code ->
                                                            isCreatingW2G = false
                                                            createdRoomCode = code
                                                            showCreateW2GDialog = true
                                                        },
                                                        onError = { err ->
                                                            isCreatingW2G = false
                                                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                        }
                                                    )
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
                                            ) {
                                                Text("End Old & Create New")
                                            }
                                        },
                                        dismissButton = {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(
                                                    onClick = { viewModel.showActiveRoomDialog = false }
                                                ) {
                                                    Text("Cancel", color = Color.White.copy(alpha = 0.6f))
                                                }
                                                Button(
                                                    onClick = {
                                                        viewModel.showActiveRoomDialog = false
                                                        viewModel.rejoinExistingW2GRoom(
                                                            roomId = existing.public_id,
                                                            onSuccess = {
                                                                Toast.makeText(context, "Rejoined party as host!", Toast.LENGTH_SHORT).show()
                                                            },
                                                            onError = { err ->
                                                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                            }
                                                        )
                                                    },
                                                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianCard)
                                                ) {
                                                    Text("Rejoin Room", color = Color.White)
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }


                        if (subject.isTvShow) {

                                // Normal 4-Column Watch Grid
                                val chunkedEp = viewModel.episodesList.chunked(4)
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)
                                ) {
                                    chunkedEp.forEach { rowItems ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            rowItems.forEach { ep ->
                                                val isCurrentEp = viewModel.currentEpisode?.episodeId == ep.episodeId
                                                Card(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(48.dp)
                                                        .clickable { viewModel.selectEpisode(ep) },
                                                    shape = RoundedCornerShape(8.dp),
                                                    colors = CardDefaults.cardColors(
                                                        containerColor = if (isCurrentEp) CrimsonRed else ObsidianCard
                                                    )
                                                ) {
                                                    Box(
                                                        modifier = Modifier.fillMaxSize(),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = ep.episodeNumber.toString().padStart(2, '0'),
                                                            color = if (isCurrentEp) GlassHighlight else Color.White,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 14.sp
                                                        )
                                                    }
                                                }
                                            }
                                            // Handle odd items padding
                                            if (rowItems.size < 4) {
                                                Spacer(modifier = Modifier.weight((4 - rowItems.size).toFloat()))
                                            }
                                        }
                                    }
                                }

                        }
                    }
            }


        }
    }

        } // Close screen-wrapping Column

    }
}

// Human readable time formatter helper (mm:ss)
fun formatTime(milliseconds: Long): String {
    val totalSeconds = milliseconds / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, seconds)
}

data class VideoPlayerOption(
    val name: String,
    val packageName: String,
    val activityName: String?,
    val icon: android.graphics.drawable.Drawable?
)

fun getInstalledVideoPlayers(context: android.content.Context): List<VideoPlayerOption> {
    val pm = context.packageManager
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
        setDataAndType(android.net.Uri.parse("content://dummy/video.mp4"), "video/*")
    }
    val resolveInfos = try {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, android.content.pm.PackageManager.ResolveInfoFlags.of(android.content.pm.PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            pm.queryIntentActivities(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        }
    } catch (e: Exception) {
        emptyList()
    }
    
    return resolveInfos
        .filter { it.activityInfo != null && it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map {
            VideoPlayerOption(
                name = it.loadLabel(pm)?.toString() ?: it.activityInfo.packageName,
                packageName = it.activityInfo.packageName,
                activityName = it.activityInfo.name,
                icon = try { it.loadIcon(pm) } catch (e: Exception) { null }
            )
        }
}

fun openInExternalPlayer(context: android.content.Context, file: java.io.File, option: VideoPlayerOption?) {
    try {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.provider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/*")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (option != null && option.activityName != null) {
                setClassName(option.packageName, option.activityName)
            }
        }
        if (option != null) {
            context.startActivity(intent)
        } else {
            val chooser = android.content.Intent.createChooser(intent, "Play with...")
            context.startActivity(chooser)
        }
    } catch (e: Exception) {
        android.widget.Toast.makeText(context, "Unable to play: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
    }
}

fun shareVideoFile(context: android.content.Context, file: java.io.File) {
    try {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.provider",
            file
        )
        val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = android.content.Intent.createChooser(shareIntent, "Share Video")
        chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    } catch (e: Exception) {
        android.widget.Toast.makeText(context, "Could not share video: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
    }
}

fun saveVideoToCameraRoll(context: android.content.Context, file: java.io.File) {
    if (!file.exists()) {
        android.widget.Toast.makeText(context, "File does not exist", android.widget.Toast.LENGTH_SHORT).show()
        return
    }

    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        try {
            val displayName = file.name
            val mime = when (file.extension.lowercase()) { "ts" -> "video/mp2t"; "mkv" -> "video/x-matroska"; else -> "video/mp4" }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val contentResolver = context.contentResolver
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(android.provider.MediaStore.Video.Media.MIME_TYPE, mime)
                    put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, "DCIM/Camera")
                    put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
                }

                val collection = android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val itemUri = contentResolver.insert(collection, values) ?: throw Exception("Could not create MediaStore entry in DCIM/Camera")

                contentResolver.openOutputStream(itemUri)?.use { outStream ->
                    file.inputStream().use { inStream ->
                        inStream.copyTo(outStream)
                    }
                }

                values.clear()
                values.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(itemUri, values, null, null)
            } else {
                val dcimDir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DCIM), "Camera")
                if (!dcimDir.exists()) dcimDir.mkdirs()
                val targetFile = java.io.File(dcimDir, displayName)
                file.copyTo(targetFile, overwrite = true)
                android.media.MediaScannerConnection.scanFile(
                    context,
                    arrayOf(targetFile.absolutePath),
                    arrayOf(mime),
                    null
                )
            }

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(context, "Saved!", android.widget.Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(context, "Failed to save: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
fun DownloadItemOptionsMenu(
    file: java.io.File,
    iconSize: androidx.compose.ui.unit.Dp = 20.dp,
    onDelete: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Options",
                tint = TextSecondary,
                modifier = Modifier.size(iconSize)
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            shape = RoundedCornerShape(12.dp),
            containerColor = Color(0xFF222226),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp
        ) {
            DropdownMenuItem(
                text = { Text("Save", color = Color.White, fontSize = 14.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Save,
                        contentDescription = "Save",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    menuExpanded = false
                    saveVideoToCameraRoll(context, file)
                }
            )

            DropdownMenuItem(
                text = { Text("Share", color = Color.White, fontSize = 14.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = "Share",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    menuExpanded = false
                    shareVideoFile(context, file)
                }
            )

            DropdownMenuItem(
                text = { Text("Delete", color = Color(0xFFEF4444), fontSize = 14.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Delete",
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    menuExpanded = false
                    onDelete()
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DownloadScreen(viewModel: MovieViewModel, onExploreContent: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var downloadFilter by remember { mutableStateOf("all") } // all, active, completed
    var hasPermission by remember { 
        mutableStateOf(
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R || 
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) 
    }

    val downloadedFiles = viewModel.downloadedFiles
    val activeDownloads = viewModel.activeDownloads
    val isScanLoaded = viewModel.isDownloadScanLoaded
    val historyEntities by viewModel.historyList.collectAsState()
    val favoriteEntities by viewModel.favoritesList.collectAsState()
    var expandedShows by remember { mutableStateOf(setOf<String>()) }
    var playerPickerFile by remember { mutableStateOf<java.io.File?>(null) }
    var pendingCancelActive by remember { mutableStateOf<ActiveDownload?>(null) }
    var downloadSelectionMode by remember { mutableStateOf(false) }
    val selectedDownloadIds = remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    // Issue 38: Completed movie/episode multi-select & safe bulk deletion.
    var completedSelectionMode by remember { mutableStateOf(false) }
    val selectedCompletedPaths = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var showCompletedBulkConfirm by remember { mutableStateOf(false) }
    var pendingStopDeleteMovies by remember { mutableStateOf<Pair<List<java.io.File>, String>?>(null) }
    fun executeDeleteMovies(files: List<java.io.File>, safeShowPrefix: String? = null, stopActiveFirst: Boolean = false) {
        coroutineScope.launch {
            if (stopActiveFirst) {
                viewModel.playDownloadedFile(null)
                kotlinx.coroutines.delay(180L)
            }
            val rep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val r = com.example.data.download.MovieDownloadCleanup.deleteVideosBulk(context, files)
                if (safeShowPrefix != null) PosterDownloadTracker.markFailed(safeShowPrefix)
                viewModel.scanDownloadedFiles()
                r
            }
            val msg = if (rep.failedPaths.isEmpty()) {
                "Deleted ${files.size} item(s) (${com.example.data.download.DownloadStorage.formatBytes(rep.reclaimedBytes)} freed)"
            } else {
                "Deleted with ${rep.failedPaths.size} failure(s)"
            }
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    fun exitCompletedSelection() {
        completedSelectionMode = false
        selectedCompletedPaths.clear()
    }
    fun toggleCompletedPaths(paths: Collection<String>, select: Boolean) {
        paths.forEach { p ->
            if (select) {
                if (!selectedCompletedPaths.contains(p)) selectedCompletedPaths.add(p)
            } else {
                selectedCompletedPaths.remove(p)
            }
        }
    }
    LaunchedEffect(downloadedFiles) {
        val valid = downloadedFiles.map { it.absolutePath }.toSet()
        selectedCompletedPaths.removeAll { it !in valid }
        if (completedSelectionMode && selectedCompletedPaths.isEmpty() && valid.isEmpty()) {
            completedSelectionMode = false
        }
    }
    fun cancelSelectedDownloads() {
        val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager
        selectedDownloadIds.toList().forEach { id ->
            if (id < 0) DownloadQueue.stop(context, (-id).toInt(), true) else manager?.remove(id)
        }
        selectedDownloadIds.clear()
        downloadSelectionMode = false
    }

    LaunchedEffect(hasPermission) {
        if (!hasPermission) {
            val activity = context as? android.app.Activity
            if (activity != null && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
                androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 101)
            }
        }
        
        // Background polling loop on Dispatchers.IO - keeps UI 100% fluid with zero lag
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager
            while (isActive) {
                val currentActive = mutableListOf<ActiveDownload>()
                if (manager != null) {
                    try {
                        val query = android.app.DownloadManager.Query().setFilterByStatus(
                            android.app.DownloadManager.STATUS_RUNNING or 
                            android.app.DownloadManager.STATUS_PENDING or 
                            android.app.DownloadManager.STATUS_PAUSED or android.app.DownloadManager.STATUS_FAILED
                        )
                        manager.query(query)?.use { cursor ->
                            val idIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_ID)
                            val titleIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_TITLE)
                            val soFarIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                            val totalIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                            val statusIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_STATUS)
                            val reasonIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_REASON)
                            val uriIdx = cursor.getColumnIndex(android.app.DownloadManager.COLUMN_URI)
                            while (cursor.moveToNext()) {
                                val id = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                                val title = if (titleIdx >= 0) cursor.getString(titleIdx) ?: "Downloading..." else "Downloading..."
                                val bytesDownloaded = if (soFarIdx >= 0) cursor.getLong(soFarIdx) else 0L
                                val bytesTotal = if (totalIdx >= 0) cursor.getLong(totalIdx) else 0L
                                val status = if (statusIdx >= 0) cursor.getInt(statusIdx) else android.app.DownloadManager.STATUS_RUNNING
                                val reason = if (reasonIdx >= 0) cursor.getInt(reasonIdx) else 0
                                val uri = if (uriIdx >= 0) cursor.getString(uriIdx) ?: "" else ""
                                val progress = if (bytesTotal > 0) ((bytesDownloaded * 100) / bytesTotal).toInt() else 0
                                currentActive.add(ActiveDownload(id, title, progress, bytesDownloaded, bytesTotal, status, reason, uri))
                            }
                        }
                    } catch (e: Exception) { }
                }

                val candidateDirs = listOfNotNull(
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "CineVault"),
                    context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.let { java.io.File(it, "CineVault") },
                    java.io.File(context.filesDir, "CineVault"),
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "Genga World")
                )
                val scanned = candidateDirs
                    .filter { it.exists() && it.isDirectory }
                    .flatMap { dir ->
                        dir.walkTopDown()
                            .maxDepth(4)
                            .filter { it.isFile && it.extension.lowercase() in setOf("mp4", "ts", "mkv") }
                            .toList()
                    }
                    .distinctBy { it.absolutePath }
                    .sortedBy { it.name }

                val combined = DownloadQueue.snapshot(context) + currentActive
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    viewModel.activeDownloads = combined
                    if (viewModel.downloadedFiles.size != scanned.size || viewModel.downloadedFiles.map { it.name } != scanned.map { it.name }) {
                        viewModel.downloadedFiles = scanned
                    }
                    viewModel.isDownloadScanLoaded = true
                }
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Always display the Downloads heading, even when empty.
            Text(
                text = "Downloads",
                color = TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
            )
            if (!isScanLoaded && downloadedFiles.isEmpty() && activeDownloads.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LiquidDots(dotSize = 7.dp)
                }
            } else if (downloadedFiles.isEmpty() && activeDownloads.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = "Downloads",
                        tint = TextSecondary,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (hasPermission) "No Downloads Yet" else "Storage Permission Required",
                        color = TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Download movies and episodes to watch offline without an internet connection.",
                        color = TextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 19.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    LiquidGlassButton(
                        text = "Explore Content",
                        onClick = onExploreContent,
                        modifier = Modifier.height(44.dp)
                    )
                }
            } else {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val tabs = listOf("all" to "All", "active" to "In Progress", "completed" to "Completed")
                    items(tabs.size) { idx ->
                        val (id, label) = tabs[idx]
                        LiquidFilterChip(
                            selected = downloadFilter == id,
                            onClick = { downloadFilter = id },
                            label = label
                        )
                    }
                }
                if (activeDownloads.isNotEmpty()) {
                    DownloadManagerToolbar(
                        active = activeDownloads,
                        selectionMode = downloadSelectionMode,
                        selectedCount = selectedDownloadIds.size,
                        onToggleSelection = {
                            downloadSelectionMode = !downloadSelectionMode
                            if (!downloadSelectionMode) selectedDownloadIds.clear()
                        },
                        onCancelSelected = { cancelSelectedDownloads() }
                    )
                }
                val showActive = downloadFilter == "all" || downloadFilter == "active"
                val showCompleted = downloadFilter == "all" || downloadFilter == "completed"
                androidx.compose.foundation.lazy.LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 118.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showActive && activeDownloads.isNotEmpty()) {
                        item(key = "dl_hdr_active") {
                            Text("In Progress", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 4.dp))
                        }
                        items(activeDownloads, key = { "active_${it.id}" }) { active ->
                            val cineVaultDir = remember {
                                val base = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
                                val primary = java.io.File(base, "CineVault")
                                if (primary.exists()) primary else java.io.File(base, "Genga World")
                            }
                            val safeActiveTitle = remember(active.title) { active.title.replace(Regex("[^a-zA-Z0-9.-]"), "_") }
                            val safeShowPrefix = remember(active.title) {
                                val match = Regex("(.*?)(_S\\d+E\\d+.*|$)").find(safeActiveTitle)
                                match?.groupValues?.get(1)?.trim() ?: safeActiveTitle
                            }
                            val activePosterFile = remember(active.title) {
                                val searchDirs = mutableListOf<java.io.File>()
                                searchDirs.add(cineVaultDir)
                                context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.let { searchDirs.add(java.io.File(it, "CineVault")) }
                                searchDirs.add(java.io.File(context.filesDir, "CineVault"))

                                val extensions = listOf("jpg", "webp", "png", "jpeg")
                                for (d in searchDirs.distinct()) {
                                    for (ext in extensions) {
                                        val tFile = java.io.File(d, "$safeActiveTitle.$ext")
                                        if (tFile.exists() && tFile.length() > 0) return@remember tFile
                                        val sFile = java.io.File(d, "$safeShowPrefix.$ext")
                                        if (sFile.exists() && sFile.length() > 0) return@remember sFile
                                    }
                                }
                                null
                            }

                            val posterModel: Any? = if (activePosterFile != null && activePosterFile.exists()) {
                                activePosterFile
                            } else if (active.posterUrl.isNotEmpty()) {
                                active.posterUrl
                            } else null

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .glass(14.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (downloadSelectionMode) {
                                    Checkbox(
                                        checked = selectedDownloadIds.contains(active.id),
                                        onCheckedChange = { checked ->
                                            if (checked) {
                                                if (!selectedDownloadIds.contains(active.id)) selectedDownloadIds.add(active.id)
                                            } else {
                                                selectedDownloadIds.remove(active.id)
                                            }
                                        },
                                        colors = androidx.compose.material3.CheckboxDefaults.colors(
                                            checkedColor = CinematicRed,
                                            uncheckedColor = Color(0xFF9CA3AF)
                                        )
                                    )
                                }
                                if (posterModel != null) {
                                    AsyncImage(
                                        model = coil.request.ImageRequest.Builder(LocalContext.current)
                                            .data(posterModel)
                                            .crossfade(100)
                                            .build(),
                                        contentDescription = "Poster",
                                        modifier = Modifier.size(56.dp, 42.dp).clip(RoundedCornerShape(6.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp, 42.dp)
                                            .background(ObsidianDark, RoundedCornerShape(6.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Filled.Download, contentDescription = "Downloading", tint = CinematicRed, modifier = Modifier.size(20.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = active.title,
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    LinearProgressIndicator(
                                        progress = { if (active.progress > 0) active.progress / 100f else 0f },
                                        modifier = Modifier.fillMaxWidth().height(4.dp),
                                        color = AccentContent,
                                        trackColor = ObsidianDark
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val statusText = active.detail.ifEmpty { when (active.status) {
                                        android.app.DownloadManager.STATUS_PAUSED -> {
                                            if (active.reason == android.app.DownloadManager.PAUSED_WAITING_FOR_NETWORK ||
                                                active.reason == android.app.DownloadManager.PAUSED_QUEUED_FOR_WIFI) {
                                                "Waiting for network..."
                                            } else {
                                                if (active.reason == android.app.DownloadManager.PAUSED_WAITING_TO_RETRY) "Retrying" else "Paused · ${active.reason}"
                                            }
                                        }
                                        android.app.DownloadManager.STATUS_FAILED -> "Failed · Android error ${active.reason}"
                                        android.app.DownloadManager.STATUS_PENDING -> "Queued"
                                        else -> "Downloading"
                                    } }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val sizePart = buildString {
                                            append(android.text.format.Formatter.formatShortFileSize(context, active.downloadedBytes))
                                            if (active.totalBytes > 0) append(" / " + android.text.format.Formatter.formatShortFileSize(context, active.totalBytes))
                                        }
                                        val speedEtaPart = buildString {
                                            if (active.bytesPerSecond > 0) {
                                                append(android.text.format.Formatter.formatShortFileSize(context, active.bytesPerSecond) + "/s")
                                                if (active.totalBytes > active.downloadedBytes) {
                                                    val seconds = (active.totalBytes - active.downloadedBytes) / active.bytesPerSecond
                                                    append(" · ")
                                                    if (seconds >= 3600) append("${seconds / 3600}h ")
                                                    append("${(seconds % 3600) / 60}m ${seconds % 60}s")
                                                }
                                            }
                                        }
                                        Text(
                                            text = "$statusText · $sizePart",
                                            color = when (active.status) {
                                                android.app.DownloadManager.STATUS_PAUSED -> Color(0xFFFBBF24)
                                                android.app.DownloadManager.STATUS_FAILED -> Color(0xFFEF4444)
                                                else -> TextSecondary
                                            },
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (active.progress >= 0) "${active.progress}%" else "",
                                            color = TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        if (speedEtaPart.isNotBlank()) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(text = speedEtaPart, color = TextSecondary, fontSize = 11.sp)
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                // Pause / Resume / Retry & Cancel Control Buttons
                                val isFailed = active.status == android.app.DownloadManager.STATUS_FAILED
                                val isPaused = active.status == android.app.DownloadManager.STATUS_PAUSED || isFailed
                                val manager = remember { context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager }

                                if (active.id < 0) IconButton(
                                    onClick = {
                                        val id = (-active.id).toInt()
                                        if (isPaused) DownloadQueue.resume(context, id) else DownloadQueue.stop(context, id, false)
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isFailed -> Icons.Filled.Refresh
                                            isPaused -> Icons.Filled.PlayArrow
                                            else -> Icons.Filled.Pause
                                        },
                                        contentDescription = when {
                                            isFailed -> "Retry download"
                                            isPaused -> "Resume download"
                                            else -> "Pause download"
                                        },
                                        tint = when {
                                            isFailed -> Color(0xFFEF4444)
                                            isPaused -> Color(0xFF10B981)
                                            else -> TextPrimary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { pendingCancelActive = active },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Cancel Download",
                                        tint = Color(0xFFEF4444),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (showCompleted && downloadedFiles.isNotEmpty()) {
                        item(key = "dl_hdr_completed") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Completed", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                if (completedSelectionMode) {
                                    val allPaths = downloadedFiles.map { it.absolutePath }.distinct()
                                    val allSelected = allPaths.isNotEmpty() && allPaths.all { it in selectedCompletedPaths }
                                    val selBytes = downloadedFiles
                                        .filter { it.absolutePath in selectedCompletedPaths }
                                        .distinctBy { it.absolutePath }
                                        .sumOf { it.length() }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            "${selectedCompletedPaths.size} · ${com.example.data.download.DownloadStorage.formatBytes(selBytes)}",
                                            color = AccentContent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        TextButton(
                                            onClick = {
                                                if (allSelected) selectedCompletedPaths.clear()
                                                else toggleCompletedPaths(allPaths, select = true)
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp)
                                        ) { Text(if (allSelected) "None" else "All", color = TextPrimary, fontSize = 12.sp) }
                                        TextButton(
                                            enabled = selectedCompletedPaths.isNotEmpty(),
                                            onClick = { showCompletedBulkConfirm = true },
                                            contentPadding = PaddingValues(horizontal = 6.dp)
                                        ) { Text("Delete", color = if (selectedCompletedPaths.isNotEmpty()) Color(0xFFEF4444) else TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                        TextButton(
                                            onClick = { exitCompletedSelection() },
                                            contentPadding = PaddingValues(horizontal = 6.dp)
                                        ) { Text("Cancel", color = TextSecondary, fontSize = 12.sp) }
                                    }
                                } else {
                                    TextButton(
                                        onClick = { completedSelectionMode = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) { Text("Select", color = AccentContent, fontSize = 12.sp) }
                                }
                            }
                        }
                        val groupedFiles = downloadedFiles.groupBy { file ->
                            val name = file.nameWithoutExtension
                            val match = Regex("(.*?)(_S\\d+E\\d+.*|$)").find(name)
                            match?.groupValues?.get(1)?.replace("_", " ")?.trim() ?: name
                        }

                        items(groupedFiles.keys.toList()) { showName ->
                            val filesForShow = groupedFiles[showName] ?: emptyList()
                            val isExpanded = expandedShows.contains(showName)
                            val cineVaultDir = remember {
                                val base = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
                                val primary = java.io.File(base, "CineVault")
                                if (primary.exists()) primary else java.io.File(base, "Genga World")
                            }
                            val safeShowPrefix = remember(showName) { showName.replace(Regex("[^a-zA-Z0-9.-]"), "_") }

                            val posterFile = remember(showName, filesForShow) {
                                val searchDirs = mutableListOf<java.io.File>()
                                filesForShow.firstOrNull()?.parentFile?.let { searchDirs.add(it) }
                                filesForShow.firstOrNull()?.parentFile?.parentFile?.let { searchDirs.add(it) }
                                searchDirs.add(cineVaultDir)
                                java.io.File(cineVaultDir, safeShowPrefix).let { if (it.exists()) searchDirs.add(it) }
                                context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.let { searchDirs.add(java.io.File(it, "CineVault")) }
                                searchDirs.add(java.io.File(context.filesDir, "CineVault"))

                                val extensions = listOf("jpg", "webp", "png", "jpeg")

                                // 1. Try show-level poster across all candidate folders (including poster.jpg)
                                for (d in searchDirs.distinct()) {
                                    val posterJpg = java.io.File(d, "poster.jpg")
                                    if (posterJpg.exists() && posterJpg.length() > 0) return@remember posterJpg
                                    for (ext in extensions) {
                                        val p = java.io.File(d, "$safeShowPrefix.$ext")
                                        if (p.exists() && p.length() > 0) return@remember p
                                    }
                                }

                                // 2. Try any image file inside the show folder or episode folder
                                filesForShow.firstOrNull()?.parentFile?.parentFile?.let { showFolder ->
                                    val anyShowImage = showFolder.listFiles()?.firstOrNull { it.isFile && it.extension.lowercase() in extensions && it.length() > 0 }
                                    if (anyShowImage != null) return@remember anyShowImage
                                }
                                filesForShow.firstOrNull()?.parentFile?.let { epFolder ->
                                    val anyEpImage = epFolder.listFiles()?.firstOrNull { it.isFile && it.extension.lowercase() in extensions && it.length() > 0 }
                                    if (anyEpImage != null) return@remember anyEpImage
                                }

                                // 3. Try episode-level posters for each episode in filesForShow
                                for (f in filesForShow) {
                                    val parent = f.parentFile
                                    for (ext in extensions) {
                                        if (parent != null) {
                                            val p = java.io.File(parent, "${f.nameWithoutExtension}.$ext")
                                            if (p.exists() && p.length() > 0) return@remember p
                                        }
                                        for (d in searchDirs.distinct()) {
                                            val p = java.io.File(d, "${f.nameWithoutExtension}.$ext")
                                            if (p.exists() && p.length() > 0) return@remember p
                                        }
                                    }
                                }
                                null
                            }

                            val matchedPosterUrl = remember(showName, historyEntities, favoriteEntities) {
                                val clean = showName.replace(Regex("[^a-zA-Z0-9]"), "").lowercase()
                                val hist = historyEntities.firstOrNull { h ->
                                    val hClean = h.name.replace(Regex("[^a-zA-Z0-9]"), "").lowercase()
                                    hClean.isNotEmpty() && (hClean == clean || clean.contains(hClean) || hClean.contains(clean))
                                }?.poster?.takeIf { it.isNotBlank() }
                                val fav = favoriteEntities.firstOrNull { f ->
                                    val fClean = f.name.replace(Regex("[^a-zA-Z0-9]"), "").lowercase()
                                    fClean.isNotEmpty() && (fClean == clean || clean.contains(fClean) || fClean.contains(clean))
                                }?.poster?.takeIf { it.isNotBlank() }
                                if (hist != null || fav != null) return@remember hist ?: fav

                                val stopWords = setOf("hindi", "english", "dub", "dubbed", "sub", "subbed", "season", "episode", "s1", "s2", "s3", "s4", "s5", "the", "in", "of", "a", "an", "and")
                                val showWords = showName.lowercase().replace(Regex("[^a-z0-9]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() && it !in stopWords }
                                if (showWords.size >= 2) {
                                    val histMatch = historyEntities.firstOrNull { h ->
                                        val hWords = h.name.lowercase().replace(Regex("[^a-z0-9]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() && it !in stopWords }
                                        val common = showWords.intersect(hWords.toSet())
                                        common.size >= 2 && (common.size.toFloat() / showWords.size.toFloat()) >= 0.5f
                                    }?.poster?.takeIf { it.isNotBlank() }
                                    if (histMatch != null) return@remember histMatch

                                    val favMatch = favoriteEntities.firstOrNull { f ->
                                        val fWords = f.name.lowercase().replace(Regex("[^a-z0-9]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() && it !in stopWords }
                                        val common = showWords.intersect(fWords.toSet())
                                        common.size >= 2 && (common.size.toFloat() / showWords.size.toFloat()) >= 0.5f
                                    }?.poster?.takeIf { it.isNotBlank() }
                                    if (favMatch != null) return@remember favMatch
                                }
                                null
                            }

                            val videoFramePoster = produceState<android.graphics.Bitmap?>(initialValue = null, key1 = showName, key2 = posterFile) {
                                if (posterFile != null) {
                                    value = null
                                    return@produceState
                                }
                                val firstVid = filesForShow.firstOrNull { it.extension.lowercase() in listOf("mp4", "mkv", "webm", "avi") && it.exists() }
                                    ?: filesForShow.firstOrNull { it.exists() }
                                if (firstVid != null) {
                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        try {
                                            val r = android.media.MediaMetadataRetriever()
                                            r.setDataSource(firstVid.absolutePath)
                                            val durStr = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                                            val durMs = durStr?.toLongOrNull() ?: 60000L
                                            val timeUs = (durMs * 1000L * 0.15f).toLong().coerceAtLeast(1000000L)
                                            val bmp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                                                r.getScaledFrameAtTime(timeUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 360)
                                            } else {
                                                r.getFrameAtTime(timeUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                            }
                                            r.release()
                                            if (bmp != null) {
                                                val targetShowDir = firstVid.parentFile?.parentFile ?: firstVid.parentFile ?: java.io.File(cineVaultDir, safeShowPrefix)
                                                if (!targetShowDir.exists()) targetShowDir.mkdirs()
                                                try {
                                                    val saveFile = java.io.File(targetShowDir, "poster.jpg")
                                                    saveFile.outputStream().use { out ->
                                                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                                                    }
                                                } catch (_: Throwable) {}
                                                value = bmp
                                            }
                                        } catch (_: Throwable) {}
                                    }
                                }
                            }

                            // Auto-download poster in background if we found a fallback URL so it becomes persistent offline!
                            LaunchedEffect(matchedPosterUrl, posterFile) {
                                if (posterFile == null && !matchedPosterUrl.isNullOrBlank()) {
                                    val targetShowDir = filesForShow.firstOrNull()?.parentFile?.parentFile
                                        ?: java.io.File(cineVaultDir, safeShowPrefix)
                                    if (!targetShowDir.exists()) targetShowDir.mkdirs()
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        try {
                                            val referer = if (matchedPosterUrl.contains("anifam")) "https://anifam.net/" else if (matchedPosterUrl.contains("tmdb.org")) "https://www.themoviedb.org/" else "https://moviebox.ph/"
                                            val client = okhttp3.OkHttpClient.Builder()
                                                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                                                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                                                .followRedirects(true)
                                                .build()
                                            val req = okhttp3.Request.Builder()
                                                .url(matchedPosterUrl)
                                                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                                                .header("Referer", referer)
                                                .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                                                .build()
                                            client.newCall(req).execute().use { resp ->
                                                if (resp.isSuccessful) {
                                                    val bytes = resp.body?.bytes()
                                                    if (bytes != null && bytes.isNotEmpty()) {
                                                        val showPoster = java.io.File(targetShowDir, "poster.jpg")
                                                        if (!showPoster.exists()) showPoster.writeBytes(bytes)
                                                    }
                                                }
                                            }
                                        } catch (_: Exception) {}
                                    }
                                }
                            }
                            
                            val showPaths = filesForShow.map { it.absolutePath }
                            val allShowSelected = showPaths.isNotEmpty() && showPaths.all { it in selectedCompletedPaths }
                            Column(modifier = Modifier.fillMaxWidth().glass(14.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                if (completedSelectionMode) {
                                                    toggleCompletedPaths(showPaths, select = !allShowSelected)
                                                } else if (filesForShow.size == 1) {
                                                    playerPickerFile = filesForShow.first()
                                                } else {
                                                    expandedShows = if (isExpanded) expandedShows - showName else expandedShows + showName
                                                }
                                            },
                                            onLongClick = {
                                                completedSelectionMode = true
                                                toggleCompletedPaths(showPaths, select = !allShowSelected)
                                            }
                                        )
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (completedSelectionMode) {
                                        Checkbox(
                                            checked = allShowSelected,
                                            onCheckedChange = { checked -> toggleCompletedPaths(showPaths, select = checked) },
                                            colors = androidx.compose.material3.CheckboxDefaults.colors(
                                                checkedColor = AccentContent,
                                                uncheckedColor = Color(0xFF9CA3AF)
                                            )
                                        )
                                    }
                                    val activePosterModel: Any? = posterFile ?: matchedPosterUrl ?: videoFramePoster.value
                                    if (activePosterModel != null) {
                                        AsyncImage(
                                            model = coil.request.ImageRequest.Builder(LocalContext.current)
                                                .data(activePosterModel)
                                                .crossfade(100)
                                                .build(),
                                            contentDescription = "Poster",
                                            modifier = Modifier.size(56.dp, 84.dp).clip(RoundedCornerShape(6.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier.size(56.dp, 84.dp).background(ObsidianDark, RoundedCornerShape(6.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = CinematicRed, modifier = Modifier.size(24.dp))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = showName,
                                            color = TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = if (filesForShow.size > 1) "${filesForShow.size} Episodes" else "${(filesForShow.first().length() / (1024 * 1024))} MB",
                                            color = TextSecondary,
                                            fontSize = 13.sp
                                        )
                                    }
                                    if (filesForShow.size > 1) {
                                        var showMenuExpanded by remember { mutableStateOf(false) }
                                        Box {
                                            IconButton(
                                                onClick = { showMenuExpanded = true },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.MoreVert,
                                                    contentDescription = "Options",
                                                    tint = TextSecondary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showMenuExpanded,
                                                onDismissRequest = { showMenuExpanded = false },
                                                shape = RoundedCornerShape(12.dp),
                                                containerColor = Color(0xFF222226),
                                                tonalElevation = 0.dp,
                                                shadowElevation = 8.dp
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("Save All (${filesForShow.size})", color = Color.White, fontSize = 14.sp) },
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = Icons.Filled.Save,
                                                            contentDescription = "Save All",
                                                            tint = Color.White,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    },
                                                    onClick = {
                                                        showMenuExpanded = false
                                                        filesForShow.forEach { f ->
                                                            saveVideoToCameraRoll(context, f)
                                                        }
                                                    }
                                                )

                                                DropdownMenuItem(
                                                    text = { Text("Delete All (${filesForShow.size})", color = Color(0xFFEF4444), fontSize = 14.sp) },
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = Icons.Filled.Delete,
                                                            contentDescription = "Delete All",
                                                            tint = Color(0xFFEF4444),
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    },
                                                    onClick = {
                                                        showMenuExpanded = false
                                                        val activePath = viewModel.playingDownloadedFile?.absolutePath
                                                        val playingHit = filesForShow.firstOrNull {
                                                            com.example.data.download.MovieDownloadCleanup.isActivelyPlaying(it, activePath)
                                                        }
                                                        if (playingHit != null) {
                                                            pendingStopDeleteMovies = filesForShow to safeShowPrefix
                                                        } else {
                                                            executeDeleteMovies(filesForShow, safeShowPrefix)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                        Icon(
                                            imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                            contentDescription = "Expand",
                                            tint = TextSecondary,
                                            modifier = Modifier.padding(4.dp)
                                        )
                                    } else if (filesForShow.isNotEmpty()) {
                                        val singleFile = filesForShow.first()
                                        DownloadItemOptionsMenu(
                                            file = singleFile,
                                            iconSize = 20.dp,
                                            onDelete = {
                                                val activePath = viewModel.playingDownloadedFile?.absolutePath
                                                if (com.example.data.download.MovieDownloadCleanup.isActivelyPlaying(singleFile, activePath)) {
                                                    pendingStopDeleteMovies = listOf(singleFile) to safeShowPrefix
                                                } else {
                                                    executeDeleteMovies(listOf(singleFile), safeShowPrefix)
                                                }
                                            }
                                        )
                                    }
                                }
                                
                                if (isExpanded && filesForShow.size > 1) {
                                    Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
                                        filesForShow.forEach { file ->
                                            val epSelected = file.absolutePath in selectedCompletedPaths
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 3.dp)
                                                    .background(ObsidianDark, RoundedCornerShape(6.dp))
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (completedSelectionMode) {
                                                                toggleCompletedPaths(listOf(file.absolutePath), select = !epSelected)
                                                            } else {
                                                                playerPickerFile = file
                                                            }
                                                        },
                                                        onLongClick = {
                                                            completedSelectionMode = true
                                                            toggleCompletedPaths(listOf(file.absolutePath), select = !epSelected)
                                                        }
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (completedSelectionMode) {
                                                    Checkbox(
                                                        checked = epSelected,
                                                        onCheckedChange = { checked ->
                                                            toggleCompletedPaths(listOf(file.absolutePath), select = checked)
                                                        },
                                                        colors = androidx.compose.material3.CheckboxDefaults.colors(
                                                            checkedColor = AccentContent,
                                                            uncheckedColor = Color(0xFF9CA3AF)
                                                        )
                                                    )
                                                } else {
                                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = CinematicRed, modifier = Modifier.size(20.dp))
                                                }
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    val epMatch = Regex("_S(\\d+)E(\\d+)").find(file.nameWithoutExtension)
                                                    val epName = if (epMatch != null) "Season ${epMatch.groupValues[1]} Episode ${epMatch.groupValues[2]}" else file.nameWithoutExtension
                                                    Text(text = epName, color = TextPrimary, fontSize = 13.sp)
                                                    Text(text = "${(file.length() / (1024 * 1024))} MB", color = TextSecondary, fontSize = 11.sp)
                                                }
                                                DownloadItemOptionsMenu(
                                                    file = file,
                                                    iconSize = 18.dp,
                                                    onDelete = {
                                                        val activePath = viewModel.playingDownloadedFile?.absolutePath
                                                        if (com.example.data.download.MovieDownloadCleanup.isActivelyPlaying(file, activePath)) {
                                                            pendingStopDeleteMovies = listOf(file) to (if (filesForShow.size <= 1) safeShowPrefix else "")
                                                        } else {
                                                            executeDeleteMovies(listOf(file), if (filesForShow.size <= 1) safeShowPrefix else null)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        
        pendingStopDeleteMovies?.let { (filesToDelete, prefix) ->
            val activeLabel = filesToDelete.firstOrNull {
                com.example.data.download.MovieDownloadCleanup.isActivelyPlaying(it, viewModel.playingDownloadedFile?.absolutePath)
            }?.nameWithoutExtension?.replace('_', ' ')
            com.example.ui.components.ActivePlaybackDeleteDialog(
                fileLabel = activeLabel,
                onCancel = { pendingStopDeleteMovies = null },
                onStopAndDelete = {
                    pendingStopDeleteMovies = null
                    executeDeleteMovies(filesToDelete, prefix.ifBlank { null }, stopActiveFirst = true)
                }
            )
        }

        if (showCompletedBulkConfirm) {
            val targets = downloadedFiles
                .filter { it.absolutePath in selectedCompletedPaths }
                .distinctBy { it.absolutePath }
            val activePath = viewModel.playingDownloadedFile?.absolutePath
            val playingConflict = targets.firstOrNull {
                com.example.data.download.MovieDownloadCleanup.isActivelyPlaying(it, activePath)
            }
            val totalBytes = targets.sumOf { it.length() }
            if (playingConflict != null) {
                com.example.ui.components.ActivePlaybackDeleteDialog(
                    fileLabel = playingConflict.nameWithoutExtension.replace('_', ' '),
                    onCancel = { showCompletedBulkConfirm = false },
                    onStopAndDelete = {
                        showCompletedBulkConfirm = false
                        exitCompletedSelection()
                        executeDeleteMovies(targets, stopActiveFirst = true)
                    }
                )
            } else {
                AlertDialog(
                    onDismissRequest = { showCompletedBulkConfirm = false },
                    containerColor = Appearance.palette.surface,
                    shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 18.dp),
                    title = { Text("Delete ${targets.size} downloaded items?", color = TextPrimary) },
                    text = {
                        Text(
                            "Removes ${targets.size} video file(s) and their exclusively owned subtitles/posters (${com.example.data.download.DownloadStorage.formatBytes(totalBytes)} reclaimable). Sibling episodes and shared show posters are protected.",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showCompletedBulkConfirm = false
                            exitCompletedSelection()
                            executeDeleteMovies(targets)
                        }) { Text("Delete", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showCompletedBulkConfirm = false }) { Text("Cancel", color = TextSecondary) }
                    }
                )
            }
        }

        pendingCancelActive?.let { act ->
            val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager
            AlertDialog(
                onDismissRequest = { pendingCancelActive = null },
                containerColor = Appearance.palette.surface,
                title = { Text("Cancel download?", color = TextPrimary) },
                text = { Text("Stops \"${act.title}\" and removes its partial file.", color = TextSecondary) },
                confirmButton = {
                    TextButton(onClick = {
                        if (act.id < 0) DownloadQueue.stop(context, (-act.id).toInt(), true)
                        else manager?.remove(act.id)
                        pendingCancelActive = null
                    }) { Text("Cancel download", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingCancelActive = null }) { Text("Keep", color = TextSecondary) }
                }
            )
        }

        if (playerPickerFile != null) {
            val fileToPlay = playerPickerFile!!
            val externalPlayers = remember(context) { getInstalledVideoPlayers(context) }
            val appIcon = remember(context) {
                try { context.packageManager.getApplicationIcon(context.packageName) } catch (e: Exception) { null }
            }

            ModalBottomSheet(
                onDismissRequest = { playerPickerFile = null },
                containerColor = com.example.ui.theme.ObsidianCard,
                contentColor = TextPrimary,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                dragHandle = {
                    Box(
                        modifier = Modifier
                            .padding(top = 12.dp, bottom = 8.dp)
                            .size(width = 40.dp, height = 4.dp)
                            .background(TextSecondary.copy(alpha = 0.4f), RoundedCornerShape(2.dp))
                    )
                }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 32.dp)
                ) {
                    Text(
                        text = "Play With",
                        color = TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    val epMatch = Regex("_S(\\d+)E(\\d+)").find(fileToPlay.nameWithoutExtension)
                    val displayName = if (epMatch != null) {
                        val showPrefix = fileToPlay.nameWithoutExtension.substringBefore("_S").replace("_", " ")
                        "$showPrefix • Season ${epMatch.groupValues[1]} Episode ${epMatch.groupValues[2]}"
                    } else {
                        fileToPlay.nameWithoutExtension.replace("_", " ")
                    }
                    Text(
                        text = displayName,
                        color = TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp, bottom = 16.dp)
                    )

                    // 1. CineVault Internal Player
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianDark)
                            .clickable {
                                viewModel.playDownloadedFile(fileToPlay)
                                playerPickerFile = null
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (appIcon != null) {
                            AsyncImage(
                                model = appIcon,
                                contentDescription = "CineVault",
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .background(CinematicRed.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = CinematicRed, modifier = Modifier.size(28.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "AniKuroi Player",
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "IN-APP",
                                    color = AccentContent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier
                                        .background(CinematicRed.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Text(
                                text = "Built-in cinema player with controls",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = CinematicRed)
                    }

                    if (externalPlayers.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "Other Installed Players",
                            color = TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )

                        externalPlayers.forEach { player ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianDark)
                                    .clickable {
                                        playerPickerFile = null
                                        openInExternalPlayer(context, fileToPlay, player)
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (player.icon != null) {
                                    AsyncImage(
                                        model = player.icon,
                                        contentDescription = player.name,
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .glass(14.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = TextSecondary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = player.name,
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "External player",
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    // System Chooser Option
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianDark)
                            .clickable {
                                playerPickerFile = null
                                openInExternalPlayer(context, fileToPlay, null)
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .glass(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.MoreHoriz, contentDescription = "More", tint = TextPrimary)
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "System Dialog / More Apps...",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Choose from standard Android popup",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
        
    }
}

fun mapLanguageCodeToName(raw: String): String {
    val clean = raw.trim().lowercase()
    val code = clean.substringBefore("-").substringBefore("_").trim()
    return when (code) {
        "en", "eng", "english" -> "English"
        "bn", "ben", "bangla", "bengali" -> "বাংলা"
        "ar", "ara", "arabic" -> "العَرَبِيةُ"
        "ur", "urd", "urdu" -> "اُردُو"
        "hi", "hin", "hindi" -> "हिन्दी"
        "pa", "pan", "punjabi" -> "ਪੰਜਾਬੀ"
        "ta", "tam", "tamil" -> "தமிழ்"
        "te", "tel", "telugu" -> "తెలుగు"
        "kn", "kan", "kannada" -> "ಕನ್ನಡ"
        "ml", "mal", "malayalam" -> "മലയാളം"
        "gu", "guj", "gujarati" -> "ગુજરાતી"
        "fil", "tl", "tgl", "tagalog", "filipino" -> "Filipino"
        "fr", "fra", "fre", "french" -> "Français"
        "id", "ind", "indonesian" -> "Indonesian"
        "ms", "may", "msa", "malay" -> "Malay"
        "pt", "por", "portuguese" -> "Português"
        "ru", "rus", "russian" -> "Русский"
        "th", "tha", "thai" -> "ภาษาไทย"
        "vi", "vie", "vietnamese" -> "tiếng Việt"
        "zh", "zho", "chi", "chinese" -> "中文"
        "ja", "jpn", "japanese" -> "日本語"
        "ko", "kor", "korean" -> "한국어"
        "es", "spa", "spanish" -> "Español"
        "de", "deu", "ger", "german" -> "Deutsch"
        "it", "ita", "italian" -> "Italiano"
        "tr", "tur", "turkish" -> "Türkçe"
        "el", "ell", "greek" -> "Ελληνικά"
        "he", "heb", "hebrew" -> "עברית"
        "pl", "pol", "polish" -> "Polski"
        "nl", "nld", "dut", "dutch" -> "Nederlands"
        "in" -> "Indonesian"
        else -> raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}

fun detectSubtitleLanguage(
    file: java.io.File,
    fallbackIndex: Int,
    playInfoList: List<com.example.data.model.SubtitleItem>? = null
): String {
    try {
        if (!playInfoList.isNullOrEmpty()) {
            val name = file.nameWithoutExtension
            val numMatch = Regex("(?i)sub_?(\\d+)").find(name)
            if (numMatch != null) {
                val idx = numMatch.groupValues[1].toIntOrNull()
                if (idx != null && idx < playInfoList.size) {
                    val lang = playInfoList[idx].language.trim()
                    if (lang.isNotBlank()) return lang
                }
            }
        }

        if (!file.exists() || file.length() == 0L) return "Subtitle ${fallbackIndex + 1}"

        val maxBytes = 24576
        val buffer = ByteArray(maxBytes.coerceAtMost(file.length().toInt()))
        file.inputStream().use { it.read(buffer) }
        val text = String(buffer, Charsets.UTF_8)

        val headerMatch = Regex("(?i)(?:Language|lang):\\s*([a-zA-Z\\-_]+)").find(text)
        if (headerMatch != null) {
            val code = headerMatch.groupValues[1].lowercase().trim()
            val mapped = mapLanguageCodeToName(code)
            if (mapped.isNotBlank() && !mapped.equals(code, ignoreCase = true)) return mapped
        }

        var arabicCount = 0
        var bengaliCount = 0
        var punjabiCount = 0
        var devanagariCount = 0
        var tamilCount = 0
        var teluguCount = 0
        var kannadaCount = 0
        var malayalamCount = 0
        var thaiCount = 0
        var cyrillicCount = 0
        var hangulCount = 0
        var kanaCount = 0
        var cjkCount = 0
        var greekCount = 0
        var hebrewCount = 0

        for (ch in text) {
            when (ch.code) {
                in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> arabicCount++
                in 0x0980..0x09FF -> bengaliCount++
                in 0x0A00..0x0A7F -> punjabiCount++
                in 0x0900..0x097F -> devanagariCount++
                in 0x0B80..0x0BFF -> tamilCount++
                in 0x0C00..0x0C7F -> teluguCount++
                in 0x0C80..0x0CFF -> kannadaCount++
                in 0x0D00..0x0D7F -> malayalamCount++
                in 0x0E00..0x0E7F -> thaiCount++
                in 0x0400..0x04FF -> cyrillicCount++
                in 0xAC00..0xD7AF -> hangulCount++
                in 0x3040..0x30FF -> kanaCount++
                in 0x4E00..0x9FFF -> cjkCount++
                in 0x0370..0x03FF -> greekCount++
                in 0x0590..0x05FF -> hebrewCount++
            }
        }

        if (bengaliCount > 10) return "বাংলা"
        if (punjabiCount > 10) return "ਪੰਜਾਬੀ"
        if (devanagariCount > 10) return "हिन्दी"
        if (tamilCount > 10) return "தமிழ்"
        if (teluguCount > 10) return "తెలుగు"
        if (kannadaCount > 10) return "ಕನ್ನಡ"
        if (malayalamCount > 10) return "മലയാളം"
        if (arabicCount > 10) {
            val lower = text.lowercase()
            return if (lower.contains("کو") || lower.contains("کے") || lower.contains("میں") || lower.contains("ہے")) "اُردُو" else "العَرَبِيةُ"
        }
        if (thaiCount > 10) return "ภาษาไทย"
        if (cyrillicCount > 10) return "Русский"
        if (hangulCount > 10) return "한국어"
        if (kanaCount > 10) return "日本語"
        if (cjkCount > 10) return "中文"
        if (greekCount > 10) return "Ελληνικά"
        if (hebrewCount > 10) return "עברית"

        val lower = text.lowercase()
        if (Regex("[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ]").containsMatchIn(lower)) {
            return "tiếng Việt"
        }
        if (lower.contains("¿") || lower.contains("¡") || (lower.contains(" el ") && lower.contains(" que ") && lower.contains(" por "))) {
            return "Español"
        }
        if (lower.contains("ç") || (lower.contains(" vous ") && lower.contains(" dans ") && lower.contains(" pour "))) {
            return "Français"
        }
        if (lower.contains("ß") || (lower.contains(" nicht ") && lower.contains(" und ") && lower.contains(" ich "))) {
            return "Deutsch"
        }
        if (lower.contains("ã") || lower.contains("õ") || (lower.contains(" você ") && lower.contains(" não "))) {
            return "Português"
        }
        if (lower.contains(" yang ") && (lower.contains(" tidak ") || lower.contains(" dengan ") || lower.contains(" mereka "))) {
            return "Indonesian"
        }
        if (lower.contains(" ang ") && (lower.contains(" mga ") || lower.contains(" hindi ") || lower.contains(" para sa "))) {
            return "Filipino"
        }
        if (lower.contains(" the ") || lower.contains(" you ") || lower.contains(" to ") || lower.contains(" that ") || lower.contains(" is ") || lower.contains(" it ")) {
            return "English"
        }
    } catch (_: Exception) {}
    return "Subtitle ${fallbackIndex + 1}"
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun OfflinePlayerScreen(
    fileToPlay: java.io.File,
    viewModel: com.example.ui.viewmodel.MovieViewModel? = null,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(fileToPlay.absolutePath) {
        com.example.data.download.MovieDownloadCleanup.activePlayingVideoPath = fileToPlay.absolutePath
        onDispose {
            if (com.example.data.download.MovieDownloadCleanup.activePlayingVideoPath == fileToPlay.absolutePath) {
                com.example.data.download.MovieDownloadCleanup.activePlayingVideoPath = null
            }
        }
    }
    val epMatch = Regex("_S(\\d+)E(\\d+)").find(fileToPlay.nameWithoutExtension)
    val displayTitle = if (epMatch != null) {
        val showPrefix = fileToPlay.nameWithoutExtension.substringBefore("_S").replace("_", " ")
        "$showPrefix - S${epMatch.groupValues[1]} E${epMatch.groupValues[2]}"
    } else {
        fileToPlay.nameWithoutExtension.replace("_", " ")
    }

    // Discover local subtitle files in this episode's folder
    val localSubtitles = remember(fileToPlay) {
        val parent = fileToPlay.parentFile
        val found = mutableListOf<Pair<java.io.File, String>>()
        // Episode captions come only from this episode's own download folder. The
        // show folder can hold another episode's manifest, so it is used as a
        // fallback for movies (no SxxExx in the file name) only.
        val searchDirs = if (epMatch != null) listOfNotNull(parent)
            else listOfNotNull(parent, parent?.parentFile).distinct()

        // 1. Try reading subtitles.json from episode or show folder
        for (dir in searchDirs) {
            val jsonFile = java.io.File(dir, "subtitles.json")
            if (jsonFile.exists() && jsonFile.length() > 0) {
                try {
                    val content = jsonFile.readText()
                    val arr = org.json.JSONArray(content)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val lang = obj.optString("language", "")
                        val fileName = obj.optString("fileName", "")
                        if (lang.isNotBlank() && fileName.isNotBlank()) {
                            val candidate = java.io.File(dir, fileName)
                            val altCandidate = if (epMatch == null && parent != null && parent != dir) java.io.File(parent, fileName) else null
                            val resolvedFile = when {
                                candidate.exists() && candidate.length() > 0 -> candidate
                                altCandidate != null && altCandidate.exists() && altCandidate.length() > 0 -> altCandidate
                                else -> null
                            }
                            if (resolvedFile != null) {
                                found.add(Pair(resolvedFile, lang))
                            }
                        }
                    }
                    if (found.isNotEmpty()) break
                } catch (_: Exception) {}
            }
        }

        // 2. If no subtitles found via subtitles.json, scan subtitle files on disk
        if (found.isEmpty() && parent != null) {
            val files = parent.listFiles { f ->
                f.isFile && (f.extension.lowercase() in setOf("vtt", "srt", "ass", "ssa"))
            }?.sortedBy { it.name } ?: emptyList()

            for ((index, f) in files.withIndex()) {
                val name = f.nameWithoutExtension
                val isLegacyNumeric = name.matches(Regex("(?i)^sub_\\d+$")) || name.matches(Regex("^\\d+$"))

                val display = if (isLegacyNumeric) {
                    detectSubtitleLanguage(f, index, if (epMatch == null) viewModel?.playInfo?.subTitleList else null)
                } else {
                    val rawLang = if (name.contains("__")) {
                        name.substringAfterLast("__")
                    } else if (name.contains("_") && !name.startsWith("sub_")) {
                        name.substringAfterLast("_")
                    } else {
                        name
                    }
                    mapLanguageCodeToName(rawLang)
                }
                found.add(Pair(f, display))
            }

            // Persist detected subtitles into subtitles.json so future loads are instant
            if (found.isNotEmpty()) {
                try {
                    val arr = org.json.JSONArray()
                    for ((file, lang) in found) {
                        val item = org.json.JSONObject()
                        item.put("language", lang)
                        item.put("fileName", file.name)
                        arr.put(item)
                    }
                    val jsonFile = java.io.File(parent, "subtitles.json")
                    jsonFile.writeText(arr.toString())
                } catch (_: Throwable) {}
            }
        }

        // Never borrow a caption file that belongs to a different SxxExx episode.
        if (epMatch != null) {
            val currentSeason = epMatch.groupValues[1].toIntOrNull()
            val currentEpisodeNumber = epMatch.groupValues[2].toIntOrNull()
            val episodeInFilename = Regex("(?i)S(\\d+)[ _.-]?E(\\d+)")
            found.removeAll { (subtitleFile, _) ->
                val match = episodeInFilename.find(subtitleFile.nameWithoutExtension)
                match != null && (
                    match.groupValues[1].toIntOrNull() != currentSeason ||
                        match.groupValues[2].toIntOrNull() != currentEpisodeNumber
                    )
            }
        }

        // Make display names unique if duplicates occur
        val uniqueFound = mutableListOf<Pair<java.io.File, String>>()
        val countMap = mutableMapOf<String, Int>()
        for ((file, lang) in found) {
            val count = countMap.getOrDefault(lang, 0) + 1
            countMap[lang] = count
            val finalName = if (count > 1) "$lang ($count)" else lang
            uniqueFound.add(Pair(file, finalName))
        }
        uniqueFound
    }

    // Start from this file's own English captions. A previously played episode's
    // subtitle must never carry over.
    var selectedOfflineSub by remember(fileToPlay) {
        mutableStateOf(localSubtitles.firstOrNull { SubtitlePreference.isEnglish(it.second) })
    }
    val display = rememberDisplayPreferences()
    var offlineDelay by remember(fileToPlay) { mutableIntStateOf(0) }
    var embedded by remember(fileToPlay) { mutableStateOf(false) }
    var selectedOfflineSpeed by remember { mutableStateOf(1.0f) }
    var activeOfflineSheet by remember { mutableStateOf<String?>(null) } // "player_settings", "subtitle", "speed"

    var isOfflineControllerVisible by remember { mutableStateOf(true) }
    var isOfflinePlaying by remember { mutableStateOf(true) }
    var currentOfflineProgressMs by remember { mutableStateOf(0L) }
    var offlineDurationMs by remember { mutableStateOf(0L) }
    var isOfflineBuffering by remember { mutableStateOf(false) }
    var isOfflineSeeking by remember { mutableStateOf(false) }
    var offlineLock by rememberSaveable { mutableStateOf(PlayerLock.UNLOCKED) }
    val offlineSeekLocked = offlineLock != PlayerLock.UNLOCKED
    val offlineFullLocked = offlineLock == PlayerLock.FULL
    // Independent visibility for the unlock glyph in the downloaded player, for
    // exactly the same reason as the streaming player: Full Lock must survive the
    // icon auto-hiding.
    var offlineLockIconVisible by remember { mutableStateOf(false) }
    var offlineLockIconTick by remember { mutableIntStateOf(0) }
    var offlineGestureHud by remember { mutableStateOf<PlayerGestureHud?>(null) }
    var offlineSeekPositionMs by remember { mutableStateOf(0L) }
    var offlineSeekFraction by remember { mutableStateOf(0f) }
    var lastOfflineSeekFinishedTime by remember { mutableStateOf(0L) }

    val offlinePosterFile = remember(fileToPlay) {
        val candidateDirs = listOfNotNull(fileToPlay.parentFile, fileToPlay.parentFile?.parentFile)
        for (d in candidateDirs) {
            val p = java.io.File(d, "poster.jpg")
            if (p.exists() && p.length() > 0) return@remember p
        }
        null
    }

    // Double-Tap Gesture Indicator States
    var offlineDoubleTapSide by remember { mutableStateOf<String?>(null) }
    var offlineDoubleTapText by remember { mutableStateOf<String?>(null) }
    var offlineGestureTrigger by remember { mutableStateOf(0L) }
    var isOfflineZoomed by remember { mutableStateOf(false) }
    var offlinePlayerViewRef by remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }

    val offlineConfiguration = androidx.compose.ui.platform.LocalConfiguration.current
    val isOfflineFullscreen = offlineConfiguration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val offlineActivity = context as? android.app.Activity
    val isOfflineInPip = offlineActivity?.isInPictureInPictureMode ?: false

    DisposableEffect(offlineActivity) {
        val originalBrightness = offlineActivity?.window?.attributes?.screenBrightness
        onDispose {
            offlineActivity?.window?.let { window ->
                val attributes = window.attributes
                attributes.screenBrightness = originalBrightness ?: -1f
                window.attributes = attributes
            }
        }
    }

    BackHandler {
        if (offlineSeekLocked) {
            offlineLock = PlayerLock.UNLOCKED
            isOfflineControllerVisible = true
            offlineLockIconVisible = false
        } else if (activeOfflineSheet != null) {
            activeOfflineSheet = null
        } else {
            offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            onDismiss()
        }
    }

    val offlineSurroundProcessor = remember { com.example.util.SurroundAudioProcessor() }
    LaunchedEffect(display.surroundMode, display.surroundIntensity) {
        offlineSurroundProcessor.intensity = display.surroundIntensity / 100f
        offlineSurroundProcessor.mode = com.example.util.SurroundMode.fromKey(display.surroundMode)
    }

    var localAudioLabels by remember(fileToPlay) { mutableStateOf<Map<Int, String>>(emptyMap()) }
    val exoPlayer = remember(fileToPlay, display.decoder) {
        ExoPlayer.Builder(context, renderers(context, display.decoder, offlineSurroundProcessor)).build()
    }
    LaunchedEffect(exoPlayer) {
        val local = withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.example.data.download.localPlayback(fileToPlay)
        }
        localAudioLabels = local.audioLabels
        exoPlayer.setMediaSource(local.source, currentOfflineProgressMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = isOfflinePlaying
        exoPlayer.setPlaybackSpeed(selectedOfflineSpeed)
    }

    LaunchedEffect(exoPlayer, selectedOfflineSub, embedded) {
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !embedded).build()
    }

    DisposableEffect(exoPlayer) {
        offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        offlineActivity?.window?.decorView?.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
            or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isOfflineBuffering = (state == androidx.media3.common.Player.STATE_BUFFERING)
                if (state == androidx.media3.common.Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0) offlineDurationMs = dur
                }
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                val dur = exoPlayer.duration
                if (dur > 0) offlineDurationMs = dur
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isOfflinePlaying = playWhenReady
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    // Keep orientation strictly locked to horizontal landscape & keep system bars hidden
    LaunchedEffect(Unit) {
        if (offlineActivity != null) {
            offlineActivity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            offlineActivity.window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    // Progress ticker
    LaunchedEffect(exoPlayer, isOfflinePlaying) {
        if (isOfflinePlaying) {
            while (true) {
                if (!isOfflineSeeking && System.currentTimeMillis() - lastOfflineSeekFinishedTime > 1200L) {
                    val pos = exoPlayer.currentPosition
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        currentOfflineProgressMs = pos
                        offlineDurationMs = dur
                    }
                }
                delay(1000)
            }
        }
    }

    // Auto-hide controller
    LaunchedEffect(isOfflineControllerVisible, isOfflinePlaying, isOfflineSeeking) {
        if (isOfflineControllerVisible && isOfflinePlaying && !isOfflineSeeking) {
            delay(4000)
            isOfflineControllerVisible = false
        }
    }

    // Full Lock glyph auto-hide (downloaded player)
    LaunchedEffect(offlineFullLocked, offlineLockIconTick) {
        if (!offlineFullLocked) {
            offlineLockIconVisible = false
            return@LaunchedEffect
        }
        offlineLockIconVisible = true
        delay(3000)
        offlineLockIconVisible = false
    }

    LaunchedEffect(offlineFullLocked) {
        if (offlineFullLocked) {
            isOfflineControllerVisible = false
            offlineGestureHud = null
        }
    }

    // Reset gesture animation
    LaunchedEffect(offlineGestureTrigger) {
        if (offlineGestureTrigger > 0L) {
            delay(750)
            offlineDoubleTapSide = null
            offlineDoubleTapText = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                val view = android.view.LayoutInflater.from(ctx).inflate(com.example.R.layout.texture_player_view, null) as androidx.media3.ui.PlayerView
                offlinePlayerViewRef = view
                view.keepScreenOn = true
                view.isHapticFeedbackEnabled = false
                view.isSoundEffectsEnabled = false
                view.useController = false
                view.apply {
                    subtitleView?.setViewType(androidx.media3.ui.SubtitleView.VIEW_TYPE_CANVAS)
                    val cleanStyle = androidx.media3.ui.CaptionStyleCompat(
                        android.graphics.Color.WHITE,
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                        androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        android.graphics.Color.BLACK,
                        null
                    )
                    subtitleView?.setStyle(cleanStyle)
                    player = exoPlayer
                }
            },
            update = { view ->
                view.player = exoPlayer
                view.resizeMode = display.resize
                applySubtitleStyle(view, display)
            },
            modifier = Modifier.fillMaxSize()
        )

        selectedOfflineSub?.let { (file, _) ->
            ExternalCaptions(exoPlayer, file.absolutePath, true, 0, offlineDelay, display.scale,
                display.color, display.background, display.position) {}
        }
        // Full-surface gestures sit below the visible controls.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .playerDragGestures(
                    player = exoPlayer,
                    seekEnabled = !offlineSeekLocked,
                    enabled = offlineLock != PlayerLock.FULL,
                    onHud = { offlineGestureHud = it },
                    onSeekCommit = { target ->
                        currentOfflineProgressMs = target
                        exoPlayer.seekTo(target)
                    }
                )
                .pointerInput(offlineLock, exoPlayer) {
                    if (offlineFullLocked) {
                        detectTapGestures(onTap = { offlineLockIconTick += 1 })
                        return@pointerInput
                    }
                    playbackGestures(exoPlayer,
                        onTap = {
                            isOfflineControllerVisible = !isOfflineControllerVisible
                        },
                        onDoubleTap = { tapOffset: androidx.compose.ui.geometry.Offset ->
                            val width = size.width.toFloat()
                            val x = tapOffset.x
                            val leftBoundary = width * 0.35f
                            val rightBoundary = width * 0.65f

                            if (offlineSeekLocked && (x < leftBoundary || x > rightBoundary)) {
                                offlineDoubleTapSide = if (x < leftBoundary) "left" else "right"
                                offlineDoubleTapText = "LOCKED"
                                offlineGestureTrigger = System.currentTimeMillis()
                            } else when {
                                x < leftBoundary -> {
                                    // Left: rewind 10s
                                    val current = exoPlayer.currentPosition
                                    val target = (current - 10000L).coerceAtLeast(0L)
                                    exoPlayer.seekTo(target)
                                    offlineDoubleTapSide = "left"
                                    offlineDoubleTapText = "-10s"
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                                x > rightBoundary -> {
                                    // Right: forward 10s
                                    val current = exoPlayer.currentPosition
                                    val dur = exoPlayer.duration
                                    val target = if (dur > 0) (current + 10000L).coerceAtMost(dur) else current + 10000L
                                    exoPlayer.seekTo(target)
                                    offlineDoubleTapSide = "right"
                                    offlineDoubleTapText = "+10s"
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                                else -> {
                                    // Center: toggle play / pause
                                    if (exoPlayer.isPlaying) {
                                        exoPlayer.pause()
                                        isOfflinePlaying = false
                                        offlineDoubleTapSide = "center"
                                        offlineDoubleTapText = "PAUSE"
                                    } else {
                                        exoPlayer.play()
                                        isOfflinePlaying = true
                                        offlineDoubleTapSide = "center"
                                        offlineDoubleTapText = "PLAY"
                                    }
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                            }
                        }
                    )
                }
        )

        // Double-Tap Animated Feedback Badges
        androidx.compose.animation.AnimatedVisibility(
            visible = offlineDoubleTapSide != null,
            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
            exit = fadeOut(tween(250)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (offlineDoubleTapSide) {
                    "left" -> Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(0.38f)
                            .align(Alignment.CenterStart),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayerTapBadge(
                            icon = Icons.Filled.Replay10,
                            text = offlineDoubleTapText ?: "-10s"
                        )
                    }
                    "right" -> Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(0.38f)
                            .align(Alignment.CenterEnd),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayerTapBadge(
                            icon = Icons.Filled.Forward10,
                            text = offlineDoubleTapText ?: "+10s"
                        )
                    }
                    "center" -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayerTapBadge(
                            icon = if (isOfflinePlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            text = offlineDoubleTapText ?: "",
                            circular = true
                        )
                    }
                }
            }
        }

        // Custom Playback Controller Overlay (matching normal player without settings & download)
        androidx.compose.animation.AnimatedVisibility(
            visible = isOfflineControllerVisible && !isOfflineInPip && offlineLock != PlayerLock.FULL,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar: Back button on the left, Title in center
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopStart)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .clickable(enabled = false) {}
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                        onDismiss()
                    }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Close Player", tint = Color.White)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = displayTitle,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { activeOfflineSheet = "player_settings" }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Playback Settings", tint = Color.White)
                    }
                }

                // Bottom Controls: Floating Seek Preview + Controls Row
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))
                            )
                        )
                        .navigationBarsPadding()
                        .clickable(enabled = false) {}
                ) {
                    // Floating Seek Preview Popup
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isOfflineSeeking,
                        enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                        exit = fadeOut(tween(120))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Spacer(modifier = Modifier.size(32.dp))
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                            ) {
                                SeekPreviewPopup(
                                    seekMs = offlineSeekPositionMs,
                                    fraction = offlineSeekFraction,
                                    previewSource = fileToPlay
                                )
                            }
                            Spacer(modifier = Modifier.width(120.dp))
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Play/Pause Button
                        IconButton(
                            onClick = {
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                    isOfflinePlaying = false
                                } else {
                                    exoPlayer.play()
                                    isOfflinePlaying = true
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                if (isOfflinePlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        // Video Progress Bar (Thin, crisp line matching online player)
                        VideoProgressBar(
                            currentPositionMs = if (isOfflineSeeking) offlineSeekPositionMs else currentOfflineProgressMs,
                            durationMs = offlineDurationMs,
                            onSeek = { offlineSeekPositionMs = it },
                            onSeekFinished = { targetMs ->
                                lastOfflineSeekFinishedTime = System.currentTimeMillis()
                                currentOfflineProgressMs = targetMs
                                exoPlayer.seekTo(targetMs)
                            },
                            onSeekingChanged = { seeking, ms, frac ->
                                isOfflineSeeking = seeking
                                if (seeking) {
                                    isOfflineControllerVisible = true
                                }
                                offlineSeekPositionMs = ms
                                offlineSeekFraction = frac
                            },
                            enabled = !offlineSeekLocked,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )

                        // Position / Duration text
                        Text(
                            text = "${formatTime(if (isOfflineSeeking) offlineSeekPositionMs else currentOfflineProgressMs)}/${formatTime(offlineDurationMs)}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        // PIP Button
                        IconButton(
                            onClick = {
                                if (offlineActivity != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                    offlineActivity.enterPictureInPictureMode(
                                        android.app.PictureInPictureParams.Builder().build()
                                    )
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.PictureInPicture,
                                contentDescription = "PiP Mode",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        // Aspect Ratio Toggle (Fit / Zoom to fill screen) - always strictly locked to horizontal
                        IconButton(
                            onClick = {
                                isOfflineZoomed = !isOfflineZoomed
                                display.resize = if (isOfflineZoomed) {
                                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                } else {
                                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (isOfflineZoomed) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                contentDescription = "Toggle Aspect Ratio",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }

        if (!isOfflineInPip && (offlineLockIconVisible || (isOfflineControllerVisible && !offlineFullLocked))) {
            PlayerLockControl(
                lock = offlineLock,
                preferFull = display.fullLock,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 56.dp, end = 10.dp)
                    .then(if (offlineFullLocked && offlineLockIconVisible) Modifier.padding(4.dp) else Modifier)
            ) {
                offlineLock = it
                offlineGestureHud = null
                if (it == PlayerLock.FULL) {
                    isOfflineControllerVisible = false
                    offlineLockIconVisible = true
                    offlineLockIconTick += 1
                } else {
                    isOfflineControllerVisible = true
                    offlineLockIconVisible = false
                }
            }
        }
        PlayerGestureHud(
            hud = offlineGestureHud,
            modifier = Modifier.align(Alignment.Center)
        )
        if (isOfflineBuffering) {
            BufferingMorphIndicator(modifier = Modifier.align(Alignment.Center))
        }

        if (activeOfflineSheet != null) {
            UniversalPlayerSheet(
                player = exoPlayer, speed = selectedOfflineSpeed,
                onSpeed = { selectedOfflineSpeed = it; exoPlayer.setPlaybackSpeed(it) },
                resizeMode = display.resize, onResizeMode = { display.resize = it },
                subtitleLanguages = localSubtitles.map { it.second }, selectedSubtitleLanguage = selectedOfflineSub?.second,
                subtitlesOff = selectedOfflineSub == null && !embedded,
                onSelectSubtitle = { label -> embedded = false; selectedOfflineSub = localSubtitles.firstOrNull { it.second == label } },
                onEmbedded = { embedded = true; selectedOfflineSub = null }, onRetrySubtitles = {}, online = false,
                subtitleScale = display.scale, onSubtitleScale = { display.scale = it },
                subtitleColor = display.color, onSubtitleColor = { display.color = it },
                subtitleBackground = display.background, onSubtitleBackground = { display.background = it },
                subtitlePosition = display.position, onSubtitlePosition = { display.position = it },
                subtitleDelayMs = offlineDelay, onSubtitleDelay = { offlineDelay = it },
                onDismiss = { activeOfflineSheet = null },
                display = display,
                surround = offlineSurroundProcessor,
                localAudioLabels = localAudioLabels,
                extraPlayback = { PlaybackPreferences(display) }
            )
        }
    }
}

@Composable
fun W2GPartyPlayerBottomView(
    room: com.example.data.model.W2GRoomDetail,
    viewModel: MovieViewModel,
    context: android.content.Context,
    onSyncWithHost: () -> Unit = {}
) {
    var chatMessageInput by remember { mutableStateOf("") }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    androidx.compose.runtime.LaunchedEffect(viewModel.w2gMessages.size) {
        if (viewModel.w2gMessages.isNotEmpty()) {
            listState.animateScrollToItem(viewModel.w2gMessages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F12))
    ) {
        // 1. Status Bar directly below video player (matches AniFam official W2G UI)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF141418))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // [LIVE] badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF22C55E))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "LIVE",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (!viewModel.isHostingW2G && viewModel.isGuestWatchingOnOwn) {
                // "Watching on your own" + [Sync with host] button (matches AniFam official app)
                Text(
                    text = "Watching on your own",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.weight(1f))

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFEF4444),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSyncWithHost() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Sync with host",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Sync with host",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                // [HOST] or [GUEST] badge
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (viewModel.isHostingW2G) Color(0xFFEF4444) else Color(0xFF3B82F6))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (viewModel.isHostingW2G) "HOST" else "GUEST",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Playback control description
                Text(
                    text = if (viewModel.isHostingW2G) "You control playback for everyone" else "Playback is synced to the host",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            // Viewers count
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Group,
                    contentDescription = "Members",
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "${room.members ?: 1}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Host Avatar & Room Code strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Host Avatar with live indicator dot
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(34.dp)) {
                    val hostAvatar = room.host?.fullAvatarUrl ?: ""
                    if (hostAvatar.isNotEmpty()) {
                        AsyncImage(
                            model = hostAvatar,
                            contentDescription = room.host?.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF27272A), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = (room.host?.name ?: "H").take(1).uppercase(),
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    // Red dot indicator
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(Color(0xFFEF4444), CircleShape)
                            .border(1.5.dp, Color(0xFF0F0F12), CircleShape)
                            .align(Alignment.BottomEnd)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = room.host?.name ?: "Host",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Room Code with Copy
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1E1F24))
                    .clickable {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val clip = android.content.ClipData.newPlainText("Room Code", room.public_id)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Code copied: ${room.public_id}", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Code: ${room.public_id}",
                    color = Color(0xFFF87171),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy Code",
                    tint = TextSecondary,
                    modifier = Modifier.size(13.dp)
                )
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), thickness = 0.8.dp)

        // 2. Chat messages area (taking full vertical height weight(1f))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (viewModel.w2gMessages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 40.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Text(
                        text = "No messages yet. Say hi!",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 13.sp
                    )
                }
            } else {
                androidx.compose.foundation.lazy.LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(viewModel.w2gMessages) { msg ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top
                        ) {
                            val avatar = msg.user?.fullAvatarUrl ?: ""
                            if (avatar.isNotEmpty()) {
                                AsyncImage(
                                    model = avatar,
                                    contentDescription = msg.user?.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(Color(0xFFEF4444), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = (msg.user?.name ?: "U").take(1).uppercase(),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = msg.user?.name ?: "Member",
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Surface(
                                    color = Color(0xFF1E1F24),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = msg.body,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Bottom comment bar (pinned right above phone's back / navigation bar)
        Surface(
            color = Color(0xFF0F0F12),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Pill input box
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(Color(0xFF1E1F24), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.1f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = chatMessageInput,
                        onValueChange = {
                            if (it.length <= (room.chat?.max_length ?: 200)) {
                                chatMessageInput = it
                            }
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = Color.White,
                            fontSize = 14.sp
                        ),
                        singleLine = true,
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(CinematicRed),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { innerTextField ->
                            if (chatMessageInput.isEmpty()) {
                                Text(
                                    text = if (viewModel.w2gSlowModeRemaining > 0) "Slow mode (${viewModel.w2gSlowModeRemaining}s)..." else "Message",
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 14.sp
                                )
                            }
                            innerTextField()
                        }
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Send Button with red paper plane or slow mode countdown
                val isSendEnabled = chatMessageInput.isNotBlank() && viewModel.w2gSlowModeRemaining == 0
                IconButton(
                    onClick = {
                        val toSend = chatMessageInput.trim()
                        if (toSend.isNotEmpty()) {
                            viewModel.sendW2GMessage(
                                text = toSend,
                                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                            )
                            chatMessageInput = ""
                        }
                    },
                    enabled = isSendEnabled,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (viewModel.w2gSlowModeRemaining > 0) {
                        Text(
                            text = "${viewModel.w2gSlowModeRemaining}s",
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = "Send",
                            tint = if (chatMessageInput.isNotBlank()) Color(0xFFEF4444) else Color.White.copy(alpha = 0.25f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Hides or restores both system bars. `systemUiVisibility` is ignored from Android 11
 * onwards, which is why the bars stayed visible on modern phones; the WindowInsets
 * controller is the supported path there.
 */
internal fun applyImmersiveMode(activity: android.app.Activity, immersive: Boolean) {
    val window = activity.window
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        // Keep edge-to-edge enabled at all times; toggling decorFitsSystemWindows back to true
        // causes adjustResize to shrink the root AND double-pad IME-aware docks halfway up.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) {
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (immersive) {
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        } else {
            android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }
}
