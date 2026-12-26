package com.example.music

import com.example.data.model.MusicAudioQuality
import com.example.data.model.MusicQueueItem
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.YouTubeMusicClient
import com.example.data.network.YouTubeStream
import com.example.ui.music.MusicArtworkUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicV6CoreTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        durationSec: Long = 0L,
        source: MusicSource = MusicSource.JIOSAAVN
    ) = MusicTrack(
        id = id,
        source = source,
        title = title,
        artist = artist,
        durationSec = durationSec
    )

    // ---------- MusicMatching ----------

    @Test fun matchingRejectsSameArtistButDifferentRecording() {
        val candidates = listOf(track("1", "Completely Different Song", "Rick Astley", 213))
        val result = MusicMatching.bestMatch(
            candidates,
            MusicMatching.Target("Never Gonna Give You Up", "Rick Astley", 213)
        )
        assertNull(result)
    }

    @Test fun matchingPrefersExactTitleArtistAndDuration() {
        val wrong = track("wrong", "Never Gonna Give You Up (Live)", "Rick Astley", 240, MusicSource.YTMUSIC)
        val cover = track("cover", "Never Gonna Give You Up", "Some Cover Band", 213, MusicSource.YTMUSIC)
        val right = track("right", "Never Gonna Give You Up", "Rick Astley", 213, MusicSource.YTMUSIC)
        val result = MusicMatching.bestMatch(
            listOf(wrong, cover, right),
            MusicMatching.Target("Never Gonna Give You Up", "Rick Astley", 213)
        )
        assertEquals("right", result?.id)
    }

    @Test fun matchingSeparatesVersionTagsAndArtists() {
        assertTrue(MusicMatching.versionTags("Song (Live)").contains("live"))
        assertNotEquals(
            MusicMatching.recordingKey("Song (Live)", "Artist A"),
            MusicMatching.recordingKey("Song", "Artist A")
        )
        assertTrue(MusicMatching.sharesArtist("Rick Astley, Foo", "rick astley"))
        assertFalse(MusicMatching.sharesArtist("Artist A", "Artist B"))
        assertTrue(MusicMatching.durationCompatible(213, 215))
        assertFalse(MusicMatching.durationCompatible(213, 360))
    }

    // ---------- AutoQueuePlanner ----------

    @Test fun refillOnlyWhenAutoQueueEnabledAndNearEnd() {
        assertTrue(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 3, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 0, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = false, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 4, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 4, isRadio = true, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 4, isRadio = false, inFlight = false,
                generatedAhead = AutoQueuePlanner.MAX_GENERATED_AHEAD,
                hasEnabledDiscoverySource = true, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 4, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = false, online = true
            )
        )
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.OFF,
                queueSize = 5, currentIndex = 4, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = false
            )
        )
        // Repeat modes other than OFF own the "what plays next" decision.
        assertFalse(
            AutoQueuePlanner.shouldRefill(
                autoplayEnabled = true, repeatMode = MusicRepeatMode.ALL,
                queueSize = 5, currentIndex = 4, isRadio = false, inFlight = false,
                generatedAhead = 0, hasEnabledDiscoverySource = true, online = true
            )
        )
    }

    @Test fun selectionExcludesQueuedGeneratedDuplicatesAndUnplayable() {
        val queued = track("q1", "Queued Song", "Artist Q")
        val generatedBefore = track("g1", "Old Generated", "Artist G", source = MusicSource.YTMUSIC)
        val radio = track("r1", "Radio Stream", "Station").copy(isRadioStream = true)
        val unavailable = track("u1", "Unavailable", "Artist U").copy(isUnavailable = true)
        val dupInBatch = track("n1", "New Song", "Artist N")
        val dupSameRecording = track("n1b", "New Song", "Artist N", source = MusicSource.YTMUSIC)
        val fresh = track("n2", "Fresh Song", "Artist F", source = MusicSource.YTMUSIC)

        val chosen = AutoQueuePlanner.selectNewTracks(
            candidates = listOf(queued, generatedBefore, radio, unavailable, dupInBatch, dupSameRecording, fresh),
            exclusionKeys = setOf(queued.stableKey),
            generatedHistory = setOf(generatedBefore.stableKey, AutoQueuePlanner.recordingIdentity(generatedBefore)),
            limit = 10
        )
        assertEquals(listOf("n1", "n2"), chosen.map { it.id })
    }

    @Test fun selectionRespectsBatchLimitAndTracksGeneratedUpcoming() {
        val candidates = (1..15).map { track("c$it", "Candidate $it", "Artist $it") }
        val chosen = AutoQueuePlanner.selectNewTracks(candidates, emptySet(), emptySet(), limit = AutoQueuePlanner.MAX_BATCH)
        assertEquals(AutoQueuePlanner.MAX_BATCH, chosen.size)

        val queue = listOf(
            MusicQueueItem(1L, track("a", "A", "X")),
            MusicQueueItem(2L, track("b", "B", "Y")),
            MusicQueueItem(3L, chosen[0]),
            MusicQueueItem(4L, chosen[1])
        )
        val generatedKeys = chosen.map { AutoQueuePlanner.recordingIdentity(it) }.toSet()
        assertEquals(2, AutoQueuePlanner.generatedUpcomingCount(queue, 1, generatedKeys))
        assertEquals(0, AutoQueuePlanner.generatedUpcomingCount(queue, 3, generatedKeys))
        assertEquals(4, AutoQueuePlanner.mergeGenerated(queue, emptyList()).size)
    }

    @Test fun mergeGeneratedMarksOnlyNewAutoQueueItems() {
        val existing = listOf(
            MusicQueueItem(1L, track("a", "A", "X")),
            MusicQueueItem(2L, track("b", "B", "Y"))
        )
        val generated = listOf(
            MusicQueueItem(3L, track("c", "C", "Z")),
            MusicQueueItem(4L, track("d", "D", "W"))
        )
        val merged = AutoQueuePlanner.mergeGenerated(existing, generated)
        assertEquals(4, merged.size)
        assertTrue(merged.take(2).none { it.fromAutoQueue })
        assertTrue(merged.drop(2).all { it.fromAutoQueue })
    }

    @Test fun generatedTracksAreNewAcrossTwoConsecutiveRefills() {
        val firstBatch = (1..10).map { track("yt$it", "Song $it", "Artist $it", source = MusicSource.YTMUSIC) }
        val history = firstBatch.flatMap { listOf(it.stableKey, AutoQueuePlanner.recordingIdentity(it)) }.toMutableSet()
        // Second refill receives the same suggestions plus genuinely new ones.
        val secondCandidates = firstBatch + (11..25).map { track("yt$it", "Song $it", "Artist $it", source = MusicSource.YTMUSIC) }
        val second = AutoQueuePlanner.selectNewTracks(secondCandidates, emptySet(), history, limit = 10)
        assertEquals(10, second.size)
        assertTrue(second.all { it.id !in firstBatch.map { t -> t.id } })
        assertTrue((second.map { it.id }.toSet() intersect firstBatch.map { it.id }.toSet()).isEmpty())
    }

    // ---------- Artwork URLs ----------

    @Test fun artworkUrlNormalizationAndFallbacks() {
        assertEquals("", MusicArtworkUrls.normalize(""))
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            MusicArtworkUrls.normalize("http://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg")
        )
        val saavn = "https://c.saavncdn.com/123/Song-150x150.jpg"
        assertEquals("https://c.saavncdn.com/123/Song-500x500.jpg", MusicArtworkUrls.highRes(saavn))
        assertEquals(
            listOf("https://c.saavncdn.com/123/Song-500x500.jpg", saavn),
            MusicArtworkUrls.candidates(saavn)
        )
        // Underscore resolution tokens (artists/playlists/webradio), query params, and 50x50 -> 150x150 -> 50x50 fallback.
        val artist = "https://c.saavncdn.com/artists/Arijit_Singh_004_50x50.jpg"
        assertEquals("https://c.saavncdn.com/artists/Arijit_Singh_004_500x500.jpg", MusicArtworkUrls.highRes(artist))
        assertEquals(
            listOf(
                "https://c.saavncdn.com/artists/Arijit_Singh_004_500x500.jpg",
                "https://c.saavncdn.com/artists/Arijit_Singh_004_150x150.jpg",
                artist
            ),
            MusicArtworkUrls.candidates(artist)
        )
        val playlistQuery = "http://c.saavncdn.com/editorial/charts_Hindi_150x150.jpg?bch=499428"
        assertEquals(
            "https://c.saavncdn.com/editorial/charts_Hindi_500x500.jpg?bch=499428",
            MusicArtworkUrls.highRes(playlistQuery)
        )
        // JSON literal "null" becomes empty rather than poisoning caches.
        assertEquals("", MusicArtworkUrls.normalize("null"))
        assertEquals(emptyList<String>(), MusicArtworkUrls.candidates("null"))
        // Radio HTTP favicon keeps HTTPS-first + HTTP fallback; playbackCandidates includes HTTP fallback for Radio/Saavn only.
        assertEquals(
            listOf("https://zeno.fm/favicon.ico", "http://zeno.fm/favicon.ico"),
            MusicArtworkUrls.candidates("http://zeno.fm/favicon.ico")
        )
        assertTrue(
            MusicArtworkUrls.playbackCandidates("https://c.saavncdn.com/123/Song-150x150.jpg")
                .contains("http://c.saavncdn.com/123/Song-500x500.jpg")
        )
        // YouTube thumbnails never downgrade to http://.
        assertEquals(
            listOf("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            MusicArtworkUrls.playbackCandidates("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        )
        // Non-saavn URLs keep one candidate and file/content URIs are never rewritten.
        assertEquals(listOf("https://example.com/a.jpg"), MusicArtworkUrls.candidates("https://example.com/a.jpg"))
        assertEquals(listOf("file:///data/art.jpg"), MusicArtworkUrls.candidates("file:///data/art.jpg"))
        assertEquals(listOf("content://media/external/audio/albumart/7"), MusicArtworkUrls.candidates("content://media/external/audio/albumart/7"))
        assertEquals(emptyList<String>(), MusicArtworkUrls.candidates("   "))
        assertEquals(MusicArtworkUrls.ROW_ART_PX, MusicArtworkUrls.tierPxForDp(50f))
        assertEquals(MusicArtworkUrls.CARD_ART_PX, MusicArtworkUrls.tierPxForDp(134f))
        assertEquals(MusicArtworkUrls.HEADER_ART_PX, MusicArtworkUrls.tierPxForDp(148f))
        assertEquals(MusicArtworkUrls.PLAYER_ART_PX, MusicArtworkUrls.tierPxForDp(240f))
    }

    // ---------- YouTube Music stream helpers ----------

    @Test fun parseDurationSecondsHandlesMinuteAndHourForms() {
        assertEquals(213L, YouTubeMusicClient.parseDurationSeconds("3:33"))
        assertEquals(3723L, YouTubeMusicClient.parseDurationSeconds("1:02:03"))
        assertEquals(0L, YouTubeMusicClient.parseDurationSeconds(""))
        assertEquals(0L, YouTubeMusicClient.parseDurationSeconds("not a time"))
        assertEquals(0L, YouTubeMusicClient.parseDurationSeconds("12"))
    }

    @Test fun selectAudioFormatNeverInventsHigherQuality() {
        val aac48 = YouTubeStream("u48", 48, "AAC", "m4a", 139)
        val aac130 = YouTubeStream("u130", 130, "AAC", "m4a", 140)
        val opus160 = YouTubeStream("u160", 160, "Opus", "webm", 251)
        val aac256 = YouTubeStream("u256", 256, "AAC", "m4a", 141)
        val formats = listOf(aac48, aac130, opus160)

        // High / Medium prefer superior Opus 251 (~160 kbps) over AAC 140 (~130 kbps); never invents 320.
        assertEquals(160, YouTubeMusicClient.selectAudioFormat(formats, 320)?.kbps)
        assertEquals("Opus", YouTubeMusicClient.selectAudioFormat(formats, 320)?.codec)
        assertEquals(160, YouTubeMusicClient.selectAudioFormat(formats, 160)?.kbps)
        assertEquals(48, YouTubeMusicClient.selectAudioFormat(formats, 96)?.kbps)
        // High tier picks AAC 256 when actually offered.
        assertEquals(256, YouTubeMusicClient.selectAudioFormat(formats + aac256, 320)?.kbps)
        // Falls back truthfully to AAC 130 when Opus isn't present.
        assertEquals("AAC", YouTubeMusicClient.selectAudioFormat(listOf(aac48, aac130), 160)?.codec)
        assertEquals("webm", YouTubeMusicClient.selectAudioFormat(listOf(opus160), 160)?.format)
        assertNull(YouTubeMusicClient.selectAudioFormat(emptyList(), 160))
    }

    // ---------- Download quality fallback ----------

    @Test fun lowQualityPrefersHighestAvailableBelowOrLowestOffered() {
        val belowLow = MusicDownloadValidator.chooseNearestQuality(MusicAudioQuality.LOW, listOf(160, 320), "JioSaavn")
        assertTrue(belowLow.fellBack)
        assertEquals(160, belowLow.actualKbps)
        val exact = MusicDownloadValidator.chooseNearestQuality(MusicAudioQuality.LOW, listOf(96, 160), "JioSaavn")
        assertFalse(exact.fellBack)
        assertEquals(96, exact.actualKbps)
        val onlyHigh = MusicDownloadValidator.chooseNearestQuality(MusicAudioQuality.LOW, listOf(320), "YouTube Music")
        assertTrue(onlyHigh.fellBack)
        assertEquals(320, onlyHigh.actualKbps)
        assertNotNull(onlyHigh.message)
    }

    // ---------- Metadata mapping (YouTube Music meta runs) ----------

    @Test fun ytSongRowStripsContentTypeAndKeepsFullArtistList() {
        // Live WEB_REMIX shape for "Punchiri": [Title], ["Song", "Eechuu", ", ", "Suhas", " & ", "Chris Wayne"], ["28M plays"]
        val (artist, duration) = YouTubeMusicClient.parseSearchMetaRuns(
            listOf("Song", "Eechuu", ", ", "Suhas", " & ", "Chris Wayne", "28M plays")
        )
        assertEquals("Eechuu, Suhas & Chris Wayne", artist)
        assertEquals(0L, duration)
    }

    @Test fun ytVideoRowDropsLabelViewsAndKeepsDuration() {
        val (artist, duration) = YouTubeMusicClient.parseSearchMetaRuns(
            listOf("Video", "Shankar Mahadevan", " • ", "23M views", "4:49")
        )
        assertEquals("Shankar Mahadevan", artist)
        assertEquals(289L, duration)
        val (artist2, duration2) = YouTubeMusicClient.parseSearchMetaRuns(
            listOf("Mr.Manglish", " & ", "Divya Menon", "167K views", "4:49")
        )
        assertEquals("Mr.Manglish & Divya Menon", artist2)
        assertEquals(289L, duration2)
    }

    @Test fun enrichMetadataOnlyFillsMissingFieldsAndNeverKeepsSongLabel() {
        val yt = track("yt1", "Punchiri", "Song", 0, MusicSource.YTMUSIC).copy(album = "", releaseYear = "")
        val jio = track("jio1", "Punchiri", "Eechuu, Suhas & Chris Wayne", 163, MusicSource.JIOSAAVN)
            .copy(album = "Punchiri", releaseYear = "2026")
        val enriched = MusicMatching.enrichMetadata(yt, jio)
        assertEquals("Eechuu, Suhas & Chris Wayne", enriched.artist)
        assertEquals("Punchiri", enriched.album)
        assertEquals("2026", enriched.releaseYear)
        assertEquals(163L, enriched.durationSec)
        assertTrue(MusicMatching.isPlaceholderArtist("Song"))
        assertTrue(MusicMatching.isPlaceholderArtist("Unknown Artist"))
        assertFalse(MusicMatching.isPlaceholderArtist("Eechuu"))
        // Good discovery metadata is not overwritten.
        val good = yt.copy(artist = "Eechuu", album = "Eechuu Album", artworkUrl = "https://i.ytimg.com/vi/yt1/hqdefault.jpg")
        val kept = MusicMatching.enrichMetadata(good, jio.copy(artworkUrl = "https://c.saavncdn.com/123/Song-150x150.jpg"))
        assertEquals("Eechuu", kept.artist)
        assertEquals("Eechuu Album", kept.album)
        assertEquals("2026", kept.releaseYear)
        assertEquals("https://i.ytimg.com/vi/yt1/hqdefault.jpg", kept.artworkUrl)

        // Missing artworkUrl IS filled from the verified same-recording match.
        val blankArt = yt.copy(artworkUrl = "")
        val filledArt = MusicMatching.enrichMetadata(blankArt, jio.copy(artworkUrl = "https://c.saavncdn.com/123/Song-150x150.jpg"))
        assertEquals("https://c.saavncdn.com/123/Song-150x150.jpg", filledArt.artworkUrl)
    }

    @Test fun downloadEntityFallsBackWhenLocalArtworkFileMissing() {
        val missingLocal = com.example.data.local.MusicDownloadEntity(
            trackKey = "jiosaavn:abc",
            source = "jiosaavn",
            rawId = "abc",
            title = "Song",
            artist = "Artist",
            artworkUrl = "https://c.saavncdn.com/123/Song-150x150.jpg",
            artworkLocalPath = "/nonexistent/path/to/missing_art.jpg",
            localPath = "/nonexistent/path/to/song.m4a"
        )
        assertNull(missingLocal.validArtworkLocalFile())
        assertEquals("https://c.saavncdn.com/123/Song-150x150.jpg", missingLocal.toMusicTrack().artworkUrl)
    }
}
