package com.whitebear.emby.ui.components

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浮层（确认框 / 长按气泡 / 播放选项 / 设置面板）的数值契约。
 *
 * 这一轮把四个浮层收敛到**一组数字**上，所以这里钉死三件事：
 *  1. 动效常量本身：进场 320 / 退场 220 / 上浮 12dp / 条目 1.02 + 160ms / 设置面板 8dp；
 *     —— 谁把它们改回各自的数，测试立刻红；
 *  2. 面板内条目的焦点色阶：白 6% → 白 14%，焦点内描边白 18%（比面板自己那条 12% 提一档）；
 *  3. 降级路径：拿不到模糊图时 [overlayGlassPlan] 仍然给出**可绘制**的底色（不透明基面 + 白 10%
 *     提亮），绝不出现"面板透明成一片背景"的组合。
 */
class OverlayPanelMotionTest {

    // ------------------------------------------------------------------ 1. 动效常量

    @Test
    fun overlayEnterAndExitUseTheAgreedDurations() {
        assertEquals(320, WbOverlayMotion.enterMs)
        assertEquals(220, WbOverlayMotion.exitMs)
        // 进场比退场长一档：打开要看清"面板从哪儿来"，关闭要利落。
        assertTrue(WbOverlayMotion.enterMs > WbOverlayMotion.exitMs)
    }

    @Test
    fun panelEnterAndExitComeFromTheSharedMotionTable() {
        // 320 / 220 / 12dp 这一组已经是 Motion.kt 里的面板 token：本单元**读**它们、不再抄第二份，
        // 否则同一族过渡会有两份真值。这里同时钉住两件事：接口上是同一个数，字面上仍是 320/220/12。
        assertEquals(WbMotion.panelEnterMs, WbOverlayMotion.enterMs)
        assertEquals(WbMotion.panelExitMs, WbOverlayMotion.exitMs)
        assertEquals(WbMotion.liftDistance, WbOverlayMotion.lift)
        assertEquals(320, WbMotion.panelEnterMs)
        assertEquals(220, WbMotion.panelExitMs)
        assertEquals(12f, WbMotion.liftDistance.value, 0f)
    }

    @Test
    fun overlayLiftIsTwelveDp() {
        assertEquals(12f, WbOverlayMotion.lift.value, 0f)
        // 上浮距离必须是个"轻"的量：超过 24dp 就不是轻微上浮，而是抽屉式入场了。
        assertTrue(WbOverlayMotion.lift <= 24.dp)
    }

    @Test
    fun panelItemFocusIsLightAndQuick() {
        assertEquals(1.02f, WbOverlayMotion.itemScale, 0f)
        assertEquals(160, WbOverlayMotion.itemMs)
        // 比按钮（1.01）明显、比卡片（1.05）克制：面板条目挨得近，缩放大了会碰到邻居。
        assertTrue(WbOverlayMotion.itemScale > WB_SOFT_FOCUS_SCALE)
        assertTrue(WbOverlayMotion.itemScale < WB_LIBRARY_FOCUS_SCALE)
    }

    @Test
    fun settingsPanelLiftIsEightDp() {
        assertEquals(8f, WbOverlayMotion.settingsLift.value, 0f)
        // 设置面板整体是横向滑入，竖直这一维只补一点点：必须小于浮层的 12dp。
        assertTrue(WbOverlayMotion.settingsLift < WbOverlayMotion.lift)
    }

    // ------------------------------------------------------------------ 2. 面板内条目的焦点阶梯

    @Test
    fun panelItemFocusLadderStepsFromSixToFourteenPercent() {
        assertEquals(0.06f, WbPanelItemFill.alpha, ALPHA_STEP)
        assertEquals(0.14f, WbPanelItemFillFocused.alpha, ALPHA_STEP)
        assertTrue(WbPanelItemFill.alpha < WbPanelItemFillFocused.alpha)
        // 焦点填充与全站点亮的"14%"是同一个档：面板条目不自立一套灰。
        assertEquals(WbSoftFillFocused.alpha, WbPanelItemFillFocused.alpha, ALPHA_STEP)
    }

