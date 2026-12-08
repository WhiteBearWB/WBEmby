package com.whitebear.emby.ui.screens.player

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.whitebear.emby.core.model.formatDuration
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.PauseGlyph
import com.whitebear.emby.ui.components.PlayGlyph
import com.whitebear.emby.ui.components.rememberClockText
import com.whitebear.emby.ui.components.SkipNextGlyph
import com.whitebear.emby.ui.components.SkipPreviousGlyph
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftIconButtonSize
import com.whitebear.emby.ui.components.WbSoftIconGap
import com.whitebear.emby.ui.components.WbSoftIconSize
import com.whitebear.emby.ui.components.WbSoftOnSelected
import com.whitebear.emby.ui.components.WbSoftSelectedFill
import com.whitebear.emby.ui.components.wbSoftFocusRingOutside
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbPanelSlideSpec
import com.whitebear.emby.ui.components.wbPanelSpec
import com.whitebear.emby.ui.components.wbSoftFocus
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.rememberUiAppearance
import com.whitebear.emby.ui.theme.uiDp
import java.util.Locale
import kotlin.math.roundToInt

internal const val SEEK_STEP_MS = 10_000L

/** The Notice banner lifts by this much while it springs in. */
private const val NOTICE_SHIFT_DP = 12

/**
 * Progress bar geometry: one flat, borderless rail, **4dp** tall ([PROGRESS_BAR_HEIGHT_DP]).
 *
 * 这一轮把它从 6dp 收到 4dp，并且明确**没有拇指**：轨道、已缓冲段、播放段是三条同几何的纯色条，
 * 圆角恒等于半高，所以头是圆头而不是直角。数值全部来自 PlaybackChrome 的常量（单测钉着）。
 */
@Composable
private fun progressBarShape(): RoundedCornerShape =
    RoundedCornerShape(uiDp(PROGRESS_BAR_HEIGHT_DP.dp) / 2)

/**
 * 顶栏两颗状态胶囊（时间 / 网速）的**唯一**几何来源。
 *
 * 用户的原话是"一个又长又细、一个又短又粗"：之前时间走 `widthIn(min) + 上下内边距`（矮而窄），
 * 网速走"写死 108dp 宽、没有内边距"（高而宽）。两边各写一套，就一定会长得不一样。
 *
 * 现在两颗胶囊都只用 [PlayerStatusPill]，下面这组常量是它唯一的形状定义：
 *  - 高度写死 28dp（**不是**由文字行高撑出来的）：两边行高来源不同也不会再一个高一个矮；
 *  - 圆角 [RoundedCornerShape]50%（胶囊），两处同一次调用；
 *  - 水平内边距 14dp、最小宽度 72dp：宽度**按内容自适应**，只有下限是共同的，所以既不会
 *    "贴边"也不会被另一颗比成细长条；
 *  - 字号/字重沿用 [WbSoftCaption]（13sp / Normal），只加等宽数字 [STATUS_PILL_FONT_FEATURES]。
 */
private val StatusPillHeight = 28.dp
private val StatusPillMinWidth = 72.dp
private val StatusPillPadH = 14.dp

/** 状态胶囊的底色：和网速徽标同一个 6% 白。 */
private const val STATUS_PILL_ALPHA = 0.06f

/**
 * 等宽数字（tabular numerals）。
 *
 * 秒数从 `21:07` 跳到 `21:08`、速率从 `1.2` 跳到 `1.3` 时，字宽不变 —— 否则每跳一格，胶囊
 * 就跟着一伸一缩。Compose 的写法是 TextStyle 上的 `fontFeatureSettings` 字符串，
 * 没有单独的 `FontFeatureSetting` 类型。
 */
private const val STATUS_PILL_FONT_FEATURES = "tnum"

/** 两颗胶囊共用的文字样式：13sp / Normal + 等宽数字。 */
private val StatusPillText: TextStyle = WbSoftCaption.copy(fontFeatureSettings = STATUS_PILL_FONT_FEATURES)

/** 缓冲提示里的转圈直径：1080p 上 14dp（旁边 13sp 的文字同倍率放大）。 */
private val BufferingSpinnerSize = 14.dp

/** 居中选项面板宽度：1080p 上 640dp（底部按钮区 / 错误提示共用）。 */
private val ChoicePanelWidth = 640.dp

