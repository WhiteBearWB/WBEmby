package com.whitebear.emby.ui.screens.detail

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.PersonDto
import com.whitebear.emby.core.model.formatRunTime
import com.whitebear.emby.ui.components.AURA_ENABLED
import com.whitebear.emby.ui.components.Aura
import com.whitebear.emby.ui.components.FocusableChip
import com.whitebear.emby.ui.components.PlayGlyph
import com.whitebear.emby.ui.components.rememberAuraColors
import com.whitebear.emby.ui.components.wbAura
import com.whitebear.emby.ui.components.PosterCard
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.ProvideSpringRowScroll
import com.whitebear.emby.ui.components.SkeletonLine
import com.whitebear.emby.ui.components.SkeletonRow
import com.whitebear.emby.ui.components.WbAsyncImage
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftOnSelected
import com.whitebear.emby.ui.components.WbSoftSectionTitle
import com.whitebear.emby.ui.components.WbSoftSelectedFill
import com.whitebear.emby.ui.components.WbSoftSelectedFillFocused
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.rememberScreenBackdrop
import com.whitebear.emby.ui.components.rememberVisibleOnlyRowState
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** 图片地址：统一走仓库的 imageUrl（带 api_key）。[maxWidth] 为 null 时不带尺寸限制（= 原图）。 */
internal fun detailImageUrl(itemId: String, imageType: String, tag: String?, maxWidth: Int?): String? =
    runCatching {
        ServiceLocator.repository.imageUrl(itemId, imageType, tag, maxWidth, null)
    }.getOrNull()

/** 缩略档的解码宽度：原图请求失败时的回退档，和改动之前同一个数。 */
internal const val DETAIL_BACKDROP_THUMB_WIDTH = 1920

/**
 * 背景候选链：自身 Backdrop → 自身 Primary → 所属剧集 Backdrop → 所属剧集 Primary。
 *
 * 真实服务器上"继续播放"进来的 Episode 通常没有自己的背景图，只有所属剧集有；
 * [com.whitebear.emby.core.data.EmbyRepository.imageUrlFor] 无自身 tag 时会指向 seriesId，
 * 这里把两种可能都列出来，由 Coil 的 error 回调逐级降级。
 *
 * [maxWidth] 为 null 时返回的是**不带尺寸限制的原图**地址：仓库只在参数非空时才追加
 * maxWidth/maxHeight（quality=90 是编码质量，不限制尺寸），所以去掉这两个参数就是服务器上的原图。
 */
internal fun detailBackdropCandidates(
    item: ItemDto,
    maxWidth: Int? = DETAIL_BACKDROP_THUMB_WIDTH,
): List<String> {
    val urls = ArrayList<String>(4)
    fun add(url: String?) {
        val value = url?.takeIf { it.isNotBlank() } ?: return
        if (!urls.contains(value)) urls += value
    }
    add(runCatching { ServiceLocator.repository.imageUrlFor(item, "Backdrop", maxWidth, null) }.getOrNull())
    add(runCatching { ServiceLocator.repository.imageUrlFor(item, "Primary", maxWidth, null) }.getOrNull())
    item.seriesId?.takeIf { it.isNotBlank() && it != item.id }?.let { seriesId ->
        add(detailImageUrl(seriesId, "Backdrop", null, maxWidth))
        add(detailImageUrl(seriesId, "Primary", null, maxWidth))
    }
    return urls
}

/** 一个背景请求候选：[url] + 它是不是原图档（只用于日志里的"来源="）。 */
internal data class DetailBackdropSource(val url: String, val original: Boolean)

/**
 * 背景请求顺序：**整条原图链在前、整条缩略链在后**。
 *
 * 以前只有缩略档（maxWidth=1920），4K 屏上等于把服务器缩过的图再放大一次——又糊又慢；
 * 现在先要原图，原图 404 / 解码失败才轮到缩略档，逐张回退的机制本身一个字没动。
 * 两档都是同一条路径，只是 Query 里有没有 maxWidth，所以同一张图在两档里各出现一次是正常的；
 * 地址完全相同的项（例如条目没有 seriesId）已经在 [detailBackdropCandidates] 里去过重，
 * 这里再按 url 去一次，避免同一个地址被请求两遍。
 */
