package com.example.util

import android.content.Context
import android.content.Intent
import java.net.URLEncoder

/**
 * Centralized native Android share helpers for CineVault 6.0.
 *
 * Every share payload uses public display text and a clickable HTTPS URL to
 * [WEBSITE] with future-ready fragment identifiers. Never include raw stream
 * URLs, credentials, private playlists, account IDs, or local file paths.
 */
object CineVaultShare {
    const val WEBSITE: String = "https://itzsnsr.github.io/CineVaultDownload/"

    const val PROVIDER_MOVIEBOX: String = "moviebox"
    const val PROVIDER_ANIFAM: String = "anifam"
    const val PROVIDER_CASTLE: String = "castle"
    const val PROVIDER_JIOSAAVN: String = "jiosaavn"
    const val PROVIDER_YTMUSIC: String = "ytmusic"
    const val PROVIDER_RADIOBROWSER: String = "radiobrowser"

    fun providerLabel(provider: String): String = when (provider.lowercase()) {
        PROVIDER_ANIFAM -> "AniFam"
        PROVIDER_CASTLE -> "CASTLE"
        PROVIDER_JIOSAAVN -> "JioSaavn"
        PROVIDER_YTMUSIC -> "YouTube Music"
        PROVIDER_RADIOBROWSER -> "Radio Browser"
        else -> "MovieBox"
    }

    /**
     * Resolves the provider from the selected content's own ID first, then
     * falls back to the active provider.
     */
    fun providerForSubject(subjectId: String, activeProvider: String): String {
        val id = subjectId.lowercase()
        return when {
            id.startsWith("castle_") -> PROVIDER_CASTLE
            id.startsWith("anifam_") -> PROVIDER_ANIFAM
            id.startsWith("moviebox_") || id.startsWith("mb_") -> PROVIDER_MOVIEBOX
            else -> when (activeProvider.lowercase()) {
                PROVIDER_ANIFAM -> PROVIDER_ANIFAM
                PROVIDER_CASTLE -> PROVIDER_CASTLE
                else -> PROVIDER_MOVIEBOX
            }
        }
    }

    /** Strips internal namespace prefixes to expose the provider's real content ID. */
    fun cleanContentId(subjectId: String): String =
        subjectId.removePrefix("moviebox_")
            .removePrefix("mb_")
            .removePrefix("anifam_")
            .removePrefix("castle_")
            .trim()

