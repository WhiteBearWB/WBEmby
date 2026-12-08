package com.whitebear.emby.ui.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐帧组行（落地窗口）与"这一帧归属谁"的契约。
 *
 * 这两件事决定了"返回首页那一帧 650ms"会不会复发，所以必须钉死在纯函数上：
 *  - [materializedRowCount]：首屏那几行 + **焦点锚点那一行**必须在第一帧就在组合里（否则
 *    requestFocus 没有挂载点，"接回离开前那张卡"直接失效），其余行逐帧补；
 *  - [homeFrameSegments]：组合 / 布局 / 绘制上屏 三段的口径与"最大那段是谁"——日志里那句
 *    "归属=…"就是从这里来的，口径一歪，取证就变成猜。
 */
class HomeLandingWindowTest {

    @Test
    fun firstFrameCoversTheFirstScreenful() {
        // 15 行、没有锚点：第一帧只组首屏那几行。
        assertEquals(HOME_MATERIALIZE_FIRST_ROWS, materializedRowCount(totalRows = 15, grownRows = 0, anchorRow = -1))
    }

    @Test
    fun anchorRowIsAlwaysMaterializedInTheFirstFrame() {
        // 锚点在第 9 行（用户上次停在屏外那一行）：窗口必须抬到它，否则焦点接不回来。
        assertEquals(10, materializedRowCount(totalRows = 15, grownRows = 0, anchorRow = 9))
        // 锚点行在首批之内时窗口不变（不因为锚点靠前就少组几行）。
        assertEquals(HOME_MATERIALIZE_FIRST_ROWS, materializedRowCount(totalRows = 15, grownRows = 0, anchorRow = 1))
    }

    @Test
    fun windowNeverExceedsTheTotal() {
        // 行少（冷启动首批只有 3 行）：窗口收口到 3，不多画。
        assertEquals(3, materializedRowCount(totalRows = 3, grownRows = 0, anchorRow = -1))
        // 锚点下标越界（行被服务器换掉了）：仍然收口在总行数内。
        assertEquals(4, materializedRowCount(totalRows = 4, grownRows = 0, anchorRow = 40))
        // 补行补过头：同样收口。
        assertEquals(6, materializedRowCount(totalRows = 6, grownRows = 99, anchorRow = -1))
        // 一行都没有。
        assertEquals(0, materializedRowCount(totalRows = 0, grownRows = 0, anchorRow = -1))
    }

    @Test
    fun grownRowsNeverShrinkTheWindow() {
        // 补到第 8 行之后，窗口只会往前长；重算一次不会退回首批（否则行会闪一下消失）。
        assertEquals(8, materializedRowCount(totalRows = 15, grownRows = 8, anchorRow = -1))
        // 锚点行优先于"已经补到第几行"：锚点在第 9 行时窗口就是 10，哪怕还没补到那么多——
        // 返回首页的第一帧必须同时满足"首屏那块齐"和"锚点行在组合里"，两个下界取大。
        assertEquals(10, materializedRowCount(totalRows = 15, grownRows = 8, anchorRow = 9))
    }

    @Test
    fun perFrameGrowthReachesTheWholePageInBoundedFrames() {
        // 15 行、首批 4 行：每帧长 [HOME_MATERIALIZE_ROWS_PER_FRAME] 行，帧数必须有上界
        // （补行拖得比过渡还长，用户往下按时就会撞到还没组合出来的行）。
        var shown = materializedRowCount(totalRows = 15, grownRows = 0, anchorRow = -1)
        var frames = 0
        while (shown < 15) {
            shown = materializedRowCount(totalRows = 15, grownRows = shown + HOME_MATERIALIZE_ROWS_PER_FRAME, anchorRow = -1)
            frames++
        }
        assertEquals(15, shown)
        assertTrue("补满 15 行用了 " + frames + " 帧", frames <= 15)
    }

    @Test
    fun unmeasuredLayoutReportsMinusOneInsteadOfGuessing() {
        val segments = homeFrameSegments(composeMs = 40L, startMs = 1000L, layoutAtMs = 0L, firstFrameMs = 1200L)
        assertEquals(40L, segments.composeMs)
        assertEquals(-1L, segments.layoutMs)
        assertEquals(-1L, segments.drawMs)
        assertEquals("组合", segments.owner)
    }

