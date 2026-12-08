package com.whitebear.emby.ui.screens.settings

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import com.whitebear.emby.ui.components.FOCUS_FRAME_HIGHLIGHT_ALPHA
import com.whitebear.emby.ui.components.FocusFrameInset
import com.whitebear.emby.ui.components.FocusFrameOpKind
import com.whitebear.emby.ui.components.FocusFrameStroke
import com.whitebear.emby.ui.components.WbSoftRowGap
import com.whitebear.emby.ui.components.WbSoftRowPadH
import com.whitebear.emby.ui.components.WbSoftRowPadV
import com.whitebear.emby.ui.components.focusFrameOps
import com.whitebear.emby.ui.components.focusFramePaint
import com.whitebear.emby.ui.components.sharedFocusPlan
import com.whitebear.emby.ui.components.singleCardFocusPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页行的数值契约：**版面 token 各就各位**，焦点视觉则**没有自己的一套**。
 *
 * 上一版这一页的焦点态是"1dp 白 22% 内描边"，是用户抱怨的"半白半黑"第三套观感。现在它走
 * 全站唯一的焦点框（FocusFrame.kt 的玻璃边），所以这里断言的是"它用的就是那一组常量"：
 *  1. 行内边距 22 / 16，标题到首行 16dp（版面不变）；
 *  2. 一行的焦点框 = 2.5dp 玻璃边 + 0.7dp 内侧高光，外扩 4dp —— 与卡片 / 按钮逐位相同；
 *  3. 行尺寸的框图元与卡片尺寸的框图元来自同一个绘制函数（focusFrameOps），参数只有几何在变。
 */
class SettingsRowFocusTest {

    private val density = Density(3f)

    @Test
    fun rowPaddingUsesTheTwentyTwoSixteenTokens() {
        assertEquals(22f, SETTINGS_ROW_PAD_H_DP, 0f)
        assertEquals(16f, SETTINGS_ROW_PAD_V_DP, 0f)
        // 与 ui/components 的行 token 逐位相同：设置页行内边距不允许自成一套。
        assertEquals(WbSoftRowPadH.value, SETTINGS_ROW_PAD_H_DP, 0f)
        assertEquals(WbSoftRowPadV.value, SETTINGS_ROW_PAD_V_DP, 0f)
        // 左右大于上下：一行文字是横向排的。
        assertTrue(SETTINGS_ROW_PAD_H_DP > SETTINGS_ROW_PAD_V_DP)
    }

    @Test
    fun headerToFirstRowGapEqualsTheRowGap() {
        assertEquals(16f, SETTINGS_HEADER_ROW_GAP_DP, 0f)
        // 与行间距同值：标题下面那一块与行与行之间是同一个节奏。
        assertEquals(WbSoftRowGap.value, SETTINGS_HEADER_ROW_GAP_DP, 0f)
    }

    @Test
    fun settingsRowFocusIsTheOneSharedGlassFrame() {
        val paint = focusFramePaint(density)
        // 一行设置：满宽、约 80dp 高（22/16 内边距 + 两行字）。
        val size = Size(700f * 3f, 80f * 3f)
        val ops = focusFrameOps(singleCardFocusPlan(size, 14f * 3f, paint))
        assertEquals(2, ops.size)
        // 玻璃边：2.5dp（不是曾经的 1dp 内描边）。
        assertEquals(FocusFrameOpKind.EDGE, ops[0].kind)
        assertEquals(FocusFrameStroke.value * 3f, ops[0].strokePx, 1e-4f)
        // 内侧高光：0.7dp，与玻璃边同一组四段渐变 / 37% 起点常量。
        assertEquals(FocusFrameOpKind.HIGHLIGHT, ops[1].kind)
        assertEquals(FOCUS_FRAME_HIGHLIGHT_ALPHA, 0.37f, 1e-6f)
        // 外扩 4dp：框比行本身大一圈（旧的内描边完全落在行内）。
        assertEquals(-FocusFrameInset.value * 3f, -12f, 1e-4f)
        assertEquals(size.width + FocusFrameInset.value * 3f * 2f, ops[0].size.width, 1e-4f)
    }

    @Test
    fun settingsRowAndCardUseTheVerySameDrawPlan() {
        val paint = focusFramePaint(density)
        // 同一块控件、同一个圆角：单卡退化路径与共享框路径的图元逐一相等。
        val single = focusFrameOps(singleCardFocusPlan(Size(600f, 240f), 42f, paint))
        val shared = focusFrameOps(sharedFocusPlan(Rect(0f, 0f, 600f, 240f), 1f, 42f, paint))
        assertEquals(shared, single)
        // 两条路径的笔宽都取自同一个 paint（不是各自算一遍凑巧相等）。
        assertEquals(paint.strokePx, single[0].strokePx, 1e-6f)
        assertEquals(paint.highlightPx, single[1].strokePx, 1e-6f)
    }
}
