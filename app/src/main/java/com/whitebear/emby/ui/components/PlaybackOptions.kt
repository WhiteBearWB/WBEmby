package com.whitebear.emby.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.delay

/** 一个片源选项：[id] 是片源 id（服务器没给就是 null），标题与副行只用于显示。 */
data class PlaybackOptionSource(
    val id: String?,
    val title: String,
    val detail: String,
)

/**
 * 一条可选轨道（音轨 / 字幕）。
 *
 * @param index 服务器给的绝对流号（Emby 的 stream index），跨片源稳定，播放器按它取轨。
 * @param position 该组内的 0 基顺序号，也是 [PlaybackOptionsDialog] 回报给调用方的位置。
 */
data class PlaybackOptionTrack(
    val index: Int?,
    val position: Int,
    val title: String,
    val detail: String,
)

/**
 * 播放选项面板的数据。[PlaybackOptionsDialog] 只吃这份模型，不认识任何仓库 DTO 或详情页状态，
 * 所以播放器 / 其它页面都能直接复用。
 *
 * @param title 片名或剧集行（调用方自己拼好，控件原样显示）。
 * @param audio 当前片源的音轨；空 = 没有可切换音轨（面板会跳过这一组）。
 * @param subtitles 当前片源的字幕轨；「关闭字幕」由控件自己补在第 0 项，调用方不要塞。
 * @param initialSourceId 打开时预选的片源 id（null = 第一项）。
 * @param initialAudio 打开时预选的音轨位置（null / 越界 = 第一项）。
 * @param initialSubtitle 打开时预选的字幕位置（null = 关闭字幕）。
 */
data class PlaybackOptionsModel(
    val title: String,
    val sources: List<PlaybackOptionSource>,
    val audio: List<PlaybackOptionTrack>,
    val subtitles: List<PlaybackOptionTrack>,
    val initialSourceId: String? = null,
    val initialAudio: Int? = null,
    val initialSubtitle: Int? = null,
)

/** 面板内的四个焦点组：片源 / 音轨 / 字幕 / 开始播放。 */
private enum class PlaybackGroup { Source, Audio, Subtitle, Play }

/** 字幕组的第 0 项固定是「关闭字幕」。 */
private const val SUBTITLES_OFF_TITLE = "关闭字幕"
private const val SUBTITLES_OFF_DETAIL = "不显示字幕"

/**
 * 「播放选项」控件：片源 / 音轨 / 字幕三组 + 一个「开始播放」。
 *
 * 视觉：24dp 圆角的面板（深色基面 + 白 10% 提亮 + 1dp 白 12% 内描边，宿主给了模糊图时基面半透明，
 * 透上来的是糊过的画面）；选项是面板内条目 —— 未选中 白 6% / 焦点白 14% + 1dp 白 18% 内描边 +
 * 1.02 缩放，选中项一律白底黑字（焦点态白 92%），不再用蓝色，也不画外扩环。
 * 进场 / 退场与另外三个浮层同一组数字（[WbOverlayMotion]），确认与关闭都要先演完退场再回调。
 * 交互契约：打开时焦点落在第一组（光标停在该组的预选项，没给 initial* 就是第一项 / 关闭字幕）、
 * ← → 换选项、↑ ↓ 换组（没有音轨时跳过音轨组）、OK 在「开始播放」上确认、BACK / Escape 关闭。
 *
 * 控件自己握着选择状态，不读写任何外部状态；确认时把位置回报给调用方，由调用方决定怎么用。
 *
 * @param onConfirm 回报确认结果：sourceId 为 null = 没有片源；audioPosition 为 null = 没有可选音轨；
 * subtitlePosition 为 null = 关闭字幕，否则是 subtitles 内的位置。
 * @param backdrop 宿主录下来的模糊图（[rememberScreenBackdrop]）；null = 改前那块 92% 深色面板。
 */
