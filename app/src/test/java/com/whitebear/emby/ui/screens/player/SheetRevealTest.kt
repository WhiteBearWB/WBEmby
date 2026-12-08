package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板选中行的贴合判据（用户反馈：「刚开始往下选的时候焦点框贴在页面顶部，直到最底部选项出现才脱离」）。
 *
 * 真机日志把根因钉在老写法上：每次选中都 `animateScrollToItem(selectedRow)`，滚动偏移每次都变成
 * 「下一项 / 0」—— 选中行被钉在视口**顶端**，框于是看着不动、内容往上抽；只有滚到列表尽头、
 * 钉不动了，行才重新往下走（日志尾部 bounds.y 206 → 331 → 437 → 543 → 718 → 824 就是那一段）。
 *
 * 这里钉的是新判据的两条契约：
 *  1. **已完整可见 → 0**：调用点据此一个滚动命令都不发，选中一行不会顺手把它拽到顶上；
 *  2. **没进组合 → null**：交给调用点按索引滚一次（贴它进来的那一边），而不是假装"贴合量是 0"。
 *
 * 像素取真机那一套几何：4K/1080P 同密度 2.0 时视口 748px、行高 94px、pad 6dp = 12px。
 */
class SheetRevealTest {

    private val viewportStart = 0
    private val viewportEnd = 748
    private val rowSize = 94
    private val padPx = 12f

    // ============================================================ 贴合量

    @Test
    fun `a fully visible row never asks for a scroll`() {
        // 一行安安稳稳在中间：一个像素都不滚 —— 老写法在这种情形下也会把它拽到顶上。
        assertEquals(0f, reveal(rowOffset = 300), 0.01f)
        // 顶在残留留白里（首行、滚动位置 0）：contentPadding 已经把它让出来了，同样不滚。
        assertEquals(
            0f,
            sheetRevealDelta(
                rowOffset = 0,
                rowSize = rowSize,
                viewportStart = -12,
                viewportEnd = viewportEnd,
                padPx = padPx,
            )!!,
            0.01f,
        )
    }

    @Test
    fun `a row clipped at the bottom scrolls by just enough`() {
        // 行底 794 超出"视口底 - pad = 736"58px：只滚 58px，不多滚一屏。
        assertEquals(58f, reveal(rowOffset = 700), 0.01f)
    }

    @Test
    fun `a row clipped at the top scrolls back by just enough`() {
        // 行顶 -20，比"视口顶 + pad = 12"还高 32px：往回滚 32px。
        assertEquals(-32f, reveal(rowOffset = -20), 0.01f)
    }

    @Test
    fun `the pad keeps the focus frame inside the viewport`() {
        // 行本身"看得见"，但框比行多出 5.25dp，贴边就会被裁：pad 把它往里收 8px。
        assertEquals(-8f, reveal(rowOffset = 4), 0.01f)
        // 刚好吃满预留：不再多滚（残差为 0，别让每一帧都发一次 1px 的滚动）。
        assertEquals(0f, reveal(rowOffset = 12), 0.01f)
    }

    @Test
    fun `a row that is not composed has no measurement`() {
        assertNull(sheetRevealDelta(null, null, viewportStart, viewportEnd, padPx))
        assertNull(sheetRevealDelta(0, null, viewportStart, viewportEnd, padPx))
        assertNull(sheetRevealDelta(null, rowSize, viewportStart, viewportEnd, padPx))
    }

    // ============================================================ 未组合时的落点

    @Test
    fun `jumping down lands the row on the bottom edge not the top`() {
        // 往下走：inset = 748 - 12 - 94 = 642，scrollOffset = -642 → 行贴下缘进来。
        assertEquals(-642, jumpDown(targetIndex = 8, firstVisibleIndex = 2))
        assertTrue("往下跳不许再钉顶（scrollOffset 必须是负的）", jumpDown(8, 2) < 0)
    }

    @Test
    fun `jumping up lands the row on the top edge`() {
        assertEquals(0, jumpDown(targetIndex = 1, firstVisibleIndex = 6))
        // 目标就是当前首行：没有可跳的方向，退回上缘。
        assertEquals(0, jumpDown(targetIndex = 6, firstVisibleIndex = 6))
    }

    @Test
    fun `an unknown or oversized row falls back to the top edge`() {
        // 行高量不到（可见项里没有任何 Entry）：不做"贴底"这种猜测，退回系统对齐。
        assertEquals(0, jumpDown(targetIndex = 8, firstVisibleIndex = 2, entrySizePx = 0))
        // 行比视口还高：贴底会把它推出上缘，同样退回上缘。
        assertEquals(0, jumpDown(targetIndex = 8, firstVisibleIndex = 2, entrySizePx = 900))
    }

    // ============================================================ 小工具

    private fun reveal(rowOffset: Int): Float = sheetRevealDelta(
        rowOffset = rowOffset,
        rowSize = rowSize,
        viewportStart = viewportStart,
        viewportEnd = viewportEnd,
        padPx = padPx,
    )!!

    private fun jumpDown(
        targetIndex: Int,
        firstVisibleIndex: Int,
        entrySizePx: Int = rowSize,
    ): Int = sheetJumpScrollOffset(
        targetIndex = targetIndex,
        firstVisibleIndex = firstVisibleIndex,
        viewportStart = viewportStart,
        viewportEnd = viewportEnd,
        entrySizePx = entrySizePx,
        padPx = padPx,
    )
}
