package com.whitebear.emby.ui.components

import androidx.compose.foundation.lazy.LazyListState
import kotlin.math.abs

/**
 * 行内一张卡此刻的可落焦位置（px）：**全部来自 LazyRow 自己算好的 [LazyListState.layoutInfo]**，
 * 不额外测量、也不给卡片挂任何布局回调。
 */
internal data class RowSlot(val index: Int, val offsetPx: Int, val sizePx: Int)

/**
 * 一行此刻的几何：[leftPx] 是 LazyRow 左边线的 root 坐标（行级**一次** onGloballyPositioned 得到），
 * [slots] 是这一帧真正在组合里的卡。
 *
 * 为什么用这个而不是"每张卡自己报中心 X"：卡的中心 X 完全由"行左边线 + 卡在行内的偏移 + 卡宽"
 * 决定，这三个量 LazyRow 在布局时就已经算完了（[LazyListItemInfo.offset] / [LazyListItemInfo.size]）。
 * 让每张卡各自挂一个 onGloballyPositioned 去 boundsInRoot()，等于把行已经知道的事重新量一遍：
 * 一屏 15 行 × 每行 6 张 = 90 次布局回调，每次还要沿父链走一趟求 root 坐标。行级一次就够。
 */
internal data class RowGeometry(val leftPx: Float, val slots: List<RowSlot>)

/** 第 [index] 张卡的中心 X（root 坐标，px）；这一帧不在组合里（滚出视口 / 还没量）返回 null。 */
internal fun cardCenterX(geometry: RowGeometry, index: Int): Float? {
    val slot = geometry.slots.firstOrNull { it.index == index } ?: return null
    return geometry.leftPx + slot.offsetPx + slot.sizePx / 2f
}

/**
 * 中心 X 最接近 [targetX] 的那张卡的下标；距离相同时取下标小的（结果稳定、可测）。
 *
 * 候选只在"这一帧真的能落焦的卡"里选（[RowGeometry.slots] 就是 LazyRow 的可见项）：
 * 挑到一张滚出视口的卡，requestFocus 必然失败，等于这一列根本没纠正。
 * 一个候选都没有时返回 null——这时不该接管焦点，让系统自己的几何搜索决定落点。
 */
internal fun closestColumn(geometry: RowGeometry, targetX: Float): Int? {
    var bestIndex = -1
    var bestDistance = Float.MAX_VALUE
    for (slot in geometry.slots) {
        val centerX = geometry.leftPx + slot.offsetPx + slot.sizePx / 2f
        val distance = abs(centerX - targetX)
        if (bestIndex < 0 || distance < bestDistance ||
            (distance == bestDistance && slot.index < bestIndex)
        ) {
            bestIndex = slot.index
            bestDistance = distance
        }
    }
    return if (bestIndex < 0) null else bestIndex
}

/**
 * 列记忆：一行"按中心 X 挑列"的能力，由行自己绑定实现（[geometry]）。
 *
 * 页面只做两件事：焦点落到某张卡时问 [centerOf]（记下这一列的中心 X），换行时问 [closestTo]
 * （挑和上一行同一列的那张卡）。两问都发生在**焦点变化那一刻**，不是每帧：
 *  - 不再有"每张卡一个 onGloballyPositioned + 一行一份中心 X 表"——那份表滚动时每帧重算，
 *    返回首页时一屏 90 张卡各来一次，正是要消掉的那笔开销；
 *  - 也不再有 DisposableEffect 注销：滚出视口的卡本来就不在 [RowGeometry.slots] 里。
 *
 * 纯数据 + 纯函数（[cardCenterX] / [closestColumn]），行与行怎么挑由调用方决定，
 * 行为由单元测试钉住。
 */
class ColumnMemory {

    /**
     * 行绑定的几何来源。默认返回 null = 这一行还没有可挑的卡（还没量到 / 不在组合里），
     * 这时页面不会接管焦点。
     */
    internal var geometry: () -> RowGeometry? = { null }

    /** 第 [index] 张卡此刻的中心 X；不在组合里返回 null。 */
    fun centerOf(index: Int): Float? = geometry()?.let { cardCenterX(it, index) }

    /** 中心 X 最接近 [targetX] 的那张卡的下标；候选为空返回 null。 */
    fun closestTo(targetX: Float): Int? = geometry()?.let { closestColumn(it, targetX) }
}

/**
 * 把 LazyRow 的 [LazyListState.layoutInfo] 摊成 [RowGeometry] 的候选列表。
 *
 * 只在"要挑列 / 要记中心"那一刻调用（一次焦点变化一次），不在布局回调里逐卡调用；
 * 可见项信息是 LazyList 每帧已经算好的结果，读它不产生测量。
 */
internal fun rowGeometryOf(state: LazyListState, leftPx: Float): RowGeometry {
    val visible = state.layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) return RowGeometry(leftPx, emptyList())
    return RowGeometry(leftPx, visible.map { RowSlot(it.index, it.offset, it.size) })
}
