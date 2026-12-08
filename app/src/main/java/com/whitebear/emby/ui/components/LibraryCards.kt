package com.whitebear.emby.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType

/** 库卡类型图标圆形底衬的直径。 */
private val LibraryIconSize = 42.dp

/** 媒体库类型 → 中文标签。 */
fun libraryTypeLabel(collectionType: String?): String = when (collectionType?.lowercase()) {
    "movies" -> "电影"
    "tvshows" -> "剧集"
    "music" -> "音乐"
    "boxsets" -> "合集"
    "musicvideos" -> "音乐视频"
    "homevideos" -> "家庭视频"
    "photos" -> "照片"
    "books" -> "图书"
    else -> "媒体库"
}

@Composable
private fun LibraryTypeGlyph(collectionType: String?, tint: Color, size: Dp) {
    when (collectionType?.lowercase()) {
        "movies" -> FilmGlyph(tint, Modifier.size(size))
        "tvshows" -> TvGlyph(tint, Modifier.size(size))
        "music" -> MusicGlyph(tint, Modifier.size(size))
        "boxsets" -> BoxGlyph(tint, Modifier.size(size))
        else -> LibraryGlyph(tint, Modifier.size(size))
    }
}

/**
 * 库卡：库封面（Emby CollectionFolder 的 Primary 图）+ 自下而上黑色渐变 + 库名/条目数。
 *
 * 服务器没给封面时 imageUrlFor 的地址会 404，Coil 在错误态不画任何东西，
 * 于是露出的就是下面的图标 + 渐变占位——不会出现破图，也不会出现空白块。
 */
