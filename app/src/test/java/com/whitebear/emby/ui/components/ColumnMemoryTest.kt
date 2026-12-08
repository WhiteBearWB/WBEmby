package com.whitebear.emby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 列记忆的挑列契约（ChaiChai gc1.java:8-59 + mb1.java:5-7：换行时挑
 * `|cardCenterX - lastCenterX|` 最小的那张卡，列不跳）。
 *
 * 这一版把"每张卡自己量中心 X"换成了"行把 LazyRow 已经算好的布局结果交出来"：
 * 卡的中心 X = 行左边线 + 项偏移 + 项宽/2，三个量都是布局阶段已经存在的数。
 * 因此这里钉的是一条**纯函数**契约（不依赖 Compose、不做任何测量）：
 *  - 挑最近的那张、距离相同时取小下标（结果稳定）；
 *  - 候选只等于"这一帧真的在组合里的卡"（滚出视口的卡本来就不在候选里，不需要注销）；
 *  - 一个候选都没有时不接管焦点（返回 null）。
 */
class ColumnMemoryTest {

    /** 一行海报：行左边线 0，卡宽 320，间距 40 → 中心 X 依次 160 / 520 / 880。 */
    private fun row(
        vararg items: Triple<Int, Int, Int>,
        leftPx: Float = 0f,
    ): RowGeometry = RowGeometry(
        leftPx = leftPx,
        slots = items.map { (index, offset, size) -> RowSlot(index, offset, size) },
    )

    private fun posters(leftPx: Float = 0f): RowGeometry = row(
        Triple(0, 0, 320),
        Triple(1, 360, 320),
        Triple(2, 720, 320),
        leftPx = leftPx,
    )

    @Test
    fun noCandidatesNeverClaimsFocus() {
        assertNull(closestColumn(RowGeometry(0f, emptyList()), 0f))
        assertNull(ColumnMemory().closestTo(0f))
    }

    @Test
    fun centerIsRowLeftPlusItemOffsetPlusHalfWidth() {
        val geometry = posters(leftPx = 48f)
        assertEquals(48f + 0f + 160f, cardCenterX(geometry, 0)!!, 0.01f)
        assertEquals(48f + 360f + 160f, cardCenterX(geometry, 1)!!, 0.01f)
        // 不在这一帧的候选里（滚出视口 / 还没量到）→ 没有中心，绝不返回一个编出来的坐标。
        assertNull(cardCenterX(geometry, 9))
    }

    @Test
    fun picksTheCardWhoseCenterIsClosest() {
        val geometry = posters()
        assertEquals(1, closestColumn(geometry, 520f))
        // 偏一点点还是同一张卡。
        assertEquals(1, closestColumn(geometry, 620f))
        assertEquals(1, closestColumn(geometry, 500f))
        assertEquals(0, closestColumn(geometry, -900f))
        assertEquals(2, closestColumn(geometry, 5000f))
    }

    @Test
    fun distanceTiesPickTheLowerIndex() {
        // 160 与 520 的中点是 340：等距时取小下标（同一批按键永远挑同一张，不抖）。
        assertEquals(0, closestColumn(posters(), 340f))
        // 520 与 880 的中点 700 同理。
        assertEquals(1, closestColumn(posters(), 700f))
    }

    @Test
    fun rowLeftShiftMovesEveryCenterTogether() {
        // 行整体右移 100px（例如换成有左留白的容器）：所有卡的中心 X 一起右移，
        // 而"挑哪一列"只看相对距离，所以挑中的下标不变。
        val shifted = row(Triple(0, 0, 320), Triple(1, 360, 320), leftPx = 100f)
        assertEquals(100f + 160f, cardCenterX(shifted, 0)!!, 0.01f)
        assertEquals(0, closestColumn(shifted, 260f))
        assertEquals(1, closestColumn(shifted, 460f))
    }

    @Test
    fun horizontalScrollChangesTheOffsetsNotTheFormula() {
        // 行往左横滚 200px：LazyRow 报的项偏移整体减少（首项变成 -200，第二项 160）。
        val scrolled = row(Triple(0, -200, 320), Triple(1, 160, 320))
        assertEquals(-40f, cardCenterX(scrolled, 0)!!, 0.01f)
        assertEquals(320f, cardCenterX(scrolled, 1)!!, 0.01f)
        // 上一行焦点卡中心在 320 → 这一行挑中 1 号卡（同列）。
        assertEquals(1, closestColumn(scrolled, 320f))
    }

    @Test
    fun visibleOnlyCandidatesExcludeScrolledOutCards() {
        // 横滚到最右：0 / 1 号卡已经不在 visibleItemsInfo 里，候选只剩 2 号。
        val scrolledOut = row(Triple(2, 0, 320))
        assertEquals(2, closestColumn(scrolledOut, 200f))
        assertNull(cardCenterX(scrolledOut, 0))
        assertNull(cardCenterX(scrolledOut, 1))
    }

    @Test
    fun memoryDelegatesToTheRowGeometry() {
        // 行绑定什么，页面就问什么：绑定之前的空实现返回 null（不接管焦点）。
        val memory = ColumnMemory()
        assertNull(memory.centerOf(0))
        assertNull(memory.closestTo(100f))
        memory.geometry = { posters() }
        assertEquals(520f, memory.centerOf(1)!!, 0.01f)
        assertEquals(1, memory.closestTo(500f))
    }
}
