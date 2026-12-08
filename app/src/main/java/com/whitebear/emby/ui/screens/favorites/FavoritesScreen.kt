package com.whitebear.emby.ui.screens.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import android.util.Log
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.FocusableChip
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.PosterCard
import com.whitebear.emby.ui.components.ProvideSpringGridScroll
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.SkeletonGrid
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.components.posterGap
import com.whitebear.emby.ui.components.posterScaleStateOf
import com.whitebear.emby.ui.components.posterWidth
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.launch

private const val PAGE_SIZE = 60

/** 收藏页取证的日志 tag：一次请求/一次布局各一行，logcat -s Favorites 就能复盘。 */
private const val FAV_TAG = "Favorites"
// 与媒体库逐项一致：格子内边距 20dp 只用来给焦点缩放（1.10 档单侧溢出 ≈ 卡宽 × 5%
// ＋ 2dp 描边）留余量，卡片之间的视觉间距由 spacedBy(gap - GridInset * 2) 抵回去。
private val GridInset = 20.dp

/** 顶部分类：切换时换 includeItemTypes，收藏过滤与分页策略保持一致。 */
private enum class FavoriteTab(val label: String, val types: List<String>) {
    ALL("全部", listOf("Movie", "Series")),
    MOVIE("电影", listOf("Movie")),
    SERIES("剧集", listOf("Series")),
}