@Composable
fun LibraryCard(
    library: ItemDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    focusScale: Float = WB_LIBRARY_FOCUS_SCALE,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    val width = posterWidth() * 1.35f
    val height = width * 0.52f
    var focused by remember(library.id) { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val typeLabel = libraryTypeLabel(library.collectionType)
    val count = library.childCount ?: 0
    val cover = remember(library.id, library.imageTags?.primary) {
        wbImageUrl(library, "Primary", LIBRARY_COVER_WIDTH)
    }
    Column(modifier.width(width)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .wbClickable(onClick)
                // 全屏焦点框只包**库封面**：这张卡的可视部分就是封面本身（库名与条目数在下面的
                // Column 里，天然在框外）。测量点挂在封面节点上、在缩放图层之前，
                // 也在 .clip 之前（外扩的 4dp 画在卡外，不会被自己的圆角裁掉）。
                .wbFocusableFrame(focusKey, WbSoftCardCorner, focusScale, focused)
                .wbCardFocusScale(focused, focusScale)
                .wbPressScale()
                .clip(shape)
                .background(WbSoftCardFill)
                // 提亮 8%（白 8% → 16%）画在封面之上；轮廓交给焦点框。
                .wbCardFocusOverlay(focused, shape, hairline = false),
        ) {
            if (cover != null) {
                // 封面铺满整张卡，不再叠渐变/文字，保证画面无遮挡。
                WbAsyncImage(
                    url = cover,
                    contentDescription = library.name,
                    modifier = Modifier.matchParentSize(),
                    targetWidth = LIBRARY_COVER_WIDTH,
                    targetHeight = (LIBRARY_COVER_WIDTH * 0.52f).toInt(),
                )
            } else {
                // 没有封面时用类型图标占位，避免空白卡片。
                Box(
                    Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(listOf(WbSoftTint, WbSoftFill)),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    LibraryTypeGlyph(
                        collectionType = library.collectionType,
                        tint = if (focused) WbColor.Accent else WbColor.TextSecondary,
                        size = 30.dp,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // 库名与条目数放到卡片下方，卡片封面保持完全可见。
        Text(
            library.name,
            style = WbType.BodySmall,
            color = WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // Emby's Views() often reports ChildCount=1 for a whole library, so only trust a real count.
        // The 电影/剧集 label was dropped on request: it repeated what the poster already shows.
        if (count > 1) {
            Text(
                count.toString() + " 项",
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 库卡封面请求宽度：卡片在 1080p@320dpi 上与 ~450px 宽，640 够用又不拖慢首屏。 */
private const val LIBRARY_COVER_WIDTH = 640

/**
 * 库卡行在**交叉轴（上下）**需要的 inset。
 *
 * 库卡比海报卡高一截：封面高 = 宽*0.52，下面还挂 8dp 间隔 + 库名 + "N 项"。所以这里按
 * "整卡高度 × 缩放余量的一半 + 1dp 内描边 + 呼吸量"算，再兜一个 [minLibraryRowInset]。
 *
 * 缩放是 token [WB_LIBRARY_FOCUS_SCALE] = [WbMotion.FocusScaleUp]（1.05）。C 方案之后卡片不再画
 * 2dp 贴边环，描边只剩 1dp 内描边（[WbSoftHairline]），余量按它算就不会少给（实际仍被下限 22dp 兜住）。
 */
@Composable
@ReadOnlyComposable
fun libraryRowScaleInset(): Dp {
    val cardWidth = posterWidth() * 1.35f
    // 封面 + 8dp 间隔 + 库名 + "N 项"
    val cardHeight = cardWidth * 0.52f + 8.dp + 22.dp + 18.dp
    val overflow = cardHeight * (WB_LIBRARY_FOCUS_SCALE - 1f) / 2f
    return (overflow + WbSoftHairline + 6.dp).coerceAtLeast(minLibraryRowInset)
}

/** 库卡行上沿留白：删掉"我的媒体库"标题后，库卡行与顶栏之间保持 16dp，不留空洞（用户第 5 条）。 */
private val LibraryRowTopInset = 16.dp

/**
 * 库卡行上沿留白：取 [LibraryRowTopInset] 与 [libraryRowScaleInset] 的较大值。
 *
 * 16dp 只够"行内边距"，盖不住焦点态的**视觉溢出**：卡片 1.05 缩放往上下各溢出约 5dp，
 * 再加 2dp 描边。行贴着滚动视口上沿时，这圈上描边正好落在视口之外被裁掉（用户反馈"最上部仍有上侧裁切"）。
 * 所以上沿按"卡高 × 缩放余量 / 2 + 描边 + 呼吸量"重算，和行下沿用同一个公式。
 */
@Composable
@ReadOnlyComposable
fun libraryRowTopInset(): Dp = maxOf(LibraryRowTopInset, libraryRowScaleInset())

/**
 * 库卡行上下 inset 的下限。
 *
 * 焦点缩放 1.05 时整卡（含下方库名）的上下溢出约 5dp，再加 2dp 描边与呼吸量，下限取 22dp
 * （1.01 时代是 16dp，用户第 6 条要求按 1.05 重算 +6dp）。
 */
private val minLibraryRowInset = 22.dp

/**
 * 首屏第一块：横向库卡行（**没有标题文字**，用户第 5 条：整块"我的媒体库"文本框已删除）。
 *
 * 56dp 横向贴边由 contentPadding + [RowBringIntoViewSpec] 共同保证（item 上不加横向偏移）：
 * 首/末项停在 contentPadding 上，中途获得的焦点卡片也至少离边缘 56dp，不再贴到 0dp；
 * 上沿按 [libraryRowTopInset]（≥ 16dp，实际取 1.05 缩放的视觉溢出 + 描边），
 * 下沿按 [libraryRowScaleInset] 给 1.05 缩放留余量。
 */
@Composable
fun LibraryRow(
    libraries: List<ItemDto>,
    onOpen: (ItemDto) -> Unit,
    modifier: Modifier = Modifier,
    firstFocusRequester: FocusRequester? = null,
    onItemFocused: ((Int) -> Unit)? = null,
    restoreFocus: RowFocusRestore? = null,
    // 列记忆（首页纵向换行）：同 [MediaRow]——每张卡登记中心 X，页面按列点名 requester。
    columnMemory: ColumnMemory? = null,
    columnRequester: ((Int) -> FocusRequester?)? = null,
    focusScale: Float = WB_LIBRARY_FOCUS_SCALE,
) {
    if (libraries.isEmpty()) return
    val gap = posterGap()
    val lastIndex = libraries.size - 1
    val restoreIndex = restoreFocus?.index?.coerceIn(0, lastIndex)
    Column(modifier.fillMaxWidth()) {
        val listState = rememberVisibleOnlyRowState(restoreIndex ?: 0)
        // 列记忆：行左边线量一次，卡中心 X 由 LazyRow 已算好的项偏移/宽度推出来（无 per-card 回调）。
        val rowLeftPx = remember { floatArrayOf(0f) }
        val geometry = remember(listState) { { rowGeometryOf(listState, rowLeftPx[0]) } }
        SideEffect { columnMemory?.geometry = geometry }
        // 焦点卡片的横向贴边留白仍按 56dp 算（[RowBringIntoViewSpec]），滚动动画由我们自己驱动：
        // 规范只记录距离并对系统返回 0，弹簧动画在 [ProvideSpringRowScroll] 里（一次按键一条动画）。
        ProvideSpringRowScroll(listState) {
            LazyRow(
                state = listState,
                modifier = Modifier.onGloballyPositioned { rowLeftPx[0] = it.positionInRoot().x },
                // 56dp 贴边同时由 contentPadding 提供：首/末项正好停在 56dp 时 spec 返回 0，
                // 不会再补第二段滚动；item 上不加横向偏移，首卡左边线与标题左边缘严格对齐。
                contentPadding = PaddingValues(
                    start = WbDimens.ScreenPadH,
                    top = libraryRowTopInset(),
                    end = WbDimens.ScreenPadH,
                    bottom = libraryRowScaleInset(),
                ),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                items(libraries.size) { index ->
                    ComposeWorkTrace.itemComposed(LocalComposeWorkOwner.current)
                    val library = libraries[index]
                    val itemRequester = when {
                        // 接回离开前那张卡优先：它是一次性锚点，挂到别的下标上就接不回来了。
                        index == restoreIndex -> restoreFocus?.requester
                        // 首项 requester（首屏落焦靠它）不能被列记忆顶掉。代价：这一行的 0 号卡不再
                        // 参与"按列点名"，只有当它就是几何最近那张时才会被系统自己挑中。
                        index == 0 -> firstFocusRequester ?: columnRequester?.invoke(index)
                        else -> columnRequester?.invoke(index)
                    }
                    Box(
                        Modifier.onFocusChanged {
                            if (it.hasFocus) {
                                onItemFocused?.invoke(index)
                            }
                        },
                    ) {
                        LibraryCard(
                            library = library,
                            onClick = { onOpen(library) },
                            focusRequester = itemRequester,
                            focusScale = focusScale,
                        )
                    }
                }
            }
        }
    }
}
