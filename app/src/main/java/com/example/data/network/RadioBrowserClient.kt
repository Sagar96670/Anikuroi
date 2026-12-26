package com.example.data.network

import android.util.Log
import com.example.data.model.RadioCountry
import com.example.data.model.RadioStation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One Radio Browser search page. [rawCount] is the number of entries returned by
 * the API before client-side validation/deduplication, so pagination can advance
 * truthfully; [success] distinguishes a network failure from a genuine empty result.
 */
data class RadioStationPage(
    val stations: List<RadioStation>,
    val rawCount: Int,
    val success: Boolean
)

/**
 * Clean-room Radio Browser REST client following https://docs.radio-browser.info/.
 * State/region filtering has been removed: country,
 * language, and genre are strictly independent with zero state restriction.
 */
object RadioBrowserClient {
    private const val TAG = "CineMusicRadio"
    private val defaultMirrors = listOf(
        "https://de1.api.radio-browser.info",
        "https://fi1.api.radio-browser.info",
        "https://at1.api.radio-browser.info",
        "https://fr1.api.radio-browser.info"
    )

    @Volatile
    private var discoveredMirrors: List<String> = emptyList()

    @Volatile
    private var activeMirrorIndex: Int = 0

    private fun mirrors(): List<String> {
        val list = discoveredMirrors.ifEmpty { defaultMirrors }
        return list.indices.map { offset -> list[(activeMirrorIndex + offset) % list.size] }
    }

    private suspend fun discoverMirrorsIfNeeded() {
        if (discoveredMirrors.isNotEmpty()) return
        val raw = MusicHttpClient.executeWithRetry(
            maxRetries = 2,
            isAcceptableBody = { it.trimStart().startsWith("[") }
        ) {
            Request.Builder()
                .url("https://all.api.radio-browser.info/json/servers")
                .header("User-Agent", MusicHttpClient.USER_AGENT)
                .header("Accept", "application/json")
                .build()
        } ?: return
        runCatching {
            val arr = JSONArray(raw)
            val hosts = buildList {
                for (i in 0 until arr.length()) {
                    val name = optText(arr.optJSONObject(i), "name")
                    if (name.isNotBlank() && !name.contains(" ")) add("https://$name")
                }
            }.shuffled()
            if (hosts.isNotEmpty()) {
                discoveredMirrors = hosts.take(6) + defaultMirrors.filterNot { it in hosts }
            }
        }
    }

    private suspend fun getJson(path: String, params: Map<String, String> = emptyMap()): String? =
        withContext(Dispatchers.IO) {
            discoverMirrorsIfNeeded()
            val candidates = mirrors()
            // Retry up to 3 additional rounds across healthy mirrors + DoH fallback when failing.
            for (round in 0..3) {
                val httpClient = if (round >= 2) MusicHttpClient.dohClient else MusicHttpClient.client
                for ((idx, base) in candidates.withIndex()) {
                    try {
                        val builder = "$base/$path".toHttpUrl().newBuilder()
                        params.forEach { (k, v) -> if (v.isNotBlank()) builder.addQueryParameter(k, v) }
                        val req = Request.Builder()
                            .url(builder.build())
                            .header("User-Agent", MusicHttpClient.USER_AGENT)
                            .header("Accept", "application/json")
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val body = resp.body?.string()
                                val trimmed = body?.trimStart().orEmpty()
                                if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                                    if (idx > 0) {
                                        val pool = discoveredMirrors.ifEmpty { defaultMirrors }
                                        activeMirrorIndex = pool.indexOf(base).coerceAtLeast(0)
                                    }
                                    return@withContext body
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (round == 3 && idx == candidates.lastIndex) {
                            Log.w(TAG, "Radio Browser request failed for $path: ${e.message}")
                        }
                    }
                }
                if (round < 3) delay(250L * (round + 1))
            }
            null
        }