/** 左下角播放/暂停指示的边长；它只是状态图案，不是控件。 */
private val PlayStateGlyphSize = 16.dp

/** Centre loading ring: 44dp, 2dp stroke, white (red and still once the load has failed). */
private val LoadingRingSize = 44.dp
private const val LOADING_RING_STROKE_RATIO = 2f / 44f

/** Backdrop blur radius on the loading screen (API 31+ only, see [PlayerLoadingBackdrop]). */
private val LoadingBackdropBlur = 24.dp

/**
 * `Modifier.blur` 是 RenderEffect 的包装，只有 API 31+ 才真的存在。低版本上它本身是空操作，但把它
 * 挂上去仍然会让这一层走一次带 renderEffect 的离屏图层路径 —— 起播那几百毫秒里，全屏离屏渲染正是
 * 我们最付不起的一次开销。所以直接按版本决定挂不挂：低于 31 就是一张干净的原图 + 55% 暗层。
 */
private fun Modifier.loadingBackdropBlur(): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) blur(LoadingBackdropBlur) else this

/** Loading-screen dimming over the blurred backdrop. */
private const val LOADING_SCRIM_ALPHA = 0.55f

/** Top-bar control fill: white 8% idle, 10% focused (the ring itself is 2dp white 65%). */
private val TopBarChipFill = Color.White.copy(alpha = 0.08f)
private val TopBarChipFillFocused = Color.White.copy(alpha = 0.10f)

/** Disabled top-bar control opacity (no previous / next episode). */
private const val TopBarChipDisabledAlpha = 0.3f

internal fun clock(ms: Long): String = if (ms <= 0L) "0:00" else formatDuration(ms)

internal fun clockOrDash(ms: Long): String = if (ms <= 0L) "--:--" else formatDuration(ms)

/** 「连接中…」：还没有第 2 个采样点，速度未知；这**不是**上一轮那个占位文案"加载中…"。 */
internal const val LOAD_SPEED_CONNECTING = "连接中…"

/** 没有可显示的速率时的文案（引擎报不出计数器 / 字节已经不再增长 / 连码率都不知道）。 */
internal const val LOAD_SPEED_NONE = "—"

/**
 * 推算速率的标记前缀。
 *
 * 所有字节源都读不到时，屏幕上给的是"已解码时长 × 码率"推算出来的速率（见 [BitrateProgressCounter]）。
 * 这个数字必须和实测的一眼可分，否则兜底就变成了撒谎：`≈2.4 MB/s` vs `2.4 MB/s`。
 */
internal const val LOAD_SPEED_ESTIMATED_PREFIX = "≈"

/**
 * Loading speed as the HUD prints it: "2.4 MB/s"（实测）或 "≈2.4 MB/s"（推算）。
 * A null (or non-positive) rate means there is no rate to show - that is [LOAD_SPEED_NONE], never "0 B/s".
 */
internal fun formatLoadSpeed(bytesPerSec: Double?, estimated: Boolean = false): String {
    if (bytesPerSec == null || !bytesPerSec.isFinite() || bytesPerSec <= 0.0) return LOAD_SPEED_NONE
    val prefix = if (estimated) LOAD_SPEED_ESTIMATED_PREFIX else ""
    val megaBytes = bytesPerSec / (1024.0 * 1024.0)
    if (megaBytes >= 1.0) return prefix + String.format(Locale.US, "%.1f MB/s", megaBytes)
    return prefix + String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
}

/**
 * 加载圈下面那行字的三态：
 *  - 有速率 -> "2.4 MB/s"（实测）或 "≈2.4 MB/s"（[estimated]：所有字节源读不到，按码率推算）；
 *  - 还在等第一个字节增长 -> "连接中…"（[LoadSpeedPhase.CONNECTING]，只在最初 1.5 秒内出现）；
 *  - 连码率都不知道，或者播放器没在拉数据 -> "—"。
 *
 * 没有"加载中…"这一态：那是上一轮的占位文案，用户明确要求换成真实速度。
 */
