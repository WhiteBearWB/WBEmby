package com.whitebear.emby.ui.screens.library

import android.os.SystemClock
import android.util.Log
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.ComposeWorkTrace
import com.whitebear.emby.ui.components.FocusableChip
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalComposeWorkOwner
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.LocalShowWatchedBadge
import com.whitebear.emby.ui.components.PosterCard
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.SkeletonPosterCard
import com.whitebear.emby.ui.components.SortKey
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.includeTypesFor
import com.whitebear.emby.ui.components.posterGap
import com.whitebear.emby.ui.components.posterScaleStateOf
import com.whitebear.emby.ui.components.posterWidth
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.ProvideGridVerticalNav
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.nav.NavTransitionState
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 取证窗口的 owner 标记：过渡期间两个页面同时在组合，只有这一页的工作量才计入本页日志。 */
private const val LIBRARY_WORK_OWNER = "library"

/** 库页取证：等"数据落地"的上限（毫秒）。加载失败/空库时等不到，超时后如实收尾。 */
private const val LIBRARY_CONTENT_WAIT_MS = 8_000L

private const val PAGE_SIZE = 60
// 海报卡按三档缩放（焦点 1.10 / 紧邻 1.05 / 其余 1.00），格子四周的内边距按
// 最大的 1.10 校验：单侧溢出 = 卡宽 × 5%（中号海报 168dp ≈ 8.4dp）＋ 2dp 描边 ≈ 10.4dp，
// 原来的 12dp 只剩 1.6dp 余量，提到 20dp。
// 注意 GridInset 只是格子内边距：卡片之间的视觉间距由
// spacedBy(gap - GridInset * 2) 抵回去，间距仍是 posterGap()，卡片宽度只缩 ~2dp。
private val GridInset = 20.dp
// 网格纵向留白。顶部 26dp **小于** 48dp 舒适区：滚到 0 时首行只能停在 26dp，永远到不了 48dp，
// 所以上行驱动必须拿到这个值来判断"舒适区还可达吗"（见 planUpScroll）。底部 64dp ≥ 48dp，够用，
// 这也是下行一直正常的原因。两处（这里 / contentPadding）必须同源。
private val GridTopInset = 26.dp
private val GridBottomInset = 64.dp

