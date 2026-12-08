package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RowRevealTest {

    private val items = listOf(RowItem(3, 0, 200), RowItem(4, 216, 200), RowItem(5, 432, 200))

    @Test
    fun aFullyVisibleNeighbourScrollsNotAtAll() {
        // 第 5 项完整可见（432..632 在 0..800 内）→ 不滚，这就是「4→5 不该翻页」的核心。
        assertEquals(0, rowRevealDelta(5, items, 0, 800))
    }

    @Test
    fun aClippedRightItemOnlyScrollsTheOverflow() {
        // 第 5 项结束于 632，视口右界 600 - 余量 100 = 500 → 只滚 132px（不是整页）。
        assertEquals(132, rowRevealDelta(5, items, 0, 600, padPx = 100))
        // 没有余量时只滚 32px。
        assertEquals(32, rowRevealDelta(5, items, 0, 600, padPx = 0))
    }

    @Test
    fun aClippedLeftItemScrollsBack() {
        // 第 4 项起点 100 落在左界 200 之外 → 往回滚 100px。
        assertEquals(-100, rowRevealDelta(4, listOf(RowItem(4, 100, 200)), 200, 800))
    }

    @Test
    fun anUncomposedNeighbourIsEstimatedFromTheAnchor() {
        // 只有 3/4 可见，目标 5 未组合：步长 216，锚点 4 结束于 416，视口右 800 → 已够，滚 0。
        assertEquals(0, rowRevealDelta(5, listOf(RowItem(3, 0, 200), RowItem(4, 216, 200)), 0, 800))
        // 视口右 500 时差 132px → 只滚 132。
        assertEquals(132, rowRevealDelta(5, listOf(RowItem(3, 0, 200), RowItem(4, 216, 200)), 0, 500))
    }

    @Test
    fun noVisibleItemsMeansNoIdea() {
        assertNull(rowRevealDelta(5, emptyList(), 0, 800))
        assertNull(rowRevealDelta(5, items, 800, 800))
    }

    @Test
    fun stepFallsBackToTheItemSize() {
        assertEquals(216, itemStep(items))
        assertEquals(200, itemStep(listOf(RowItem(1, 50, 200))))
    }
}
