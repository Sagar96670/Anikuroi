package com.example.music

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.data.model.BassMode
import com.example.data.model.CustomMusicProvider
import com.example.data.model.EnhancementMode
import com.example.data.model.MusicAudioQuality
import com.example.data.model.MusicCatalogChoice
import com.example.data.model.MusicSource
import com.example.data.model.MusicStreamQuality
import org.json.JSONArray
import org.json.JSONObject

object MusicPreferences {
    private const val PREFS_NAME = "cinemusic_prefs"
    private const val KEY_LANGUAGES = "music_languages"
    private const val KEY_STREAM_QUALITY = "music_stream_quality"
    private const val KEY_DOWNLOAD_QUALITY = "music_download_quality"
    private const val KEY_DOWNLOAD_REMEMBERED = "music_download_remembered"
    private const val KEY_WIFI_ONLY_DOWNLOAD = "music_wifi_only_download"
    private const val KEY_SMART_DOWNLOAD_LIKED = "music_smart_download_liked"
    private const val KEY_YT_RESULTS_FIRST = "music_yt_results_first"
    private const val KEY_CATALOG_CHOICE = "music_catalog_choice"
    private const val KEY_ENABLED_SOURCES = "music_enabled_sources"
    private const val KEY_CUSTOM_PROVIDERS = "music_custom_providers"
    private const val KEY_AUTOPLAY = "music_autoplay_enabled"
    private const val KEY_PRELOAD_NEXT = "music_preload_next"
    private const val KEY_RESUME_QUEUE = "music_resume_queue"
    private const val KEY_CROSSFADE_SECONDS = "music_crossfade_seconds"
    private const val KEY_SHOW_BEST_PART = "music_show_best_part"
    private const val KEY_RADIO_COUNTRY = "radio_country_code"
    private const val KEY_RADIO_COUNTRY_NAME = "radio_country_name"
    private const val KEY_RADIO_STATE_LEGACY = "radio_state"
    private const val KEY_LAST_TRACK_JSON = "last_track_json"
    private const val KEY_LAST_POS_MS = "last_position_ms"
    private const val KEY_EXCLUDED_FOLDERS = "local_excluded_folders"
    private const val KEY_EXCLUDE_SHORT_CLIPS = "local_exclude_short_clips"
    private const val KEY_ORGANIZE_FOLDERS = "music_organize_downloads_folders"
    private const val KEY_OFFLINE_PREV_SOURCES = "music_offline_prev_sources"
    private const val KEY_NOTIF_PROMPTED = "music_notif_prompted"

    // Audio effects
    private const val KEY_EQ_ENABLED = "fx_eq_enabled"
    private const val KEY_EQ_GAINS = "fx_eq_gains"
    private const val KEY_EQ_PRESET = "fx_eq_preset"
    private const val KEY_EQ_LAST_CUSTOM = "fx_eq_last_custom"
    private const val KEY_EQ_CUSTOM_PRESETS = "fx_eq_custom_presets"
    private const val KEY_BASS_MODE = "fx_bass_mode"
    private const val KEY_BASS_STRENGTH = "fx_bass_strength"
    private const val KEY_SURROUND_ENABLED = "fx_surround_enabled"
    private const val KEY_SURROUND_STRENGTH = "fx_surround_strength"
    private const val KEY_ENHANCEMENT_MODE = "fx_enhancement_mode"

    private var prefs: SharedPreferences? = null

    val supportedLanguages = listOf("Malayalam", "Tamil", "Hindi", "Telugu", "English", "Punjabi", "Kannada")

    var selectedLanguages by mutableStateOf(listOf("Malayalam", "Hindi", "Tamil", "English"))
        private set

    var catalogChoice by mutableStateOf(MusicCatalogChoice.AUTO)
        private set

    var enabledSources by mutableStateOf(setOf(MusicSource.JIOSAAVN.id, MusicSource.YTMUSIC.id))
        private set

    var customProviders by mutableStateOf<List<CustomMusicProvider>>(emptyList())
        private set

    var streamingQuality by mutableStateOf(MusicStreamQuality.AUTO)
        private set

