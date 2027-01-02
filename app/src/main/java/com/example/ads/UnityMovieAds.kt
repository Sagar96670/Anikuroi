package com.example.ads

import android.app.Activity
import android.content.Context
import android.util.Log
import com.unity3d.ads.InitializationConfiguration
import com.unity3d.ads.InitializationListener
import com.unity3d.ads.InterstitialAd
import com.unity3d.ads.InterstitialLoadListener
import com.unity3d.ads.InterstitialShowListener
import com.unity3d.ads.LoadConfiguration
import com.unity3d.ads.RewardedAd
import com.unity3d.ads.RewardedLoadListener
import com.unity3d.ads.RewardedShowListener
import com.unity3d.ads.ShowConfiguration
import com.unity3d.ads.ShowFinishState
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsError
import com.unity3d.ads.UnityAdsExperimental
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Movie-only full-screen video ad bridge.
 * No banner API or banner placement is referenced here.
 */
object UnityMovieAds {
    private const val TAG = "UnityMovieAds"
    private const val GAME_ID = "800539693"
    const val REWARDED_PLACEMENT = "BP_Rewarded_Android"
    const val INTERSTITIAL_PLACEMENT = "BP_Interstitial_Android"
    private const val LOAD_TIMEOUT_MS = 10_000L
    private const val SHOW_TIMEOUT_MS = 45_000L

    @Volatile private var initStarted = false

    @OptIn(UnityAdsExperimental::class)
    fun initialize(context: Context) {
        if (initStarted || UnityAds.isInitialized) return
        synchronized(this) {
            if (initStarted || UnityAds.isInitialized) return
            initStarted = true
            // Request contextual/non-behavioral ads; do not enable personalized targeting here.
            UnityAds.nonBehavioral = true
            val config = InitializationConfiguration.Builder(GAME_ID)
                .withTestMode(false)
                .build()
            UnityAds.initialize(config, InitializationListener { error ->
                if (error != null) Log.w(TAG, "Unity Ads init failed: ${error.message}")
                else Log.i(TAG, "Unity Ads initialized")
            })
        }
    }

    suspend fun showPreRoll(activity: Activity): Boolean {
        val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            suspendCancellableCoroutine<RewardedAd?> { continuation ->
                try {
                    val config = LoadConfiguration.Builder(REWARDED_PLACEMENT).build()
                    RewardedAd.load(config, RewardedLoadListener { ad, error ->
                        if (continuation.isActive) {
                            if (error != null) Log.w(TAG, "Rewarded load failed: ${error.message}")
                            continuation.resume(ad)
                        }
                    })
                } catch (t: Throwable) {
                    Log.w(TAG, "Rewarded load exception", t)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
        if (loaded == null) {
            Log.i(TAG, "Pre-roll fail-open: no fill, load error or timeout")
            return false
        }
        return showRewarded(activity, loaded)
    }

    suspend fun showMidRoll(activity: Activity): Boolean {
        val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            suspendCancellableCoroutine<InterstitialAd?> { continuation ->
                try {
                    val config = LoadConfiguration.Builder(INTERSTITIAL_PLACEMENT).build()
                    InterstitialAd.load(config, InterstitialLoadListener { ad, error ->
                        if (continuation.isActive) {
                            if (error != null) Log.w(TAG, "Interstitial load failed: ${error.message}")
                            continuation.resume(ad)
                        }
                    })
                } catch (t: Throwable) {
                    Log.w(TAG, "Interstitial load exception", t)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
        if (loaded == null) {
            Log.i(TAG, "Mid-roll fail-open: no fill, load error or timeout")
            return false
        }
        return showInterstitial(activity, loaded)
    }

    private suspend fun showRewarded(activity: Activity, ad: RewardedAd): Boolean =
        withTimeoutOrNull(SHOW_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                try {
                    ad.show(ShowConfiguration.Builder().build(), object : RewardedShowListener {
                        override fun onStarted(unityAd: RewardedAd) {}
                        override fun onClicked(unityAd: RewardedAd) {}
                        override fun onCompleted(unityAd: RewardedAd, state: ShowFinishState) {
                            if (continuation.isActive) continuation.resume(true)
                        }
                        override fun onFailed(unityAd: RewardedAd, error: UnityAdsError) {
                            Log.w(TAG, "Rewarded show failed: ${error.message}")
                            if (continuation.isActive) continuation.resume(false)
                        }
                        override fun onRewarded(unityAd: RewardedAd) {}
                    })
                } catch (t: Throwable) {
                    Log.w(TAG, "Rewarded show exception", t)
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        } ?: false

    private suspend fun showInterstitial(activity: Activity, ad: InterstitialAd): Boolean =
        withTimeoutOrNull(SHOW_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                try {
                    ad.show(ShowConfiguration.Builder().build(), object : InterstitialShowListener {
                        override fun onStarted(unityAd: InterstitialAd) {}
                        override fun onClicked(unityAd: InterstitialAd) {}
                        override fun onCompleted(unityAd: InterstitialAd, state: ShowFinishState) {
                            if (continuation.isActive) continuation.resume(true)
                        }
                        override fun onFailed(unityAd: InterstitialAd, error: UnityAdsError) {
                            Log.w(TAG, "Interstitial show failed: ${error.message}")
                            if (continuation.isActive) continuation.resume(false)
                        }
                    })
                } catch (t: Throwable) {
                    Log.w(TAG, "Interstitial show exception", t)
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        } ?: false
}
