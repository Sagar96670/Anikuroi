package com.example.data.model

enum class MusicSource(
    val id: String,
    val displayName: String,
    val supportsOfflineDownload: Boolean,
    val supportsDiscovery: Boolean = true,
    val isBuiltIn: Boolean = true
) {
    JIOSAAVN("jiosaavn", "JioSaavn", supportsOfflineDownload = true),
    YTMUSIC("ytmusic", "YouTube Music", supportsOfflineDownload = true),
    LOCAL("local", "Offline library", supportsOfflineDownload = false);

    companion object {
        /**
         * Migrates removed/legacy provider IDs (including retired karaoke providers
         * and unsupported Gaana) safely without silently reassigning track IDs to a
         * different provider.
         */
        fun fromId(id: String?): MusicSource = when (id?.lowercase()) {
            "jiosaavn" -> JIOSAAVN
            "ytmusic" -> YTMUSIC
            "local" -> LOCAL
            "gaana", "karamoe", "karaoke_mugen" -> LOCAL
            else -> JIOSAAVN
        }

        fun isRetiredId(id: String?): Boolean =
            id.equals("karamoe", ignoreCase = true) ||
                id.equals("karaoke_mugen", ignoreCase = true) ||
                id.equals("gaana", ignoreCase = true)
    }
}

enum class MusicCatalogChoice(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    JIOSAAVN("jiosaavn", "JioSaavn"),
    YTMUSIC("ytmusic", "YouTube Music"),
    OFFLINE("offline", "Offline");

    companion object {
        fun fromId(id: String?): MusicCatalogChoice =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO
    }
}

enum class MusicAudioQuality(
    val id: String,
    val shortLabel: String,
    val label: String,
    val targetKbps: Int
) {
    LOW("96", "Low", "Low · 96 kbps (Data saver)", 96),
    STANDARD("160", "Medium", "Medium · 160 kbps (Balanced)", 160),
    HIGH("320", "High", "High · 320 kbps (Best available)", 320);

    companion object {
        fun fromId(id: String?): MusicAudioQuality =
            entries.firstOrNull { it.id == id } ?: HIGH
    }
}

enum class MusicStreamQuality(val id: String, val label: String) {
    AUTO("auto", "Auto (High → Medium → Low)"),
    HIGH("320", "High (320 kbps)"),
    MEDIUM("160", "Medium (160 kbps)"),
    LOW("96", "Low (96 kbps)");

