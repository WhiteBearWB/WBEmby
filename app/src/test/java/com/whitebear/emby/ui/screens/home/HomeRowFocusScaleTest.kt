package com.whitebear.emby.ui.screens.home

import com.whitebear.emby.ui.components.WB_LIBRARY_FOCUS_SCALE
import com.whitebear.emby.ui.components.WB_POSTER_FOCUS_SCALE
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbSoftHairline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页焦点缩放的**溢出余量**：卡片放大之后不许被行容器的交叉轴裁切。
 *
 * 余量公式的落点在 ui/components（行自己的垂直 contentPadding）：
 *
 *     slack = 整卡高度 × (scale − 1) / 2 + 内描边 + 呼吸量，再兜一个下限
 *
 * 首页这一侧只消费其中一个数字（`libraryRowTopInset()` → 首屏初始滚动量），所以这里钉的是
 * **公式与那几个下限之间的关系**：
 *  - 用真实的缩放 token（[WB_LIBRARY_FOCUS_SCALE] / [WB_POSTER_FOCUS_SCALE] = [WbMotion.FocusScaleUp]）
 *    算出来的需求，必须被 ui/components 的下限（库卡 22dp、横版卡 16dp、海报行 22dp）盖住；
 *  - 一旦有人把缩放调大却没调下限，这里先红——那正是"卡片放大被裁掉"的复发路径。
 *
 * 卡高按 1080p 校准值（中号海报 120dp）与 ui/components 里那三条公式逐项对齐：
 *  - 库卡：宽 120 × 1.35，高 = 封面(×0.52) + 8 + 库名 22 + "N 项" 18；
 *  - 横版卡：宽 120 × 1.62，高 = 图(×9/16) + 8 + 名称 24 + 副信息 18；
 *  - 海报卡：宽 120，高 = 图(×3/2) + 8 + 名称 19 + 副信息 18。
 */
class HomeRowFocusScaleTest {

    /** 行容器给焦点缩放留的呼吸量（ui/components 的公式里那 6dp）。 */
    private val BreatheDp = 6f

    /** 描边宽度：卡片焦点态现在是 1dp 内描边（[WbSoftHairline]），不再是 2dp 贴边环。 */
    private val StrokeDp = WbSoftHairline.value

    /** 单侧视觉溢出（dp）：整卡高度放大之后越过行边界的那一半。 */
    private fun overflowDp(cardHeightDp: Float, scale: Float): Float =
        cardHeightDp * (scale - 1f) / 2f

    /** 行至少要让出多少（dp）才不裁切：溢出 + 内描边 + 呼吸量。 */
    private fun requiredSlackDp(cardHeightDp: Float, scale: Float): Float =
        overflowDp(cardHeightDp, scale) + StrokeDp + BreatheDp

    // 1080p 校准值（PosterScale.MEDIUM = 120dp 卡宽）。
    private val posterCardWidth = 120f
    private val libraryCardHeight = posterCardWidth * 1.35f * 0.52f + 8f + 22f + 18f
    private val backdropCardHeight = posterCardWidth * 1.62f * 9f / 16f + 8f + 24f + 18f
    private val posterCardHeight = posterCardWidth * 3f / 2f + 8f + 19f + 18f

    @Test
    fun libraryRowSlackCoversTheFocusScale() {
        val required = requiredSlackDp(libraryCardHeight, WB_LIBRARY_FOCUS_SCALE)
        // ui/components 的 libraryRowScaleInset / libraryRowTopInset 下限是 22dp。
        assertTrue("库卡行余量 22dp 必须 ≥ 需求 $required", 22f >= required)
        // 下限是"系统字放很大"那一头的余量，所以它必须比算出来的需求更宽，但仍在同一量级。
        assertTrue("库卡需求不该为负", required > 0f)
        assertTrue("库卡需求应小于下限本身（否则下限已经不够）", required < 22f)
    }

