package com.whitebear.emby.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.SearchHistoryCache
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.pushSearchHistory
import com.whitebear.emby.core.data.removeSearchHistoryEntry
import com.whitebear.emby.core.data.searchHistoryFile
import com.whitebear.emby.core.data.writeSearchHistory
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.SkeletonGrid
import com.whitebear.emby.ui.components.WB_KEY_BACKSPACE
import com.whitebear.emby.ui.components.WB_KEY_ENTER
import com.whitebear.emby.ui.components.WbAsyncImage
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.components.WbTextField
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftPanelCorner
import com.whitebear.emby.ui.components.cardTitle
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbPosterUrl
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SEARCH_DEBOUNCE_MS = 300L
private const val LEFT_WEIGHT = 0.4f
private const val RIGHT_WEIGHT = 0.6f

/** 结果卡片固定小尺寸：右栏 60% 宽下按 108dp 自适应，1080p 上每行 6 列。 */
private val ResultCardMinWidth = 108.dp

/**
 * 搜索页：左右分栏。
 *  - 左 40%：输入框 + 自绘遥控器键盘（纵向排在输入框下）；
 *  - 右 60%：单一结果网格（不再按影片/剧集分区），卡片固定小尺寸 [ResultCardMinWidth]。
 * 「确定」键把焦点从键盘交给结果区第一个结果（[FocusRequester] 衔接）。
 */