internal fun formatLoadingSpeed(
    bytesPerSec: Double?,
    phase: LoadSpeedPhase,
    estimated: Boolean = false,
    bufferText: String? = null,
): String {
    val speed = when {
        bytesPerSec != null && bytesPerSec.isFinite() && bytesPerSec > 0.0 ->
            formatLoadSpeed(bytesPerSec, estimated)
        phase == LoadSpeedPhase.CONNECTING -> LOAD_SPEED_CONNECTING
        else -> LOAD_SPEED_NONE
    }
    // 缓冲不足时补半句"缓冲 1.2 s / 3 s"（[StartupBufferTarget]）：只有它能让用户看懂
    // "速度不低、但还没到这一档码率该有的量"—— 4K 起播卡住时正是这种读法。
    return if (bufferText.isNullOrBlank()) speed else speed + " · " + bufferText
}

/**
 * 顶栏常驻速度。和 [formatLoadSpeed] 只差一处：拿不到速率时这里是 — 而不是"加载中…"，因为这个位置
 * 必须每秒都在——藏起来或者换长度都会让右边那三个按键左右跳。
 */
internal fun formatLoadSpeedOrDash(bytesPerSec: Double?, estimated: Boolean = false): String =
    formatLoadSpeed(bytesPerSec, estimated)

/**
 * Full-screen focusable layer used by every modal panel; the panel owns the D-pad while it is open.
 *
 * [onKey] sees KeyDown, [onKeyUp] sees KeyUp. A panel that wants "release commits" answers the KeyUp
 * itself (see TracksSheet); a panel that does not simply leaves [onKeyUp] at its default.
 */
@Composable
internal fun FocusableOverlay(
    onKey: (KeyEvent) -> Boolean,
    onKeyUp: (KeyEvent) -> Boolean = { false },
    content: @Composable BoxScope.() -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xD9000000))
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) onKey(event) else onKeyUp(event)
            },
    ) {
        content()
    }
}

/**
 * Top bar: the back control, the title, then the load-speed badge and the prev / next cluster on the
 * right.
 *
 * Show/hide is an AnimatedVisibility owned by the screen (spring slide + fade), so this composable
 * only paints. Every button is a 44dp circle with the shared soft-focus treatment ([wbSoftFocus]);
 * [onFocusChanged] tells the screen that the D-pad is inside the cluster, which is what stops the
 * player's own left/right seek from swallowing the focus moves.
 *
 * The status badges (current time, load speed) sit at the *left* edge of that right-hand cluster (i.e.
 * left of 上一集) and are not controls at all: no focus modifier, no click, and `clearAndSetSemantics`
 * so traversal never sees them. Both are governed by the 设置 → 界面 switches and are **off by default**,
 * in which case neither node exists and the bar is exactly what it was before those switches.
 */
@Composable
internal fun PlayerTopBar(
    title: String,
    canPrevious: Boolean,
    canNext: Boolean,
    loadSpeedBytesPerSec: Double?,
    /** 上面那个速率是推算的（码率估算），徽标要带 ≈；见 [formatLoadSpeed]。 */
    loadSpeedEstimated: Boolean,
    onBack: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    /** 返回键的 FocusRequester：播放页按"上"从这里进顶栏簇。 */
    firstControlFocus: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appearance = rememberUiAppearance()
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color(0x00000000))))
            .padding(horizontal = WbDimens.ScreenPadH, vertical = uiDp(20.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WbSoftIconGap),
    ) {
        PlayerIconButton(
            label = "返回",
            glyph = { tint, glyphModifier -> BackGlyph(tint, glyphModifier) },
            onClick = onBack,
            focusRequester = firstControlFocus,
            onFocusChanged = onFocusChanged,
        )
        Text(
            text = title,
            style = WbType.Title,
            color = WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 10.dp),
        )
        // 设置 → 界面 里的两个状态开关（默认都关）：
        //  - 显示时间：ticker 仍由 ui/components 的 rememberClockText 提供（每秒对齐整秒），
        //    但**画**由这里的 [PlayerStatusPill] 负责 —— 时间和网速必须是同一颗胶囊，
        //    各画一套就是用户说的"一个又长又细、一个又短又粗"；
        //  - 显示网速：同一个 [PlayerStatusPill]，关掉时连占位都不留。
        // 两者都是非控件（clearAndSetSemantics），不影响焦点走位；间距由这一层 Row 的
        // Arrangement.spacedBy(WbSoftIconGap) 统一给出，与右侧两颗圆钮完全相同。
        rememberClockText(appearance.showClock)?.let { clock ->
            PlayerStatusPill(text = clock)
        }
        if (appearance.showSpeed) {
            PlayerStatusPill(
                text = formatLoadSpeedOrDash(loadSpeedBytesPerSec, loadSpeedEstimated),
            )
        }
        PlayerIconButton(
            label = "上一集",
            glyph = { tint, glyphModifier -> SkipPreviousGlyph(tint, glyphModifier) },
            onClick = onPrevious,
            enabled = canPrevious,
            onFocusChanged = onFocusChanged,
        )
        PlayerIconButton(
            label = "下一集",
            glyph = { tint, glyphModifier -> SkipNextGlyph(tint, glyphModifier) },
            onClick = onNext,
            enabled = canNext,
            onFocusChanged = onFocusChanged,
        )
    }
}