internal fun detailBackdropSources(item: ItemDto): List<DetailBackdropSource> {
    fun tier(maxWidth: Int?, original: Boolean) =
        detailBackdropCandidates(item, maxWidth).map { DetailBackdropSource(it, original) }
    val seen = HashSet<String>(8)
    return (tier(null, original = true) + tier(DETAIL_BACKDROP_THUMB_WIDTH, original = false))
        .filter { seen.add(it.url) }
}

/** 标题区 Logo 地址：无 Logo 的条目会在服务器端 404，由 Coil 回调把文字标题接回来。 */
internal fun detailLogoUrl(item: ItemDto): String? = runCatching {
    ServiceLocator.repository.imageUrlFor(item, "Logo", 680, null)
}.getOrNull()?.takeIf { it.isNotBlank() }

/** 背景图整体的不透明度：0.45 → 0.60（原图更清晰，值得多露一点）。左侧渐变原样保留兜可读性。 */
private const val BACKDROP_IMAGE_ALPHA = 0.6f

/** 详情背景日志的 tag：和设备日志里其它 WBEmby 行同一路。 */
private const val TAG_BACKDROP = "WBEmby"

/**
 * 一行背景日志：请求尺寸在发请求前就确定，实际尺寸只有解码完成（painter 的 intrinsic size）才知道，
 * 取不到就写 -1 —— 不拿屏幕尺寸去猜，也不编一个"看起来合理"的数。
 */
private fun backdropLogLine(requestedWidth: Int, requestedHeight: Int, actual: Size, original: Boolean): String {
    val actualWidth = if (actual.width.isFinite() && actual.width > 0f) actual.width.roundToInt() else -1
    val actualHeight = if (actual.height.isFinite() && actual.height > 0f) actual.height.roundToInt() else -1
    return "详情背景：请求=${requestedWidth}x${requestedHeight} 实际=${actualWidth}x${actualHeight} " +
        "来源=${if (original) "原图" else "缩略"}"
}

/**
 * 详情页头部：**模糊海报背景**。
 *
 * 底图来源只有一条链路（候选顺序见 [detailBackdropSources]，先原图、后缩略图，单张 404 自动换下一张），
 * 但画出来是两层：
 *
 *  1. **录制层** —— 原图海报本身，交给 ui/components 的 [rememberScreenBackdrop]。它在图真的上屏之后
 *     录**一帧**、缩到 1/4、跑四遍滑窗盒滤（≈高斯）后才交回来，全程在 Dispatchers.Default 上，
 *     一次性完成。所以整页滚动时这一层只做位图平移，**没有任何每帧模糊**（RenderEffect 那条路在
 *     API 30 的电视盒子上本来就是空操作，见 PanelBackdrop 的说明）。
 *  2. **模糊层**（[detailBackdropLayer]）—— 铺在上面、按 [parallaxPx] 上下平移（≤ 24dp，带同量
 *     overscan 所以不会露底），再压一圈径向暗角 [detailVignette]。
 *
 * 模糊图还没算好的那几帧（以及录制失败时）露出的是第 1 层的原图海报（0.6 不透明度 + 两片压暗层），
 * 也就是这一页改动之前的样子：不会出现"先黑一下再亮出来"。
 *
 * 请求尺寸按**屏幕实际像素**（4K 上是 3840×2160）；录制层用的就是这一张，不额外解码第二份。
 */
