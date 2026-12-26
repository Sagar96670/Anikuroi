package com.example.data.castle

import org.json.JSONArray

/** Raw CASTLE catalog model. Produced from bundled fixtures or an authorized endpoint. */
data class CastleCatalog(
    val version: Int,
    val sections: List<CastleSection>,
    val subjects: Map<String, CastleSubject>
)

data class CastleSection(
    val id: String,
    val title: String,
    val itemIds: List<String>
)

data class CastleSubject(
    val id: String,
    val title: String,
    val type: String,
    val description: String = "",
    val rating: String? = null,
    val year: String? = null,
    val genres: List<String> = emptyList(),
    val tint: String? = null,
    val duration: String? = null,
    val cast: List<CastleCast> = emptyList(),
    val audio: List<String> = emptyList(),
    val playback: CastlePlayback? = null,
    val seasons: List<CastleSeason> = emptyList()
) {
    val isSeries: Boolean get() = type.equals("series", ignoreCase = true) || type.equals("tv", ignoreCase = true)
}

data class CastleCast(val name: String, val role: String = "")

data class CastleSeason(
    val number: Int,
    val episodes: List<CastleEpisode> = emptyList()
)

data class CastleEpisode(
    val number: Int,
    val title: String = "",
    val duration: String = "",
    val still: String = "",
    val playback: CastlePlayback? = null
)

data class CastlePlayback(
    val streams: List<CastleStream> = emptyList(),
    val subtitles: List<CastleSubtitle> = emptyList()
)

data class CastleStream(
    val quality: String,
    val url: String,
    val size: String = ""
)

data class CastleSubtitle(
    val language: String,
    val url: String,
    val format: String = "vtt"
)

class CastleCatalogException(message: String) : Exception(message)

class CastleUnavailableException(message: String) : Exception(message)

/** One resolution entry from CASTLE's `episodes[].videos[]` metadata. */
data class CastleVideoOption(val code: Int, val label: String, val premium: Boolean)

/**
 * Lists the resolutions a CASTLE episode publishes. Entries flagged `premiumProPermission`
 * require a Castle Pro session: the playback API answers `permissionDenied` for them on a guest
 * session, so the app must not request or advertise them as free qualities.
 */
fun castleVideoOptions(videos: JSONArray?): List<CastleVideoOption> {
    if (videos == null) return emptyList()
    val options = mutableListOf<CastleVideoOption>()
    for (i in 0 until videos.length()) {
        val obj = videos.optJSONObject(i) ?: continue
        val code = obj.optInt("resolution", 0)
        if (code !in 1..20) continue
        if (options.any { it.code == code }) continue
        options.add(
            CastleVideoOption(
                code = code,
                label = obj.optString("resolutionDescription", "").trim(),
                premium = obj.optBoolean("premiumProPermission", false)
            )
        )
    }
    return options.sortedBy { it.code }
}

/** Real height encoded in a CASTLE CDN path, e.g. `/480/`, `_720P/` or `/1080ts/`. */
fun castleResolutionFromUrl(url: String): Int? {
    val match = Regex("""[/_](\d{3,4})(?:p|P|ts|Ts|TS)?/""").find(url) ?: return null
    return match.groupValues[1].toIntOrNull()?.takeIf { it in 240..4320 }
}

/** Quality label taken from the real URL path first, then metadata, then the requested code. */
fun castleQualityLabel(url: String, metadataLabel: String? = null, requestedCode: Int? = null): String {
    castleResolutionFromUrl(url)?.let { return "${it}p" }
    val digits = metadataLabel?.let { Regex("""(\d{3,4})""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
    if (digits != null && digits in 240..4320) return "${digits}p"
    val fallback = when (requestedCode) {
        1 -> 480
        2 -> 720
        3 -> 1080
        else -> null
    }
    if (fallback != null) return "${fallback}p"
    return metadataLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Source"
}

/**
 * Rewrites CASTLE's 720p HLS playlist into a 1080p playlist held in memory.
 *
 * The `/1080/` playlist file is signature-locked (HTTP 403), but the `/1080/` segment
 * files load with the same timestamp query as the working 720p playlist. Every
 * non-comment line that points at `/720/` is switched to `/1080/`.
 * Returns null when the playlist has no `/720/` segment line.
 */
fun castleFullHdPlaylistFrom(playlist: String): String? {
    if (playlist.isBlank()) return null
    var rewritten = 0
    val lines = playlist.lines().map { raw ->
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("/720/")) {
            raw
        } else {
            rewritten++
            raw.replace("/720/", "/1080/")
        }
    }
    if (rewritten == 0) return null
    return lines.joinToString("\n")
}

/** First `/1080/` segment URI in a rewritten playlist. */
fun castleFirstFullHdSegment(playlist: String): String? =
    playlist.lines().map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && it.contains("/1080/") }