/**
 * 顶栏状态胶囊：时间与网速**共用这一个** composable，几何见文件头那组 StatusPill* 常量。
 *
 * 宽度按内容自适应（wrapContent + 内边距），只有下限 [StatusPillMinWidth] 是两边共同的 ——
 * 这正是用户要的"别写死宽度，但也别一个撑长一个贴边"。高度写死 [StatusPillHeight]，
 * 所以哪怕两边字体度量不同，也不会再出现一高一矮。
 *
 * 它**不是控件**：没有 focusable / clickable，`clearAndSetSemantics` 把节点从语义树
 * （焦点遍历与朗读）里摘掉，方向键永远不会落在这里。
 */
@Composable
private fun PlayerStatusPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(uiDp(StatusPillHeight))
            .widthIn(min = uiDp(StatusPillMinWidth))
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = STATUS_PILL_ALPHA))
            .padding(horizontal = uiDp(StatusPillPadH))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = StatusPillText,
            color = WbColor.TextTertiary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * One round chrome button. Disabled (no neighbour episode) means 30% alpha and no focus node at all,
 * so the D-pad skips it instead of landing on something that cannot be pressed.
 */
@Composable
private fun PlayerIconButton(
    label: String,
    glyph: @Composable (tint: Color, modifier: Modifier) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val shape = CircleShape
    val fill = wbSoftSurface(
        focused,
        idle = TopBarChipFill,
        focusedColor = TopBarChipFillFocused,
    )
    Box(
        modifier
            .size(uiDp(WbSoftIconButtonSize))
            .graphicsLayer { alpha = if (enabled) 1f else TopBarChipDisabledAlpha }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { state ->
                focused = state.isFocused
                onFocusChanged(state.isFocused)
            }
            .semantics { contentDescription = label }
            // Scale + 2dp white 65% ring outside the clip, then the fill: the ring is never cut off.
            .wbSoftFocus(focused, shape)
            .clip(shape)
            .background(fill)
            .then(if (enabled) Modifier.wbClickable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        glyph(WbColor.TextPrimary, Modifier.size(uiDp(WbSoftIconSize)))
    }
}

@Composable
internal fun PlayerProgressBar(
    playedFraction: Float,
    bufferedFraction: Float,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    // 分段比例的唯一实现（夹取 + "缓冲不短于已播"两条契约都在 PlaybackChrome.progressSegments 里）。
    val segments = progressSegments(playedFraction, bufferedFraction)
    val played = segments.played
    val buffered = segments.buffered
    Box(
        modifier
            .height(uiDp(PROGRESS_BAR_HEIGHT_DP.dp))
            // No outline, no border: a flat grey rail. Focus brightens the rail instead of ringing it.
            .clip(progressBarShape())
            .background(
                Color.White.copy(
                    alpha = if (focused) PROGRESS_TRACK_ALPHA_FOCUSED else PROGRESS_TRACK_ALPHA,
                ),
            ),
    ) {
        // Draw order is the requirement: rail -> buffered -> played, all the same geometry. Each fill
        // clips to the same fully-rounded shape as the rail, so a segment head is a round cap and never
        // a cut edge - that is the "圆头" requirement, and it needs no border.
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(buffered)
                .clip(progressBarShape())
                .background(Color.White.copy(alpha = PROGRESS_BUFFERED_ALPHA)),
        )
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(played)
                .clip(progressBarShape())
                .background(Color.White.copy(alpha = PROGRESS_PLAYED_ALPHA)),
        )
    }
}

