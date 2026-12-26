package com.example.music

import com.example.data.model.MusicTrack
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min

/**
 * Clean-room search normalization, intent detection, fuzzy typo matching,
 * noise-aware ranking, and canonical recording deduplication for CineVault
 * music search (YouTube Music & JioSaavn).
 */
object MusicSearchIntelligence {

    enum class SearchIntentKind {
        GENERAL,
        LANGUAGE_TRENDING,
        NEW_RELEASES,
        SOUNDTRACK_BGM,
        REMIX
    }

    data class QueryAnalysis(
        val raw: String,
        val normalized: String,
        val kind: SearchIntentKind,
        val language: String?,
        val coreTokens: List<String>,
        val networkQuery: String,
        val fallbackQueries: List<String>,
        val wantsBgm: Boolean,
        val wantsRemix: Boolean,
        val wantsCoverOrTutorial: Boolean,
        val wantsLive: Boolean,
        val wantsLongMix: Boolean
    )

    private val languageAliases: Map<String, List<String>> = mapOf(
        "Malayalam" to listOf("malayalam", "mollywood", "mallu", "ml", "മലയാളം"),
        "Tamil" to listOf("tamil", "kollywood", "tam", "ta", "தமிழ்"),
        "Hindi" to listOf("hindi", "bollywood", "hin", "hi", "हिन्दी", "हिंदी"),
        "English" to listOf("english", "hollywood", "eng", "en"),
        "Telugu" to listOf("telugu", "tollywood", "tel", "te", "తెలుగు"),
        "Kannada" to listOf("kannada", "sandalwood", "kan", "kn", "ಕನ್ನಡ"),
        "Punjabi" to listOf("punjabi", "pun", "pa", "ਪੰਜਾਬੀ")
    )

    private val aliasToLanguage: Map<String, String> = buildMap {
        languageAliases.forEach { (lang, aliases) ->
            aliases.forEach { alias -> put(alias.lowercase(Locale.ROOT), lang) }
        }
    }

    private val bgmSynonyms = setOf(
        "bgm", "bgms", "score", "scores", "soundtrack", "soundtracks", "ost",
        "background", "theme", "themes", "instrumental", "instrumentals"
    )

    private val trendingWords = setOf(
        "trending", "trend", "trends", "top", "chart", "charts", "popular",
        "viral", "hits", "hit", "best"
    )

    private val newReleaseWords = setOf(
        "new", "latest", "recent", "recently", "fresh", "release", "releases", "released"
    )

    private val remixWords = setOf("remix", "remixed", "remixes", "mashup", "lofi", "lo-fi", "slowed", "reverb", "sped", "nightcore")
    private val fillerWords = setOf(
        "song", "songs", "music", "audio", "video", "official", "full", "the", "a", "an", "of", "in", "by", "from", "movie", "film"
    )
    private val yearTokenRegex = Regex("^(19|20)\\d{2}$")

    private val noiseKeywords = mapOf(
        "tutorial" to -420.0,
        "lesson" to -400.0,
        "karaoke" to -360.0,
        "reaction" to -380.0,
        "reacts" to -380.0,
        "cover" to -260.0,
        "ringtone" to -240.0,
        "whatsapp status" to -320.0,
        "status" to -210.0,
        "shorts" to -230.0,
        "full movie" to -450.0,
        "movie review" to -420.0,
        "review" to -260.0,
        "trailer" to -200.0,
        "teaser" to -170.0,
        "jukebox" to -220.0,
        "non stop" to -220.0,
        "nonstop" to -220.0,
        "1 hour" to -300.0,
        "hour loop" to -320.0,
        "piano cover" to -300.0,
        "guitar cover" to -300.0,
        "flute cover" to -300.0,
        "violin cover" to -300.0,
        "piano tutorial" to -450.0,
        "guitar tutorial" to -450.0,
        "unplugged" to -70.0,
        "live" to -65.0,
        "mashup" to -150.0,
        "8d" to -180.0,
        "super slowed" to -190.0,
        "ultra slowed" to -190.0,
        "slowed" to -160.0,
        "reverb" to -130.0,
        "sped up" to -160.0,
        "speed up" to -160.0,
        "nightcore" to -180.0,
        "bass boosted" to -150.0,
        "lofi" to -120.0,
        "lyrical" to -25.0,
        "lyrics" to -20.0
    )

    private val remixIndicators = setOf("remix", "remixed", "mix", "edit", "mashup", "lofi", "slowed", "reverb", "sped", "nightcore")
    private val coverOrTutorialIndicators = setOf("cover", "tutorial", "lesson", "karaoke", "piano", "guitar", "flute", "violin", "reaction")
    private val longMixIndicators = setOf("jukebox", "nonstop", "non stop", "mashup", "mix", "playlist", "album", "full")

    private val nonTokenRegex = Regex("[^\\p{L}\\p{M}\\p{N}\\s]+")
    private val whitespaceRegex = Regex("\\s+")
    private val combiningMarkRegex = Regex("\\p{M}+")