    @Test
    fun panelItemFocusHairlineIsBrighterThanThePanelOwnHairline() {
        assertEquals(0.18f, WB_PANEL_ITEM_HAIRLINE_ALPHA, 0f)
        // 面板自己是白 12% 的轮廓；条目被选中时描边要亮过它，否则"选中"看不出来。
        assertTrue(WB_PANEL_ITEM_HAIRLINE_ALPHA > WB_SOFT_HAIRLINE_ALPHA)
        // 但也不能到焦点环那一档（65%）：那是外扩环的颜色，面板条目不用它。
        assertTrue(WB_PANEL_ITEM_HAIRLINE_ALPHA < WB_SOFT_RING_ALPHA)
    }

    // ------------------------------------------------------------------ 3. 降级路径（毛玻璃拿不到位图）

    @Test
    fun withoutBackdropThePlanFallsBackToAnOpaqueBase() {
        val plan = overlayGlassPlan(hasBackdrop = false)
        assertFalse(plan.blurVisible)
        // 不透明基面：一定画得出一块可读的底，不会"透明成一片背景"。
        assertEquals(1f, plan.baseAlpha, 0f)
        // 没有模糊图就不需要文字暗层：压在实底上只会白糊一层。
        assertEquals(0f, plan.dimAlpha, 0f)
        // 白 10% 提亮是两档共用的那层灰，降级也必须在。
        assertEquals(WbSoftSurface.alpha, plan.liftAlpha, ALPHA_STEP)
        assertTrue(plan.liftAlpha > 0f)
    }

    @Test
    fun withoutBackdropThePlanKeepsTheCallersIdleBase() {
        // 播放选项面板叠在视频上：没有模糊图时仍旧是 92% 深色基面（现状）。
        val plan = overlayGlassPlan(hasBackdrop = false, idleBaseAlpha = 0.92f)
        assertEquals(0.92f, plan.baseAlpha, 0f)
        assertEquals(0f, plan.dimAlpha, 0f)
    }

    @Test
    fun withBackdropTheBaseBecomesTranslucentSoTheBlurShowsThrough() {
        val plan = overlayGlassPlan(hasBackdrop = true)
        assertTrue(plan.blurVisible)
        assertEquals(OverlayGlassBaseAlpha, plan.baseAlpha, 0f)
        // 半透明（< 1）但压得住（> 0.5）：模糊内容能透上来，白字仍然读得清。
        assertTrue(plan.baseAlpha < 1f)
        assertTrue(plan.baseAlpha > 0.5f)
        assertEquals(OverlayGlassDimAlpha, plan.dimAlpha, 0f)
        assertEquals(WbSoftSurface.alpha, plan.liftAlpha, ALPHA_STEP)
    }

    // ------------------------------------------------------------------ 设置面板的形状 / 圆角

    @Test
    fun drawerPanelShapeRoundsOnlyTheRightCornersWith24Dp() {
        assertEquals(24f, WbSoftPanelCorner.value, 0f)
        // 贴屏幕左缘：左边两角必须是直角，右边两角 24dp —— 内描边按同一组角半径画。
        assertEquals(CornerSize(0.dp), DrawerPanelShape.topStart)
        assertEquals(CornerSize(WbSoftPanelCorner), DrawerPanelShape.topEnd)
        assertEquals(CornerSize(WbSoftPanelCorner), DrawerPanelShape.bottomEnd)
        assertEquals(CornerSize(0.dp), DrawerPanelShape.bottomStart)
    }

    private companion object {
        /** Color 的 alpha 落在 8 位通道上，容差取半个通道步长。 */
        const val ALPHA_STEP = 1f / 255f
    }
}