@Composable
fun PlaybackOptionsDialog(
    model: PlaybackOptionsModel,
    onDismiss: () -> Unit,
    onConfirm: (sourceId: String?, audioPosition: Int?, subtitlePosition: Int?) -> Unit,
    backdrop: ImageBitmap? = null,
) {
    val presence = rememberOverlayPresence()
    val rootFocus = remember { FocusRequester() }
    var group by remember(model) { mutableStateOf(groupsOf(model).first()) }
    var sourceCursor by remember(model) { mutableStateOf(initialSource(model)) }
    var audioCursor by remember(model) { mutableStateOf(initialAudio(model)) }
    // 字幕光标：0 = 关闭字幕，k + 1 = subtitles[k]。
    var subtitleCursor by remember(model) { mutableStateOf(initialSubtitle(model)) }

    // 面板自己处理方向键，选项不各自抢焦点；首次 requestFocus 可能被焦点系统丢掉，所以重试几次。
    LaunchedEffect(Unit) {
        repeat(10) {
            runCatching { rootFocus.requestFocus() }
            delay(30)
        }
    }

    // 关闭类动作统一走 presence：先演完 220ms 的退场，再把控制权交回调用方（见 [OverlayPresence]）。
    BackHandler { presence.dismiss(onDismiss) }

    fun moveGroup(step: Int) {
        val groups = groupsOf(model)
        val index = groups.indexOf(group).coerceAtLeast(0)
        group = groups[((index + step) % groups.size + groups.size) % groups.size]
    }

    fun moveOption(step: Int) {
        val count = optionCount(model, group)
        if (count <= 0) return
        when (group) {
            PlaybackGroup.Source -> sourceCursor = wrap(sourceCursor, step, count)
            PlaybackGroup.Audio -> audioCursor = wrap(audioCursor, step, count)
            PlaybackGroup.Subtitle -> subtitleCursor = wrap(subtitleCursor, step, count)
            PlaybackGroup.Play -> Unit
        }
    }

    fun confirm() {
        presence.dismiss {
            onConfirm(
                model.sources.getOrNull(sourceCursor)?.id,
                model.audio.getOrNull(audioCursor)?.position,
                if (subtitleCursor <= 0) null else model.subtitles.getOrNull(subtitleCursor - 1)?.position,
            )
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                // 退场期间面板已经不可见了（调用方还没来得及摘掉它）：这时一个键都不该再拦。
                if (!presence.visible) return@onPreviewKeyEvent false
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.Back, Key.Escape -> {
                        presence.dismiss(onDismiss)
                        true
                    }

                    Key.DirectionUp -> {
                        moveGroup(-1)
                        true
                    }

                    Key.DirectionDown -> {
                        moveGroup(1)
                        true
                    }

                    Key.DirectionLeft -> {
                        moveOption(-1)
                        true
                    }

                    Key.DirectionRight -> {
                        moveOption(1)
                        true
                    }

                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (group == PlaybackGroup.Play) confirm()
                        true
                    }

                    else -> false
                }
            },
    ) {
        // 遮罩：既压暗底下的页面，也吞掉落到面板外面的点击，避免穿透到下面的按钮。
        // 满屏层只淡入淡出、**不平移**：一平移就会在屏幕边上让出一条 12dp 的缝。
        AnimatedVisibility(
            visible = presence.visible,
            enter = overlayScrimEnter(),
            exit = overlayScrimExit(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }

        // 面板圆角 / 底色 / 内描边：24dp + 深色基面（92%，透出下面一点视频）+ 白 10% 提亮 +
        // 1dp 白 12% 内描边；宿主给了模糊图时基面换成 72% 半透明，透上来的是糊过的画面。
        val panelShape = RoundedCornerShape(WbSoftPanelCorner)
        AnimatedVisibility(
            visible = presence.visible,
            modifier = Modifier.align(Alignment.Center),
            enter = overlayEnter(),
            exit = overlayExit(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.86f)
                    .widthIn(max = 860.dp)
                    .overlayGlassFill(panelShape, backdrop, idleBaseAlpha = 0.92f)
                    .wbSoftHairline(panelShape)
                    .padding(horizontal = WbSoftPanelPad, vertical = 20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("播放选项", style = WbType.Title, color = WbColor.TextPrimary)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = model.title,
                        style = WbSoftCaption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
    
                // 片源
                if (model.sources.isEmpty()) {
                    Text("这部片没有可用的片源", style = WbSoftCaption)
                } else {
                    Text("片源", style = WbSoftSectionTitle, color = WbColor.TextPrimary)
                    Spacer(Modifier.height(6.dp))
                    OptionRow(
                        options = model.sources.map { RowOption(it.title, it.detail) },
                        selectedPosition = sourceCursor,
                        groupFocused = group == PlaybackGroup.Source,
                        onPick = { position ->
                            group = PlaybackGroup.Source
                            sourceCursor = position
                        },
                    )
                }
                Spacer(Modifier.height(WbSoftRowGap - 2.dp))
    
                // 音轨
                Text("音轨", style = WbSoftSectionTitle, color = WbColor.TextPrimary)
                Spacer(Modifier.height(6.dp))
                if (model.audio.isEmpty()) {
                    Text("这个片源没有可切换的音轨", style = WbSoftCaption)
                } else {
                    OptionRow(
                        options = model.audio.map { RowOption(it.title, it.detail) },
                        selectedPosition = audioCursor,
                        groupFocused = group == PlaybackGroup.Audio,
                        onPick = { position ->
                            group = PlaybackGroup.Audio
                            audioCursor = position
                        },
                    )
                }
                Spacer(Modifier.height(WbSoftRowGap - 2.dp))
    
                // 字幕：第 0 项由控件自己补「关闭字幕」。
                Text("字幕", style = WbSoftSectionTitle, color = WbColor.TextPrimary)
                Spacer(Modifier.height(6.dp))
                OptionRow(
                    options = buildList {
                        add(RowOption(SUBTITLES_OFF_TITLE, SUBTITLES_OFF_DETAIL))
                        model.subtitles.forEach { add(RowOption(it.title, it.detail)) }
                    },
                    selectedPosition = subtitleCursor,
                    groupFocused = group == PlaybackGroup.Subtitle,
                    onPick = { position ->
                        group = PlaybackGroup.Subtitle
                        subtitleCursor = position
                    },
                )
    
                Spacer(Modifier.height(WbSoftRowGap))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    PanelAction(
                        text = "开始播放",
                        focused = group == PlaybackGroup.Play,
                        leadingGlyph = true,
                        onClick = {
                            group = PlaybackGroup.Play
                            confirm()
                        },
                    )
                    Text("← → 切换选项 · ↑ ↓ 换组 · 返回 关闭", style = WbSoftCaption)
                }
            }
        }
    }
}