/** 媒体库页：标题栏 + 排序切换 + 自适应海报网格 + 无限滚动分页。 */
@Composable
fun LibraryScreen(
    libraryId: String,
    title: String,
    collectionType: String,
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    // 取证窗口：这一页"落地"的起点（remember 无 key → 每次进这一页只跑一次）。
    // [0] = 组合起点；[1] = 布局结束时刻（根节点第一次 onGloballyPositioned 时写）。
    // 窗口带 owner：过渡期间首页也在组合，只有标着 "library" 的条目/图片才计入这一页的数字。
    val traceWindow = remember {
        val now = SystemClock.uptimeMillis()
        ComposeWorkTrace.reset(LIBRARY_WORK_OWNER, now)
        longArrayOf(now, 0L)
    }
    val traceStartMs = traceWindow[0]
    // 网格换行的滚动参数：48dp 边距的像素值（与 contentPadding 同源）+ "界面动画"开关。
    val padPx = with(LocalDensity.current) { WbDimens.ScreenPadH.toPx() }
    // 网格顶留白（px）：上行驱动用它算"还能往回滚多少"，判 48dp 舒适区是否可达。
    val topInsetPx = with(LocalDensity.current) { GridTopInset.toPx() }
    val gridAnimated = LocalUiAnimations.current
    val backFocus = remember { FocusRequester() }
    val prefs by ServiceLocator.prefsStore.prefs.collectAsState()
    // 默认排序读全局设置；非法值（旧版本残留）退回按名称。
    var sortKey by remember {
        mutableStateOf(normalizeSort(ServiceLocator.prefsStore.prefs.value.defaultSort))
    }
    // 用户手动点过排序 chip 之后就不再被"默认排序"覆盖。
    var sortTouched by remember { mutableStateOf(false) }
    LaunchedEffect(prefs.defaultSort) {
        if (!sortTouched) sortKey = normalizeSort(prefs.defaultSort)
    }
    var items by remember { mutableStateOf<List<ItemDto>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var loadingFirst by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var moreError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var backFocused by remember { mutableStateOf(false) }
    // 网格内焦点下标（-1 = 焦点不在网格里）；lastGridFocusIndex 不随失焦清零，
    // 用于"骨架占位卡被真卡替换"这一刻把焦点送回同一张卡（用户第 7 条）。
    var gridFocusIndex by remember { mutableStateOf(-1) }
    var lastGridFocusIndex by remember { mutableStateOf(-1) }

    /**
     * 库页的分段取证分两个锚点，因为这一页的"首帧"有两段，混成一个数字就会误导：
     *
     *  1. **骨架帧**：第一次进这一页时 items 是空的，首帧画的是骨架（只有纯色矩形，没有图片）。
     *     这一帧便宜，不是 1407ms 的来源；
     *  2. **内容帧**：数据落地的那一帧，`items` 从空变成最多 60 条，懒网格一次要组出可见的那十几格
     *     ——每格一张 PosterCard + 一次 ImageRequest。这一帧才是要压的那一个，也是本轮"过渡窗口内
     *     暂停图片请求"直接作用的地方（窗口里这些图只画占位，窗口一结束才统一发）。
     *
     * 所以窗口一直开着数到**内容帧上屏之后**才关：数到的图片请求才是这一页真正的开销。
     */
    LaunchedEffect(Unit) {
        val composeMs = SystemClock.uptimeMillis() - traceStartMs
        // 骨架帧：让出一帧，拿到"页面已经可见"的时刻。
        withFrameNanos { }
        val skeletonFrameMs = SystemClock.uptimeMillis() - traceStartMs
        // 等内容落地（加载失败/空库时等不到：最多等 LIBRARY_CONTENT_WAIT_MS，超时就如实收尾）。
        withTimeoutOrNull(LIBRARY_CONTENT_WAIT_MS) {
            snapshotFlow { loadingFirst }.first { !it }
        }
        // 让出两帧：内容引起的重组/布局/绘制发生在第 N 帧，第 N+1 帧才是它真正上屏的时刻。
        withFrameNanos { }
        withFrameNanos { }
        val contentFrameMs = SystemClock.uptimeMillis() - traceStartMs
        ComposeWorkTrace.stop()
        Log.i(
            "WBEmby",
            libraryFirstFrameLine(
                composeMs = composeMs,
                startMs = traceStartMs,
                layoutAtMs = traceWindow[1],
                skeletonFrameMs = skeletonFrameMs,
                contentFrameMs = contentFrameMs,
            ),
        )
    }


    LaunchedEffect(libraryId, sortKey, retry) {
        loadingFirst = true
        error = null
        moreError = null
        items = emptyList()
        endReached = false
        val result = runCatching { loadPage(libraryId, collectionType, sortKey, 0) }
        result.onSuccess {
            items = it.items
            total = it.totalRecordCount
            endReached = it.items.size < PAGE_SIZE
        }.onFailure {
            error = it.message?.takeIf { m -> m.isNotBlank() } ?: "无法加载媒体库内容"
        }
        loadingFirst = false
    }
    // 正常路径下焦点归网格（骨架期归第一张占位卡，加载完成归第一张/上次那张）。
    // 只有"空库/出错"这种没有网格的时候才把焦点交给返回键，否则两个 requestFocus 会互相抢。
    if (error != null || (!loadingFirst && items.isEmpty())) {
        RequestInitialFocus(backFocus, backFocused)
    }

    fun loadMore() {
        if (loadingMore || endReached || loadingFirst) return
        loadingMore = true
        moreError = null
        scope.launch {
            val result = runCatching { loadPage(libraryId, collectionType, sortKey, items.size) }
            result.onSuccess {
                items = items + it.items
                total = it.totalRecordCount
                if (it.items.isEmpty() || it.items.size < PAGE_SIZE) endReached = true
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

    LaunchedEffect(sortKey) {
        if (items.isNotEmpty()) gridState.scrollToItem(0)
    }

    // 外层 Box 只为把全屏焦点框叠在整页之上（框不参与布局、不吃焦点）。
    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(
        LocalShowWatchedBadge provides prefs.showWatchedBadge,
        LocalComposeWorkOwner provides LIBRARY_WORK_OWNER,
        LocalFocusFrameController provides rememberFocusFrameController(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                // 布局结束锚点：根节点被放置完 = 本次落地的测量/布局走完了，剩下才是绘制与上屏。
                // 写普通 LongArray，不进 snapshot：这个写发生在布局阶段，绝不能反过来触发重组。
                .onGloballyPositioned {
                    if (traceWindow[1] == 0L) traceWindow[1] = SystemClock.uptimeMillis()
                }
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WbDimens.ScreenPadH, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WbIconButton(
                    onClick = onBack,
                    label = "返回",
                    focusRequester = backFocus,
                    onFocusChanged = { backFocused = it },
                ) { tint -> BackGlyph(tint, Modifier.size(18.dp)) }
                Text(title.ifBlank { "媒体库" }, style = WbType.Title, color = WbColor.TextPrimary)
                if (total > 0) {
                    Text("共 " + total + " 项", style = WbSoftCaption, color = WbColor.TextTertiary)
                }
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SortKey.ALL.forEach { (key, label) ->
                        FocusableChip(
                            text = label,
                            selected = sortKey == key,
                            onClick = {
                                if (sortKey != key) sortKey = key
                                sortTouched = true
                            },
                        )
                    }
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // 列数跟着全局海报尺寸走：小 6 列 / 中 5 列 / 大 4 列（960dp 宽实测），
                // 保证每格宽度始终接近 LocalPosterScale 的卡片宽度。
                val gap = posterGap()
                val usable = maxWidth - WbDimens.ScreenPadH * 2
                val columns = ((usable + gap) / (posterWidth() + gap)).roundToInt().coerceIn(3, 8)
                // 加载中也走同一个网格：占位卡可聚焦，焦点才不会卡在不可聚焦的骨架上（用户第 7 条）。
                val gridItems = items
                val slotCount = if (loadingFirst) columns * 3 else gridItems.size
                // 骨架相位和真实数据相位必须换一批 FocusRequester：同一个 requester 先后挂到
                // "占位卡"和"真卡"上，占位卡被移除后旧挂载会让后面的 requestFocus 打空。
                val requesters = remember(loadingFirst, slotCount) {
                    List(slotCount.coerceAtLeast(1)) { FocusRequester() }
                }
                // 焦点锚点：骨架期给第一张占位卡（用户第 7 条：加载中也要能用方向键），
                // 数据到位后给"上次在网格里的那张卡"，从未进过网格则落在第一张。
                LaunchedEffect(loadingFirst, gridItems.size) {
                    // 过渡窗口内不抢焦点：requestFocus 会立刻带出一次 bring-into-view（一条 Compose
                    // 列表动画）+ 组合/测量目标卡，正好落在滑入的那 520ms 里。等窗口结束再放行；
                    // 没有过渡时 awaitIdle 立即返回，一次都不多等。
                    NavTransitionState.awaitIdle()
                    if (loadingFirst) {
                        // 骨架期只负责把焦点"放进网格"，放进去就不再抢，免得跟用户的按键打架。
                        repeat(20) {
                            if (gridFocusIndex >= 0) return@LaunchedEffect
                            runCatching { requesters.getOrNull(0)?.requestFocus() }
                            delay(50)
                        }
                        return@LaunchedEffect
                    }
                    if (gridItems.isEmpty()) return@LaunchedEffect
                    val target = lastGridFocusIndex.coerceIn(0, gridItems.size - 1)
                    // 先无条件请求一次：骨架占位卡被真卡替换时 gridFocusIndex 可能残留旧值，
                    // 只靠"值相等就退出"会误判成"已经有焦点"，于是首屏一张卡都没焦点。
                    runCatching { requesters.getOrNull(target)?.requestFocus() }
                    repeat(20) {
                        if (gridFocusIndex == target) return@LaunchedEffect
                        delay(50)
                        runCatching { requesters.getOrNull(target)?.requestFocus() }
                    }
                }
                when {
                    error != null -> ErrorState(
                        message = error!!,
                        onRetry = { retry++ },
                        modifier = Modifier.fillMaxSize(),
                    )

                    !loadingFirst && gridItems.isEmpty() -> EmptyState(
                        title = "这个媒体库里还没有内容",
                        hint = "在 Emby 服务器上扫描媒体库后再试",
                        actionLabel = "重新加载",
                        onAction = { retry++ },
                    )

                    else -> ProvideGridVerticalNav(
                        gridState = gridState,
                        columns = columns,
                        itemCount = slotCount,
                        focusedIndex = { gridFocusIndex },
                        requesters = requesters,
                        scope = scope,
                        padPx = padPx,
                        topInsetPx = topInsetPx,
                        animated = gridAnimated,
                    ) { navModifier ->
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            state = gridState,
                            // 上下方向键改走"同列 ±1 行"，避开 Compose 默认二维焦点搜索跳列（用户第 6 条）。
                            // 网格上的滚动只有这一个驱动：落焦点（同帧）→ 一条 Compose 列表动画
                            // （animateScrollToItem）。我们不自己逐帧 scrollBy，焦点也绝不等滚动落定；
                            // 动画期间网格的 bring-into-view 被换成恒 0 的规范，不会再和它抢。
                            modifier = navModifier,
                            contentPadding = PaddingValues(
                                start = WbDimens.ScreenPadH - GridInset,
                                end = WbDimens.ScreenPadH - GridInset,
                                // 上下留白按 1.10 重算（+8dp）：首行/末行的焦点卡往上下各溢出
                                // 卡高 × 5% ≈ 8~11dp，再加 2dp 描边，原来的 18/56 偏紧。
                                // 纵向 48dp 的 pad 由 [ProvideGridVerticalNav] 的落点保证
                                // （目标行上沿停在 48dp；上行先判可达，到顶就不滚）。
                                top = GridTopInset,
                                bottom = GridBottomInset,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(gap - GridInset * 2),
                            verticalArrangement = Arrangement.spacedBy(gap - GridInset * 2),
                        ) {
                            items(slotCount) { index ->
                                // 取证：这一屏到底组出了几张卡（懒网格只组可见的那几格）。
                                ComposeWorkTrace.itemComposed(LocalComposeWorkOwner.current)
                                val item = gridItems.getOrNull(index)
                                Box(
                                    Modifier
                                        .padding(GridInset)
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                gridFocusIndex = index
                                                lastGridFocusIndex = index
                                            } else if (gridFocusIndex == index) {
                                                gridFocusIndex = -1
                                            }
                                        },
                                ) {
                                    // 网格里同样只有焦点卡放大到 1.10，其余（含相邻卡）1.00。
                                    // 占位卡吃同一档位，数据到位时尺寸不跳。
                                    val scaleState = posterScaleStateOf(index, gridFocusIndex)
                                    if (item == null) {
                                        SkeletonPosterCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            focusRequester = requesters.getOrNull(index),
                                            scaleState = scaleState,
                                        )
                                    } else {
                                        PosterCard(
                                            item = item,
                                            onClick = { onOpenDetail(item.id) },
                                            modifier = Modifier.fillMaxWidth(),
                                            width = null,
                                            focusRequester = requesters.getOrNull(index),
                                            scaleState = scaleState,
                                        )
                                    }
                                }
                            }
                            if (!loadingFirst) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    GridFooter(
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
        }
        // 全屏唯一的焦点框：整页一个（不是每行 / 每卡一个），画在网格之上。
        // ⚠ 必须待在 CompositionLocalProvider **里面**：放到外面读到的 controller 是 null，
        // FocusFrameOverlay 第一行就 return、一个节点都不组合 —— 这正是"媒体库里没框"的根因。
        FocusFrameOverlay()
    }
    }
}

/**
 * 库页首帧分段（一行日志）：**组合 / 布局绘制 / 图片**，格式与首页那条一一对应，便于横向比对。
 *
 * 与首页不同的是这里**没有**"首请求/首张上屏"之外的图片分段——库页的卡片请求全部由
 * [com.whitebear.emby.ui.components.WbAsyncImage] 发出，那个计数器在窗口内数到多少就是多少；
 * 量不到的（例如布局锚点没落下）一律给 -1 并写明原因，不编数字。
 */
private fun libraryFirstFrameLine(
    composeMs: Long,
    startMs: Long,
    layoutAtMs: Long,
    skeletonFrameMs: Long,
    contentFrameMs: Long,
): String {
    val laidOut = layoutAtMs > 0L
    val layoutMs = if (laidOut) (layoutAtMs - startMs - composeMs).coerceAtLeast(0L) else -1L
    val drawMs = if (laidOut) (skeletonFrameMs - (layoutAtMs - startMs)).coerceAtLeast(0L) else -1L
    val contentMs = (contentFrameMs - skeletonFrameMs).coerceAtLeast(0L)
    return "库页首帧分段：组合=" + composeMs + "ms 布局绘制=" +
        (if (laidOut) layoutMs.toString() + "ms+" + drawMs + "ms(布局+绘制上屏，骨架帧)" else "-1ms(没量到根节点放置)") +
        " 内容上屏=+" + contentMs + "ms(骨架帧之后：数据到达 + 组卡片 + 图片)" +
        " 图片=" + ComposeWorkTrace.images + "个请求(首请求=+" + ComposeWorkTrace.firstRequestMs +
        "ms 首张上屏=+" + ComposeWorkTrace.firstShownMs + "ms) 卡片=" + ComposeWorkTrace.items
}

/** 网格底部：加载中 / 加载失败可重试 / 已到末尾。 */
@Composable
private fun GridFooter(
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

            endReached -> Text(
                "已经到底了",
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
            )
        }
    }
}

/** 设置里的默认排序；非法/旧值退回按名称。 */
private fun normalizeSort(value: String?): String =
    value?.takeIf { key -> SortKey.ALL.any { it.first == key } } ?: SortKey.NAME

private suspend fun loadPage(
    libraryId: String,
    collectionType: String,
    sortKey: String,
    startIndex: Int,
): ItemsResult =
    ServiceLocator.repository.items(
        parentId = libraryId.ifBlank { null },
        includeItemTypes = includeTypesFor(collectionType),
        startIndex = startIndex,
        limit = PAGE_SIZE,
        sortBy = sortKey,
        sortOrder = SortKey.order(sortKey),
        recursive = true,
    )