    var downloadQuality by mutableStateOf(MusicAudioQuality.HIGH)
        private set

    var downloadQualityRemembered by mutableStateOf(false)
        private set

    var wifiOnlyDownloads by mutableStateOf(false)
        private set

    /** Automatically download newly liked songs using current quality & Wi-Fi settings (default OFF). */
    var smartDownloadLiked by mutableStateOf(false)
        private set

    /** Show YouTube Music search results above JioSaavn when ON (default OFF). */
    var youtubeResultsFirst by mutableStateOf(false)
        private set

    var autoplayEnabled by mutableStateOf(true)
        private set

    var preloadNextEnabled by mutableStateOf(true)
        private set

    var resumeQueueEnabled by mutableStateOf(true)
        private set

    /** 0 = off (default). Values 1..12 apply a real fade-out at the end and fade-in at the start. */
    var crossfadeSeconds by mutableStateOf(0)
        private set

    /** Show the Best Part pill only when real replay heat or a repeated synced chorus exists. */
    var showBestPart by mutableStateOf(true)
        private set

    var radioCountryCode by mutableStateOf("IN")
        private set

    var radioCountryName by mutableStateOf("India")
        private set

    var excludedFolders by mutableStateOf<Set<String>>(emptySet())
        private set

    var excludeShortClips by mutableStateOf(true)
        private set

    /** Issue 15: optional album-based download folder layout (default OFF). Never alters playback queue. */
    var organizeMusicFolders by mutableStateOf(false)
        private set

    /** Issue 44: snapshot of enabled network sources saved when entering Offline Only. */
    var offlinePreviousSources by mutableStateOf<Set<String>>(setOf(MusicSource.JIOSAAVN.id, MusicSource.YTMUSIC.id))
        private set

    /** Tracks whether the runtime POST_NOTIFICATIONS prompt has already been asked once. */
    var notificationPrompted by mutableStateOf(false)
        private set