    /** Rejects unsafe/private values that must never leave the device in a share link. */
    private fun isSafePublicId(value: String): Boolean {
        if (value.isBlank()) return false
        val lower = value.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("content://") || lower.startsWith("file://") ||
            lower.startsWith("local_") || lower.startsWith("/")
        ) return false
        return true
    }

    private fun encodeComponent(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    /**
     * Generates a future-ready watch share URL without modifying the website:
     * `https://itzsnsr.github.io/CineVaultDownload/#watch?provider=moviebox&type=movie&id=CONTENT_ID`
     */
    fun watchUrl(
        provider: String,
        contentId: String,
        type: String = "movie",
        episodeId: String = ""
    ): String {
        val safeProvider = encodeComponent(
            when (provider.lowercase()) {
                PROVIDER_ANIFAM -> PROVIDER_ANIFAM
                PROVIDER_CASTLE -> PROVIDER_CASTLE
                else -> PROVIDER_MOVIEBOX
            }
        )
        val cleanId = cleanContentId(contentId)
        if (!isSafePublicId(cleanId)) return WEBSITE
        val safeType = encodeComponent(type.trim().lowercase().ifEmpty { "movie" })
        val safeId = encodeComponent(cleanId)
        val cleanEp = episodeId.trim()
        val epSuffix = if (isSafePublicId(cleanEp)) "&ep=${encodeComponent(cleanEp)}" else ""
        return "${WEBSITE}#watch?provider=$safeProvider&type=$safeType&id=$safeId$epSuffix"
    }

    /**
     * Generates a future-ready music share URL:
     * `https://itzsnsr.github.io/CineVaultDownload/#music?provider=jiosaavn&type=song&id=TRACK_ID`
     */
    fun musicUrl(
        provider: String,
        contentId: String,
        type: String = "song"
    ): String {
        val cleanProvider = provider.trim().lowercase().ifEmpty { PROVIDER_JIOSAAVN }
        val cleanId = contentId.trim()
        if (!isSafePublicId(cleanId) || cleanProvider == "local") return WEBSITE
        val safeProvider = encodeComponent(cleanProvider)
        val safeType = encodeComponent(type.trim().lowercase().ifEmpty { "song" })
        val safeId = encodeComponent(cleanId)
        return "${WEBSITE}#music?provider=$safeProvider&type=$safeType&id=$safeId"
    }

    /**
     * Generates a future-ready radio share URL:
     * `https://itzsnsr.github.io/CineVaultDownload/#radio?provider=radiobrowser&type=station&id=UUID`
     */
    fun radioUrl(stationUuid: String): String {
        val cleanId = stationUuid.trim()
        if (!isSafePublicId(cleanId)) return WEBSITE
        return "${WEBSITE}#radio?provider=$PROVIDER_RADIOBROWSER&type=station&id=${encodeComponent(cleanId)}"
    }

    fun appShareMessage(): String =
        "Discover movies, series, anime, Live TV, music and radio on AniKuroi.\n$WEBSITE"

    fun titleShareMessage(
        title: String,
        year: String?,
        provider: String,
        contentId: String = "",
        type: String = "movie",
        episodeId: String = ""
    ): String {
        val cleanTitle = title.trim().ifEmpty { "this title" }
        val cleanYear = year?.trim()?.takeIf { value ->
            value.isNotEmpty() && value != "Not available" && value.any { ch -> ch.isDigit() }
        }
        val titleLine = if (cleanYear != null) "$cleanTitle ($cleanYear)" else cleanTitle
        val link = if (contentId.isNotBlank()) watchUrl(provider, contentId, type, episodeId) else WEBSITE
        return "Watch $titleLine on AniKuroi.\nSource: ${providerLabel(provider)}\n$link"
    }

    fun musicShareMessage(
        title: String,
        artist: String = "",
        provider: String,
        contentId: String = "",
        type: String = "song"
    ): String {
        val cleanTitle = title.trim().ifEmpty { "this track" }
        val cleanArtist = artist.trim()
        val label = if (cleanArtist.isNotEmpty()) "$cleanTitle — $cleanArtist" else cleanTitle
        val link = if (contentId.isNotBlank()) musicUrl(provider, contentId, type) else WEBSITE
        return "Listen to $label on AniKuroi.\nSource: ${providerLabel(provider)}\n$link"
    }

    fun radioShareMessage(
        stationName: String,
        country: String = "",
        stationUuid: String = ""
    ): String {
        val cleanName = stationName.trim().ifEmpty { "Live Radio" }
        val label = if (country.isNotBlank()) "$cleanName (${country.trim()})" else cleanName
        val link = if (stationUuid.isNotBlank()) radioUrl(stationUuid) else WEBSITE
        return "Listen live to $label on AniKuroi Radio.\n$link"
    }

    fun shareCineVault(context: Context) {
        shareText(context, appShareMessage(), chooserTitle = "Share AniKuroi")
    }

    fun shareTitle(
        context: Context,
        title: String,
        year: String?,
        provider: String,
        contentId: String = "",
        type: String = "movie",
        episodeId: String = ""
    ) {
        shareText(
            context,
            titleShareMessage(title, year, provider, contentId, type, episodeId),
            chooserTitle = "Share $title"
        )
    }

    fun shareMusic(
        context: Context,
        title: String,
        artist: String = "",
        provider: String,
        contentId: String = "",
        type: String = "song"
    ) {
        shareText(
            context,
            musicShareMessage(title, artist, provider, contentId, type),
            chooserTitle = "Share $title"
        )
    }

    fun shareRadio(
        context: Context,
        stationName: String,
        country: String = "",
        stationUuid: String = ""
    ) {
        shareText(
            context,
            radioShareMessage(stationName, country, stationUuid),
            chooserTitle = "Share $stationName"
        )
    }

    fun shareText(context: Context, text: String, chooserTitle: String = "Share") {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(send, chooserTitle))
        } catch (_: Throwable) {
            // A device without a share target must never crash the app.
        }
    }
}