/**
 * 画面正中的「播放 / 暂停」大图标。
 *
 * 它不是控件：没有 focusable、没有 clickable、`clearAndSetSemantics` 把节点从语义树里摘掉，
 * 所以方向键 / OK 一个都不会落在它身上（播放页的播放-暂停归 D-pad 的 OK，见 PlayerScreen.handleKey）。
 *
 * 显隐只有一条判据 [chromeGlyphVisible]（= 控制条可见 + 没有模态层），时长是
 * [CHROME_GLYPH_FADE_MS] = 200ms 的淡入淡出：控制条收起时它**同时**开始淡出，不会拖在最后一位。
 */
@Composable
internal fun PlayerCenterGlyph(
    visible: Boolean,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(CHROME_GLYPH_FADE_MS)),
        exit = fadeOut(animationSpec = tween(CHROME_GLYPH_FADE_MS)),
    ) {
        Box(
            Modifier
                .size(uiDp(CHROME_GLYPH_SIZE_DP.dp))
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = CHROME_GLYPH_DISC_ALPHA))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            val tint = Color.White.copy(alpha = CHROME_GLYPH_ALPHA)
            if (playing) {
                // 正在播 → 画出"暂停"图案（按一下会发生什么），与左下角那枚小状态图案同一套语义。
                PauseGlyph(tint, Modifier.fillMaxSize(0.5f))
            } else {
                PlayGlyph(tint, Modifier.fillMaxSize(0.5f))
            }
        }
    }
}

/**
 * 暂停时**画面外侧**那一层模糊画面：底图是这张一次性算好的位图（录制 + 1/4 降采样盒滤，
 * 见 ui/components 的 rememberScreenBackdrop），这里只做两件事——铺满 + 压一圈径向暗角。
 *
 * 三层都只画矩形 / 一条位图，**没有 RenderEffect、没有每帧模糊**：播放中调用点根本不组这一层
 * （[pauseAmbienceVisible] 为 false 时那一层是纯黑），所以它对帧率的影响只在暂停的那几帧。
 *
 * [backdrop] 为 null（模糊还没算好 / 没有背景图）时整层不画：调用点保底那块纯黑继续兜着。
 */
@Composable
internal fun PlayerPauseAmbience(backdrop: ImageBitmap?, modifier: Modifier = Modifier) {
    if (backdrop == null) return
    // 一个绘制节点画完两层：位图（带 PAUSE_AMBIENCE_ALPHA）→ 径向暗角。
    // 不用 graphicsLayer { alpha }：那是整屏离屏层，暂停时每帧都要重新合成一遍，而这里只需要
    // drawImage 自带的那一个 alpha 参数。
    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                drawImage(
                    image = backdrop,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(backdrop.width, backdrop.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    alpha = PAUSE_AMBIENCE_ALPHA,
                    filterQuality = FilterQuality.Low,
                )
                val radius = size.minDimension * PAUSE_AMBIENCE_RADIUS_FRACTION
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = pauseAmbienceStops()
                            .map { it.fraction to Color.Black.copy(alpha = it.alpha) }
                            .toTypedArray(),
                        center = Offset(size.width / 2f, size.height / 2f),
                        radius = if (radius > 0f) radius else 1f,
                    ),
                )
            },
    )
}

/**
 * Bottom bar: the progress bar, the play/pause mark and the clock - no controls.
 *
 * There are deliberately no buttons here: the D-pad already owns the transport (left/right seek 10 s,
 * OK toggles playback on release, up steps into the top-bar cluster, down opens the tracks sheet - see
 * PlayerScreen.handleKey), so the chrome stays off the picture. Show/hide belongs to the screen's
 * AnimatedVisibility.
 *
 * The 16dp mark left of the clock is a *state indicator*, not a control: it only reads [playing], has
 * no focus modifier, no click and no semantics, so it cannot be reached by the D-pad.
 */
