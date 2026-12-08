package com.whitebear.emby.ui.screens.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * 详情页头部那张「模糊海报背景」的几何与暗角参数 —— 全部是纯数值，JVM 单测直接钉住。
 *
 * 模糊本身不在这里：底图由 ui/components 的 rememberScreenBackdrop 录一帧 + 1/4 降采样盒滤算出来
 * （**一次性**，不是每帧 RenderEffect），这个文件只负责"把它画在哪、缩放多少、往上挪多少、
 * 上面压多黑的角"。
 *
 * 为什么视差必须有 [DETAIL_BACKDROP_PARALLAX_MAX_DP] 上限：底图是整屏位图，位移是 1:1 的像素平移，
 * 挪多了就会露出画布边缘（所以 [detailBackdropLayer] 还另外做了同量的 overscan）。24dp 是"看得出
 * 背景在跟着页面走，但视线仍然落在文字上"的那一档。
 */

/** 视差位移的上限（1080p 校准值，24dp）。 */
internal const val DETAIL_BACKDROP_PARALLAX_MAX_DP = 24f

/**
 * 滚动量 → 位移量的比例：页面滚 100px，背景只挪 12px。
 *
 * 1:1 会让背景和内容一起动（等于没视差）；0.30 又太快——位移 24dp 的上限只要滚 80px 就吃满了，
 * 后面一整段长滚动里背景是死的，看不出"跟着页面走"。0.12 让上限落在滚 200px（≈100dp）处，
 * 于是整个首屏滚动过程里背景都在缓慢移动，滚到深处才自然停住。
 */
internal const val DETAIL_BACKDROP_PARALLAX_FACTOR = 0.12f

/** 暗角的一档：[fraction] 是半径比例（0 = 中心，1 = 最外沿），[alpha] 是这一档叠加的暗度。 */
internal data class VignetteStop(val fraction: Float, val alpha: Float)

/**
 * 径向暗角的三档：中心透气 → 中段轻压 → 四角最暗。
 *
 * 为什么要径向而不是又一条线性渐变：海报被糊过之后是一整块均匀的亮色，线性渐变只会把画面切成
 * 上下两半；径向暗角才有"画面被一圈暗边收住"的观感（文字区靠下面那条横向压暗另外保证）。
 */
internal fun detailVignetteRadialStops(): List<VignetteStop> = listOf(
    VignetteStop(0.00f, 0f),
    VignetteStop(0.46f, 0.18f),
    VignetteStop(1.00f, 0.72f),
)

/** 暗角椭圆的中心（相对宽高）：略高于正中，避开底部一条更暗的收边。 */
internal const val DETAIL_VIGNETTE_CENTER_X = 0.5f
internal const val DETAIL_VIGNETTE_CENTER_Y = 0.42f

/**
 * 暗角半径（相对屏幕短边）：0.92 让最外那一档落在画面之内。
 *
 * [Brush.radialGradient] 超出半径之后取的是最后一档颜色，所以半径不能太小（四角会变成一块恒定
 * 暗块、出现一条看得见的弧线），也不能太大（外沿那一档永远走不到，暗角等于没压）。0.92 是
 * "16:9 屏上四角刚好进入最后一档"的那一档。
 */
internal const val DETAIL_VIGNETTE_RADIUS_FRACTION = 0.92f

/** 暗角的底色：和详情页两片压暗层同一个近黑色，不引入第二种黑。 */
internal val DetailVignetteColor = Color(0xFF07090C)

/**
 * 「页面滚了多少」→「这一帧的视差位移（px）」。上移为负（背景逆着内容往上走）。
 *
 * 三条退化：
 *  - [maxOffsetPx] ≤ 0（还没量到密度 / 关闭效果）→ 0，一个像素都不挪；
 *  - 滚动量未知（NaN）→ 0，不猜；
 *  - 已经滚过首块（调用方给 +∞，见 [detailParallaxScrollPx]）→ 夹到 -maxOffsetPx，背景停在终点，
 *    不会因为"滚得越深挪得越多"把整张图推出画布。
 */
internal fun detailBackdropParallaxPx(
    scrollPx: Float,
    maxOffsetPx: Float,
    factor: Float = DETAIL_BACKDROP_PARALLAX_FACTOR,
): Float {
    if (maxOffsetPx <= 0f) return 0f
    if (scrollPx.isNaN()) return 0f
    return (-scrollPx * factor).coerceIn(-maxOffsetPx, 0f)
}