    // Audio effects state (single authoritative snapshot with monotonic revision)
    private val eqLock = Any()
    var eqRevision by mutableStateOf(0L)
        private set
    var eqEnabled by mutableStateOf(false)
        private set
    var eqGainsDb by mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f, 0f))
        private set
    var eqLastCustomGainsDb by mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f, 0f))
        private set
    var eqPresetName by mutableStateOf("Flat")
        private set
    var eqCustomPresets by mutableStateOf<Map<String, List<Float>>>(emptyMap())
        private set
    var bassMode by mutableStateOf(BassMode.NATURAL_BALANCE)
        private set
    var bassStrength by mutableStateOf(0.55f)
        private set
    var surroundEnabled by mutableStateOf(false)
        private set
    var surroundStrength by mutableStateOf(0.6f)
        private set
    var enhancementMode by mutableStateOf(EnhancementMode.OFF)
        private set

    fun initialize(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        YouTubeMusicAuth.initialize(context)

        val langRaw = p.getString(KEY_LANGUAGES, null)
        if (!langRaw.isNullOrBlank()) {
            selectedLanguages = langRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { listOf("Malayalam", "Hindi", "Tamil", "English") }
        }

        // Migrate retired provider catalog choice safely to Auto.
        val rawCatalog = p.getString(KEY_CATALOG_CHOICE, MusicCatalogChoice.AUTO.id)
        catalogChoice = if (MusicSource.isRetiredId(rawCatalog)) {
            p.edit().putString(KEY_CATALOG_CHOICE, MusicCatalogChoice.AUTO.id).apply()
            MusicCatalogChoice.AUTO
        } else {
            MusicCatalogChoice.fromId(rawCatalog)
        }

        val rawEnabled = p.getStringSet(KEY_ENABLED_SOURCES, null)
        if (rawEnabled != null) {
            // Both sources may be intentionally disabled (local-only mode); only strip retired ids.
            val cleaned = rawEnabled.filterNot { MusicSource.isRetiredId(it) }.toSet()
            enabledSources = cleaned
            if (cleaned.size != rawEnabled.size) {
                p.edit().putStringSet(KEY_ENABLED_SOURCES, enabledSources).apply()
            }
        }

        customProviders = parseCustomProviders(p.getString(KEY_CUSTOM_PROVIDERS, null))

        streamingQuality = MusicStreamQuality.fromId(p.getString(KEY_STREAM_QUALITY, MusicStreamQuality.AUTO.id))
        downloadQuality = MusicAudioQuality.fromId(p.getString(KEY_DOWNLOAD_QUALITY, MusicAudioQuality.HIGH.id))
        downloadQualityRemembered = p.getBoolean(KEY_DOWNLOAD_REMEMBERED, false)
        wifiOnlyDownloads = p.getBoolean(KEY_WIFI_ONLY_DOWNLOAD, false)
        smartDownloadLiked = p.getBoolean(KEY_SMART_DOWNLOAD_LIKED, false)
        youtubeResultsFirst = p.getBoolean(KEY_YT_RESULTS_FIRST, false)
        autoplayEnabled = p.getBoolean(KEY_AUTOPLAY, true)
        preloadNextEnabled = p.getBoolean(KEY_PRELOAD_NEXT, true)
        resumeQueueEnabled = p.getBoolean(KEY_RESUME_QUEUE, true)
        crossfadeSeconds = p.getInt(KEY_CROSSFADE_SECONDS, 0).coerceIn(0, 12)
        showBestPart = p.getBoolean(KEY_SHOW_BEST_PART, true)

        // Default to India on first use without GPS. Clear any legacy persisted radio state restriction (e.g. Kerala).
        radioCountryCode = p.getString(KEY_RADIO_COUNTRY, "IN") ?: "IN"
        radioCountryName = p.getString(KEY_RADIO_COUNTRY_NAME, "India") ?: "India"
        if (p.contains(KEY_RADIO_STATE_LEGACY)) {
            p.edit().remove(KEY_RADIO_STATE_LEGACY).apply()
        }

        excludedFolders = p.getStringSet(KEY_EXCLUDED_FOLDERS, emptySet()) ?: emptySet()
        excludeShortClips = p.getBoolean(KEY_EXCLUDE_SHORT_CLIPS, true)
        organizeMusicFolders = p.getBoolean(KEY_ORGANIZE_FOLDERS, false)
        notificationPrompted = p.getBoolean(KEY_NOTIF_PROMPTED, false)
        val prevOffline = p.getStringSet(KEY_OFFLINE_PREV_SOURCES, null)
        if (prevOffline != null) {
            offlinePreviousSources = prevOffline.filterNot { MusicSource.isRetiredId(it) }.toSet()
        }

        // Load audio effects
        eqEnabled = p.getBoolean(KEY_EQ_ENABLED, false)
        eqPresetName = p.getString(KEY_EQ_PRESET, "Flat") ?: "Flat"
        val gainsRaw = p.getString(KEY_EQ_GAINS, null)
        if (!gainsRaw.isNullOrBlank()) {
            val parsed = gainsRaw.split(",").mapNotNull { it.toFloatOrNull() }
            if (parsed.size == 6) eqGainsDb = parsed.map { it.coerceIn(-6f, 6f) }.toList()
        }
        val lastCustomRaw = p.getString(KEY_EQ_LAST_CUSTOM, null)
        if (!lastCustomRaw.isNullOrBlank()) {
            val parsed = lastCustomRaw.split(",").mapNotNull { it.toFloatOrNull() }
            if (parsed.size == 6) eqLastCustomGainsDb = parsed.map { it.coerceIn(-6f, 6f) }.toList()
        } else {
            eqLastCustomGainsDb = eqGainsDb.toList()
        }
        eqCustomPresets = parseCustomEqPresets(p.getString(KEY_EQ_CUSTOM_PRESETS, null))
        bassMode = BassMode.fromId(p.getString(KEY_BASS_MODE, BassMode.NATURAL_BALANCE.id))
        bassStrength = p.getFloat(KEY_BASS_STRENGTH, 0.55f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        surroundEnabled = p.getBoolean(KEY_SURROUND_ENABLED, false)
        surroundStrength = p.getFloat(KEY_SURROUND_STRENGTH, 0.6f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.6f
        enhancementMode = EnhancementMode.fromId(p.getString(KEY_ENHANCEMENT_MODE, EnhancementMode.OFF.id))
    }

    fun isSourceEnabled(source: MusicSource): Boolean =
        source == MusicSource.LOCAL || source.id in enabledSources

    fun toggleLanguage(language: String) {
        val current = selectedLanguages.toMutableList()
        if (current.any { it.equals(language, ignoreCase = true) }) {
            if (current.size > 1) current.removeAll { it.equals(language, ignoreCase = true) }
        } else {
            current.add(language)
        }
        selectedLanguages = current
        prefs?.edit()?.putString(KEY_LANGUAGES, current.joinToString(","))?.apply()
    }

    fun updateYoutubeResultsFirst(enabled: Boolean) {
        youtubeResultsFirst = enabled
        prefs?.edit()?.putBoolean(KEY_YT_RESULTS_FIRST, enabled)?.apply()
    }

    fun updateCatalogChoice(choice: MusicCatalogChoice) {
        val prev = catalogChoice
        if (choice == MusicCatalogChoice.OFFLINE && prev != MusicCatalogChoice.OFFLINE) {
            // Snapshot active network sources so exiting Offline Only restores them faithfully.
            offlinePreviousSources = enabledSources.toSet()
            prefs?.edit()?.putStringSet(KEY_OFFLINE_PREV_SOURCES, offlinePreviousSources)?.apply()
        }
        catalogChoice = choice
        prefs?.edit()?.putString(KEY_CATALOG_CHOICE, choice.id)?.apply()
        if (prev == MusicCatalogChoice.OFFLINE && choice != MusicCatalogChoice.OFFLINE && enabledSources.isEmpty() && offlinePreviousSources.isNotEmpty()) {
            enabledSources = offlinePreviousSources.toSet()
            prefs?.edit()?.putStringSet(KEY_ENABLED_SOURCES, enabledSources)?.apply()
        }
        runCatching { MusicPlayerController.onSourcesChanged() }
    }

    fun setOfflineOnly(enabled: Boolean) {
        if (enabled) {
            updateCatalogChoice(MusicCatalogChoice.OFFLINE)
        } else {
            val restore = offlinePreviousSources.filterNot { MusicSource.isRetiredId(it) }.toSet()
            enabledSources = restore
            catalogChoice = MusicCatalogChoice.AUTO
            prefs?.edit()
                ?.putStringSet(KEY_ENABLED_SOURCES, restore)
                ?.putString(KEY_CATALOG_CHOICE, MusicCatalogChoice.AUTO.id)
                ?.apply()
            runCatching { MusicPlayerController.onSourcesChanged() }
        }
    }

    fun setSourceEnabled(source: MusicSource, enabled: Boolean) {
        if (source == MusicSource.LOCAL) return
        val base = if (catalogChoice == MusicCatalogChoice.OFFLINE) offlinePreviousSources else enabledSources
        val next = base.toMutableSet()
        if (enabled) next.add(source.id) else next.remove(source.id)
        enabledSources = next
        val edit = prefs?.edit()?.putStringSet(KEY_ENABLED_SOURCES, next)
        if (catalogChoice == MusicCatalogChoice.OFFLINE && enabled) {
            // Tapping a source ON while in Offline Only exits Offline Only cleanly.
            catalogChoice = MusicCatalogChoice.AUTO
            edit?.putString(KEY_CATALOG_CHOICE, MusicCatalogChoice.AUTO.id)
        } else if (!enabled && catalogChoice.id == source.id) {
            catalogChoice = MusicCatalogChoice.AUTO
            edit?.putString(KEY_CATALOG_CHOICE, MusicCatalogChoice.AUTO.id)
        }
        if (catalogChoice == MusicCatalogChoice.OFFLINE) {
            offlinePreviousSources = next
            edit?.putStringSet(KEY_OFFLINE_PREV_SOURCES, next)
        }
        edit?.apply()
        runCatching { MusicPlayerController.onSourcesChanged() }
    }

    fun addCustomProvider(name: String, baseUrl: String) {
        val cleanName = name.trim()
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (cleanName.isBlank() || !(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://"))) return
        val next = customProviders + CustomMusicProvider(
            id = "custom_${System.currentTimeMillis()}",
            name = cleanName,
            baseUrl = cleanUrl,
            enabled = true
        )
        saveCustomProviders(next)
    }

    fun toggleCustomProvider(id: String, enabled: Boolean) {
        saveCustomProviders(customProviders.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun removeCustomProvider(id: String) {
        saveCustomProviders(customProviders.filterNot { it.id == id })
    }

    private fun saveCustomProviders(list: List<CustomMusicProvider>) {
        customProviders = list
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("baseUrl", it.baseUrl).put("enabled", it.enabled))
        }
        prefs?.edit()?.putString(KEY_CUSTOM_PROVIDERS, arr.toString())?.apply()
    }

    private fun parseCustomProviders(raw: String?): List<CustomMusicProvider> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val name = o.optString("name")
                    val url = o.optString("baseUrl")
                    if (id.isNotBlank() && name.isNotBlank() && url.startsWith("http")) {
                        add(CustomMusicProvider(id, name, url, o.optBoolean("enabled", true)))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun updateStreamingQuality(quality: MusicStreamQuality) {
        streamingQuality = quality
        prefs?.edit()?.putString(KEY_STREAM_QUALITY, quality.id)?.apply()
    }

    fun updateDownloadQuality(quality: MusicAudioQuality, rememberChoice: Boolean = downloadQualityRemembered) {
        downloadQuality = quality
        downloadQualityRemembered = rememberChoice
        prefs?.edit()
            ?.putString(KEY_DOWNLOAD_QUALITY, quality.id)
            ?.putBoolean(KEY_DOWNLOAD_REMEMBERED, rememberChoice)
            ?.apply()
    }

    fun resetRememberedDownloadQuality() {
        downloadQualityRemembered = false
        prefs?.edit()?.putBoolean(KEY_DOWNLOAD_REMEMBERED, false)?.apply()
    }

    fun updateWifiOnlyDownloads(enabled: Boolean) {
        wifiOnlyDownloads = enabled
        prefs?.edit()?.putBoolean(KEY_WIFI_ONLY_DOWNLOAD, enabled)?.apply()
    }

    fun updateSmartDownloadLiked(enabled: Boolean) {
        smartDownloadLiked = enabled
        prefs?.edit()?.putBoolean(KEY_SMART_DOWNLOAD_LIKED, enabled)?.apply()
    }

    fun updateAutoplayEnabled(enabled: Boolean) {
        autoplayEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_AUTOPLAY, enabled)?.apply()
        runCatching { MusicPlayerController.onAutoplayPreferenceChanged() }
    }

    fun updatePreloadNextEnabled(enabled: Boolean) {
        preloadNextEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_PRELOAD_NEXT, enabled)?.apply()
    }

    fun updateResumeQueueEnabled(enabled: Boolean) {
        resumeQueueEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_RESUME_QUEUE, enabled)?.apply()
    }

    fun updateCrossfadeSeconds(seconds: Int) {
        crossfadeSeconds = seconds.coerceIn(0, 12)
        prefs?.edit()?.putInt(KEY_CROSSFADE_SECONDS, crossfadeSeconds)?.apply()
    }

    fun updateShowBestPart(enabled: Boolean) {
        showBestPart = enabled
        prefs?.edit()?.putBoolean(KEY_SHOW_BEST_PART, enabled)?.apply()
    }

    fun updateRadioCountry(countryCode: String, countryName: String) {
        radioCountryCode = countryCode
        radioCountryName = countryName
        prefs?.edit()
            ?.putString(KEY_RADIO_COUNTRY, radioCountryCode)
            ?.putString(KEY_RADIO_COUNTRY_NAME, radioCountryName)
            ?.remove(KEY_RADIO_STATE_LEGACY)
            ?.apply()
    }

    fun toggleExcludedFolder(path: String) {
        val next = excludedFolders.toMutableSet()
        if (!next.add(path)) next.remove(path)
        excludedFolders = next
        prefs?.edit()?.putStringSet(KEY_EXCLUDED_FOLDERS, next)?.apply()
    }

    fun updateExcludeShortClips(enabled: Boolean) {
        excludeShortClips = enabled
        prefs?.edit()?.putBoolean(KEY_EXCLUDE_SHORT_CLIPS, enabled)?.apply()
    }

    fun updateOrganizeMusicFolders(enabled: Boolean) {
        organizeMusicFolders = enabled
        prefs?.edit()?.putBoolean(KEY_ORGANIZE_FOLDERS, enabled)?.apply()
    }

    fun markNotificationPrompted() {
        notificationPrompted = true
        prefs?.edit()?.putBoolean(KEY_NOTIF_PROMPTED, true)?.apply()
    }

    // --- EQ & Sound effects (atomic, revision-guarded full 6-band updates) ---
    fun updateEqEnabled(enabled: Boolean) {
        synchronized(eqLock) {
            eqEnabled = enabled
            eqRevision++
            prefs?.edit()?.putBoolean(KEY_EQ_ENABLED, enabled)?.apply()
        }
    }

    /**
     * Atomically updates a single band [bandIndex] (`0..5`) against the LATEST stored
     * 6-band profile (never a stale UI-captured snapshot). Preserves all other 5 bands.
     */
    fun updateEqBand(bandIndex: Int, gainDb: Float, persistNow: Boolean = true): List<Float> = synchronized(eqLock) {
        if (bandIndex !in 0..5) return@synchronized eqGainsDb.toList()
        val snapped = gainDb.coerceIn(-6f, 6f)
        val next = eqGainsDb.toMutableList()
        while (next.size < 6) next.add(0f)
        if (next[bandIndex] == snapped && eqPresetName == "Custom") {
            return@synchronized eqGainsDb.toList()
        }
        next[bandIndex] = snapped
        val immutable = next.take(6).toList()
        eqGainsDb = immutable
        eqLastCustomGainsDb = immutable
        eqPresetName = "Custom"
        eqRevision++
        if (persistNow) {
            prefs?.edit()
                ?.putString(KEY_EQ_GAINS, immutable.joinToString(","))
                ?.putString(KEY_EQ_LAST_CUSTOM, immutable.joinToString(","))
                ?.putString(KEY_EQ_PRESET, "Custom")
                ?.apply()
        }
        immutable
    }

    /** Flushes the latest complete 6-band custom profile to SharedPreferences after drag end. */
    fun flushEqProfile() = synchronized(eqLock) {
        val snap = eqGainsDb.take(6).toList()
        val preset = eqPresetName
        val lastCustom = eqLastCustomGainsDb.take(6).toList()
        prefs?.edit()
            ?.putString(KEY_EQ_GAINS, snap.joinToString(","))
            ?.putString(KEY_EQ_LAST_CUSTOM, lastCustom.joinToString(","))
            ?.putString(KEY_EQ_PRESET, preset)
            ?.apply()
    }

    fun updateEqGains(gains: List<Float>, presetName: String = "Custom") = synchronized(eqLock) {
        val clamped = gains.take(6).map { it.coerceIn(-6f, 6f) }.toList()
        if (clamped.size != 6) return@synchronized
        eqGainsDb = clamped
        eqPresetName = presetName
        if (presetName == "Custom") {
            eqLastCustomGainsDb = clamped
        }
        eqRevision++
        val edit = prefs?.edit()
            ?.putString(KEY_EQ_GAINS, clamped.joinToString(","))
            ?.putString(KEY_EQ_PRESET, presetName)
        if (presetName == "Custom") {
            edit?.putString(KEY_EQ_LAST_CUSTOM, clamped.joinToString(","))
        }
        edit?.apply()
    }

    /** Resets ONLY the 6 EQ gains to flat; leaves Extra Bass, Surround & saved presets untouched. */
    fun resetEqToFlat() {
        updateEqGains(listOf(0f, 0f, 0f, 0f, 0f, 0f), "Flat")
    }

    fun saveCustomEqPreset(name: String, gains: List<Float>) {
        val clean = name.trim()
        if (clean.isEmpty() || gains.size != 6) return
        val next = eqCustomPresets.toMutableMap()
        next[clean] = gains.map { it.coerceIn(-6f, 6f) }
        persistCustomEqPresets(next)
        eqPresetName = clean
        prefs?.edit()?.putString(KEY_EQ_PRESET, clean)?.apply()
    }

    fun renameCustomEqPreset(oldName: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty() || oldName !in eqCustomPresets) return
        val next = eqCustomPresets.toMutableMap()
        val vals = next.remove(oldName) ?: return
        next[clean] = vals
        persistCustomEqPresets(next)
        if (eqPresetName == oldName) {
            eqPresetName = clean
            prefs?.edit()?.putString(KEY_EQ_PRESET, clean)?.apply()
        }
    }

    fun deleteCustomEqPreset(name: String) {
        val next = eqCustomPresets.toMutableMap()
        next.remove(name)
        persistCustomEqPresets(next)
        if (eqPresetName == name) eqPresetName = "Custom"
    }

    private fun persistCustomEqPresets(map: Map<String, List<Float>>) {
        eqCustomPresets = map
        val obj = JSONObject()
        map.forEach { (k, vals) ->
            val arr = JSONArray()
            vals.forEach { arr.put(it.toDouble()) }
            obj.put(k, arr)
        }
        prefs?.edit()?.putString(KEY_EQ_CUSTOM_PRESETS, obj.toString())?.apply()
    }

    private fun parseCustomEqPresets(raw: String?): Map<String, List<Float>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = obj.optJSONArray(k) ?: continue
                    if (arr.length() == 6) {
                        put(k, List(6) { idx -> arr.optDouble(idx, 0.0).toFloat().coerceIn(-6f, 6f) })
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    // The old Clear Bass shelf peaks at 3.2 dB, the continuous boost at 5 dB.
    // Leave saved curves (including the two-band vocal curve) untouched on read.
    val extraBassLevel: Float
        get() = when (bassMode) {
            BassMode.NATURAL_BALANCE -> 0f
            BassMode.CLEAR_BASS -> bassStrength * (3.2f / 5f)
            else -> bassStrength
        }

    fun setExtraBass(level: Float) {
        val strength = level.coerceIn(0f, 1f)
        val mode = if (strength == 0f) BassMode.NATURAL_BALANCE else BassMode.BASS_BOOST
        if (strength == bassStrength && mode == bassMode) return
        bassMode = mode
        bassStrength = strength
        prefs?.edit()?.putString(KEY_BASS_MODE, mode.id)?.putFloat(KEY_BASS_STRENGTH, strength)?.apply()
        MusicAudioEffects.applyCurrent()
    }

    /** Off retains the last nonzero intensity for re-enabling from any surface. */
    fun setSpatialLevel(level: Float) {
        val strength = level.coerceIn(0f, 1f)
        val enabled = strength > 0f
        if (surroundEnabled == enabled && (!enabled || surroundStrength == strength)) return
        surroundEnabled = enabled
        if (enabled) surroundStrength = strength
        prefs?.edit()?.putBoolean(KEY_SURROUND_ENABLED, enabled)
            ?.putFloat(KEY_SURROUND_STRENGTH, surroundStrength)?.apply()
        MusicAudioEffects.applyCurrent()
    }

    fun updateEnhancementMode(mode: EnhancementMode) {
        enhancementMode = mode
        prefs?.edit()?.putString(KEY_ENHANCEMENT_MODE, mode.id)?.apply()
    }

    fun saveLastTrack(json: String, positionMs: Long) {
        prefs?.edit()
            ?.putString(KEY_LAST_TRACK_JSON, json)
            ?.putLong(KEY_LAST_POS_MS, positionMs.coerceAtLeast(0L))
            ?.apply()
    }

    fun readLastTrack(): Pair<String?, Long> {
        val p = prefs ?: return null to 0L
        return p.getString(KEY_LAST_TRACK_JSON, null) to p.getLong(KEY_LAST_POS_MS, 0L)
    }

    fun clearLastTrack() {
        prefs?.edit()?.remove(KEY_LAST_TRACK_JSON)?.remove(KEY_LAST_POS_MS)?.apply()
    }
}
