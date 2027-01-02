package com.example

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.example.data.network.LocalMovieBoxServer
import com.example.ui.components.CineVaultStartupIntro
import com.example.ui.screens.MovieBoxApp
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.MovieViewModel

class MainActivity : AppCompatActivity() {
    private val viewModel: MovieViewModel by viewModels()
    private var localServer: LocalMovieBoxServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.example.ui.theme.Appearance.load(applicationContext)
        com.example.music.EntertainmentModeStore.initialize(applicationContext)
        com.example.music.MusicPreferences.initialize(applicationContext)
        com.example.music.MusicHiddenTracksStore.initialize(applicationContext)
        com.example.music.MusicPlayerController.restoreLastSession(applicationContext)
        com.example.music.MusicDownloadEngine.recoverPending(applicationContext)
        handleMusicDownloadAction(intent)
        com.example.data.preferences.HomeLayoutPreferences.initialize(applicationContext)
        com.example.notifications.CineVaultNotifications.initialize(applicationContext)
        com.example.seasonal.SeasonalFeatureController.initialize(applicationContext)
        com.example.ads.UnityMovieAds.initialize(applicationContext)
        
        try {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        // Start local MovieBox proxy server automatically inside the phone when opened
        localServer = LocalMovieBoxServer.getInstance(applicationContext, 3000)
        localServer?.start()

        val imageDispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 48
        }

        // Dedicated high-speed OkHttpClient for image/poster loading with parallel connection pool
        val imageOkHttpClient = okhttp3.OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", com.example.data.network.MusicHttpClient.USER_AGENT)
                    .build()
                chain.proceed(req)
            }
            .connectionPool(okhttp3.ConnectionPool(64, 15, java.util.concurrent.TimeUnit.MINUTES))
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        // Configure high-performance Coil ImageLoader with instant Memory & Disk cache and SVG support
        val imageLoader = coil.ImageLoader.Builder(applicationContext)
            .components {
                add(coil.decode.SvgDecoder.Factory())
            }
            .okHttpClient(imageOkHttpClient)
            .memoryCache {
                coil.memory.MemoryCache.Builder(applicationContext)
                    .maxSizePercent(0.35) // 35% app memory dedicated to instant poster display
                    .strongReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                coil.disk.DiskCache.Builder()
                    .directory(applicationContext.cacheDir.resolve("image_cache"))
                    .maxSizeBytes(250L * 1024 * 1024) // 250MB persistent fast disk cache
                    .build()
            }
            .respectCacheHeaders(false) // Cache posters aggressively regardless of remote headers
            .crossfade(false) // Instant 0ms transition for zero display lag
            .allowHardware(true) // Direct GPU rendering for fastest draw speed
            .allowRgb565(true) // Reduce memory footprint by 50% for 2x faster bitmap decode
            .build()
        coil.Coil.setImageLoader(imageLoader)

        // Warm transient music thumbnail cache directory so Clear Cache reports accurately.
        com.example.music.MusicCacheManager.musicThumbDir(applicationContext).mkdirs()
        enableEdgeToEdge()
        setContent {
            val notifRequestCount by com.example.music.MusicPlayerController.notificationPermissionRequests.collectAsState()
            val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
            ) { /* User decision respected without repeat prompts. */ }
            androidx.compose.runtime.LaunchedEffect(notifRequestCount) {
                if (notifRequestCount > 0 &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                    !com.example.music.MusicPreferences.notificationPrompted &&
                    !com.example.notifications.CineVaultNotifications.hasPostPermission(applicationContext)
                ) {
                    com.example.music.MusicPreferences.markNotificationPrompted()
                    runCatching { notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                }
            }
            MyApplicationTheme {
                // Startup intro overlays the app root, which is composed immediately
                // behind it. The app is genuinely initialising during the animation,
                // and the overlay leaves as soon as the first dashboard load settles
                // (or at the intro/animation limit), so there is no second splash
                // and no extra black-screen wait.
                CineVaultStartupIntro(
                    appReady = !viewModel.isStartupPending,
                ) {
                    MovieBoxApp(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMusicDownloadAction(intent)
    }

    private fun handleMusicDownloadAction(intent: android.content.Intent?) {
        when (intent?.action) {
            com.example.notifications.CineVaultNotifications.ACTION_MUSIC_DL_PAUSE_ALL ->
                com.example.music.MusicDownloadEngine.pauseAll(applicationContext)
            com.example.notifications.CineVaultNotifications.ACTION_MUSIC_DL_RESUME_ALL ->
                com.example.music.MusicDownloadEngine.resumeAll(applicationContext)
            com.example.notifications.CineVaultNotifications.ACTION_MUSIC_DL_RETRY_FAILED ->
                com.example.music.MusicDownloadEngine.retryAllFailed(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        com.example.seasonal.SeasonalFeatureController.refreshDate()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!com.example.cast.CastForegroundService.isCasting) {
            localServer?.stop()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (viewModel.playInfo != null) {
            val pipBuilder = android.app.PictureInPictureParams.Builder()
            val aspectRatio = android.util.Rational(16, 9)
            pipBuilder.setAspectRatio(aspectRatio)
            enterPictureInPictureMode(pipBuilder.build())
        }
    }
}