/** 收藏页：电影 / 剧集的海报网格，顶部可按分类过滤，触底再取 60 条。 */
@Composable
fun FavoritesScreen(onOpenDetail: (String) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val backFocus = remember { FocusRequester() }
    val firstCardFocus = remember { FocusRequester() }

    var items by remember { mutableStateOf<List<ItemDto>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var loadingFirst by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var moreError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var backFocused by remember { mutableStateOf(false) }
    var firstCardFocused by remember { mutableStateOf(false) }
    // 网格内焦点下标（-1 = 焦点不在网格里），焦点三档缩放靠它算，和媒体库同一套。
    var gridFocusIndex by remember { mutableStateOf(-1) }
    var tab by remember { mutableStateOf(FavoriteTab.ALL) }
    // 取证用的"上一次尺寸"：布局回调只在尺寸真的变了的时候记一行日志。
    val contentSize = remember { IntArray(2) { -1 } }
    val firstCellSize = remember { IntArray(2) { -1 } }

    // 切分类 = 换 includeItemTypes 重新拉第一页；旧列表与分页游标一起作废。
    LaunchedEffect(retry, tab) {
        loadingFirst = true
        error = null
        moreError = null
        items = emptyList()
        total = 0
        endReached = false
        Log.i(
            FAV_TAG,
            "请求第一页：includeItemTypes=" + tab.types + " filters=[IsFavorite] sortBy=DateCreated " +
                "startIndex=0 limit=" + PAGE_SIZE,
        )
        val result = runCatching { loadPage(0, tab) }
        result.onSuccess {
            val first = it.items.firstOrNull()
            Log.i(
                FAV_TAG,
                "第一页返回：items=" + it.items.size + " total=" + it.totalRecordCount +
                    " first=" + (first?.let { i ->
                        "id=" + i.id + " name=" + i.name + " type=" + i.type + " year=" + i.productionYear
                    } ?: "无"),
            )
            val page = firstFavoritesPage(it, PAGE_SIZE)
            items = page.items
            total = page.total
            endReached = page.endReached
        }.onFailure {
            Log.w(FAV_TAG, "第一页失败：" + it.message, it)
            error = it.message?.takeIf { m -> m.isNotBlank() } ?: "无法加载收藏内容"
        }
        loadingFirst = false
    }

    // 取证：这一帧走的是哪个分支（骨架 / 出错 / 空态 / 网格）。
    LaunchedEffect(loadingFirst, error, items.size) {
        Log.i(
            FAV_TAG,
            "分支：loadingFirst=" + loadingFirst + " error=" + error + " items=" + items.size +
                " total=" + total + " endReached=" + endReached + " tab=" + tab.label,
        )
    }

    // 取证：网格的视口量到了多少、视口里到底有几项（0 项 = 一项都没画）。
    LaunchedEffect(items.size) {
        if (items.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(600)
        val info = gridState.layoutInfo
        Log.i(
            FAV_TAG,
            "网格视口：viewport=" + info.viewportStartOffset + ".." + info.viewportEndOffset +
                " first=" + (info.visibleItemsInfo.firstOrNull()?.index ?: -1) + " total=" + info.totalItemsCount +
                " visible=" + info.visibleItemsInfo.size +
                " items=" + info.visibleItemsInfo.joinToString { v -> v.index.toString() + "@" + v.offset },
        )
    }

    val gridReady = !loadingFirst && error == null && items.isNotEmpty()
    if (gridReady) {
        RequestInitialFocus(firstCardFocus, firstCardFocused)
    } else {
        RequestInitialFocus(backFocus, backFocused)
    }

    fun loadMore() {
        if (loadingMore || endReached || loadingFirst) return
        loadingMore = true
        moreError = null
        scope.launch {
            val result = runCatching { loadPage(items.size, tab) }
            result.onSuccess {
                val page = moreFavoritesPage(items, it, PAGE_SIZE)
                Log.i(
                    FAV_TAG,
                    "追加一页：startIndex=" + items.size + " 返回=" + it.items.size +
                        " → 累计=" + page.items.size + " total=" + page.total + " endReached=" + page.endReached,
                )
                items = page.items
                total = page.total
                endReached = page.endReached
            }.onFailure {
                moreError = it.message?.takeIf { m -> m.isNotBlank() } ?: "加载更多失败"
            }
            loadingMore = false
        }
    }

    LaunchedEffect(gridState, endReached, loadingFirst, items.size) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                if (lastVisible >= items.size - 8) loadMore()
            }
    }

    // 外层 Box + provider：把共享焦点框接到这一页。overlay 必须和内容在同一个 provider 作用域里，
    // 否则它读到的是外层的 null、一个节点都不组合 —— 媒体库"没框"就是这么来的。
    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = WbDimens.ScreenPadH, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WbIconButton(
                onClick = onBack,
                label = "返回",
                focusRequester = backFocus,
                onFocusChanged = { backFocused = it },
            ) { tint -> BackGlyph(tint, Modifier.size(18.dp)) }
            Text("收藏", style = WbType.Title, color = WbColor.TextPrimary)
            if (total > 0) {
                Text("共 " + total + " 项", style = WbSoftCaption, color = WbColor.TextTertiary)
            }
        }

        // 分类 tab：默认「全部」，切分类清空列表回到第一页。
        Row(
            Modifier.fillMaxWidth().padding(start = WbDimens.ScreenPadH, end = WbDimens.ScreenPadH, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FavoriteTab.entries.forEach { entry ->
                val selected = entry == tab
                FocusableChip(
                    text = entry.label,
                    selected = selected,
                    onClick = {
                        if (!selected) {
                            tab = entry
                            scope.launch { runCatching { gridState.scrollToItem(0) } }
                        }
                    },
                )
            }
        }

        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // 取证：内容区实际拿到的尺寸（权重 1f 被挤成 0 高度时这里会直接写出来）。
                // 只在尺寸变化时记一行——布局回调每帧都可能来，全量打会把 logcat 淹掉。
                .onGloballyPositioned { c -> logSizeOnce(contentSize, "内容区", c.size) },
        ) {
            // 列策略抄媒体库：列数跟着全局海报尺寸走（纯函数，见 FavoriteGrid.kt / FavoriteGridTest）。
            val geometry = favoriteGridGeometry(
                availableWidth = maxWidth - WbDimens.ScreenPadH * 2,
                posterWidth = posterWidth(),
                posterGap = posterGap(),
                inset = GridInset,
            )
            val columns = geometry.columns
            LaunchedEffect(geometry) {
                Log.i(FAV_TAG, "网格参数：" + geometry + " maxWidth=" + maxWidth + " maxHeight=" + maxHeight)
            }
            when (favoritesBranch(loadingFirst, error != null, items.size)) {
                FavoritesBranch.SKELETON -> Column(Modifier.padding(horizontal = WbDimens.ScreenPadH)) {
                    SkeletonGrid(columns = columns, rows = 2)
                }

                FavoritesBranch.ERROR -> ErrorState(
                    message = error ?: "无法加载收藏内容",
                    onRetry = { retry++ },
                    modifier = Modifier.fillMaxSize(),
                )

                FavoritesBranch.EMPTY -> EmptyState(
                    title = "还没有收藏的内容（在详情页按「收藏」）",
                    hint = "在影片或剧集详情页按「收藏」，收藏项就会出现在这里。",
                    actionLabel = "重新加载",
                    onAction = { retry++ },
                )

                FavoritesBranch.GRID -> ProvideSpringGridScroll(gridState) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        contentPadding = PaddingValues(
                            start = WbDimens.ScreenPadH - GridInset,
                            end = WbDimens.ScreenPadH - GridInset,
                            top = 26.dp,
                            bottom = 64.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(geometry.spacing),
                        verticalArrangement = Arrangement.spacedBy(geometry.spacing),
                    ) {
                        items(items.size) { index ->
                            val item = items[index]
                            Box(
                                Modifier
                                    .padding(GridInset)
                                    .then(
                                        if (index == 0) {
                                            Modifier.onGloballyPositioned { c ->
                                                logSizeOnce(firstCellSize, "首格", c.size)
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            gridFocusIndex = index
                                            if (index == 0) firstCardFocused = true
                                        } else {
                                            if (gridFocusIndex == index) gridFocusIndex = -1
                                            if (index == 0) firstCardFocused = false
                                        }
                                    },
                            ) {
                                PosterCard(
                                    item = item,
                                    onClick = { onOpenDetail(item.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                    focusRequester = if (index == 0) firstCardFocus else null,
                                    width = null,
                                    // 与媒体库同一档位公式：焦点卡 1.10 / 其余 1.00。
                                    scaleState = posterScaleStateOf(index, gridFocusIndex),
                                )
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            FavoritesFooter(
                                loading = loadingMore,
                                error = moreError,
                                endReached = endReached,
                                onRetry = { loadMore() },
                            )
                        }
                    }
                }
            }
        }
    }
    // 整页一个共享焦点框：必须是外层 **Box** 的最后一个子节点 —— 这样它才画在内容之上，
    // 又不参与内容那一列的测量。
    // ⚠ 它是 Canvas(Modifier.fillMaxSize())：放进上面那个 Column 里就成了"非权重子节点"，
    // Column 会先把剩余高度整个量给它，权重 1f 的网格随后只能拿到 0 高度 —— 卡片一个都不画，
    // 整页只剩全局模糊背景；而且 Canvas 的原点被顶栏 + 分类栏整体下移，框会画在没有卡片的空处。
    // 结构由 PageLayerOrderTest 钉住（浮层父容器必须是 Box、且是本作用域最后一个子节点）。
    FocusFrameOverlay()
    }
    }
}

