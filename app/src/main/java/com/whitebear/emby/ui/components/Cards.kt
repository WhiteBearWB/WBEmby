package com.whitebear.emby.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.progressFraction
import com.whitebear.emby.ui.theme.LocalPosterScale
import com.whitebear.emby.ui.theme.PosterScale
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import kotlin.math.abs

/** 是否画"已看"角标；页面按设置项 provide 下来。 */
val LocalShowWatchedBadge = compositionLocalOf { true }

/**
 * 海报卡在当前行 / 网格里的缩放档位。
 *
 * [NONE] 是默认值：不在任何"行焦点"上下文中（详情页、收藏页、演员页的网格等）时，
 * 只有拿到焦点的那张卡放大到 [WB_POSTER_FOCUS_SCALE]，其余卡保持原尺寸。
 */
enum class PosterScaleState { NONE, NEIGHBOUR, FOCUSED }

/**
 * 行 / 网格层把"焦点下标"翻译成档位的唯一入口。
 *
 * [focusedIndex] 为 null（或负数哨兵）表示焦点不在这一行里 → 全部 [PosterScaleState.NONE]。
 * 只有焦点那张返回 [FOCUSED]，相邻卡一律 [NONE]：**相邻卡不参与缩放**。
 */
fun posterScaleStateOf(index: Int, focusedIndex: Int?): PosterScaleState = when {
    focusedIndex == null || focusedIndex < 0 -> PosterScaleState.NONE
    index == focusedIndex -> PosterScaleState.FOCUSED
    else -> PosterScaleState.NONE
}

/**
 * 卡片宽度 = 档位基准值（1080p 校准）× 当前屏幕倍率。
 *
 * 1080p（960x540dp）上就是 88 / 104 / 120 / 136 / 152dp；4K（1920x1080dp）上翻倍，
 * 于是同一档位在两块屏上占屏宽的百分比相同——用户不必再把"中"手动调到"很大"。
 * 倍率来自 [com.whitebear.emby.ui.theme.UiScale]。
 */
@Composable
@ReadOnlyComposable
fun posterWidth(): Dp = uiDp(LocalPosterScale.current.baseWidth)

/**
 * 卡片间距：基准 8 / 10 / 12 / 14 / 16dp，同样乘屏幕倍率。
 *
 * 卡片宽度翻倍而间距不动的话，4K 上卡片会挤成一排——间距跟着缩放，卡与卡的
 * 疏密关系才和 1080p 一致（每行卡片张数也因此保持不变）。
 */
@Composable
@ReadOnlyComposable
fun posterGap(): Dp = uiDp(
    when (LocalPosterScale.current) {
        PosterScale.XS -> 8.dp
        PosterScale.SMALL -> 10.dp
        PosterScale.MEDIUM -> 12.dp
        PosterScale.LARGE -> 14.dp
        PosterScale.XL -> 16.dp
    },
)

/**
 * 首页行与行之间的留白，跟着"海报尺寸"设置走（用户第 6 条）。
 *
 * 尺寸越小行越紧、越大行越松，视线才跟得上卡片高度。整体已按用户反馈收紧到
 * 12 / 14 / 16 / 18 / 20dp（原 18 / 22 / 28 / 34 / 40dp 太松散）；
 * 这组是 1080p 校准值，实际高度再乘屏幕倍率（4K 上卡片高也翻倍，行距不跟就挤在一起）。
 */
@Composable
@ReadOnlyComposable
fun rowGap(): Dp = uiDp(
    when (LocalPosterScale.current) {
        PosterScale.XS -> 12.dp
        PosterScale.SMALL -> 14.dp
        PosterScale.MEDIUM -> 16.dp
        PosterScale.LARGE -> 18.dp
        PosterScale.XL -> 20.dp
    },
)

