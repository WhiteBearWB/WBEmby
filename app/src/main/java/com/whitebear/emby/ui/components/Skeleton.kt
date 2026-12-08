package com.whitebear.emby.ui.components

import androidx.compose.animation.animateColor
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.uiDp

/** 骨架屏底纹：白色 6% → 12% 叠加，1.2s 循环（和卡片的半透明白层次同一套，不用实心灰）。 */
@Composable
fun skeletonColor(): androidx.compose.ui.graphics.Color {
    val transition = rememberInfiniteTransition(label = "skeletonTransition")
    val color by transition.animateColor(
        initialValue = WbSoftTint,
        targetValue = WbColor.FocusRing.copy(alpha = 0.12f),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonColor",
    )
    return color
}

@Composable
fun SkeletonBox(
    modifier: Modifier,
    shape: Shape = RoundedCornerShape(WbDimens.PosterCorner),
) {
    Box(modifier.clip(shape).background(skeletonColor()))
}

/** 一行海报的骨架。 */
@Composable
fun SkeletonRow(
    modifier: Modifier = Modifier,
    cardWidth: Dp = posterWidth(),
    wide: Boolean = false,
    count: Int = 6,
    withHeader: Boolean = true,
) {
    Column(modifier) {
        if (withHeader) {
            SkeletonBox(Modifier.width(140.dp).height(22.dp), RoundedCornerShape(6.dp))
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(posterGap())) {
            repeat(count) {
                Column {
                    SkeletonBox(
                        if (wide) Modifier.width(cardWidth * 1.6f).aspectRatio(16f / 9f)
                        else Modifier.width(cardWidth).aspectRatio(2f / 3f),
                    )
                    Spacer(Modifier.height(8.dp))
                    SkeletonBox(Modifier.width(cardWidth * 0.72f).height(12.dp), RoundedCornerShape(4.dp))
                }
            }
        }
    }
}

/** 海报网格骨架。 */
@Composable
fun SkeletonGrid(
    columns: Int,
    modifier: Modifier = Modifier,
    rows: Int = 2,
) {
    // 网格骨架的间距跟着屏幕倍率走：卡宽已经缩放，间距不缩会在 4K 上挤成一排。
    Column(modifier, verticalArrangement = Arrangement.spacedBy(uiDp(WbDimens.CardGap))) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(uiDp(WbDimens.CardGap))) {
                repeat(columns) {
                    Column(Modifier.weight(1f)) {
                        SkeletonBox(Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                        Spacer(Modifier.height(8.dp))
                        SkeletonBox(Modifier.fillMaxWidth(0.7f).height(12.dp), RoundedCornerShape(4.dp))
                    }
                }
            }
        }
    }
}

/**
 * 加载中的海报占位卡：**可聚焦**（自绘焦点环 + 缩放），点击等于"重试/无操作"。
 *
 * 骨架期若整块不可聚焦，焦点只能停在返回键上，用户按上下左右毫无反应（用户第 7 条）。
 * 因此占位卡走和真卡一样的焦点链路，网格在加载中依然可用 D-pad 上下移动。
 */
@Composable
fun SkeletonPosterCard(
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    // 占位卡是海报卡的替身，吃同一套三档缩放（焦点 1.10 / 紧邻 1.05 / 其余 1.00），
    // 数据到位时卡片不会跳尺寸；横版行的占位卡由 [SkeletonMediaRow] 传 NONE + 1.05。
    scaleState: PosterScaleState = PosterScaleState.NONE,
    focusScale: Float = WB_POSTER_FOCUS_SCALE,
    neighbourScale: Float = WB_POSTER_NEIGHBOUR_SCALE,
) {
    val shape = RoundedCornerShape(WbDimens.PosterCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val color = skeletonColor()
    // 缩放目标档只算一次：焦点框的 scale 必须和 wbScaleTo 用同一个数（框要贴住放大后的占位卡）。
    val cardScale = when (if (focused) PosterScaleState.FOCUSED else scaleState) {
        PosterScaleState.FOCUSED -> focusScale
        PosterScaleState.NEIGHBOUR -> neighbourScale
        PosterScaleState.NONE -> 1f
    }
    Column(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .wbClickable(onClick)
            .wbScaleTo(cardScale),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(if (wide) 16f / 9f else 2f / 3f)
                // 占位卡吃和真卡同一个焦点框，也守同一条规则：只包占位图那一块，文字条在框外。
                .wbFocusableFrame(focusKey, WbDimens.PosterCorner, cardScale, focused)
                .clip(shape)
                .background(color),
        )
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth(0.72f)
                .height(12.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color),
        )
    }
}

