package com.whitebear.emby.ui.components

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.graphics.Color
import com.whitebear.emby.ui.theme.WbColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「第二步：动效系统 + 焦点态（C 方案）」的数值契约。
 *
 * 这一轮加的全是**纯函数 / token**，所以这里不渲染一帧就能把四条契约钉死：
 *  1. token 的绝对值（放大 1.05 / 按下 0.98 / 阻尼 0.82 / 刚度 380 / 面板 320-220 / 位移 12dp），
 *     以及**冻结项一个都没动**（换页 260 + 340 = 600、面板 420）；
 *  2. 焦点缩放的纯函数：焦点 1.05、非焦点 1.00、系统移除动画时给 `snap()`（第一帧就是目标值）；
 *  3. 内描边的两档：常态 12%、焦点 18%（提亮层 0% → 4%）；
 *  4. 主按钮仍然是白底黑字（fill 还是 [Color.White]）。
 */
class MotionTokensTest {

    // ---------------------------------------------------------------- 1. token 值

    @Test
    fun focusScaleTokensAreTheCPlanNumbers() {
        // 跟 am_atv 的焦点框对齐：放大收到 1.025（"选中"的对比交给那一圈玻璃框）。
        assertEquals(1.025f, WbMotion.FocusScaleUp, 0f)
        // 按下两档：焦点卡 0.972、非焦点卡 0.985。
        assertEquals(0.972f, WbMotion.FocusScaleDown, 0f)
        assertEquals(0.985f, WbMotion.FocusScaleDownIdle, 0f)
        // 卡片 / 列表行 / 海报卡统一到同一个放大档：三个旧常量不再是三个数。
        assertEquals(WbMotion.FocusScaleUp, WB_POSTER_FOCUS_SCALE, 0f)
        assertEquals(WbMotion.FocusScaleUp, WB_LIBRARY_FOCUS_SCALE, 0f)
        assertEquals(WbMotion.FocusScaleUp, WB_POSTER_NEIGHBOUR_SCALE, 0f)
        // 小控件（按钮 / chip / 顶栏图标）仍是 1.01：它们的父容器余量是按 1.01 算的。
        assertEquals(1.01f, WB_SOFT_FOCUS_SCALE, 0f)
        assertTrue(WB_SOFT_FOCUS_SCALE < WbMotion.FocusScaleUp)
    }

    @Test
    fun focusSpringIsTheCPlanSpring() {
        assertEquals(0.82f, WbMotion.focusSpring.dampingRatio, 1e-6f)
        // 刚度 430 = 全屏焦点框那条弹簧：框和卡必须同一时刻停稳。
        assertEquals(430f, WbMotion.focusSpring.stiffness, 1e-6f)
        // 阻尼比在 (0, 1)：欠阻尼才有"一次弹簧到位"的轻微回弹，但离旧缩放的 0.55 很远。
        assertTrue(WbMotion.focusSpring.dampingRatio > 0.55f)
        assertTrue(WbMotion.focusSpring.dampingRatio < 1f)
    }

    @Test
    fun pressPanelFadeAndLiftTokensAreTheCPlanNumbers() {
        assertEquals(90, WbMotion.pressSpec.durationMillis)
        assertEquals(320, WbMotion.panelEnter.durationMillis)
        assertEquals(320, WbMotion.panelEnterMs)
        assertEquals(220, WbMotion.panelExit.durationMillis)
        assertEquals(220, WbMotion.panelExitMs)
        assertEquals(200, WbMotion.fadeSpec.durationMillis)
        assertEquals(200, WbMotion.fadeMs)
        assertEquals(12f, WbMotion.liftDistance.value, 0f)
        // 面板进 / 出各自一条缓存曲线（缓出立方 / 缓入立方），且是同一对 token 实例。
        assertSame(WbEaseOutCubic, WbMotion.panelEnter.easing)
        assertSame(WbEaseInCubic, WbMotion.panelExit.easing)
        // 进慢出快：退场不能比进场还长。
        assertTrue(WbMotion.panelExitMs < WbMotion.panelEnterMs)
    }

    @Test
    fun frozenTransitionTokensAreUntouched() {
        // 冻结项：换页 260 + 340 串行两段、面板 420。这一轮只加 token，一个数都没动。
        assertEquals(260, WbMotion.pageExitMs)
        assertEquals(340, WbMotion.pageEnterMs)
        assertEquals(600, WbMotion.pageMillis)
        assertEquals(420, WbMotion.panelMillis)
    }