@Composable
fun DetailBackdrop(
    item: ItemDto,
    modifier: Modifier = Modifier,
    /** 视差位移（px）：必须返回 ≤24dp 的负值，见 [detailBackdropParallaxPx]。 */
    parallaxPx: () -> Float = { 0f },
) {
    val sources = remember(item.id, item.seriesId, item.imageTags, item.backdropImageTags) {
        detailBackdropSources(item)
    }
    var index by remember(sources) { mutableStateOf(0) }
    val source = sources.getOrNull(index)
    // 屏宽/屏高是 dp，乘密度才是真正的像素：1080p 电视 → 1920×1080，4K 电视 → 3840×2160。
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val requestWidth = remember(configuration.screenWidthDp, density) {
        with(density) { configuration.screenWidthDp.dp.roundToPx() }
    }
    val requestHeight = remember(configuration.screenHeightDp, density) {
        with(density) { configuration.screenHeightDp.dp.roundToPx() }
    }
    // 录制时机：State.Success 只说明"解码好了"，真正画上屏还要一帧，所以这里再让出一帧才翻旗标；
    // rememberScreenBackdrop 自己还会再等两帧才开始录（见 PanelBackdrop.captureBackdrop）。
    var decoded by remember(item.id, index) { mutableStateOf(false) }
    var captured by remember(item.id, index) { mutableStateOf(false) }
    LaunchedEffect(decoded, index) {
        if (!decoded) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        captured = true
    }

    Box(modifier.fillMaxSize()) {
        // 录制层：原图海报。既是模糊底衬的唯一来源，也是模糊还没到位时的兜底底图。
        val backdrop = rememberScreenBackdrop(active = captured) {
            if (source != null) {
                val context = LocalContext.current
                val url = source.url
                val request = remember(url, requestWidth, requestHeight) {
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(requestWidth, requestHeight)
                        .build()
                }
                // 一张图一行日志：成功报实际解码尺寸，失败报 -1 并换下一张候选。
                val logged = remember(url) { mutableStateOf(false) }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = BACKDROP_IMAGE_ALPHA },
                    onState = { state ->
                        when {
                            state is AsyncImagePainter.State.Success && !logged.value -> {
                                logged.value = true
                                decoded = true
                                Log.d(
                                    TAG_BACKDROP,
                                    backdropLogLine(
                                        requestWidth,
                                        requestHeight,
                                        state.painter.intrinsicSize,
                                        source.original,
                                    ),
                                )
                            }

                            // 失败：这次解码没有尺寸，写 -1，然后交给下一张候选（原图 → 缩略图）。
                            state is AsyncImagePainter.State.Error -> {
                                if (!logged.value) {
                                    logged.value = true
                                    Log.d(
                                        TAG_BACKDROP,
                                        backdropLogLine(
                                            requestWidth,
                                            requestHeight,
                                            Size.Unspecified,
                                            source.original,
                                        ),
                                    )
                                }
                                if (index < sources.lastIndex) index += 1
                            }
                        }
                    },
                )
            }
        }
        // 模糊底衬：一次性算好的位图，这里只做平移 + 采样，滚动时不重算、不重组。
        Box(Modifier.fillMaxSize().detailBackdropLayer(backdrop, parallaxPx))
        // 动态环境光（ui/components/Aura.kt）：在模糊海报**之上**叠 2~3 个缓慢漂移的径向光斑，
        // 让背景"活"起来。只改位移与 alpha，不重建位图、不做每帧模糊；颜色从这张模糊图里取，
        // 取不到（图还没算好 / 太暗）就用深蓝 + 中性灰两色。
        val auraColors = rememberAuraColors(backdrop)
        Box(Modifier.fillMaxSize().wbAura(auraColors, enabled = AURA_ENABLED, intensity = Aura.Intensity))
        // 暗角：径向压在模糊层上，中心透气、四角收暗（参数见 detailVignetteRadialStops）。
        Box(Modifier.fillMaxSize().detailVignette())
        // 左侧文字区压暗，右侧留通透：模糊海报继续参与画面，但白字要有底。
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0xC707090C),
                        0.46f to Color(0x7307090C),
                        1f to Color(0x1A07090C),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x9907090C),
                        0.4f to Color(0x1407090C),
                        1f to Color(0x8007090C),
                    ),
                ),
        )
    }
}

/** Logo 高度：需求区间 64~96dp，取中并留出与元数据行的呼吸。 */
private val LogoHeight = 76.dp

