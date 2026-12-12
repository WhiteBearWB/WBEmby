package com.whitebear.emby.ui.screens.detail

/** 按显示顺序导航，只访问有可聚焦内容的区块。边界不循环。 */
internal fun detailAdjacentBlock(blocks: List<Int>, current: Int, direction: Int): Int? {
    val index = blocks.indexOf(current)
    if (index < 0) return null
    return blocks.getOrNull(index + direction)
}