/** 网格底部：加载中 / 加载失败可重试 / 已到末尾。 */
@Composable
private fun FavoritesFooter(
    loading: Boolean,
    error: String?,
    endReached: Boolean,
    onRetry: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            loading -> CircularProgressIndicator(
                color = WbColor.Accent,
                strokeWidth = 2.dp,
                modifier = Modifier.size(20.dp),
            )

            error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error, style = WbType.BodySmall, color = WbColor.Danger)
                Spacer(Modifier.size(8.dp))
                FocusableButton("重试", onRetry, primary = false)
            }

            endReached -> Text("已经到底了", style = WbSoftCaption, color = WbColor.TextTertiary)
        }
    }
}

/**
 * 同一个尺寸只记一行（[last] 是 remember 出来的 lastWidth/lastHeight）。
 * 布局回调每次布局都会来一趟，不设门的话滚动一下就是几百行日志。
 */
private fun logSizeOnce(last: IntArray, what: String, size: androidx.compose.ui.unit.IntSize) {
    if (last[0] == size.width && last[1] == size.height) return
    last[0] = size.width
    last[1] = size.height
    Log.i(FAV_TAG, what + "：size=" + size.width + " x " + size.height)
}

private suspend fun loadPage(startIndex: Int, tab: FavoriteTab): ItemsResult =
    ServiceLocator.repository.items(
        includeItemTypes = tab.types,
        recursive = true,
        filters = listOf("IsFavorite"),
        sortBy = "DateCreated",
        sortOrder = "Descending",
        startIndex = startIndex,
        limit = PAGE_SIZE,
    )