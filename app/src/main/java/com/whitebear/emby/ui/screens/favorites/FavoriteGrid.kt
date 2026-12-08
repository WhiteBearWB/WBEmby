package com.whitebear.emby.ui.screens.favorites

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import kotlin.math.roundToInt

/**
 * 收藏页网格的几何量（纯数据，无 Compose 状态）：全部由「页面可用宽 + 海报设置」算出来。
 *
 * 抽出来的原因：收藏页出过一次「计数有 68 项、网格里一张卡都不画」的事故，可疑点集中在
 * 列数 / 间距 / 卡宽这一串除法上（列数为 0、间距把格子压成负宽、卡宽为 0）。这些都是
 * 纯算术，必须能脱离设备验证，所以从 @Composable 里搬到这里，见 FavoriteGridTest。
 *
 * 约定：[inset] 是**格子内边距**（给焦点缩放 1.10 留溢出的余量），[spacing] 是网格项
 * 之间真正的间距，为负值——它把格子内边距造成的双倍留白抵回去，于是肉眼看到的卡间距
 * 仍然等于 [visualGap]（= 设置里的海报间距）。
 */
data class FavoriteGridGeometry(
    /** 列数（已夹在 [minColumns]..[maxColumns] 之间）。 */
    val columns: Int,
    /** 一格的总宽：卡片 + 两侧内边距。 */
    val cellWidth: Dp,
    /** 卡片自己的宽（= 格宽 − 2×内边距），也就是每张海报实际占的宽。 */
    val cardWidth: Dp,
    /** 网格项之间的间距（负值 = 抵回格子内边距）。 */
    val spacing: Dp,
    /** 相邻卡片的中心距（= 格宽 + 间距）。 */
    val pitch: Dp,
    /** 肉眼看到的卡间距（= 间距 + 2×内边距），应当恒等于设置里的海报间距。 */
    val visualGap: Dp,
) {
    companion object {
        const val minColumns = 3
        const val maxColumns = 8
    }
}

/**
 * 算网格几何。
 *
 * 列数沿用「可用宽 / (卡宽 + 间距)」：每格宽度始终接近设置里那张卡片的宽度，所以改海报
 * 尺寸就等于改一屏放几张卡。列数下限 [FavoriteGridGeometry.minColumns] 保证窄屏上不会
 * 退化成 0 列（0 列 = 一格都不布局 = 一页空白），上限 8 列保证大屏上不会碎成一排缩略图。
 *
 * @param availableWidth 页面可用宽，**已经减掉左右 WbDimens.ScreenPadH**
 * @param posterWidth 设置里的海报宽（posterWidth()）
 * @param posterGap 设置里的海报间距（posterGap()）
 * @param inset 格子内边距（收藏页 / 媒体库同一档：20dp）
 */
fun favoriteGridGeometry(
    availableWidth: Dp,
    posterWidth: Dp,
    posterGap: Dp,
    inset: Dp,
): FavoriteGridGeometry {
    val columns = ((availableWidth + posterGap) / (posterWidth + posterGap))
        .roundToInt()
        .coerceIn(FavoriteGridGeometry.minColumns, FavoriteGridGeometry.maxColumns)
    val spacing = posterGap - inset * 2
    // 可用宽 = 列数×格宽 + 间距×(列数−1)：格宽把间距摊掉，加起来正好铺满。
    val cell = ((availableWidth - spacing * (columns - 1)) / columns).coerceAtLeast(0.dp)
    return FavoriteGridGeometry(
        columns = columns,
        cellWidth = cell,
        // 兜底夹到 0：极端窄的窗口也绝不给出一张负宽的卡（负宽 = 什么都不画）。
        cardWidth = (cell - inset * 2).coerceAtLeast(0.dp),
        spacing = spacing,
        pitch = cell + spacing,
        visualGap = spacing + inset * 2,
    )
}

/** 内容区当前该画什么。顺序固定：骨架 → 出错 → 空态 → 网格，空态只在「真的没有收藏」时命中。 */
enum class FavoritesBranch { SKELETON, ERROR, EMPTY, GRID }

/**
 * 选分支。
 *
 * 事故复盘时这一条是重点：空列表被误判会直接画成空态（「还没有收藏的内容」），而不是网格
 * ——所以「空态 / 有数据」的判定必须能单测，不能只靠读 when 的分支顺序。
 * [hasError] 优先于空态：请求失败时 items 也是空的，不能让用户看到「你没有收藏」。
 */
fun favoritesBranch(loadingFirst: Boolean, hasError: Boolean, itemCount: Int): FavoritesBranch = when {
    loadingFirst -> FavoritesBranch.SKELETON
    hasError -> FavoritesBranch.ERROR
    itemCount == 0 -> FavoritesBranch.EMPTY
    else -> FavoritesBranch.GRID
}

/** 一页之后的列表状态：条目、总条数、是否已经到底。 */
data class FavoritesPage(
    val items: List<ItemDto>,
    val total: Int,
    val endReached: Boolean,
)

/** 第一页：整体替换（切分类 / 重试时旧列表必须作废，不能和新分类的内容拼在一起）。 */
fun firstFavoritesPage(result: ItemsResult, pageSize: Int): FavoritesPage =
    FavoritesPage(
        items = result.items,
        total = result.totalRecordCount,
        endReached = pageEnds(result, pageSize),
    )

/**
 * 追加一页：**顺序拼接、不重排**，返回新列表（[current] 本身不可变，调用方把它塞回 state）。
 *
 * 短页（或空页）即到底：服务器总数 68、每页 60 时，第二页只回 8 条 → 之后不再请求。
 * 恰好整页（60/60）时还要再来一次——那条请求会回空页，然后才收口。
 */
fun moreFavoritesPage(current: List<ItemDto>, result: ItemsResult, pageSize: Int): FavoritesPage =
    FavoritesPage(
        items = current + result.items,
        total = result.totalRecordCount,
        endReached = pageEnds(result, pageSize),
    )

private fun pageEnds(result: ItemsResult, pageSize: Int): Boolean =
    result.items.isEmpty() || result.items.size < pageSize