/**
 * 标题区：优先显示服务器 Logo（[LogoHeight] 高、靠左、Fit）。
 * 只有 Logo 真正解码成功后才隐藏文字标题，保证片名只出现一次；
 * 无 Logo（服务器 404）或解码失败一律回落到文字标题。
 */
@Composable
fun DetailTitle(
    item: ItemDto,
    modifier: Modifier = Modifier,
    titleWidth: androidx.compose.ui.unit.Dp = 760.dp,
) {
    val logoUrl = remember(item.id, item.seriesId, item.imageTags) { detailLogoUrl(item) }
    var logoShown by remember(logoUrl) { mutableStateOf(false) }
    var logoFailed by remember(logoUrl) { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = LogoHeight)
            .padding(horizontal = WbDimens.ScreenPadH),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (!logoShown) {
            Text(
                item.name,
                style = WbType.Display,
                color = WbColor.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = titleWidth),
            )
        }
        if (logoUrl != null && !logoFailed) {
            val context = LocalContext.current
            val request = remember(logoUrl) {
                ImageRequest.Builder(context).data(logoUrl).size(680, 190).build()
            }
            AsyncImage(
                model = request,
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.height(LogoHeight).widthIn(max = 680.dp),
                onState = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Success -> logoShown = true
                        is AsyncImagePainter.State.Error -> logoFailed = true
                        else -> Unit
                    }
                },
            )
        }
    }
}

/** 元数据行：年份 · 时长 · 分级 · ★评分 · 类型（前 3 个）。说明文字统一走 [WbSoftCaption]。 */
@Composable
fun MetaLine(item: ItemDto, modifier: Modifier = Modifier) {
    val meta = remember(item.id, item.runTimeTicks, item.communityRating, item.genres) { buildMeta(item) }
    Text(
        text = meta,
        style = WbSoftCaption,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun buildMeta(item: ItemDto): androidx.compose.ui.text.AnnotatedString = buildAnnotatedString {
    val head = ArrayList<String>(4)
    item.productionYear?.let { head += it.toString() }
    formatRunTime(item.runTimeTicks).takeIf { it.isNotBlank() }?.let { head += it }
    if (head.isEmpty() && item.type == "Series") {
        item.childCount?.takeIf { it > 0 }?.let { head += it.toString() + " 季" }
    }
    item.officialRating?.takeIf { it.isNotBlank() }?.let { head += it }
    if (head.isNotEmpty()) append(head.joinToString(" · "))
    item.communityRating?.takeIf { it > 0.0 }?.let { rating ->
        if (length > 0) append(" · ")
        withStyle(SpanStyle(color = WbColor.Progress, fontWeight = FontWeight.Medium)) {
            append("★ " + String.format(Locale.US, "%.1f", rating))
        }
    }
    val genres = item.genres.filter { it.isNotBlank() }.take(3)
    if (genres.isNotEmpty()) {
        if (length > 0) append(" · ")
        append(genres.joinToString(" · "))
    }
}

/**
 * 「动作按钮高度」的**唯一**来源。
 *
 * 三列抽屉的列高必须与播放按钮肉眼完全一致（需求 A3），所以高度不能被抄成两个近似值：
 * [DetailButton] 自己用 [DetailButtonPadV] 做纵向内边距，抽屉用 [detailButtonHeight] 读同一条链路
 * （[WbType.Button] 的行高 × 字体缩放 + 上下内边距），两边不可能分叉。
 */
internal const val DETAIL_BUTTON_PAD_V_DP = 13f

/** 按钮纵向内边距；[DetailButton] 与三列抽屉共用。 */
internal val DetailButtonPadV: Dp = DETAIL_BUTTON_PAD_V_DP.dp

/**
 * 动作按钮高度（dp）= 文本行高 × 字体缩放 + 上下内边距。
 *
 * 纯函数（不碰 Composition）：单测直接钉住"两处高度同源"这件事。
 */
internal fun detailButtonHeightDp(lineHeightSp: Float, fontScale: Float = 1f): Float =
    lineHeightSp * fontScale + DETAIL_BUTTON_PAD_V_DP * 2f

/** [DetailButton] 此刻的真实高度：读它内部用的同一组 token，不另写一个近似值。 */
@Composable
internal fun detailButtonHeight(): Dp {
    val density = LocalDensity.current
    return detailButtonHeightDp(WbType.Button.lineHeight.value, density.fontScale).dp
}

/**
 * 主/次操作按钮：16dp 圆角，次级按钮用白 8% / 焦点 14% 叠层（不再用实心 Surface2/Surface3），
 * 焦点态走全站唯一的 [wbFocusableFrame]（FocusFrame.kt 的玻璃框）+ 1.01 缩放。
 * 主按钮（播放 / 继续）= 实心白底 + 近黑字（焦点态白 92%），白底黑字这一层语义原样保留。
 */
@Composable
fun DetailButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    leadingGlyph: Boolean = false,
    glyph: (@Composable (Color) -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    /** 文案颜色覆盖（默认 [WbColor.TextPrimary]）；禁用态不跟随覆盖，一律走低透明度。 */
    textColor: Color? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val softBg = wbSoftSurface(focused)
    val bg = when {
        !enabled -> WbSoftTint
        primary && focused -> WbSoftSelectedFillFocused
        primary -> WbSoftSelectedFill
        else -> softBg
    }
    val fg = when {
        !enabled -> WbColor.TextTertiary
        textColor != null -> textColor
        primary -> WbSoftOnSelected
        else -> WbColor.TextPrimary
    }
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                val value = it.isFocused && enabled
                focused = value
                onFocusChanged(value)
            }
            .then(if (enabled) Modifier.wbClickable(onClick) else Modifier)
            // 统一焦点框：白底主按钮的填充原样保留，外面那一圈换成全站同一个玻璃框
            // （必须画在 clip 之前：外扩的 4dp 不能被自己的圆角裁掉；也必须排在缩放图层之前，
            // 测出来的才是布局矩形 —— 落进缩放层会让框整体偏左上）。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(bg)
            .padding(horizontal = 22.dp, vertical = DetailButtonPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingGlyph) PlayGlyph(fg, Modifier.size(13.dp))
        glyph?.invoke(fg)
        Text(text, style = WbType.Button, color = fg, maxLines = 1)
    }
}