@Composable
internal fun PlayerBottomBar(
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    playing: Boolean,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    val played = if (durationMs > 0L) positionMs.toFloat() / durationMs.toFloat() else 0f
    val buffered = if (durationMs > 0L) bufferedMs.toFloat() / durationMs.toFloat() else 0f
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0x00000000), Color(0xD9000000))))
            .padding(horizontal = WbDimens.ScreenPadH, vertical = uiDp(26.dp)),
    ) {
        PlayerProgressBar(
            playedFraction = played,
            bufferedFraction = buffered,
            focused = focused,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // ▶ / ⏸ 只是"现在在播还是在停"的图案：clearAndSetSemantics 让它既不进朗读也不进焦点
                // 遍历，没有 clickable 也没有 focusable，按住方向键也永远不会落在它身上。
                Box(
                    Modifier
                        .size(uiDp(PlayStateGlyphSize))
                        .clearAndSetSemantics {},
                ) {
                    if (playing) {
                        PlayGlyph(WbColor.TextPrimary, Modifier.fillMaxSize())
                    } else {
                        PauseGlyph(WbColor.TextPrimary, Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = clock(positionMs) + " / " + clockOrDash(durationMs),
                    style = WbType.BodySmall,
                    color = WbColor.TextPrimary,
                )
            }
            Text(
                text = "← → 快退/快进 10 秒 · 确定 播放/暂停 · ↑ 选集/信息 · ↓ 音轨字幕",
                style = WbType.Caption,
                color = WbColor.TextTertiary,
            )
        }
    }
}

/**
 * Loading screen background: the item's backdrop, cropped, blurred and dimmed **over pure black**.
 *
 * The image is what the viewer recognises ("this is the film I picked"), so it is drawn before the
 * first frame exists. The base under it used to be {@code WbColor.Bg} (the page colour): that base is
 * what used to leak through the letterbox area before the picture existed. A 之后底色是**纯黑**
 *（与 [PlayerScreen] 里画面舞台那一层同色），于是图没到、图加载失败、图是半透明、或者图已经淡出
 * 而首帧还没来时，露出来的都是黑。
 * The caller passes the
 * **low-resolution** URL for this layer (see [PlayerViewModel.backdropUrl]) because the picture is
 * behind a 55% scrim and blurred anyway; and the blur itself is only attached on API 31+, where it
 * really exists ([loadingBackdropBlur]).
 */
@Composable
internal fun PlayerLoadingBackdrop(url: String?, modifier: Modifier = Modifier) {
    Box(modifier) {
        Box(Modifier.matchParentSize().background(Color.Black))
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .loadingBackdropBlur(),
            )
        }
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = LOADING_SCRIM_ALPHA)))
    }
}

/**
 * Centre of the loading screen: a 44dp ring plus one 13sp line under it.
 *
 * The line is the current load speed ([formatLoadingSpeed]: "连接中…" -> "2.4 MB/s" -> "—") and, once
 * the load has failed, the failure text instead ("加载失败：…"). A failed ring turns [WbColor.Danger] and stops drawing the spinner: a
 * turning circle means "still waiting", which is exactly what is no longer true.
 */
@Composable
internal fun PlayerLoadingHud(
    speedBytesPerSec: Double?,
    speedPhase: LoadSpeedPhase,
    failure: String?,
    modifier: Modifier = Modifier,
    /**
     * 先补的一句状态（本单新增）：10-bit 软解路径是 `软件解码中…`（[SlowStartHint]）。
     * null = 不加这一句，加载层与改动前逐像素一致。
     */
    hint: String? = null,
    speedEstimated: Boolean = false,
    /** 本场的起播最少缓冲秒数（[StartupBufferTarget]）；0 = 没有门槛，不显示缓冲那句。 */
    bufferTargetSeconds: Int = 0,
    /** 前方还有多少秒缓冲；null = 这一拍读不到（那一句直接不出现，不补 0）。 */
    bufferAheadSeconds: Double? = null,
) {
    val failed = failure != null
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (failed) {
            Canvas(Modifier.size(uiDp(LoadingRingSize))) {
                val strokeWidth = size.minDimension * LOADING_RING_STROKE_RATIO
                drawCircle(
                    color = WbColor.Danger,
                    radius = size.minDimension / 2f - strokeWidth / 2f,
                    style = Stroke(width = strokeWidth),
                )
            }
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(uiDp(LoadingRingSize)),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = if (failed) {
                "加载失败：" + failure
            } else {
                formatLoadingSpeed(
                    bytesPerSec = speedBytesPerSec,
                    phase = speedPhase,
                    estimated = speedEstimated,
                    bufferText = StartupBufferTarget.text(bufferAheadSeconds, bufferTargetSeconds),
                )
            },
            style = WbSoftCaption,
            color = if (failed) WbColor.Danger else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        // 软解那一路补一句在速度**上面**：它回答的是"为什么还没画面"，速度回答的是"还有没有在拉数据"。
        if (!failed && !hint.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = hint,
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 420.dp),
            )
        }
    }
}

