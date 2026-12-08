package com.whitebear.emby.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.components.WB_SOFT_HAIRLINE_ALPHA
import com.whitebear.emby.ui.components.WB_SOFT_RING_ALPHA
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftHairline
import com.whitebear.emby.ui.components.WbSoftHairlineColor
import com.whitebear.emby.ui.components.WbSoftPanelCorner
import com.whitebear.emby.ui.components.WbSoftPanelPad
import com.whitebear.emby.ui.components.WbSoftRingWidth
import com.whitebear.emby.ui.components.WbSoftRowGap
import com.whitebear.emby.ui.components.WbSoftRowPadH
import com.whitebear.emby.ui.components.WbSoftRowPadV
import com.whitebear.emby.ui.components.WbSoftSurface
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.wbHairlineGeometry
import com.whitebear.emby.ui.components.wbSoftHairline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设计基座的数值契约（1080p 校准值）。
 *
 * 这一轮只换数值与组件样式，**不改布局语义**，所以这里钉死三件事：
 *  1. 每个 token 的绝对值（圆角 20 / 24、行留白 22 / 16、白叠加 8% / 8% / 10%、
 *     字号 36 / 28 / 19 / 16 / 13 / 13 / 15）；
 *  2. 圆角的**层级关系**——卡片 20、面板 24，且卡面形状与卡片 token 同值（不会出现
 *     "内容 20 / 底 16"的错位）；
 *  3. 内描边（hairline）**不参与布局**：几何由控件边界算出，整条线落在控件内侧；
 *     结构上它只挂绘制节点，链上没有任何 [LayoutModifier]。
 */
class DesignTokensTest {

    // ------------------------------------------------------------------ 内容边距

    @Test
    fun contentPaddingTakesTheWiderCalibration() {
        // 左右 48 → 56dp，上下 36 → 40dp；uiDp 的倍率语义不变（1080p ×1.0，4K ×2.0）。
        assertEquals(56f, WbDimens.ScreenPadHDesign.value, 0f)
        assertEquals(40f, WbDimens.ScreenPadV.value, 0f)
    }

    // ------------------------------------------------------------------ 圆角两档

    @Test
    fun cardAndPanelCornersKeepTheirTwoTiers() {
        assertEquals(20f, WbSoftCardCorner.value, 0f)
        assertEquals(24f, WbSoftPanelCorner.value, 0f)
        // 面板比卡片大一档：面板要"托住"里面的卡片。
        assertTrue(WbSoftPanelCorner > WbSoftCardCorner)
    }

    @Test
    fun cardShapesUseTheCardCornerTokenSoNothingCanMisalign() {
        // 卡面 / 图片 / 骨架屏用的就是这两个值：内容圆角与卡片底圆角不可能分叉。
        assertEquals(20f, WbDimens.PosterCorner.value, 0f)
        assertEquals(20f, WbDimens.BackdropCorner.value, 0f)
        assertEquals(WbSoftCardCorner, WbDimens.PosterCorner)
        assertEquals(WbSoftCardCorner, WbDimens.BackdropCorner)
    }

    // ------------------------------------------------------------------ 行留白

    @Test
    fun rowTokensGetLooserAndStayOrdered() {
        assertEquals(22f, WbSoftRowPadH.value, 0f)
        assertEquals(16f, WbSoftRowPadV.value, 0f)
        assertEquals(16f, WbSoftRowGap.value, 0f)
        // 面板内边距这一轮不动：面板里是分组留白，行内才是"更松"的对象。
        assertEquals(28f, WbSoftPanelPad.value, 0f)
        // 行内左右留白仍大于上下：一行文字是横向排的，比例不能反过来。
        assertTrue(WbSoftRowPadH > WbSoftRowPadV)
    }

    // ------------------------------------------------------------------ 白叠加阶梯