/**
 * 区块标题 → 其中内容的**统一间距**：16dp。
 *
 * 四个区块（剧集 / 季 / 演员 / 你可能还喜欢）全部只从这一个常量取上沿内边距，所以"标题下沿到第一张卡"
 * 在四块里逐像素相同。**它是下限而不是近似值**：横向行自己的垂直内边距还要负责不被裁切（海报卡
 * 焦点缩放 1.10 单侧溢出 ≈13.5dp、季卡外扩焦点环 5dp），16dp 同时满足这两条，所以四块可以共用一个数。
 */
internal val DetailSectionContentGap = 16.dp

/**
 * 分区标题：19sp / 24 行高 SemiBold —— 就是 [WbSoftSectionTitle]（= [WbType.Section] 这一档）。
 *
 * 标题字号**不在这一页再放大一次**：Type 层级里页面标题是 [WbType.Title]（28/34）、区块标题是
 * [WbType.Section]（19/24），详情页只消费这两档，不再自带一套字面量。纵向不留内边距：
 * 与上一个区块的间距由调用点的 Spacer(20dp) 给，与内容的间距由 [DetailSectionContentGap] 给，
 * 标题自己只负责一行字的高度（"一处间距只有一个来源"）。
 */
@Composable
fun DetailSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = WbSoftSectionTitle,
        color = WbColor.TextPrimary,
        modifier = modifier.padding(horizontal = WbDimens.ScreenPadH),
    )
}

