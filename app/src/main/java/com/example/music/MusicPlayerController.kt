package com.example.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.data.local.MovieDatabase
import com.example.data.local.MusicHistoryEntity
import com.example.data.local.RadioHistoryEntity
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicLyrics
import com.example.data.model.MusicQueueItem
import com.example.data.model.MusicSource
import com.example.data.model.MusicStreamQuality
import com.example.data.model.MusicTrack
import com.example.data.model.RadioStation
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.LrcLibClient
import com.example.data.network.MusicHttpClient
import com.example.data.network.RadioBrowserClient
import com.example.data.network.YouTubeMusicClient
import com.example.ui.music.MusicArtworkUrls
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Single authoritative playback controller for CineMusic, Podcasts and Internet Radio.
 *
 * Key architecture (CineVault 6.0):
 * - Dual peer ExoPlayer decks (`activeDeck` / `standbyDeck`) sharing [MusicHttpClient.client]
 *   via [OkHttpRangeDataSource] (matching googlevideo client headers + bounded Range chunks).
 * - True equal-power (`sin`/`cos`) headroom-trimmed audible crossfade across decks (Issue 05).
 * - Single [StableSessionPlayer] facade exposed to Media3 [MusicPlaybackService] + real
 *   [MediaController] binding so notifications stay persistent through track changes,
 *   crossfades, retries, and background playback on Android 16 (Issue 17).
 * - Per-deck in-pipeline [MusicEqualizerProcessor] (6 independent SVF bands),
 *   [MusicSpatialProcessor], and [VocalRemoverProcessor] driven identically on both decks (Issue 30).
 * - Per-provider bounded retries (1+2 JioSaavn, then 1+2 YouTube Music) with shared preload
 *   attempt budget and separate canonical recording / playback provider tracking (Issue 08).
 * - Early post-stabilization next-track preloading (ready well before halfway) with URL expiry check and full invalidation (Issue 28).
 * - Session-scoped offline ∞ continuation toggle (Issue 19) and Hidden Songs filtering (Issue 39).
 * - Monotonic Sleep Timer with 30 s fade-out and 4th-pill cycling support (Issue 27).
 */
/**
 * Issue 28: Pure decision helper for early next-track preloading.
 * Starts shortly after current playback stabilizes (targeting readiness well before halfway)
 * without storming providers during rapid skips or buffering.
 */
object PreloadPolicy {
    const val MIN_STABLE_PLAY_MS = 1_500L
    const val EARLY_POSITION_MS = 3_000L

    fun earlyTriggerPositionMs(durationMs: Long): Long = when {
        durationMs <= 0L -> EARLY_POSITION_MS
        durationMs <= 12_000L -> (durationMs / 6L).coerceAtLeast(1_000L)
        else -> minOf(EARLY_POSITION_MS, (durationMs * 10L) / 100L).coerceAtLeast(1_500L)
    }

    fun shouldTrigger(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        stablePlayMs: Long
    ): Boolean {
        if (!isPlaying || isBuffering) return false
        if (stablePlayMs < MIN_STABLE_PLAY_MS) return false
        return positionMs >= earlyTriggerPositionMs(durationMs)
    }
}

@OptIn(UnstableApi::class)
object MusicPlayerController {
    private const val TAG = "CineMusicPlayer"
    private const val MAX_CONSECUTIVE_SKIPS = 3
    private const val PREVIOUS_RESTART_MS = 3_000L
    private const val PRELOAD_TTL_MS = 240_000L
    private const val SLEEP_FADE_MS = 30_000L
    private const val MAX_GENERATED_HISTORY = 400
    private const val CROSSFADE_TICK_MS = 33L
    private const val CROSSFADE_PREP_MARGIN_MS = 6_000L

    private val SLEEP_CYCLE_MINUTES = listOf(0, 30, 60, 120, 180)

    private class Deck(
        val id: String,
        val player: ExoPlayer,
        val eqProcessor: MusicEqualizerProcessor,
        val spatialProcessor: MusicSpatialProcessor
    )

    private data class PreloadedStream(
        val resolved: ResolvedMusicStream,
        val createdAtMs: Long,
        val budgetUsed: ResolveAttemptBudget
    )

    private data class CrossfadeState(
        val outgoing: Deck,
        val incoming: Deck,
        val incomingIndex: Int,
        val incomingTrack: MusicTrack,
        val incomingResolved: ResolvedMusicStream?,
        val incomingIsLocal: Boolean,
        val incomingBitrateLabel: String,
        val incomingArt: MusicArtworkCache.Payload?,
        val fadeDurationMs: Long,
        val budget: ResolveAttemptBudget = ResolveAttemptBudget(),
        var startedAtElapsedMs: Long = 0L,
        var handedOff: Boolean = false,
        var active: Boolean = false,
        var readyToStart: Boolean = false
    )

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val queueManager = MusicQueueManager()
    private var appContext: Context? = null

    private var activeDeck: Deck? = null
    private var standbyDeck: Deck? = null
    private var sessionFacade: StableSessionPlayer? = null
    private var activeListener: Player.Listener? = null
    private var standbyListener: Player.Listener? = null

    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private var serviceBindRequested = false

    private var progressJob: Job? = null
    private var resolveJob: Job? = null
    private var autoplayJob: Job? = null
    private var preloadJob: Job? = null
    private var crossfadeJob: Job? = null
    private var crossfadePrepJob: Job? = null
    private var sleepJob: Job? = null
    private var songRadioJob: Job? = null

    private var sessionIdCounter = 0L
    private var playbackRequestGeneration = 0L
    private var pendingResumePositionMs = 0L
    private var pendingResumeTrackKey: String? = null
    private var activeBudget = ResolveAttemptBudget()
    private var activeQualitySteps: List<Int> = emptyList()
    private var activePlaybackBitrate = 0
    private val failedSongKeys = mutableSetOf<String>()
    private var queueRevision = 0L
    private var radioTriedFallback = false
    private var generatedSeedGuard: String? = null
    private var preloadTriggeredForKey: String? = null
    private var playingStableSinceElapsedMs: Long = 0L
    private var preloadStartElapsedMs: Long = 0L
    private var trackStartElapsedMs: Long = 0L
    private var crossfadeState: CrossfadeState? = null
    private var currentPodcastSpeed = 1f
    private var lyricsViewportActive = false
    private var sleepEndElapsedMs: Long? = null
    private var sleepGainMultiplier = 1f
    private var currentPlaybackGain = 1f

    private val recentlyPlayedKeys = ArrayDeque<String>()
    private val generatedHistory = LinkedHashSet<String>()
    private val preloadCache = ConcurrentHashMap<String, PreloadedStream>()

    private val musicAudioAttrs: AudioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    // --- Public StateFlows ---
    private val _currentTrack = MutableStateFlow<MusicTrack?>(null)
    val currentTrack: StateFlow<MusicTrack?> = _currentTrack.asStateFlow()

    private val _queue = MutableStateFlow<List<MusicQueueItem>>(emptyList())
    val queue: StateFlow<List<MusicQueueItem>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _radioContext = MutableStateFlow<List<RadioStation>>(emptyList())
    val radioContext: StateFlow<List<RadioStation>> = _radioContext.asStateFlow()

    fun setRadioContext(stations: List<RadioStation>) {
        if (stations.isNotEmpty()) _radioContext.value = stations
    }

    private val _playingFromLabel = MutableStateFlow("CineMusic")
    val playingFromLabel: StateFlow<String> = _playingFromLabel.asStateFlow()

    private val _activeBitrateLabel = MutableStateFlow("")
    val activeBitrateLabel: StateFlow<String> = _activeBitrateLabel.asStateFlow()

    private val _activeCodecLabel = MutableStateFlow("")
    val activeCodecLabel: StateFlow<String> = _activeCodecLabel.asStateFlow()

    private val _activeBitrateKbps = MutableStateFlow(0)
    val activeBitrateKbps: StateFlow<Int> = _activeBitrateKbps.asStateFlow()

    private val _activePlaybackSource = MutableStateFlow("")
    val activePlaybackSource: StateFlow<String> = _activePlaybackSource.asStateFlow()

    private val _playbackStatusText = MutableStateFlow("")
    val playbackStatusText: StateFlow<String> = _playbackStatusText.asStateFlow()

    private val _isPlayingOfflineFile = MutableStateFlow(false)
    val isPlayingOfflineFile: StateFlow<Boolean> = _isPlayingOfflineFile.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(MusicRepeatMode.OFF)
    val repeatMode: StateFlow<MusicRepeatMode> = _repeatMode.asStateFlow()

    private val _lyrics = MutableStateFlow<MusicLyrics?>(null)
    val lyrics: StateFlow<MusicLyrics?> = _lyrics.asStateFlow()

    private val _isLyricsLoading = MutableStateFlow(false)
    val isLyricsLoading: StateFlow<Boolean> = _isLyricsLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _sleepEndEpochMs = MutableStateFlow<Long?>(null)
    val sleepEndEpochMs: StateFlow<Long?> = _sleepEndEpochMs.asStateFlow()

    private val _sleepRemainingMs = MutableStateFlow<Long?>(null)
    val sleepRemainingMs: StateFlow<Long?> = _sleepRemainingMs.asStateFlow()

    private val _sleepEndOfTrack = MutableStateFlow(false)
    val sleepEndOfTrack: StateFlow<Boolean> = _sleepEndOfTrack.asStateFlow()

    private val _audioSessionId = MutableStateFlow(0)
    val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

    private val _miniPlayerHidden = MutableStateFlow(false)
    val miniPlayerHidden: StateFlow<Boolean> = _miniPlayerHidden.asStateFlow()

    // Issue 19: Session-scoped offline ∞ state (never mutates global online autoplayEnabled)
    private val _isOfflineSession = MutableStateFlow(false)
    val isOfflineSession: StateFlow<Boolean> = _isOfflineSession.asStateFlow()

    private val _offlineAutoQueueEnabled = MutableStateFlow(false)
    private val _effectiveAutoQueueEnabled = MutableStateFlow(true)
    val effectiveAutoQueueEnabled: StateFlow<Boolean> = _effectiveAutoQueueEnabled.asStateFlow()

    // Issue 17: Signal MainActivity once to ask POST_NOTIFICATIONS on first playback/download
    private val _notificationPermissionRequests = MutableStateFlow(0)
    val notificationPermissionRequests: StateFlow<Int> = _notificationPermissionRequests.asStateFlow()

    private val _playbackDiagnosticTrace = MutableStateFlow("")
    val playbackDiagnosticTrace: StateFlow<String> = _playbackDiagnosticTrace.asStateFlow()

    fun setMiniPlayerHidden(hidden: Boolean) {
        _miniPlayerHidden.value = hidden
    }

    fun setLyricsViewportActive(active: Boolean) {
        lyricsViewportActive = active
    }

    fun requestNotificationPermissionPrompt() {
        _notificationPermissionRequests.value = _notificationPermissionRequests.value + 1
    }

    private fun syncEffectiveAutoQueue() {
        _effectiveAutoQueueEnabled.value =
            if (_isOfflineSession.value) _offlineAutoQueueEnabled.value
            else MusicPreferences.autoplayEnabled
    }

    /** Issue 19: Existing ∞ button toggles the ACTIVE session's preference. */
    fun toggleAutoQueue() {
        if (_isOfflineSession.value) {
            val next = !_offlineAutoQueueEnabled.value
            _offlineAutoQueueEnabled.value = next
            syncEffectiveAutoQueue()
            if (!next) {
                autoplayJob?.cancel()
                autoplayJob = null
                generatedSeedGuard = null
            } else {
                appContext?.let { maybePrefillAutoplay(it) }
            }
        } else {
            MusicPreferences.updateAutoplayEnabled(!MusicPreferences.autoplayEnabled)
            syncEffectiveAutoQueue()
        }
    }

    /** Backward-compatible entry point returning the active ExoPlayer instance. */
    fun getOrCreatePlayer(context: Context): ExoPlayer {
        ensureDecks(context)
        return activeDeck!!.player
    }

