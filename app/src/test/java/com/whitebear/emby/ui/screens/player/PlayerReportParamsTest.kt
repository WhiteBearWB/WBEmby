package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A3：上报字段的真值来源。
 *
 * [PlayerViewModel] 构造就要 Android 环境（SystemClock / Compose 状态），进不了纯 JVM 单测，所以
 * "调用点到底传了什么"靠 [PlaybackReport] 这一层来钉：它的输入就是 ViewModel 手里的那几个字段。
 * 每一条断言都对应服务器 body 里的一个字段（PlaybackRate / RunTimeTicks / NowPlayingQueue /
 * PlayedToCompletion），见 EmbyRepositoryImpl.progressBody。
 */
class PlayerReportParamsTest {

    // ---------------------------------------------------------------- PlaybackRate

    @Test
    fun `long press temporary speed wins over the remembered one`() {
        // 长按中：临时倍速（B2 的 2.0x）必须真的报上去 —— 服务器据此判断"用户在 2 倍速看"。
        assertEquals(2.0, PlaybackReport.rate(temporarySpeed = true, rememberedPermille = 1000), 0.0)
        assertEquals(2.0, PlaybackReport.rate(temporarySpeed = true, rememberedPermille = 1500), 0.0)
        // 松手：回到记住的那一档，而不是回到 1.0。
        assertEquals(1.5, PlaybackReport.rate(temporarySpeed = false, rememberedPermille = 1500), 0.0)
        assertEquals(1.0, PlaybackReport.rate(temporarySpeed = false, rememberedPermille = 1000), 0.0)
        // 上报值与界面标签是同一个数（PlaybackSpeed.label 也是 permille / 1000.0）。
        assertEquals(1.25, PlaybackReport.rate(temporarySpeed = false, rememberedPermille = 1250), 0.0)
        assertEquals("1.25x", PlaybackSpeed.label(1250))
    }

    @Test
    fun `the reported rate is exactly the float value handed to both engines`() {
        // 引擎侧走 PlaybackSpeed.rate（Float），上报侧走 PlaybackReport.rate（Double）：
        // 同一档位下两者必须相等，否则服务器看到的倍速和用户看到的不一致。
        listOf(500, 750, 1000, 1250, 1500, 2000, 2500, 3000).forEach { permille ->
            assertEquals(
                "档位 " + permille + " 的引擎值与上报值必须一致",
                PlaybackSpeed.rate(permille).toDouble(),
                PlaybackReport.rate(temporarySpeed = false, rememberedPermille = permille),
                0.0,
            )
        }
    }

    @Test
    fun `an out of range remembered speed is clamped the same way the engine clamps it`() {
        // 记忆档位可能是老版本/手工写坏的值：引擎侧会归一化，上报侧必须跟着归一化（同一个函数）。
        assertEquals(PlaybackSpeed.MAX_PERMILLE, PlaybackReport.permille(temporarySpeed = false, rememberedPermille = 999_999))
        assertEquals(PlaybackSpeed.MIN_PERMILLE, PlaybackReport.permille(temporarySpeed = false, rememberedPermille = -1))
        assertEquals(3.0, PlaybackReport.rate(temporarySpeed = false, rememberedPermille = 999_999), 0.0)
        assertEquals(0.5, PlaybackReport.rate(temporarySpeed = false, rememberedPermille = -1), 0.0)
        // 临时倍速永远是 2.0x，与记忆档位无关。
        assertEquals(PlaybackSpeed.TEMPORARY_PERMILLE, PlaybackReport.permille(temporarySpeed = true, rememberedPermille = 500))
    }

    // ---------------------------------------------------------------- RunTimeTicks

    @Test
    fun `runtime ticks come from the item and unknown is zero`() {
        assertEquals(7_200_000_000L, PlaybackReport.runTimeTicks(7_200_000_000L))
        // 取不到 / 非法：0（0 意味着"不写进 body"，绝不是"0 秒"）。
        assertEquals(0L, PlaybackReport.runTimeTicks(null))
        assertEquals(0L, PlaybackReport.runTimeTicks(0L))
        assertEquals(0L, PlaybackReport.runTimeTicks(-5L))
    }