@Composable
internal fun BufferingChip(visible: Boolean, modifier: Modifier = Modifier) {
    if (!visible) return
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xB3000000))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(uiDp(BufferingSpinnerSize)),
            color = WbColor.Accent,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(9.dp))
        Text("缓冲中…", style = WbType.Caption, color = WbColor.TextSecondary)
    }
}

/**
 * Transient notice for the one thing the viewer has to be told (an unsupported audio track pointing at a
 * setting). It rises from NOTICE_SHIFT_DP below while fading in, and leaves on the same panel-family
 * WbMotion.panel() curve it arrived with; the last text is kept so the exit still has something to draw.
 */
@Composable
internal fun NoticeBanner(text: String?, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(text) }
    if (!text.isNullOrBlank()) shown = text
    // 位移量是 1080p 校准值：跟播放页同一套倍率换算，1080p 上仍是 12dp，4K 上 18dp
    // （读 uiDp 而不是裸 dp，否则逐字放大的提示语会贴着原地弹出来）。
    val shiftDp = uiDp(NOTICE_SHIFT_DP.dp)
    val shift = with(LocalDensity.current) { shiftDp.roundToPx() }
    AnimatedVisibility(
        visible = !text.isNullOrBlank(),
        modifier = modifier,
        enter = slideInVertically(animationSpec = wbPanelSlideSpec()) { shift } +
            fadeIn(animationSpec = wbPanelSpec()),
        exit = slideOutVertically(animationSpec = wbPanelSlideSpec()) { shift } +
            fadeOut(animationSpec = wbPanelSpec()),
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0xCC1B2129))
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shown.orEmpty(), style = WbType.BodySmall, color = WbColor.TextPrimary)
        }
    }
}

/**
 * Centred choice panel (error / finished / next-episode). D-pad selection is hand-rolled so nothing
 * inside can steal the key events from the player.
 */
@Composable
internal fun ChoiceOverlay(
    title: String,
    message: String,
    options: List<String>,
    onChoose: (Int) -> Unit,
    onBack: () -> Unit,
) {
    var selected by remember(options) { mutableStateOf(0) }
    FocusableOverlay(onKey = { event ->
        val count = options.size
        when (event.key) {
            Key.DirectionLeft, Key.DirectionUp -> {
                selected = (selected - 1 + count) % count
                true
            }

            Key.DirectionRight, Key.DirectionDown -> {
                selected = (selected + 1) % count
                true
            }

            Key.DirectionCenter, Key.Enter -> {
                onChoose(selected)
                true
            }

            Key.Back -> {
                onBack()
                true
            }

            else -> false
        }
    }) {
        Column(
            Modifier
                .align(Alignment.Center)
                .width(uiDp(ChoicePanelWidth))
                .clip(RoundedCornerShape(20.dp))
                .background(WbColor.Surface2)
                .padding(horizontal = uiDp(40.dp), vertical = uiDp(32.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = WbType.Section, color = WbColor.TextPrimary)
            if (message.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = message,
                    style = WbType.Body,
                    color = WbColor.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(26.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                options.forEachIndexed { index, label ->
                    ChoiceChip(label = label, selected = index == selected)
                }
            }
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            // 选中 = 白底黑字，框线外扩到边界外 3dp（原来贴边描一道，白环并进白底）。
            // ringAlpha 保持这一处原有的纯白（不跟随 65% 档），只改几何。
            .wbSoftFocusRingOutside(selected, shape, ringAlpha = 1f)
            .clip(shape)
            .background(if (selected) WbSoftSelectedFill else WbColor.Surface3)
            .padding(horizontal = 30.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = WbType.Button,
            color = if (selected) WbSoftOnSelected else WbColor.TextPrimary,
        )
    }
}