    /** Stable facade exposed to [MusicPlaybackService] so MediaSession identity never changes. */
    fun getOrCreateSessionPlayer(context: Context): Player {
        ensureDecks(context)
        return sessionFacade!!
    }

    fun onServiceDestroyed() {
        serviceBindRequested = false
        runCatching { mediaControllerFuture?.let { MediaController.releaseFuture(it) } }
        mediaControllerFuture = null
    }

    private fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun ensureServiceStartedAndBound(context: Context) {
        if (serviceBindRequested) return
        val appCtx = context.applicationContext
        serviceBindRequested = true
        runCatching {
            val svcIntent = Intent(appCtx, MusicPlaybackService::class.java)
            appCtx.startService(svcIntent)
            val token = SessionToken(appCtx, ComponentName(appCtx, MusicPlaybackService::class.java))
            val future = MediaController.Builder(appCtx, token).buildAsync()
            mediaControllerFuture = future
            future.addListener({
                runCatching { future.get() }.onFailure {
                    Log.w(TAG, "MediaController connect warning: ${it.javaClass.simpleName}")
                }
            }, ContextCompat.getMainExecutor(appCtx))
        }.onFailure {
            serviceBindRequested = false
            Log.w(TAG, "Service start/bind failed: ${it.javaClass.simpleName}")
        }
    }