    // ---------------------------------------------------------------- NowPlayingQueue

    @Test
    fun `only an episode with a resolved next episode reports a queue`() {
        assertEquals(listOf("ep-2"), PlaybackReport.nextEpisodeIds("Episode", "ep-2"))
        // 电影没有"下一集"这回事。
        assertTrue(PlaybackReport.nextEpisodeIds("Movie", "ep-2").isEmpty())
        // 最后一集 / 剧集列表还没回来 / 解析失败。
        assertTrue(PlaybackReport.nextEpisodeIds("Episode", null).isEmpty())
        assertTrue(PlaybackReport.nextEpisodeIds("Episode", "  ").isEmpty())
        assertTrue(PlaybackReport.nextEpisodeIds(null, "ep-2").isEmpty())
    }

    // ---------------------------------------------------------------- PlayedToCompletion

    @Test
    fun `played to completion needs an end, never a guess`() {
        val runTime = 7_200_000_000L
        // 播放器自己报过结束（自然放完 / 跳到片尾）。
        assertTrue(PlaybackReport.playedToCompletion(positionTicks = 0L, runTimeTicks = runTime, ended = true))
        assertTrue(PlaybackReport.playedToCompletion(positionTicks = runTime, runTimeTicks = runTime, ended = true))
        // 没报结束但位置已经到片长（结束回调还没回到 ViewModel 就被切后台/退出）。
        assertTrue(PlaybackReport.playedToCompletion(positionTicks = runTime, runTimeTicks = runTime, ended = false))
        // 看到一半就走：false。
        assertFalse(PlaybackReport.playedToCompletion(positionTicks = runTime / 2, runTimeTicks = runTime, ended = false))
        // 片长未知时不能靠位置猜：只有"已结束"能作证。
        assertFalse(PlaybackReport.playedToCompletion(positionTicks = runTime, runTimeTicks = 0L, ended = false))
        assertTrue(PlaybackReport.playedToCompletion(positionTicks = 0L, runTimeTicks = 0L, ended = true))
    }

    // ---------------------------------------------------------------- 调用点组装

    @Test
    fun `the episode call site assembles every field from the live state`() {
        // 场景：第 3 集，用户长按把倍速临时拉到 2.0x，剧集列表已回来且邻居是 ep-4，播到一半。
        val params = PlaybackReport.params(
            temporarySpeed = true,
            rememberedPermille = 1500,
            itemType = "Episode",
            itemTicks = 1_500_000_000L,
            nextEpisodeId = "ep-4",
            positionTicks = 400_000_000L,
            ended = false,
        )
        assertEquals(2.0, params.playbackRate, 0.0)
        assertEquals(1_500_000_000L, params.runTimeTicks)
        assertEquals(listOf("ep-4"), params.nextEpisodeIds)
        assertFalse(params.playedToCompletion)
    }

    @Test
    fun `the movie call site reports no queue and no completion while watching`() {
        // 场景：电影，没剧集，也没片长（item 上 RunTimeTicks 缺失），看到 40 分钟。
        val params = PlaybackReport.params(
            temporarySpeed = false,
            rememberedPermille = 1000,
            itemType = "Movie",
            itemTicks = null,
            nextEpisodeId = null,
            positionTicks = 2_400_000_000L,
            ended = false,
        )
        assertEquals(1.0, params.playbackRate, 0.0)
        assertEquals(0L, params.runTimeTicks)
        assertTrue(params.nextEpisodeIds.isEmpty())
        assertFalse(params.playedToCompletion)
    }

    @Test
    fun `the stop call site reports completion when the outro skip ended playback`() {
        // 场景：跳过片尾 -> commitSeek(片长) -> ended=true，随后 exit() 走 Stop。
        val params = PlaybackReport.params(
            temporarySpeed = false,
            rememberedPermille = 1000,
            itemType = "Episode",
            itemTicks = 2_700_000_000L,
            nextEpisodeId = null,
            positionTicks = 2_700_000_000L,
            ended = true,
        )
        assertTrue(params.playedToCompletion)
        assertEquals(2_700_000_000L, params.runTimeTicks)
    }
}