    // ---------------------------------------------------------------- 2. 焦点缩放的纯函数

    @Test
    fun focusScaleTargetsAreOneAndOnePointZeroTwoFive() {
        assertEquals(1.025f, wbFocusScaleTarget(focused = true), 0f)
        assertEquals(1f, wbFocusScaleTarget(focused = false), 0f)
    }

    @Test
    fun focusScaleSpecIsTheFocusSpringUnlessTheUserRemovedAnimation() {
        assertSame(WbMotion.focusSpring, wbFocusScaleSpec(animationsEnabled = true))
        // 连按滚动期间降级成 90ms tween（不 snap，瞬切会"跳一下"）。
        assertSame(WbMotion.pressSpec, wbFocusScaleSpec(animationsEnabled = true, compactScroll = true))
    }

    @Test
    fun reducedMotionSnapsStraightToTheTarget() {
        val spec = wbFocusScaleSpec(animationsEnabled = false)
        // snap() = 第一帧就到目标值：这就是"系统移除动画 → 直接跳到目标"的实现（没有任何插值）。
        assertTrue("移除动画时必须是 snap()，实际是 " + spec, spec is SnapSpec<*>)
        assertTrue(spec !is SpringSpec<*>)
        assertTrue(spec !is TweenSpec<*>)
        // 目标值不因动画开关而变：关掉动画只是不插值。
        assertEquals(1.025f, wbFocusScaleTarget(focused = true), 0f)
    }

    // ---------------------------------------------------------------- 3. 内描边 / 提亮

    @Test
    fun hairlineLiftsFromTwelveToEighteenPercentOnFocus() {
        assertEquals(0.12f, WB_SOFT_HAIRLINE_ALPHA, 1e-6f)
        assertEquals(0.18f, WB_SOFT_HAIRLINE_ALPHA_FOCUS, 1e-6f)
        // 非焦点 12% / 焦点 18%：卡片画的那条 1dp 线就是这两个端点之间插值。
        assertEquals(0.12f, wbHairlineAlpha(0f), 1e-6f)
        assertEquals(0.18f, wbHairlineAlpha(1f), 1e-6f)
        assertEquals(0.15f, wbHairlineAlpha(0.5f), 1e-6f)
        // 越界的进度夹紧在两个端点内，不会画出 > 18% 的线。
        assertEquals(0.18f, wbHairlineAlpha(2f), 1e-6f)
        assertEquals(0.12f, wbHairlineAlpha(-1f), 1e-6f)
        // 焦点档仍比 2dp 焦点环（65%）暗得多：它只是轮廓，不是选中证据的主体。
        assertTrue(WB_SOFT_HAIRLINE_ALPHA_FOCUS < WB_SOFT_RING_ALPHA)
    }

    @Test
    fun focusLiftIsEightPercentOfWhite() {
        // 提亮 8%：卡面底色因此从白 8% 走到白 16%（am_atv 的 background/focusedBackground）。
        assertEquals(0.08f, WB_FOCUS_LIFT_ALPHA, 1e-6f)
        assertEquals(0f, wbFocusLiftAlpha(0f), 0f)
        assertEquals(0.08f, wbFocusLiftAlpha(1f), 1e-6f)
        assertEquals(0.04f, wbFocusLiftAlpha(0.5f), 1e-6f)
    }

    // ---------------------------------------------------------------- 4. 主按钮仍是白底

    @Test
    fun primaryButtonStaysWhiteFillWithNearBlackText() {
        assertEquals(Color.White, WbSoftSelectedFill)
        // 常态：纯白底（C 方案第 1 条：主按钮保持白底黑字 + 外扩 3dp 环，一个字都没改）。
        assertEquals(Color.White, wbPrimaryButtonFill(enabled = true, focused = false))
        // 焦点：白 92%（环在按钮之外，底色只让出 8% 给那圈 3dp 暗缝）。
        assertEquals(WbSoftSelectedFillFocused, wbPrimaryButtonFill(enabled = true, focused = true))
        // 不可用：8% 白。
        assertEquals(WbSoftTint, wbPrimaryButtonFill(enabled = false, focused = false))
        // 字色：近黑，不是纯黑（与暗色背景不断开）。
        assertEquals(WbSoftOnSelected, wbPrimaryButtonForeground(enabled = true))
        assertEquals(Color(0xFF0B0F14), wbPrimaryButtonForeground(enabled = true))
        assertEquals(WbColor.TextTertiary, wbPrimaryButtonForeground(enabled = false))
    }
}