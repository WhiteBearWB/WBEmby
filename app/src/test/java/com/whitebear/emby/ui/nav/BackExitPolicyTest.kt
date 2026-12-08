package com.whitebear.emby.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页「再按一次返回退出」的契约：判定 ([BackExitPolicy]) 与拦截边界 ([interceptsHomeBack])。
 *
 * 这两件事都在真机上"按一下才知道"，所以先在这里把每一档钉死：
 *
 *  - 首次 / 2 秒内第二次 / 超过 2 秒 / 连续多次，四种走法各一条；
 *  - 窗口的边界只有一种解释（[BackExitWindowMs] 左闭右开），且退出一定清空状态；
 *  - 只有**字面上的 HOME + 有会话**才接管 BACK，其它任何目的地都不拦（原 popBackStack 不受影响）。
 */
class BackExitPolicyTest {

    @Test
    fun firstPressOnlyShowsTheHint() {
        val state = BackExitPolicy.stateAfter(nowMs = 10_000)
        assertTrue("首次必须弹提示", state.showHint)
        assertFalse("首次绝不能退出", state.exit)
        // 记下这一刻：下一次按下的判定全靠它。
        assertEquals(10_000L, state.nextFirstPressAtMs)
    }

    @Test
    fun secondPressWithinTheWindowExits() {
        val state = BackExitPolicy.stateAfter(nowMs = 10_500, firstPressAtMs = 10_000)
        assertTrue("2 秒内第二次必须退出", state.exit)
        assertFalse("退出这一次不再弹提示", state.showHint)
        // "退出时不要留提示状态"：状态回到"没有第一次按下"。
        assertNull(state.nextFirstPressAtMs)
    }

    @Test
    fun pressAfterTheWindowOnlyShowsTheHintAgain() {
        val state = BackExitPolicy.stateAfter(nowMs = 13_000, firstPressAtMs = 10_000)
        assertTrue(state.showHint)
        assertFalse("超过 2 秒后再按不能退出", state.exit)
        // 窗口从这一次重新起算，不是接着上一次的余量。
        assertEquals(13_000L, state.nextFirstPressAtMs)
    }

    @Test
    fun theWindowIsLeftClosedRightOpen() {
        // 1999ms：仍在窗口内 → 退出。
        assertTrue(BackExitPolicy.stateAfter(nowMs = 1_999, firstPressAtMs = 0).exit)
        // 恰好 2000ms：算超时 → 只弹提示、重新起算。
        val atWindow = BackExitPolicy.stateAfter(nowMs = BackExitWindowMs, firstPressAtMs = 0)
        assertFalse(atWindow.exit)
        assertTrue(atWindow.showHint)
        assertEquals(BackExitWindowMs, atWindow.nextFirstPressAtMs)
    }

    @Test
    fun aBackwardsClockNeverExits() {
        // 时基倒退（换时钟 / 被改写）：宁可多弹一次提示，也不能因为负数差值把应用退掉。
        val state = BackExitPolicy.stateAfter(nowMs = 9_000, firstPressAtMs = 10_000)
        assertFalse(state.exit)
        assertTrue(state.showHint)
        assertEquals(9_000L, state.nextFirstPressAtMs)
    }

    @Test
    fun repeatedSlowPressesNeverExit() {
        // 每 2500ms 按一次（都超过 2 秒）：五次全部只弹提示，一次都不退出。
        var firstPressAtMs: Long? = null
        var nowMs = 0L
        repeat(5) { index ->
            val state = BackExitPolicy.stateAfter(nowMs, firstPressAtMs)
            assertTrue("第 " + (index + 1) + " 次（间隔 2500ms）应只弹提示", state.showHint)
            assertFalse("第 " + (index + 1) + " 次绝不能退出", state.exit)
            firstPressAtMs = state.nextFirstPressAtMs
            nowMs += 2_500
        }
    }

    @Test
    fun repeatedFastPressesExitOnTheSecondPressOfEachPair() {
        // 连续快按："窗口内第二次"退出，之后重新起算——0 → 300 退出，4000 → 4100 再退出。
        var firstPressAtMs: Long? = null
        val exits = mutableListOf<Int>()
        listOf(0L, 300L, 4_000L, 4_100L).forEachIndexed { index, nowMs ->
            val state = BackExitPolicy.stateAfter(nowMs, firstPressAtMs)
            if (state.exit) exits.add(index)
            firstPressAtMs = state.nextFirstPressAtMs
        }
        assertEquals(listOf(1, 3), exits)
    }

    @Test
    fun theHintsAndWindowAreTheOnesTheUserAskedFor() {
        assertEquals("再按一次返回退出", BackExitHint)
        assertEquals(2_000L, BackExitWindowMs)
    }

    @Test
    fun onlyTheHomeRouteWithASessionTakesOverBack() {
        assertTrue(interceptsHomeBack(Routes.HOME, sessionPresent = true))

        // 其它任何目的地都不接管：返回仍然是 NavHost 自己的 popBackStack。
        assertFalse(interceptsHomeBack(Routes.SERVERS, sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.connect(), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.login("http://192.168.1.2:8096"), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.library("lib-1", "电影", null), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.detail("item-1"), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.person("person-1", "某人"), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.player("item-1", 0L), sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.FAVORITES, sessionPresent = true))
        assertFalse(interceptsHomeBack(Routes.SEARCH, sessionPresent = true))

        // 没有会话：首页层根本不在组合里（服务器选择 / 连接页），不接管。
        assertFalse(interceptsHomeBack(Routes.HOME, sessionPresent = false))

        // 图还没装好那一帧（null）：不是"字面上的 HOME"，不接管——冷启动第一帧按返回仍是原来的行为。
        assertFalse(interceptsHomeBack(null, sessionPresent = true))
    }
}