/** 简介：默认 3 行，溢出时给可聚焦"展开/收起"。 */
@Composable
fun OverviewBlock(
    overview: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (overview.isBlank()) return
    var overflowing by remember(overview) { mutableStateOf(false) }
    Column(modifier.padding(horizontal = WbDimens.ScreenPadH)) {
        Text(
            text = overview,
            style = WbSoftCaption,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            // 只从 false 变 true（不回退），避免"展开"出现后再次测量造成的 3 行/按钮抖动。
            onTextLayout = { result ->
                if (!expanded && result.hasVisualOverflow) overflowing = true
            },
            modifier = Modifier.widthIn(max = 680.dp),
        )
        if (expanded || overflowing) {
            Spacer(Modifier.height(8.dp))
            FocusableChip(
                text = if (expanded) "收起" else "展开",
                selected = false,
                onClick = onToggle,
            )
        }
    }
}

/**
 * 演员：一行圆角头像卡，无图用首字母占位（底层始终画首字母，图片盖在上面）。
 *
 * 每张头像本身可聚焦（`wbClickable` + 自绘焦点环）：否则整行没有任何焦点目标，
 * 遥控器"下"从集列表 / 相关影片按不进这一行（用户反馈 13）。
 * OK/点击进入人物页；[PersonDto.id] 为空时不响应（没有可导航的目标）。
 *
 * **落焦**：从上方按"下"进入这一行时，焦点一律落到**第一个演员**（[firstCastFocus] 常驻在
 * index 0 上，进入时显式 `requestFocus()`）。不交给焦点系统的"几何最近"——它会按横向位置
 * 挑中间某个头像。行内左右仍然逐项移动：[rowHasFocus] 只在"整行失焦"时复位，行内换头像
 * 时 `hasFocus` 一直为 true，不会把焦点拽回第一个。
 */
@Composable
fun PeopleRow(
    people: List<PersonDto>,
    onOpenPerson: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    rowState: LazyListState = rememberLazyListState(),
    firstFocusRequester: FocusRequester? = null,
) {
    val cast = people.filter { !it.name.isNullOrBlank() }.take(16)
    if (cast.isEmpty()) return
    val scope = rememberCoroutineScope()
    // 第一个演员的常驻焦点锚点（不是一次性锚点：每次从行外进来都用它）。
    val firstCastFocus = firstFocusRequester ?: remember { FocusRequester() }
    var rowHasFocus by remember { mutableStateOf(false) }
    // "本次进入"的序号：入口落焦只在它变化时做一次。
    var entryCount by remember { mutableStateOf(0) }
    Column(
        modifier = modifier.onFocusChanged { focus ->
            when {
                // 从行外进入（上方按下 / 面板关闭后回来）：记一次待落焦。
                focus.hasFocus && !rowHasFocus -> {
                    rowHasFocus = true
                    entryCount++
                }
                // 只有"整行失焦"才复位；行内换头像不会走到这里。
                !focus.hasFocus && rowHasFocus -> rowHasFocus = false
            }
        },
    ) {
        // 入口显式点名 index 0。写在协程里而不是直接写在 onFocusChanged 里：焦点分发过程中
        // 再发一次焦点请求会被丢掉，等这次组合走完再点名才落得下来。
        LaunchedEffect(entryCount, rowHasFocus) {
            if (entryCount == 0 || !rowHasFocus) return@LaunchedEffect
            // 这一行停在上次的位置时 index 0 可能没进组合（懒加载），requester 就没有挂载点：
            // 先把行首拉回来（只为让第一项可见），等这一帧布局落地再点名。
            if (rowState.layoutInfo.visibleItemsInfo.none { it.index == 0 }) {
                runCatching { rowState.scrollToItem(0) }
                withFrameNanos { }
            }
            runCatching { firstCastFocus.requestFocus() }
        }
        DetailSectionHeader("演员")
        LazyRow(
            state = rowState,
            // 上沿 = 区块标题到内容的统一间距（DetailSectionContentGap）；下沿同值，块与块之间才有节奏。
            contentPadding = PaddingValues(
                horizontal = WbDimens.ScreenPadH,
                vertical = DetailSectionContentGap,
            ),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(cast) { index, person ->
                PersonChip(
                    person = person,
                    seed = index,
                    // 只挂在第一个演员上：入口落焦的目标由它决定。
                    focusRequester = if (index == 0) firstCastFocus else null,
                    onClick = {
                        val personId = person.id.orEmpty()
                        if (personId.isNotBlank()) onOpenPerson(personId, person.name.orEmpty())
                    },
                    onFocused = {
                        // 横向逐个头像移动时把它带回视口，焦点环不会跑到屏幕外。
                        val visible = rowState.layoutInfo.visibleItemsInfo.any { it.index == index }
                        if (!visible) scope.launch { rowState.animateScrollToItem(index) }
                    },
                )
            }
        }
    }
}