/**
 * 骨架行：和真实媒体行走同一套 56dp 贴边 + 可聚焦占位卡。
 *
 * 首页首屏在真机（外网服务器）要等几秒，如果骨架整块不可聚焦，这段时间方向键完全没反应，
 * 焦点只能停在顶栏（用户第 7 条）。所以占位卡做成可聚焦、带焦点环，加载完成后再由页面
 * 把焦点交给真实的第一张卡。
 */
@Composable
fun SkeletonMediaRow(
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    count: Int = 6,
    cardWidth: Dp = posterWidth(),
    focusRequester: FocusRequester? = null,
    onAnyFocusChanged: (Boolean) -> Unit = {},
) {
    val width = if (wide) cardWidth * 1.62f else cardWidth
    var focusedIndex by remember { mutableStateOf(-1) }
    LaunchedEffect(focusedIndex) { onAnyFocusChanged(focusedIndex >= 0) }
    // 骨架行就是首页最上面那两行（库卡行 / 继续观看行）的加载形态，必须和真实行走**同一条**
    // 驱动：[ProvideSpringRowScroll]。以前这里用 [ProvideRowBringIntoViewSpec]（系统自带的
    // bring-into-view）：它只把焦点卡最小限度塞进视口，既没有 56dp 贴边，也不走 WbMotion 弹簧，
    // 于是同一行在"加载中"和"加载完成"是两种手感（用户反馈：这两行没有弹簧动效）。
    // 骨架行与真实行用同一个"只组合可见项"的 state（理由见 rememberVisibleOnlyRowState）。
    val listState = rememberVisibleOnlyRowState()
    ProvideSpringRowScroll(listState) {
        LazyRow(
            modifier = modifier,
            state = listState,
            contentPadding = PaddingValues(
                horizontal = WbDimens.ScreenPadH,
                // 海报占位行要按 1.10 算上下余量，横版占位行仍按库卡那套（1.05）。
                vertical = if (wide) libraryRowScaleInset() else posterRowScaleInset(),
            ),
            horizontalArrangement = Arrangement.spacedBy(posterGap()),
        ) {
            items(count) { index ->
                SkeletonPosterCard(
                    modifier = Modifier.width(width),
                    wide = wide,
                    focusRequester = if (index == 0) focusRequester else null,
                    onFocusChanged = { focused ->
                        if (focused) focusedIndex = index else if (focusedIndex == index) focusedIndex = -1
                    },
                    // 首页骨架卡和最终的海报卡 / 横版卡同一缩放，加载完成时手感不变：
                    // 海报行 = 焦点 1.10 / 紧邻 1.05 / 其余 1.00，横版行 = 只聚焦放大的 1.05。
                    scaleState = if (wide) {
                        PosterScaleState.NONE
                    } else {
                        posterScaleStateOf(index, focusedIndex.takeIf { it >= 0 })
                    },
                    focusScale = if (wide) WB_LIBRARY_FOCUS_SCALE else WB_POSTER_FOCUS_SCALE,
                )
            }
        }
    }
}

/** 单张大图骨架（首页 Hero / 详情页）。 */
@Composable
fun SkeletonBackdrop(modifier: Modifier = Modifier, height: Dp = 300.dp) {
    SkeletonBox(modifier.fillMaxWidth().height(height), RoundedCornerShape(WbDimens.BackdropCorner))
}

/** 一行文字占位（详情页等外部模块也在用）。 */
@Composable
fun SkeletonLine(width: Dp, height: Dp = 14.dp, modifier: Modifier = Modifier) {
    SkeletonBox(modifier.width(width).height(height), RoundedCornerShape(4.dp))
}

/** 圆形占位（头像 / 图标位）。 */
@Composable
fun SkeletonDot(size: Dp = 40.dp, modifier: Modifier = Modifier) {
    SkeletonBox(modifier.size(size), RoundedCornerShape(50))
}
