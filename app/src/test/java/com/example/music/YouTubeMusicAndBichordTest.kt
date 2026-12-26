package com.example.music

import com.example.data.model.MusicArtist
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.YouTubeMusicClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeMusicAndBichordTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        source: MusicSource = MusicSource.YTMUSIC,
        album: String = "",
        albumId: String = "",
        artistId: String = "",
        durationSec: Long = 210L,
        musicVideoType: String = "MUSIC_VIDEO_TYPE_ATV",
        playCount: Long = -1L
    ) = MusicTrack(
        id = id,
        source = source,
        title = title,
        artist = artist,
        album = album,
        albumId = albumId,
        artistId = artistId,
        durationSec = durationSec,
        musicVideoType = musicVideoType,
        playCount = playCount
    )

    @Test fun parsesYouTubeSongMetadataWithoutLeakingTypeOrStatsIntoArtist() {
        val json = JSONObject(
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": {"videoId": "NqvlLQHZQgw"},
                                  "flexColumns": [
                                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Aaraadhike"}]}}},
                                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [
                                      {"text": "Song"},
                                      {"text": " • "},
                                      {"text": "Sooraj Santhosh", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCartist123", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                                      {"text": ", "},
                                      {"text": "Madhuvanthi Narayan", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCartist456", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                                      {"text": " • "},
                                      {"text": "Ambili (Original Motion Picture Soundtrack)", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_album1", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}},
                                      {"text": " • "},
                                      {"text": "4:21"},
                                      {"text": " • "},
                                      {"text": "18M plays"}
                                    ]}}}
                                  ],
                                  "overlay": {
                                    "musicItemThumbnailOverlayRenderer": {
                                      "content": {
                                        "musicPlayButtonRenderer": {
                                          "playNavigationEndpoint": {
                                            "watchEndpoint": {
                                              "videoId": "NqvlLQHZQgw",
                                              "watchEndpointMusicSupportedConfigs": {
                                                "watchEndpointMusicConfig": {
                                                  "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                                }
                                              }
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        )
        val parsed = YouTubeMusicClient.parseSearchItems(json, limit = 10)
        assertEquals(1, parsed.size)
        val song = parsed.first()
        assertEquals("NqvlLQHZQgw", song.id)
        assertEquals("Aaraadhike", song.title)
        assertEquals("Sooraj Santhosh, Madhuvanthi Narayan", song.artist)
        assertEquals("UCartist123", song.artistId)
        assertEquals("Ambili (Original Motion Picture Soundtrack)", song.album)
        assertEquals("MPREb_album1", song.albumId)
        assertEquals(261L, song.durationSec)
        assertEquals("MUSIC_VIDEO_TYPE_ATV", song.musicVideoType)
        assertEquals(18_000_000L, song.playCount)
        assertFalse(song.artist.contains("Song"))
        assertFalse(song.artist.contains("18M"))
        assertFalse(song.artist.contains("4:21"))
    }

    @Test fun parsesPlayCountsContinuationSuggestionsAndExploreTrending() {
        assertEquals(12_000_000L, YouTubeMusicClient.parsePlayCount("12M plays"))
        assertEquals(1_400_000_000L, YouTubeMusicClient.parsePlayCount("1.4B views"))
        assertEquals(520_000L, YouTubeMusicClient.parsePlayCount("520K plays"))
        assertEquals(12_345L, YouTubeMusicClient.parsePlayCount("12,345 views"))
        assertEquals(-1L, YouTubeMusicClient.parsePlayCount("Song"))

        val contJson = JSONObject(
            """{"continuations":[{"nextContinuationData":{"continuation":"abc_token_123"}}]}"""
        )
        assertEquals("abc_token_123", YouTubeMusicClient.parseContinuationToken(contJson))

        val itemContJson = JSONObject(
            """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"item_tok_99"}}}}"""
        )
        assertEquals("item_tok_99", YouTubeMusicClient.parseContinuationToken(itemContJson))

        val sugJson = JSONObject(
            """
            {
              "contents": [{
                "searchSuggestionsSectionRenderer": {
                  "contents": [
                    {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text":"aara"},{"text":"dhike"}]}, "navigationEndpoint": {"searchEndpoint": {"query": "aaradhike song"}}}},
                    {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text":"aaradhike ambili"}]}}},
                    {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text":"aaradhike song"}]}}}
                  ]
                }
              }]
            }
            """.trimIndent()
        )
        assertEquals(listOf("aaradhike song", "aaradhike ambili"), YouTubeMusicClient.parseSearchSuggestions(sugJson))

        val exploreJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicCarouselShelfRenderer": {
                                "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "New albums"}]}}},
                                "contents": [{"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "wrong123456"}, "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Not Trending"}]}}}]}}]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "Trending"}]}}},
                                "contents": [
                                  {"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "trend123456"}, "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Real Trending Hit"}]}}}, {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Singer X"}, {"text": " • "}, {"text": "3:10"}]}}}]}},
                                  {"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "podca123456"}, "overlay": {"musicItemThumbnailOverlayRenderer": {"content": {"musicPlayButtonRenderer": {"playNavigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"}}}}}}}}, "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Podcast Episode"}]}}}]}}
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        )
        val trending = YouTubeMusicClient.parseExploreTrending(exploreJson)
        assertEquals(1, trending.size)
        assertEquals("trend123456", trending.first().id)
        assertEquals("Singer X", trending.first().artist)
    }

    @Test fun aaradhikeRanksOfficialAboveCoversTutorialsAndUgcAndDeduplicates() {
        val candidates = listOf(
            track("u1", "Aaradhike Guitar Tutorial", "Random Teacher", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("u2", "Aaradhike Cover Version", "Cover Singer", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("omv1", "Aaradhike (Official Video)", "Sooraj Santhosh", musicVideoType = "MUSIC_VIDEO_TYPE_OMV", playCount = 9_000_000L),
            track("atv1", "Aaraadhike", "Sooraj Santhosh", album = "Ambili", artistId = "UC1", albumId = "MPRE1", musicVideoType = "MUSIC_VIDEO_TYPE_ATV", playCount = 15_000_000L),
            track("atv_dup", "Aaraadhike (Official Audio)", "Sooraj Santhosh", album = "Ambili", musicVideoType = "MUSIC_VIDEO_TYPE_ATV", playCount = 1_000_000L)
        )
        val ranked = MusicSearchIntelligence.rankAndFilter(candidates, "Aaradhike")
        assertEquals("atv1", ranked.first().id)
        // Official OMV and duplicate Official Audio collapse with the higher-ranked ATV recording.
        assertFalse(ranked.any { it.id == "atv_dup" })
        assertFalse(ranked.any { it.id == "omv1" })
        assertTrue(ranked.indexOfFirst { it.id == "atv1" } < ranked.indexOfFirst { it.id == "u1" })
        assertTrue(ranked.indexOfFirst { it.id == "atv1" } < ranked.indexOfFirst { it.id == "u2" })

        val omvVsUgc = MusicSearchIntelligence.rankAndFilter(
            candidates.filterNot { it.id == "atv1" || it.id == "atv_dup" },
            "Aaradhike"
        )
        assertEquals("omv1", omvVsUgc.first().id)
    }

    @Test fun medusaRanksDiverseOfficialSongsAndCollapsesSlowedArtistSuffixDuplicates() {
        val candidates = listOf(
            track("s1", "MEDUSA (Slowed)", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("s2", "MEDUSA", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("s3", "MEDUSA (Super Slowed)", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("s4", "MEDUSA (Super Slowed) - DJ Asul", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("z1", "Medusa", "Zak Azoury", musicVideoType = "MUSIC_VIDEO_TYPE_ATV", playCount = 5_000_000L),
            track("a1", "Medusa", "Aiobahn, Cozi Zuehlsdorff", musicVideoType = "MUSIC_VIDEO_TYPE_ATV", playCount = 3_000_000L),
            track("d1", "Medusa", "Dirty Heads", musicVideoType = "MUSIC_VIDEO_TYPE_ATV", playCount = 8_000_000L)
        )
        val ranked = MusicSearchIntelligence.rankAndFilter(candidates, "Medusa")
        // Duplicate "MEDUSA (Super Slowed) - DJ Asul" must collapse with "MEDUSA (Super Slowed)".
        assertFalse(ranked.any { it.id == "s4" })
        // Top 3 must be distinct artists, not DJ Asul spam.
        val top3Artists = ranked.take(3).map { MusicMatching.primaryArtist(it.artist) }
        assertEquals(3, top3Artists.distinct().size)
        // Slowed edits must rank below clean original Medusa recordings.
        val slowedIdx = ranked.indexOfFirst { it.id == "s1" }
        assertTrue(slowedIdx > ranked.indexOfFirst { it.id == "z1" })
        assertTrue(slowedIdx > ranked.indexOfFirst { it.id == "d1" })
    }

    @Test fun artistQueriesIdentifyAndRankArtistTracksFirst() {
        val arijit = listOf(
            track("x1", "Arijit Singh Mashup 1 Hour", "DJ Random", durationSec = 3600L, musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("a1", "Tum Hi Ho", "Arijit Singh", album = "Aashiqui 2", artistId = "UCarijit", playCount = 300_000_000L),
            track("a2", "Kesariya", "Pritam, Arijit Singh", album = "Brahmastra", artistId = "UCpritam", playCount = 250_000_000L)
        )
        val rankedArijit = MusicSearchIntelligence.rankAndFilter(arijit, "Arijit Singh")
        assertTrue(rankedArijit.first().id in setOf("a1", "a2"))
        assertFalse(rankedArijit.first().id == "x1")

        val weeknd = listOf(
            track("w_bad", "The Weeknd Reaction Video", "Reviewer", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("w1", "Blinding Lights", "The Weeknd", album = "After Hours", artistId = "UCwknd", playCount = 900_000_000L)
        )
        assertEquals("w1", MusicSearchIntelligence.rankAndFilter(weeknd, "The Weeknd").first().id)

        val zimmer = listOf(
            track("h_bad", "Hans Zimmer Piano Tutorial", "Tutor", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("h1", "Time", "Hans Zimmer", album = "Inception", artistId = "UChans", playCount = 120_000_000L)
        )
        assertEquals("h1", MusicSearchIntelligence.rankAndFilter(zimmer, "Hans Zimmer").first().id)
    }

    @Test fun aaveshamBgmKeepsScoreTracksAndRejectsUnrelatedJioBgm() {
        val mixed = listOf(
            track("j1", "Mass BGM Ringtone", "Unknown Studio", source = MusicSource.JIOSAAVN, album = "Trending Reels"),
            track("j2", "Love Theme BGM", "Other Composer", source = MusicSource.JIOSAAVN, album = "Another Movie"),
            track("y1", "The Saga Unfolds", "Sushin Shyam", source = MusicSource.YTMUSIC, album = "Aavesham (Original Score)", artistId = "UCsushin"),
            track("j3", "Illuminati (From \"Aavesham\")", "Sushin Shyam, Dabzee", source = MusicSource.JIOSAAVN, album = "Aavesham")
        )
        val ranked = MusicSearchIntelligence.rankAndFilter(mixed, "Aavesham BGM")
        assertEquals(2, ranked.size)
        assertEquals("y1", ranked.first().id)
        assertFalse(ranked.any { it.id == "j1" || it.id == "j2" })
    }

    @Test fun languageTrendingIntentDoesNotRequireTrendingWordInMetadata() {
        val ml = MusicSearchIntelligence.analyzeQuery("Malayalam trending")
        assertEquals(MusicSearchIntelligence.SearchIntentKind.LANGUAGE_TRENDING, ml.kind)
        assertEquals("Malayalam", ml.language)

        val ta = MusicSearchIntelligence.analyzeQuery("Tamil trending")
        assertEquals(MusicSearchIntelligence.SearchIntentKind.LANGUAGE_TRENDING, ta.kind)
        assertEquals("Tamil", ta.language)

        val songs = listOf(
            track("m1", "Illuminati", "Sushin Shyam, Dabzee", album = "Aavesham", playCount = 50_000_000L),
            track("m2", "ആരാധികേ", "Sooraj Santhosh", album = "Ambili", playCount = 20_000_000L)
        )
        val ranked = MusicSearchIntelligence.rankAndFilter(songs, "Malayalam trending")
        assertEquals(2, ranked.size)
    }

    @Test fun typoQueriesMatchRealSongsAndArtists() {
        assertEquals(
            "a1",
            MusicSearchIntelligence.rankAndFilter(
                listOf(
                    track("a1", "Aaraadhike", "Sooraj Santhosh", album = "Ambili"),
                    track("other", "Random Melody", "Other")
                ),
                "Aaradhikee"
            ).single().id
        )
        assertEquals(
            "ar1",
            MusicSearchIntelligence.rankAndFilter(
                listOf(
                    track("ar1", "Tum Hi Ho", "Arijit Singh"),
                    track("other", "Totally Different", "Other Guy")
                ),
                "Arijit Sing"
            ).single().id
        )
        assertEquals(
            "av1",
            MusicSearchIntelligence.rankAndFilter(
                listOf(
                    track("av1", "The Saga Unfolds", "Sushin Shyam", album = "Aavesham (Original Score)"),
                    track("bad", "Random BGM", "Nobody", album = "Other")
                ),
                "Avesham BGM"
            ).single().id
        )
        assertEquals(
            "hz1",
            MusicSearchIntelligence.rankAndFilter(
                listOf(
                    track("hz1", "Cornfield Chase", "Hans Zimmer", album = "Interstellar"),
                    track("bad", "Unrelated Song", "Bob")
                ),
                "Hans Zimer"
            ).single().id
        )
    }

    @Test fun jioSaavnDuplicateRecordingsCollapseToOne() {
        val dupes = listOf(
            track("s1", "Starboy", "The Weeknd, Daft Punk", source = MusicSource.JIOSAAVN, album = "Starboy"),
            track("s2", "Starboy (From \"Starboy\")", "The Weeknd", source = MusicSource.JIOSAAVN, album = "Starboy Deluxe"),
            track("b1", "Blinding Lights", "The Weeknd", source = MusicSource.JIOSAAVN, album = "After Hours"),
            track("b2", "Blinding Lights (Official Audio)", "The Weeknd", source = MusicSource.JIOSAAVN, album = "After Hours"),
            track("b_remix", "Blinding Lights (Remix)", "The Weeknd, Rosalía", source = MusicSource.JIOSAAVN, album = "After Hours")
        )
        val ranked = MusicSearchIntelligence.rankAndFilter(dupes, "The Weeknd")
        assertEquals(3, ranked.size) // Starboy, Blinding Lights, Blinding Lights (Remix)
    }

    @Test fun indicCombiningMarksArePreservedWhileLatinDiacriticsAreStripped() {
        val mlNorm = MusicSearchIntelligence.normalizeText("ആരാധികേ")
        assertEquals("ആരാധികേ", mlNorm)
        val hiNorm = MusicSearchIntelligence.normalizeText("अरिजीत सिंह")
        assertEquals("अरिजीत सिंह", hiNorm)
        val taNorm = MusicSearchIntelligence.normalizeText("தமிழ்")
        assertEquals("தமிழ்", taNorm)
        val teNorm = MusicSearchIntelligence.normalizeText("తెలుగు")
        assertEquals("తెలుగు", teNorm)
        val knNorm = MusicSearchIntelligence.normalizeText("ಕನ್ನಡ")
        assertEquals("ಕನ್ನಡ", knNorm)
        assertEquals("cafe beyonce", MusicSearchIntelligence.normalizeText("Café Beyoncé"))
    }

    @Test fun cacheRespectsTtlExpirationAndLruEviction() {
        var now = 1_000L
        val cache = MusicMemoryCache<String>(maxEntries = 2, ttlMs = 500L, clock = { now })
        cache.put("a", "1")
        cache.put("b", "2")
        assertEquals("1", cache.get("a")) // a becomes MRU, b is LRU
        cache.put("c", "3") // evicts b
        assertNull(cache.get("b"))
        assertEquals("1", cache.get("a"))
        assertEquals("3", cache.get("c"))

        now += 600L // past TTL
        assertNull(cache.get("a"))
        assertEquals(0, cache.size())
    }

    private fun fakeDataSource(
        ytExplore: List<MusicTrack> = emptyList(),
        jioTrending: Map<String, List<MusicTrack>> = emptyMap(),
        jioAlbums: Map<String, List<MusicPlaylist>> = emptyMap(),
        ytSearches: Map<String, List<MusicTrack>> = emptyMap(),
        jioSearches: Map<String, List<MusicTrack>> = emptyMap(),
        ytUpNext: Map<String, List<MusicTrack>> = emptyMap(),
        jioUpNext: Map<String, List<MusicTrack>> = emptyMap(),
        artists: Map<String, MusicArtist> = emptyMap()
    ) = object : BichordRecommendations.DataSource {
        override suspend fun ytExploreTrending(limit: Int) = ytExplore
        override suspend fun ytSearchSongs(query: String, limit: Int) = ytSearches[query].orEmpty()
        override suspend fun ytUpNext(videoId: String, limit: Int) = ytUpNext[videoId].orEmpty()
        override suspend fun jioTrendingSongs(language: String, limit: Int) = jioTrending[language].orEmpty()
        override suspend fun jioTrendingAlbums(language: String, limit: Int) = jioAlbums[language].orEmpty()
        override suspend fun jioSearchSongs(query: String, limit: Int) = jioSearches[query].orEmpty()
        override suspend fun jioUpNext(songId: String) = jioUpNext[songId].orEmpty()
        override suspend fun jioArtistDetails(artistId: String) = artists[artistId]
    }

    @Test fun bichordBuildsAllSevenOrderedSectionsWithGlobalDedupeAndRotation() = runBlocking {
        val t1 = track("yt_t1", "Trend One", "Artist A")
        val t2 = track("yt_t2", "Trend Two", "Artist B")
        val sharedDup = track("jio_dup", "Trend One", "Artist A", source = MusicSource.JIOSAAVN)
        val p1 = track("jio_p1", "Pop One", "Artist C", source = MusicSource.JIOSAAVN)
        val p2 = track("yt_p2", "Pop Two", "Artist D")
        val r1 = track("jio_r1", "Rec One", "Fav Artist", source = MusicSource.JIOSAAVN, artistId = "fav1")
        val r2 = track("jio_r2", "Rec Two", "Fav Artist", source = MusicSource.JIOSAAVN, artistId = "fav1")
        val s1 = track("yt_s1", "Similar One", "Artist E")
        val s2 = track("yt_s2", "Similar Two", "Artist F")
        val n1 = track("yt_n1", "New Song 1", "Artist G")
        val n2 = track("yt_n2", "New Song 2", "Artist H")
        val reg1 = track("jio_ml1", "Mal Song", "Artist I", source = MusicSource.JIOSAAVN)
        val reg2 = track("jio_ta1", "Tam Song", "Artist J", source = MusicSource.JIOSAAVN)
        val bgm1 = track("yt_b1", "Epic Score", "Composer K", album = "Movie (Original Score)")
        val bgm2 = track("yt_b2", "Hero Theme", "Composer L", album = "Movie Soundtrack")

        val ds = fakeDataSource(
            ytExplore = listOf(t1, t2),
            jioTrending = mapOf("Malayalam" to listOf(sharedDup, p1, reg1), "Tamil" to listOf(reg2)),
            ytSearches = mapOf(
                "top Malayalam songs" to listOf(p2),
                "new Malayalam songs 2026" to listOf(n1, n2),
                "Malayalam BGM" to listOf(bgm1),
                "Malayalam movie soundtrack" to listOf(bgm2)
            ),
            ytUpNext = mapOf("seed1234567" to listOf(s1, s2)),
            artists = mapOf(
                "fav1" to MusicArtist("fav1", MusicSource.JIOSAAVN, "Fav Artist", topSongs = listOf(r1, r2))
            )
        )
        val baseReq = BichordRecommendations.Request(
            languages = listOf("Malayalam", "Tamil"),
            jioEnabled = true,
            ytEnabled = true,
            favoriteArtists = listOf(BichordRecommendations.TasteArtist("Fav Artist", "fav1", MusicSource.JIOSAAVN)),
            currentTrack = track("seed1234567", "Seed Track", "Artist S"),
            year = 2026,
            refreshNonce = 0
        )

        val sections = BichordRecommendations.build(baseReq, ds)
        assertEquals(
            listOf(
                "Trending Now",
                "Popular Songs",
                "Recommended For You",
                "Similar Songs & Artists",
                "Recently Released",
                "Regional Music",
                "Soundtracks & BGM"
            ),
            sections.map { it.title }
        )

        // Global dedupe: no track stableKey or canonical key repeats across sections.
        val allTracks = sections.flatMap { sec -> sec.items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track } }
        assertEquals(allTracks.size, allTracks.map { it.stableKey }.distinct().size)
        assertEquals(allTracks.size, allTracks.map { MusicSearchIntelligence.canonicalRecordingKey(it) }.distinct().size)
        assertFalse(allTracks.any { it.id == "jio_dup" })

        // Rotation changes order inside sections without inventing or dropping content.
        val rotated = BichordRecommendations.build(baseReq.copy(refreshNonce = 1), ds)
        val origTrending = sections.first().items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track.id }
        val rotTrending = rotated.first().items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track.id }
        assertNotEquals(origTrending, rotTrending)
        assertEquals(origTrending.toSet(), rotTrending.toSet())
    }

    @Test fun bichordWeightsFavoritesOverLikesOverHistoryAndOmitsEmptySections() = runBlocking {
        val ranked = BichordRecommendations.rankTasteArtists(
            favoriteArtists = listOf(BichordRecommendations.TasteArtist("FavOne", "1")),
            liked = listOf(track("l1", "Song L", "LikedOne")),
            history = listOf(track("h1", "Song H", "HistoryOne"))
        )
        assertEquals(listOf("FavOne", "LikedOne", "HistoryOne"), ranked.map { it.name })
        assertTrue(ranked[0].weight > ranked[1].weight)
        assertTrue(ranked[1].weight > ranked[2].weight)

        val album = MusicPlaylist("album:1", MusicSource.JIOSAAVN, "Latest Album", isAlbum = true, year = "2026")
        val ds = fakeDataSource(jioAlbums = mapOf("Malayalam" to listOf(album)))
        val sections = BichordRecommendations.build(
            BichordRecommendations.Request(
                languages = listOf("Malayalam"),
                jioEnabled = true,
                ytEnabled = false,
                year = 2026
            ),
            ds
        )
        // Only Recently Released (from JioSaavn trending albums) exists; empty sections omitted.
        assertEquals(listOf("Recently Released"), sections.map { it.title })
        val item = sections.first().items.single()
        assertTrue(item is MusicBrowseItem.PlaylistItem)
        assertEquals("Latest Album", (item as MusicBrowseItem.PlaylistItem).playlist.title)
        assertNotNull(item.playlist.id)
    }

    @Test fun strictFallbackRejectsSoloOrWrongLanguageVersionForCollaboration() {
        val target = MusicMatching.Target("Jalebi Baby", "Tesher, Jason Derulo", durationSec = 189L)
        val soloPunjabi = track(
            id = "jio_solo",
            title = "Jalebi Baby",
            artist = "Tesher",
            source = MusicSource.JIOSAAVN,
            album = "Jalebi Baby",
            durationSec = 187L
        )
        val punjabiLabeled = track(
            id = "jio_pa",
            title = "Jalebi Baby (Punjabi)",
            artist = "Tesher, Jason Derulo",
            source = MusicSource.JIOSAAVN,
            durationSec = 189L
        )
        val exactCollab = track(
            id = "jio_en",
            title = "Jalebi Baby",
            artist = "Tesher, Jason Derulo",
            source = MusicSource.JIOSAAVN,
            album = "Jalebi Baby",
            durationSec = 189L
        )

        // Strict fallback must reject solo Tesher so YouTube Music plays the real collab!
        assertNull(MusicMatching.bestStrictMatch(listOf(soloPunjabi), target))
        // When exact collab exists, strict match accepts it.
        assertEquals("jio_en", MusicMatching.bestStrictMatch(listOf(soloPunjabi, exactCollab), target)?.id)
        // Explicit conflicting language markers must also be rejected.
        val englishTarget = MusicMatching.Target("Jalebi Baby (English)", "Tesher, Jason Derulo", durationSec = 189L)
        assertNull(MusicMatching.bestStrictMatch(listOf(punjabiLabeled), englishTarget))
    }

    @Test fun youtubeAuthBuildsValidSapisidHashAndRadioMatchesMalayalam() {
        val cookie = "SAPISID=abc123; __Secure-1PAPISID=p1; __Secure-3PAPISID=p3"
        assertTrue(YouTubeMusicAuth.hasApiSid(cookie))
        assertFalse(YouTubeMusicAuth.hasApiSid("VISITOR_INFO1_LIVE=xyz"))
        val auth = YouTubeMusicAuth.buildAuthorizationHeader(cookie, timestampSec = 1_700_000_000L)
        assertNotNull(auth)
        assertTrue(auth!!.contains("SAPISIDHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID1PHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID3PHASH 1700000000_"))
        assertEquals("12345", YouTubeMusicAuth.normalizeDataSyncId("12345||67890"))

        assertTrue(com.example.data.network.RadioBrowserClient.stationMatchesLanguage("malayalam", "Malayalam"))
        assertTrue(com.example.data.network.RadioBrowserClient.stationMatchesLanguage("ml", "Malayalam"))
        assertTrue(com.example.data.network.RadioBrowserClient.stationMatchesLanguage("english,malayalam", "Malayalam"))
        assertFalse(com.example.data.network.RadioBrowserClient.stationMatchesLanguage("tamil", "Malayalam"))
        // Blank language falls back to languagecodes inside parseStations.
        val parsed = com.example.data.network.RadioBrowserClient.parseStations(
            """[{"stationuuid":"u1","name":"Ananthapuri FM","url":"https://stream/a","language":"","languagecodes":"ml","countrycode":"IN"}]"""
        )
        assertEquals(1, parsed.size)
        assertTrue(com.example.data.network.RadioBrowserClient.stationMatchesLanguage(parsed.first().language, "Malayalam"))
    }

    @Test fun cardShelfTopSongRejectsArtistCardsAndPreservesVideoVsSongType() {
        val songCardJson = JSONObject(
            """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"musicCardShelfRenderer":{
                "title":{"runs":[{"text":"Jalebi Baby","navigationEndpoint":{"watchEndpoint":{"videoId":"Jk10NSyYTcU"}}}]},
                "subtitle":{"runs":[{"text":"Song"},{"text":" • "},{"text":"Tesher & Jason Derulo"},{"text":" • "},{"text":"2:50"}]}
              }}
            ]}}}}]}}}
            """.trimIndent()
        )
        val parsedSong = YouTubeMusicClient.parseSearchItems(songCardJson, limit = 5)
        assertEquals(1, parsedSong.size)
        assertEquals("MUSIC_VIDEO_TYPE_ATV", parsedSong.first().musicVideoType)
        assertEquals(170L, parsedSong.first().durationSec)

        val videoCardJson = JSONObject(
            """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"musicCardShelfRenderer":{
                "title":{"runs":[{"text":"Medusa","navigationEndpoint":{"watchEndpoint":{"videoId":"0yVQfdUNDDM"}}}]},
                "subtitle":{"runs":[{"text":"Video"},{"text":" • "},{"text":"Zak Azoury"},{"text":" • "},{"text":"2:55"}]}
              }}
            ]}}}}]}}}
            """.trimIndent()
        )
        assertEquals("MUSIC_VIDEO_TYPE_OMV", YouTubeMusicClient.parseSearchItems(videoCardJson, limit = 5).first().musicVideoType)

        val artistCardJson = JSONObject(
            """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"musicCardShelfRenderer":{
                "title":{"runs":[{"text":"The Weeknd"}]},
                "subtitle":{"runs":[{"text":"Artist"},{"text":" • "},{"text":"50M monthly audience"}]},
                "buttons":[{"buttonRenderer":{"command":{"watchEndpoint":{"videoId":"J7p4bzqLvCw"}}}}]
              }}
            ]}}}}]}}}
            """.trimIndent()
        )
        assertTrue(YouTubeMusicClient.parseSearchItems(artistCardJson, limit = 5).isEmpty())
    }

    @Test fun rankPreservingResultsKeepsRelatedSongsAndRemixesForSeeAll() {
        val list = listOf(
            track("jb1", "Jalebi Baby", "Tesher", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("jb2", "Jalebi Baby", "Tesher, Jason Derulo", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("rel1", "Habibi Drip", "Dabzee, Ribin Richard", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("rel2", "Arabic Kuthu", "Anirudh Ravichander", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("rem1", "Jalebi Baby (Slowed + Reverb)", "DJ Fan", musicVideoType = "MUSIC_VIDEO_TYPE_OMV")
        )
        val ranked = MusicSearchIntelligence.rankPreservingResults(list, "Jalebi Baby")
        // Exact official tracks must lead, AND related/regional + remix tracks must remain for See all!
        assertEquals(5, ranked.size)
        assertTrue(ranked.take(2).map { it.id }.containsAll(listOf("jb1", "jb2")))
        assertTrue(ranked.map { it.id }.containsAll(listOf("rel1", "rel2", "rem1")))

        // BGM intent still strictly rejects unrelated BGM rows.
        val bgmMixed = listOf(
            track("bad", "Mass BGM Ringtone", "Unknown", source = MusicSource.JIOSAAVN, album = "Reels"),
            track("good", "The Saga Unfolds", "Sushin Shyam", album = "Aavesham (Original Score)")
        )
        assertEquals(listOf("good"), MusicSearchIntelligence.rankPreservingResults(bgmMixed, "Aavesham BGM").map { it.id })
    }

    @Test fun illuminattiKeepsSushinShyamFirstOnYouTubeAndJioSaavn() {
        val ytRaw = listOf(
            track("S1jo8K4kDJc", "Illuminati (From \"Aavesham\")", "Sushin Shyam, Dabzee & Vinayak Sasikumar", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("Xkwq6kqDlkQ", "Armadham", "Sushin Shyam & Pranavam Sasi", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("1lmQLTNX4F8", "FUNK DO ILLUMINATI (Slowed)", "DJ MRW, MC TOKYO", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("5sbRJqdTNqE", "Illuminati", "Vacuum", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("kara0000001", "Illuminatti", "KARASUJA", musicVideoType = "MUSIC_VIDEO_TYPE_ATV")
        )
        // Provider-order ranker keeps YouTube #1 Sushin Shyam #1, keeps direct title matches
        // ahead of related songs without query words, and demotes slowed edits below clean hits.
        val ytRanked = MusicSearchIntelligence.rankProviderResults(ytRaw, "Illuminatti")
        assertEquals("S1jo8K4kDJc", ytRanked.first().id)
        assertTrue(ytRanked.indexOfFirst { it.id == "5sbRJqdTNqE" } < ytRanked.indexOfFirst { it.id == "Xkwq6kqDlkQ" })
        assertTrue(ytRanked.indexOfFirst { it.id == "1lmQLTNX4F8" } > ytRanked.indexOfFirst { it.id == "Xkwq6kqDlkQ" })

        // Onam mood & Poomaram: direct matches stay ahead of unrelated/related suggestions.
        val onamRanked = MusicSearchIntelligence.rankProviderResults(
            listOf(
                track("kan1", "Kanmanipoove (From \"Thudarum\")", "Jakes Bejoy, M.G. Sreekumar"),
                track("onam1", "Onam Mood (From \"Sahasam\")", "Bibin Ashok, Fejo")
            ),
            "Onam mood"
        )
        assertEquals(listOf("onam1", "kan1"), onamRanked.map { it.id })

        val poomaramRanked = MusicSearchIntelligence.rankProviderResults(
            listOf(
                track("adana1", "Adana Kandalum (From \"Vedikkettu\")", "Shibu Pularkazhcha"),
                track("onath1", "Onathumbi Paadoo", "S P Venkitesh, K J Yesudas"),
                track("poo1", "Poomaram (From \"Poomaram\")", "Faisal Razi, Aashaan Babu & Dayal Singh")
            ),
            "Poomaram"
        )
        assertEquals(listOf("poo1", "adana1", "onath1"), poomaramRanked.map { it.id })

        // Even strict scoreTrack/rankAndFilter no longer lets zero-play English/typo rows beat Aavesham #1!
        val ytScored = MusicSearchIntelligence.rankAndFilter(
            listOf(
                track("5sbRJqdTNqE", "Illuminati", "Vacuum", playCount = 50_000L),
                track("S1jo8K4kDJc", "Illuminati (From \"Aavesham\")", "Sushin Shyam, Dabzee & Vinayak Sasikumar", playCount = 476_000_000L),
                track("kara0000001", "Illuminatti", "KARASUJA", playCount = 0L)
            ),
            "Illuminatti"
        )
        assertEquals("S1jo8K4kDJc", ytScored.first().id)

        val jioRaw = listOf(
            track("jio_aav", "Illuminati", "Vinayak Sasikumar, Sushin Shyam, Dabzee", source = MusicSource.JIOSAAVN, playCount = 21_748_250L),
            track("jio_hin", "Illuminati", "Kalpya, Demyth", source = MusicSource.JIOSAAVN, playCount = 14_119L),
            track("jio_kar", "Illuminatti", "KARASUJA", source = MusicSource.JIOSAAVN, playCount = -1L)
        )
        assertEquals("jio_aav", MusicSearchIntelligence.rankProviderResults(jioRaw, "Illuminatti").first().id)
        assertEquals("jio_aav", MusicSearchIntelligence.rankAndFilter(jioRaw, "Illuminatti").first().id)
    }

    @Test fun medusaPreservesZakTopDemotesSlowedVariantsAndDedupesDashArtistSuffix() {
        val raw = listOf(
            track("zak1", "Medusa", "Zak Azoury", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("asul_s", "MEDUSA (Slowed)", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("asul_ss", "MEDUSA (Super Slowed)", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("asul_ss_dup", "MEDUSA (Super Slowed) - DJ Asul", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_OMV"),
            track("asul_clean", "MEDUSA", "DJ Asul", musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
            track("jmh", "Medusa", "John Michael Howell", musicVideoType = "MUSIC_VIDEO_TYPE_ATV")
        )
        val ranked = MusicSearchIntelligence.rankProviderResults(raw, "Medusa")
        assertEquals(listOf("zak1", "asul_clean", "jmh", "asul_s", "asul_ss"), ranked.map { it.id })

        // Remixes & Videos section keeps YouTube's remix order while still demoting tutorials.
        val remixRaw = listOf(
            track("r1", "Illuminati (Bass Boosted)", "X Bass", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("tut", "Illuminati Guitar Tutorial", "Teacher", musicVideoType = "MUSIC_VIDEO_TYPE_UGC"),
            track("r2", "Illuminati Slowed + Reverb", "Editz", musicVideoType = "MUSIC_VIDEO_TYPE_UGC")
        )
        assertEquals(
            listOf("r1", "r2", "tut"),
            MusicSearchIntelligence.rankProviderResults(remixRaw, "Illuminatti", allowRemixesAndEdits = true).map { it.id }
        )

        // BGM intent remains strictly gated under rankProviderResults.
        val bgmMixed = listOf(
            track("bad", "Mass BGM Ringtone", "Unknown", source = MusicSource.JIOSAAVN, album = "Reels"),
            track("good", "The Saga Unfolds", "Sushin Shyam", album = "Aavesham (Original Score)")
        )
        assertEquals(listOf("good"), MusicSearchIntelligence.rankProviderResults(bgmMixed, "Aavesham BGM").map { it.id })
    }

    @Test fun parseSearchItemsPreserveOrderKeepsSoloAndCollabAndDocumentOrder() {
        val json = JSONObject(
            """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"musicShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"uGqbJwo3EhQ"},"flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Jalebi Baby"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Tesher"},{"text":" • "},{"text":"3:10"}]}}}
                ]}},
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"Jk10NSyYTcU"},"flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Jalebi Baby"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Tesher & Jason Derulo"},{"text":" • "},{"text":"2:50"}]}}}
                ]}}
              ]}}
            ]}}}}]}}}
            """.trimIndent()
        )
        val parsed = YouTubeMusicClient.parseSearchItems(json, limit = 10, preserveOrder = true)
        assertEquals(listOf("uGqbJwo3EhQ", "Jk10NSyYTcU"), parsed.map { it.id })
    }

    @Test fun hlsAudioPlaylistPickerAndTransportDetectionWorkCleanly() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/233/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="233",NAME="Default"
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
            https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/229/playlist/index.m3u8
        """.trimIndent()
        val high = YouTubeMusicClient.extractHlsAudioPlaylistUrl(master, preferredKbps = 160)
        assertEquals(234, high?.second)
        assertTrue(high!!.first.contains("/itag/234/"))
        val low = YouTubeMusicClient.extractHlsAudioPlaylistUrl(master, preferredKbps = 96)
        assertEquals(233, low?.second)
        assertTrue(low!!.first.contains("/itag/233/"))

        assertTrue(YouTubeMediaTransport.isHlsUrl(high.first))
        assertFalse(YouTubeMediaTransport.isChunkedGoogleVideo(high.first))
        assertTrue(YouTubeMediaTransport.isChunkedGoogleVideo("https://rr1---sn-abc.googlevideo.com/videoplayback?c=VISIONOS&cver=1.02&clen=3000000"))
        assertTrue(YouTubeMediaTransport.VISIONOS_UA.startsWith("com.google.visionos.youtube/1.02"))
    }
}
