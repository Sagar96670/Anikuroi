package com.example.ui.music

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import com.example.data.network.YouTubeMusicClient
import com.example.music.YouTubeMusicAuth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.MusicAudioQuality
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicSource
import com.example.data.model.MusicStreamQuality
import com.example.music.MusicCacheManager
import com.example.music.MusicHiddenTracksStore
import com.example.music.MusicPlayerController
import com.example.music.MusicPreferences
import com.example.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Dedicated Music Settings root (Issue 18) opened in ONE tap from Music -> Settings.
 *
 * Includes:
 * - Playback & Stream Quality, Auto Queue, Preload, Resume, Real Overlapping Crossfade,
 *   Sleep Timer (shared SleepTimerDialog), Best Part.
 * - Audio effects (6-band EQ, Extra Bass, Virtual 5.1 Surround, Enhancement) + Karaoke.
 * - Branded Music Sources with real logos & Offline Only sync (Issue 44).
 * - Direct top-level Hidden Songs entry with broken-heart icon (Issue 39).
 * - Download Quality picker, Wi-Fi only, optional folder organization (Issue 15), cache.
 * - Shared Notifications & Personalization shortcuts.
 */
@Composable
fun MusicSettingsSubScreen(
    onBack: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenKaraoke: () -> Unit = {},
    onOpenHiddenSongs: () -> Unit = {},
    onOpenNotifications: (() -> Unit)? = null,
    onOpenPersonalization: (() -> Unit)? = null,
    isRootTab: Boolean = false,
    bottomPadding: Dp = 28.dp
) {
    var currentPage by remember { mutableStateOf<String?>(null) }
    if (!isRootTab || currentPage != null) BackHandler {
        if (currentPage != null) currentPage = null else onBack()
    }
    val context = LocalContext.current
    val palette = Appearance.palette
    var cacheBytes by remember { mutableLongStateOf(MusicCacheManager.transientCacheBytes(context)) }
    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showAddProvider by remember { mutableStateOf(false) }
    var newProvName by remember { mutableStateOf("") }
    var newProvUrl by remember { mutableStateOf("") }
    var showStreamDialog by remember { mutableStateOf(false) }
    var showDownloadQualityDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showFolderChoiceDialog by remember { mutableStateOf(false) }
    var showYtLoginDialog by remember { mutableStateOf(false) }
    var isMigratingMusic by remember { mutableStateOf(false) }
    var migrationProgressText by remember { mutableStateOf("") }
    val settingsScope = rememberCoroutineScope()
    val sleepRemainingMs by MusicPlayerController.sleepRemainingMs.collectAsState()
    val sleepEndOfTrack by MusicPlayerController.sleepEndOfTrack.collectAsState()
    val hiddenTracks by MusicHiddenTracksStore.entities.collectAsState()
    val offlineOnly = MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE

    val shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 14.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .then(if (isRootTab) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = bottomPadding)
    ) {
        val pageTitle = when (currentPage) {
            "playback" -> "Playback"
            "sound" -> "Sound"
            "sources" -> "Discovery & sources"
            "downloads" -> "Downloads & storage"
            else -> "Music settings"
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isRootTab || currentPage != null) {
                IconButton(
                    onClick = { if (currentPage != null) currentPage = null else onBack() },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                Spacer(Modifier.width(4.dp))
            }
            Text(pageTitle, color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        if (currentPage == null) {
            // Landing page — matches Movie Settings category layout.
            SectionLabel("Account")
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.surface)
                    .border(1.dp, palette.outline.copy(alpha = 0.65f), shape)
                    .clickable { if (!YouTubeMusicAuth.isSignedIn) showYtLoginDialog = true }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(palette.surfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_music_ytmusic),
                            contentDescription = "YouTube Music",
                            modifier = Modifier.size(28.dp).clip(CircleShape)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (YouTubeMusicAuth.isSignedIn) "YouTube Music connected" else "Log in to YouTube Music",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (YouTubeMusicAuth.isSignedIn) "Personalized mixes, history & liked songs active"
                            else "Sync listening history & personalized picks",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    if (!YouTubeMusicAuth.isSignedIn) {
                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (YouTubeMusicAuth.isSignedIn) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, palette.outline, RoundedCornerShape(12.dp))
                        .clickable {
                            YouTubeMusicAuth.signOut(context)
                            YouTubeMusicClient.clearDiscoveryCaches()
                            Toast.makeText(context, "Signed out of YouTube Music", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = AccentContent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Sign out", color = AccentContent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("Music preferences")
            Spacer(Modifier.height(6.dp))
            MusicSettingsCard(shape) {
                MusicCategoryRow(
                    icon = Icons.Outlined.HighQuality,
                    title = "Playback",
                    subtitle = "Stream quality, Auto Queue & sleep timer",
                    onClick = { currentPage = "playback" }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = palette.outline.copy(alpha = 0.50f))
                MusicCategoryRow(
                    icon = Icons.Outlined.Equalizer,
                    title = "Sound",
                    subtitle = "Equalizer, bass, surround & karaoke",
                    onClick = { currentPage = "sound" }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = palette.outline.copy(alpha = 0.50f))
                MusicCategoryRow(
                    icon = BrokenHeartVector,
                    title = "Discovery & sources",
                    subtitle = "JioSaavn, YouTube Music & hidden songs",
                    onClick = { currentPage = "sources" }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = palette.outline.copy(alpha = 0.50f))
                MusicCategoryRow(
                    icon = Icons.Filled.DeleteOutline,
                    title = "Downloads & storage",
                    subtitle = "Quality, smart liked downloads & cache",
                    onClick = { currentPage = "downloads" }
                )
            }
            if (onOpenNotifications != null || onOpenPersonalization != null) {
                Spacer(Modifier.height(20.dp))
                SectionLabel("Appearance & notifications")
                Spacer(Modifier.height(6.dp))
                MusicSettingsCard(shape) {
                    if (onOpenNotifications != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenNotifications).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Notifications", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text("Playback controls, downloads and alerts", color = TextSecondary, fontSize = 12.sp)
                            }
                            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
                        }
                    }
                    if (onOpenNotifications != null && onOpenPersonalization != null) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = palette.outline.copy(alpha = 0.50f))
                    }
                    if (onOpenPersonalization != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenPersonalization).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Personalization", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text("Theme, accent color, UI style and animations", color = TextSecondary, fontSize = 12.sp)
                            }
                            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }

        if (currentPage == "playback") {
        SectionLabel("Playback")
        Spacer(Modifier.height(6.dp))
        MusicSettingsCard(shape) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { showStreamDialog = true }.padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.HighQuality, null, tint = AccentContent, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Stream quality", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(MusicPreferences.streamingQuality.label, color = TextSecondary, fontSize = 12.sp)
                }
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow("Auto Queue", "Continue with similar songs", MusicPreferences.autoplayEnabled) {
                MusicPreferences.updateAutoplayEnabled(it)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow("Preload next song", "Prepare the next song during playback", MusicPreferences.preloadNextEnabled) {
                MusicPreferences.updatePreloadNextEnabled(it)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow("Resume queue", "Restore last track and position paused on launch", MusicPreferences.resumeQueueEnabled) {
                MusicPreferences.updateResumeQueueEnabled(it)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { showSleepDialog = true }.padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Bedtime, null, tint = AccentContent, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Sleep timer", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    val remMin = sleepRemainingMs?.let { ((it + 59_999L) / 60_000L).toInt().coerceAtLeast(1) }
                    Text(
                        when {
                            sleepEndOfTrack -> "Stops after the current track"
                            remMin != null -> "Stops in $remMin min"
                            else -> "Off"
                        },
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow(
                "Show Best Part shortcut",
                "Show when a highlight is available",
                MusicPreferences.showBestPart
            ) { MusicPreferences.updateShowBestPart(it) }
        }
        }

        if (currentPage == "sound") {
        Spacer(Modifier.height(6.dp))
        SectionLabel("Sound")
        Spacer(Modifier.height(6.dp))
        MusicSettingsCard(shape) {
            Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) { SharedAudioAdjustmentRow() }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.outline.copy(alpha = .35f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenEqualizer).padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Equalizer, null, tint = AccentContent, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Equalizer", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Six bands, presets and enhancement", color = TextSecondary, fontSize = 12.sp)
                }
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenKaraoke).padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Mic, null, tint = AccentContent, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Karaoke & vocal remover", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Record with on-device vocal removal", color = TextSecondary, fontSize = 12.sp)
                }
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
            }
        }

        // Issue 39: Direct top-level Hidden Songs entry (NEVER inside Library)
        if (currentPage == "sources") {
        Spacer(Modifier.height(6.dp))
        SectionLabel("Discovery & filters")
        Spacer(Modifier.height(6.dp))
        MusicSettingsCard(shape) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenHiddenSongs).padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(BrokenHeartVector, contentDescription = null, tint = AccentContent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hidden Songs", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (hiddenTracks.isEmpty()) "Manage songs marked Not Interested"
                        else "${hiddenTracks.size} hidden · excluded from recommendations & Auto Queue",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
            }
        }

        Spacer(Modifier.height(20.dp))
        SectionLabel("Music sources")
        Spacer(Modifier.height(6.dp))
        MusicSettingsCard(shape) {
            BrandedSourceToggleRow(
                iconRes = R.drawable.ic_music_jiosaavn,
                title = "JioSaavn",
                subtitle = if (offlineOnly) "Paused in Offline Only mode" else "Primary source for playback & 320 kbps downloads",
                checked = !offlineOnly && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
            ) { MusicPreferences.setSourceEnabled(MusicSource.JIOSAAVN, it) }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            BrandedSourceToggleRow(
                iconRes = R.drawable.ic_music_ytmusic,
                title = "YouTube Music",
                subtitle = if (offlineOnly) "Paused in Offline Only mode" else "Discovery, fallback streaming and supported downloads",
                checked = !offlineOnly && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
            ) { MusicPreferences.setSourceEnabled(MusicSource.YTMUSIC, it) }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow(
                title = "Show YouTube Music results first",
                subtitle = "Display YouTube Music songs above JioSaavn in search",
                checked = MusicPreferences.youtubeResultsFirst
            ) { MusicPreferences.updateYoutubeResultsFirst(it) }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow(
                title = "Offline library only",
                subtitle = "Suspends online sources and restores them when turned off",
                checked = offlineOnly
            ) { MusicPreferences.setOfflineOnly(it) }
            MusicPreferences.customProviders.forEach { custom ->
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
                Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(custom.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(custom.baseUrl, color = TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = custom.enabled,
                        onCheckedChange = { MusicPreferences.toggleCustomProvider(custom.id, it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Appearance.onAccent, checkedTrackColor = AccentContent)
                    )
                    IconButton(onClick = { MusicPreferences.removeCustomProvider(custom.id) }) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove", tint = TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { newProvName = ""; newProvUrl = ""; showAddProvider = true }.padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = AccentContent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add custom provider", color = AccentContent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        }

        if (currentPage == "downloads") {
        Spacer(Modifier.height(6.dp))
        SectionLabel("Downloads & storage")
        Spacer(Modifier.height(6.dp))
        MusicSettingsCard(shape) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDownloadQualityDialog = true }
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Download quality", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (MusicPreferences.downloadQualityRemembered) "${MusicPreferences.downloadQuality.shortLabel} (remembered)"
                        else "Ask before each download",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow(
                "Smart download for liked songs",
                "Auto-download newly liked songs using your quality & Wi-Fi settings",
                MusicPreferences.smartDownloadLiked
            ) {
                MusicPreferences.updateSmartDownloadLiked(it)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow("Wi-Fi only music downloads", "Pause music downloads on mobile data", MusicPreferences.wifiOnlyDownloads) {
                MusicPreferences.updateWifiOnlyDownloads(it)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow(
                "Organize downloads into folders",
                "Use album-based folders (new downloads only; queue unchanged)",
                MusicPreferences.organizeMusicFolders
            ) { next ->
                if (next) showFolderChoiceDialog = true
                else MusicPreferences.updateOrganizeMusicFolders(false)
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { showClearCacheConfirm = true }.padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Clear music thumbnail cache", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("${formatCompactBytes(cacheBytes)} · Keeps downloaded songs & saved artwork", color = TextSecondary, fontSize = 12.sp)
                }
            }
            HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = palette.outline.copy(alpha = 0.35f))
            ToggleRow("Exclude voice notes & short clips", "Hide clips under 30s and ringtones during scan", MusicPreferences.excludeShortClips) {
                MusicPreferences.updateExcludeShortClips(it)
            }
        }
        }
        Spacer(Modifier.height(20.dp))
    }

    if (showFolderChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showFolderChoiceDialog = false },
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Organize music downloads?", color = TextPrimary) },
            text = {
                Text(
                    "Choose whether to apply album folders only to new downloads, or safely copy, verify, relink and move existing completed songs (playing/active songs are skipped).",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        MusicPreferences.updateOrganizeMusicFolders(true)
                        showFolderChoiceDialog = false
                        isMigratingMusic = true
                        migrationProgressText = "Preparing migration…"
                        settingsScope.launch {
                            val rep = com.example.data.download.DownloadFolderMigrator.migrateMusicDownloads(
                                context = context,
                                organizeIntoFolders = true,
                                onProgress = { p -> migrationProgressText = "Moving ${p.current}/${p.total}: ${p.label}" }
                            )
                            isMigratingMusic = false
                            Toast.makeText(context, rep.message, Toast.LENGTH_LONG).show()
                        }
                    }) { Text("Move existing", color = AccentContent, fontWeight = FontWeight.SemiBold) }
                    TextButton(onClick = {
                        MusicPreferences.updateOrganizeMusicFolders(true)
                        showFolderChoiceDialog = false
                        Toast.makeText(context, "Enabled for new music downloads", Toast.LENGTH_SHORT).show()
                    }) { Text("New only", color = TextPrimary) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolderChoiceDialog = false }) { Text("Cancel", color = TextSecondary) }
            }
        )
    }

    if (isMigratingMusic) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Moving music downloads", color = TextPrimary) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(color = AccentContent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    Text(migrationProgressText, color = TextSecondary, fontSize = 13.sp)
                }
            },
            confirmButton = {}
        )
    }

    if (showSleepDialog) {
        // Shared SleepTimerDialog from MusicMenuSheet (Issue 41)
        SleepTimerDialog(onDismiss = { showSleepDialog = false })
    }

    if (showYtLoginDialog) {
        YouTubeMusicLoginDialog(
            onSignedIn = { showYtLoginDialog = false },
            onDismiss = { showYtLoginDialog = false }
        )
    }

    if (showStreamDialog) {
        AlertDialog(
            onDismissRequest = { showStreamDialog = false },
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Stream quality", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MusicStreamQuality.entries.forEach { q ->
                        MusicChoiceRow(q.label, MusicPreferences.streamingQuality == q) {
                            MusicPreferences.updateStreamingQuality(q)
                            showStreamDialog = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showStreamDialog = false }) { Text("Close", color = TextSecondary) } }
        )
    }

    if (showDownloadQualityDialog) {
        AlertDialog(
            onDismissRequest = { showDownloadQualityDialog = false },
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Download quality", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MusicChoiceRow("Ask every time", !MusicPreferences.downloadQualityRemembered) {
                        MusicPreferences.resetRememberedDownloadQuality()
                        showDownloadQualityDialog = false
                    }
                    MusicAudioQuality.entries.forEach { q ->
                        val selected = MusicPreferences.downloadQualityRemembered && MusicPreferences.downloadQuality == q
                        MusicChoiceRow(q.label, selected) {
                            MusicPreferences.updateDownloadQuality(q, rememberChoice = true)
                            showDownloadQualityDialog = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDownloadQualityDialog = false }) { Text("Close", color = TextSecondary) } }
        )
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Clear music thumbnail cache?", color = TextPrimary) },
            text = { Text("Removes temporary cover images and palette cache only. Songs, offline artwork, playlists, history and Karaoke recordings stay untouched.", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    val freed = MusicCacheManager.clearMusicThumbnailCache(context)
                    cacheBytes = MusicCacheManager.transientCacheBytes(context)
                    Toast.makeText(context, "Cleared ${formatCompactBytes(freed)}", Toast.LENGTH_SHORT).show()
                    showClearCacheConfirm = false
                }) { Text("Clear", color = AccentContent) }
            },
            dismissButton = { TextButton(onClick = { showClearCacheConfirm = false }) { Text("Cancel", color = TextSecondary) } }
        )
    }

    if (showAddProvider) {
        AlertDialog(
            onDismissRequest = { showAddProvider = false },
            containerColor = palette.surface,
            shape = RoundedCornerShape(if (Appearance.isLegacy) 6.dp else 16.dp),
            title = { Text("Add compatible provider", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newProvName, onValueChange = { newProvName = it }, placeholder = { Text("Provider name", color = TextSecondary) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newProvUrl, onValueChange = { newProvUrl = it }, placeholder = { Text("https://example.com", color = TextSecondary) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newProvName.isNotBlank() && newProvUrl.startsWith("http")) {
                        MusicPreferences.addCustomProvider(newProvName, newProvUrl)
                        showAddProvider = false
                    } else {
                        Toast.makeText(context, "Enter a name and valid http/https URL", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Add", color = AccentContent) }
            },
            dismissButton = { TextButton(onClick = { showAddProvider = false }) { Text("Cancel", color = TextSecondary) } }
        )
    }
}
}

@Composable
private fun MusicCategoryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = AccentContent, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TextSecondary, fontSize = 12.sp)
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun MusicSettingsCard(shape: RoundedCornerShape, content: @Composable ColumnScope.() -> Unit) {
    val palette = Appearance.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.outline.copy(alpha = 0.65f), shape),
        content = content
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp
    )
}

@Composable
private fun BrandedSourceToggleRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = title,
            modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Appearance.onAccent, checkedTrackColor = AccentContent)
        )
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Appearance.onAccent, checkedTrackColor = AccentContent)
        )
    }
}
