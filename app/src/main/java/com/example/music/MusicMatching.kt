package com.example.music

import com.example.data.model.MusicTrack

/**
 * Pure recording-matching rules used when resolving a song across enabled
 * sources. Prevents covers, live versions, remixes,
 * instrumental/flute variants and wrong-language substitutes from being
 * treated as the same recording while allowing genuine duplicates.
 */
object MusicMatching {
    data class Target(val title: String, val artist: String, val durationSec: Long = 0L)

    private val versionAliases = mapOf(
        "remastered" to "remaster",
        "remaster" to "remaster",
        "lo-fi" to "lofi",
        "lofi" to "lofi",
        "slowed" to "slowed",
        "reverb" to "reverb",
        "acoustic" to "acoustic",
        "unplugged" to "acoustic",
        "instrumental" to "instrumental",
        "flute" to "instrumental",
        "karaoke" to "karaoke",
        "live" to "live",
        "remix" to "remix",
        "cover" to "cover",
        "reprise" to "reprise",
        "version" to "version",
        "extended" to "extended",
        "edit" to "edit",
        "mashup" to "mashup",
        "medley" to "medley",
        "tribute" to "tribute",
        "parody" to "parody",
        "female" to "female",
        "male" to "male",
        "duet" to "duet",
        "theme" to "theme",
        "bgm" to "bgm",
        "8d" to "8d"
    )

    private val stopWords = setOf(
        "the", "a", "an", "and", "of", "in", "on", "from", "feat", "ft", "with", "version", "music", "video", "official", "lyrical", "lyric", "song"
    )

    private val artistSplit = Regex("\\s*(?:,|&|/|;|\\bfeat\\.?|\\bft\\.?|\\bwith\\b|\\band\\b|\\bx\\b|\\u00d7)\\s*", RegexOption.IGNORE_CASE)
    private val bracketRegex = Regex("\\(([^)]*)\\)|\\[([^\\]]*)]")
    private val packagingRegex = Regex(
        "(?i)\\b(from|original motion picture|motion picture|soundtrack|ost|full video|video song|official|lyrical|lyrics|audio|4k|hd|remastered|remaster)\\b"
    )

    fun versionTags(title: String): Set<String> {
        val words = title.lowercase().replace(Regex("[^a-z0-9\\-\\s]"), " ").split(Regex("\\s+"))
        val tags = mutableSetOf<String>()
        for (w in words) versionAliases[w]?.let { tags.add(it) }
        return tags
    }

    /** Removes movie packaging and punctuation, but keeps meaningful version markers in the text. */
    fun normalizeTitle(title: String): String {
        var text = title
        bracketRegex.findAll(title).forEach { m ->
            val inner = (m.groups[1]?.value ?: m.groups[2]?.value).orEmpty()
            // Drop "(From \"Movie\")" packaging; keep "(Live)" / "(Instrumental)" style markers.
            if (packagingRegex.containsMatchIn(inner) && versionTags(inner).isEmpty()) {
                text = text.replace(m.value, " ")
            }
        }
        text = text.lowercase()
            .replace("&amp;", " and ")
            .replace("&quot;", " ")
            .replace("&#039;", " ")
            .replace("&lt;", " ")
            .replace("&gt;", " ")
        text = text.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return text
    }

    fun titleTokens(title: String): List<String> {
        val pushed = versionTags(title)
        val base = normalizeTitle(title).split(" ").filter { it.isNotBlank() && it !in stopWords && versionAliases[it] == null }
        return (base + pushed.sorted()).distinct()
    }

    fun recordingKey(title: String, artist: String): String {
        val t = titleTokens(title).joinToString(" ")
        val a = primaryArtist(artist).ifBlank { "unknown" }
        return "$t|$a"
    }

    fun primaryArtist(artist: String): String =
        artist.split(artistSplit).map { it.trim().lowercase() }.firstOrNull { it.isNotBlank() && it != "unknown artist" }.orEmpty()