/** 演员卡：1080p 上宽 84dp、头像 72dp（字号按倍率放大后，头像必须同步放大才不会把首字母挤破）。 */
private val PersonChipWidth = 84.dp
private val PersonAvatarSize = 72.dp

@Composable
private fun PersonChip(
    person: PersonDto,
    seed: Int,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    focusRequester: FocusRequester? = null,
) {
    val name = person.name.orEmpty()
    val tint = remember(seed) { personTint(seed) }
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Column(
        modifier = Modifier
            .width(uiDp(PersonChipWidth))
            // requester 必须排在可聚焦节点（wbClickable）之前，和 PosterCard 同一个顺序。
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .wbClickable(onClick)
            .wbFocusScale(focused),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(uiDp(PersonAvatarSize))
                // 框只包**圆形头像**（pill = true 取半高，贴合圆），名字与角色在框外。
                // 测量点在图片节点上（整列缩放层里面），排在 .clip 之前。
                .wbFocusableFrame(focusKey, scale = WB_SOFT_FOCUS_SCALE, focused = focused, pill = true)
                .clip(CircleShape)
                .background(tint),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).ifBlank { "?" },
                style = WbType.Section,
                color = Color(0xFF0B1020),
            )
            WbAsyncImage(
                url = detailImageUrl(person.id.orEmpty(), "Primary", person.primaryImageTag, 144),
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                targetWidth = 144,
                targetHeight = 144,
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            name,
            style = WbType.BodySmall,
            color = WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val role = person.role.orEmpty()
        if (role.isNotBlank()) {
            Text(
                role,
                style = WbType.Caption,
                color = WbColor.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun personTint(seed: Int): Color {
    val palette = listOf(
        Color(0xFF9DB3FF),
        Color(0xFFF5C36B),
        Color(0xFF8FD6C0),
        Color(0xFFE0A6C8),
        Color(0xFFB6C2D2),
    )
    return palette[seed % palette.size]
}

/** 加载骨架：与最终排版同构，避免加载完成后跳版。 */
@Composable
fun DetailSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(horizontal = WbDimens.ScreenPadH, vertical = 6.dp)) {
        // 骨架条的宽高也按倍率走：加载完成前后是同一套比例，才不会跳版。
        SkeletonLine(uiDp(340.dp), uiDp(30.dp))
        Spacer(Modifier.height(12.dp))
        SkeletonLine(uiDp(260.dp), uiDp(14.dp))
        Spacer(Modifier.height(20.dp))
        SkeletonLine(uiDp(600.dp), uiDp(14.dp))
        Spacer(Modifier.height(10.dp))
        SkeletonLine(uiDp(540.dp), uiDp(14.dp))
        Spacer(Modifier.height(10.dp))
        SkeletonLine(uiDp(320.dp), uiDp(14.dp))
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SkeletonLine(uiDp(150.dp), uiDp(44.dp))
            SkeletonLine(uiDp(132.dp), uiDp(44.dp))
            SkeletonLine(uiDp(126.dp), uiDp(44.dp))
            SkeletonLine(uiDp(110.dp), uiDp(44.dp))
        }
        Spacer(Modifier.height(26.dp))
        SkeletonRow(count = 4, wide = true, cardWidth = uiDp(SkeletonCardWidth))
    }
}

/** 底部一次性提示。 */
@Composable
fun MessageToast(text: String?, modifier: Modifier = Modifier) {
    if (text.isNullOrBlank()) return
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xD912161C))
            .padding(horizontal = 22.dp, vertical = 10.dp),
    ) {
        Text(text, style = WbSoftCaption, color = WbColor.TextPrimary)
    }
}

