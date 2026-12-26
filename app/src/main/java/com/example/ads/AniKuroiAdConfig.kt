package com.example.ads

/**
 * Central Unity Ads configuration for AniKuroi.
 *
 * Keep placement IDs and playback policy here so dashboard changes do not
 * require editing the shared player UI.
 */
object AniKuroiAdConfig {
    const val GAME_ID = "800539693"
    const val INTERSTITIAL_PLACEMENT_ID = "BP_Interstitial_Android"
    const val REWARDED_PLACEMENT_ID = "BP_Rewarded_Android"
    const val BANNER_PLACEMENT_ID = "BP_Banner_Android"

    // Production ads. Enable test mode only while using Unity's test inventory.
    const val TEST_MODE = false
    const val ADS_ENABLED = true
    const val PRE_ROLL_ENABLED = true
    const val MID_ROLL_ENABLED = true

    // Movies receive one mid-roll opportunity every 30 minutes.
    const val MID_ROLL_INTERVAL_MS = 30L * 60L * 1000L

    // Fail open if an ad request never returns. The ad-show timeout is a last resort.
    const val LOAD_TIMEOUT_MS = 10_000L
    const val SHOW_TIMEOUT_MS = 45_000L

    /**
     * Parses display runtimes such as "2h 30m", "150 min", "2 hr", or
     * "01:45:30" into milliseconds. A bare numeric value is treated as minutes,
     * matching MovieSubjectAdapter's normalization of API runtime values.
     */
    fun parseRuntimeMs(runtime: String?): Long {
        val value = runtime?.trim()?.lowercase().orEmpty()
        if (value.isBlank() || value == "not available" || value == "n/a") return 0L

        val hours = Regex("(\\d+)\\s*(?:hours?|hrs?|h)\\b").find(value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val minutes = Regex("(\\d+)\\s*(?:minutes?|mins?|m)\\b").find(value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val seconds = Regex("(\\d+)\\s*(?:seconds?|secs?|s)\\b").find(value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (hours > 0L || minutes > 0L || seconds > 0L) {
            return (hours * 3_600_000L) + (minutes * 60_000L) + (seconds * 1_000L)
        }

        val clockParts = value.split(":")
        if (clockParts.size == 3 && clockParts.all { it.trim().toLongOrNull() != null }) {
            val h = clockParts[0].trim().toLongOrNull() ?: 0L
            val m = clockParts[1].trim().toLongOrNull() ?: 0L
            val sec = clockParts[2].trim().toLongOrNull() ?: 0L
            return (h * 3_600_000L) + (m * 60_000L) + (sec * 1_000L)
        }

        val numericMinutes = value.toLongOrNull()
        return if (numericMinutes != null && numericMinutes > 0L) numericMinutes * 60_000L else 0L
    }

    /**
     * Use detail metadata as the movie's schedule reference when the stream
     * duration is unavailable or materially shorter (e.g. a 15-minute preview
     * for a 2h 30m title). This value is for ad scheduling/marker placement only;
     * callers must keep ExoPlayer's duration for seeking and playback.
     */
    fun effectiveMovieDurationMs(reportedDurationMs: Long, metadataRuntimeMs: Long): Long {
        // A positive ExoPlayer duration always defines the real timeline. Detail
        // metadata is only a fallback while the player has no usable duration.
        if (reportedDurationMs > 0L) return reportedDurationMs
        return metadataRuntimeMs.coerceAtLeast(0L)
    }

    fun midRollMarkers(durationMs: Long, isEpisode: Boolean = false): List<Long> {
        if (!ADS_ENABLED || !MID_ROLL_ENABLED) return emptyList()
        // Episodes keep their existing single midpoint marker rule.
        if (isEpisode) {
            if (durationMs <= 1L) return emptyList()
            return listOf(durationMs / 2L).filter { it > 0L && it < durationMs }
        }

        if (MID_ROLL_INTERVAL_MS <= 0L) return emptyList()

        // With a known duration, only show/schedule markers that fall inside
        // the actual timeline. A 15-minute preview must not display a 30-minute
        // marker or borrow a longer runtime from DetailScreen.
        if (durationMs <= MID_ROLL_INTERVAL_MS) return emptyList()

        val markers = mutableListOf<Long>()
        var marker = MID_ROLL_INTERVAL_MS
        while (marker < durationMs) {
            markers += marker
            if (Long.MAX_VALUE - marker < MID_ROLL_INTERVAL_MS) break
            marker += MID_ROLL_INTERVAL_MS
        }
        return markers
    }
}