    @Test
    fun translucentFillsSitOnTheirLadder() {
        // Color 的 alpha 落在 8 位通道上（0.08 → 20/255 = 0.0784），所以按量化后的值比，
        // 容差就取半个通道步长。
        assertEquals(0.08f, WbSoftTint.alpha, ALPHA_STEP / 2f)
        assertEquals(0.08f, WbSoftFill.alpha, ALPHA_STEP / 2f)
        assertEquals(0.10f, WbSoftSurface.alpha, ALPHA_STEP / 2f)
        assertEquals(Color.White.copy(alpha = 0.10f), WbSoftSurface)
        // 面板底色比行填充再亮一档：面板是"托着行的那一层"。
        assertTrue(WbSoftSurface.alpha > WbSoftFill.alpha)
    }

    /** 8 位 alpha 通道的步长（1/255）：比这更细的差值在 Color 里根本表达不出来。 */
    private val ALPHA_STEP = 1f / 255f

    // ------------------------------------------------------------------ 字号 / 字重

    @Test
    fun typographyGetsLouderAndTighter() {
        assertEquals(36f, WbType.Display.fontSize.value, 0f)
        assertEquals(42f, WbType.Display.lineHeight.value, 0f)
        assertEquals(-0.8f, WbType.Display.letterSpacing.value, 1e-4f)
        assertEquals(FontWeight.SemiBold, WbType.Display.fontWeight)

        assertEquals(28f, WbType.Title.fontSize.value, 0f)
        assertEquals(34f, WbType.Title.lineHeight.value, 0f)
        assertEquals(-0.2f, WbType.Title.letterSpacing.value, 1e-4f)
        assertEquals(FontWeight.SemiBold, WbType.Title.fontWeight)

        assertEquals(16f, WbType.Body.fontSize.value, 0f)
        assertEquals(24f, WbType.Body.lineHeight.value, 0f)
        assertEquals(13f, WbType.Caption.fontSize.value, 0f)
        assertEquals(18f, WbType.Caption.lineHeight.value, 0f)
    }

    @Test
    fun bodySmallKeepsItsSizeAndEveryLineHeightFitsItsFont() {
        // BodySmall 这一轮明确不动（它和 Caption 只差 1sp 行高，合并留给后面一轮决定）。
        assertEquals(13f, WbType.BodySmall.fontSize.value, 0f)
        assertEquals(19f, WbType.BodySmall.lineHeight.value, 0f)
        // 字号变大之后行高必须仍然装得下字：任何一档都不许出现行高 < 字号。
        val all = listOf(
            "Display" to WbType.Display,
            "Title" to WbType.Title,
            "Section" to WbType.Section,
            "Body" to WbType.Body,
            "BodySmall" to WbType.BodySmall,
            "Caption" to WbType.Caption,
            "Button" to WbType.Button,
        )
        for ((name, style) in all) {
            assertTrue(name, style.lineHeight.value >= style.fontSize.value)
        }
        // 层级不许塌：Display > Title > Section > Body > Caption。
        assertTrue(WbType.Display.fontSize > WbType.Title.fontSize)
        assertTrue(WbType.Title.fontSize > WbType.Section.fontSize)
        assertTrue(WbType.Section.fontSize > WbType.Body.fontSize)
        assertTrue(WbType.Body.fontSize > WbType.Caption.fontSize)
    }

    @Test
    fun softCaptionRidesTheCaptionToken() {
        // 说明文字不再自带一套 13/18 的字面量：字号 / 行高跟着 Caption 走，改 Caption 就全站生效；
        // 字重仍由它自己钉成 Normal（Caption 本身不规定字重）。
        assertEquals(WbType.Caption.fontSize, WbSoftCaption.fontSize)
        assertEquals(WbType.Caption.lineHeight, WbSoftCaption.lineHeight)
        assertEquals(FontWeight.Normal, WbSoftCaption.fontWeight)
    }

    // ------------------------------------------------------------------ 内描边