    private fun decodeEntities(raw: String): String =
        raw.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    /**
     * Normalizes text for matching: strips diacritics ONLY on Latin characters so
     * Malayalam, Tamil, Hindi/Devanagari, Telugu, and Kannada combining marks stay intact.
     */
    fun normalizeText(raw: String): String {
        if (raw.isBlank()) return ""
        val decoded = decodeEntities(raw)
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2013', ' ')
            .replace('\u2014', ' ')
            .replace('-', ' ')
        val sb = StringBuilder(decoded.length)
        for (ch in decoded) {
            if (ch in '\u00C0'..'\u024F' || ch in '\u1E00'..'\u1EFF') {
                val nfd = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
                val stripped = combiningMarkRegex.replace(nfd, "")
                sb.append(stripped)
            } else {
                sb.append(ch)
            }
        }
        return nonTokenRegex.replace(sb.toString().lowercase(Locale.ROOT), " ")
            .replace(whitespaceRegex, " ")
            .trim()
    }

    /** Tokens preserving Indic words and combining marks. */
    fun tokenize(raw: String): List<String> =
        normalizeText(raw).split(" ").filter { it.isNotBlank() }

    /**
     * Collapses repeated Latin letters and common South Asian transliteration
     * vowel doublings (`aa`->`a`, `ee`->`e`, `oo`->`o`, `mm`->`m`, `tt`->`t`).
     * Leaves Indic scripts untouched.
     */
    fun foldLatinPhonetics(token: String): String {
        if (token.isEmpty()) return token
        if (!token.all { it in 'a'..'z' || it in '0'..'9' }) return token
        val sb = StringBuilder(token.length)
        var prev = '\u0000'
        for (ch in token) {
            if (ch == prev) continue
            sb.append(ch)
            prev = ch
        }
        var folded = sb.toString()
        // Normalize trailing aspirated/silent 'h' only for longer words (e.g. Sing -> Singh, Aaraadhike -> Aradhike)
        if (folded.length >= 4 && folded.endsWith("h") && !folded.endsWith("sh") && !folded.endsWith("ch")) {
            folded = folded.dropLast(1)
        }
        return folded
    }

    fun detectScriptLanguage(text: String): String? {
        for (ch in text) {
            when (ch) {
                in '\u0D00'..'\u0D7F' -> return "Malayalam"
                in '\u0B80'..'\u0BFF' -> return "Tamil"
                in '\u0900'..'\u097F' -> return "Hindi"
                in '\u0C00'..'\u0C7F' -> return "Telugu"
                in '\u0C80'..'\u0CFF' -> return "Kannada"
                in '\u0A00'..'\u0A7F' -> return "Punjabi"
            }
        }
        return null
    }

    fun detectLanguage(query: String): String? {
        detectScriptLanguage(query)?.let { return it }
        val tokens = tokenize(query)
        for (token in tokens) {
            aliasToLanguage[token]?.let { return it }
        }
        return null
    }

    fun analyzeQuery(rawQuery: String, defaultYear: Int = 2026): QueryAnalysis {
        val raw = rawQuery.trim()
        val normalized = normalizeText(raw)
        val tokens = tokenize(raw)
        val tokenSet = tokens.toSet()

        val language = detectLanguage(raw)
        val langAliasesLower = language?.let { languageAliases[it]?.map { a -> a.lowercase(Locale.ROOT) }?.toSet() }.orEmpty()

        val hasBgm = tokens.any { it in bgmSynonyms }
        val hasTrending = tokens.any { it in trendingWords }
        val hasNewRelease = tokens.any { it in newReleaseWords } || tokens.any { yearTokenRegex.matches(it) }
        val hasRemix = tokens.any { it in remixWords }
        val wantsCoverOrTutorial = tokens.any { it in coverOrTutorialIndicators }
        val wantsLive = "live" in tokenSet || "unplugged" in tokenSet || "concert" in tokenSet
        val wantsLongMix = tokens.any { it in longMixIndicators }

        val coreTokens = tokens.filterNot {
            it in fillerWords ||
                (hasBgm && it in bgmSynonyms) ||
                (hasTrending && it in trendingWords) ||
                (hasNewRelease && (it in newReleaseWords || yearTokenRegex.matches(it))) ||
                (hasRemix && it in remixWords) ||
                (language != null && it in langAliasesLower)
        }.ifEmpty {
            tokens.filterNot { it in fillerWords }
        }

        // Determine intent priority carefully:
        // 1. Explicit BGM/soundtrack (e.g. "Aavesham BGM", "Malayalam movie soundtrack")
        // 2. Language trending (e.g. "Malayalam trending", "top Tamil songs")
        // 3. New releases (e.g. "new Malayalam songs 2026")
        // 4. Remix (e.g. "Kesariya remix")
        // 5. General title/artist/album search
        val kind = when {
            hasBgm -> SearchIntentKind.SOUNDTRACK_BGM
            hasTrending && language != null && coreTokens.none { it !in langAliasesLower && it !in trendingWords && it !in fillerWords } ->
                SearchIntentKind.LANGUAGE_TRENDING
            hasNewRelease && (language != null || coreTokens.isEmpty()) ->
                SearchIntentKind.NEW_RELEASES
            hasRemix -> SearchIntentKind.REMIX
            else -> SearchIntentKind.GENERAL
        }

        val networkQuery = when (kind) {
            SearchIntentKind.LANGUAGE_TRENDING -> "top ${language!!.lowercase(Locale.ROOT)} songs"
            SearchIntentKind.NEW_RELEASES -> {
                val yr = tokens.firstOrNull { yearTokenRegex.matches(it) } ?: defaultYear.toString()
                if (language != null) "new ${language.lowercase(Locale.ROOT)} songs $yr"
                else "new songs $yr"
            }
            SearchIntentKind.SOUNDTRACK_BGM -> raw
            SearchIntentKind.REMIX -> raw
            SearchIntentKind.GENERAL -> raw
        }

        val fallbacks = buildList {
            when (kind) {
                SearchIntentKind.LANGUAGE_TRENDING -> {
                    val l = language!!.lowercase(Locale.ROOT)
                    add("$l trending songs")
                    add("popular $l songs")
                }
                SearchIntentKind.NEW_RELEASES -> {
                    val yr = tokens.firstOrNull { yearTokenRegex.matches(it) } ?: defaultYear.toString()
                    if (language != null) {
                        val l = language.lowercase(Locale.ROOT)
                        add("latest $l hits $yr")
                        add("new $l hits")
                    }
                }
                SearchIntentKind.SOUNDTRACK_BGM -> {
                    val base = coreTokens.joinToString(" ").ifBlank { language?.lowercase(Locale.ROOT).orEmpty() }
                    if (base.isNotBlank()) {
                        add("$base original score")
                        add("$base soundtrack")
                        add("$base ost")
                    }
                }
                else -> {
                    val folded = tokens.map { foldLatinPhonetics(it) }.joinToString(" ")
                    if (folded.isNotBlank() && folded != normalized) add(folded)
                    if (coreTokens.isNotEmpty()) {
                        val coreJoined = coreTokens.joinToString(" ")
                        if (!coreJoined.equals(normalized, ignoreCase = true)) add(coreJoined)
                    }
                }
            }
        }.filter { it.isNotBlank() && !it.equals(networkQuery, ignoreCase = true) }.distinct()

        return QueryAnalysis(
            raw = raw,
            normalized = normalized,
            kind = kind,
            language = language,
            coreTokens = coreTokens,
            networkQuery = networkQuery,
            fallbackQueries = fallbacks,
            wantsBgm = hasBgm,
            wantsRemix = hasRemix,
            wantsCoverOrTutorial = wantsCoverOrTutorial,
            wantsLive = wantsLive,
            wantsLongMix = wantsLongMix
        )
    }

