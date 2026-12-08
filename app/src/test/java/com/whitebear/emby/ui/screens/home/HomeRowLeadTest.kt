package com.whitebear.emby.ui.screens.home

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [homeRowLeadDelta] 的 30% lead 契约（ChaiChai 实测：焦点行的**顶边**钉在视口高度的 30% 处，
 * 不是把行居中；du.java:23-30）。
 *
 * 符号约定和 scrollBy 一致：**正 = 往下滚**（内容上移，把偏下的行拉到 30% 那条线上），负 = 往回滚。
 * 写反了画面会往反方向跑，而这种事只有真机上肉眼才看得出来，所以这里用数字钉死。
 *
 * 三条退化各有一组断言：行高超过视口剩下的 70% → 刚好完整显示；行比视口还高 → 对齐行顶；
 * 视口还没量到 → 一个像素都不滚。
 */
class HomeRowLeadTest {

    /** 1080p 电视：滚动视口 1000px 高（顶栏在滚动区之外，不参与）→ lead 线在 300px。 */
    private val viewport = 1000f

    /** 行顶该落在视口内的位置（30% 视口高）。 */
    private val lead = 300f

    @Test
    fun rowBelowTheLeadLineScrollsForward() {
        // 行顶现在在视口内 800px 处（1800 - 1000），要上移到 300 → 往下滚 500。
        assertEquals(500f, homeRowLeadDelta(1800f, 300f, 1000f, viewport), 0.01f)
    }

    @Test
    fun rowAboveTheLeadLineScrollsBack() {
        // 行顶现在在视口内 -100px 处（900 - 1000 = 出了上沿），要下移到 300 → 往回滚 400。
        assertEquals(-400f, homeRowLeadDelta(900f, 300f, 1000f, viewport), 0.01f)
    }

    @Test
    fun rowTopAlreadyOnTheLeadLineNeverScrolls() {
        // 行顶正好在 30% 那条线上：一像素都不滚（两个不同滚动量的点位都要判 0）。
        assertEquals(0f, homeRowLeadDelta(1300f, 300f, 1000f, viewport), 0.01f)
        assertEquals(0f, homeRowLeadDelta(300f, 300f, 0f, viewport), 0.01f)
    }

    @Test
    fun appliedDeltaAlwaysPutsTheRowTopOnTheLeadLine() {
        // 首页那几种真实几何：首屏基线后的媒体库行、继续观看行、靠下的库行。
        val cases = listOf(
            Triple(0f, 300f, 0f),
            Triple(226f, 420f, 178f),
            Triple(2400f, 240f, 900f),
            Triple(5600f, 300f, 4200f),
        )
        for ((rowTop, rowHeight, offset) in cases) {
            val delta = homeRowLeadDelta(rowTop, rowHeight, offset, viewport)
            val rowTopOnScreen = rowTop - (offset + delta)
            val message = "rowTop=" + rowTop + " h=" + rowHeight + " offset=" + offset +
                " delta=" + delta + " → 行顶=" + rowTopOnScreen
            assertTrue(message, abs(rowTopOnScreen - lead) < 0.01f)
        }
    }

    @Test
    fun leadIsThirtyPercentOfWhateverViewportWeGet() {
        // 视口不是 1000 时 lead 跟着变（720p：600px 视口 → 180px）；公式里没有写死的像素。
        assertEquals(820f, homeRowLeadDelta(1000f, 200f, 0f, 600f), 0.01f)
        // 行顶已经落在 600 * 0.3 = 180 处 → 0。
        assertEquals(0f, homeRowLeadDelta(1180f, 200f, 1000f, 600f), 0.01f)
    }

    @Test
    fun rowTallerThanSeventyPercentOfViewportJustFits() {
        // 行高 850 > 视口剩下的 700：钉 30% 会把行尾挤出下沿，退化成"刚好完整显示"——
        // lead 收到 viewportHeight - rowHeight = 150。
        assertEquals(850f, homeRowLeadDelta(2000f, 850f, 1000f, viewport), 0.01f)
        val rowTopOnScreen = 2000f - (1000f + 850f)
        assertEquals(150f, rowTopOnScreen, 0.01f)
        // 行下缘正好贴着视口下沿。
        assertEquals(viewport, rowTopOnScreen + 850f, 0.01f)
        // 边界：行高恰好 700（= 视口剩下的 70%）时还没触发退化，仍钉 30%，行尾也刚好吃满视口。
        assertEquals(0f, homeRowLeadDelta(1300f, 700f, 1000f, viewport), 0.01f)
    }

    @Test
    fun rowTallerThanViewportAlignsItsTopInsteadOfJumping() {
        // 比视口还高的行怎么钉都露不全（凑近了看就是每帧目标都在变）：对齐行顶。
        assertEquals(0f, homeRowLeadDelta(0f, 3000f, 0f, viewport), 0.01f)
        assertEquals(-40f, homeRowLeadDelta(-40f, 3000f, 0f, viewport), 0.01f)
        assertEquals(120f, homeRowLeadDelta(1120f, 3000f, 1000f, viewport), 0.01f)
    }

    @Test
    fun unknownViewportNeverScrolls() {
        // 视口还没量到（0 高 / 负高）：没有"30% 那条线"可言，绝不发滚动命令。
        assertEquals(0f, homeRowLeadDelta(500f, 300f, 0f, 0f), 0.01f)
        assertEquals(0f, homeRowLeadDelta(500f, 300f, 0f, -100f), 0.01f)
    }
}