    suspend fun getCountries(): List<RadioCountry> = withContext(Dispatchers.IO) {
        val raw = getJson("json/countries", mapOf("order" to "stationcount", "reverse" to "true", "hidebroken" to "true"))
            ?: return@withContext emptyList()
        runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val code = obj.optString("iso_3166_1", "").trim().uppercase(Locale.ROOT)
                    val name = obj.optString("name", "").trim()
                    val count = obj.optInt("stationcount", 0)
                    if (code.length == 2 && name.isNotBlank() && count > 0) {
                        add(RadioCountry(name = name, code = code, stationCount = count))
                    }
                }
            }.distinctBy { it.code }
        }.getOrDefault(emptyList())
    }

    suspend fun searchStationPage(
        countryCode: String? = null,
        language: String? = null,
        tag: String? = null,
        name: String? = null,
        order: String = "clickcount",
        reverse: Boolean = true,
        offset: Int = 0,
        limit: Int = 60
    ): RadioStationPage = withContext(Dispatchers.IO) {
        val params = buildMap {
            if (!countryCode.isNullOrBlank()) put("countrycode", countryCode.trim().uppercase(Locale.ROOT))
            if (!language.isNullOrBlank()) put("language", language.trim().lowercase(Locale.ROOT))
            if (!tag.isNullOrBlank()) put("tag", tag.trim().lowercase(Locale.ROOT))
            if (!name.isNullOrBlank()) put("name", name.trim())
            put("hidebroken", "true")
            put("order", order)
            put("reverse", reverse.toString())
            put("offset", offset.coerceAtLeast(0).toString())
            put("limit", limit.coerceIn(1, 200).toString())
        }
        val raw = getJson("json/stations/search", params)
            ?: return@withContext RadioStationPage(emptyList(), 0, success = false)
        val rawCount = runCatching { JSONArray(raw).length() }.getOrDefault(0)
        RadioStationPage(
            stations = parseStations(raw),
            rawCount = rawCount,
            success = true
        )
    }

    suspend fun searchStations(
        countryCode: String? = null,
        language: String? = null,
        tag: String? = null,
        name: String? = null,
        order: String = "clickcount",
        reverse: Boolean = true,
        offset: Int = 0,
        limit: Int = 60
    ): List<RadioStation> = searchStationPage(
        countryCode = countryCode,
        language = language,
        tag = tag,
        name = name,
        order = order,
        reverse = reverse,
        offset = offset,
        limit = limit
    ).stations

    /** Full language catalogue for the Language selector (independent from country). */
    suspend fun getLanguages(): List<String> = withContext(Dispatchers.IO) {
        val raw = getJson(
            "json/languages",
            mapOf("order" to "stationcount", "reverse" to "true", "hidebroken" to "true")
        ) ?: return@withContext emptyList()
        parseLanguages(raw)
    }

    fun parseLanguages(raw: String): List<String> = runCatching {
        val arr = JSONArray(raw)
        val counts = LinkedHashMap<String, Int>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = normalizeLanguage(optText(obj, "name"))
            if (name.isBlank()) continue
            val count = obj.optInt("stationcount", 0)
            if (count <= 0) continue
            counts[name] = (counts[name] ?: 0) + count
        }
        counts.entries.sortedByDescending { it.value }.map { it.key }
    }.getOrDefault(emptyList())

    /** Real popular genre/tag names for the Genre selector. */
    suspend fun getTags(limit: Int = 60): List<String> = withContext(Dispatchers.IO) {
        val raw = getJson(
            "json/tags",
            mapOf(
                "order" to "stationcount",
                "reverse" to "true",
                "hidebroken" to "true",
                "limit" to limit.coerceIn(1, 200).toString()
            )
        ) ?: return@withContext emptyList()
        parseTags(raw, limit)
    }

    fun parseTags(raw: String, limit: Int = 60): List<String> = runCatching {
        val arr = JSONArray(raw)
        val seen = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = optText(obj, "name").lowercase(Locale.ROOT)
            if (name.isBlank() || name in setOf("undefined", "unknown", "none", "other")) continue
            if (obj.optInt("stationcount", 0) <= 0) continue
            seen.add(name.replaceFirstChar { it.uppercase(Locale.ROOT) })
            if (seen.size >= limit) break
        }
        seen.toList()
    }.getOrDefault(emptyList())

    suspend fun reportClick(stationUuid: String): String? = withContext(Dispatchers.IO) {
        if (stationUuid.isBlank()) return@withContext null
        val raw = getJson("json/url/${stationUuid.trim()}") ?: return@withContext null
        runCatching {
            val obj = JSONObject(raw)
            obj.optString("url", "").takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }.getOrNull()
    }

    private fun optText(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        val value = obj.optString(key, "").trim()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    private fun cleanFaviconUrl(raw: String): String {
        if (raw.isBlank() || raw.equals("null", ignoreCase = true)) return ""
        val fixed = if (raw.startsWith("//")) "https:$raw" else raw
        return if (fixed.startsWith("http://", ignoreCase = true) ||
            fixed.startsWith("https://", ignoreCase = true)
        ) {
            fixed
        } else ""
    }

    fun parseStations(raw: String): List<RadioStation> = runCatching {
        val arr = JSONArray(raw)
        val seen = mutableSetOf<String>()
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uuid = optText(obj, "stationuuid")
                val name = optText(obj, "name")
                val url = optText(obj, "url")
                val resolved = optText(obj, "url_resolved")
                val playable = resolved.ifBlank { url }
                if (uuid.isBlank() || name.isBlank() || !playable.startsWith("http")) continue
                if (!seen.add(uuid)) continue
                val rawLang = optText(obj, "language").ifBlank { optText(obj, "languagecodes") }
                add(
                    RadioStation(
                        stationUuid = uuid,
                        name = name,
                        streamUrl = url,
                        urlResolved = resolved,
                        homepage = optText(obj, "homepage"),
                        favicon = cleanFaviconUrl(optText(obj, "favicon")),
                        country = optText(obj, "country"),
                        countryCode = optText(obj, "countrycode").uppercase(Locale.ROOT),
                        language = rawLang,
                        tags = optText(obj, "tags"),
                        codec = optText(obj, "codec"),
                        bitrate = obj.optInt("bitrate", 0),
                        clickCount = obj.optInt("clickcount", 0)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    fun extractLanguages(stations: List<RadioStation>): List<String> {
        val counts = mutableMapOf<String, Int>()
        stations.forEach { st ->
            st.language.split(",", ";", "/")
                .map { normalizeLanguage(it) }
                .filter { it.isNotBlank() }
                .distinct()
                .forEach { lang -> counts[lang] = (counts[lang] ?: 0) + 1 }
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }
    }

    /**
     * Language normalisation for the Radio Browser catalogue.
     * Maps ISO codes, 3-letter codes, common misspellings and "multilingual"/"multi"
     * entries onto one canonical display name so "Malayalam", "ml" and "mal" all match.
     */
    private val languageAliasesByCanonical: Map<String, List<String>> = mapOf(
        "Malayalam" to listOf("malayalam", "mal", "ml", "malyalam", "malayalam fm"),
        "Tamil" to listOf("tamil", "tam", "ta"),
        "Hindi" to listOf("hindi", "hin", "hi"),
        "Telugu" to listOf("telugu", "tel", "te"),
        "Kannada" to listOf("kannada", "kan", "kn"),
        "Bengali" to listOf("bengali", "ben", "bn", "bangla"),
        "Punjabi" to listOf("punjabi", "pun", "pa", "panjabi"),
        "Marathi" to listOf("marathi", "mar", "mr"),
        "Gujarati" to listOf("gujarati", "guj", "gu"),
        "Odia" to listOf("odia", "oriya", "ory", "or"),
        "Assamese" to listOf("assamese", "asm", "as"),
        "Urdu" to listOf("urdu", "urd", "ur"),
        "Sanskrit" to listOf("sanskrit", "san", "sa"),
        "Nepali" to listOf("nepali", "nep", "ne"),
        "Sinhala" to listOf("sinhala", "sinhalese", "sin", "si"),
        "English" to listOf("english", "eng", "en"),
        "Arabic" to listOf("arabic", "ara", "ar"),
        "French" to listOf("french", "fre", "fra", "fr"),
        "Spanish" to listOf("spanish", "spa", "es", "espanol"),
        "German" to listOf("german", "ger", "deu", "de", "deutsch"),
        "Portuguese" to listOf("portuguese", "por", "pt"),
        "Chinese" to listOf("chinese", "chi", "zho", "zh", "mandarin"),
        "Japanese" to listOf("japanese", "jpn", "ja"),
        "Korean" to listOf("korean", "kor", "ko"),
        "Russian" to listOf("russian", "rus", "ru"),
        "Italian" to listOf("italian", "ita", "it"),
        "Turkish" to listOf("turkish", "tur", "tr"),
        "Indonesian" to listOf("indonesian", "ind", "id"),
        "Malay" to listOf("malay", "msa", "ms", "may"),
        "Thai" to listOf("thai", "tha", "th"),
        "Vietnamese" to listOf("vietnamese", "vie", "vi"),
        "Dutch" to listOf("dutch", "nld", "dut", "nl"),
        "Polish" to listOf("polish", "pol", "pl"),
        "Swahili" to listOf("swahili", "swa", "sw"),
        "Filipino" to listOf("filipino", "tagalog", "fil", "tl"),
        "Bhojpuri" to listOf("bhojpuri", "bho")
    )
    private val languageAliasIndex: Map<String, String> = buildMap {
        languageAliasesByCanonical.forEach { (canonical, aliases) ->
            aliases.forEach { alias -> put(alias, canonical) }
        }
    }
    private val nonLanguageTokens = setOf(
        "unknown", "none", "n/a", "other", "multiple", "multi", "multilingual", "multi lingual",
        "multi-lingual", "various", "undefined", "-"
    )

    fun normalizeLanguage(raw: String): String {
        val clean = raw.trim().lowercase(Locale.ROOT)
            .replace('_', ' ').replace('-', ' ').replace(Regex("\\s+"), " ").trim()
        if (clean.isBlank() || clean in nonLanguageTokens) return ""
        val compact = clean.replace(" ", "")
        val mapped = languageAliasIndex[clean] ?: languageAliasIndex[compact] ?: clean
        return mapped.split(" ").joinToString(" ") { word ->
            word.replaceFirstChar { it.uppercase(Locale.ROOT) }
        }
    }

    /** Raw API search terms for a canonical language, e.g. Malayalam -> [malayalam, mal, ml, ...]. */
    fun languageAliases(language: String): List<String> {
        val canonical = normalizeLanguage(language)
        if (canonical.isBlank()) return listOf(language.trim().lowercase(Locale.ROOT)).filter { it.isNotBlank() }
        return languageAliasesByCanonical[canonical] ?: listOf(canonical.lowercase(Locale.ROOT))
    }

    private fun languageTokens(raw: String): List<String> =
        raw.split(Regex("[,;/|&()\\[\\]]+"))
            .flatMap { part -> part.split(Regex("\\s+")) }
            .map { normalizeLanguage(it) }
            .filter { it.isNotBlank() }

    /**
     * True when the station's language metadata has a valid token that normalises to the
     * selected language. Handles "Malayalam", "Malayalam, English", "ml", "mal" and
     * multilingual lists such as "malayalam, multilingual".
     */
    fun stationMatchesLanguage(languageField: String, selected: String): Boolean {
        val canonical = normalizeLanguage(selected)
        if (canonical.isBlank()) return true
        return languageTokens(languageField).any { it.equals(canonical, ignoreCase = true) }
    }

    /**
     * Language-filtered station search across the full relevant paginated catalogue
     *. Queries every alias (malayalam/mal/ml/...) page by page
     * and keeps only stations whose normalised language metadata matches.
     */
    suspend fun searchLanguageCatalogue(
        language: String,
        countryCode: String? = null,
        tag: String? = null,
        name: String? = null,
        order: String = "clickcount",
        reverse: Boolean = true
    ): RadioStationPage = withContext(Dispatchers.IO) {
        val canonical = normalizeLanguage(language)
        val aliases = languageAliases(language)
        val merged = LinkedHashMap<String, RadioStation>()
        val pageSize = 500
        val maxRequests = 8
        var requests = 0
        var anySuccess = false
        outer@ for (alias in aliases) {
            var offset = 0
            while (requests < maxRequests) {
                val params = buildMap {
                    if (!countryCode.isNullOrBlank()) put("countrycode", countryCode.trim().uppercase(Locale.ROOT))
                    if (!tag.isNullOrBlank()) put("tag", tag.trim().lowercase(Locale.ROOT))
                    if (!name.isNullOrBlank()) put("name", name.trim())
                    put("language", alias)
                    put("hidebroken", "true")
                    put("order", order)
                    put("reverse", reverse.toString())
                    put("offset", offset.toString())
                    put("limit", pageSize.toString())
                }
                val raw = getJson("json/stations/search", params) ?: continue@outer
                requests++
                val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue@outer
                anySuccess = true
                parseStations(raw).forEach { st ->
                    if (stationMatchesLanguage(st.language, canonical)) {
                        merged.putIfAbsent(st.stationUuid, st)
                    }
                }
                if (arr.length() < pageSize) break
                offset += pageSize
                if (requests >= maxRequests) break@outer
            }
        }
        val stations = merged.values.toList()
        val sorted = when {
            order == "name" -> if (reverse) stations.sortedByDescending { it.name.lowercase(Locale.ROOT) }
            else stations.sortedBy { it.name.lowercase(Locale.ROOT) }
            else -> if (reverse) stations.sortedByDescending { it.clickCount } else stations.sortedBy { it.clickCount }
        }
        RadioStationPage(stations = sorted, rawCount = sorted.size, success = anySuccess || sorted.isNotEmpty())
    }

    // ------------------------------------------------------------ radio-only search

    /** Radio search is internet catalogue search (not a hardware FM tuner). */
    fun searchQueryVariants(query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, String>()
        fun addUnique(v: String) {
            val clean = v.trim()
            if (clean.isNotEmpty()) out.putIfAbsent(clean.lowercase(Locale.ROOT), clean)
        }
        addUnique(q)
        val match = Regex("^(\\d{2,4}(?:[.,]\\d{1,2})?)\\s*(?:fm|mhz|am|khz)?$", RegexOption.IGNORE_CASE).matchEntire(q)
        if (match != null) {
            val freq = match.groupValues[1].replace(',', '.')
            addUnique(freq)
            addUnique("$freq FM")
            if (freq.contains('.')) addUnique(freq.replace(".", ""))
        } else if (q.none { it.isDigit() } && q.length >= 3) {
            addUnique("$q FM")
        }
        return out.values.toList()
    }

    private fun normalizedSearchText(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun stationHaystack(st: RadioStation): String = normalizedSearchText(
        listOf(st.name, st.language, st.country, st.countryCode, st.tags).joinToString(" ")
    )

    /** Matches name, frequency (101.9 / 101.9 FM / 101.9 MHz), language and location metadata. */
    fun stationMatchesSearch(st: RadioStation, query: String): Boolean {
        val q = normalizedSearchText(query)
        if (q.isBlank()) return true
        val hay = stationHaystack(st)
        val compactHay = hay.replace(" ", "")
        val stripUnits = setOf("fm", "mhz", "khz", "am")
        val tokens = q.split(" ").filter { it.isNotBlank() && it !in stripUnits }
        if (tokens.isEmpty()) return hay.contains(q)
        val compactTokens = tokens.joinToString("")
        return tokens.all { hay.contains(it) } || compactHay.contains(compactTokens)
    }

    private fun searchRelevance(st: RadioStation, query: String): Int {
        val q = normalizedSearchText(query).replace(" ", "")
        val name = normalizedSearchText(st.name).replace(" ", "")
        val language = normalizedSearchText(st.language)
        val place = normalizedSearchText(st.country + " " + st.countryCode)
        return when {
            name == q -> 6
            name.startsWith(q) -> 5
            name.contains(q) -> 4
            language.replace(" ", "").contains(q) -> 3
            place.replace(" ", "").contains(q) -> 2
            else -> 1
        }
    }

    /**
     * Radio-only search by station name, FM frequency, language or location. Uses frequency
     * variants ("101.9", "101.9 FM", "1019") and language aliases, then ranks results.
     */
    suspend fun searchStationsSmart(
        query: String,
        countryCode: String? = null,
        tag: String? = null,
        order: String = "clickcount",
        reverse: Boolean = true,
        limit: Int = 60
    ): RadioStationPage = withContext(Dispatchers.IO) {
        val variants = searchQueryVariants(query)
        if (variants.isEmpty()) return@withContext RadioStationPage(emptyList(), 0, success = true)
        val merged = LinkedHashMap<String, RadioStation>()
        var anySuccess = false
        for (variant in variants.take(4)) {
            val page = searchStationPage(
                countryCode = countryCode, tag = tag, name = variant,
                order = order, reverse = reverse, offset = 0, limit = 100
            )
            if (page.success) anySuccess = true
            page.stations.forEach { st ->
                if (stationMatchesSearch(st, query)) merged.putIfAbsent(st.stationUuid, st)
            }
        }
        // Language names (e.g. "malayalam", "tamil") also search the language field.
        if (variants.first().none { it.isDigit() }) {
            val canonical = normalizeLanguage(variants.first())
            val alias = languageAliases(variants.first()).firstOrNull()
            if (canonical.isNotBlank() && alias != null) {
                val page = searchStationPage(
                    countryCode = countryCode, language = alias, tag = tag,
                    order = order, reverse = reverse, offset = 0, limit = 100
                )
                if (page.success) anySuccess = true
                page.stations.forEach { st ->
                    if (stationMatchesSearch(st, query)) merged.putIfAbsent(st.stationUuid, st)
                }
            }
        }
        val ranked = merged.values
            .sortedWith(compareByDescending<RadioStation> { searchRelevance(it, query) }.thenByDescending { it.clickCount })
            .take(limit.coerceIn(1, 200))
        RadioStationPage(stations = ranked, rawCount = ranked.size, success = anySuccess || ranked.isNotEmpty())
    }
}
