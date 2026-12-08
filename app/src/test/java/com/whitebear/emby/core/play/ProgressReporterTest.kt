package com.whitebear.emby.core.play

import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.support.FailingReportRepository
import com.whitebear.emby.support.InMemorySessionStore
import com.whitebear.emby.support.MockEmby
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Proves the three session reports really reach the server (the mock appends them to a jsonl log). */
class ProgressReporterTest {

    private lateinit var repository: EmbyRepositoryImpl
    private lateinit var session: Session
    private lateinit var itemId: String

    @Before
    fun setUp() = runBlocking {
        MockEmby.requireRunning()
        repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        session = repository.login("127.0.0.1:8096", MockEmby.USER, MockEmby.PASSWORD)
        val moviesLibraryId = repository.views().first { it.collectionType == "movies" }.id
        itemId = repository.items(parentId = moviesLibraryId, includeItemTypes = listOf("Movie"), limit = 1)
            .items.first().id
    }

    @Test
    fun startProgressAndStopAreAppendedServerSide() {
        val log = MockEmby.sessionsLog()
        val linesBefore = if (log.exists()) log.readLines().size else 0

        val info = runBlocking { repository.playbackInfo(itemId) }
        val resolved = PlaybackResolver.resolve(session.apiBase, session.token, itemId, info, PlaybackPrefs())
        assertNotNull(resolved.mediaSourceId)

        val reporter = ProgressReporter(repository)
        runBlocking {
            reporter.start(itemId, resolved.playSessionId, 0L, resolved.playMethod, resolved.mediaSourceId).join()
            reporter.progress(itemId, resolved.playSessionId, 30_000_000L, false, resolved.playMethod, resolved.mediaSourceId).join()
            reporter.stop(itemId, resolved.playSessionId, 60_000_000L, resolved.playMethod, resolved.mediaSourceId).join()
        }
        reporter.cancel()

        val lines = log.readLines()
        assertTrue("sessions.jsonl 应至少新增 3 行（实际 ${lines.size - linesBefore}）", lines.size >= linesBefore + 3)

        val ours = lines.drop(linesBefore).filter { it.contains(itemId) }
        assertEquals(3, ours.size)
        val routes = ours.map { it.lowercase() }
        assertTrue(routes[0].contains("\"route\":\"/sessions/playing\""))
        assertTrue(routes[1].contains("\"route\":\"/sessions/playing/progress\""))
        assertTrue(routes[2].contains("\"route\":\"/sessions/playing/stopped\""))
        assertTrue(ours[0].contains("\"PositionTicks\":0"))
        assertTrue(ours[1].contains("\"PositionTicks\":30000000"))
        assertTrue(ours[2].contains("\"PositionTicks\":60000000"))
        assertTrue(ours[1].contains("\"IsPaused\":false"))
        assertTrue(ours.all { it.contains(resolved.playSessionId) })
    }

    /** A3：新字段必须真的到服务器（mock 把整个 body 记在 sessions.jsonl 里）。 */
    @Test
    fun a3FieldsLandOnTheServer() {
        val log = MockEmby.sessionsLog()
        val linesBefore = if (log.exists()) log.readLines().size else 0

        val info = runBlocking { repository.playbackInfo(itemId) }
        val resolved = PlaybackResolver.resolve(session.apiBase, session.token, itemId, info, PlaybackPrefs())

        val reporter = ProgressReporter(repository)
        runBlocking {
            reporter.start(itemId, resolved.playSessionId, 0L, resolved.playMethod, resolved.mediaSourceId, 1.5, 7_200_000_000L).join()
            reporter.progress(
                itemId = itemId,
                playSessionId = resolved.playSessionId,
                positionTicks = 30_000_000L,
                isPaused = false,
                playMethod = resolved.playMethod,
                mediaSourceId = resolved.mediaSourceId,
                playbackRate = 1.5,
                runTimeTicks = 7_200_000_000L,
                nextEpisodeIds = listOf("ep-next"),
            ).join()
            reporter.stop(itemId, resolved.playSessionId, 7_199_000_000L, resolved.playMethod, resolved.mediaSourceId, 1.5, 7_200_000_000L, true).join()
        }
        reporter.cancel()

        val ours = log.readLines().drop(linesBefore).filter { it.contains(itemId) }
        assertEquals(3, ours.size)
        assertTrue("Progress 要带 EventName", ours[1].contains("\"EventName\":\"TimeUpdate\""))
        assertTrue("三段都要带倍速", ours.all { it.contains("\"PlaybackRate\":1.5") })
        assertTrue("三段都要带片长", ours.all { it.contains("\"RunTimeTicks\":7200000000") })
        assertTrue("剧集进度要带下一集", ours[1].contains("\"NowPlayingQueue\":[{\"Id\":\"ep-next\"}]"))
        assertTrue("Stop 要带 PlayedToCompletion", ours[2].contains("\"PlayedToCompletion\":true"))
        assertTrue("Stop 仍带 PositionTicks", ours[2].contains("\"PositionTicks\":7199000000"))
        assertTrue("PlayMethod 仍按解析结果上报", ours.all { it.contains("\"PlayMethod\":\"" + resolved.playMethod + "\"") })
    }

    @Test
    fun failedReportsNeverReachTheCaller() {
        val failing = FailingReportRepository()
        val reporter = ProgressReporter(failing)

        runBlocking {
            reporter.start("i", "ps", 0L, "DirectPlay", null).join()
            reporter.progress("i", "ps", 1L, true, "DirectPlay", null).join()
            reporter.stop("i", "ps", 2L, "DirectPlay", null).join()
        }
        reporter.cancel()

        assertEquals(3, failing.attempts)
    }
}