/** 行内一条选项的显示文案。 */
private data class RowOption(val title: String, val detail: String)

/** 可用焦点组的顺序：片源（有才要）→ 音轨（有才要）→ 字幕 → 开始播放。 */
private fun groupsOf(model: PlaybackOptionsModel): List<PlaybackGroup> = buildList {
    if (model.sources.isNotEmpty()) add(PlaybackGroup.Source)
    if (model.audio.isNotEmpty()) add(PlaybackGroup.Audio)
    add(PlaybackGroup.Subtitle)
    add(PlaybackGroup.Play)
}

/** 一组里有几项（字幕组含「关闭字幕」）。 */
private fun optionCount(model: PlaybackOptionsModel, group: PlaybackGroup): Int = when (group) {
    PlaybackGroup.Source -> model.sources.size
    PlaybackGroup.Audio -> model.audio.size
    PlaybackGroup.Subtitle -> model.subtitles.size + 1
    PlaybackGroup.Play -> 0
}

private fun wrap(value: Int, step: Int, count: Int): Int = ((value + step) % count + count) % count

private fun initialSource(model: PlaybackOptionsModel): Int {
    val at = model.sources.indexOfFirst { it.id != null && it.id == model.initialSourceId }
    return if (at >= 0) at else 0
}

private fun initialAudio(model: PlaybackOptionsModel): Int {
    val at = model.initialAudio ?: return 0
    return if (at in model.audio.indices) at else 0
}

private fun initialSubtitle(model: PlaybackOptionsModel): Int {
    val at = model.initialSubtitle ?: return 0
    return if (at in model.subtitles.indices) at + 1 else 0
}

/** 一组横向选项；焦点态跟着"当前组 + 当前选中项"走，不走 Compose 焦点系统。 */
@Composable
private fun OptionRow(
    options: List<RowOption>,
    selectedPosition: Int,
    groupFocused: Boolean,
    onPick: (Int) -> Unit,
) {
    val rowState = rememberLazyListState()
    LaunchedEffect(groupFocused, selectedPosition) {
        if (!groupFocused) return@LaunchedEffect
        val visible = rowState.layoutInfo.visibleItemsInfo.any { it.index == selectedPosition }
        if (!visible) runCatching { rowState.animateScrollToItem(selectedPosition) }
    }
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(options) { index, option ->
            OptionChip(
                option = option,
                selected = index == selectedPosition,
                focused = groupFocused && index == selectedPosition,
                onClick = { onPick(index) },
            )
        }
    }
}

/**
 * 选项卡：选中 = 白底黑字（焦点态白 92%），未选中 = 面板内条目的焦点阶梯
 * （白 6% → 白 14% + 1dp 白 18% 内描边 + 1.02 缩放 / 160ms），**不画外扩环**。
 *
 * 外扩环只留给「白底黑字」的主按钮（[PanelAction]）：面板条目挨着面板内边距，那 3dp 暗缝会被
 * 面板自己的圆角切掉半截。
 */
@Composable
private fun OptionChip(
    option: RowOption,
    selected: Boolean,
    focused: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    val bg = when {
        selected && focused -> WbSoftSelectedFillFocused
        selected -> WbSoftSelectedFill
        focused -> WbPanelItemFillFocused
        else -> WbPanelItemFill
    }
    Column(
        Modifier
            .widthIn(min = 120.dp, max = 280.dp)
            .wbClickable(onClick)
            .wbPanelItemScale(focused)
            .clip(shape)
            .background(bg)
            // 焦点内描边压在填充上、内容下（1dp 白 18%，160ms 淡入淡出）。
            .wbPanelItemHairline(shape, focused)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(
            text = option.title,
            style = WbType.BodySmall,
            color = if (selected) WbSoftOnSelected else WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (option.detail.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = option.detail,
                style = WbSoftCaption,
                color = if (selected) WbSoftOnSelected.copy(alpha = 0.72f) else WbColor.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 面板内的按钮（面板自己拿着方向键，所以焦点态由 focused 驱动）。 */
@Composable
private fun PanelAction(
    text: String,
    focused: Boolean,
    leadingGlyph: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    val bg = if (focused) WbSoftSelectedFillFocused else WbSoftSelectedFill
    Row(
        Modifier
            .wbClickable(onClick)
            .wbFocusScale(focused)
            // 白底黑字按钮 → 外扩环（排在 clip 之前，外扩的 5dp 才不会被自己的圆角切掉）。
            .wbSoftFocusRingOutside(focused, shape)
            .clip(shape)
            .background(bg)
            .padding(horizontal = 24.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingGlyph) PlayGlyph(WbSoftOnSelected, Modifier.size(13.dp))
        Text(text, style = WbType.Button, color = WbSoftOnSelected, maxLines = 1)
    }
}
