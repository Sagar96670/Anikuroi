package com.example.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unity Ads integration with bounded load/show waits. Every failure path returns
 * control to the caller so a video session can continue.
 */
object UnityAdsController {
    private const val TAG = "AniKuroiUnityAds"
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var initializationRequested = false

    fun initialize(applicationContext: Context) {
        if (!AniKuroiAdConfig.ADS_ENABLED || AniKuroiAdConfig.GAME_ID.isBlank()) return
        if (UnityAds.isInitialized || initializationRequested) return

        synchronized(this) {
            if (UnityAds.isInitialized || initializationRequested) return
            initializationRequested = true
        }

        try {
            UnityAds.initialize(
                applicationContext.applicationContext,
                AniKuroiAdConfig.GAME_ID,
                AniKuroiAdConfig.TEST_MODE,
                object : IUnityAdsInitializationListener {
                    override fun onInitializationComplete() {
                        Log.i(TAG, "Unity Ads initialized successfully")
                    }

                    override fun onInitializationFailed(
                        error: UnityAds.UnityAdsInitializationError,
                        message: String
                    ) {
                        initializationRequested = false
                        Log.w(TAG, "Unity Ads initialization failed: $error - $message")
                    }
                }
            )
        } catch (error: Throwable) {
            initializationRequested = false
            Log.w(TAG, "Unity Ads initialization unavailable", error)
        }
    }

    /**
     * Loads first, then pauses only when an ad is ready to be shown.
     * onFinished is guaranteed to run once, including timeout/error paths.
     */
    fun showInterstitial(
        activity: Activity,
        placementId: String = AniKuroiAdConfig.INTERSTITIAL_PLACEMENT_ID,
        onAdStarted: () -> Unit = {},
        onFinished: () -> Unit
    ) {
        if (!AniKuroiAdConfig.ADS_ENABLED || activity.isFinishing || activity.isDestroyed) {
            finishOnMain(onFinished)
            return
        }

        initialize(activity.applicationContext)
        val completed = AtomicBoolean(false)
        val finished = {
            if (completed.compareAndSet(false, true)) finishOnMain(onFinished)
        }

        val loadTimeout = Runnable {
            Log.w(TAG, "Unity Ads load/init timed out for $placementId; continuing playback")
            finished()
        }
        mainHandler.postDelayed(loadTimeout, AniKuroiAdConfig.LOAD_TIMEOUT_MS)

        fun loadWhenReady() {
            if (completed.get()) return
            if (!UnityAds.isInitialized) {
                mainHandler.postDelayed({ loadWhenReady() }, 250L)
                return
            }

            try {
                UnityAds.load(placementId, object : IUnityAdsLoadListener {
                    override fun onUnityAdsAdLoaded(loadedPlacementId: String) {
                        if (completed.get()) return
                        mainHandler.removeCallbacks(loadTimeout)
                        if (activity.isFinishing || activity.isDestroyed) {
                            finished()
                            return
                        }

                        val showTimeout = Runnable {
                            Log.w(TAG, "Unity Ads show timed out for $loadedPlacementId; continuing playback")
                            finished()
                        }
                        mainHandler.postDelayed(showTimeout, AniKuroiAdConfig.SHOW_TIMEOUT_MS)

                        try {
                            onAdStarted()
                            UnityAds.show(
                                activity,
                                loadedPlacementId,
                                UnityAdsShowOptions(),
                                object : IUnityAdsShowListener {
                                    override fun onUnityAdsShowStart(placementId: String) {
                                        Log.d(TAG, "Unity ad started: $placementId")
                                    }

                                    override fun onUnityAdsShowClick(placementId: String) {
                                        Log.d(TAG, "Unity ad clicked: $placementId")
                                    }

                                    override fun onUnityAdsShowComplete(
                                        placementId: String,
                                        state: UnityAds.UnityAdsShowCompletionState
                                    ) {
                                        mainHandler.removeCallbacks(showTimeout)
                                        Log.d(TAG, "Unity ad completed: $placementId ($state)")
                                        finished()
                                    }

                                    override fun onUnityAdsShowFailure(
                                        placementId: String,
                                        error: UnityAds.UnityAdsShowError,
                                        message: String
                                    ) {
                                        mainHandler.removeCallbacks(showTimeout)
                                        Log.w(TAG, "Unity ad show failed: $placementId $error - $message")
                                        finished()
                                    }
                                }
                            )
                        } catch (error: Throwable) {
                            mainHandler.removeCallbacks(showTimeout)
                            Log.w(TAG, "Unity ad show threw; continuing playback", error)
                            finished()
                        }
                    }

                    override fun onUnityAdsFailedToLoad(
                        failedPlacementId: String,
                        error: UnityAds.UnityAdsLoadError,
                        message: String
                    ) {
                        mainHandler.removeCallbacks(loadTimeout)
                        Log.w(TAG, "Unity ad load failed: $failedPlacementId $error - $message")
                        finished()
                    }
                })
            } catch (error: Throwable) {
                mainHandler.removeCallbacks(loadTimeout)
                Log.w(TAG, "Unity ad load threw; continuing playback", error)
                finished()
            }
        }

        mainHandler.post { loadWhenReady() }
    }

    private fun finishOnMain(callback: () -> Unit) {
        val safeCallback = Runnable {
            runCatching { callback() }
                .onFailure { Log.e(TAG, "Ad completion callback failed; playback must remain fail-open", it) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) safeCallback.run()
        else mainHandler.post(safeCallback)
    }
}
