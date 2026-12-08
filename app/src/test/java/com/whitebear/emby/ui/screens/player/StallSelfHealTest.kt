package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎兜底闸门的契约：只服务"解码侧失败"，每场最多一次，失败即熔断。
 *
 * 参考实现（ChaiChaiEmby）从不在丢帧率上自动换内核，所以这里也**没有**卡顿触发的入口 ——
 * 卡顿只留诊断日志（`播放卡顿：`/`卡顿结论：`）。
 */
class StallSelfHealTest {

    @Test
    fun firstImmediateAttemptIsAllowedAndCounted() {
        val heal = StallSelfHeal()
        assertTrue(heal.available)
        assertTrue(heal.shouldAttemptImmediately())
        assertEquals(1, heal.attempts)
        assertEquals("已用 1/1 熔断=否", heal.statusText())
    }

    @Test
    fun onlyOneAttemptPerPlayback() {
        val heal = StallSelfHeal()
        assertTrue(heal.shouldAttemptImmediately())
        assertFalse("每场只有一次额度", heal.shouldAttemptImmediately())
        assertEquals(1, heal.attempts)
    }

    @Test
    fun aFailedSwitchTripsTheGateForTheRestOfThisPlayback() {
        val heal = StallSelfHeal()
        heal.shouldAttemptImmediately()
        heal.onSwitchFailed()
        assertTrue(heal.tripped)
        assertFalse(heal.available)
        assertFalse("熔断后连额度都不再消耗", heal.shouldAttemptImmediately())
        assertEquals(1, heal.attempts)
    }

    @Test
    fun aSuccessfulSwitchKeepsTheGateClosedForASecondTry() {
        val heal = StallSelfHeal()
        heal.shouldAttemptImmediately()
        heal.onSwitchSucceeded()
        assertFalse(heal.tripped)
        assertFalse("成功了也不给第二次：每场最多一次", heal.available)
    }

    @Test
    fun aNewPlaybackResetsEverything() {
        val heal = StallSelfHeal()
        heal.shouldAttemptImmediately()
        heal.onSwitchFailed()
        heal.reset()
        assertEquals(0, heal.attempts)
        assertFalse(heal.tripped)
        assertTrue(heal.available)
        assertTrue(heal.shouldAttemptImmediately())
    }

    @Test
    fun theFailureLineNamesTheRestoredEngineAndTheCircuitBreaker() {
        val heal = StallSelfHeal()
        heal.shouldAttemptImmediately()
        heal.onSwitchFailed()
        assertEquals(
            "引擎兜底：切换失败（libmpv 没有交出播放权）→ 恢复原引擎=exo，本场不再尝试（熔断，已用 1/1 熔断=是）",
            heal.failureLine("exo", "libmpv 没有交出播放权"),
        )
    }

    @Test
    fun aBlankFailureReasonStillReadsAsASentence() {
        val heal = StallSelfHeal()
        assertEquals(
            "引擎兜底：切换失败（新引擎没接管）→ 恢复原引擎=mpv，本场不再尝试（熔断，已用 0/1 熔断=否）",
            heal.failureLine("mpv", ""),
        )
    }

    @Test
    fun thereIsNoDropRateBasedGateAnyMore() {
        // 结构性断言：卡顿触发换引擎的入口已按参考实现移除。
        val methods = StallSelfHeal::class.java.declaredMethods.map { it.name }.toSet()
        assertFalse("不应再有 shouldAttempt（丢帧率闸门）", methods.contains("shouldAttempt"))
        assertTrue(methods.contains("shouldAttemptImmediately"))
    }
}
