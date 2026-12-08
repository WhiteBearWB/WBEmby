package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 403 一次性自愈的熔断：**每次播放最多一次**。
 *
 * 这一组断言防的是"循环重试"：服务器持续拒绝时，第三次、第四次重建都不会发生 —— 第二次 403
 * 就停下并把可读错误交给界面。非 403（401/404/网络）不进入这条路，各自走原有的恢复。
 */
class Playback403RecoveryTest {

    @Test
    fun firstForbiddenAsksForOneHeal() {
        val recovery = Playback403Recovery()

        assertEquals(Playback403Recovery.Action.HEAL, recovery.onFailure(403))
        assertTrue(recovery.used)
    }

    @Test
    fun secondForbiddenGivesUpWithTheNamedLogAndText() {
        val recovery = Playback403Recovery()
        assertEquals(Playback403Recovery.Action.HEAL, recovery.onFailure(403))

        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))
        assertEquals("播放403：自愈失败（已重试 1 次）", Playback403Recovery.GIVE_UP_LOG)
        assertEquals(
            "播放失败：服务器拒绝访问（403），请检查账号权限或重新登录",
            Playback403Recovery.GIVE_UP_TEXT,
        )
    }

    @Test
    fun everyLaterForbiddenStaysGivenUp() {
        val recovery = Playback403Recovery()
        recovery.onFailure(403)
        recovery.onFailure(403)

        // 再来的 403 也只是同一个"放弃"，绝不出现第三次重建。
        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))
        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))
    }

    @Test
    fun `a 403 never reaches the engine fallback path`() {
        // 顺序契约（handlePlaybackError 里写死的）：403 自愈优先，而且它**不改引擎**；只有自愈也用掉了
        // 才停手。403 这条路永远给出非 NONE 的判决，所以调用方在它之后一定 return —— 引擎兜底
        // （mpv↔exo）根本不会被 403 触发。
        val recovery = Playback403Recovery()
        assertEquals(Playback403Recovery.Action.HEAL, recovery.onFailure(403))
        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))
        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))
        // 非 403 才是引擎兜底（换 mpv/换片源）的入口。
        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(400))
        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(2004))
    }

    @Test
    fun nonForbiddenNeverHeals() {
        val recovery = Playback403Recovery()

        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(401))
        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(404))
        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(500))
        assertEquals(Playback403Recovery.Action.NONE, recovery.onFailure(null))
        assertFalse("没命中 403 就不该消耗那一次机会", recovery.used)
        // 机会还在：随后真的来一个 403 仍然能自愈一次。
        assertEquals(Playback403Recovery.Action.HEAL, recovery.onFailure(403))
    }

    @Test
    fun aNewPlaybackGetsItsOwnChance() {
        val recovery = Playback403Recovery()
        recovery.onFailure(403)
        recovery.onFailure(403)
        assertEquals(Playback403Recovery.Action.GIVE_UP, recovery.onFailure(403))

        recovery.reset()

        assertFalse(recovery.used)
        assertEquals(Playback403Recovery.Action.HEAL, recovery.onFailure(403))
    }

    @Test
    fun healLogNamesTheCoordinatesItRebuildsFrom() {
        assertEquals(
            "播放403：开始自愈（重建 PlaybackInfo mediaSourceId=src-1 playSessionId=ps-9）",
            Playback403Recovery.healLog("src-1", "ps-9"),
        )
        assertEquals(
            "播放403：开始自愈（重建 PlaybackInfo mediaSourceId=无 playSessionId=无）",
            Playback403Recovery.healLog(null, ""),
        )
        assertEquals(
            "播放403：已重建播放源并从当前位置重试（mediaSourceId=src-1 位置=61234ms）",
            Playback403Recovery.healedLog("src-1", 61234L),
        )
    }
}
