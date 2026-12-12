package com.whitebear.emby.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.formatDuration
import com.whitebear.emby.core.model.formatRunTime
import com.whitebear.emby.core.model.progressFraction
import com.whitebear.emby.core.model.ticksToMillis
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.ProgressTrack
import com.whitebear.emby.ui.components.WbAsyncImage
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.WB_SOFT_RING_ALPHA
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftRingWidth
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import kotlinx.coroutines.launch

/** 集卡片宽度：1080p 校准 232dp；屏幕上的实际宽度见调用点的 uiDp(...)（4K 上 464dp）。 */
private val EpisodeCardWidth = 232.dp

/** 把某一集滚进视口时保留的余量：盖住焦点框外扩 4dp + 一点呼吸。 */
private val EpisodeRowRevealPad = 12.dp

/**
 * 剧集区：**只有集卡片行**（季海报行是它下面的 [SeasonSection]，见那里的说明）。
 *
 * 集卡片**按 OK 不直接开播**：按键交给 [onEpisodePress]，由页面侧的 [episodePressOnOk]
 * 决定"只是选中（再按一次才播）"还是"真的开播"。焦点落到哪一集只影响焦点本身
 * （[onEpisodeFocus]，用于把该集横向滚进视口）—— 选中态与抽屉归属都不跟着焦点走。
 *
 * @param pendingEpisodeId 选中（＝待播）的那一集的 itemId（那一集画选中描边 + 待播角标）；没有就是 null。
 * @param onEpisodeFocus 焦点落到某一集（页面对选中态**不做任何修改**，见 [episodePendingOnFocus]）。
 * @param onEpisodePress 在某一集上按 OK / 点击：**是否开播由页面侧决定**，这里不直接播。
 */