    /** Bounded Levenshtein edit distance with early exit when distance exceeds [maxDist]. */
    fun editDistance(a: String, b: String, maxDist: Int = 3): Int {
        if (a == b) return 0
        val n = a.length
        val m = b.length
        if (abs(n - m) > maxDist) return maxDist + 1
        if (n == 0) return m
        if (m == 0) return n
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            val ca = a[i - 1]
            for (j in 1..m) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > maxDist) return maxDist + 1
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m]
    }

    /** Returns similarity score 0.0..1.0 between a single query token and a candidate token. */
    fun tokenSimilarity(queryToken: String, candidateToken: String): Double {
        if (queryToken.isEmpty() || candidateToken.isEmpty()) return 0.0
        if (queryToken == candidateToken) return 1.0

        val qFold = foldLatinPhonetics(queryToken)
        val cFold = foldLatinPhonetics(candidateToken)
        if (qFold == cFold && qFold.length >= 2) return 0.94

        // Handle short prefix matches (e.g. "arij" -> "arijit", "sing" -> "singh")
        val minLen = min(queryToken.length, candidateToken.length)
        if (minLen >= 3 && (candidateToken.startsWith(queryToken) || queryToken.startsWith(candidateToken))) {
            val ratio = minLen.toDouble() / maxOf(queryToken.length, candidateToken.length).toDouble()
            if (ratio >= 0.55) return 0.78 + ratio * 0.16
        }
        if (qFold.length >= 3 && cFold.length >= 3 && (cFold.startsWith(qFold) || qFold.startsWith(cFold))) {
            val ratio = min(qFold.length, cFold.length).toDouble() / maxOf(qFold.length, cFold.length).toDouble()
            if (ratio >= 0.6) return 0.75 + ratio * 0.15
        }

        // Only run edit distance on tokens of meaningful length.
        val maxLen = maxOf(queryToken.length, candidateToken.length)
        if (maxLen < 3) return 0.0
        val allowedDist = when {
            maxLen <= 4 -> 1
            maxLen <= 10 -> 2
            else -> 3
        }
        val dist = min(editDistance(queryToken, candidateToken, allowedDist), editDistance(qFold, cFold, allowedDist))
        if (dist > allowedDist) return 0.0
        val sim = 1.0 - (dist.toDouble() / maxLen.toDouble())
        return if (sim >= 0.62) sim * 0.90 else 0.0
    }

    /** Best similarity for [queryToken] against any token in [candidateTokens]. */
    private fun bestTokenMatch(queryToken: String, candidateTokens: List<String>): Double {
        var best = 0.0
        for (c in candidateTokens) {
            val s = tokenSimilarity(queryToken, c)
            if (s > best) best = s
            if (best >= 1.0) break
        }
        return best
    }

    private fun fieldMatchRatio(queryTokens: List<String>, fieldTokens: List<String>): Double {
        if (queryTokens.isEmpty() || fieldTokens.isEmpty()) return 0.0
        var sum = 0.0
        for (qt in queryTokens) {
            sum += bestTokenMatch(qt, fieldTokens)
        }
        return sum / queryTokens.size.toDouble()
    }

    private fun hasAnyTokenMatch(queryTokens: List<String>, fieldTokens: List<String>, threshold: Double = 0.72): Boolean {
        if (queryTokens.isEmpty() || fieldTokens.isEmpty()) return false
        return queryTokens.any { bestTokenMatch(it, fieldTokens) >= threshold }
    }

    private fun allTokensMatch(queryTokens: List<String>, fieldTokens: List<String>, threshold: Double = 0.72): Boolean {
        if (queryTokens.isEmpty() || fieldTokens.isEmpty()) return false
        return queryTokens.all { bestTokenMatch(it, fieldTokens) >= threshold }
    }

    private fun containsBgmMetadata(text: String): Boolean {
        val tokens = tokenize(text)
        return tokens.any { it in bgmSynonyms }
    }

    /**
     * Scores a track against a parsed query. Returns `null` when the track should
     * be rejected as irrelevant, podcast, or unusable noise.
     */
    fun scoreTrack(track: MusicTrack, analysis: QueryAnalysis): Double? {
        if (track.isUnavailable || track.isRadioStream || track.isPodcast) return null
        if (track.musicVideoType.equals("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", ignoreCase = true)) return null
        if (track.title.isBlank()) return null

        val titleNorm = normalizeText(track.title)
        val artistNorm = normalizeText(track.artist)
        val albumNorm = normalizeText(track.album)
        val titleTokens = tokenize(track.title)
        val artistTokens = tokenize(track.artist)
        val albumTokens = tokenize(track.album)
        val combinedTokens = (titleTokens + artistTokens + albumTokens).distinct()
        val fullMeta = "$titleNorm $artistNorm $albumNorm"

        val queryCore = analysis.coreTokens.ifEmpty { tokenize(analysis.normalized) }

        var relevance = 0.0
        when (analysis.kind) {
            SearchIntentKind.LANGUAGE_TRENDING, SearchIntentKind.NEW_RELEASES -> {
                // Never require "trending"/"new" to appear in song title/artist/album.
                relevance = 120.0
                if (analysis.language != null) {
                    val scriptLang = detectScriptLanguage(track.title + " " + track.artist + " " + track.album)
                    if (scriptLang == analysis.language) relevance += 25.0
                }
            }
            SearchIntentKind.SOUNDTRACK_BGM -> {
                val hasBgmMeta = containsBgmMetadata(fullMeta)
                val anchorTokens = analysis.coreTokens.filter { it !in bgmSynonyms && it !in fillerWords }
                if (anchorTokens.isNotEmpty()) {
                    val titleAlbumTokens = (titleTokens + albumTokens).distinct()
                    val anchorHitInTitleOrAlbum = allTokensMatch(anchorTokens, titleAlbumTokens, threshold = 0.72)
                    val anchorAnyHit = hasAnyTokenMatch(anchorTokens, titleAlbumTokens, threshold = 0.72)
                    val anchorInArtist = allTokensMatch(anchorTokens, artistTokens, threshold = 0.72)
                    // Strict gate: unrelated BGM results (e.g. JioSaavn returning random BGMs for "Aavesham BGM") are rejected!
                    if (!anchorHitInTitleOrAlbum && !anchorInArtist && !(anchorAnyHit && anchorTokens.size >= 2)) {
                        return null
                    }
                    val titleRatio = fieldMatchRatio(anchorTokens, titleTokens)
                    val albumRatio = fieldMatchRatio(anchorTokens, albumTokens)
                    val artistRatio = fieldMatchRatio(anchorTokens, artistTokens)
                    relevance += titleRatio * 180.0 + albumRatio * 160.0 + artistRatio * 90.0
                    if (hasBgmMeta) relevance += 120.0
                    if (albumNorm.contains("original score") || albumNorm.contains("score")) relevance += 110.0
                    if (albumNorm.contains("soundtrack") || albumNorm.contains("ost")) relevance += 65.0
                    if (titleNorm.contains("bgm") || titleNorm.contains("theme") || titleNorm.contains("score")) relevance += 85.0
                } else {
                    if (!hasBgmMeta && !analysis.language.isNullOrBlank()) {
                        // Still allow language soundtrack hits from filtered BGM searches if no specific movie anchor.
                        relevance += 70.0
                    } else if (hasBgmMeta) {
                        relevance += 140.0
                    } else {
                        return null
                    }
                }
            }
            SearchIntentKind.REMIX -> {
                val titleRatio = fieldMatchRatio(queryCore, titleTokens)
                val combinedRatio = fieldMatchRatio(queryCore, combinedTokens)
                if (queryCore.isNotEmpty() && combinedRatio < 0.60) return null
                relevance += titleRatio * 180.0 + combinedRatio * 100.0
                if (titleTokens.any { it in remixIndicators } || albumTokens.any { it in remixIndicators }) {
                    relevance += 90.0
                }
            }
            SearchIntentKind.GENERAL -> {
                if (queryCore.isEmpty()) return null
                val titleRatio = fieldMatchRatio(queryCore, titleTokens)
                val artistRatio = fieldMatchRatio(queryCore, artistTokens)
                val albumRatio = fieldMatchRatio(queryCore, albumTokens)
                val combinedRatio = fieldMatchRatio(queryCore, combinedTokens)

                val strippedTitleNorm = normalizeText(MusicMatching.normalizeTitle(track.title))
                val exactTitle = strippedTitleNorm == queryCore.joinToString(" ") ||
                    titleNorm == queryCore.joinToString(" ")
                val foldedCore = queryCore.map(::foldLatinPhonetics).joinToString(" ")
                val foldedTitle = titleTokens.map(::foldLatinPhonetics).joinToString(" ")
                val foldedStrippedTitle = strippedTitleNorm
                    .split(" ")
                    .filter { it.isNotBlank() }
                    .map(::foldLatinPhonetics)
                    .joinToString(" ")
                val foldedTitleExact = foldedCore.isNotBlank() &&
                    (foldedTitle == foldedCore || foldedStrippedTitle == foldedCore)
                val allInArtist = allTokensMatch(queryCore, artistTokens, threshold = 0.72)
                val allInTitle = allTokensMatch(queryCore, titleTokens, threshold = 0.72)
                val allInAlbum = allTokensMatch(queryCore, albumTokens, threshold = 0.72)
                val allCombined = allTokensMatch(queryCore, combinedTokens, threshold = 0.72)

                // Relevance gate: reject tracks that barely match the query.
                if (combinedRatio < 0.52 && !allInArtist && !allInTitle && !allInAlbum) return null
                if (queryCore.size >= 2 && combinedRatio < 0.65 && !allCombined) return null

                relevance += titleRatio * 200.0 + artistRatio * 165.0 + albumRatio * 90.0 + combinedRatio * 75.0
                if (exactTitle) relevance += 160.0
                else if (foldedTitleExact) relevance += 150.0
                else if (allInTitle) relevance += 105.0

                // Strong artist-match boost for artist queries like "Arijit Singh", "The Weeknd", "Hans Zimmer".
                if (allInArtist) {
                    relevance += 180.0
                    if (MusicMatching.primaryArtist(track.artist).let { pa ->
                            allTokensMatch(queryCore, tokenize(pa), threshold = 0.72)
                        }
                    ) {
                        relevance += 55.0
                    }
                }
                if (allInAlbum) relevance += 65.0
                if (queryCore.size == 1 && !allInTitle && !allInArtist && allInAlbum) {
                    relevance -= 20.0
                }
            }
        }

        // Official source & metadata quality signals.
        var quality = 0.0
        when (track.musicVideoType.uppercase(Locale.ROOT)) {
            "MUSIC_VIDEO_TYPE_ATV" -> quality += 115.0
            "MUSIC_VIDEO_TYPE_OMV" -> quality += 85.0
            "MUSIC_VIDEO_TYPE_UGC" -> quality -= 155.0
            "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC" -> quality += 70.0
        }
        if (track.artistId.isNotBlank()) quality += 18.0
        if (track.albumId.isNotBlank()) quality += 15.0
        else if (track.album.isNotBlank()) quality += 8.0
        if (!MusicMatching.isPlaceholderArtist(track.artist)) quality += 10.0
        if (track.playCount > 0L) {
            quality += (log10(track.playCount.toDouble() + 1.0) * 8.0).coerceAtMost(75.0)
        }
        if (analysis.language != null && detectScriptLanguage(track.title) == analysis.language) {
            quality += 18.0
        }

        // Noise / low-quality upload penalties unless explicitly requested.
        var penalty = 0.0
        val loweredTitle = " $titleNorm "
        for ((kw, pen) in noiseKeywords) {
            val kwMatch = if (kw.contains(' ')) loweredTitle.contains(" $kw ") else kw in titleTokens
            if (!kwMatch) continue
            val allowed = when (kw) {
                "cover", "piano cover", "guitar cover", "flute cover", "violin cover",
                "tutorial", "piano tutorial", "guitar tutorial", "lesson", "karaoke", "reaction", "reacts" ->
                    analysis.wantsCoverOrTutorial
                "live", "unplugged" -> analysis.wantsLive
                "remix", "mashup", "lofi", "slowed", "super slowed", "ultra slowed", "reverb", "sped up", "speed up", "nightcore", "bass boosted" -> analysis.wantsRemix
                "jukebox", "non stop", "nonstop", "1 hour", "hour loop", "full movie" -> analysis.wantsLongMix
                else -> false
            }
            if (!allowed) penalty += pen
        }

        // Duration sanity checks.
        if (track.durationSec > 0L) {
            when {
                track.durationSec > 1500L && !analysis.wantsLongMix -> penalty -= 320.0
                track.durationSec > 720L && !analysis.wantsLongMix -> penalty -= 150.0
                track.durationSec in 1L..44L && !analysis.wantsBgm -> penalty -= 120.0
            }
        }

        // If user did NOT ask for a remix/cover/karaoke/live, also inspect MusicMatching version tags.
        val candTags = MusicMatching.versionTags(track.title)
        if (!analysis.wantsCoverOrTutorial && ("cover" in candTags || "karaoke" in candTags)) {
            penalty -= 120.0
        }
        if (!analysis.wantsRemix && ("remix" in candTags || "slowed" in candTags || "reverb" in candTags)) {
            penalty -= 70.0
        }

        return relevance + quality + penalty
    }

    /**
     * Canonical recording key for deduplicating duplicate uploads and editions
     * while preserving genuine version differences (e.g. Live, Remix, Acoustic).
     * Also strips trailing ` - <primary artist>` packaging (e.g. `"MEDUSA (Super Slowed) - DJ Asul"`).
     */
    fun canonicalRecordingKey(track: MusicTrack): String {
        val rawPrimaryArtist = MusicMatching.primaryArtist(track.artist)
        val primaryArtist = foldLatinPhonetics(normalizeText(rawPrimaryArtist)).ifBlank { "unknown" }
        var titleForKey = track.title
        if (rawPrimaryArtist.length >= 2) {
            val dashIdx = titleForKey.lastIndexOf(" - ")
            if (dashIdx > 0) {
                val tail = foldLatinPhonetics(normalizeText(titleForKey.substring(dashIdx + 3)))
                if (tail.isNotBlank() && (tail == primaryArtist || tail.contains(primaryArtist))) {
                    titleForKey = titleForKey.substring(0, dashIdx)
                }
            }
        }
        val coreTitle = MusicMatching.normalizeTitle(titleForKey)
            .split(" ")
            .filter { it.isNotBlank() && it !in fillerWords }
            .map(::foldLatinPhonetics)
            .joinToString(" ")
            .ifBlank { normalizeText(titleForKey) }
        val tags = MusicMatching.versionTags(titleForKey)
            .filterNot { it == "version" || it == "edit" }
            .sorted()
            .joinToString(",")
        return "$coreTitle|$primaryArtist|$tags"
    }

    /** Deduplicates tracks by stable key and canonical recording key, preserving order. */
    fun deduplicateTracks(tracks: List<MusicTrack>): List<MusicTrack> {
        val seenStable = HashSet<String>()
        val seenCanonical = HashSet<String>()
        val out = mutableListOf<MusicTrack>()
        for (track in tracks) {
            if (!seenStable.add(track.stableKey)) continue
            val canon = canonicalRecordingKey(track)
            if (canon.isNotBlank() && !canon.startsWith("|")) {
                if (!seenCanonical.add(canon)) continue
            }
            out.add(track)
        }
        return out
    }

    /**
     * Scores, filters irrelevant items, sorts best-first, and deduplicates tracks
     * (keeping the highest-scored copy of each recording).
     * For non-artist title searches, prevents a single artist's variants (e.g.
     * slowed / super slowed / edit) from dominating the top results.
     */
    fun rankAndFilter(
        tracks: List<MusicTrack>,
        rawQuery: String,
        defaultYear: Int = 2026
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        val analysis = analyzeQuery(rawQuery, defaultYear)
        val scored = tracks.mapNotNull { track ->
            scoreTrack(track, analysis)?.let { track to it }
        }
            .sortedByDescending { it.second }
            .map { it.first }
        val deduped = deduplicateTracks(scored)
        if (analysis.kind != SearchIntentKind.GENERAL && analysis.kind != SearchIntentKind.REMIX) {
            return deduped
        }
        // Keep artist searches untouched (e.g. "Arijit Singh", "The Weeknd", "Hans Zimmer").
        val core = analysis.coreTokens
        val looksLikeArtistQuery = core.isNotEmpty() && deduped.take(5).count { tr ->
            allTokensMatch(core, tokenize(tr.artist), threshold = 0.72)
        } >= 3
        if (looksLikeArtistQuery) return deduped

        // For title queries like "Medusa", put each artist's best recording first
        // and move extra variants by the same artist lower in the list.
        val primary = mutableListOf<MusicTrack>()
        val overflow = mutableListOf<MusicTrack>()
        val seenArtistTitle = HashMap<String, Int>()
        for (tr in deduped) {
            val artistKey = tokenize(tr.artist).map(::foldLatinPhonetics).sorted().joinToString(",")
            val baseCore = core.joinToString(" ")
            val key = "$artistKey|$baseCore"
            val count = seenArtistTitle.getOrDefault(key, 0)
            if (artistKey.isNotBlank() && artistKey != "unknown" && count >= 1) {
                overflow.add(tr)
            } else {
                primary.add(tr)
                seenArtistTitle[key] = count + 1
            }
        }
        return primary + overflow
    }

    /**
     * Search-display ranker that PRESERVES the provider's genuine songs, related
     * regional tracks, and community remixes instead of aggressively dropping them
     * (fixing "See all only shows 2 songs for Jalebi Baby").
     *
     * - For `SOUNDTRACK_BGM` (e.g. "Aavesham BGM"), keeps the strict anchor gate so
     *   unrelated JioSaavn BGM rows are still excluded.
     * - For all other search queries, keeps every non-podcast/playable track,
     *   placing exact/official matches at the top, followed by related/regional
     *   tracks, and community remixes / slowed / edits below (still visible in See all).
     * - Deduplicates only exact same-ID or exact same-version recordings while
     *   preserving distinct remixes and editions.
     */
    fun rankPreservingResults(
        tracks: List<MusicTrack>,
        rawQuery: String,
        defaultYear: Int = 2026
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        val analysis = analyzeQuery(rawQuery, defaultYear)
        if (analysis.kind == SearchIntentKind.SOUNDTRACK_BGM) {
            return rankAndFilter(tracks, rawQuery, defaultYear)
        }
        val strong = mutableListOf<Pair<MusicTrack, Double>>()
        val related = mutableListOf<Pair<MusicTrack, Int>>()
        tracks.forEachIndexed { idx, track ->
            if (track.isUnavailable || track.isRadioStream || track.isPodcast) return@forEachIndexed
            if (track.musicVideoType.equals("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", ignoreCase = true)) return@forEachIndexed
            if (track.title.isBlank()) return@forEachIndexed
            val s = scoreTrack(track, analysis)
            if (s != null) {
                strong.add(track to s)
            } else {
                // Keep YouTube Music / JioSaavn's own related/regional order after strong matches.
                related.add(track to idx)
            }
        }
        val seenStrongStable = HashSet<String>()
        val seenStrongDisplay = HashSet<String>()
        val orderedStrong = mutableListOf<MusicTrack>()
        for (tr in strong.sortedByDescending { it.second }.map { it.first }) {
            if (!seenStrongStable.add(tr.stableKey)) continue
            val dispKey = searchDisplayKey(tr)
            if (dispKey.isNotBlank() && !dispKey.startsWith("|") && !seenStrongDisplay.add(dispKey)) continue
            orderedStrong.add(tr)
        }
        val seenKeys = orderedStrong.map { it.stableKey }.toMutableSet()
        val seenDisp = orderedStrong.map { searchDisplayKey(it) }.toMutableSet()

        // Apply artist-diversity for non-artist title searches inside the strong tier only.
        val core = analysis.coreTokens
        val looksLikeArtistQuery = core.isNotEmpty() && orderedStrong.take(5).count { tr ->
            allTokensMatch(core, tokenize(tr.artist), threshold = 0.72)
        } >= 3
        val diverseStrong = if (looksLikeArtistQuery || analysis.kind != SearchIntentKind.GENERAL) {
            orderedStrong
        } else {
            val primary = mutableListOf<MusicTrack>()
            val overflow = mutableListOf<MusicTrack>()
            val seenArtistTitle = HashMap<String, Int>()
            for (tr in orderedStrong) {
                val artistKey = tokenize(tr.artist).map(::foldLatinPhonetics).sorted().joinToString(",")
                val key = "$artistKey|${core.joinToString(" ")}"
                val count = seenArtistTitle.getOrDefault(key, 0)
                if (artistKey.isNotBlank() && artistKey != "unknown" && count >= 1) overflow.add(tr)
                else {
                    primary.add(tr)
                    seenArtistTitle[key] = count + 1
                }
            }
            primary + overflow
        }

        val keptRelated = mutableListOf<MusicTrack>()
        for ((tr, _) in related) {
            if (!seenKeys.add(tr.stableKey)) continue
            val dispKey = searchDisplayKey(tr)
            if (dispKey.isNotBlank() && !dispKey.startsWith("|") && !seenDisp.add(dispKey)) continue
            keptRelated.add(tr)
        }
        return diverseStrong + keptRelated
    }

    /**
     * BitChord-style provider-order-preserving ranker for live search results.
     *
     * Trusts YouTube Music's and JioSaavn's own server-side ranking (ML relevance,
     * popularity, IP region, typo correction, and signed-in listening history)
     * instead of scrambling results with string-equality bonuses that can bury
     * major hits like `Illuminati (From "Aavesham")` under obscure exact-typo tracks.
     *
     * - For `SOUNDTRACK_BGM`, keeps the strict anchor gate so unrelated JioSaavn
     *   BGM rows are rejected.
     * - Deduplicates only exact same-ID or exact same-artist-set/same-version
     *   recordings (keeping solo and collab versions separate, and collapsing
     *   `MEDUSA (Super Slowed) - DJ Asul` with `MEDUSA (Super Slowed)`).
     * - Pushes obvious junk (tutorials, karaoke, reactions, ringtones, status clips,
     *   full movies, >25-min mixes) and — unless requested or `allowRemixesAndEdits` —
     *   covers, UGC, and slowed/super-slowed/reverb/nightcore edits BELOW clean
     *   recordings while preserving exact server order inside each tier.
     */
    fun rankProviderResults(
        tracks: List<MusicTrack>,
        rawQuery: String,
        allowRemixesAndEdits: Boolean = false,
        defaultYear: Int = 2026
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        val analysis = analyzeQuery(rawQuery, defaultYear)
        if (!allowRemixesAndEdits && analysis.kind == SearchIntentKind.SOUNDTRACK_BGM) {
            return rankAndFilter(tracks, rawQuery, defaultYear)
        }
        val cleanMatching = mutableListOf<MusicTrack>()
        val cleanRelated = mutableListOf<MusicTrack>()
        val demoted = mutableListOf<MusicTrack>()
        val seenStable = HashSet<String>()
        val seenDisplay = HashSet<String>()
        val core = analysis.coreTokens
        val splitMatching = !allowRemixesAndEdits &&
            analysis.kind == SearchIntentKind.GENERAL &&
            core.isNotEmpty()

        for (track in tracks) {
            if (track.isUnavailable || track.isRadioStream || track.isPodcast) continue
            if (track.musicVideoType.equals("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", ignoreCase = true)) continue
            if (track.title.isBlank()) continue
            if (!seenStable.add(track.stableKey)) continue
            val dispKey = searchDisplayKey(track)
            if (dispKey.isNotBlank() && !dispKey.startsWith("|") && !seenDisplay.add(dispKey)) continue

            if (isDemotedSearchResult(track, analysis, allowRemixesAndEdits)) {
                demoted.add(track)
            } else if (splitMatching) {
                val metaTokens = (tokenize(track.title) + tokenize(track.artist) + tokenize(track.album)).distinct()
                if (allTokensMatch(core, metaTokens, threshold = 0.72)) {
                    cleanMatching.add(track)
                } else {
                    cleanRelated.add(track)
                }
            } else {
                cleanMatching.add(track)
            }
        }
        return cleanMatching + cleanRelated + demoted
    }

    private fun isDemotedSearchResult(
        track: MusicTrack,
        analysis: QueryAnalysis,
        allowRemixesAndEdits: Boolean
    ): Boolean {
        val titleNorm = " ${normalizeText(track.title)} "
        val titleTokens = tokenize(track.title)

        val hardNoise = listOf(
            "tutorial", "lesson", "karaoke", "reaction", "reacts", "ringtone",
            "whatsapp status", "full movie", "movie review", "review",
            "1 hour", "hour loop", "piano cover", "guitar cover", "flute cover",
            "violin cover", "piano tutorial", "guitar tutorial", "shorts",
            "jukebox", "non stop", "nonstop"
        )
        for (kw in hardNoise) {
            val hit = if (kw.contains(' ')) titleNorm.contains(" $kw ") else kw in titleTokens
            if (!hit) continue
            val allowed = when (kw) {
                "karaoke", "tutorial", "lesson", "reaction", "reacts",
                "piano cover", "guitar cover", "flute cover", "violin cover",
                "piano tutorial", "guitar tutorial" -> analysis.wantsCoverOrTutorial
                "jukebox", "non stop", "nonstop", "1 hour", "hour loop", "full movie" -> analysis.wantsLongMix
                else -> false
            }
            if (!allowed) return true
        }
        if (track.durationSec > 1500L && !analysis.wantsLongMix) return true

        if (!allowRemixesAndEdits) {
            if (!analysis.wantsCoverOrTutorial) {
                if ("cover" in titleTokens) return true
                if (track.musicVideoType.equals("MUSIC_VIDEO_TYPE_UGC", ignoreCase = true) && !analysis.wantsRemix) {
                    return true
                }
            }
            if (!analysis.wantsRemix) {
                val editKeywords = listOf(
                    "super slowed", "ultra slowed", "slowed", "sped up", "speed up",
                    "nightcore", "bass boosted", "8d", "lofi", "reverb", "mashup", "remix"
                )
                for (kw in editKeywords) {
                    val hit = if (kw.contains(' ')) titleNorm.contains(" $kw ") else kw in titleTokens
                    if (hit) return true
                }
            }
            if (analysis.kind == SearchIntentKind.GENERAL && track.durationSec in 1L..44L) {
                return true
            }
        }
        return false
    }

    /**
     * Search display dedupe key using the FULL sorted artist set so distinct
     * collaborations (e.g. "Jalebi Baby" solo Tesher vs "Jalebi Baby" Tesher & Jason Derulo)
     * are BOTH preserved in search results while identical re-uploads and
     * `"Title - Artist"` suffix duplicates collapse.
     */
    fun searchDisplayKey(track: MusicTrack): String {
        val rawPrimaryArtist = MusicMatching.primaryArtist(track.artist)
        val primaryNorm = foldLatinPhonetics(normalizeText(rawPrimaryArtist))
        var titleForKey = track.title
        if (primaryNorm.length >= 2) {
            val dashIdx = titleForKey.lastIndexOf(" - ")
            if (dashIdx > 0) {
                val tail = foldLatinPhonetics(normalizeText(titleForKey.substring(dashIdx + 3)))
                if (tail.isNotBlank() && (tail == primaryNorm || tail.contains(primaryNorm))) {
                    titleForKey = titleForKey.substring(0, dashIdx)
                }
            }
        }
        val coreTitle = MusicMatching.normalizeTitle(titleForKey)
            .split(" ")
            .filter { it.isNotBlank() && it !in fillerWords }
            .map(::foldLatinPhonetics)
            .joinToString(" ")
            .ifBlank { normalizeText(titleForKey) }
        val fullArtists = tokenize(track.artist)
            .map(::foldLatinPhonetics)
            .distinct()
            .sorted()
            .joinToString(",")
            .ifBlank { "unknown" }
        val tags = MusicMatching.versionTags(titleForKey)
            .filterNot { it == "version" || it == "edit" }
            .sorted()
            .joinToString(",")
        return "$coreTitle|$fullArtists|$tags"
    }

    /** Picks a distinct corrected suggestion when results are missing or very weak. */
    fun bestSuggestionFallback(query: String, suggestions: List<String>): String? {
        val qNorm = normalizeText(query)
        if (qNorm.isBlank()) return null
        return suggestions.firstOrNull { s ->
            val sNorm = normalizeText(s)
            sNorm.isNotBlank() && sNorm != qNorm
        }
    }

    /** Deduplicates and trims search suggestions while keeping natural display order. */
    fun cleanSuggestions(suggestions: List<String>, limit: Int = 8): List<String> {
        val seen = HashSet<String>()
        val out = mutableListOf<String>()
        for (raw in suggestions) {
            val clean = raw.trim().replace(whitespaceRegex, " ")
            if (clean.isBlank()) continue
            val key = clean.lowercase(Locale.ROOT)
            if (seen.add(key)) out.add(clean)
            if (out.size >= limit) break
        }
        return out
    }
}
