package com.whitebear.emby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [RowBringIntoViewSpec] 的滚动距离（px）契约：
 * 焦点项与前后缘至少留 pad，已经在"舒服区间"里就返回 0（不许再滚一次）。
 */
class RowBringIntoViewSpecTest {

    private val pad = 96f

    @Test
    fun comfortablePositionDoesNotScroll() {
        // 中间位置：两边都够宽。
        assertEquals(0f, RowBringIntoViewSpec(pad).calculateScrollDistance(800f, 300f, 1920f), 0.01f)
    }

    @Test
    fun firstItemRestingOnContentPaddingDoesNotScroll() {
        // 滚到最左：首项正好停在 contentPadding(48dp) 上，差值 0 → 不补第二段滚动。
        assertEquals(0f, RowBringIntoViewSpec(pad).calculateScrollDistance(96f, 300f, 1920f), 0.01f)
    }

    @Test
    fun lastItemRestingOnContentPaddingDoesNotScroll() {
        // 滚到最右：末项右边缘正好停在 containerSize - pad。
        assertEquals(0f, RowBringIntoViewSpec(pad).calculateScrollDistance(1524f, 300f, 1920f), 0.01f)
    }

    @Test
    fun itemTooCloseToStartEdgeScrollsBack() {
        // 焦点项左边缘贴到 0dp：反向滚 86px，把它推回 96px。
        assertEquals(-86f, RowBringIntoViewSpec(pad).calculateScrollDistance(10f, 300f, 1920f), 0.01f)
    }

    @Test
    fun itemTooCloseToEndEdgeScrollsForward() {
        // 焦点项右边缘顶到 2000 > 1920 - 96：向前补 176px。
        assertEquals(176f, RowBringIntoViewSpec(pad).calculateScrollDistance(1700f, 300f, 1920f), 0.01f)
    }

    @Test
    fun oversizedItemAlignsToStartOnce() {
        // 比容器还宽的 item 只有一条约束生效（对齐到前缘 pad），不会在两条分支间来回跳。
        assertEquals(-96f, RowBringIntoViewSpec(pad).calculateScrollDistance(0f, 3000f, 1920f), 0.01f)
    }
}