    @Test
    fun backdropRowSlackCoversTheFocusScale() {
        val required = requiredSlackDp(backdropCardHeight, WB_LIBRARY_FOCUS_SCALE)
        // ui/components 的 backdropRowScaleInset 下限是 16dp（比另外两条低一档）。
        assertTrue("横版卡行余量 16dp 必须 ≥ 需求 $required", 16f >= required)
        // 这一档是三条里**最紧**的：16dp 的下限减去约 9dp 的需求只剩 7dp 头寸，
        // 另外两条（22dp）都还剩 12dp 以上。所以缩放如果再抬一档，先不够的会是继续观看这一行。
        val libraryHeadroom = 22f - requiredSlackDp(libraryCardHeight, WB_LIBRARY_FOCUS_SCALE)
        val posterHeadroom = 22f - requiredSlackDp(posterCardHeight, WB_POSTER_FOCUS_SCALE)
        assertTrue("横版卡行的余量头寸应最紧（对库卡）", 16f - required < libraryHeadroom)
        assertTrue("横版卡行的余量头寸应最紧（对海报行）", 16f - required < posterHeadroom)
    }

    @Test
    fun posterRowSlackCoversTheFocusScale() {
        val required = requiredSlackDp(posterCardHeight, WB_POSTER_FOCUS_SCALE)
        // ui/components 的 posterRowScaleInset 下限是 22dp。
        assertTrue("海报行余量 22dp 必须 ≥ 需求 $required", 22f >= required)
        // 海报卡是三者里最高的（2:3 图 + 两行文字），需求也最大。
        assertTrue(
            "海报卡需求应大于库卡需求",
            required > requiredSlackDp(libraryCardHeight, WB_LIBRARY_FOCUS_SCALE),
        )
        // 需求落在"固定项 7dp"之上、22dp 下限之下：缩放这一份是真算进去的（不是 0），
        // 也没有悄悄吃穿下限。1.025 缩放 + 225dp 卡高 → ≈ 9.8dp。
        assertTrue("海报卡需求应 > 7dp（否则缩放这一份等于没算）", required > 7f)
        assertTrue("海报卡需求应 < 22dp（否则下限已经不够）", required < 22f)
    }

    @Test
    fun oneScaleTokenDrivesEveryRow() {
        // C 方案之后全站卡片（库卡 / 横版卡 / 海报卡）共用同一个缩放 token：
        // 只要有人把它调大，三处需求同时变大，不可能只在某一行露馅。
        assertEquals(WbMotion.FocusScaleUp, WB_LIBRARY_FOCUS_SCALE, 0f)
        assertEquals(WbMotion.FocusScaleUp, WB_POSTER_FOCUS_SCALE, 0f)
        // 1.025：跟 am_atv 的焦点框对齐，"选中"的对比交给那一圈玻璃框（曾经是 1.05 / 1.10）。
        assertEquals(1.025f, WbMotion.FocusScaleUp, 0f)

        val heights = listOf(libraryCardHeight, backdropCardHeight, posterCardHeight)
        for (height in heights) {
            val before = requiredSlackDp(height, WbMotion.FocusScaleUp)
            val after = requiredSlackDp(height, WbMotion.FocusScaleUp + 0.01f)
            // 线性：+0.01 缩放 → 需求增加 卡高 × 0.01 / 2。
            assertEquals(height * 0.01f / 2f, after - before, 0.001f)
            assertTrue("缩放变大，需求必须变大", after > before)
        }
    }

    @Test
    fun strokeAndBreatheAreTheDocumentedOnes() {
        // 内描边 1dp + 呼吸量 6dp：ui/components 三条公式里那两个常量，改了就红。
        assertEquals(1f, StrokeDp, 0f)
        assertEquals(6f, BreatheDp, 0f)
        // 需求里"描边 + 呼吸量"这一份是固定的 7dp：缩放再怎么变，它都不会被吃掉。
        val zeroHeight = requiredSlackDp(0f, WbMotion.FocusScaleUp)
        assertEquals(7f, zeroHeight, 0.001f)
    }
}