    companion object {
        fun fromId(id: String?): MusicStreamQuality =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class BassMode(val id: String, val label: String) {
    CLEAR_VOCALS("clear_vocals", "Clear Vocals"),
    NATURAL_BALANCE("off", "Natural Balance (Off)"),
    CLEAR_BASS("clear_bass", "Clear Bass"),
    BASS_BOOST("bass_boost", "Bass Boost");

    companion object {
        fun fromId(id: String?): BassMode =
            entries.firstOrNull { it.id == id } ?: NATURAL_BALANCE
    }
}

enum class EnhancementMode(val id: String, val label: String, val description: String) {
    OFF("off", "Off", "Leave audio unchanged."),
    AUTO("auto", "Automatically", "Apply when HD is requested but a lower tier plays."),
    ALWAYS("always", "Always", "Apply gentle enhancement to supported music.");

    companion object {
        fun fromId(id: String?): EnhancementMode =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class CustomMusicProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val enabled: Boolean = true
)

data class MusicTrack(
    val id: String,
    val source: MusicSource,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumId: String = "",
    val artistId: String = "",
    val artworkUrl: String = "",
    val durationSec: Long = 0L,
    val releaseYear: String = "",
    val streamUrl: String? = null,
    val lyricsId: String? = null,
    val hasLyrics: Boolean = false,
    val supports320: Boolean = false,
    val availableBitrates: List<Int> = emptyList(),
    val localPath: String? = null,
    val localFolder: String = "",
    val localFileSize: Long = 0L,
    val isRadioStream: Boolean = false,
    val radioStationUuid: String? = null,
    val radioCountry: String = "",
    val radioLanguage: String = "",
    val radioTags: String = "",
    val radioHomepage: String = "",
    /** Podcast episodes use the shared player but have their own queue and never enter Auto Queue. */
    val isPodcast: Boolean = false,
    val podcastShowId: String? = null,
    val podcastEpisodeKey: String? = null,
    val isUnavailable: Boolean = false,
    val unavailableReason: String = "",
    /** Separate canonical recording identity & resolved playback provider (Issue 08). */
    val canonicalRecordingId: String = "",
    val playbackProvider: MusicSource? = null,
    val playbackId: String = "",
    /** Provider media classification (e.g. MUSIC_VIDEO_TYPE_ATV/OMV/UGC) and play count when supplied. */
    val musicVideoType: String = "",
    val playCount: Long = -1L
) {
    val stableKey: String
        get() = when {
            isPodcast && !podcastEpisodeKey.isNullOrBlank() -> "podcast:$podcastEpisodeKey"
            isRadioStream && !radioStationUuid.isNullOrBlank() -> "radio:$radioStationUuid"
            else -> "${source.id}:$id"
        }

    val isPlayableOffline: Boolean
        get() = !localPath.isNullOrBlank()
}

/** Each entry in the playback queue gets its own unique [occurrenceId] so duplicates stay distinct. */
data class MusicQueueItem(
    val occurrenceId: Long,
    val track: MusicTrack,
    /** True only for tracks appended by the Auto Queue refill (not user/context items). */
    val fromAutoQueue: Boolean = false
)

data class MusicArtist(
    val id: String,
    val source: MusicSource,
    val name: String,
    val subtitle: String = "",
    val artworkUrl: String = "",
    val bio: String = "",
    val topSongs: List<MusicTrack> = emptyList(),
    val albums: List<MusicPlaylist> = emptyList(),
    val singles: List<MusicPlaylist> = emptyList(),
    val relatedArtists: List<MusicArtist> = emptyList()
) {
    val stableKey: String get() = "${source.id}:$id"
}

data class MusicPlaylist(
    val id: String,
    val source: MusicSource,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String = "",
    val isAlbum: Boolean = false,
    val year: String = "",
    val owner: String = "",
    val trackCount: Int = 0,
    val tracks: List<MusicTrack> = emptyList(),
    val localPlaylistId: Long? = null
) {
    val stableKey: String
        get() = if (localPlaylistId != null) "local_pl:$localPlaylistId" else "${source.id}:$id"
}

data class MusicHomeSection(
    val id: String,
    val title: String,
    val items: List<MusicBrowseItem>,
    val isQuickPicks: Boolean = false,
    val isEditorialHero: Boolean = false
)

sealed class MusicBrowseItem {
    data class TrackItem(val track: MusicTrack) : MusicBrowseItem()
    data class PlaylistItem(val playlist: MusicPlaylist) : MusicBrowseItem()
    data class ArtistItem(val artist: MusicArtist) : MusicBrowseItem()
}

data class LrcWord(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class LrcLine(
    val timeMs: Long,
    val text: String,
    val words: List<LrcWord> = emptyList()
)

data class MusicLyrics(
    val plainText: String = "",
    val syncedLines: List<LrcLine> = emptyList(),
    val sourceLabel: String = ""
) {
    val isSynced: Boolean get() = syncedLines.isNotEmpty()
}

enum class MusicDownloadState(val dbValue: String, val label: String) {
    QUEUED("queued", "Queued"),
    PREPARING("preparing", "Preparing"),
    TRANSFERRING("transferring", "Downloading"),
    VALIDATING("validating", "Validating"),
    WAITING_NETWORK("waiting_network", "Waiting for network"),
    PAUSED("paused", "Paused"),
    FAILED("failed", "Failed"),
    CANCELLED("cancelled", "Cancelled"),
    COMPLETED("completed", "Downloaded"),
    MISSING("missing", "File missing");

    val isActive: Boolean get() = this in setOf(QUEUED, PREPARING, TRANSFERRING, VALIDATING, WAITING_NETWORK)

    companion object {
        fun fromDb(value: String?): MusicDownloadState =
            entries.firstOrNull { it.dbValue == value } ?: FAILED
    }
}

data class RadioStation(
    val stationUuid: String,
    val name: String,
    val streamUrl: String,
    val urlResolved: String = "",
    val homepage: String = "",
    val favicon: String = "",
    val country: String = "",
    val countryCode: String = "",
    val language: String = "",
    val tags: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val clickCount: Int = 0
) {
    val bestStreamUrl: String get() = urlResolved.ifBlank { streamUrl }

    fun toMusicTrack(): MusicTrack = MusicTrack(
        id = stationUuid,
        source = MusicSource.LOCAL,
        title = name,
        artist = listOfNotNull(
            language.split(",").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() },
            tags.split(",").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
                ?: country.takeIf { it.isNotBlank() }
        ).joinToString(" · ").ifBlank { "Live Radio" },
        album = country.ifBlank { "Internet Radio" },
        artworkUrl = favicon,
        durationSec = 0L,
        streamUrl = bestStreamUrl,
        isRadioStream = true,
        radioStationUuid = stationUuid,
        radioCountry = country,
        radioLanguage = language,
        radioTags = tags,
        radioHomepage = homepage
    )
}

data class RadioCountry(
    val name: String,
    val code: String,
    val stationCount: Int
)

data class KaraokeRecording(
    val filePath: String,
    val name: String,
    val modeLabel: String, // "Voice only" or "Voice + backing"
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAtMs: Long
)

data class PlaylistImportRow(
    val title: String,
    val artist: String,
    val matchedTrack: MusicTrack? = null,
    val isDuplicate: Boolean = false,
    val candidates: List<MusicTrack> = emptyList(),
    val selected: Boolean = true
)