/**
 * 2:3 海报卡：海报 + 标题 + 进度条。
 *
 * 真正在跑的是两档：[PosterScaleState.FOCUSED] → [focusScale]（1.05，默认就是
 * [WB_POSTER_FOCUS_SCALE]），其余 → 1.00。[posterScaleStateOf] 已经不给相邻卡发 NEIGHBOUR ——
 * 同时放大两三张卡会让"哪张才是焦点"含糊。`neighbourScale` 只为不动调用点而保留。
 *
 * 卡片自己拿到焦点时一律按 FOCUSED 处理：这样 [scaleState] 用默认值 [PosterScaleState.NONE]
 * 的调用点（详情页 / 收藏页 / 演员页）行为退回"只有焦点卡放大"。
 *
 * 焦点态由三个节点分工，缺一不可：
 *  - 整列（海报 + 标题 + 副信息）走 [wbCardFocusScale]：缩放 1.025、[WbMotion.focusSpring]、可中断；
 *  - 图片 Box 走 [wbCardFocusOverlay]：提亮 8%（白 8% → 16%，盖在**图片之上**，hairline 关掉）。
 *    文字不叠提亮——它自己已经从 TextSecondary 换成 TextPrimary。
 *  - **海报**（只有图，不含下面两行字）走 [wbFocusableFrame]：把这张卡登记为**全屏焦点框**的目标
 *    （外扩 4dp 的玻璃边，见 FocusFrame.kt）。测量节点在图片上，而图片在整列的缩放图层里面，
 *    于是两角点量到的正是海报的视觉矩形 —— 框只包图，不包标题与副信息。
 *    宿主没提供 controller 时它退化成在图片上直接画同一圈框（同样按实测缩放补足）。
 * 另外挂了 [wbPressScale]：按住 OK 时焦点卡再乘 0.972（[WbMotion.pressSpec]，90ms）。
 */
