package com.whitebear.emby.ui.screens.person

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.LocalShowWatchedBadge
import com.whitebear.emby.ui.components.PosterCard
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.SkeletonGrid
import com.whitebear.emby.ui.components.WbAsyncImage
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.components.posterGap
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.posterWidth
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 作品网格分页步长：与媒体库页一致，避免同一屏列数下出现半行空位。
private const val PAGE_SIZE = 60
private val GridInset = 20.dp
private val AvatarSize = 88.dp

/**
 * 人物页：大标题姓名 + 圆角头像 + 参演作品海报网格。
 *
 * 焦点基线：进页面焦点在返回键，往下进海报网格；点海报进详情页，返回键回上一页。
 * 三态齐全：骨架（首屏加载）/ 错误（可聚焦"重试"）/ 空（没有参演作品）。
 */
@Composable
fun PersonScreen(
    personId: String,
    personName: String,
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val backFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val prefs by ServiceLocator.prefsStore.prefs.collectAsState()

    var items by remember { mutableStateOf<List<ItemDto>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var loadingFirst by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var moreError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var backFocused by remember { mutableStateOf(false) }

    val displayName = personName.ifBlank { "人物" }
    val avatarUrl = remember(personId) { personAvatarUrl(personId, displayName) }

    LaunchedEffect(personId, retry) {
        loadingFirst = true
        error = null
        moreError = null
        items = emptyList()
        endReached = false
        if (personId.isBlank()) {
            error = "缺少人物信息，无法加载作品"
            loadingFirst = false
            return@LaunchedEffect
        }
        val result = runCatching { loadPage(personId, 0) }
        result.onSuccess {
            items = it.items
            total = it.totalRecordCount
            endReached = it.items.size < PAGE_SIZE
        }.onFailure {
            error = it.message?.takeIf { m -> m.isNotBlank() } ?: "无法加载这个人的作品"
        }
        loadingFirst = false
    }

    RequestInitialFocus(backFocus, backFocused)
    // 错误态把焦点交给"重试"，和详情页保持一致的兜底。
    LaunchedEffect(error) {
        if (error == null) return@LaunchedEffect
        repeat(10) {
            runCatching { retryFocus.requestFocus() }
            delay(50)
        }
    }
    // 换人时回到网格顶部，避免沿用上一个人的滚动位置。
    LaunchedEffect(personId) {
        runCatching { gridState.scrollToItem(0) }
    }

    fun loadMore() {
        if (loadingMore || endReached || loadingFirst) return
        loadingMore = true
        moreError = null
        scope.launch {
            val result = runCatching { loadPage(personId, items.size) }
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
            .collect { lastVisible -> if (lastVisible >= items.size - 8) loadMore() }
    }

    // 宿主里顺带提供共享焦点框控制器：这一页的海报卡与顶栏都走同一个框。
    CompositionLocalProvider(
        LocalShowWatchedBadge provides prefs.showWatchedBadge,
        LocalFocusFrameController provides rememberFocusFrameController(),
    ) {
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            PersonHeader(
                name = displayName,
                avatarUrl = avatarUrl,
                subtitle = if (total > 0) "参演作品 · 共 " + total + " 部" else "参演作品",
                onBack = onBack,
                backFocus = backFocus,
                onBackFocusChanged = { backFocused = it },
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val gap = posterGap()
                val usable = maxWidth - WbDimens.ScreenPadH * 2
                val columns = ((usable + gap) / (posterWidth() + gap)).roundToInt().coerceIn(3, 8)
                when {
                    loadingFirst -> Column(Modifier.padding(horizontal = WbDimens.ScreenPadH)) {
                        SkeletonGrid(columns = columns, rows = 2)
                    }

                    error != null -> ErrorState(
                        message = error ?: "无法加载这个人的作品",
                        onRetry = { retry++ },
                        modifier = Modifier.fillMaxSize(),
                        retryFocusRequester = retryFocus,
                    )

                    items.isEmpty() -> EmptyState(
                        title = displayName + " 还没有参演作品",
                        hint = "在 Emby 服务器上确认这部作品的演员信息后再试",
                        actionLabel = "重新加载",
                        onAction = { retry++ },
                    )

                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        contentPadding = PaddingValues(
                            start = WbDimens.ScreenPadH - GridInset,
                            end = WbDimens.ScreenPadH - GridInset,
                            bottom = 28.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(gap - GridInset * 2),
                        verticalArrangement = Arrangement.spacedBy(gap - GridInset * 2),
                    ) {
                        items(items.size) { index ->
                            val item = items[index]
                            Box(Modifier.padding(GridInset)) {
                                PosterCard(
                                    item = item,
                                    onClick = { onOpenDetail(item.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                    width = null,
                                )
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            PersonGridFooter(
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
        // 整页一个共享焦点框（画在内容之上）。
        FocusFrameOverlay()
        }
    }
}

/** 顶栏：返回键 + 圆角头像 + 姓名大标题 + 作品数。 */
@Composable
private fun PersonHeader(
    name: String,
    avatarUrl: String?,
    subtitle: String,
    onBack: () -> Unit,
    backFocus: FocusRequester,
    onBackFocusChanged: (Boolean) -> Unit,
) {
    val avatarShape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = WbDimens.ScreenPadH, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        WbIconButton(
            onClick = onBack,
            label = "返回",
            focusRequester = backFocus,
            onFocusChanged = onBackFocusChanged,
        ) { tint -> BackGlyph(tint, Modifier.size(18.dp)) }
        Box(
            Modifier
                .size(AvatarSize)
                .clip(avatarShape)
                .background(WbColor.Surface2),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).ifBlank { "?" },
                style = WbType.Title,
                color = Color(0xFF0B1020),
            )
            WbAsyncImage(
                url = avatarUrl,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                targetWidth = 264,
                targetHeight = 264,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                name,
                style = WbType.Display,
                color = WbColor.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle, style = WbType.BodySmall, color = WbColor.TextSecondary, maxLines = 1)
        }
    }
}

/** 网格底部：加载中 / 加载失败可重试 / 已到末尾。 */
@Composable
private fun PersonGridFooter(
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
                Spacer(Modifier.height(8.dp))
                FocusableButton("重试", onRetry, primary = false)
            }

            endReached -> Text("已经到底了", style = WbType.Caption, color = WbColor.TextTertiary)
        }
    }
}

/**
 * 人物头像地址：这里只有 id 和姓名，没有人物条目的 ImageTag，
 * 所以先用一个最小 [ItemDto] 走 [com.whitebear.emby.core.data.EmbyRepository.imageUrlFor]
 * （无 tag 也会出图），拿不到再退回按 id 拼的 [com.whitebear.emby.core.data.EmbyRepository.imageUrl]。
 */
private fun personAvatarUrl(personId: String, name: String): String? {
    if (personId.isBlank()) return null
    val person = ItemDto(id = personId, name = name, type = "Person")
    val fromItem = runCatching {
        ServiceLocator.repository.imageUrlFor(person, "Primary", 264, null)
    }.getOrNull()
    if (!fromItem.isNullOrBlank()) return fromItem
    return runCatching {
        ServiceLocator.repository.imageUrl(personId, "Primary", null, 264, null)
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

private suspend fun loadPage(personId: String, startIndex: Int): ItemsResult =
    ServiceLocator.repository.personItems(personId, startIndex = startIndex, limit = PAGE_SIZE)
