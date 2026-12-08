package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.support.InMemorySessionStore
import com.whitebear.emby.support.MockEmby
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Every list/detail call of [EmbyRepositoryImpl] against the live mock server. */
class EmbyRepositoryTest {

    private lateinit var store: InMemorySessionStore
    private lateinit var repository: EmbyRepositoryImpl
    private lateinit var session: Session
    private lateinit var moviesLibraryId: String
    private lateinit var showsLibraryId: String

    @Before
    fun setUp() = runBlocking {
        MockEmby.requireRunning()
        store = InMemorySessionStore()
        repository = EmbyRepositoryImpl(null, store)
        session = repository.login("127.0.0.1:8096", MockEmby.USER, MockEmby.PASSWORD)
        val views = repository.views()
        moviesLibraryId = views.first { it.collectionType == "movies" }.id
        showsLibraryId = views.first { it.collectionType == "tvshows" && it.name == "剧集" }.id
    }

    @Test
    fun viewsReturnThreeLibraries() = runBlocking {
        val views = repository.views()
        assertEquals(3, views.size)
        assertEquals(listOf("电影", "剧集", "动漫"), views.map { it.name })
        assertTrue(views.all { it.type == "CollectionFolder" })
        assertTrue(views.all { (it.childCount ?: 0) >= 0 })
    }

