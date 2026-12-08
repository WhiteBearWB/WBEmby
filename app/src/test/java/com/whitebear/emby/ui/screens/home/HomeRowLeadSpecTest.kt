package com.whitebear.emby.ui.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页纵向落点：**规范与纯函数是同一份数学**，而且规范只在一段滚动里被问、只回答一次距离。
 *
 * 真机上"两段式顿挫"的根因是"系统先按默认规范挪一小段 + 事后补一段"。修法是把规范本身换掉，
 * 所以这里必须钉住三件事：
 *  1. 规范返回的距离 == 纯函数 [homeRowLeadDelta] 的同一组输入（30% lead、夹取、对齐行顶三条退化）；
 *  2. 规范在未武装时（本次落地的第一次落焦）恒返回 0 —— 首屏基线与返回首页都不动；
 *  3. 落点日志的格式与"一次换行一行、同一行不重复打"的判据。
 */
class HomeRowLeadSpecTest {

    /** 1080p 电视：滚动视口 1000px 高，lead 线在 300px。 */
    private val viewport = 1000f

    private fun spec(armed: Boolean = true, onLead: (Float) -> Unit = {}): HomeRowLeadBringIntoViewSpec =
        HomeRowLeadBringIntoViewSpec(isArmed = { armed }, onLead = onLead)

    @Test
    fun specDistanceEqualsPureFunctionForTheSameGeometry() {
        // 规范拿到的 offset 就是"项顶在视口里的位置"，纯函数拿的是"滚动内容坐标"——
        // 减掉同一 offset 之后两者必须逐像素相等，否则真机会出现"spec 落一处、日志算另一处"。
        val cases = listOf(
            Triple(0f, 300f, 0f),
            Triple(226f, 420f, 178f),
            Triple(2400f, 240f, 900f),
            Triple(5600f, 300f, 4200f),
            Triple(-40f, 3000f, 0f),
        )
        for ((rowTop, rowHeight, viewportOffset) in cases) {
            val viaSpec = spec().calculateScrollDistance(
                offset = rowTop - viewportOffset,
                size = rowHeight,
                containerSize = viewport,
            )
            val viaPure = homeRowLeadDelta(rowTop, rowHeight, viewportOffset, viewport)
            assertEquals("rowTop=$rowTop h=$rowHeight off=$viewportOffset", viaPure, viaSpec, 0.01f)
        }
    }

    @Test
    fun specPutsTheItemTopOnTheThirtyPercentLine() {
        // 项顶现在在视口内 800px 处，要上移到 300 → 往下滚 500（符号约定与 scrollBy 一致）。
        assertEquals(500f, spec().calculateScrollDistance(800f, 300f, viewport), 0.01f)
        // 项顶已经在 30% 那条线上 → 0（不会因为 0.x 像素反复起动画）。
        assertEquals(0f, spec().calculateScrollDistance(300f, 300f, viewport), 0.01f)
    }

    @Test
    fun specClampsWhenTheItemIsTallerThanTheRemainingViewport() {
        // 项高 850 > 视口剩下的 700：钉 30% 会把项尾挤出下沿 → 退化成"刚好完整显示"（lead=150）。
        assertEquals(850f, spec().calculateScrollDistance(1000f, 850f, viewport), 0.01f)
    }

    @Test
    fun specAlignsTheTopWhenTheItemIsTallerThanTheViewport() {
        // 比视口还高的行怎么钉都露不全 → 对齐项顶。
        assertEquals(0f, spec().calculateScrollDistance(0f, 3000f, viewport), 0.01f)
        assertEquals(120f, spec().calculateScrollDistance(120f, 3000f, viewport), 0.01f)
    }

    @Test
    fun unarmedSpecDoesNotAlignToTheLeadLine() {
        // 本次落地的第一次落焦：不武装 → 就是系统默认行为（刚好露出），不做 30% 对齐。
        var calls = 0
        val disarmed = spec(armed = false) { calls++ }
        // 已完整可见 → 一个像素都不滚（首屏基线 / 返回首页原样不动）。
        assertEquals(0f, disarmed.calculateScrollDistance(300f, 300f, viewport), 0.01f)
        // 被下沿裁掉 → 只补"刚好露出"的那一点（100px），而不是钉到 300 那条线的 500px。
        assertEquals(100f, disarmed.calculateScrollDistance(800f, 300f, viewport), 0.01f)
        // 落点日志只记真正的 30% 对齐，未武装那一问不记账。
        assertEquals(0, calls)
    }

    @Test
    fun specReportsTheDistanceItReturned() {
        // 日志要的是"这一段到底滚了多少"，所以回调拿到的必须是**返回给系统的那个距离**。
        val seen = ArrayList<Float>()
        val armed = spec(armed = true) { seen.add(it) }
        assertEquals(500f, armed.calculateScrollDistance(800f, 300f, viewport), 0.01f)
        assertEquals(0f, armed.calculateScrollDistance(300f, 300f, viewport), 0.01f)
        assertEquals(1, seen.size)
        assertEquals(500f, seen[0], 0.01f)
    }

    @Test
    fun leadLineCarriesRowDistanceElapsedAndSingleSegment() {
        assertEquals("纵向落点：row=resume delta=500.0px 12ms 段=1", homeVerticalLeadLine("resume", 500f, 12L))
    }

    @Test
    fun leadLogPrintsOncePerRowChangeAndNeverTwiceInARow() {
        val log = HomeRowLeadLog()
        // 一次换行：spec 在动画的每一帧都会被问（这里模拟 3 帧），只有第一帧允许打。
        assertTrue(log.shouldLog("resume", 1_000))
        assertFalse(log.shouldLog("resume", 1_016))
        assertFalse(log.shouldLog("resume", 1_032))
        // 停手之后换到另一行：一段新的位移，允许打。
        assertTrue(log.shouldLog("latest", 2_000))
        // 再换回来也是一段新的位移（允许打），但同一行不会连打两行。
        assertTrue(log.shouldLog("resume", 3_000))
        assertFalse(log.shouldLog("resume", 3_016))
        // 4 次换行 → 4 行日志；帧级询问一次都没漏进日志（不会刷屏）。
    }
}
