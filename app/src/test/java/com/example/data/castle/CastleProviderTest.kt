package com.example.data.castle

import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.StreamItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastleProviderTest {

    private val sampleCatalog = """
        {
          "version": 1,
          "sections": [
            { "id": "trending", "title": "Trending on CASTLE", "items": ["m1", "s1"] },
            { "id": "movies", "title": "Movies", "items": ["m1"] }
          ],
          "subjects": {
            "m1": {
              "id": "m1",
              "title": "Fixture Movie",
              "type": "movie",
              "year": "2025",
              "rating": "8.1",
              "genres": ["Sci-Fi", "Thriller"],
              "tint": "#1E3A5F",
              "duration": "120 min",
              "audio": ["English", "Hindi"],
              "playback": {
                "streams": [
                  { "quality": "1080p", "url": "https://example.com/movie-1080.mp4", "size": "Sample" },
                  { "quality": "720p", "url": "https://example.com/movie-720.mp4", "size": "Sample" }
                ],
                "subtitles": [
                  { "language": "English", "url": "http://127.0.0.1:3000/castle-subtitle/en.vtt", "format": "vtt" }
                ]
              }
            },
            "s1": {
              "id": "s1",
              "title": "Fixture Series",
              "type": "series",
              "genres": ["Drama"],
              "seasons": [
                {
                  "number": 1,
                  "episodes": [
                    {
                      "number": 1,
                      "title": "Pilot",
                      "playback": {
                        "streams": [
                          { "quality": "720p", "url": "https://example.com/ep1.mp4" }
                        ],
                        "subtitles": []
                      }
                    },
                    {
                      "number": 2,
                      "title": "Second",
                      "playback": {
                        "streams": [
                          { "quality": "720p", "url": "https://example.com/ep2.mp4" }
                        ],
                        "subtitles": []
                      }
                    }
                  ]
                }
              ]
            }
          }
        }
    """.trimIndent()

    private fun fixtureSource(json: String = sampleCatalog) = object : CastleDataSource {
        override val name = "test-fixture"
        override fun loadCatalog(): String = json
    }

    /** Live fake that never touches the network. */
    private class FakeLiveProvider(
        private val fail: Boolean = false
    ) : CastleLiveProvider {
        val searchPages = mutableListOf<Int>()

        override suspend fun getTrending(page: Int): List<MovieSubject> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(liveSubject("101", "Live Trending"))
        }

        override suspend fun getHomeSections(page: Int): List<CategorySection> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(CategorySection(title = "Trending", type = "CASTLE_SECTION", items = getTrending(page)))
        }

        override suspend fun getCategorySections(categoryId: Int, page: Int): List<CategorySection> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(CategorySection(title = "Live Section", type = "CASTLE_SECTION", items = getTrending(page)))
        }

        override suspend fun getCategoryList(categoryId: Int, page: Int, size: Int): List<MovieSubject> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(liveSubject("102", "Live Category $categoryId p$page"))
        }

        override suspend fun getRecommendations(subjectId: String): List<MovieSubject> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(liveSubject("103", "Live Recommendation"))
        }

        override suspend fun search(query: String, page: Int): List<MovieSubject> {
            searchPages.add(page)
            if (fail) throw CastleUnavailableException("live offline")
            return if (page == 2) emptyList() else {
                List(30) { i -> liveSubject("2$i", "Live $query $i") }
            }
        }

        override suspend fun getDetail(subjectId: String): MovieSubject? {
            if (fail) throw CastleUnavailableException("live offline")
            return liveSubject("101", "Live Detail")
        }

        override suspend fun getEpisodes(subjectId: String, season: Int): List<Episode> {
            if (fail) throw CastleUnavailableException("live offline")
            return listOf(
                Episode(episodeId = "castle_101_ep1", title = "Live Ep 1", episodeNumber = 1, seasonNumber = season)
            )
        }

        override suspend fun getPlayInfo(subjectId: String, season: Int, episode: Int, resourceId: String?): PlayInfo {
            if (fail) throw CastleUnavailableException("live offline")
            return PlayInfo(
                streamList = listOf(StreamItem(quality = "1080p", url = "https://example.com/live-1080.m3u8")),
                subTitleList = emptyList()
            )
        }

        private fun liveSubject(id: String, name: String) = MovieSubject(
            id = "castle_$id",
            name = name,
            poster = "https://example.com/$id.jpg",
            isTvShow = false
        )
    }

    @Test fun parserMapsMoviesSeriesEpisodesAndStreams() {
        val catalog = CastleCatalogParser.parse(sampleCatalog)
        assertEquals(2, catalog.subjects.size)
        val movie = catalog.subjects.getValue("m1")
        assertFalse(movie.isSeries)
        assertEquals(2, movie.playback?.streams?.size)
        assertEquals(1, movie.playback?.subtitles?.size)
        val series = catalog.subjects.getValue("s1")
        assertTrue(series.isSeries)
        assertEquals(2, series.seasons.first().episodes.size)
        assertEquals("Second", series.seasons.first().episodes[1].title)
    }

    @Test fun parserRejectsBrokenCatalog() {
        val error = runCatching { CastleCatalogParser.parse("{not-json") }.exceptionOrNull()
        assertTrue(error is CastleCatalogException)
        val noSubjects = runCatching { CastleCatalogParser.parse("{\"version\":1,\"subjects\":{}}") }.exceptionOrNull()
        assertTrue(noSubjects is CastleCatalogException)
    }

    @Test fun fixtureRepositoryNamespacesIdsAndIsolatesData() = runBlocking {
        val repo = CastleRepository(context = null, dataSource = fixtureSource(), liveEnabled = false)
        val trending = repo.getTrending()
        assertTrue(trending.isNotEmpty())
        assertTrue(trending.all { it.id.startsWith("castle_") })

        val detail = repo.getDetail("castle_m1")
        assertNotNull(detail)
        assertEquals("Fixture Movie", detail!!.name)
        assertEquals("castle_m1", detail.id)
        assertFalse(detail.isTvShow)

        val episodes = repo.getEpisodes("castle_s1", 1)
        assertEquals(2, episodes.size)
        assertEquals("castle_s1_S1_E2", episodes[1].episodeId)
        assertEquals(2, episodes[1].episodeNumber)
    }

    @Test fun fixturePlayInfoReturnsQualitiesSubtitlesAndEmptyForMissingEpisode() = runBlocking {
        val repo = CastleRepository(context = null, dataSource = fixtureSource(), liveEnabled = false)
        val movieInfo = repo.getPlayInfo("castle_m1", 0, 0)
        assertEquals(listOf("1080p", "720p"), movieInfo.streamList.map { it.quality })
        assertEquals("https://example.com/movie-1080.mp4", movieInfo.streamList.first().url)
        assertEquals("English", movieInfo.subTitleList.first().language)

        val epInfo = repo.getPlayInfo("castle_s1", 1, 2)
        assertEquals("https://example.com/ep2.mp4", epInfo.streamList.first().url)

        val emptyInfo = repo.getPlayInfo("castle_missing", 0, 0)
        assertTrue(emptyInfo.streamList.isEmpty())
        assertNotNull(repo.lastError)
    }

    @Test fun fixtureSearchSuggestionsAndCategoryFiltersWork() = runBlocking {
        val repo = CastleRepository(context = null, dataSource = fixtureSource(), liveEnabled = false)
        val found = repo.search("fixture")
        assertFalse(found.failed)
        assertEquals(2, found.items.size)
        assertTrue(found.items.all { it.id.startsWith("castle_") })

        val movies = repo.getCategoryList(CastleRepository.CATEGORY_MOVIES)
        assertEquals(listOf("castle_m1"), movies.map { it.id })
        val series = repo.getCategoryList(CastleRepository.CATEGORY_SERIES)
        assertEquals(listOf("castle_s1"), series.map { it.id })
        val sciFi = repo.getCategoryList(11) // Sci-Fi genre category
        assertEquals(listOf("castle_m1"), sciFi.map { it.id })

        assertEquals(listOf("Fixture Movie", "Fixture Series"), repo.getSearchSuggestions(null))
        assertEquals(listOf("Fixture Series"), repo.getSearchSuggestions("ser"))
    }

    @Test fun fixtureFailureIsContainedAndReportsError() = runBlocking {
        val failing = object : CastleDataSource {
            override val name = "broken"
            override fun loadCatalog(): String = throw CastleUnavailableException("fixture offline")
        }
        val repo = CastleRepository(context = null, dataSource = failing, liveEnabled = false)
        assertTrue(repo.getTrending().isEmpty())
        assertTrue(repo.getHomeSections().isEmpty())
        val search = repo.search("fixture")
        assertTrue(search.failed)
        assertTrue(search.items.isEmpty())
        assertEquals("fixture offline", repo.lastError)
        assertNull(repo.getDetail("castle_m1"))
    }

    @Test fun liveProviderIsWiredForMetadataPlaybackAndPagination() = runBlocking {
        val live = FakeLiveProvider()
        val repo = CastleRepository(context = null, dataSource = fixtureSource(), liveProvider = live, liveEnabled = true)

        assertEquals("Live Trending", repo.getTrending().first().name)
        assertEquals("Live Category 2 p1", repo.getCategoryList(2).first().name)
        assertEquals("Live Detail", repo.getDetail("101")!!.name)
        assertEquals("castle_101", repo.getDetail("101")!!.id)
        assertEquals("Live Ep 1", repo.getEpisodes("101", 1).first().title)
        assertEquals(
            "https://example.com/live-1080.m3u8",
            repo.getPlayInfo("101", 1, 1, null).streamList.first().url
        )

        val page1 = repo.search("live", 1)
        assertEquals(30, page1.items.size)
        assertTrue(page1.hasMore)
        assertFalse(page1.failed)
        val page2 = repo.search("live", 2)
        assertTrue(page2.items.isEmpty())
        assertFalse(page2.hasMore)
        assertEquals(listOf(1, 2), live.searchPages)
        assertNull(repo.lastError)
    }

    @Test fun liveFailureFallsBackToFixturesAndRetriesLiveOnNextCall() = runBlocking {
        val failingLive = FakeLiveProvider(fail = true)
        val repo = CastleRepository(
            context = null,
            dataSource = fixtureSource(),
            liveProvider = failingLive,
            liveEnabled = true
        )
        // Fixture content is shown while the live service is down.
        val home = repo.getHomeSections()
        assertTrue(home.any { sec -> sec.items.any { it.name == "Fixture Movie" } })
        // Search with no fixture match reports the live failure so retry UI is shown.
        val search = repo.search("nothing-matches-this")
        assertTrue(search.failed)
        assertTrue(search.items.isEmpty())
        // Playback of a live id is empty and keeps the live error message.
        val info = repo.getPlayInfo("castle_999", 0, 0)
        assertTrue(info.streamList.isEmpty())
        assertEquals("live offline", repo.lastError)

        // Fixture ids still resolve from the fallback catalog.
        assertEquals("Fixture Movie", repo.getDetail("castle_m1")!!.name)
    }

    @Test fun liveProviderConfigIsEnabled() {
        assertTrue(CastleProviderConfig.LIVE_ENABLED)
        assertTrue(CastleProviderConfig.FIXTURE_FALLBACK_ENABLED)
    }

    @Test fun castleEpisodeMetadataSeparatesPremiumResolutions() {
        val videos = org.json.JSONArray(
            """[
              {"resolution":1,"resolutionDescription":"SD 480P","premiumProPermission":false},
              {"resolution":2,"resolutionDescription":"HD 720P","premiumProPermission":false},
              {"resolution":3,"resolutionDescription":"FHD 1080P","premiumProPermission":true}
            ]"""
        )
        val options = castleVideoOptions(videos)
        assertEquals(listOf(1, 2, 3), options.map { it.code })
        assertEquals(listOf(1, 2), options.filter { !it.premium }.map { it.code })
        assertTrue(castleVideoOptions(null).isEmpty())
    }

    @Test fun castleQualityLabelComesFromRealCdnPath() {
        assertEquals(480, castleResolutionFromUrl("https://img1.hscow.com/hls/abc/480/index_287.m3u8"))
        assertEquals(1080, castleResolutionFromUrl("https://cdn.example/video_1080P/index.m3u8"))
        assertNull(castleResolutionFromUrl("https://img1.hscow.com/hls/abc/index_287.m3u8"))
        assertEquals("720p", castleQualityLabel("https://img1.hscow.com/hls/abc/720/index_287.m3u8", "HD 720P", 2))
        assertEquals("480p", castleQualityLabel("https://img1.hscow.com/hls/abc/480/index_287.m3u8", "FHD 1080P", 3))
        assertEquals("1080p", castleQualityLabel("https://img1.hscow.com/hls/abc/1080/index_287.m3u8", "FHD 1080P", 3))
        assertEquals("1080p", castleQualityLabel("https://cdn.example/stream.m3u8", "FHD 1080P", 3))
    }

    @Test fun castleFullHdPlaylistRewrites720SegmentsTo1080() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:9.759744,
            https://img.fcxmb.com/hls_mps/abc/720/0.jpg?t=1797147054
            #EXTINF:1.001000,
            https://img.fcxmb.com/hls_mps/abc/720/1.jpg?t=1797147054
            #EXT-X-ENDLIST
        """.trimIndent()
        val rewritten = castleFullHdPlaylistFrom(playlist)
        assertNotNull(rewritten)
        assertTrue(rewritten!!.contains("https://img.fcxmb.com/hls_mps/abc/1080/0.jpg?t=1797147054"))
        assertTrue(rewritten.contains("https://img.fcxmb.com/hls_mps/abc/1080/1.jpg?t=1797147054"))
        assertFalse(rewritten.contains("/720/"))
        assertTrue(rewritten.contains("#EXT-X-ENDLIST"))
        assertEquals(
            "https://img.fcxmb.com/hls_mps/abc/1080/0.jpg?t=1797147054",
            castleFirstFullHdSegment(rewritten)
        )
        // No 1080p option is built for playlists without 720p segments.
        assertNull(castleFullHdPlaylistFrom("#EXTM3U\n# https://cdn/720/comment\nhttps://cdn/480/0.jpg\n"))
        assertNull(castleFirstFullHdSegment("#EXTM3U\nhttps://cdn/480/0.jpg\n"))
        assertNull(castleFullHdPlaylistFrom(""))
    }
}
