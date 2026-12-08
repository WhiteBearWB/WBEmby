package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二次 PlaybackInfo 的决策表：给定（选中 index、是否有记忆、二次请求结果）→ 用哪一次响应。
 *
 * 这三种结局对应播放器里三条互不相同的路径（不再请求 / 用第二次 / 回落第一次），
 * 任何一条走了岔都会变成"选了 4K 却按 1080p 的地址开播"或者"白等一轮超时"。
 */
class PlaybackInfoRetryTest {

    @Test
    fun firstSourceWithoutMemoryNeedsNoSecondRequest() {
        val decision = decideSecondPlaybackInfo(selectedIndex = 0, hasMemory = false, secondSucceeded = false)

        assertFalse("选中的就是列表第一项且没有记忆：不发第二次请求", decision.wanted)
        assertEquals(PlaybackInfoAttempt.FIRST, decision.attempt)
        assertEquals(SECOND_INFO_REASON_NO_NEED, decision.reason)
    }

    @Test
    fun secondRequestSucceededIsTaken() {
        val second = decideSecondPlaybackInfo(selectedIndex = 2, hasMemory = false, secondSucceeded = true)
        assertTrue("选中第 3 项：必须问第二次", second.wanted)
        assertEquals(PlaybackInfoAttempt.SECOND, second.attempt)
        assertEquals(SECOND_INFO_REASON_NOT_DEFAULT, second.reason)

        // 记忆命中但落在第一项：**不再问第二次** —— 那一版就是第一次响应里的默认版本，
        // 多问一次只会把起播拖一个来回（用户反馈"起播更容易卡"）。
        val fromMemory = decideSecondPlaybackInfo(selectedIndex = 0, hasMemory = true, secondSucceeded = true)
        assertFalse("记忆落在第一项：不发第二次请求", fromMemory.wanted)
        assertEquals(PlaybackInfoAttempt.FIRST, fromMemory.attempt)
        assertEquals(SECOND_INFO_REASON_NO_NEED, fromMemory.reason)
    }

    @Test
    fun secondRequestFailedFallsBackToTheFirstResponse() {
        val failed = decideSecondPlaybackInfo(selectedIndex = 1, hasMemory = false, secondSucceeded = false)
        assertTrue(failed.wanted)
        assertEquals("失败只能是回落，绝不能没有响应可用", PlaybackInfoAttempt.FALLBACK, failed.attempt)
        assertEquals(SECOND_INFO_REASON_FAILED, failed.reason)

        val failedFromMemory = decideSecondPlaybackInfo(selectedIndex = 0, hasMemory = true, secondSucceeded = false)
        assertEquals("记忆落在第一项：压根不问，也就不存在回落", PlaybackInfoAttempt.FIRST, failedFromMemory.attempt)
        assertEquals(SECOND_INFO_REASON_NO_NEED, failedFromMemory.reason)
    }

    @Test
    fun everyOutcomeLeavesAResponseToPlay() {
        // attempt 只有 FIRST / SECOND / FALLBACK 三种，前两种直接用对应响应、第三种回落第一次的：
        // 遍历决策表，确认没有"既不用第一次也不用第二次"的格子。
        for (index in 0..2) {
            for (hasMemory in listOf(false, true)) {
                for (ok in listOf(false, true)) {
                    val decision = decideSecondPlaybackInfo(index, hasMemory, ok)
                    if (!decision.wanted) {
                        assertEquals(PlaybackInfoAttempt.FIRST, decision.attempt)
                    } else {
                        assertEquals(if (ok) PlaybackInfoAttempt.SECOND else PlaybackInfoAttempt.FALLBACK, decision.attempt)
                    }
                }
            }
        }
    }

    @Test
    fun hitMeansTheServerAnsweredWithTheRequestedSource() {
        val sources = listOf(source("s1"), source("s2"))

        assertTrue(secondInfoHit("s2", sources))
        assertFalse("服务器按默认版本回答 = 没命中", secondInfoHit("s9", sources))
        assertFalse(secondInfoHit(null, sources))
        assertFalse(secondInfoHit("   ", sources))
    }

    @Test
    fun logLineSaysWhichWayItWent() {
        assertEquals(
            "PlaybackInfo 二次请求：mediaSourceId=source-2 命中=是 耗时=180ms 原因=版本非默认",
            secondInfoLog("source-2", hit = true, elapsedMs = 180L, reason = SECOND_INFO_REASON_NOT_DEFAULT),
        )
        assertEquals(
            "PlaybackInfo 二次请求：mediaSourceId=无 命中=否 耗时=0ms 原因=无需",
            secondInfoLog(null, hit = false, elapsedMs = 0L, reason = SECOND_INFO_REASON_NO_NEED),
        )
        assertEquals(
            "PlaybackInfo 二次请求：mediaSourceId=source-2 命中=否 耗时=2001ms 原因=失败回落",
            secondInfoLog("source-2", hit = false, elapsedMs = 2001L, reason = SECOND_INFO_REASON_FAILED),
        )
    }

    private fun source(id: String) = MediaSourceDto(
        id = id,
        supportsDirectPlay = true,
    )
}