@Composable
fun SearchScreen(onOpenDetail: (String) -> Unit, onBack: () -> Unit) {
    val gridState = rememberLazyGridState()
    val fieldFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ItemDto>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var pendingJump by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }

    // ---- 搜索历史（C3）：最近 20 条查询，去重、最新在前，落盘到 filesDir/search_history.json ----
    // 进程内那份由 SearchHistoryCache 持有：这一页离开组合再进来时照样读得到（不必等上一次落盘）。
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    val historyFile = remember(appContext) { searchHistoryFile(appContext.filesDir) }
    var history by remember { mutableStateOf(SearchHistoryCache.snapshot(historyFile)) }

    /** 写盘只是"下次启动还在"：状态先更新，<8KB 的小文件丢给 IO 线程。 */
    fun persistHistory(next: List<String>) {
        history = SearchHistoryCache.replace(next)
        scope.launch { withContext(Dispatchers.IO) { runCatching { writeSearchHistory(historyFile, next) } } }
    }

    /**
     * 记一条查询。只在用户真的"提交"过这次查询时调用（点「确定」、点一条历史）：
     * 搜索是随输入防抖的，逐字记会把"三"、"三体"这种半截词也塞进历史。
     */
    fun recordQuery(term: String) {
        val next = pushSearchHistory(history, term)
        if (next == history) return
        persistHistory(next)
    }

    fun deleteQuery(term: String) {
        val next = removeSearchHistoryEntry(history, term)
        if (next == history) return
        persistHistory(next)
        // 删光了历史面板就消失了：焦点必须马上落到输入框，否则方向键会失去落点。
        if (next.isEmpty()) runCatching { fieldFocus.requestFocus() }
    }

    fun clearHistory() {
        if (history.isEmpty()) return
        persistHistory(emptyList())
        runCatching { fieldFocus.requestFocus() }
    }

    RequestInitialFocus(fieldFocus, fieldFocused)

    LaunchedEffect(query, retry) {
        error = null
        val term = query.trim()
        if (term.isEmpty()) {
            results = emptyList()
            searched = false
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(SEARCH_DEBOUNCE_MS)
        val loaded = runCatching { searchItems(term) }
        loaded.onSuccess {
            results = it
            searched = true
        }.onFailure {
            results = emptyList()
            searched = false
            error = it.message?.takeIf { m -> m.isNotBlank() } ?: "搜索失败，请稍后重试"
        }
        searching = false
        runCatching { gridState.scrollToItem(0) }
    }

    // 键盘「确定」→ 结果区：等结果真的出来后把焦点交给第一个结果。
    LaunchedEffect(results, pendingJump) {
        if (pendingJump && results.isNotEmpty()) {
            delay(80)
            runCatching { firstResultFocus.requestFocus() }
            pendingJump = false
        }
    }

    // 根容器不再自带底色：让 AppNav 的全局模糊背景图透出来（与主页一致）。
    // 外层 Box + provider：把共享焦点框接到这一页（overlay 与内容必须同一个作用域）。
    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = WbDimens.ScreenPadH, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            WbIconButton(onClick = onBack, label = "返回", focusRequester = backFocus) { tint ->
                BackGlyph(tint, Modifier.size(18.dp))
            }
            Text("搜索", style = WbType.Display, color = WbColor.TextPrimary)
            if (searching) {
                CircularProgressIndicator(
                    color = WbColor.Accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
            } else if (searched) {
                Text("共 " + results.size + " 个结果", style = WbType.Caption, color = WbColor.TextTertiary)
            }
        }

        Row(
            Modifier.weight(1f).fillMaxWidth().padding(
                start = WbDimens.ScreenPadH,
                end = WbDimens.ScreenPadH,
                bottom = 18.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // ── 左栏 40%：输入框 + 键盘 ──────────────────────────────
            Column(
                Modifier
                    .weight(LEFT_WEIGHT)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(WbSoftPanelCorner))
                    .background(WbSoftFill)
                    .padding(20.dp),
            ) {
                WbTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索影片、剧集…",
                    focusRequester = fieldFocus,
                    onFocusChanged = { fieldFocused = it },
                    height = 44.dp,
                )
                Spacer(Modifier.height(10.dp))
                // ── 搜索历史（C3）：只在输入框为空时出现，贴在搜索框下方 ─────────────────
                // 占"键盘之外剩下的高度"（fill = false）：历史多到放不下时它自己纵向滚动，键盘永远
                // 留在面板里；历史少时它就贴着键盘，和没有历史时的排版完全一样。
                if (query.isBlank() && history.isNotEmpty()) {
                    SearchHistoryPanel(
                        terms = history,
                        onPick = { term ->
                            // 点历史即搜索：填回输入框、记一次（提到最前）、跳到结果区。
                            // 输入框一有内容面板就消失（点中的那一行正是焦点所在），所以先把焦点交给
                            // 输入框，等结果回来 pendingJump 再把它送到第一个结果——中间不会出现"没有
                            // 落点"的空档（搜索失败 / 没有结果时焦点就停在输入框上）。
                            query = term
                            recordQuery(term)
                            runCatching { fieldFocus.requestFocus() }
                            pendingJump = true
                            retry++
                        },
                        onDelete = { term -> deleteQuery(term) },
                        onClear = { clearHistory() },
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.height(10.dp))
                }
                CompactSearchKeyboard(
                    onKey = { ch ->
                        when (ch) {
                            WB_KEY_BACKSPACE -> if (query.isNotEmpty()) query = query.dropLast(1)
                            // 防抖是实时的，「确定」顺便把焦点送到结果区，并把这**一次**查询记进历史。
                            WB_KEY_ENTER -> {
                                recordQuery(query)
                                pendingJump = true
                                retry++
                            }

                            else -> query += ch
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "按「确定」跳到搜索结果",
                    style = WbSoftCaption,
                    color = WbColor.TextSecondary.copy(alpha = 0.7f),
                )
            }

            // ── 右栏 60%：单一结果网格（小卡片） ────────────────────
            Column(
                Modifier
                    .weight(RIGHT_WEIGHT)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(WbSoftPanelCorner))
                    .background(WbSoftFill)
                    .padding(20.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            query.isBlank() -> "搜索结果"
                            searching && results.isEmpty() -> "正在搜索…"
                            else -> "搜索结果 · " + results.size + " 项"
                        },
                        style = WbType.Section,
                        color = WbColor.TextPrimary,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (results.isEmpty()) "" else "按 ← 返回键盘",
                        style = WbType.Caption,
                        color = WbColor.TextTertiary,
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        error != null -> ErrorState(
                            message = error!!,
                            onRetry = { retry++ },
                            modifier = Modifier.fillMaxSize(),
                        )

                        query.isBlank() -> EmptyState(
                            title = "输入关键词开始搜索",
                            hint = "用左侧遥控器键盘输入，按「确定」跳到结果。",
                            modifier = Modifier.fillMaxSize(),
                        )

                        searching && results.isEmpty() -> Box(Modifier.fillMaxSize()) {
                            SkeletonGrid(columns = 5, rows = 2)
                        }

                        searched && results.isEmpty() -> EmptyState(
                            title = "没有找到与「" + query.trim() + "」相关的内容",
                            hint = "换个关键词试试",
                            modifier = Modifier.fillMaxSize(),
                        )

                        else -> LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = ResultCardMinWidth),
                            state = gridState,
                            contentPadding = PaddingValues(bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(results.size) { index ->
                                val item = results[index]
                                Box(Modifier.padding(4.dp)) {
                                    ResultCard(
                                        item = item,
                                        onClick = { onOpenDetail(item.id) },
                                        focusRequester = if (index == 0) firstResultFocus else null,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // 整页一个共享焦点框：外层 **Box** 的最后一个子节点 —— 画在内容之上，且不参与内容那一列的测量。
    // ⚠ 它是 Canvas(Modifier.fillMaxSize())：放进上面那个 Column 里就成了"非权重子节点"，
    // Column 会先把剩余高度整个量给它，权重 1f 的左/右两栏随后只能拿到 0 高度 —— 面板一个都不画，
    // 整页只剩全局模糊背景；而且 Canvas 的原点被顶栏整体下移，框会画在没有内容的空处。
    // 结构由 PageLayerOrderTest 钉住（浮层父容器必须是 Box、且是本作用域最后一个子节点）。
    FocusFrameOverlay()
    }
    }
}

/**
 * 搜索结果小卡片：2:3 海报 + 一行标题（Caption，比标准卡片的 BodySmall 低一档）。
 * 尺寸由网格单元宽度决定，不再读全局海报尺寸设置。
 */
@Composable
private fun ResultCard(
    item: ItemDto,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(WbDimens.PosterCorner)
    var focused by remember(item.id) { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            .wbFocusScale(focused, scale = 1.02f),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                // 框只包海报，标题在框外；挂在图片节点上并排在 .clip 之前（外扩 4dp 不被圆角裁掉）。
                .wbFocusableFrame(focusKey, WbDimens.PosterCorner, 1.02f, focused)
                .clip(shape)
                .background(WbSoftFill),
        ) {
            WbAsyncImage(
                url = wbPosterUrl(item, 240),
                contentDescription = cardTitle(item),
                modifier = Modifier.fillMaxSize(),
                targetWidth = 240,
                targetHeight = 360,
                placeholderText = cardTitle(item),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            cardTitle(item),
            style = WbSoftCaption,
            color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private suspend fun searchItems(term: String): List<ItemDto> =
    ServiceLocator.repository.items(searchTerm = term, limit = 60).items