/**
 * 视差用的滚动量（px）：首块还顶着视口时就是它被推上去的那一段，已经滚过首块时给 +∞。
 *
 * 用 [LazyListState.firstVisibleItemScrollOffset] 而不是"累加各区块高度"：后者要在组合期记账，
 * 而这里只需要一个单调量——首块滚出视口之后位移早就夹到上限了，给 +∞ 就等价于"饱和"。
 */
internal fun detailParallaxScrollPx(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int): Float =
    if (firstVisibleItemIndex <= 0) firstVisibleItemScrollOffset.toFloat() else Float.POSITIVE_INFINITY

/**
 * 给详情页现算一个"读滚动量"的 lambda。
 *
 * 返回的 lambda 必须在**绘制阶段**调用（[detailBackdropLayer] 就是这么用的）：它读的是
 * LazyListState 的 snapshot state，在绘制里读只会让这一层重绘，不会让整页重组。
 */
@Composable
internal fun rememberDetailParallaxProbe(listState: LazyListState): () -> Float {
    val density = LocalDensity.current
    val maxOffsetPx = with(density) { DETAIL_BACKDROP_PARALLAX_MAX_DP.dp.toPx() }
    return remember(listState, maxOffsetPx) {
        {
            detailBackdropParallaxPx(
                scrollPx = detailParallaxScrollPx(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                ),
                maxOffsetPx = maxOffsetPx,
            )
        }
    }
}

/**
 * 把模糊底衬铺满这一层，并按 [parallaxPx] 上下平移。
 *
 * overscan：目标矩形在上下各多画 [DETAIL_BACKDROP_PARALLAX_MAX_DP] 那么多，位移之后画布边缘仍然
 * 有内容——否则"往上挪 24dp"的第一帧就会在底部露出 24dp 的底色。
 *
 * [FilterQuality.Low]（双线性）而不是默认：源图已经被降到 1/4 并糊过，再高的采样质量看不出差别，
 * 但每帧多花的采样是实打实的。
 */
@Composable
internal fun Modifier.detailBackdropLayer(
    backdrop: ImageBitmap?,
    parallaxPx: () -> Float,
): Modifier {
    if (backdrop == null) return this
    val density = LocalDensity.current
    val overscanPx = with(density) { DETAIL_BACKDROP_PARALLAX_MAX_DP.dp.toPx() }
    return drawBehind {
        val shift = parallaxPx()
        val dstHeight = (size.height + overscanPx * 2f).roundToInt().coerceAtLeast(1)
        val dstWidth = size.width.roundToInt().coerceAtLeast(1)
        drawImage(
            image = backdrop,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(backdrop.width, backdrop.height),
            dstOffset = IntOffset(0, (-overscanPx + shift).roundToInt()),
            dstSize = IntSize(dstWidth, dstHeight),
            alpha = 1f,
            filterQuality = FilterQuality.Low,
        )
    }
}

/** 径向暗角的笔刷缓：只有尺寸变化时才重建 Brush，绘制阶段不再每次分配一个对象。 */
private class VignetteBrushCache {
    var key = IntSize.Zero
    var brush: Brush? = null
}

/**
 * 模糊海报上的那圈暗角。只在绘制里多画一条矩形，不参与布局，也不改变任何尺寸。
 *
 * [stops] 默认是 [detailVignetteRadialStops]：中心透明、外沿 72% 近黑。参数是纯数据，单测钉着
 * 「中心比外沿亮、外沿不至于全黑」这两条，改暗角不会顺手把海报糊死。
 */
@Composable
internal fun Modifier.detailVignette(
    stops: List<VignetteStop> = detailVignetteRadialStops(),
): Modifier {
    if (stops.isEmpty()) return this
    val cache = remember { VignetteBrushCache() }
    return drawBehind {
        val key = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val cached = cache.brush
        val brush = if (cached != null && cache.key == key) {
            cached
        } else {
            val radius = size.minDimension * DETAIL_VIGNETTE_RADIUS_FRACTION
            Brush.radialGradient(
                colorStops = stops
                    .map { it.fraction to DetailVignetteColor.copy(alpha = it.alpha) }
                    .toTypedArray(),
                center = Offset(size.width * DETAIL_VIGNETTE_CENTER_X, size.height * DETAIL_VIGNETTE_CENTER_Y),
                radius = if (radius > 0f) radius else 1f,
            ).also {
                cache.key = key
                cache.brush = it
            }
        }
        drawRect(brush)
    }
}