@Composable
fun PosterCard(
    item: ItemDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    showProgress: Boolean = true,
    focusRequester: FocusRequester? = null,
    width: Dp? = posterWidth(),
    onLongClick: (() -> Unit)? = null,
    scaleState: PosterScaleState = PosterScaleState.NONE,
    focusScale: Float = WB_POSTER_FOCUS_SCALE,
    neighbourScale: Float = WB_POSTER_NEIGHBOUR_SCALE,
) {
    val shape = RoundedCornerShape(WbDimens.PosterCorner)
    val showWatched = LocalShowWatchedBadge.current
    var focused by remember(item.id) { mutableStateOf(false) }
    // 焦点框的 key：这张卡的身份，跨重组稳定；卡片被回收时 DisposableEffect 会顺手 clear。
    val focusKey = remember { Any() }
    // 图片地址一次组合只算一次：wbPosterUrl 会走 repository.imageUrlFor（拼串 + 会话查询），
    // 而这张卡每次焦点变化都会重组——改前每次都重算一遍，一屏十几张就是十几次无谓的地址构建。
    val posterUrl = remember(item.id, item.type, item.seriesId, item.imageTags?.primary) {
        wbPosterUrl(item, 320)
    }
    // 档位 → (算不算焦点, 放大到多少)：自己带焦点的那张永远是 FOCUSED，行层传进来的档位只可能再是 NONE。
    val tier = if (focused) PosterScaleState.FOCUSED else scaleState
    val cardFocused = tier != PosterScaleState.NONE
    val cardScale = when (tier) {
        PosterScaleState.FOCUSED -> focusScale
        PosterScaleState.NEIGHBOUR -> neighbourScale
        PosterScaleState.NONE -> 1f
    }
    Column(
        modifier = modifier
            .then(if (width != null) Modifier.width(width) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbCombinedClickable(onClick = onClick, onLongClick = onLongClick)
            // 缩放仍然作用在**整列**上（标题跟着放大是既有观感，别动这里）。
            // 缩放走 C 方案的 focusSpring（可中断）；按下再乘 0.98。
            .wbCardFocusScale(cardFocused, cardScale)
            .wbPressScale(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                // 焦点框只包**海报**：测量节点挂在图片节点上（它在上面那个缩放图层里面，
                // 所以量到的是海报的真实视觉矩形），标题与副信息留在框外。
                // 必须排在 .clip 之前：退化路径那 4dp 外扩才不会被自己的圆角裁掉。
                .wbFocusableFrame(focusKey, WbDimens.PosterCorner, cardScale, cardFocused)
                .clip(shape)
                // 底色恒定白 8%：焦点那一档由下面那层 8% 提亮负责（合计 16%）。
                .background(WbSoftCardFill)
                // 提亮，画在图片之上（clip 之后：跟着卡片圆角裁）；轮廓交给焦点框。
                .wbCardFocusOverlay(cardFocused, shape, hairline = false),
        ) {
            WbAsyncImage(
                url = posterUrl,
                contentDescription = cardTitle(item),
                modifier = Modifier.fillMaxSize(),
                // 解码尺寸夹在 320x480：不给尺寸 Coil 就按原图解码，一屏十几张原图就是几百 MB。
                targetWidth = 320,
                targetHeight = 480,
                placeholderText = cardTitle(item),
            )
            if (showProgress) {
                ProgressTrack(item.progressFraction, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
            }
            if (showWatched && item.userData?.played == true) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color(0xD207090C)),
                    contentAlignment = Alignment.Center,
                ) {
                    CheckGlyph(WbColor.Progress, Modifier.size(13.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            cardTitle(item),
            style = WbType.BodySmall,
            color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = caption ?: subtitleOf(item)
        if (!sub.isNullOrBlank()) {
            Text(
                sub,
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 16:9 横版卡：继续观看 / 剧集用。
 *
 * 布局和海报卡同构——卡片 → 8dp → 名称（[WbType.Body]）→ 副信息（[WbSoftCaption]）；
 * 卡面上不再叠名称与"已看 xx%"，只保留底部细进度条（用户第 5 条）。
 *
 * 焦点态与 [PosterCard] 同一套：整列 [wbCardFocusScale]（1.025 / focusSpring）+ 图片 Box 的
 * [wbCardFocusOverlay]（提亮 8%）+ [wbFocusableFrame]（全屏共享玻璃框，外扩 4dp）。
 */
@Composable
fun BackdropCard(
    item: ItemDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    showProgress: Boolean = true,
    focusRequester: FocusRequester? = null,
    width: Dp? = posterWidth() * 1.62f,
    onLongClick: (() -> Unit)? = null,
    focusScale: Float = WB_LIBRARY_FOCUS_SCALE,
) {
    val shape = RoundedCornerShape(WbDimens.BackdropCorner)
    var focused by remember(item.id) { mutableStateOf(false) }
    val focusKey = remember { Any() }
    // 同 PosterCard：地址只算一次（Backdrop 还要判空再回退主图，构建成本更高）。
    val backdropUrl = remember(
        item.id,
        item.type,
        item.seriesId,
        item.imageTags?.primary,
        item.backdropImageTags,
    ) {
        wbBackdropUrl(item, 640)
    }
    val backdropFallbackUrl = remember(item.id, item.type, item.seriesId, item.imageTags?.primary) {
        wbPosterUrl(item, 640)
    }
    Column(
        modifier = modifier
            .then(if (width != null) Modifier.width(width) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbCombinedClickable(onClick = onClick, onLongClick = onLongClick)
            // 同 [PosterCard]：缩放挂整列，框只包横版封面。
            .wbCardFocusScale(focused, focusScale)
            .wbPressScale(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                // 焦点框只包**横版封面**：测量点挂在图片节点上（在整列缩放层里面），文字在框外。
                .wbFocusableFrame(focusKey, WbDimens.BackdropCorner, focusScale, focused)
                .clip(shape)
                .background(WbSoftCardFill)
                // 提亮画在图片之上；轮廓交给全屏焦点框。
                .wbCardFocusOverlay(focused, shape, hairline = false),
        ) {
            WbAsyncImage(
                url = backdropUrl,
                contentDescription = cardTitle(item),
                modifier = Modifier.fillMaxSize(),
                targetWidth = 640,
                targetHeight = 360,
                placeholderText = cardTitle(item),
                fallbackUrl = backdropFallbackUrl,
            )
            // 卡面只留底部细进度条，不再叠名称 / "已看 xx%"（用户第 5 条）。
            if (showProgress) {
                ProgressTrack(item.progressFraction, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            cardTitle(item),
            style = WbType.Body,
            color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 剧集给"第 N 集"，电影/其它给年份；两者都没有就不占这一行。
        val sub = caption ?: backdropSubtitleOf(item)
        if (!sub.isNullOrBlank()) {
            Text(
                sub,
                style = WbSoftCaption,
                color = WbColor.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 底部进度条。 */
@Composable
fun ProgressTrack(fraction: Float, modifier: Modifier = Modifier) {
    if (fraction <= 0f) return
    Box(modifier.height(4.dp).background(Color(0x99000000))) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(Color.White),
        )
    }
}

/** 卡片主标题：剧集条目优先显示剧名，否则"第 N 集"离开上下文完全看不懂。 */
fun cardTitle(item: ItemDto): String =
    if (item.type == "Episode") {
        item.seriesName?.takeIf { it.isNotBlank() } ?: item.name
    } else {
        item.name
    }

/** 剧集编号，例如 S1E2；缺季/集号时退回"第 N 集"。 */
fun episodeCode(item: ItemDto): String? {
    if (item.type != "Episode") return null
    val season = item.parentIndexNumber
    val index = item.indexNumber
    return when {
        season != null && index != null -> "S" + season + "E" + index
        index != null -> "第 " + index + " 集"
        else -> null
    }
}

/** 名字里的显式集号：S01E03 / 第 3 集。 */
private val EpisodeCodeInName = Regex("""[Ss]\d+[\s._-]*[Ee](\d+)""")
private val EpisodeCnInName = Regex("""第\s*(\d+)\s*[集话話]""")

/** 兜底：名字结尾的独立数字（"03" / "第3话" 之外的 "3 - 标题" 也算）。 */
private val TrailingNumberInName = Regex("""(?:^|[\s._-])(\d{1,4})\s*$""")

/** 集号：优先 [ItemDto.indexNumber]；没有就从名字里抽；再没有返回 null。 */
fun episodeNumber(item: ItemDto): Int? {
    item.indexNumber?.let { return it }
    val name = item.name.trim()
    if (name.isEmpty()) return null
    EpisodeCodeInName.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    EpisodeCnInName.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    return TrailingNumberInName.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

/** "第 N 集"；取不到集号时返回 null（调用方再退回剧名）。 */
fun episodeNumberLabel(item: ItemDto): String? =
    if (item.type == "Episode") episodeNumber(item)?.let { "第 " + it + " 集" } else null

/**
 * 横版卡（继续观看）的副信息：剧集给"第 N 集"（没有集号就退回剧名），
 * 电影/其它给年份（[ItemDto.productionYear]），都没有则不显示该行。
 */
fun backdropSubtitleOf(item: ItemDto): String? = when (item.type) {
    "Episode" -> episodeNumberLabel(item) ?: item.seriesName?.takeIf { it.isNotBlank() }
    else -> item.productionYear?.let { it.toString() }
}

/**
 * 卡片副标题。注意：Emby 列表接口的字段投影常常不含 RunTimeTicks / Overview，
 * 所以这里只拼类型 / 编号 / 年份 / 评分，绝不显示时长或简介（简介只在详情页取）。
 */
fun subtitleOf(item: ItemDto): String? {
    val parts = ArrayList<String>(3)
    when (item.type) {
        "Series" -> parts += "剧集"
        "BoxSet" -> parts += "合集"
        "Episode" -> {
            episodeCode(item)?.let { parts += it }
            item.name.takeIf { it.isNotBlank() && it != cardTitle(item) }?.let { parts += it }
        }
        "MusicVideo" -> parts += "音乐视频"
    }
    item.productionYear?.let { parts += it.toString() }
    item.communityRating?.takeIf { it > 0.0 }?.let { parts += String.format("%.1f", it) }
    if (parts.isEmpty()) {
        item.childCount?.takeIf { it > 0 }?.let { parts += "$it 项" }
    }
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
}

/** 列表里能展示的条目（过滤掉服务器返回的文件夹/占位对象）。 */
fun isPresentable(item: ItemDto): Boolean = when (item.type) {
    "Movie", "Episode", "Series", "Video", "MusicVideo", "BoxSet" -> true
    else -> false
}

/**
 * 横版图：只有条目真的带 backdrop 时才要 Backdrop —— 真实 4.8 服务器上很多 Movie 的
 * BackdropImageTags 是空数组，直接请求 /Images/Backdrop 会 404 变成纯色块。
 * 没有 backdrop 就退回主图（海报裁切成 16:9），保证任何位置都不出现空白。
 */
fun wbBackdropUrl(item: ItemDto, maxWidth: Int): String? {
    val backdropTag = item.backdropImageTags.firstOrNull()
    if (!backdropTag.isNullOrBlank()) {
        val backdrop = wbImageUrl(item, "Backdrop", maxWidth, backdropTag)
        if (!backdrop.isNullOrBlank()) return backdrop
    }
    return wbImageUrl(item, "Primary", maxWidth, item.imageTags?.primary)
}

/** 主图；没有 tag 时也问一次服务器（imageUrlFor 会回退到所属剧集的图）。 */
fun wbPosterUrl(item: ItemDto, maxWidth: Int): String? =
    wbImageUrl(item, "Primary", maxWidth, item.imageTags?.primary)