@Composable
fun SeriesSection(
    state: DetailState,
    pendingEpisodeId: String?,
    onEpisodeFocus: (ItemDto) -> Unit,
    onEpisodePress: (ItemDto) -> Unit,
    firstFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val episodeListState = rememberLazyListState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    // 切季时把集列表回到第一集，避免沿用上一季的滚动位置。
    LaunchedEffect(state.seasonId) {
        runCatching { episodeListState.scrollToItem(0) }
    }
    Column(modifier) {
        DetailSectionHeader("剧集")
        when {
            state.episodesLoading -> WideSkeletonRow(uiDp(EpisodeCardWidth), 4)
            state.episodesError != null -> Row(
                Modifier.fillMaxWidth().padding(horizontal = WbDimens.ScreenPadH, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(state.episodesError ?: "剧集加载失败", style = WbSoftCaption)
                FocusableButton(
                    text = "重试",
                    onClick = { scope.launch { state.retryEpisodes() } },
                    primary = false,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                )
            }

            state.episodes.isEmpty() -> Text(
                "这一季还没有可播放的剧集",
                style = WbSoftCaption,
                modifier = Modifier.padding(horizontal = WbDimens.ScreenPadH, vertical = 6.dp),
            )

            else -> {
                LazyRow(
                    state = episodeListState,
                    // 上沿 = 标题到内容的统一间距（DetailSectionContentGap）：集卡只走 1.01 缩放 +
                    // 贴边描边，16dp 远超它需要的溢出量，所以这一块和另外三块用同一个数。
                    contentPadding = PaddingValues(
                        horizontal = WbDimens.ScreenPadH,
                        vertical = DetailSectionContentGap,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(state.episodes) { index, episode ->
                        EpisodeCard(
                            episode = episode,
                            pending = episode.id == pendingEpisodeId,
                            focusRequester = if (index == 0) firstFocusRequester else null,
                            // 按 OK / 点击只把"想播这一集"表达给页面：第一次是选中，第二次才是开播。
                            onClick = { onEpisodePress(episode) },
                            onFocusChanged = { focused ->
                                // 焦点进入集列表时把该集滚到可见位置（横向逐集移动也跟手）。
                                if (focused) {
                                    // 焦点只是焦点：选中态与抽屉都不动（onEpisodeFocus 原样保留选中）。
                                    onEpisodeFocus(episode)
                                    // 最小位移：已经露全就不滚，被裁才滚差的那一点。
                                    // 绝不用 animateScrollToItem(index) —— 那会把目标钉在视口最左，
                                    // 相邻一格就会变成"翻了一页"（真机反馈 4→5 大跳）。
                                    val info = episodeListState.layoutInfo
                                    val delta = rowRevealDelta(
                                        index = index,
                                        visible = info.visibleItemsInfo.map { RowItem(it.index, it.offset, it.size) },
                                        viewportStart = info.viewportStartOffset,
                                        viewportEnd = info.viewportEndOffset,
                                        padPx = with(density) { EpisodeRowRevealPad.roundToPx() },
                                    )
                                    if (delta != null && delta != 0) {
                                        scope.launch { try { episodeListState.animateScrollBy(delta.toFloat()) } catch (_: Throwable) { } }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 季卡片宽度：2:3 版面下 104dp ≈ 156dp 高，一行能放下 4~6 季（4K 上按同一倍率变成 208dp）。 */
private val SeasonCardWidth = 104.dp

/**
 * 季海报行：横向季海报卡，点/OK 切季（集列表沿用 [DetailState] 的按季缓存）。
 *
 * 位置在**剧集列表之后**（用户要求：集选项上移、季选项下移）。没有季时整块不画，
 * 焦点链上就不会出现一个空的"季"标题。
 */
@Composable
fun SeasonSection(
    state: DetailState,
    firstFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    if (state.seasons.isEmpty()) return
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val series = state.item
    Column(modifier) {
        DetailSectionHeader("季")
        LazyRow(
            state = rowState,
            // 上沿 = 标题到内容的统一间距（DetailSectionContentGap，与另外三个区块同值）。
            // 它同时兜住季卡画在布局边界**外侧**的焦点环（外扩 4dp + 2dp 环 = 最远 5dp）与 1.01 缩放
            // 的溢出 —— 16dp 比这条下限宽得多，所以"统一间距"与"不被视口切掉"在这里不冲突。
            contentPadding = PaddingValues(
                horizontal = WbDimens.ScreenPadH,
                vertical = DetailSectionContentGap,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(state.seasons) { index, season ->
                val selected = season.id == state.seasonId
                SeasonPosterCard(
                    season = season,
                    series = series,
                    selected = selected,
                    onClick = {
                        if (!selected) scope.launch { state.selectSeason(season.id) }
                    },
                    focusRequester = if (index == 0) firstFocusRequester else null,
                    onFocused = {
                        // 横向逐季移动时把当前季带回视口，焦点环不会跑到屏幕外。
                        // 焦点落在这里**不改选中态**，也不动抽屉归属（见 drawerOwnerItemId）。
                        val visible = rowState.layoutInfo.visibleItemsInfo.any { it.index == index }
                        if (!visible) scope.launch { rowState.animateScrollToItem(index) }
                    },
                )
            }
        }
    }
}

/** 选中季的描边：内侧 2dp 白 90%（用户要白色，不要 Accent 蓝）。 */
private val SeasonSelectedRingWidth = 2.dp
private val SeasonSelectedRingColor = Color.White.copy(alpha = 0.90f)

// 焦点不再由这一页自己画环：季卡 / 集卡都走全站的 wbFocusableFrame（外扩 4dp 的玻璃边），
// 与选中态的"内侧 2dp 白 90%"是两条不同的线（一外一内），叠加时不会糊成一条白带。

/**
 * 单张季海报卡：2:3 海报 + 季名。
 * 选中态 = 内侧 2dp 白 90% 描边 + 白色季名；焦点态 = 1.01 缩放 + 外侧 4dp 处的 2dp 白 65% 环。
 * 两条线一内一外，选中和焦点同时成立时不会糊成一条。
 * 没有海报时不做空图占位，直接画季名文字。
 */
@Composable
private fun SeasonPosterCard(
    season: ItemDto,
    series: ItemDto?,
    selected: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(WbDimens.PosterCorner)
    var focused by remember(season.id) { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val label = seasonLabel(season)
    val url = remember(season.id, season.imageTags?.primary, series?.id, series?.imageTags?.primary) {
        seasonPosterUrl(season, series)
    }
    Column(
        modifier = Modifier
            .width(uiDp(SeasonCardWidth))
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
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                // 焦点轮廓：全屏共享玻璃框，只包**季海报**（季名在框外）。
                // 测量点挂在图片节点上（在整列缩放层里面），且排在 .clip 之前 —— 外扩 4dp 才不被圆角裁掉。
                .wbFocusableFrame(focusKey, WbDimens.PosterCorner, WB_SOFT_FOCUS_SCALE, focused)
                .clip(shape)
                .background(WbSoftFill)
                .then(
                    if (selected) {
                        Modifier.border(SeasonSelectedRingWidth, SeasonSelectedRingColor, shape)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (url != null) {
                WbAsyncImage(
                    url = url,
                    contentDescription = label,
                    modifier = Modifier.fillMaxSize(),
                    targetWidth = 240,
                    targetHeight = 360,
                    placeholderText = label,
                )
            } else {
                Text(
                    label,
                    style = WbType.BodySmall,
                    color = WbColor.TextTertiary,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            label,
            style = WbType.BodySmall,
            color = when {
                selected -> WbColor.TextPrimary
                focused -> WbColor.TextPrimary
                else -> WbColor.TextSecondary
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun seasonLabel(season: ItemDto): String =
    season.name.ifBlank { "第 " + (season.indexNumber ?: 1) + " 季" }

/**
 * 季海报地址：季自己带 Primary tag 时用它；真实服务器上有的季没有自己的图，
 * 这时回退到剧集主图；两者都拿不到返回 null，由调用方渲染文字占位。
 */
private fun seasonPosterUrl(season: ItemDto, series: ItemDto?): String? {
    if (!season.imageTags?.primary.isNullOrBlank()) {
        val own = runCatching {
            ServiceLocator.repository.imageUrlFor(season, "Primary", 240, null)
        }.getOrNull()
        if (!own.isNullOrBlank()) return own
    }
    val seriesUrl = series?.let {
        runCatching { ServiceLocator.repository.imageUrlFor(it, "Primary", 240, null) }.getOrNull()
    }
    if (!seriesUrl.isNullOrBlank()) return seriesUrl
    return runCatching {
        ServiceLocator.repository.imageUrlFor(season, "Primary", 240, null)
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * 待播集的选中描边：与季卡的选中态**同一条线**（内侧 2dp 白 90%）。
 * 全站"选中"只有一种手感，这里不另起一套颜色。
 */
private val EpisodePendingRingWidth = SeasonSelectedRingWidth
private val EpisodePendingRingColor = SeasonSelectedRingColor

/**
 * 单集卡片：缩略图 + S1E2 + 集名 + 时长 + 已看角标 + 进度条。
 *
 * [pending] = 这一集是待播集：加一圈内侧白描边 + 左上角「待播」角标，集名转为主文本色。
 * 焦点框仍由 [wbFocusableFrame] 画在最外层，所以"已选中"和"焦点在它上面"是两条不同的线。
 */
@Composable
private fun EpisodeCard(
    episode: ItemDto,
    onClick: () -> Unit,
    onFocusChanged: (Boolean) -> Unit = {},
    pending: Boolean = false,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(WbDimens.PosterCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val progress = episode.progressFraction
    val played = episode.userData?.played == true
    Column(
        modifier = Modifier
            .width(uiDp(EpisodeCardWidth))
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .wbClickable(onClick)
            .wbFocusScale(focused),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                // 与季卡同一条规则：框只包剧照，S1E2 / 集名 / 时长都在框外。
                .wbFocusableFrame(focusKey, WbDimens.PosterCorner, WB_SOFT_FOCUS_SCALE, focused)
                .clip(shape)
                .background(WbSoftFill)
                .then(
                    if (pending) {
                        Modifier.border(EpisodePendingRingWidth, EpisodePendingRingColor, shape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            WbAsyncImage(
                url = epThumbUrl(episode),
                contentDescription = episode.name,
                modifier = Modifier.fillMaxSize(),
                targetWidth = 464,
                targetHeight = 261,
                placeholderText = episode.name,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.5f to Color.Transparent,
                            1f to Color(0xB3000000),
                        ),
                    ),
            )
            // 待播角标：白底深字，与「已看」的深底白字分得开 —— 一个是"我挑的"，一个是"看过了"。
            if (pending) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(EPISODE_PENDING_BADGE, style = WbType.Caption, color = Color(0xFF07090C))
                }
            }
            if (played) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC07090C))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text("已看", style = WbType.Caption, color = Color.White)
                }
            }
            if (progress > 0f && !played) {
                ProgressTrack(progress, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            "S" + (episode.parentIndexNumber ?: 1) + "E" + (episode.indexNumber ?: 1) + " · " + episode.name,
            style = WbType.BodySmall,
            color = if (focused || pending) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val runtime = formatRunTime(episode.runTimeTicks)
        val resume = episode.userData?.playbackPositionTicks ?: 0L
        val sub = when {
            progress > 0f && !played -> "看到 " + formatDuration(resume.ticksToMillis())
            runtime.isNotBlank() -> runtime
            else -> ""
        }
        if (sub.isNotBlank()) {
            Text(sub, style = WbSoftCaption, maxLines = 1)
        }
    }
}

/**
 * 剧集缩略图：优先走 [com.whitebear.emby.core.data.EmbyRepository.imageUrlFor]——
 * 真实服务器上 Episode 通常没有自己的图，这个入口会回退到所属剧集的图；
 * 退而求其次再问一次 Primary / Backdrop 的具体 tag。
 */
private fun epThumbUrl(episode: ItemDto): String? {
    val resolved = runCatching {
        ServiceLocator.repository.imageUrlFor(episode, "Primary", 480, null)
    }.getOrNull()
    if (!resolved.isNullOrBlank()) return resolved
    val primary = detailImageUrl(episode.id, "Primary", episode.imageTags?.primary, 480)
    if (!primary.isNullOrBlank()) return primary
    return detailImageUrl(episode.id, "Backdrop", episode.backdropImageTags.firstOrNull(), 480)
}
