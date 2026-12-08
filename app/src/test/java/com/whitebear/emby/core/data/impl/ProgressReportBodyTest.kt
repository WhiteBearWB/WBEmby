package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.EVENT_TIME_UPDATE
import com.whitebear.emby.core.data.EmbyRepository
import com.whitebear.emby.support.CapturingEmbyServer
import com.whitebear.emby.support.InMemorySessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A3：`/Sessions/Playing*` 的请求体。
 *
 * [BEFORE_PLAYING] / [BEFORE_PROGRESS] / [BEFORE_STOPPED] 是改代码之前从真实 HTTP 请求里抓下来的原文。
 * 断言两件事：
 *  1. **既有调用点**（只传 1.x 的五个参数，经 [EmbyRepository] 默认值）的 body 只是末尾多了新字段，
 *     旧字段一个字节都没动；
 *  2. 带上新参数后 PlaybackRate / RunTimeTicks / NowPlayingQueue / EventName / PlayedToCompletion
 *     都真的发出去了，Stop 还带着 PositionTicks 与 PlayedToCompletion。
 */
class ProgressReportBodyTest {

    private val beforePlaying =
        """{"ItemId":"m1","PlaySessionId":"ps-1","PositionTicks":0,"CanSeek":true,"IsPaused":false,""" +
            """"IsMuted":false,"PlayMethod":"DirectPlay","MediaSourceId":"source-1"}"""

    private val beforeProgress =
        """{"ItemId":"m1","PlaySessionId":"ps-1","PositionTicks":30000000,"CanSeek":true,"IsPaused":false,""" +
            """"IsMuted":false,"PlayMethod":"DirectPlay","MediaSourceId":"source-1"}"""

    private val beforeStopped =
        """{"ItemId":"m1","PlaySessionId":"ps-1","PositionTicks":60000000,"CanSeek":true,"IsPaused":true,""" +
            """"IsMuted":false,"PlayMethod":"DirectPlay","MediaSourceId":"source-1"}"""

    private fun appended(before: String, extra: String): String =
        before.dropLast(1) + "," + extra + "}"

    private fun capture(block: suspend (EmbyRepository) -> Unit): CapturingEmbyServer {
        val server = CapturingEmbyServer()
        val repository: EmbyRepository = EmbyRepositoryImpl(
            context = null,
            sessionStore = InMemorySessionStore(),
            initialSession = server.session(),
        )
        runBlocking { block(repository) }
        return server
    }

    @Test
    fun legacyCallSitesKeepTheirOldFields() {
        val server = capture { repository ->
            repository.reportPlaying("m1", "ps-1", 0L, "DirectPlay", "source-1")
            repository.reportProgress("m1", "ps-1", 30_000_000L, false, "DirectPlay", "source-1")
            repository.reportStopped("m1", "ps-1", 60_000_000L, "DirectPlay", "source-1")
        }
        server.use {
            assertEquals(
                "Start：旧字段原样，只在末尾多一个 PlaybackRate",
                appended(beforePlaying, """"PlaybackRate":1.0"""),
                it.bodyOf("/Sessions/Playing"),
            )
            assertEquals(
                "Progress：旧字段原样，末尾多 PlaybackRate + EventName",
                appended(beforeProgress, """"PlaybackRate":1.0,"EventName":"TimeUpdate""""),
                it.bodyOf("/Sessions/Playing/Progress"),
            )
            assertEquals(
                "Stop：旧字段原样，末尾多 PlaybackRate + PlayedToCompletion",
                appended(beforeStopped, """"PlaybackRate":1.0,"PlayedToCompletion":false"""),
                it.bodyOf("/Sessions/Playing/Stopped"),
            )
        }
    }

    @Test
    fun progressCarriesRateRunTimeAndTheEpisodeQueue() {
        val server = capture { repository ->
            repository.reportProgress(
                itemId = "m1",
                playSessionId = "ps-1",
                positionTicks = 30_000_000L,
                isPaused = true,
                playMethod = "Transcode",
                mediaSourceId = "source-1",
                playbackRate = 1.5,
                runTimeTicks = 7_200_000_000L,
                nextEpisodeIds = listOf("ep-2"),
                eventName = EVENT_TIME_UPDATE,
            )
        }
        server.use {
            assertEquals(
                appended(
                    beforeProgress.replace("\"IsPaused\":false", "\"IsPaused\":true")
                        .replace("\"DirectPlay\"", "\"Transcode\""),
                    """"PlaybackRate":1.5,"RunTimeTicks":7200000000,"NowPlayingQueue":[{"Id":"ep-2"}],"EventName":"TimeUpdate"""",
                ),
                it.bodyOf("/Sessions/Playing/Progress"),
            )
        }
    }

    @Test
    fun stopCarriesPositionTicksAndPlayedToCompletion() {
        val server = capture { repository ->
            repository.reportStopped(
                itemId = "m1",
                playSessionId = "ps-1",
                positionTicks = 7_199_000_000L,
                playMethod = "DirectPlay",
                mediaSourceId = "source-1",
                playbackRate = 1.0,
                runTimeTicks = 7_200_000_000L,
                playedToCompletion = true,
            )
        }
        server.use {
            assertEquals(
                appended(
                    beforeStopped.replace("\"PositionTicks\":60000000", "\"PositionTicks\":7199000000"),
                    """"PlaybackRate":1.0,"RunTimeTicks":7200000000,"PlayedToCompletion":true""",
                ),
                it.bodyOf("/Sessions/Playing/Stopped"),
            )
        }
    }
}