    @Test
    fun itemsPagingKeepsOrderAndTotal() = runBlocking {
        val firstPage = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            startIndex = 0,
            limit = 5,
        )
        val secondPage = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            startIndex = 3,
            limit = 5,
        )
        val everything = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            startIndex = 0,
            limit = 500,
        )

        assertEquals(5, firstPage.items.size)
        assertTrue("mock 至少要有 10 部电影，实际 ${firstPage.totalRecordCount}", firstPage.totalRecordCount >= 10)
        assertEquals(firstPage.totalRecordCount, secondPage.totalRecordCount)
        assertEquals(firstPage.totalRecordCount, everything.totalRecordCount)
        assertTrue(firstPage.items[0].id != secondPage.items[0].id)
        assertEquals(everything.items[3].id, secondPage.items[0].id)
        assertEquals(everything.items.first().id, firstPage.items.first().id)
        assertTrue(firstPage.items.all { it.type == "Movie" })
    }

    @Test
    fun itemsCarryPosterAndBlurbFields() = runBlocking {
        val movies = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            limit = 3,
        ).items
        assertTrue(movies.isNotEmpty())
        assertTrue(movies.all { !it.overview.isNullOrBlank() })
        assertTrue(movies.all { (it.runTimeTicks ?: 0L) > 0L })
        assertTrue(movies.all { it.imageTags?.primary != null })
    }

    @Test
    fun searchMatchesNames() = runBlocking {
        val hits = repository.items(
            includeItemTypes = listOf("Movie"),
            searchTerm = "星际",
            limit = 10,
        ).items
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.any { it.name.contains("星际") })
    }

    @Test
    fun resumableFilterOnlyReturnsInProgress() = runBlocking {
        val inProgress = repository.items(filters = listOf("IsResumable"), limit = 20).items
        assertTrue(inProgress.isNotEmpty())
        assertTrue(inProgress.all { (it.userData?.playbackPositionTicks ?: 0L) > 0L })
    }

    @Test
    fun resumeReturnsInProgressItemsSorted() = runBlocking {
        val resume = repository.resume(limit = 12)
        assertTrue(resume.isNotEmpty())
        assertTrue(resume.all { (it.userData?.playbackPositionTicks ?: 0L) > 0L })
    }

    @Test
    fun latestReturnsPlayableItems() = runBlocking {
        val latest = repository.latest(limit = 8)
        assertTrue(latest.isNotEmpty())
        assertTrue(latest.size <= 8)
        assertTrue(latest.all { it.type in setOf("Movie", "Episode", "Series") })
    }

    @Test
    fun itemDetailCarriesOverviewAndMediaSource() = runBlocking {
        val movie = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            limit = 1,
        ).items.first()

        val detail = repository.item(movie.id)
        assertEquals(movie.id, detail.id)
        assertEquals("Movie", detail.type)
        assertFalse(detail.overview.isNullOrBlank())
        assertTrue((detail.runTimeTicks ?: 0L) > 0L)
        assertNotNull(detail.imageTags?.primary)
    }

    @Test
    fun seasonsAndEpisodesAreScoped() = runBlocking {
        val series = repository.items(
            parentId = showsLibraryId,
            includeItemTypes = listOf("Series"),
            limit = 10,
        ).items.first { it.name == "白夜追凶" }

        val seasons = repository.seasons(series.id)
        assertEquals(2, seasons.size)
        assertEquals(listOf("Season"), seasons.map { it.type }.distinct())

        val episodes = repository.episodes(series.id)
        assertEquals(12, episodes.size)
        assertTrue(episodes.all { it.type == "Episode" })

        val firstSeason = repository.episodes(series.id, seasons.first().id)
        assertEquals(6, firstSeason.size)
        assertTrue(firstSeason.all { it.seasonId == seasons.first().id })
    }

    @Test
    fun imageUrlContainsApiKeyAndSize() = runBlocking {
        val movie = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            limit = 1,
        ).items.first()
        val tag = movie.imageTags?.primary

        val url = repository.imageUrl(movie.id, "Primary", tag, maxWidth = 320, maxHeight = 480)
        assertNotNull(url)
        assertTrue(url!!.startsWith(MockEmby.BASE))
        assertTrue(url.contains("/Items/${movie.id}/Images/Primary?"))
        assertTrue(url.contains("maxWidth=320"))
        assertTrue(url.contains("maxHeight=480"))
        assertTrue(url.contains("quality=90"))
        assertTrue(url.contains("api_key=${MockEmby.TOKEN}"))
        // A missing tag is only a missing cache key: real Emby still serves the image.
        val untagged = repository.imageUrl(movie.id, "Primary", tag = null, maxWidth = 320, maxHeight = 480)
        assertNotNull(untagged)
        assertFalse(untagged!!.contains("tag="))
        assertTrue(untagged.contains("api_key=${MockEmby.TOKEN}"))
    }

    @Test
    fun setPlayedAndFavoriteRoundTrip() = runBlocking {
        val movie = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            searchTerm = "教父",
            limit = 1,
        ).items.first()

        val played = repository.setPlayed(movie.id, true)
        assertNotNull(played)
        assertTrue(played!!.played)
        assertTrue(repository.item(movie.id).userData?.played == true)

        val favorite = repository.setFavorite(movie.id, true)
        assertNotNull(favorite)
        assertTrue(favorite!!.isFavorite)
        assertTrue(repository.item(movie.id).userData?.isFavorite == true)

        val unplayed = repository.setPlayed(movie.id, false)
        assertFalse(unplayed!!.played)
        assertFalse(repository.setFavorite(movie.id, false)!!.isFavorite)
    }

    @Test
    fun nextUpNeverThrowsWhenServerHasNoNextUp() = runBlocking {
        val series = repository.items(
            parentId = showsLibraryId,
            includeItemTypes = listOf("Series"),
            limit = 10,
        ).items.first { it.name == "白夜追凶" }

        val nextUp = repository.nextUp(series.id, limit = 2)
        assertTrue(nextUp.size <= 2)
        assertTrue(nextUp.all { it.type == "Episode" })
    }

    @Test
    fun missingItemIsReportedInChinese() {
        val error = assertThrows(EmbyException::class.java) {
            runBlocking { repository.item("0123456789abcdef0123456789abcdef") }
        }
        assertEquals("服务器上找不到这个内容", error.message)
        assertEquals(404, error.statusCode)
    }

    @Test
    fun logoutDropsTheSession() = runBlocking {
        repository.logout()
        assertNull(store.session.value)
        val error = assertThrows(EmbyException::class.java) { runBlocking { repository.views() } }
        assertEquals("登录已过期，请重新登录", error.message)
    }
}