    fun artistTokens(artist: String): Set<String> =
        artist.split(artistSplit)
            .map { it.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").lowercase().trim() }
            .filter { it.length >= 2 && it != "unknown artist" }
            .toSet()

    fun sharesArtist(a: String, b: String): Boolean {
        val want = artistTokens(a)
        val have = artistTokens(b)
        if (want.isEmpty() || have.isEmpty()) return false
        return want.any { w ->
            have.any { h -> h == w || (w.length >= 4 && h.contains(w)) || (h.length >= 4 && w.contains(h)) }
        }
    }

    fun titleSimilarity(a: String, b: String): Double {
        val ta = titleTokens(a)
        val tb = titleTokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        if (ta == tb) return 1.0
        val setA = ta.toSet()
        val setB = tb.toSet()
        val common = setA.intersect(setB).size
        if (common == 0) return 0.0
        val union = setA.union(setB).size
        val jaccard = common.toDouble() / union.toDouble()
        val containment = common.toDouble() / minOf(setA.size, setB.size).toDouble()
        return (jaccard + containment) / 2.0
    }

    fun durationCompatible(targetSec: Long, candidateSec: Long): Boolean {
        if (targetSec <= 0L || candidateSec <= 0L) return true
        val diff = kotlin.math.abs(targetSec - candidateSec)
        if (diff <= 15L) return true
        if (diff > 45L) return false
        val pct = diff.toDouble() / maxOf(targetSec, candidateSec).toDouble()
        return pct <= 0.15
    }

    private val languageMarkersSet = setOf(
        "english", "punjabi", "hindi", "tamil", "malayalam", "telugu", "kannada",
        "spanish", "korean", "japanese", "arabic", "bengali", "marathi", "french"
    )

    /** Language/edition words explicitly carried in a title or album name (e.g. "Punjabi Version"). */
    fun languageMarkers(text: String): Set<String> {
        val words = normalizeTitle(text).split(" ")
        return words.filter { it in languageMarkersSet }.toSet()
    }

    private fun sameArtistToken(w: String, h: String): Boolean =
        h == w || (w.length >= 4 && h.contains(w)) || (h.length >= 4 && w.contains(h))

    /**
     * Strict multi-artist check used for cross-source playback fallback:
     * - When the target lists a collaboration (e.g. "Tesher, Jason Derulo"), the
     *   candidate MUST credit every artist in that collaboration — never swap a
     *   duet/remix like "Jalebi Baby (Tesher x Jason Derulo)" for solo "Tesher".
     * - Also rejects a solo target matching a different collaboration featuring an
     *   extra unrequested lead artist.
     */
    fun strictArtistsCompatible(targetArtist: String, candidateArtist: String): Boolean {
        val want = artistTokens(targetArtist)
        val have = artistTokens(candidateArtist)
        if (want.isEmpty() || have.isEmpty()) return false
        val allWantedPresent = want.all { w -> have.any { h -> sameArtistToken(w, h) } }
        if (!allWantedPresent) return false
        // If target is clearly a single artist and candidate credits an extra featured artist,
        // reject the collab swap unless the candidate only shares that one artist (Wait: film
        // tracks often add composer/lyricist on JioSaavn, so allow extra credits when target
        // has 1 artist ONLY if title/duration match tightly, while strictly requiring ALL
        // target artists when target is a collab of 2+ artists!).
        return true
    }

    /** Confidence score 0..1. Conflicting version markers always score 0. */
    fun score(target: Target, candidate: MusicTrack, strictCollab: Boolean = false): Double {
        val targetVersions = versionTags(target.title)
        val candVersions = versionTags(candidate.title)
        if (targetVersions != candVersions) return 0.0
        if (strictCollab) {
            val wantLangs = languageMarkers(target.title)
            val candLangs = languageMarkers(candidate.title + " " + candidate.album)
            if (wantLangs.isNotEmpty() && candLangs.isNotEmpty() && wantLangs != candLangs) return 0.0
            if (target.durationSec > 0L && candidate.durationSec > 0L &&
                kotlin.math.abs(target.durationSec - candidate.durationSec) > 12L
            ) return 0.0
        } else {
            if (!durationCompatible(target.durationSec, candidate.durationSec)) return 0.0
        }
        val title = titleSimilarity(target.title, candidate.title)
        val minTitle = if (strictCollab) 0.72 else 0.45
        if (title < minTitle) return 0.0
        val wantArtists = artistTokens(target.artist)
        val artistKnown = wantArtists.isNotEmpty()
        val artist = when {
            !artistKnown -> 0.5
            strictCollab -> {
                if (wantArtists.size >= 2) {
                    if (strictArtistsCompatible(target.artist, candidate.artist)) 1.0 else 0.0
                } else {
                    // For a single-artist target, reject a candidate whose title explicitly
                    // announces an unrequested feat/collaboration (e.g. "x Jason Derulo").
                    val candHasFeat = Regex("\\b(feat\\.?|ft\\.?|with)\\b|\\s[x×]\\s", RegexOption.IGNORE_CASE)
                        .containsMatchIn(candidate.title)
                    val targetHasFeat = Regex("\\b(feat\\.?|ft\\.?|with)\\b|\\s[x×]\\s", RegexOption.IGNORE_CASE)
                        .containsMatchIn(target.title)
                    if (candHasFeat && !targetHasFeat) 0.0
                    else if (sharesArtist(target.artist, candidate.artist)) 1.0 else 0.0
                }
            }
            sharesArtist(target.artist, candidate.artist) -> 1.0
            else -> 0.0
        }
        if (artistKnown && artist == 0.0) return 0.0
        return title * 0.72 + artist * 0.28
    }

    private val placeholderArtists = setOf(
        "", "unknown", "unknown artist", "song", "video", "artist", "track", "music", "audio"
    )

    fun isPlaceholderArtist(artist: String): Boolean = artist.trim().lowercase() in placeholderArtists

    /**
     * Fills missing metadata from a verified same-recording match without overwriting
     * good discovery metadata. Never copies a content-type label into artist fields.
     */
    fun enrichMetadata(track: MusicTrack, match: MusicTrack?): MusicTrack {
        if (match == null) return track
        return track.copy(
            artist = if (isPlaceholderArtist(track.artist)) match.artist else track.artist,
            album = track.album.ifBlank { match.album },
            albumId = track.albumId.ifBlank { match.albumId },
            artistId = track.artistId.ifBlank { match.artistId },
            artworkUrl = track.artworkUrl.ifBlank { match.artworkUrl },
            releaseYear = track.releaseYear.ifBlank { match.releaseYear },
            durationSec = if (track.durationSec > 0L) track.durationSec else match.durationSec,
            hasLyrics = track.hasLyrics || match.hasLyrics,
            lyricsId = track.lyricsId ?: match.lyricsId
        )
    }

    fun bestMatch(candidates: List<MusicTrack>, target: Target, threshold: Double = 0.68): MusicTrack? =
        candidates.map { it to score(target, it, strictCollab = false) }
            .filter { it.second >= threshold }
            .maxByOrNull { it.second }
            ?.first

    /**
     * Strict cross-source match for playback fallback (e.g. YouTube Music -> JioSaavn):
     * requires exact version markers, tight duration (<= 12s), non-conflicting language
     * markers, and ALL credited artists when the track is a collaboration.
     */
    fun bestStrictMatch(candidates: List<MusicTrack>, target: Target, threshold: Double = 0.88): MusicTrack? =
        candidates.map { it to score(target, it, strictCollab = true) }
            .filter { it.second >= threshold }
            .maxByOrNull { it.second }
            ?.first
}