    @Test
    fun hairlineTokensAreOneDipOfTwelvePercentWhite() {
        assertEquals(1f, WbSoftHairline.value, 0f)
        // 常量是精确的 0.12；落到 Color 的 8 位通道后是 31/255 = 0.1216。
        assertEquals(0.12f, WB_SOFT_HAIRLINE_ALPHA, 1e-6f)
        assertEquals(0.12f, WbSoftHairlineColor.alpha, ALPHA_STEP / 2f)
        assertEquals(Color.White.copy(alpha = 0.12f), WbSoftHairlineColor)
    }

    @Test
    fun hairlineGeometryStaysInsideTheControlBounds() {
        val geometry = wbHairlineGeometry(Size(100f, 40f), cornerPx = 12f, strokePx = 3f)
        assertEquals(3f, geometry.strokePx, 0f)
        assertEquals(1.5f, geometry.insetPx, 0f)
        // 描边矩形 + 两侧内缩 = 控件原始尺寸：这条线不可能把控件撑大一圈。
        assertEquals(100f, geometry.insetPx * 2f + geometry.widthPx, 0f)
        assertEquals(40f, geometry.insetPx * 2f + geometry.heightPx, 0f)
        // 整条线落在 [0, 线宽] 之内：外缘贴边界、内缘向内，绝对不越过控件边界。
        assertTrue(geometry.insetPx - geometry.strokePx / 2f >= 0f)
        assertTrue(geometry.insetPx + geometry.strokePx / 2f <= geometry.strokePx)
        // 圆角同步减半个线宽，内缘才与控件圆角同心。
        assertEquals(10.5f, geometry.cornerPx, 0f)
    }

    @Test
    fun hairlineClampsOnControlsSmallerThanTheStroke() {
        // 0.4dp 宽的小控件（滑块端点那种）：矩形夹成 0，不画也不抛。
        val tiny = wbHairlineGeometry(Size(0.4f, 0.2f), cornerPx = 1f, strokePx = 3f)
        assertEquals(0f, tiny.widthPx, 0f)
        assertEquals(0f, tiny.heightPx, 0f)
        assertEquals(0f, tiny.cornerPx, 0f)
    }

    @Test
    fun hairlineIsADrawLayerAndNeverALayoutModifier() {
        // 真·不参与布局的证据：链上只多出一个绘制节点，没有任何 LayoutModifier。
        val added = layersOf(Modifier.wbSoftHairline(RoundedCornerShape(20.dp)))
        assertEquals(1, added.size)
        assertTrue("内描边只能挂绘制节点，实际是：$added", added.none { it is LayoutModifier })
    }

    @Test
    fun disabledHairlineLeavesTheModifierChainUntouched() {
        // 关掉时原样返回：连一个新节点都不分配，调用点可以无条件串上去。
        assertSame(Modifier, Modifier.wbSoftHairline(RoundedCornerShape(20.dp), enabled = false))
    }

    @Test
    fun hairlineCanNeverFightTheFocusRing() {
        // 贴边焦点环是 2dp、画在边界上；内描边整条 1dp 都落在环的线宽之内 → 焦点态被完整盖住，
        // 不会出现"环 + 描边"两条线；线本身也比环弱得多（12% < 65%）。
        assertTrue(WbSoftHairline <= WbSoftRingWidth)
        assertTrue(WB_SOFT_HAIRLINE_ALPHA < WB_SOFT_RING_ALPHA)
        // 前景强调：内描边是"静态轮廓"，不提亮、不随焦点变化（焦点提亮由环负责）。
        assertEquals(0.12f, WbSoftHairlineColor.alpha, ALPHA_STEP / 2f)
    }

    /** 把 Modifier 链摊平成元素列表（Compose 官方的 foldIn 遍历，不改链）。 */
    private fun layersOf(modifier: Modifier): List<Modifier.Element> =
        modifier.foldIn(mutableListOf()) { acc, element ->
            acc.apply { add(element) }
        }
}
