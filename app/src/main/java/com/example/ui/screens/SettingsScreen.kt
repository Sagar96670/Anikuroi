package com.example.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.BuildConfig
import com.example.R
import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.model.UserProfile
import com.example.ui.components.LiquidGlassButton
import com.example.ui.components.liquidGlass
import com.example.ui.theme.*
import com.example.ui.viewmodel.MovieViewModel
import com.example.util.CineVaultShare

/**
 * Settings is split into a short landing page (account card + five category
 * cards) and five independently scrollable sub-pages that are hosted by this
 * same composable. System back returns to the landing page.
 *
 * Only existing preferences are re-grouped here; no setting is added, removed
 * or duplicated.
 */
private const val SettingsPageLibrary = "library"
private const val SettingsPageDownloads = "downloads"
private const val SettingsPageProviders = "providers"
private const val SettingsPageCommunity = "community"
private const val SettingsPageAbout = "about"
private const val SettingsPagePersonalization = "personalization"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MovieViewModel,
    onBack: () -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onNavigateToWatchlist: () -> Unit = {},
    onNavigateToManageCategories: () -> Unit = {},
    onNavigateToCustomizeHome: () -> Unit = {},
    onNavigateToNotifications: () -> Unit = {},
    onNavigateToMusicSettings: () -> Unit = {}
) {
    var showLoginForm by remember { mutableStateOf(false) }
    // null => settings landing page, otherwise one of the SettingsPage* keys.
    var currentPage by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val history by viewModel.historyList.collectAsState()
    val favorites by viewModel.favoritesList.collectAsState()

    val groupedHistory = remember(history) {
        history.groupBy { it.subjectId }.map { it.value.first() }
    }

    // Hoisted outside the page switch so the landing page keeps its position
    // when the user comes back from a category sub-page.
    val mainScrollState = rememberScrollState()

    // Dialog state hoisted here so every sub-page can open the same dialogs.
    var showEditNicknameDialog by remember { mutableStateOf(false) }
    var editNickname by remember { mutableStateOf(viewModel.currentUserProfile?.nickname ?: "") }
    var showProviderDialog by remember { mutableStateOf(false) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var showSettingsTelegramDialog by remember { mutableStateOf(false) }
    var showW2GScreen by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel.isLoggedIn, viewModel.isAniFam) {
        if (viewModel.isLoggedIn) {
            viewModel.checkUserSession()
            showLoginForm = false
            if (viewModel.isAniFam) {
                viewModel.syncAniFamHistory()
            }
        }
    }

    // Category page back handling is registered first so the login form keeps
    // precedence: BackHandler callbacks are invoked newest-first.
    BackHandler(enabled = currentPage != null) {
        currentPage = null
    }
    BackHandler(enabled = showLoginForm) {
        showLoginForm = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .cineVaultScreenBackground()
            .padding(horizontal = 16.dp, vertical = 20.dp)
    ) {
        if (viewModel.isLoggedIn || !showLoginForm) {
            val user = viewModel.currentUserProfile

            val photoPickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
            ) { uri: android.net.Uri? ->
                if (uri != null) {
                    try {
                        val inputStream = context.contentResolver.openInputStream(uri)
                        val bytes = inputStream?.readBytes()
                        if (bytes != null) {
                            viewModel.uploadAvatarAndModifyProfile(
                                nickname = user?.nickname ?: "",
                                imageBytes = bytes,
                                onSuccess = {
                                    Toast.makeText(context, "Avatar updated", Toast.LENGTH_SHORT).show()
                                },
                                onError = { err ->
                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    } catch (e: Exception) {
                        Toast.makeText(context, "Failed to load image: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val page = currentPage
            if (page == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(mainScrollState),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Top
                ) {
                    // Proper Settings title with back navigation.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("settings_back"),
                        ) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("Settings", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    }

                    SettingsSectionLabel("Account")
                    Spacer(Modifier.height(6.dp))
                    SettingsAccountCard(
                        user = user,
                        isLoggedIn = viewModel.isLoggedIn,
                        isAniFam = viewModel.isAniFam,
                        context = context,
                        onAvatarClick = {
                            if (viewModel.isLoggedIn) {
                                photoPickerLauncher.launch("image/*")
                            } else if (viewModel.isCastle) {
                                Toast.makeText(context, "CASTLE keeps favourites on this device", Toast.LENGTH_SHORT).show()
                            } else {
                                showLoginForm = true
                            }
                        },
                        onLoginClick = {
                            if (viewModel.isCastle) {
                                Toast.makeText(context, "CASTLE keeps favourites on this device", Toast.LENGTH_SHORT).show()
                            } else {
                                showLoginForm = true
                            }
                        },
                        onEditProfileClick = {
                            editNickname = user?.nickname ?: ""
                            showEditNicknameDialog = true
                        }
                    )
                    if (viewModel.isLoggedIn) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, Appearance.palette.outline, RoundedCornerShape(12.dp))
                                .clickable {
                                    viewModel.logoutUser {
                                        Toast.makeText(context, "Logged out successfully", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                                .testTag("logout_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Filled.ExitToApp, contentDescription = null, tint = AccentContent, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("Sign out", color = AccentContent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    SettingsSectionLabel("Content & preferences")
                    Spacer(Modifier.height(6.dp))
                    SettingsGroupCard {
                        SettingsCategoryRow(
                            icon = Icons.Filled.History,
                            title = "Media Library",
                            description = "History & watchlist",
                            testTag = "settings_media_library",
                            onClick = { currentPage = SettingsPageLibrary }
                        )
                        SettingsRowDivider()
                        SettingsCategoryRow(
                            icon = Icons.Filled.Download,
                            title = "Downloads",
                            description = "Download preferences",
                            testTag = "settings_downloads",
                            onClick = { currentPage = SettingsPageDownloads }
                        )
                        SettingsRowDivider()
                        SettingsCategoryRow(
                            icon = Icons.Filled.Tune,
                            title = "Content & Providers",
                            description = "Providers, region, tabs & Customize Home",
                            testTag = "settings_providers",
                            onClick = { currentPage = SettingsPageProviders }
                        )
                        SettingsRowDivider()
                        SettingsCategoryRow(
                            icon = Icons.Filled.Notifications,
                            title = "Notifications",
                            description = "Announcements, MovieBox, downloads & playback",
                            testTag = "settings_notifications",
                            onClick = onNavigateToNotifications
                        )
                    }

                    Spacer(Modifier.height(20.dp))
                    SettingsSectionLabel("Appearance")
                    Spacer(Modifier.height(6.dp))
                    SettingsGroupCard {
                        SettingsCategoryRow(
                            icon = Icons.Filled.Palette,
                            title = "Personalization",
                            description = "Theme, accent colour & layout",
                            testTag = "settings_personalization",
                            onClick = { currentPage = SettingsPagePersonalization }
                        )
                        SettingsRowDivider()
                        // Current interface style and accent colour preview.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { currentPage = SettingsPagePersonalization }
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                                .testTag("settings_appearance_preview"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Current look", color = TextSecondary, fontSize = 11.sp)
                                Spacer(Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        Appearance.style.label,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(Appearance.accent)
                                            .border(1.dp, Appearance.palette.outline, CircleShape)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        Appearance.hexString(Appearance.accent),
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            Icon(
                                Icons.Filled.ChevronRight,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    SettingsSectionLabel("More")
                    Spacer(Modifier.height(6.dp))
                    SettingsGroupCard {
                        SettingsCategoryRow(
                            icon = Icons.Filled.Groups,
                            title = "Community",
                            description = "Watch parties & Telegram",
                            testTag = "settings_community",
                            onClick = { currentPage = SettingsPageCommunity }
                        )
                        SettingsRowDivider()
                        SettingsCategoryRow(
                            icon = Icons.Filled.Share,
                            title = "Share CineVault",
                            description = "Share the app with friends",
                            testTag = "settings_share_app",
                            onClick = { CineVaultShare.shareCineVault(context) }
                        )
                        SettingsRowDivider()
                        SettingsCategoryRow(
                            icon = Icons.Filled.Info,
                            title = "About & Updates",
                            description = "Version & updates",
                            testTag = "settings_about",
                            onClick = { currentPage = SettingsPageAbout }
                        )
                    }

                    Spacer(Modifier.navigationBarsPadding().height(98.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Top
                ) {
                    SettingsSubPageHeader(
                        title = settingsPageTitle(page),
                        subtitle = settingsPageSubtitle(page),
                        onBack = { currentPage = null }
                    )

                    when (page) {
                        SettingsPageLibrary -> SettingsLibraryPage(
                            groupedHistory = groupedHistory,
                            favorites = favorites,
                            onNavigateToHistory = onNavigateToHistory,
                            onNavigateToWatchlist = onNavigateToWatchlist
                        )

                        SettingsPageDownloads -> SettingsDownloadsPage()

                        SettingsPageProviders -> SettingsProvidersPage(
                            viewModel = viewModel,
                            onProviderClick = { showProviderDialog = true },
                            onLocationClick = { showLocationDialog = true },
                            onNavigateToManageCategories = onNavigateToManageCategories,
                            onNavigateToCustomizeHome = onNavigateToCustomizeHome
                        )

                        SettingsPagePersonalization -> SettingsPersonalizationPage()

                        SettingsPageCommunity -> SettingsCommunityPage(
                            viewModel = viewModel,
                            onWatchTogetherClick = {
                                viewModel.loadPublicW2GRooms()
                                showW2GScreen = true
                            },
                            onTelegramClick = { showSettingsTelegramDialog = true }
                        )

                        SettingsPageAbout -> SettingsAboutPage(
                            viewModel = viewModel,
                            context = context
                        )
                    }

                    Spacer(modifier = Modifier.navigationBarsPadding().height(98.dp))
                }
            }
        } else {
            AuthSheet(viewModel = viewModel, onDismiss = { showLoginForm = false })
        }
    }

    if (showEditNicknameDialog && viewModel.isLoggedIn) {
        SettingsEditNicknameDialog(
            viewModel = viewModel,
            user = viewModel.currentUserProfile,
            nickname = editNickname,
            onNicknameChange = { editNickname = it },
            onDismiss = { showEditNicknameDialog = false }
        )
    }

    if (showProviderDialog) {
        SettingsProviderPickerDialog(
            viewModel = viewModel,
            onDismiss = { showProviderDialog = false }
        )
    }

    if (showLocationDialog) {
        SettingsLocationPickerDialog(
            viewModel = viewModel,
            onDismiss = { showLocationDialog = false }
        )
    }

    if (showSettingsTelegramDialog) {
        TelegramJoinDialog(
            onDismiss = { showSettingsTelegramDialog = false },
            telegramUrl = "https://t.me/AnimeVerse_Hindi_HD"
        )
    }

    if (showW2GScreen) {
        WatchTogetherHubDialog(
            viewModel = viewModel,
            onDismiss = { showW2GScreen = false }
        )
    }
}

private fun settingsPageTitle(page: String): String = when (page) {
    SettingsPageLibrary -> "Media Library"
    SettingsPageDownloads -> "Downloads"
    SettingsPageProviders -> "Content & Providers"
    SettingsPagePersonalization -> "Personalization"
    SettingsPageCommunity -> "Community"
    SettingsPageAbout -> "About & Updates"
    else -> "Settings"
}

private fun settingsPageSubtitle(page: String): String = when (page) {
    SettingsPageLibrary -> "History & watchlist"
    SettingsPageDownloads -> "Download preferences"
    SettingsPageProviders -> "Providers, region & tabs"
    SettingsPagePersonalization -> "Interface, colours & layout"
    SettingsPageCommunity -> "Watch parties & Telegram"
    SettingsPageAbout -> "Version & updates"
    else -> ""
}

private fun regionDisplayName(iso: String): String = when (iso) {
    "us" -> "United States"
    "fr" -> "France"
    "be" -> "Belgium"
    "it" -> "Italy"
    "br" -> "Brazil"
    "ru" -> "Russia"
    else -> "India"
}

/** Dynamic app version: BuildConfig first, package manager as a graceful fallback. */
private fun resolveAppVersionName(context: Context): String {
    val configured = BuildConfig.VERSION_NAME
    if (configured.isNotBlank()) return configured
    return try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName?.takeIf { it.isNotBlank() } ?: "unknown"
    } catch (e: Exception) {
        "unknown"
    }
}

// ---------------------------------------------------------------------------
// Landing page building blocks
// ---------------------------------------------------------------------------

@Composable
private fun SettingsGroupCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Appearance.palette.surface)
            .border(1.dp, Appearance.palette.outline.copy(alpha = 0.65f), shape),
        content = content
    )
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp
    )
}

@Composable
private fun SettingsRowDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(1.dp)
            .background(Appearance.palette.outline.copy(alpha = 0.50f))
    )
}

@Composable
private fun SettingsAccountCard(
    user: UserProfile?,
    isLoggedIn: Boolean,
    isAniFam: Boolean,
    context: Context,
    onAvatarClick: () -> Unit,
    onLoginClick: () -> Unit,
    onEditProfileClick: () -> Unit
) {
    val accountShape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(accountShape)
            .background(Appearance.palette.surface)
            .border(1.dp, Appearance.palette.outline.copy(alpha = 0.65f), accountShape)
            .clickable {
                if (isLoggedIn) {
                    onEditProfileClick()
                } else {
                    onLoginClick()
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Avatar Circle
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Appearance.palette.surfaceElevated)
                    .clickable { onAvatarClick() },
                contentAlignment = Alignment.Center
            ) {
                val localAvatar = remember(user?.avatar, isAniFam) {
                    if (isAniFam) {
                        val file = java.io.File(context.filesDir, "anifam_avatar.jpg")
                        if (file.exists() && file.length() > 0) file else user?.avatar
                    } else {
                        val file = java.io.File(context.filesDir, "moviebox_avatar.jpg")
                        val legacy = java.io.File(context.filesDir, "avatar.jpg")
                        if (file.exists() && file.length() > 0) file
                        else if (legacy.exists() && legacy.length() > 0) legacy
                        else user?.avatar
                    }
                }
                if (isLoggedIn && (!user?.avatar.isNullOrEmpty() || (localAvatar is java.io.File && localAvatar.exists()))) {
                    AsyncImage(
                        model = localAvatar,
                        contentDescription = "Avatar",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Image(
                        painter = painterResource(id = R.drawable.ic_default_avatar),
                        contentDescription = "Default Avatar",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            // Nickname and status
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isLoggedIn && !user?.nickname.isNullOrEmpty()) user!!.nickname else "Log in to your account",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                if (isLoggedIn) {
                    Text(
                        text = "ID: ${if (!user?.userId.isNullOrEmpty()) user!!.userId else "00000000"}",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                } else {
                    Text(
                        text = "Sync history, favorites & settings",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                }
            }

            if (!isLoggedIn) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CinematicRed)
                        .clickable { onLoginClick() }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text("Log in", color = OnAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = "Edit Profile",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsCategoryRow(
    icon: ImageVector,
    title: String,
    description: String,
    testTag: String = "",
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .clickable(onClick = onClick)
            .defaultMinSize(minHeight = 54.dp)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Appearance.palette.surfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Appearance.accentContent,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = description,
                fontSize = 12.sp,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = TextSecondary.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SettingsSubPageHeader(
    title: String,
    subtitle: String,
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Appearance.palette.surface)
                .border(1.dp, Appearance.palette.outline, CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.ArrowBack,
                contentDescription = "Back",
                tint = TextPrimary,
                modifier = Modifier.size(19.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column {
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Sub-pages
// ---------------------------------------------------------------------------

@Composable
private fun SettingsLibraryPage(
    groupedHistory: List<HistoryEntity>,
    favorites: List<FavoriteEntity>,
    onNavigateToHistory: () -> Unit,
    onNavigateToWatchlist: () -> Unit
) {
    SettingsGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Watch History Row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToHistory() }
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = "Watch History",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Watch History",
                                    fontSize = 15.sp,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (groupedHistory.isNotEmpty()) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .background(Appearance.palette.surfaceElevated, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "${groupedHistory.size}",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = TextPrimary
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (groupedHistory.isNotEmpty()) "${groupedHistory.size} recently watched" else "View your watch history and progress",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = "Navigate",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // History Posters Carousel
                if (groupedHistory.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(groupedHistory.take(5)) { item ->
                            Box(
                                modifier = Modifier
                                    .width(96.dp)
                                    .height(54.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Appearance.palette.surfaceElevated)
                                    .clickable { onNavigateToHistory() }
                            ) {
                                AsyncImage(
                                    model = item.poster,
                                    contentDescription = item.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                                                startY = 25f
                                            )
                                        )
                                )
                                Text(
                                    text = item.name,
                                    color = Color.White,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                color = Appearance.palette.outline.copy(alpha = 0.55f),
                thickness = 1.dp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )

            // My Watchlist Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToWatchlist() }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Bookmark,
                        contentDescription = "My Watchlist",
                        tint = CinematicRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "My Watchlist",
                                fontSize = 15.sp,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (favorites.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .background(CinematicRed.copy(alpha = 0.2f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "${favorites.size}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AccentContent
                                    )
                                }
                            }
                        }
                        Text(
                            text = if (favorites.isNotEmpty()) "${favorites.size} saved" else "View your saved movies & series",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Navigate",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsDownloadsPage() {
    // DownloadSettingsSection is shared with the download manager and renders
    // every existing download preference (folder, parallel jobs, Wi-Fi only, ...).
    DownloadSettingsSection()
}

@Composable
private fun SettingsProvidersPage(
    viewModel: MovieViewModel,
    onProviderClick: () -> Unit,
    onLocationClick: () -> Unit,
    onNavigateToManageCategories: () -> Unit,
    onNavigateToCustomizeHome: () -> Unit
) {
    SettingsGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Manage Providers Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onProviderClick() }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(
                            id = when {
                                viewModel.isAniFam -> R.drawable.ic_provider_anifam
                                viewModel.isCastle -> R.drawable.ic_provider_castle
                                else -> R.drawable.ic_provider_moviebox
                            }
                        ),
                        contentDescription = "Active Provider",
                        modifier = Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Manage Providers",
                            fontSize = 15.sp,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                viewModel.isAniFam -> "AniFam"
                                viewModel.isCastle -> "CASTLE"
                                else -> "MovieBox"
                            },
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Navigate",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Location selection exists for MovieBox only.
            if (!viewModel.isAniFam && !viewModel.isCastle) {
                HorizontalDivider(
                    color = Appearance.palette.outline.copy(alpha = 0.55f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )

                // Location Selection Row (MovieBox only)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onLocationClick() }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.LocationOn,
                            contentDescription = "Location",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Location",
                                fontSize = 15.sp,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = regionDisplayName(viewModel.customCountryIso),
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = "Navigate",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            HorizontalDivider(
                color = Appearance.palette.outline.copy(alpha = 0.55f),
                thickness = 1.dp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )

            // Manage Categories Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToManageCategories() }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.List,
                        contentDescription = "Manage Categories",
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Manage Categories",
                            fontSize = 15.sp,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Add or remove Home Feed tabs",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Navigate",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            HorizontalDivider(
                color = Appearance.palette.outline.copy(alpha = 0.55f),
                thickness = 1.dp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )

            // Customize Home Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToCustomizeHome() }
                    .padding(14.dp)
                    .testTag("settings_customize_home"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.DashboardCustomize,
                        contentDescription = "Customize Home",
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Customize Home",
                            fontSize = 15.sp,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Reorder or hide sections per provider",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Navigate",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsCommunityPage(
    viewModel: MovieViewModel,
    onWatchTogetherClick: () -> Unit,
    onTelegramClick: () -> Unit
) {
    SettingsGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Watch Together (W2G) is an AniFam-only feature.
            if (viewModel.isAniFam) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onWatchTogetherClick() }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Groups,
                            contentDescription = "Watch Together",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Watch Together (W2G)",
                                fontSize = 15.sp,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Browse live rooms & join party",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = "Navigate",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                HorizontalDivider(
                    color = Appearance.palette.outline.copy(alpha = 0.55f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }

            // Join Telegram Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onTelegramClick() }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "Telegram",
                        tint = Color(0xFF0EA2DE),
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(-25f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Join Telegram Channel",
                            fontSize = 15.sp,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Get early access, requests & updates",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Navigate",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsAboutPage(
    viewModel: MovieViewModel,
    context: Context
) {
    val versionName = remember(context) { resolveAppVersionName(context) }
    val versionCode = remember { BuildConfig.VERSION_CODE }

    // App identity row (logo + dynamically resolved version info).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_popup_logo),
            contentDescription = "CineVault",
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(14.dp))
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(
                text = "CineVault",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            Text(
                text = "Version v$versionName" + if (versionCode > 0) " (build $versionCode)" else "",
                fontSize = 12.sp,
                color = TextSecondary
            )
            Text(
                text = "MovieBox, AniFam & CASTLE streaming",
                fontSize = 12.sp,
                color = TextSecondary
            )
            Text(
                text = "Glass shaders: AndroidLiquidGlass, liquid-glass (Apache 2.0) & PrismalAGSL (MIT)",
                fontSize = 10.sp,
                color = TextSecondary.copy(alpha = 0.8f)
            )
        }
    }

    SettingsGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Check for Updates Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !viewModel.isCheckingUpdate) {
                        viewModel.checkForUpdates(isManualCheck = true) { hasUpdate, message ->
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = "Check for Updates",
                        tint = CinematicRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Check for Updates",
                            fontSize = 15.sp,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (viewModel.isCheckingUpdate) "Checking latest version..." else "Current: v$versionName",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }
                }
                if (viewModel.isCheckingUpdate) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = AccentContent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = "Check",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Dialogs (state lives in SettingsScreen)
// ---------------------------------------------------------------------------

@Composable
private fun SettingsEditNicknameDialog(
    viewModel: MovieViewModel,
    user: UserProfile?,
    nickname: String,
    onNicknameChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Nickname", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = nickname,
                onValueChange = onNicknameChange,
                label = { Text("Nickname") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = CinematicRed,
                    unfocusedBorderColor = Color.Gray.copy(alpha = 0.3f)
                )
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.updateProfile(
                        nickname = nickname,
                        avatar = user?.avatar ?: "",
                        onSuccess = {
                            Toast.makeText(context, "Nickname updated", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        },
                        onError = { err ->
                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                        }
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        },
        containerColor = Appearance.palette.surface,
        shape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 18.dp)
    )
}

@Composable
private fun SettingsProviderPickerDialog(
    viewModel: MovieViewModel,
    onDismiss: () -> Unit
) {
    val dialogShape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 18.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = dialogShape,
        containerColor = Appearance.palette.surface,
        title = { Text("Select Provider", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val providers = listOf(
                    Triple(com.example.data.preferences.PreferencesManager.PROVIDER_MOVIEBOX, "MovieBox", R.drawable.ic_provider_moviebox),
                    Triple(com.example.data.preferences.PreferencesManager.PROVIDER_ANIFAM, "AniFam", R.drawable.ic_provider_anifam),
                    Triple(com.example.data.preferences.PreferencesManager.PROVIDER_CASTLE, "CASTLE", R.drawable.ic_provider_castle)
                )
                providers.forEach { prov ->
                    val isSelected = viewModel.activeProvider == prov.first
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(if (Appearance.isLegacy) 8.dp else 12.dp))
                            .background(if (isSelected) Appearance.accentContainer else Appearance.palette.surfaceElevated)
                            .border(
                                width = 0.75.dp,
                                color = if (isSelected) Appearance.accentContent.copy(alpha = 0.55f) else Appearance.palette.outline,
                                shape = RoundedCornerShape(if (Appearance.isLegacy) 8.dp else 12.dp)
                            )
                            .clickable {
                                viewModel.switchProvider(prov.first)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = prov.third),
                                contentDescription = prov.second,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = prov.second,
                                color = if (isSelected) Appearance.accentContent else TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = Appearance.accentContent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun SettingsLocationPickerDialog(
    viewModel: MovieViewModel,
    onDismiss: () -> Unit
) {
    val dialogShape = RoundedCornerShape(if (Appearance.isLegacy) 10.dp else 18.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = dialogShape,
        containerColor = Appearance.palette.surface,
        title = { Text("Select Region", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val regions = listOf(
                    Triple("40401", "in", "India"),
                    Triple("90101", "us", "United States"),
                    Triple("20801", "fr", "France"),
                    Triple("20601", "be", "Belgium"),
                    Triple("22201", "it", "Italy"),
                    Triple("72402", "br", "Brazil"),
                    Triple("25001", "ru", "Russia")
                )
                regions.forEachIndexed { idx, reg ->
                    val isSelected = viewModel.customMcc == reg.first && viewModel.customCountryIso == reg.second
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                viewModel.applyCustomSandbox(reg.first, reg.second)
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            reg.third,
                            color = if (isSelected) Appearance.accentContent else TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = Appearance.accentContent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    if (idx < regions.lastIndex) {
                        HorizontalDivider(color = Appearance.palette.outline.copy(alpha = 0.25f))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = TextSecondary)
            }
        }
    )
}

// ---------------------------------------------------------------------------
// Watch Together hub (unchanged behaviour, opened from the Community page)
// ---------------------------------------------------------------------------

@Composable
fun WatchTogetherHubDialog(
    viewModel: MovieViewModel,
    onDismiss: () -> Unit
) {
    var showJoinCodeDialog by remember { mutableStateOf(false) }
    var showAuthSheet by remember { mutableStateOf(false) }
    var inputCode by remember { mutableStateOf("") }
    var joinError by remember { mutableStateOf<String?>(null) }
    var isJoining by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(viewModel.isLoggedIn) {
        if (viewModel.isLoggedIn) {
            showAuthSheet = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = ObsidianDark
        ) {
            Scaffold(
                containerColor = ObsidianDark,
                topBar = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Watch Together",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Live anime parties",
                                    fontSize = 12.sp,
                                    color = TextSecondary
                                )
                            }
                        }

                        // '+' Button requested by user to enter room code!
                        IconButton(
                            onClick = {
                                if (!viewModel.isLoggedIn) {
                                    showAuthSheet = true
                                    return@IconButton
                                }
                                inputCode = ""
                                joinError = null
                                showJoinCodeDialog = true
                            },
                            modifier = Modifier
                                .background(CinematicRed, CircleShape)
                                .size(40.dp)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "Add Room Code", tint = OnAccent)
                        }
                    }
                }
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    if (viewModel.isLoadingW2GRooms) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CinematicRed)
                        }
                    } else if (viewModel.w2gPublicRooms.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Filled.Groups,
                                contentDescription = null,
                                tint = TextSecondary.copy(alpha = 0.5f),
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "No Public Rooms Streaming",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Tap the + button above to join with a code, or create your own room from the watch page!",
                                fontSize = 13.sp,
                                color = TextSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Text(
                                    text = "PUBLIC LIVE ROOMS (${viewModel.w2gPublicRooms.size})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TextSecondary.copy(alpha = 0.8f),
                                    letterSpacing = 1.sp,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                            items(viewModel.w2gPublicRooms, key = { it.public_id }) { room ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (!viewModel.isLoggedIn) {
                                                showAuthSheet = true
                                                return@clickable
                                            }
                                            viewModel.joinW2GRoomByCode(
                                                code = room.public_id,
                                                onSuccess = { onDismiss() },
                                                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                                            )
                                        },
                                    colors = CardDefaults.cardColors(containerColor = ObsidianCard),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val posterUrl = room.anime?.fullPosterUrl ?: ""
                                        AsyncImage(
                                            model = posterUrl,
                                            contentDescription = room.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(width = 60.dp, height = 85.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                        )

                                        Spacer(modifier = Modifier.width(14.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = room.anime?.displayName ?: room.name ?: "Anime Room",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )

                                            Spacer(modifier = Modifier.height(4.dp))

                                            Text(
                                                text = "Episode ${room.episode?.episodeNumber ?: 1} • Host: ${room.host?.name ?: "Host"}",
                                                fontSize = 12.sp,
                                                color = TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )

                                            Spacer(modifier = Modifier.height(8.dp))

                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Surface(
                                                    color = CinematicRed.copy(alpha = 0.2f),
                                                    shape = RoundedCornerShape(4.dp)
                                                ) {
                                                    Text(
                                                        text = "LIVE",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = AccentContent,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }

                                                Surface(
                                                    color = Color.White.copy(alpha = 0.1f),
                                                    shape = RoundedCornerShape(4.dp)
                                                ) {
                                                    Text(
                                                        text = (room.track ?: "SUB").uppercase(),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = TextPrimary,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }

                                                Text(
                                                    text = "${room.members ?: 1} watching",
                                                    fontSize = 11.sp,
                                                    color = TextSecondary
                                                )
                                            }
                                        }

                                        Icon(
                                            Icons.Filled.ChevronRight,
                                            contentDescription = "Join",
                                            tint = TextSecondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showJoinCodeDialog) {
                        AlertDialog(
                            onDismissRequest = { showJoinCodeDialog = false },
                            containerColor = ObsidianCard,
                            title = {
                                Text(
                                    text = "Join Watch Party",
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp
                                )
                            },
                            text = {
                                Column {
                                    Text(
                                        text = "Enter your friend's 12-character room code:",
                                        color = TextSecondary,
                                        fontSize = 13.sp
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    OutlinedTextField(
                                        value = inputCode,
                                        onValueChange = { inputCode = it },
                                        placeholder = { Text("e.g. xnqlrpw9x1aa", color = TextSecondary.copy(alpha = 0.5f)) },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = CinematicRed,
                                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (joinError != null) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(text = joinError!!, color = Color(0xFFEF4444), fontSize = 12.sp)
                                    }
                                }
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        val code = inputCode.trim()
                                        if (code.isEmpty()) {
                                            joinError = "Please enter room code"
                                            return@Button
                                        }
                                        isJoining = true
                                        viewModel.joinW2GRoomByCode(
                                            code = code,
                                            onSuccess = {
                                                isJoining = false
                                                showJoinCodeDialog = false
                                                onDismiss()
                                            },
                                            onError = { err ->
                                                isJoining = false
                                                joinError = err
                                            }
                                        )
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                                    enabled = !isJoining
                                ) {
                                    if (isJoining) {
                                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(16.dp))
                                    } else {
                                        Text("Join", fontWeight = FontWeight.Bold)
                                    }
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showJoinCodeDialog = false }) {
                                    Text("Cancel", color = TextSecondary)
                                }
                            }
                        )
                    }

                    if (showAuthSheet) {
                        Dialog(
                            onDismissRequest = { showAuthSheet = false },
                            properties = DialogProperties(usePlatformDefaultWidth = false)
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
                }
            }
        }
    }
}