/** "你可能还喜欢"的卡宽：1080p 上 124dp，4K 上 248dp。 */
private val SimilarCardWidth = 124.dp

/** 详情页骨架卡宽：1080p 上 190dp。 */
private val SkeletonCardWidth = 190.dp

/** 横向区块骨架卡宽：1080p 上 232dp（与剧集卡同宽）。 */
private val WideSkeletonCardWidth = 232.dp

/**
 * 电影底部的"你可能还喜欢"。
 *
 * 横向滚动与首页海报行（[com.whitebear.emby.ui.components.MediaRow]）**同一套组合**：
 *  - 行 state 用 [rememberVisibleOnlyRowState]（只组合可见项，嵌套列表的预组合旋钮同首页）；
 *  - [ProvideSpringRowScroll] 提供 48dp 贴边规范（[com.whitebear.emby.ui.components.rememberRowBringIntoViewSpec]
 *    默认 pad = [WbDimens.ScreenPadH]，与下面的 contentPadding 同值）**并**由它逐帧把焦点卡
 *    追进 48dp（`wbSpringScrollBy` / `driveRowScroll` 那条链路）——焦点卡不再"贴边"停在视口边缘；
 *  - 只包 LazyRow 本身，纵向 LazyColumn 仍用系统默认规范（否则整页不跟焦）。
 *
 * 海报尺寸、行高、标题样式、卡间距与改动前**完全一致**：这里只换了"怎么滚"。
 */
@Composable
fun SimilarRow(
    items: List<ItemDto>,
    onOpenDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberVisibleOnlyRowState(),
    firstFocusRequester: FocusRequester? = null,
) {
    if (items.isEmpty()) return
    val firstSimilarFocus = firstFocusRequester ?: remember { FocusRequester() }
    var rowHasFocus by remember { mutableStateOf(false) }
    var entryCount by remember { mutableStateOf(0) }
    Column(
        modifier.onFocusChanged { focus ->
            when {
                focus.hasFocus && !rowHasFocus -> {
                    rowHasFocus = true
                    entryCount++
                }
                !focus.hasFocus && rowHasFocus -> rowHasFocus = false
            }
        },
    ) {
        LaunchedEffect(entryCount, rowHasFocus) {
            if (entryCount == 0 || !rowHasFocus) return@LaunchedEffect
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == 0 }) {
                runCatching { listState.scrollToItem(0) }
                withFrameNanos { }
            }
            runCatching { firstSimilarFocus.requestFocus() }
        }
        DetailSectionHeader("你可能还喜欢")
        ProvideSpringRowScroll(listState) {
            LazyRow(
                state = listState,
                // 与其它三个区块同一个上沿间距；16dp 也够 1.10 焦点缩放的溢出（≈13.5dp）。
                contentPadding = PaddingValues(
                    horizontal = WbDimens.ScreenPadH,
                    vertical = DetailSectionContentGap,
                ),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(items) { index, item ->
                    PosterCard(
                        item = item,
                        onClick = { onOpenDetail(item.id) },
                        width = uiDp(SimilarCardWidth),
                        focusRequester = if (index == 0) firstSimilarFocus else null,
                        modifier = Modifier.onFocusChanged {
                            if (it.isFocused) Log.d("Detail", "推荐焦点：index=" + index)
                        },
                    )
                }
            }
        }
    }
}

/** 横向区块的占位骨架。 */
@Composable
fun WideSkeletonRow(cardWidth: androidx.compose.ui.unit.Dp = uiDp(WideSkeletonCardWidth), count: Int = 4) {
    Row(
        Modifier.fillMaxWidth().padding(
            horizontal = WbDimens.ScreenPadH,
            vertical = DetailSectionContentGap,
        ),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(count) {
            Column(Modifier.width(cardWidth)) {
                com.whitebear.emby.ui.components.SkeletonBox(
                    Modifier.fillMaxWidth().height(cardWidth * 9f / 16f),
                )
                Spacer(Modifier.height(8.dp))
                SkeletonLine(cardWidth * 0.7f, 12.dp)
            }
        }
    }
}