    private fun buildDeck(context: Context, id: String, handleFocus: Boolean): Deck {
        val eqProc = MusicEqualizerProcessor()
        val spatialProc = MusicSpatialProcessor()
        val vocalProc = VocalRemoverProcessor()
        MusicAudioEffects.registerDeckProcessors(eqProc, spatialProc)

        val okHttpFactory = OkHttpRangeDataSource.Factory(MusicHttpClient.client)
        val dataSourceFactory = DefaultDataSource.Factory(context.applicationContext, okHttpFactory)

        val renderersFactory = object : DefaultRenderersFactory(context.applicationContext) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(ctx)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(vocalProc, spatialProc, eqProc))
                .build()
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000,
                45_000,
                1_200,
                2_500
            )
            .build()

        val player = ExoPlayer.Builder(context.applicationContext, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(dataSourceFactory).setLoadErrorHandlingPolicy(MusicLoadErrorPolicy())
            )
            .setLoadControl(loadControl)
            .setAudioAttributes(musicAudioAttrs, handleFocus)
            .setHandleAudioBecomingNoisy(handleFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        return Deck(id = id, player = player, eqProcessor = eqProc, spatialProcessor = spatialProc)
    }

    private fun createActiveListener(deck: Deck): Player.Listener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (activeDeck !== deck) return
            _audioSessionId.value = audioSessionId
            MusicAudioEffects.attachToSession(
                sessionId = audioSessionId,
                currentBitrateKbps = activePlaybackBitrate,
                requestedHigh = MusicPreferences.streamingQuality in setOf(MusicStreamQuality.AUTO, MusicStreamQuality.HIGH)
            )
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            if (activeDeck !== deck) return
            _isPlaying.value = playing
            if (playing) {
                _playbackStatusText.value = ""
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (activeDeck !== deck) return
            _isBuffering.value = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                _isBuffering.value = false
                _playbackStatusText.value = ""
                _errorMessage.value = null
                val current = _currentTrack.value
                if (current?.isRadioStream != true && deck.player.duration > 0) {
                    _durationMs.value = deck.player.duration
                }
                if (deck.player.audioSessionId > 0) {
                    _audioSessionId.value = deck.player.audioSessionId
                    MusicAudioEffects.attachToSession(
                        sessionId = deck.player.audioSessionId,
                        currentBitrateKbps = activePlaybackBitrate,
                        requestedHigh = MusicPreferences.streamingQuality in setOf(MusicStreamQuality.AUTO, MusicStreamQuality.HIGH)
                    )
                }
                appContext?.let { maybePrefillAutoplay(it) }
            }
            if (playbackState == Player.STATE_ENDED) {
                // If a crossfade handoff hasn't happened yet but standby is ready, promote immediately.
                val cf = crossfadeState
                if (cf != null && cf.outgoing === deck && !cf.handedOff && cf.readyToStart) {
                    promoteCrossfadeImmediately(cf)
                } else {
                    handleTrackEnded()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (activeDeck !== deck) return
            cancelCrossfade(restoreVolume = true)
            handlePlaybackError(error)
        }
    }

    private fun createStandbyListener(deck: Deck): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val cf = crossfadeState ?: return
            if (cf.incoming !== deck) return
            if (playbackState == Player.STATE_READY) {
                cf.readyToStart = true
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val cf = crossfadeState ?: return
            if (cf.incoming !== deck) return
            Log.w(TAG, "Standby crossfade prep failed code=${error.errorCodeName}; falling back to normal transition")
            cancelCrossfade(restoreVolume = true)
        }
    }

    private fun attachDeckListeners() {
        val active = activeDeck ?: return
        val standby = standbyDeck ?: return
        activeListener?.let { active.player.removeListener(it); standby.player.removeListener(it) }
        standbyListener?.let { active.player.removeListener(it); standby.player.removeListener(it) }
        val aL = createActiveListener(active)
        val sL = createStandbyListener(standby)
        activeListener = aL
        standbyListener = sL
        active.player.addListener(aL)
        standby.player.addListener(sL)
    }

    private fun ensureDecks(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (activeDeck == null) {
            val deckA = buildDeck(appCtx, "deckA", handleFocus = true)
            val deckB = buildDeck(appCtx, "deckB", handleFocus = false)
            activeDeck = deckA
            standbyDeck = deckB
            sessionFacade = StableSessionPlayer(deckA.player)
            attachDeckListeners()
            startProgressLoop()
            syncEffectiveAutoQueue()
        }
        ensureServiceStartedAndBound(appCtx)
    }

    private fun recordDiag(event: String) {
        val trackId = _currentTrack.value?.id?.take(12).orEmpty()
        val src = _activePlaybackSource.value.ifBlank { "none" }
        _playbackDiagnosticTrace.value = "s=$sessionIdCounter r=$queueRevision t=$trackId src=$src $event"
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val ctx = appContext ?: return
        val current = _currentTrack.value ?: return
        val failedPlayer = activeDeck?.player ?: return
        val failedItem = failedPlayer.currentMediaItem ?: return
        if (failedItem.mediaId != current.stableKey) return
        val savedPos = failedPlayer.currentPosition.coerceAtLeast(0L)
        Log.w(TAG, "Playback error track=${current.id} src=${_activePlaybackSource.value} code=${error.errorCodeName}")
        recordDiag("err=${error.errorCodeName}")

        if (current.isRadioStream) {
            if (!radioTriedFallback && !current.radioStationUuid.isNullOrBlank() && isOnline(ctx)) {
                radioTriedFallback = true
                _playbackStatusText.value = "Trying alternate stream…"
                resolveJob?.cancel()
                resolveJob = scope.launch {
                    val altUrl = RadioBrowserClient.reportClick(current.radioStationUuid)
                    if (!altUrl.isNullOrBlank() && _currentTrack.value?.stableKey == current.stableKey) {
                        val art = MusicArtworkCache.cachedPayload(ctx, current.artworkUrl, isRadio = true)
                        playUriInternal(
                            ctx, current, altUrl, isLocalFile = false,
                            bitrateLabel = _activeBitrateLabel.value.ifBlank { "Live" }, startPosMs = 0L,
                            artwork = art,
                            codec = _activeCodecLabel.value,
                            kbps = _activeBitrateKbps.value,
                            sourceLabel = "Radio Browser"
                        )
                    } else {
                        _isBuffering.value = false
                        _playbackStatusText.value = ""
                        _errorMessage.value = "Station stream unavailable. Tap Retry or pick another station."
                    }
                }
            } else {
                _isBuffering.value = false
                _playbackStatusText.value = ""
                _errorMessage.value = "Station stream unavailable. Tap Retry or choose another station."
            }
            return
        }

        if (_isPlayingOfflineFile.value) {
            exhausted(ctx, current, "Downloaded file could not be played. Check storage or redownload.",
                advance = failedPlayer.playWhenReady)
            return
        }

        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) {
            _isBuffering.value = false
            _playbackStatusText.value = ""
            _errorMessage.value = "Offline Only mode is on. Turn off Offline Only or play downloaded songs."
            return
        }

        if (!isOnline(ctx)) {
            _isBuffering.value = false
            _playbackStatusText.value = ""
            _errorMessage.value = "You are offline. Play downloaded songs or reconnect and tap Retry."
            return
        }

        val enabled = MusicPreferences.enabledSources
        val budget = activeBudget
        val isYouTube = current.playbackProvider == MusicSource.YTMUSIC &&
            !current.isPodcast && !current.isRadioStream
        if (isYouTube) {
            // Stay on this exact recording. A JioSaavn miss was already handled at startup.
            fun stopRecovery() {
                exhausted(ctx, current, "YouTube Music stream unavailable. Tap Retry to resume.",
                    advance = failedPlayer.playWhenReady)
            }
            val videoId = current.playbackId.ifBlank { current.id }
            if (MusicSource.YTMUSIC.id !in enabled || !budget.takeYouTubeRefresh()) {
                stopRecovery()
                return
            }
            val kbps = activePlaybackBitrate.takeIf { it > 0 } ?: 160
            _playbackStatusText.value = "Reconnecting…"
            _isBuffering.value = true
            resolveJob?.cancel()
            resolveJob = scope.launch {
                val refreshed = safeSuspendCall { MusicSourceResolver.resolveYtId(videoId, kbps) }
                if (!isActive || budget !== activeBudget || failedPlayer !== activeDeck?.player ||
                    _currentTrack.value?.stableKey != current.stableKey
                ) return@launch
                if (refreshed == null || MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE ||
                    !MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC) ||
                    (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
                        refreshed.url == failedItem.localConfiguration?.uri?.toString())
                ) {
                    stopRecovery()
                    return@launch
                }
                val shouldPlay = failedPlayer.playWhenReady
                activePlaybackBitrate = refreshed.actualKbps ?: 0
                playUriInternal(
                    ctx, current, refreshed.url, isLocalFile = false,
                    bitrateLabel = refreshed.label, startPosMs = savedPos,
                    artwork = MusicArtworkCache.cachedPayload(ctx, current.artworkUrl),
                    codec = refreshed.codec, kbps = activePlaybackBitrate,
                    sourceLabel = refreshed.source.displayName,
                    playWhenReady = shouldPlay
                )
            }
            return
        }
        val remaining = activeBudget.remainingFor(MusicSource.JIOSAAVN).takeIf { MusicSource.JIOSAAVN.id in enabled } ?: 0
        val ytRemaining = activeBudget.remainingFor(MusicSource.YTMUSIC).takeIf { MusicSource.YTMUSIC.id in enabled } ?: 0
        if (remaining + ytRemaining > 0) {
            val totalUsed = activeBudget.jioAttemptsUsed + activeBudget.ytAttemptsUsed
            _playbackStatusText.value = "Retrying ($totalUsed)…"
            resolveJob?.cancel()
            resolveJob = scope.launch {
                delay(500L)
                if (_currentTrack.value?.stableKey != current.stableKey) return@launch
                val refreshed = MusicSourceResolver.resolve(
                    track = current,
                    preferredKbps = activeQualitySteps.firstOrNull() ?: 160,
                    enabledSourceIds = enabled,
                    qualitySteps = activeQualitySteps,
                    budget = budget,
                    allowRetries = true
                )
                if (!isActive || budget !== activeBudget || _currentTrack.value?.stableKey != current.stableKey) return@launch
                if (refreshed != null) {
                    activePlaybackBitrate = refreshed.actualKbps ?: 0
                    val art = MusicArtworkCache.cachedPayload(ctx, current.artworkUrl)
                    val updated = current.copy(
                        playbackProvider = refreshed.source, playbackId = refreshed.playbackId,
                        supports320 = current.supports320 || (refreshed.source == MusicSource.JIOSAAVN && refreshed.actualKbps == 320)
                    )
                    _currentTrack.value = updated
                    playUriInternal(
                        ctx,
                        updated,
                        refreshed.url,
                        isLocalFile = false,
                        bitrateLabel = refreshed.label,
                        startPosMs = savedPos,
                        artwork = art,
                        codec = refreshed.codec,
                        kbps = refreshed.actualKbps ?: 0,
                        sourceLabel = refreshed.source.displayName,
                        playWhenReady = failedPlayer.playWhenReady
                    )
                } else {
                    exhausted(ctx, current, advance = failedPlayer.playWhenReady)
                }
            }
            return
        }

        exhausted(ctx, current, advance = failedPlayer.playWhenReady)
    }

    private fun exhausted(
        ctx: Context,
        current: MusicTrack,
        message: String = "Unable to play ${current.title}. Tap Retry.",
        advance: Boolean = true
    ) {
        if (_currentTrack.value?.stableKey != current.stableKey) return
        val offline = !_isPlayingOfflineFile.value && !isOnline(ctx)
        _isBuffering.value = false
        _playbackStatusText.value = ""
        _errorMessage.value = if (offline) "You are offline. Connect to stream or play downloaded music." else message
        recordDiag("exhausted")
        if (!advance || current.isPodcast || current.isRadioStream || (offline && !_isOfflineSession.value)) return
        if (!failedSongKeys.add(current.stableKey) || failedSongKeys.size >= MAX_CONSECUTIVE_SKIPS) return

        fun nextSong() = MusicQueueManager.nextAfterFailure(
            _queue.value, _currentIndex.value, failedSongKeys, _shuffleEnabled.value, _repeatMode.value
        ) { MusicHiddenTracksStore.isHidden(it) }

        val next = nextSong()
        if (next != null) {
            startPlayingIndex(ctx, next)
            return
        }
        // A one-song queue may fail before READY had a chance to prefill Auto Queue.
        if (!_effectiveAutoQueueEnabled.value || _repeatMode.value != MusicRepeatMode.OFF ||
            _isOfflineSession.value || offline) return
        val revision = queueRevision
        val budget = activeBudget
        val failedPlayer = activeDeck?.player?.takeIf {
            it.currentMediaItem?.mediaId == current.stableKey && it.playWhenReady
        }
        resolveJob = scope.launch {
            fun stillCurrent() = isActive && budget === activeBudget && revision == queueRevision &&
                failedPlayer?.playWhenReady != false &&
                _effectiveAutoQueueEnabled.value && _repeatMode.value == MusicRepeatMode.OFF &&
                _currentTrack.value?.stableKey == current.stableKey && _errorMessage.value != null
            autoplayJob?.join()
            if (!stillCurrent()) return@launch
            if (nextSong() == null) {
                maybePrefillAutoplay(ctx, force = true)
                autoplayJob?.join()
            }
            if (stillCurrent()) nextSong()?.let { startPlayingIndex(ctx, it) }
        }
    }

    private fun nextPlayableIndex(fromIdx: Int): Int? {
        val list = _queue.value
        if (list.isEmpty()) return null
        val candidate = MusicQueueManager.nextIndex(fromIdx, list.size, _shuffleEnabled.value, _repeatMode.value)
            ?: return null
        if (!MusicHiddenTracksStore.isHidden(list[candidate].track)) return candidate
        // Skip hidden items without looping forever.
        val maxScan = list.size
        var idx = candidate
        repeat(maxScan) {
            val next = MusicQueueManager.nextIndex(idx, list.size, false, _repeatMode.value) ?: return null
            if (next == fromIdx) return null
            if (!MusicHiddenTracksStore.isHidden(list[next].track)) return next
            idx = next
        }
        return null
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            var tick = 0
            while (isActive) {
                val deck = activeDeck
                val current = _currentTrack.value
                // Update monotonic sleep timer remaining time + 30s fade-out.
                val endElapsed = sleepEndElapsedMs
                if (endElapsed != null) {
                    val rem = (endElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    _sleepRemainingMs.value = rem
                    sleepGainMultiplier = if (rem in 1..SLEEP_FADE_MS) {
                        (rem.toFloat() / SLEEP_FADE_MS.toFloat()).coerceIn(0.05f, 1f)
                    } else 1f
                    if (crossfadeState == null && deck != null) {
                        val vol = (currentPlaybackGain * sleepGainMultiplier).coerceIn(0f, 1f)
                        if (kotlin.math.abs(deck.player.volume - vol) > 0.01f) deck.player.volume = vol
                    }
                } else {
                    sleepGainMultiplier = 1f
                    if (_sleepRemainingMs.value != null) _sleepRemainingMs.value = null
                }

                if (deck != null && current?.isRadioStream != true) {
                    val pos = deck.player.currentPosition.coerceAtLeast(0L)
                    val dur = deck.player.duration.takeIf { it > 0L } ?: _durationMs.value
                    _positionMs.value = pos
                    if (deck.player.duration > 0L) _durationMs.value = deck.player.duration

                    if (current != null && !current.isPodcast && deck.player.isPlaying) {
                        // Issue 28: Early post-stabilization preloading (aims to finish well before halfway).
                        val buffering = deck.player.playbackState == Player.STATE_BUFFERING
                        if (buffering) {
                            playingStableSinceElapsedMs = 0L
                        } else if (playingStableSinceElapsedMs == 0L) {
                            playingStableSinceElapsedMs = SystemClock.elapsedRealtime()
                        }
                        val stableMs = if (playingStableSinceElapsedMs > 0L) {
                            SystemClock.elapsedRealtime() - playingStableSinceElapsedMs
                        } else 0L
                        // READY can precede an immediate failure. Only reset after real playback.
                        if (stableMs >= 5_000L && deck.player.currentMediaItem?.mediaId == current.stableKey) {
                            failedSongKeys.clear()
                        }
                        if (preloadTriggeredForKey != current.stableKey &&
                            PreloadPolicy.shouldTrigger(pos, dur, isPlaying = true, isBuffering = buffering, stablePlayMs = stableMs)
                        ) {
                            preloadTriggeredForKey = current.stableKey
                            preloadStartElapsedMs = SystemClock.elapsedRealtime()
                            val pct = if (dur > 0L) ((pos * 100L) / dur).toInt() else -1
                            recordDiag("preload_start_ms=${pos}_pct=$pct")
                            appContext?.let { preloadNext(it, _currentIndex.value) }
                        }
                        // Issue 05: Real dual-deck crossfade cueing & start.
                        maybeDriveCrossfade(deck, current, pos, dur)
                    } else {
                        playingStableSinceElapsedMs = 0L
                    }
                    if (tick % (if (lyricsViewportActive) 40 else 10) == 0 && current != null) {
                        persistSession(current, pos)
                    }
                } else if (deck != null && current?.isRadioStream == true) {
                    val targetVol = sleepGainMultiplier.coerceIn(0f, 1f)
                    if (kotlin.math.abs(deck.player.volume - targetVol) > 0.01f) deck.player.volume = targetVol
                }
                tick++
                delay(if (lyricsViewportActive && _isPlaying.value) 100L else 400L)
            }
        }
    }

    // --- Issue 05: Dual-Deck Equal-Power Crossfade ---

    private fun eligibleCrossfadeMs(track: MusicTrack, durationMs: Long): Long {
        if (track.isRadioStream || track.isPodcast) return 0L
        if (_sleepEndOfTrack.value) return 0L
        if (_repeatMode.value == MusicRepeatMode.ONE) return 0L
        val sec = MusicPreferences.crossfadeSeconds
        if (sec <= 0) return 0L
        if (durationMs < 10_000L) return 0L
        val requested = sec * 1000L
        // Never overlap more than 35% of a short track.
        return minOf(requested, (durationMs * 35L) / 100L).coerceAtLeast(0L)
    }

    private fun maybeDriveCrossfade(deck: Deck, current: MusicTrack, posMs: Long, durMs: Long) {
        val cfMs = eligibleCrossfadeMs(current, durMs)
        if (cfMs <= 0L) {
            if (crossfadeState != null) cancelCrossfade(restoreVolume = true)
            return
        }
        val remaining = durMs - posMs
        val standby = standbyDeck ?: return
        val existing = crossfadeState
        if (existing == null) {
            if (remaining in (cfMs + 400L)..(cfMs + CROSSFADE_PREP_MARGIN_MS)) {
                val nextIdx = nextPlayableIndex(_currentIndex.value) ?: return
                if (nextIdx == _currentIndex.value) return
                val nextTrack = _queue.value.getOrNull(nextIdx)?.track ?: return
                if (nextTrack.isRadioStream || nextTrack.isPodcast || nextTrack.isUnavailable) return
                armCrossfade(deck, standby, nextIdx, nextTrack, cfMs)
            }
        } else if (!existing.active && existing.readyToStart && remaining <= cfMs) {
            beginCrossfadeBlend(existing)
        }
    }

    private fun armCrossfade(outgoing: Deck, incoming: Deck, nextIdx: Int, nextTrack: MusicTrack, fadeMs: Long) {
        val ctx = appContext ?: return
        val rev = queueRevision
        val state = CrossfadeState(
            outgoing = outgoing,
            incoming = incoming,
            incomingIndex = nextIdx,
            incomingTrack = nextTrack,
            incomingResolved = null,
            incomingIsLocal = false,
            incomingBitrateLabel = "",
            incomingArt = null,
            fadeDurationMs = fadeMs
        )
        crossfadeState = state
        crossfadePrepJob?.cancel()
        crossfadePrepJob = scope.launch {
            // Check local file first (never hit network for completed downloads).
            val explicitLocal = nextTrack.localPath?.let { path ->
                if (path.startsWith("content://")) path
                else File(path).takeIf { it.isFile }?.let { Uri.fromFile(it).toString() }
            }
            val managedLocal = if (explicitLocal == null) {
                MusicDownloadEngine.localFileForTrack(ctx, nextTrack.stableKey)
            } else null

            val uri: String
            val isLocal: Boolean
            val resolved: ResolvedMusicStream?
            val label: String
            val artPayload: MusicArtworkCache.Payload?
            var incomingBudget = state.budget
            if (explicitLocal != null || managedLocal != null) {
                val dlMeta = MovieDatabase.getDatabase(ctx).musicDao().getDownload(nextTrack.stableKey)
                uri = explicitLocal ?: Uri.fromFile(managedLocal!!).toString()
                isLocal = true
                resolved = null
                label = when {
                    dlMeta != null && dlMeta.bitrateKbps > 0 -> "Offline · ${dlMeta.bitrateKbps} kbps · ${dlMeta.format.uppercase()}"
                    nextTrack.source == MusicSource.LOCAL -> "Offline library"
                    else -> "Offline"
                }
                artPayload = MusicArtworkCache.cachedPayload(ctx, nextTrack.artworkUrl, dlMeta?.validArtworkLocalFile()?.absolutePath)
            } else {
                val cachedPreload = preloadCache[nextTrack.stableKey]
                    ?.takeIf { SystemClock.elapsedRealtime() - it.createdAtMs < PRELOAD_TTL_MS && !YouTubeMediaTransport.isNearExpiry(it.resolved.url) }
                if (cachedPreload != null) incomingBudget = cachedPreload.budgetUsed
                val res = cachedPreload?.resolved ?: if (MusicPreferences.catalogChoice != MusicCatalogChoice.OFFLINE && isOnline(ctx)) {
                    MusicSourceResolver.resolve(
                        track = nextTrack,
                        preferredKbps = buildQualitySteps().firstOrNull() ?: 160,
                        enabledSourceIds = MusicPreferences.enabledSources,
                        qualitySteps = buildQualitySteps(),
                        budget = state.budget,
                        allowRetries = false
                    )
                } else null
                if (res == null || queueRevision != rev || crossfadeState !== state) {
                    if (crossfadeState === state) crossfadeState = null
                    return@launch
                }
                uri = res.url
                isLocal = false
                resolved = res
                label = res.label
                artPayload = MusicArtworkCache.cachedPayload(ctx, nextTrack.artworkUrl)
            }

            if (queueRevision != rev || crossfadeState !== state) return@launch
            val updated = state.copy(
                incomingResolved = resolved,
                incomingIsLocal = isLocal,
                incomingBitrateLabel = label,
                incomingArt = artPayload,
                budget = incomingBudget
            )
            crossfadeState = updated

            if (artPayload?.bytes != null) {
                launch(Dispatchers.IO) { MusicArtworkCache.prepareForSession(artPayload) }
            }
            val item = buildMediaItem(nextTrack, uri, artPayload)
            incoming.player.setAudioAttributes(musicAudioAttrs, /* handleAudioFocus = */ false)
            incoming.player.setHandleAudioBecomingNoisy(false)
            incoming.player.volume = 0f
            incoming.player.playbackParameters = PlaybackParameters(1f)
            incoming.player.setMediaItem(item, 0L)
            incoming.player.prepare()
            incoming.player.playWhenReady = false
            recordDiag("xfade_armed")
        }
    }

    private fun beginCrossfadeBlend(state: CrossfadeState) {
        if (state.active) return
        state.active = true
        state.startedAtElapsedMs = SystemClock.elapsedRealtime()
        state.incoming.player.volume = 0f
        state.incoming.player.playWhenReady = true
        recordDiag("xfade_start_${state.fadeDurationMs}ms")

        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            val fadeMs = state.fadeDurationMs.coerceAtLeast(300L)
            while (isActive && crossfadeState === state) {
                if (!state.outgoing.player.playWhenReady && !state.handedOff) {
                    // User paused mid-blend; pause incoming cleanly without losing position.
                    state.incoming.player.pause()
                    delay(80L)
                    continue
                }
                val elapsed = (SystemClock.elapsedRealtime() - state.startedAtElapsedMs).coerceAtLeast(0L)
                val p = (elapsed.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
                val angle = p * (PI.toFloat() / 2f)
                val rawOut = cos(angle)
                val rawIn = sin(angle)
                // Headroom trim matching BitChord CrossfadeController: prevents clipping at overlap midpoint.
                val sum = (rawOut + rawIn).coerceAtLeast(1f)
                val trim = (1f / sqrt(sum)).coerceIn(0.75f, 1f)
                state.outgoing.player.volume = (rawOut * trim * sleepGainMultiplier).coerceIn(0f, 1f)
                state.incoming.player.volume = (rawIn * trim * sleepGainMultiplier).coerceIn(0f, 1f)

                if (!state.handedOff && p >= 0.5f) {
                    performCrossfadeHandoff(state)
                }
                if (p >= 1f) {
                    finishCrossfade(state)
                    return@launch
                }
                delay(CROSSFADE_TICK_MS)
            }
        }
    }

    private fun promoteCrossfadeImmediately(state: CrossfadeState) {
        if (!state.active) state.incoming.player.playWhenReady = true
        if (!state.handedOff) performCrossfadeHandoff(state)
        finishCrossfade(state)
    }

    private fun performCrossfadeHandoff(state: CrossfadeState) {
        if (state.handedOff) return
        state.handedOff = true
        val ctx = appContext ?: return
        val outgoing = state.outgoing
        val incoming = state.incoming

        // Release focus/noisy from outgoing BEFORE granting to incoming so decks never fight.
        outgoing.player.setAudioAttributes(musicAudioAttrs, false)
        outgoing.player.setHandleAudioBecomingNoisy(false)
        incoming.player.setAudioAttributes(musicAudioAttrs, true)
        incoming.player.setHandleAudioBecomingNoisy(true)

        activeDeck = incoming
        standbyDeck = outgoing
        attachDeckListeners()
        sessionFacade?.switchTo(incoming.player)

        val resolved = state.incomingResolved
        val rawTrack = state.incomingTrack
        val playTrack = MusicMatching.enrichMetadata(rawTrack, resolved?.matchedTrack).let {
            if (resolved != null) it.copy(
                playbackProvider = resolved.source, playbackId = resolved.playbackId,
                supports320 = it.supports320 || (resolved.source == MusicSource.JIOSAAVN && resolved.actualKbps == 320)
            )
            else it
        }
        activePlaybackBitrate = resolved?.actualKbps ?: 0
        activeBudget = state.budget
        activeQualitySteps = buildQualitySteps()
        _currentIndex.value = state.incomingIndex
        _currentTrack.value = playTrack
        _isPlayingOfflineFile.value = state.incomingIsLocal
        _activeBitrateLabel.value = state.incomingBitrateLabel
        _activeCodecLabel.value = resolved?.codec.orEmpty()
        _activeBitrateKbps.value = resolved?.actualKbps ?: 0
        _activePlaybackSource.value = if (state.incomingIsLocal) "Offline file" else resolved?.source?.displayName.orEmpty()
        _durationMs.value = incoming.player.duration.takeIf { it > 0L } ?: (playTrack.durationSec * 1000L)
        _positionMs.value = incoming.player.currentPosition.coerceAtLeast(0L)
        _isPlaying.value = incoming.player.playWhenReady
        _errorMessage.value = null
        preloadTriggeredForKey = null
        playingStableSinceElapsedMs = 0L
        preloadCache.remove(playTrack.stableKey)

        recentlyPlayedKeys.addLast(playTrack.stableKey)
        while (recentlyPlayedKeys.size > 30) recentlyPlayedKeys.removeFirst()

        // History, lyrics, artwork, autoplay & next preload for the newly active track.
        recordTrackHistoryAsync(ctx, playTrack)
        scope.launch { loadLyricsForTrack(playTrack) }
        if (state.incomingArt == null) {
            scope.launch(Dispatchers.IO) {
                val fresh = runCatching { MusicArtworkCache.ensureCached(ctx, playTrack.artworkUrl) }.getOrNull()
                if (fresh != null) scope.launch { attachArtworkToCurrentItem(playTrack, fresh) }
            }
        }
        MusicAudioEffects.attachToSession(
            sessionId = incoming.player.audioSessionId,
            currentBitrateKbps = activePlaybackBitrate,
            requestedHigh = MusicPreferences.streamingQuality in setOf(MusicStreamQuality.AUTO, MusicStreamQuality.HIGH)
        )
        persistCurrentSession()
        maybePrefillAutoplay(ctx)
        recordDiag("xfade_handoff")
    }

    private fun finishCrossfade(state: CrossfadeState) {
        val outgoing = state.outgoing
        val incoming = state.incoming
        outgoing.player.pause()
        outgoing.player.stop()
        outgoing.player.clearMediaItems()
        outgoing.player.volume = 0f
        currentPlaybackGain = 1f
        incoming.player.volume = (1f * sleepGainMultiplier).coerceIn(0f, 1f)
        crossfadeState = null
        crossfadeJob = null
        crossfadePrepJob = null
        recordDiag("xfade_done")
    }

    private fun cancelCrossfade(restoreVolume: Boolean) {
        crossfadePrepJob?.cancel()
        crossfadePrepJob = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        val cf = crossfadeState
        crossfadeState = null
        if (cf != null) {
            val active = activeDeck?.player
            val idle = if (cf.incoming.player === active) cf.outgoing.player else cf.incoming.player
            idle.pause()
            idle.stop()
            idle.clearMediaItems()
            idle.volume = 0f
            if (restoreVolume && active != null) {
                currentPlaybackGain = 1f
                active.volume = (1f * sleepGainMultiplier).coerceIn(0f, 1f)
            }
        } else if (restoreVolume) {
            currentPlaybackGain = 1f
            activeDeck?.player?.let { it.volume = (1f * sleepGainMultiplier).coerceIn(0f, 1f) }
        }
    }

    // --- Persistence ---

    private fun persistCurrentSession() {
        val cur = _currentTrack.value ?: return
        persistSession(cur, _positionMs.value)
    }

    private fun persistSession(track: MusicTrack, positionMs: Long) {
        if (track.isRadioStream || track.isPodcast || !MusicPreferences.resumeQueueEnabled) return
        val json = runCatching {
            val all = _queue.value
            val safeIdx = _currentIndex.value.coerceIn(0, (all.size - 1).coerceAtLeast(0))
            val start = (safeIdx - 20).coerceAtLeast(0)
            val end = (safeIdx + 80).coerceAtMost(all.size)
            val window = if (all.isEmpty()) emptyList() else all.subList(start, end)
            val queueArr = JSONArray()
            window.forEach { item ->
                if (!item.track.isRadioStream) queueArr.put(trackToJson(item.track))
            }
            JSONObject()
                .put("current", trackToJson(track))
                .put("index", (safeIdx - start).coerceAtLeast(0))
                .put("queue", queueArr)
                .put("shuffle", _shuffleEnabled.value)
                .put("offlineSession", _isOfflineSession.value)
                .put("repeat", when (_repeatMode.value) {
                    MusicRepeatMode.ALL -> "all"
                    MusicRepeatMode.ONE -> "one"
                    MusicRepeatMode.OFF -> "off"
                })
                .toString()
        }.getOrNull() ?: return
        MusicPreferences.saveLastTrack(json, positionMs)
    }

    private fun trackToJson(t: MusicTrack): JSONObject {
        val bitrates = JSONArray()
        t.availableBitrates.forEach { bitrates.put(it) }
        return JSONObject()
            .put("id", t.id)
            .put("source", t.source.id)
            .put("title", t.title)
            .put("artist", t.artist)
            .put("album", t.album)
            .put("albumId", t.albumId)
            .put("artistId", t.artistId)
            .put("artworkUrl", t.artworkUrl)
            .put("durationSec", t.durationSec)
            .put("releaseYear", t.releaseYear)
            .put("hasLyrics", t.hasLyrics)
            .put("supports320", t.supports320)
            .put("availableBitrates", bitrates)
            .put("localPath", t.localPath.orEmpty())
    }

    private fun jsonToTrack(obj: JSONObject): MusicTrack? = runCatching {
        val id = obj.getString("id")
        val rawSource = obj.optString("source")
        val isRetired = MusicSource.isRetiredId(rawSource)
        val bitrates = obj.optJSONArray("availableBitrates")?.let { arr ->
            buildList { for (i in 0 until arr.length()) arr.optInt(i, 0).takeIf { it > 0 }?.let { add(it) } }
        }.orEmpty()
        MusicTrack(
            id = id,
            source = if (isRetired) MusicSource.LOCAL else MusicSource.fromId(rawSource),
            title = obj.getString("title"),
            artist = obj.optString("artist", ""),
            album = obj.optString("album", ""),
            albumId = obj.optString("albumId", ""),
            artistId = obj.optString("artistId", ""),
            artworkUrl = obj.optString("artworkUrl", ""),
            durationSec = obj.optLong("durationSec", 0L),
            releaseYear = obj.optString("releaseYear", ""),
            hasLyrics = obj.optBoolean("hasLyrics", false),
            supports320 = obj.optBoolean("supports320", false),
            availableBitrates = bitrates,
            localPath = obj.optString("localPath").takeIf { it.isNotBlank() },
            isUnavailable = isRetired && obj.optString("localPath").isBlank(),
            unavailableReason = if (isRetired) "Legacy source retired" else ""
        )
    }.getOrNull()

    fun restoreLastSession(context: Context) {
        if (_currentTrack.value != null || !MusicPreferences.resumeQueueEnabled) return
        val (raw, pos) = MusicPreferences.readLastTrack()
        if (raw.isNullOrBlank()) return
        runCatching {
            val root = JSONObject(raw)
            val curObj = if (root.has("current")) root.getJSONObject("current") else root
            val current = jsonToTrack(curObj) ?: return
            val restoredQueue = if (root.has("queue")) {
                val arr = root.getJSONArray("queue")
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { jsonToTrack(it)?.let(::add) }
                    }
                }.ifEmpty { listOf(current) }
            } else listOf(current)
            val idx = root.optInt("index", 0).coerceIn(0, restoredQueue.lastIndex)
            _shuffleEnabled.value = root.optBoolean("shuffle", false)
            _isOfflineSession.value = root.optBoolean("offlineSession", false)
            _offlineAutoQueueEnabled.value = false
            syncEffectiveAutoQueue()
            _repeatMode.value = when (root.optString("repeat", "off")) {
                "all" -> MusicRepeatMode.ALL
                "one" -> MusicRepeatMode.ONE
                else -> MusicRepeatMode.OFF
            }
            _queue.value = queueManager.wrapAll(restoredQueue)
            _currentIndex.value = idx
            _currentTrack.value = restoredQueue[idx]
            _positionMs.value = pos.coerceAtLeast(0L)
            _durationMs.value = restoredQueue[idx].durationSec * 1000L
            pendingResumePositionMs = pos.coerceAtLeast(0L)
            pendingResumeTrackKey = restoredQueue[idx].stableKey
            _isPlaying.value = false
        }
    }

    private fun cancelPendingSongRadio() {
        songRadioJob?.cancel()
        songRadioJob = null
        playbackRequestGeneration++
    }

    private fun buildQualitySteps(): List<Int> = when (MusicPreferences.streamingQuality) {
        MusicStreamQuality.AUTO -> listOf(320, 160, 96)
        MusicStreamQuality.HIGH -> listOf(320, 320, 320)
        MusicStreamQuality.MEDIUM -> listOf(160, 160, 160)
        MusicStreamQuality.LOW -> listOf(96, 96, 96)
    }

    private fun bumpQueueRevision() {
        queueRevision++
        autoplayJob?.cancel()
        autoplayJob = null
        generatedSeedGuard = null
        preloadJob?.cancel()
        preloadJob = null
        preloadTriggeredForKey = null
        preloadCache.clear()
        cancelCrossfade(restoreVolume = true)
    }

    fun onSourcesChanged() {
        autoplayJob?.cancel()
        autoplayJob = null
        generatedSeedGuard = null
        preloadJob?.cancel()
        preloadJob = null
        preloadTriggeredForKey = null
        preloadCache.clear()
        cancelCrossfade(restoreVolume = true)
    }

    fun onAutoplayPreferenceChanged() {
        syncEffectiveAutoQueue()
        if (!_effectiveAutoQueueEnabled.value) {
            autoplayJob?.cancel()
            autoplayJob = null
            generatedSeedGuard = null
        } else {
            appContext?.let { maybePrefillAutoplay(it) }
        }
    }

    /** Invalidates preloads/crossfade when a downloaded file is deleted (Issue 28 / 38). */
    fun onDownloadRemoved(trackKey: String) {
        preloadCache.remove(trackKey)
        if (crossfadeState?.incomingTrack?.stableKey == trackKey) {
            cancelCrossfade(restoreVolume = true)
        }
        preloadTriggeredForKey = null
    }

    /**
     * Issue 39: "Not Interested" — persists exclusion, immediately skips if playing,
     * removes matching upcoming queue items, and invalidates any queued preload/crossfade.
     */
    fun markNotInterested(context: Context, track: MusicTrack) {
        if (track.isRadioStream || track.isPodcast) return
        val ctx = context.applicationContext
        val rec = MusicMatching.recordingKey(track.title, track.artist)
        scope.launch(Dispatchers.IO) {
            MusicHiddenTracksStore.hide(ctx, track)
        }
        preloadCache.remove(track.stableKey)
        if (crossfadeState?.incomingTrack?.stableKey == track.stableKey) {
            cancelCrossfade(restoreVolume = true)
        }
        // Remove matching upcoming occurrences across both JioSaavn & YT recordings.
        val curIdx = _currentIndex.value
        val curList = _queue.value
        val currentMatches = _currentTrack.value?.let {
            it.stableKey == track.stableKey ||
                (rec.isNotBlank() && MusicMatching.recordingKey(it.title, it.artist) == rec)
        } == true

        val filtered = curList.filterIndexed { idx, item ->
            if (idx <= curIdx) true
            else item.track.stableKey != track.stableKey &&
                !(rec.isNotBlank() && MusicMatching.recordingKey(item.track.title, item.track.artist) == rec)
        }
        if (filtered.size != curList.size) {
            bumpQueueRevision()
            _queue.value = filtered
        }
        if (currentMatches) {
            val nextIdx = nextPlayableIndex(_currentIndex.value)
            if (nextIdx != null && nextIdx != _currentIndex.value) {
                startPlayingIndex(ctx, nextIdx)
            } else {
                stop(ctx)
            }
        } else {
            persistCurrentSession()
        }
    }

    /**
     * Starts playback. Pass [isOfflineCollection] = true for Downloads / local library
     * sessions so the session-scoped ∞ toggle starts OFF without altering online Auto Queue (Issue 19).
     */
    fun playTrack(
        context: Context,
        track: MusicTrack,
        queueList: List<MusicTrack> = listOf(track),
        fromLabel: String = "CineMusic",
        isOfflineCollection: Boolean = false
    ) {
        val ctx = context.applicationContext
        ensureDecks(ctx)
        requestNotificationPermissionPrompt()
        cancelPendingSongRadio()
        sessionIdCounter++
        pendingResumePositionMs = 0L
        pendingResumeTrackKey = null
        _miniPlayerHidden.value = false
        failedSongKeys.clear()
        sleepGainMultiplier = 1f
        VocalRemoverState.resetBypass()

        // Issue 19: fresh Downloads/local session starts with ∞ OFF; online restores online pref.
        val localSession = isOfflineCollection ||
            fromLabel.equals("Offline library", ignoreCase = true) ||
            fromLabel.equals("Downloads", ignoreCase = true) ||
            (queueList.isNotEmpty() && queueList.all { !it.localPath.isNullOrBlank() || it.source == MusicSource.LOCAL })
        _isOfflineSession.value = localSession
        if (localSession) {
            _offlineAutoQueueEnabled.value = false
        }
        syncEffectiveAutoQueue()

        val normalized = if (queueList.any { it.stableKey == track.stableKey }) queueList else listOf(track) + queueList
        val wrapped = queueManager.wrapAll(normalized)
        val idx = wrapped.indexOfFirst { it.track.stableKey == track.stableKey }.coerceAtLeast(0)
        bumpQueueRevision()
        _queue.value = wrapped
        _currentIndex.value = idx
        _playingFromLabel.value = fromLabel
        startPlayingIndex(ctx, idx)
    }

    /**
     * Plays a podcast episode in its own isolated queue (Issue 24).
     * Never mixes with music Auto Queue, shuffle/repeat, crossfade, or EQ.
     */
    fun playPodcast(
        context: Context,
        track: MusicTrack,
        queueList: List<MusicTrack> = listOf(track),
        fromLabel: String = "Podcasts",
        startPositionMs: Long = 0L,
        initialSpeed: Float = 1f
    ) {
        val ctx = context.applicationContext
        ensureDecks(ctx)
        requestNotificationPermissionPrompt()
        cancelPendingSongRadio()
        sessionIdCounter++
        pendingResumePositionMs = startPositionMs.coerceAtLeast(0L)
        pendingResumeTrackKey = track.stableKey
        currentPodcastSpeed = initialSpeed.coerceIn(0.5f, 3.0f)
        _miniPlayerHidden.value = false
        failedSongKeys.clear()
        _isOfflineSession.value = false
        _offlineAutoQueueEnabled.value = false
        syncEffectiveAutoQueue()
        VocalRemoverState.resetBypass()
        val episodes = queueList.filter { it.isPodcast && !it.isUnavailable }
            .let { list -> if (list.any { it.stableKey == track.stableKey }) list else listOf(track) + list }
            .ifEmpty { listOf(track) }
        val wrapped = queueManager.wrapAll(episodes)
        val idx = wrapped.indexOfFirst { it.track.stableKey == track.stableKey }.coerceAtLeast(0)
        bumpQueueRevision()
        _queue.value = wrapped
        _currentIndex.value = idx
        _playingFromLabel.value = fromLabel
        startPlayingIndex(ctx, idx)
    }

    fun setPlaybackSpeed(speed: Float) {
        val safe = speed.coerceIn(0.5f, 3.0f)
        currentPodcastSpeed = safe
        if (_currentTrack.value?.isPodcast == true) {
            runCatching { activeDeck?.player?.playbackParameters = PlaybackParameters(safe) }
        }
    }

    fun playStation(
        context: Context,
        station: RadioStation,
        contextList: List<RadioStation>? = null
    ) {
        val ctx = context.applicationContext
        ensureDecks(ctx)
        requestNotificationPermissionPrompt()
        cancelPendingSongRadio()
        sessionIdCounter++
        pendingResumePositionMs = 0L
        pendingResumeTrackKey = null
        failedSongKeys.clear()
        if (!contextList.isNullOrEmpty()) {
            _radioContext.value = contextList
        } else if (_radioContext.value.none { it.stationUuid == station.stationUuid }) {
            _radioContext.value = listOf(station)
        }
        _miniPlayerHidden.value = false
        _isOfflineSession.value = false
        syncEffectiveAutoQueue()
        VocalRemoverState.resetBypass()
        radioTriedFallback = false
        val track = station.toMusicTrack()
        bumpQueueRevision()
        _queue.value = queueManager.wrapAll(listOf(track))
        _currentIndex.value = 0
        _playingFromLabel.value = "Live Radio"
        _currentTrack.value = track
        _positionMs.value = 0L
        _durationMs.value = 0L
        _lyrics.value = null
        _isLyricsLoading.value = false
        _errorMessage.value = null
        _playbackStatusText.value = "Connecting…"
        _isBuffering.value = true
        _isPlayingOfflineFile.value = false
        activePlaybackBitrate = station.bitrate
        _activeBitrateLabel.value = if (station.bitrate > 0) "Live · ${station.bitrate} kbps" else "Live"
        _activeCodecLabel.value = station.codec
        _activeBitrateKbps.value = station.bitrate
        _activePlaybackSource.value = "Radio Browser"

        scope.launch(Dispatchers.IO) {
            runCatching {
                MovieDatabase.getDatabase(ctx).musicDao().recordRadioHistory(
                    RadioHistoryEntity(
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

        resolveJob?.cancel()
        resolveJob = scope.launch {
            val cachedArt = MusicArtworkCache.cachedPayload(ctx, station.favicon, isRadio = true)
            val artDeferred = async(Dispatchers.IO) {
                if (cachedArt != null) MusicArtworkCache.prepareForSession(cachedArt)
                else runCatching { MusicArtworkCache.ensureCached(ctx, station.favicon, isRadio = true) }.getOrNull()
            }
            val clickedUrl = RadioBrowserClient.reportClick(station.stationUuid)
            val stream = clickedUrl ?: station.bestStreamUrl
            playUriInternal(
                ctx, track, stream, isLocalFile = false, bitrateLabel = _activeBitrateLabel.value,
                artwork = cachedArt, codec = station.codec, kbps = station.bitrate, sourceLabel = "Radio Browser"
            )
            launch {
                val art = runCatching { artDeferred.await() }.getOrNull()
                if (art != null) attachArtworkToCurrentItem(track, art)
            }
        }
    }

    private suspend fun <T> safeSuspendCall(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun fetchAutoQueueCandidates(seed: MusicTrack): List<MusicTrack> {
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) return emptyList()
        val enabled = MusicPreferences.enabledSources
        val ytEnabled = MusicSource.YTMUSIC.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
        val jioEnabled = MusicSource.JIOSAAVN.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
        val out = mutableListOf<MusicTrack>()

        if (ytEnabled) {
            val ytSeed = if (seed.source == MusicSource.YTMUSIC && seed.id.length == 11) {
                seed.id
            } else {
                safeSuspendCall { YouTubeMusicClient.matchVideoId(seed.title, seed.artist, seed.durationSec) }
            }
            if (ytSeed != null) {
                out += safeSuspendCall { YouTubeMusicClient.getUpNext(ytSeed, 30) }.orEmpty()
            }
            if (out.isEmpty()) {
                val query = listOf(seed.title, MusicMatching.primaryArtist(seed.artist))
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                if (query.isNotBlank()) {
                    out += safeSuspendCall { YouTubeMusicClient.searchSongs(query, limit = 15) }.orEmpty()
                }
            }
        }
        if (jioEnabled) {
            val query = listOf(seed.title, MusicMatching.primaryArtist(seed.artist))
                .filter { it.isNotBlank() && !it.equals("unknown artist", ignoreCase = true) }
                .joinToString(" ")
            if (query.isNotBlank() && out.size < AutoQueuePlanner.MAX_BATCH) {
                out += safeSuspendCall { JioSaavnNetworkClient.searchSongs(query, limit = 20) }.orEmpty()
            }
            if (out.size < AutoQueuePlanner.MAX_BATCH) {
                val artist = seed.artist.substringBefore(",").trim()
                if (artist.isNotBlank() && !artist.equals("Unknown Artist", ignoreCase = true)) {
                    out += safeSuspendCall { JioSaavnNetworkClient.searchSongs(artist, limit = 20) }.orEmpty()
                }
            }
        }
        return MusicHiddenTracksStore.filterVisible(out)
    }

    fun startSongRadio(context: Context, seed: MusicTrack) {
        val ctx = context.applicationContext
        if (seed.isRadioStream || seed.isUnavailable || seed.isPodcast) return
        songRadioJob?.cancel()
        val generation = ++playbackRequestGeneration
        songRadioJob = scope.launch {
            val related = fetchAutoQueueCandidates(seed)
            if (generation != playbackRequestGeneration) return@launch
            val hidden = MusicHiddenTracksStore.blockedKeysForPlanner()
            val filtered = AutoQueuePlanner.selectNewTracks(
                candidates = related,
                exclusionKeys = setOf(seed.stableKey) + recentlyPlayedKeys + hidden,
                generatedHistory = emptySet(),
                limit = 30
            )
            val full = listOf(seed) + filtered
            songRadioJob = null
            if (generation != playbackRequestGeneration) return@launch
            playTrack(ctx, seed, full, fromLabel = "${seed.title} Radio", isOfflineCollection = false)
        }
    }

    fun playNext(context: Context, track: MusicTrack) {
        if (_currentTrack.value == null || _currentTrack.value?.isRadioStream == true) {
            playTrack(context, track)
            return
        }
        bumpQueueRevision()
        _queue.value = queueManager.insertPlayNext(_queue.value, _currentIndex.value, track)
        persistCurrentSession()
        preloadNext(context.applicationContext, _currentIndex.value)
    }

    fun playTracksNextInOrder(context: Context, tracks: List<MusicTrack>) {
        if (tracks.isEmpty()) return
        if (_currentTrack.value == null || _currentTrack.value?.isRadioStream == true) {
            playTrack(context, tracks.first(), tracks)
            return
        }
        bumpQueueRevision()
        var updated = _queue.value
        var insertAt = (_currentIndex.value + 1).coerceIn(0, updated.size)
        tracks.forEach { t ->
            val mutable = updated.toMutableList()
            mutable.add(insertAt, queueManager.wrap(t))
            updated = mutable
            insertAt++
        }
        _queue.value = updated
        persistCurrentSession()
        preloadNext(context.applicationContext, _currentIndex.value)
    }

    fun addToQueue(context: Context, track: MusicTrack) {
        if (_currentTrack.value == null || _currentTrack.value?.isRadioStream == true) {
            playTrack(context, track)
            return
        }
        bumpQueueRevision()
        _queue.value = queueManager.append(_queue.value, track)
        persistCurrentSession()
        preloadNext(context.applicationContext, _currentIndex.value)
    }

    fun addTracksToQueue(context: Context, tracks: List<MusicTrack>) {
        if (tracks.isEmpty()) return
        if (_currentTrack.value == null || _currentTrack.value?.isRadioStream == true) {
            playTrack(context, tracks.first(), tracks)
            return
        }
        bumpQueueRevision()
        _queue.value = _queue.value + queueManager.wrapAll(tracks)
        persistCurrentSession()
        preloadNext(context.applicationContext, _currentIndex.value)
    }

    fun removeQueueOccurrence(occurrenceId: Long) {
        bumpQueueRevision()
        val (next, nextIdx) = queueManager.removeOccurrence(_queue.value, _currentIndex.value, occurrenceId)
        _queue.value = next
        _currentIndex.value = nextIdx
        persistCurrentSession()
        appContext?.let { preloadNext(it, _currentIndex.value) }
    }

    fun moveQueueItem(from: Int, to: Int) {
        val queue = _queue.value
        val current = _currentIndex.value
        if (from <= current || to <= current) return
        if (from !in queue.indices || to !in queue.indices || from == to) return
        bumpQueueRevision()
        val (next, nextIdx) = queueManager.move(queue, current, from, to)
        _queue.value = next
        _currentIndex.value = nextIdx
        persistCurrentSession()
        appContext?.let { preloadNext(it, _currentIndex.value) }
    }

    fun clearUpcoming() {
        val current = _queue.value.getOrNull(_currentIndex.value) ?: return
        bumpQueueRevision()
        _queue.value = listOf(current)
        _currentIndex.value = 0
        persistCurrentSession()
    }

    fun jumpToQueueOccurrence(context: Context, occurrenceId: Long) {
        val idx = _queue.value.indexOfFirst { it.occurrenceId == occurrenceId }
        if (idx >= 0) {
            cancelPendingSongRadio()
            pendingResumePositionMs = 0L
            pendingResumeTrackKey = null
            failedSongKeys.clear()
            startPlayingIndex(context.applicationContext, idx)
        }
    }

    private fun recordTrackHistoryAsync(context: Context, track: MusicTrack) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                MovieDatabase.getDatabase(context).musicDao().recordHistory(
                    MusicHistoryEntity(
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
            }
        }
    }

    private fun startPlayingIndex(context: Context, index: Int) {
        val list = _queue.value
        if (index !in list.indices) return
        val track = list[index].track
        if (track.isRadioStream) {
            cancelPendingSongRadio()
            pendingResumePositionMs = 0L
            pendingResumeTrackKey = null
            _currentIndex.value = index
            _currentTrack.value = track
            return
        }

        cancelPendingSongRadio()
        cancelCrossfade(restoreVolume = true)
        val resumeMs = if (pendingResumeTrackKey == track.stableKey) {
            pendingResumePositionMs.coerceAtLeast(0L)
        } else 0L
        pendingResumePositionMs = 0L
        pendingResumeTrackKey = null

        VocalRemoverState.resetBypass()
        activeBudget = ResolveAttemptBudget()
        activeQualitySteps = buildQualitySteps()
        activePlaybackBitrate = 0
        preloadTriggeredForKey = null
        playingStableSinceElapsedMs = 0L
        trackStartElapsedMs = SystemClock.elapsedRealtime()
        _currentIndex.value = index
        _currentTrack.value = track
        _positionMs.value = resumeMs
        _durationMs.value = track.durationSec * 1000L
        _lyrics.value = null
        _isLyricsLoading.value = false
        _errorMessage.value = null
        _playbackStatusText.value = "Loading…"
        _isBuffering.value = true
        _isPlayingOfflineFile.value = false
        _activeBitrateLabel.value = ""
        _activeCodecLabel.value = ""
        _activeBitrateKbps.value = 0
        _activePlaybackSource.value = ""
        recordDiag("start_idx=$index")

        recentlyPlayedKeys.addLast(track.stableKey)
        while (recentlyPlayedKeys.size > 30) recentlyPlayedKeys.removeFirst()

        if (!track.isPodcast) recordTrackHistoryAsync(context, track)

        resolveJob?.cancel()
        resolveJob = scope.launch {
            val tStart = SystemClock.elapsedRealtime()
            persistCurrentSession()

            // Prefer verified local offline copy first (never resolves online for valid downloads).
            val explicitLocal = track.localPath?.let { path ->
                if (path.startsWith("content://")) path
                else File(path).takeIf { it.isFile }?.let { Uri.fromFile(it).toString() }
            }
            val managedLocal = if (explicitLocal == null) {
                MusicDownloadEngine.localFileForTrack(context, track.stableKey)
            } else null

            if (explicitLocal != null || managedLocal != null) {
                val dlMeta = MovieDatabase.getDatabase(context).musicDao().getDownload(track.stableKey)
                val qualityText = when {
                    dlMeta != null && dlMeta.bitrateKbps > 0 -> "Offline · ${dlMeta.bitrateKbps} kbps · ${dlMeta.format.uppercase()}"
                    track.source == MusicSource.LOCAL -> "Offline library"
                    else -> "Offline"
                }
                activePlaybackBitrate = dlMeta?.bitrateKbps ?: 0
                val validLocalArt = dlMeta?.validArtworkLocalFile()
                val offlineArt = validLocalArt?.let { Uri.fromFile(it).toString() }
                val updated = if (offlineArt != null) track.copy(artworkUrl = offlineArt, localPath = managedLocal?.absolutePath ?: track.localPath)
                else track.copy(localPath = managedLocal?.absolutePath ?: track.localPath)
                if (_currentTrack.value?.stableKey == track.stableKey) _currentTrack.value = updated
                val playUri = explicitLocal ?: Uri.fromFile(managedLocal!!).toString()
                val art = MusicArtworkCache.cachedPayload(context, updated.artworkUrl, validLocalArt?.absolutePath)
                playUriInternal(
                    context, updated, playUri, isLocalFile = true, bitrateLabel = qualityText,
                    startPosMs = resumeMs, artwork = art,
                    codec = dlMeta?.format?.uppercase().orEmpty(),
                    kbps = dlMeta?.bitrateKbps ?: 0,
                    sourceLabel = "Offline file"
                )
                if (!track.isPodcast) launch { loadLyricsForTrack(track) }
                // Early preload will run shortly after local playback stabilizes (PreloadPolicy).
                return@launch
            }

            if (track.isUnavailable) {
                exhausted(context, track, track.unavailableReason.ifBlank { "Track unavailable" })
                return@launch
            }

            if (track.isPodcast) {
                val streamUrl = track.streamUrl
                if (streamUrl.isNullOrBlank()) {
                    _isBuffering.value = false
                    _playbackStatusText.value = ""
                    _errorMessage.value = "Episode audio is unavailable for this episode."
                    return@launch
                }
                val art = MusicArtworkCache.cachedPayload(context, track.artworkUrl)
                playUriInternal(
                    context, track, streamUrl, isLocalFile = false, bitrateLabel = "Podcast episode",
                    startPosMs = resumeMs, artwork = art, sourceLabel = "Podcast"
                )
                launch {
                    val fresh = runCatching { MusicArtworkCache.ensureCached(context, track.artworkUrl) }.getOrNull()
                    if (fresh != null) attachArtworkToCurrentItem(track, fresh)
                }
                return@launch
            }

            if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) {
                _isBuffering.value = false
                _playbackStatusText.value = ""
                _errorMessage.value = "Offline Only mode is on. Choose a downloaded song or turn off Offline Only."
                return@launch
            }

            launch { loadLyricsForTrack(track) }

            val cachedArt = MusicArtworkCache.cachedPayload(context, track.artworkUrl, isRadio = track.isRadioStream)
            val artDeferred = async(Dispatchers.IO) {
                if (cachedArt != null) MusicArtworkCache.prepareForSession(cachedArt)
                else runCatching { MusicArtworkCache.ensureCached(context, track.artworkUrl, isRadio = track.isRadioStream) }.getOrNull()
            }

            val enabled = MusicPreferences.enabledSources
            val hasOnlineSource = MusicSource.JIOSAAVN.id in enabled || MusicSource.YTMUSIC.id in enabled
            if (!hasOnlineSource) {
                _isBuffering.value = false
                _playbackStatusText.value = ""
                _errorMessage.value = "Sources are off. Turn on JioSaavn or YouTube Music in Sources to stream."
                return@launch
            }

            // Promote preloaded stream if fresh, not near expiry, and share its attempt budget.
            val cachedPreload = preloadCache.remove(track.stableKey)
                ?.takeIf {
                    SystemClock.elapsedRealtime() - it.createdAtMs < PRELOAD_TTL_MS &&
                        !YouTubeMediaTransport.isNearExpiry(it.resolved.url)
                }
            val resolved: ResolvedMusicStream? = if (cachedPreload != null) {
                activeBudget = cachedPreload.budgetUsed
                cachedPreload.resolved
            } else {
                MusicSourceResolver.resolve(
                    track = track,
                    preferredKbps = activeQualitySteps.firstOrNull() ?: 160,
                    enabledSourceIds = enabled,
                    qualitySteps = activeQualitySteps,
                    budget = activeBudget,
                    allowRetries = true
                )
            }

            if (!isActive || _currentTrack.value?.stableKey != track.stableKey) return@launch

            if (resolved == null) {
                Log.i(TAG, "Resolve failed track=${track.id} in ${SystemClock.elapsedRealtime() - tStart}ms")
                exhausted(context, track)
                return@launch
            }

            activePlaybackBitrate = resolved.actualKbps ?: 0
            Log.i(TAG, "Resolved track=${track.id} src=${resolved.source.id} ${resolved.actualKbps ?: 0}kbps in ${SystemClock.elapsedRealtime() - tStart}ms")
            val playTrack = MusicMatching.enrichMetadata(track, resolved.matchedTrack).copy(
                canonicalRecordingId = resolved.canonicalRecordingId,
                playbackProvider = resolved.source,
                playbackId = resolved.playbackId,
                supports320 = track.supports320 || (resolved.source == MusicSource.JIOSAAVN && resolved.actualKbps == 320)
            )
            if (playTrack != track) {
                _currentTrack.value = playTrack
                val curList = _queue.value.toMutableList()
                val ci = _currentIndex.value
                if (ci in curList.indices && curList[ci].track.stableKey == playTrack.stableKey) {
                    curList[ci] = curList[ci].copy(track = playTrack)
                    _queue.value = curList
                }
            }

            val initialArt = cachedArt
                ?: MusicArtworkCache.cachedPayload(context, playTrack.artworkUrl, isRadio = playTrack.isRadioStream)
            playUriInternal(
                context, playTrack, resolved.url, isLocalFile = false, bitrateLabel = resolved.label,
                startPosMs = resumeMs, artwork = initialArt,
                codec = resolved.codec, kbps = resolved.actualKbps ?: 0,
                sourceLabel = resolved.source.displayName
            )
            maybePrefillAutoplay(context)
            recordDiag("playing_src=${resolved.source.id}_gap=${SystemClock.elapsedRealtime() - trackStartElapsedMs}ms")
            launch {
                val freshArt = runCatching { artDeferred.await() }.getOrNull()
                    ?: if (playTrack.artworkUrl.isNotBlank() && playTrack.artworkUrl != track.artworkUrl) {
                        runCatching { MusicArtworkCache.ensureCached(context, playTrack.artworkUrl) }.getOrNull()
                    } else null
                if (freshArt != null) attachArtworkToCurrentItem(playTrack, freshArt)
            }
        }
    }

    /**
     * Issue 28: Early silent next-track preload honoring shuffle, repeat-all,
     * hidden tracks, Offline Only, local downloads, and shared attempt budgets.
     */
    private fun preloadNext(context: Context, currentIndex: Int) {
        if (!MusicPreferences.preloadNextEnabled) return
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) return
        preloadJob?.cancel()
        preloadJob = null

        val nextIdx = nextPlayableIndex(currentIndex) ?: return
        if (nextIdx == currentIndex) return
        val next = _queue.value.getOrNull(nextIdx)?.track ?: return
        if (next.isRadioStream || next.isPodcast || next.isUnavailable) return
        if (!next.localPath.isNullOrBlank()) return
        val enabled = MusicPreferences.enabledSources
        val jioOn = MusicSource.JIOSAAVN.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
        val ytOn = MusicSource.YTMUSIC.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
        if (!jioOn && !ytOn) return

        val existing = preloadCache[next.stableKey]
        if (existing != null &&
            SystemClock.elapsedRealtime() - existing.createdAtMs < PRELOAD_TTL_MS &&
            !YouTubeMediaTransport.isNearExpiry(existing.resolved.url)
        ) return

        val revision = queueRevision
        val steps = buildQualitySteps()
        val budget = ResolveAttemptBudget()
        preloadJob = scope.launch {
            launch(Dispatchers.IO) {
                runCatching { MusicArtworkCache.ensureCached(context, next.artworkUrl) }
            }
            val localFile = safeSuspendCall {
                MusicDownloadEngine.localFileForTrack(context, next.stableKey)
            }
            if (localFile != null) return@launch
            val resolved = safeSuspendCall {
                MusicSourceResolver.resolve(
                    track = next,
                    preferredKbps = steps.firstOrNull() ?: 160,
                    enabledSourceIds = enabled,
                    qualitySteps = steps,
                    budget = budget,
                    allowRetries = false
                )
            } ?: return@launch
            if (queueRevision == revision) {
                preloadCache[next.stableKey] = PreloadedStream(resolved, SystemClock.elapsedRealtime(), budget)
                val elapsed = if (preloadStartElapsedMs > 0L) SystemClock.elapsedRealtime() - preloadStartElapsedMs else -1L
                val curPos = _positionMs.value
                val curDur = _durationMs.value
                val readyPct = if (curDur > 0L) ((curPos * 100L) / curDur).toInt() else -1
                recordDiag("preload_ready_ms=${elapsed}_at_pct=${readyPct}_id=${next.id.take(8)}")
            }
        }
    }

    private fun maybePrefillAutoplay(context: Context, force: Boolean = false) {
        val cur = _currentTrack.value ?: return
        if (cur.isRadioStream || cur.isPodcast) return
        if (MusicPreferences.catalogChoice == MusicCatalogChoice.OFFLINE) return
        val enabled = MusicPreferences.enabledSources
        val jioOn = MusicSource.JIOSAAVN.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.JIOSAAVN)
        val ytOn = MusicSource.YTMUSIC.id in enabled && MusicPreferences.isSourceEnabled(MusicSource.YTMUSIC)
        val hasDiscovery = jioOn || ytOn
        val generatedAhead = AutoQueuePlanner.generatedUpcomingCount(_queue.value, _currentIndex.value, generatedHistory)
        if (!AutoQueuePlanner.shouldRefill(
                autoplayEnabled = _effectiveAutoQueueEnabled.value,
                repeatMode = _repeatMode.value,
                queueSize = _queue.value.size,
                currentIndex = _currentIndex.value,
                isRadio = cur.isRadioStream,
                inFlight = autoplayJob?.isActive == true,
                generatedAhead = generatedAhead,
                hasEnabledDiscoverySource = hasDiscovery,
                online = isOnline(context),
                force = force,
                offlineSession = _isOfflineSession.value
            )
        ) return

        val snapRevision = queueRevision
        val seedGuard = "rev:$snapRevision:${cur.stableKey}:${if (force) "end" else "pre"}"
        if (generatedSeedGuard == seedGuard) return
        generatedSeedGuard = seedGuard
        val seed = cur

        autoplayJob = scope.launch {
            val candidates = fetchAutoQueueCandidates(seed)
            if (queueRevision != snapRevision || !_effectiveAutoQueueEnabled.value) return@launch
            if (_repeatMode.value != MusicRepeatMode.OFF) return@launch
            val hidden = MusicHiddenTracksStore.blockedKeysForPlanner()
            val exclusion = _queue.value.map { it.track.stableKey }.toSet() + recentlyPlayedKeys + hidden
            val additions = AutoQueuePlanner.selectNewTracks(
                candidates = candidates,
                exclusionKeys = exclusion,
                generatedHistory = generatedHistory,
                limit = AutoQueuePlanner.MAX_BATCH
            )
            if (additions.isEmpty()) return@launch
            additions.forEach {
                generatedHistory.add(it.stableKey)
                generatedHistory.add(AutoQueuePlanner.recordingIdentity(it))
            }
            while (generatedHistory.size > MAX_GENERATED_HISTORY) {
                generatedHistory.remove(generatedHistory.first())
            }
            _queue.value = AutoQueuePlanner.mergeGenerated(_queue.value, queueManager.wrapAll(additions))
            persistCurrentSession()
            if (force) preloadNext(context, _currentIndex.value)
        }
    }

    private fun buildMediaItem(
        track: MusicTrack,
        uri: String,
        artwork: MusicArtworkCache.Payload?
    ): MediaItem {
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album.ifBlank { _playingFromLabel.value })
            .setIsBrowsable(false)
            .setIsPlayable(true)
        // System UI cannot open a private cache file. Once the bounded cover is
        // available, publish those bytes as the single source of session artwork.
        val artworkBytes = artwork?.bytes?.takeIf { it.isNotEmpty() }
        val localArtUri: Uri? = when {
            !artwork?.fileUri.isNullOrBlank() -> Uri.parse(artwork?.fileUri)
            track.artworkUrl.startsWith("file://") -> {
                val f = runCatching { Uri.parse(track.artworkUrl).path }.getOrNull()?.let { File(it) }
                if (f != null && f.isFile && f.length() > 128L) Uri.parse(track.artworkUrl) else null
            }
            track.artworkUrl.startsWith("content://") || track.artworkUrl.startsWith("android.resource://") ->
                Uri.parse(track.artworkUrl)
            else -> null
        }
        if (artworkBytes != null) {
            metadataBuilder.setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        } else if (localArtUri != null) {
            metadataBuilder.setArtworkUri(localArtUri)
        } else {
            val remoteCandidate = MusicArtworkUrls.playbackCandidates(track.artworkUrl, isRadio = track.isRadioStream)
                .firstOrNull()
            if (!remoteCandidate.isNullOrBlank()) {
                metadataBuilder.setArtworkUri(Uri.parse(remoteCandidate))
            }
        }
        val builder = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(track.stableKey)
            .setMediaMetadata(metadataBuilder.build())
        if (YouTubeMediaTransport.isHlsUrl(uri)) {
            builder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        }
        return builder.build()
    }

    private fun playUriInternal(
        context: Context,
        track: MusicTrack,
        uri: String,
        isLocalFile: Boolean,
        bitrateLabel: String,
        startPosMs: Long = 0L,
        artwork: MusicArtworkCache.Payload? = null,
        codec: String = "",
        kbps: Int = 0,
        sourceLabel: String = "",
        playWhenReady: Boolean = true
    ) {
        ensureDecks(context)
        val player = activeDeck!!.player
        val previousArtMeta = player.currentMediaItem
            ?.takeIf { it.mediaId == track.stableKey }
            ?.mediaMetadata
        var item = buildMediaItem(track, uri, artwork)
        if (artwork == null && previousArtMeta != null) {
            val meta = item.mediaMetadata.buildUpon()
            val previousBytes = previousArtMeta.artworkData
            if (previousBytes != null && previousBytes.isNotEmpty()) {
                meta.setArtworkUri(null).setArtworkData(previousBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            } else {
                previousArtMeta.artworkUri?.let { meta.setArtworkUri(it) }
            }
            item = item.buildUpon().setMediaMetadata(meta.build()).build()
        }
        _isPlayingOfflineFile.value = isLocalFile
        _activeBitrateLabel.value = bitrateLabel
        _activeCodecLabel.value = codec
        _activeBitrateKbps.value = kbps
        _activePlaybackSource.value = sourceLabel
        currentPlaybackGain = 1f
        player.volume = (1f * sleepGainMultiplier).coerceIn(0f, 1f)
        player.setMediaItem(item, startPosMs.coerceAtLeast(0L))
        val targetSpeed = if (track.isPodcast) currentPodcastSpeed else 1f
        runCatching { player.playbackParameters = PlaybackParameters(targetSpeed) }
        MusicAudioEffects.attachToSession(
            sessionId = player.audioSessionId,
            currentBitrateKbps = kbps,
            requestedHigh = MusicPreferences.streamingQuality in setOf(MusicStreamQuality.AUTO, MusicStreamQuality.HIGH)
        )
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    private fun attachArtworkToCurrentItem(track: MusicTrack, artwork: MusicArtworkCache.Payload) {
        val player = activeDeck?.player ?: return
        if (_currentTrack.value?.stableKey != track.stableKey) return
        val item = player.currentMediaItem ?: return
        if (item.mediaId != track.stableKey) return
        val currentMeta = item.mediaMetadata
        val bytes = artwork.bytes?.takeIf { it.isNotEmpty() }
        val fileUri = artwork.fileUri?.takeIf { it.isNotBlank() }
        if (bytes == null && fileUri == null) return
        val metaBuilder = currentMeta.buildUpon()
        if (bytes != null) {
            metaBuilder.setArtworkUri(null).setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        } else if (fileUri != null && currentMeta.artworkData == null) {
            metaBuilder.setArtworkUri(Uri.parse(fileUri))
        }
        val newMeta = metaBuilder.build()
        if (newMeta == currentMeta) return
        val index = player.currentMediaItemIndex
        if (index < 0) return
        val updatedItem = item.buildUpon().setMediaMetadata(newMeta).build()
        runCatching { player.replaceMediaItem(index, updatedItem) }
            .onFailure { Log.w(TAG, "Artwork metadata update failed: ${it.message}") }
    }

    private suspend fun loadLyricsForTrack(track: MusicTrack) {
        _isLyricsLoading.value = true
        _lyrics.value = null
        val result = try {
            var found = LrcLibClient.fetchLyrics(track.title, track.artist, track.durationSec)
            if (found == null && track.source == MusicSource.JIOSAAVN && track.hasLyrics) {
                found = JioSaavnNetworkClient.getLyrics(track.lyricsId ?: track.id)
            }
            found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (_currentTrack.value?.stableKey == track.stableKey) {
            _lyrics.value = result
            _isLyricsLoading.value = false
        }
    }

    fun retryCurrent(context: Context) {
        val cur = _currentTrack.value ?: return
        failedSongKeys.clear()
        if (cur.isRadioStream && !cur.radioStationUuid.isNullOrBlank()) {
            val station = _radioContext.value.firstOrNull { it.stationUuid == cur.radioStationUuid }
                ?: RadioStation(
                    stationUuid = cur.radioStationUuid,
                    name = cur.title,
                    streamUrl = cur.streamUrl.orEmpty(),
                    urlResolved = cur.streamUrl.orEmpty(),
                    favicon = cur.artworkUrl,
                    country = cur.radioCountry,
                    language = cur.radioLanguage,
                    tags = cur.radioTags,
                    homepage = cur.radioHomepage,
                    codec = _activeCodecLabel.value,
                    bitrate = _activeBitrateKbps.value
                )
            val stations = _radioContext.value.ifEmpty { listOf(station) }
            playStation(context, station, stations)
        } else {
            if (cur.playbackProvider == MusicSource.YTMUSIC && _errorMessage.value != null) {
                pendingResumeTrackKey = cur.stableKey
                pendingResumePositionMs = _positionMs.value.coerceAtLeast(0L)
            }
            startPlayingIndex(context.applicationContext, _currentIndex.value)
        }
    }

    fun togglePlayPause(context: Context) {
        val player = activeDeck?.player
        if (player == null || player.mediaItemCount == 0) {
            if (_currentTrack.value == null) return
            startPlayingIndex(context.applicationContext, _currentIndex.value)
            return
        }
        if (player.isPlaying) {
            player.pause()
        } else {
            sleepGainMultiplier = 1f
            currentPlaybackGain = 1f
            player.volume = 1f
            player.play()
        }
    }

    fun pauseForCinemaPlayback() {
        cancelPendingSongRadio()
        cancelCrossfade(restoreVolume = true)
        resolveJob?.cancel()
        activeDeck?.player?.let {
            if (it.isPlaying || it.playWhenReady) it.pause()
        }
    }

    fun seekTo(ms: Long) {
        if (_currentTrack.value?.isRadioStream == true) return
        val target = ms.coerceAtLeast(0L)
        cancelCrossfade(restoreVolume = true)
        val p = activeDeck?.player
        if (p == null || p.mediaItemCount == 0) {
            pendingResumePositionMs = target
            pendingResumeTrackKey = _currentTrack.value?.stableKey
        }
        p?.seekTo(target)
        _positionMs.value = target
    }

    fun seekBy(deltaMs: Long) {
        if (_currentTrack.value?.isRadioStream == true) return
        cancelCrossfade(restoreVolume = true)
        val p = activeDeck?.player
        if (p == null || p.mediaItemCount == 0) {
            val cur = _currentTrack.value ?: return
            val base = if (pendingResumeTrackKey == cur.stableKey) pendingResumePositionMs else _positionMs.value
            val target = (base + deltaMs).coerceAtLeast(0L)
            pendingResumePositionMs = target
            pendingResumeTrackKey = cur.stableKey
            _positionMs.value = target
            return
        }
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
        _positionMs.value = target
    }

    fun skipNext(context: Context) {
        if (_currentTrack.value?.isRadioStream == true) return
        failedSongKeys.clear()
        cancelCrossfade(restoreVolume = true)
        val next = nextPlayableIndex(_currentIndex.value) ?: return
        startPlayingIndex(context.applicationContext, next)
    }

    fun skipPrevious(context: Context) {
        if (_currentTrack.value?.isRadioStream == true) return
        cancelCrossfade(restoreVolume = true)
        val p = activeDeck?.player
        if (p != null && p.currentPosition > PREVIOUS_RESTART_MS) {
            p.seekTo(0L)
            _positionMs.value = 0L
            return
        }
        val prev = MusicQueueManager.previousIndex(_currentIndex.value, _queue.value.size, _repeatMode.value) ?: return
        failedSongKeys.clear()
        startPlayingIndex(context.applicationContext, prev)
    }

    fun skipNextStation(context: Context) = skipStation(context.applicationContext, 1)
    fun skipPreviousStation(context: Context) = skipStation(context.applicationContext, -1)

    private fun skipStation(ctx: Context, direction: Int) {
        val current = _currentTrack.value ?: return
        if (!current.isRadioStream) return
        val stations = _radioContext.value
        if (stations.size < 2) return
        val uuid = current.radioStationUuid
        val idx = stations.indexOfFirst { uuid != null && it.stationUuid == uuid }
        val targetIndex = ((idx + direction) % stations.size + stations.size) % stations.size
        val target = stations[targetIndex]
        if (target.stationUuid == uuid) return
        playStation(ctx, target, stations)
    }

    private fun handleTrackEnded() {
        val ctx = appContext ?: return
        if (_sleepEndOfTrack.value) {
            _sleepEndOfTrack.value = false
            _isPlaying.value = false
            sleepGainMultiplier = 1f
            activeDeck?.player?.pause()
            activeDeck?.player?.volume = 1f
            return
        }
        if (_currentTrack.value?.isPodcast == true) {
            val next = _currentIndex.value + 1
            if (next in _queue.value.indices) {
                startPlayingIndex(ctx, next)
            } else {
                _isPlaying.value = false
                _isBuffering.value = false
                _playbackStatusText.value = "End of podcast"
                activeDeck?.player?.pause()
            }
            return
        }
        when (_repeatMode.value) {
            MusicRepeatMode.ONE -> {
                activeDeck?.player?.seekTo(0L)
                _positionMs.value = 0L
                activeDeck?.player?.play()
            }
            else -> {
                val next = nextPlayableIndex(_currentIndex.value)
                if (next != null && next != _currentIndex.value) {
                    startPlayingIndex(ctx, next)
                    return
                }
                if (_repeatMode.value == MusicRepeatMode.OFF && _effectiveAutoQueueEnabled.value) {
                    val snapRevision = queueRevision
                    val endedKey = _currentTrack.value?.stableKey
                    scope.launch {
                        val pending = autoplayJob
                        if (pending != null && pending.isActive) pending.join()
                        if (queueRevision != snapRevision) return@launch
                        var nextIdx = nextPlayableIndex(_currentIndex.value)
                        if (nextIdx == null) {
                            maybePrefillAutoplay(ctx, force = true)
                            val job = autoplayJob
                            if (job != null && job.isActive) job.join()
                            if (queueRevision != snapRevision || _currentTrack.value?.stableKey != endedKey) return@launch
                            nextIdx = nextPlayableIndex(_currentIndex.value)
                        }
                        if (nextIdx != null && nextIdx != _currentIndex.value) {
                            startPlayingIndex(ctx, nextIdx)
                        } else {
                            _isPlaying.value = false
                            _isBuffering.value = false
                            _playbackStatusText.value = "End of queue"
                        }
                    }
                } else {
                    _isPlaying.value = false
                }
            }
        }
    }

    fun toggleShuffle() {
        _shuffleEnabled.value = !_shuffleEnabled.value
        preloadJob?.cancel()
        preloadCache.clear()
        preloadTriggeredForKey = null
        cancelCrossfade(restoreVolume = true)
        persistCurrentSession()
        appContext?.let { preloadNext(it, _currentIndex.value) }
    }

    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            MusicRepeatMode.OFF -> MusicRepeatMode.ALL
            MusicRepeatMode.ALL -> MusicRepeatMode.ONE
            MusicRepeatMode.ONE -> MusicRepeatMode.OFF
        }
        preloadJob?.cancel()
        preloadCache.clear()
        preloadTriggeredForKey = null
        cancelCrossfade(restoreVolume = true)
        persistCurrentSession()
        appContext?.let { preloadNext(it, _currentIndex.value) }
    }

    /** Issue 27: Fourth queue pill short tap cycles Off -> 30m -> 1h -> 2h -> 3h -> Off. */
    fun cycleSleepTimerPill() {
        val remMin = _sleepRemainingMs.value?.let { (it / 60_000L).toInt() } ?: 0
        val nextMin = when {
            _sleepEndOfTrack.value -> 0
            remMin <= 0 -> 30
            remMin <= 30 -> 60
            remMin <= 60 -> 120
            remMin <= 120 -> 180
            else -> 0
        }
        if (nextMin == 0) cancelSleepTimer() else setSleepTimerMinutes(nextMin)
    }

    fun setSleepTimerMinutes(minutes: Int) {
        val safe = minutes.coerceIn(1, 720)
        cancelSleepTimer()
        val durMs = safe * 60_000L
        sleepEndElapsedMs = SystemClock.elapsedRealtime() + durMs
        _sleepEndEpochMs.value = System.currentTimeMillis() + durMs
        _sleepRemainingMs.value = durMs
        sleepJob = scope.launch {
            delay(durMs)
            sleepEndElapsedMs = null
            _sleepEndEpochMs.value = null
            _sleepRemainingMs.value = null
            sleepGainMultiplier = 1f
            cancelCrossfade(restoreVolume = false)
            activeDeck?.player?.pause()
            activeDeck?.player?.volume = 1f
            _isPlaying.value = false
        }
    }

    fun setSleepTimerEndOfTrack() {
        cancelSleepTimer()
        if (_currentTrack.value?.isRadioStream == true) return
        _sleepEndOfTrack.value = true
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepEndElapsedMs = null
        _sleepEndEpochMs.value = null
        _sleepRemainingMs.value = null
        _sleepEndOfTrack.value = false
        sleepGainMultiplier = 1f
        if (crossfadeState == null) {
            activeDeck?.player?.volume = currentPlaybackGain.coerceIn(0f, 1f)
        }
    }

    fun stop(context: Context) {
        cancelPendingSongRadio()
        cancelCrossfade(restoreVolume = true)
        resolveJob?.cancel()
        autoplayJob?.cancel()
        autoplayJob = null
        preloadJob?.cancel()
        preloadCache.clear()
        preloadTriggeredForKey = null
        generatedSeedGuard = null
        generatedHistory.clear()
        cancelSleepTimer()
        pendingResumePositionMs = 0L
        pendingResumeTrackKey = null
        VocalRemoverState.resetBypass()
        activeDeck?.player?.let {
            it.pause()
            it.stop()
            it.clearMediaItems()
            it.volume = 1f
        }
        standbyDeck?.player?.let {
            it.pause()
            it.stop()
            it.clearMediaItems()
            it.volume = 0f
        }
        _isPlaying.value = false
        _isBuffering.value = false
        _playbackStatusText.value = ""
        _currentTrack.value = null
        _positionMs.value = 0L
        _durationMs.value = 0L
        _lyrics.value = null
        _isLyricsLoading.value = false
        _errorMessage.value = null
        _activeBitrateLabel.value = ""
        _activeCodecLabel.value = ""
        _activeBitrateKbps.value = 0
        _activePlaybackSource.value = ""
        _isOfflineSession.value = false
        syncEffectiveAutoQueue()
        MusicPreferences.clearLastTrack()
    }
}
