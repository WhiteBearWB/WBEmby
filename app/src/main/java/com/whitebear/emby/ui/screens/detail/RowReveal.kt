package com.whitebear.emby.ui.screens.detail

/**
 * 横向行把某一项滚进视野的**最小位移**（px，正数 = 内容向左滚 / 往后翻）。
 *
 * 为什么不用 `animateScrollToItem(index)`：那个函数会把目标项**钉在视口起点**，
 * 于是"第 4 集按右键到第 5 集"这种一格位移会变成整行瞬移到最左（用户反馈的"翻了一页"）。
 * 这里只算"还差多少才刚好露全"，已经露全就返回 0，一个像素都不滚。
 */
internal fun rowRevealDelta(
    index: Int,
    visible: List<RowItem>,
    viewportStart: Int,
    viewportEnd: Int,
    padPx: Int = 0,
): Int? {
    if (viewportEnd <= viewportStart) return null
    val item = visible.firstOrNull { it.index == index }
    if (item != null) {
        val left = viewportStart + padPx
        val right = viewportEnd - padPx
        val itemEnd = item.offset + item.size
        return when {
            item.offset < left -> item.offset - left          // 左被裁：往回滚
            itemEnd > right -> itemEnd - right                // 右被裁：往前走
            else -> 0                                          // 已完整可见：不滚
        }
    }
    // 目标项还没进组合：用最近的已组合项按"等宽 + 固定间距"估算，只滚到"刚好露出来"。
    val anchor = visible.lastOrNull { it.index < index } ?: visible.firstOrNull() ?: return null
    val step = itemStep(visible)
    if (step <= 0) return null
    val anchorEnd = anchor.offset + anchor.size
    return if (anchor.index < index) {
        val delta = (index - anchor.index) * step - ((viewportEnd - padPx) - anchorEnd)
        delta.coerceAtLeast(0)
    } else {
        val delta = (anchor.index - index) * step - (anchor.offset - (viewportStart + padPx))
        delta.coerceAtMost(0)
    }
}

/** 一项占的像素（含间距）：用可见项之间的相邻差推断，退化为第一项尺寸。 */
internal fun itemStep(visible: List<RowItem>): Int {
    val sorted = visible.sortedBy { it.index }
    for (i in 1 until sorted.size) {
        val gap = sorted[i].offset - sorted[i - 1].offset
        if (gap > 0) return gap
    }
    return sorted.firstOrNull()?.size ?: 0
}

/** 行里某一项的位置快照（与 Compose 解耦，便于单测）。 */
internal data class RowItem(val index: Int, val offset: Int, val size: Int)