    @Test
    fun segmentsAreDifferencesOfMeasuredInstants() {
        // 组合 100ms（+0→+100），布局 300ms（+100→+400），绘制上屏 120ms（+400→+520）。
        // 口径：layoutAtMs 是**绝对**时刻，firstFrameMs 是**相对窗口起点**的毫秒数（与页面里的
        // 两处调用一致：traceWindow[1] 记的是 uptimeMillis，首帧记的是 now - startMs）。
        val segments = homeFrameSegments(
            composeMs = 100L,
            startMs = 1000L,
            layoutAtMs = 1400L,
            firstFrameMs = 520L,
        )
        assertEquals(300L, segments.layoutMs)
        assertEquals(120L, segments.drawMs)
        assertEquals("布局", segments.owner)
    }

    @Test
    fun ownerIsWhicheverSegmentIsLargest() {
        // 组合占大头（返回首页时"整页一次组完"就是这种样子）。
        assertEquals(
            "组合",
            homeFrameSegments(composeMs = 600L, startMs = 0L, layoutAtMs = 650L, firstFrameMs = 660L).owner,
        )
        // 绘制占大头（贴图上传 / 满屏混合）。
        assertEquals(
            "绘制上屏",
            homeFrameSegments(composeMs = 10L, startMs = 0L, layoutAtMs = 20L, firstFrameMs = 700L).owner,
        )
    }

    @Test
    fun attributionLineCarriesEveryMeasuredNumber() {
        val line = homeFrameAttributionLine(
            segments = homeFrameSegments(composeMs = 100L, startMs = 0L, layoutAtMs = 400L, firstFrameMs = 520L),
            rowMeasures = 15,
            perCardMeasures = 0,
            focusRequests = 1,
            columnPicks = 0,
            leadRuns = 0,
            scrollPx = 0,
            rowsShown = 4,
            rowsTotal = 15,
            items = 24,
            images = 0,
        )
        assertEquals(
            "主页帧归属：组合=100ms 布局=300ms 绘制上屏=120ms → 归属=布局" +
                " | 焦点 requestFocus=1次 挑列=0次 纵向落点=0次 滚动=0px" +
                " | 测量回调 行级=15次 每卡=0次" +
                " | 行=4/15 条目=24 图片请求=0",
            line,
        )
        // per-card 那一项必须真的写出 0：它是"每卡布局回调已删干净"的可验证证据（回归即变红）。
        assertTrue(line.contains("每卡=0次"))
    }

    @Test
    fun leadTraceLineNumbersEveryExecution() {
        assertEquals(
            "首页纵向落点：第3次 row=lib:movies 本次落地首次落焦 → 不定位、不滚",
            homeLeadTraceLine(3, "lib:movies", "本次落地首次落焦 → 不定位、不滚"),
        )
    }

    @Test
    fun focusTraceLineSeparatesOneShotFromRetry() {
        // 正常：一次就落下。
        assertEquals(
            "首页落焦：requestFocus=1次 耗时=3ms 落下=是 目标=resume",
            homeFocusTraceLine(attempts = 1, landed = true, costMs = 3L, target = "resume"),
        )
        // 挂载点迟到一帧：第二次发出去、仍然没落下 → 放弃（绝不按帧反复抢）。
        assertEquals(
            "首页落焦：requestFocus=2次 耗时=8ms 落下=否 目标=lib:tv",
            homeFocusTraceLine(attempts = 2, landed = false, costMs = 8L, target = "lib:tv"),
        )
    }

    @Test
    fun columnPickLineKeepsTheMissVisible() {
        assertEquals(
            "首页列记忆：row=latest 锚点X=520px 挑中=2 中心X=880px 系统挑=1 结果=已落焦",
            homeColumnPickLine("latest", 520f, 880f, target = 2, greedy = 1, picked = true),
        )
        // 目标卡不在组合里：中心 X 量不到就写 "-"，结果写"放弃"，不编一个假坐标。
        assertEquals(
            "首页列记忆：row=latest 锚点X=520px 挑中=2 中心X=-px 系统挑=1 结果=放弃(目标卡不在组合里)",
            homeColumnPickLine("latest", 520f, null, target = 2, greedy = 1, picked = false),
        )
    }

    @Test
    fun materializeLineReportsHowManyFramesThePageWasSplitInto() {
        assertEquals(
            "首页逐帧组行：行=15 首帧行=4 补齐=11帧 耗时=196ms",
            homeMaterializeLine(rows = 15, frames = 11, elapsedMs = 196L, firstRows = 4),
        )
    }
}
