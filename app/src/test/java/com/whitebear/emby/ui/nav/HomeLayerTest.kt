package com.whitebear.emby.ui.nav

import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.screens.home.isResumedShow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 常驻首页层（AppNav.HomeLayer）的边界契约。
 *
 * 这一轮改造只有两处"新判据"，它们决定了返回首页这条路是走短收尾还是走原来的四个方向，
 * 也决定了冷启动会不会被误当成"返回"，所以必须钉死在纯函数上（真机复测前先在这里过一遍）：
 *
 *  - [isHomeReturn]：**只有**目标是 HOME 的过渡才换参数；其它任何目的地（detail / library /
 *    player / servers / login …）继续走整段 260 + 340 的串行镜像。
 *  - [isHomeRoute]：常驻层什么时候露出来。导航图还没装好的那一帧（route = null）按 HOME 算，
 *    否则冷启动第一帧会是空屏。
 *  - [isResumedShow]：露出次数 1 = 首次落地（冷启动 / 刚登录），>= 2 才是"从别的页返回"。
 *  - [HomeReturnMs]：短收尾必须真的比原来那一段短，否则"返回不再演进入段"只是换了个名字。
 */
class HomeLayerTest {

    @Test
    fun onlyTheHomeTargetTakesTheShortExit() {
        assertTrue(isHomeReturn(Routes.HOME))
        // 其余目的地一律照旧：一个都不能落进这条分支。
        assertFalse(isHomeReturn("servers"))
        assertFalse(isHomeReturn(Routes.connect()))
        assertFalse(isHomeReturn(Routes.login("http://192.168.1.2:8096")))
        assertFalse(isHomeReturn(Routes.library("lib-1", "电影", null)))
        assertFalse(isHomeReturn(Routes.detail("item-1")))
        assertFalse(isHomeReturn(Routes.person("person-1", "某人")))
        assertFalse(isHomeReturn(Routes.player("item-1", 0L)))
        assertFalse(isHomeReturn(Routes.FAVORITES))
        assertFalse(isHomeReturn(Routes.SEARCH))
        // 图还没装好时没有目标可谈：短收尾只认"确实回到 HOME"。
        assertFalse(isHomeReturn(null))
    }

    @Test
    fun homeLayerShowsOnHomeAndBeforeTheGraphIsReady() {
        assertTrue(isHomeRoute(Routes.HOME))
        // 冷启动第一帧：NavHost 的图还在它自己的 effect 里，没有目的地。
        assertTrue(isHomeRoute(null))
        assertFalse(isHomeRoute("servers"))
        assertFalse(isHomeRoute(Routes.library("lib-1", "电影", "movies")))
        assertFalse(isHomeRoute(Routes.detail("item-1")))
    }

    @Test
    fun firstLandingIsNeverTreatedAsAReturn() {
        // 1 = 首次落地（冷启动 / 刚登录）：不走"等过渡演完再刷新 / 再抢焦点"那一支。
        assertFalse(isResumedShow(1))
        // 0 = 还没露过（没有会话时常驻层不组合，理论上到这里也只会是 0 起步）。
        assertFalse(isResumedShow(0))
        assertTrue(isResumedShow(2))
        assertTrue(isResumedShow(9))
    }

    @Test
    fun theShortReturnExitIsShorterThanTheFourDirectionExit() {
        // 返回首页只剩"离开的那一页淡出"：它必须比四个方向里的退出段更短，短收尾才有意义。
        assertTrue("HomeReturnMs=" + HomeReturnMs, HomeReturnMs in 1 until WbMotion.pageExitMs)
        assertTrue(HomeReturnMs < WbMotion.pageMillis)
    }

    @Test
    fun theFourDirectionsKeepTheirSharedSlideAndSerialTiming() {
        // 本次改造没有动这四个方向：位移仍然是一个 X = 2% 屏宽，前进/进入与返回/退出严格镜像。
        assertEquals(PageSlideFraction, 0.02f, 0.0f)
        // forward == entering 才取正号：前进·退出 与 返回·进入 逐位相反、绝对值相等（镜像的那条等式）。
        assertEquals(-20, pageSlidePx(width = 1000, forward = true, entering = false))
        assertEquals(20, pageSlidePx(width = 1000, forward = true, entering = true))
        assertEquals(20, pageSlidePx(width = 1000, forward = false, entering = false))
        assertEquals(-20, pageSlidePx(width = 1000, forward = false, entering = true))
        // 串行两段：260 退出 + 340 进入 = 600 整段，HomeReturnMs 不参与这条算式。
        assertEquals(260, WbMotion.pageExitMs)
        assertEquals(340, WbMotion.pageEnterMs)
        assertEquals(600, WbMotion.pageMillis)
        // 导航窗口（图片门控 / 帧级取样）仍按整段算：短收尾不缩窗口，否则 pop 的取样窗会与其它方向不可比。
        assertEquals(WbMotion.pageMillis, NavTransitionState.transitionMs)
    }
}
