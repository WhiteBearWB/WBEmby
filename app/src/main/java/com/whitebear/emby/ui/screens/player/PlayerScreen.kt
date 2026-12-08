package com.whitebear.emby.ui.screens.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.util.TypedValue
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.whitebear.emby.core.net.WbLog
import com.whitebear.emby.ui.components.AURA_ENABLED
import com.whitebear.emby.ui.components.Aura
import com.whitebear.emby.ui.components.FastForwardGlyph
import com.whitebear.emby.ui.components.FastRewindGlyph
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.rememberAuraColors
import com.whitebear.emby.ui.components.rememberScreenBackdrop
import com.whitebear.emby.ui.components.wbAura
import com.whitebear.emby.ui.components.wbPanelSlideSpec
import com.whitebear.emby.ui.components.wbPanelSpec
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

private const val CONTROLS_TIMEOUT_MS = 4_000L

/**
 * Media3（降级）路径的字幕字号与底部安全区。电视是 10 尺观看，26sp 比 media3 默认的 1/12 屏高更大；
 * 字号统一而不是跟 `\fs` 走，是为了同一个 ASS 里的多套样式不至于忽大忽小。这两个值只在 mpv 不可用
 * 时可见，libass 路径不受影响。
 */
/** 1080p 校准值：屏幕上实际字号 = 它 × 屏宽倍率（[PlayerScale.overlaySp]），1080p 仍 26sp、4K 52sp。 */
private const val EXO_SUB_SP = 26f
private const val EXO_SUB_BOTTOM_FRACTION = 0.06f

/** The debug overlay reads libmpv's properties once per second. */
private const val DEBUG_OVERLAY_REFRESH_MS = 1_000L

/**
 * 左右键合并提交的防抖窗口：按住期间只累加本地预览（进度条与时间文本立刻跟着走），最后一次按键
 * 之后 [SEEK_COMMIT_DELAY_MS] 才真正 seekTo 一次。按住不再是一格一格地跳。
 */
private const val SEEK_COMMIT_DELAY_MS = 220L

/** 快进/快退图案在最后一次按键之后还要亮着的时间。 */
private const val SEEK_HINT_HOLD_MS = 600L

/**
 * B2：长按确认键多久才算"要临时倍速"。低于这个时间的一次点按只是播放/暂停，不该听到变速。
 * 400ms 与遥控器按键的常见重复间隔同一量级：真的按住时，第一次重复之前就已经切过去了。
 */
private const val HOLD_FOR_TEMPORARY_SPEED_MS = 400L

/** 画面两侧那块大图案的边长 / 边距 / 不透明度。 */
private val SeekHintGlyphSize = 48.dp
private val SeekHintSidePadding = 56.dp

// 上面两个是 1080p 校准值，落到屏幕上的实际 dp 由调用点的 uiDp(...) 换算：1080p 原样，
// 4K 上只涨 PlayerScale.MaxRatio（1.5 倍），不再跟全站倍率翻倍。
private const val SEEK_HINT_ALPHA = 0.8f

/** 音轨 / 字幕面板升起时，底下那层画面压暗的量（分层语义，只动 alpha）。 */
private val SheetScrim = Color.Black.copy(alpha = 0.45f)

/**
 * Experimental mpv surface plumbing. libmpv can only be handed a window once, before `init()`, and the
 * four modes below change *which* window it gets, so a mode switch must rebuild the view (and the
 * native handle) rather than mutate a live one — [MpvPlayer.attachSurface] already rebuilds on a new
 * Surface.
 *
 *  - [MPV_SURFACE_MODE_DEFAULT]: plain `SurfaceView`, window-behind Z order + punch hole. The picture
 *    is only visible where the window layer is transparent, i.e. anything painted over it wins.
 *  - [MPV_SURFACE_MODE_MEDIA_OVERLAY]: `setZOrderMediaOverlay(true)`. Above peer SurfaceViews inside
 *    the window, still below the window layer itself.
 *  - [MPV_SURFACE_MODE_ON_TOP]: `setZOrderOnTop(true)` + TRANSLUCENT holder. The picture is drawn above
 *    the window, so it *must* show; Compose controls are covered and unreachable — diagnostic only.
 *  - [MPV_SURFACE_MODE_TEXTURE]: `TextureView`. The frame is copied into the window's own composition,
 *    so it sits above the app backdrop and below the Compose controls at the same time.
 */
internal const val MPV_SURFACE_MODE_DEFAULT = "default"
internal const val MPV_SURFACE_MODE_MEDIA_OVERLAY = "media-overlay"
internal const val MPV_SURFACE_MODE_ON_TOP = "on-top"
internal const val MPV_SURFACE_MODE_TEXTURE = "texture"

/**
 * Compile-time stand-in for the experimental switch, until `PlaybackPrefs.mpvSurfaceMode` lands:
 * [PlayerViewModel.mpvSurfaceMode] is the single read point, so adopting the pref is one line there.
 */
internal const val MPV_SURFACE_MODE = MPV_SURFACE_MODE_TEXTURE

/** One of the four ids above; blank or unknown input falls back to [MPV_SURFACE_MODE_DEFAULT]. */
internal fun normalizeMpvSurfaceMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
    MPV_SURFACE_MODE_MEDIA_OVERLAY -> MPV_SURFACE_MODE_MEDIA_OVERLAY
    MPV_SURFACE_MODE_ON_TOP -> MPV_SURFACE_MODE_ON_TOP
    MPV_SURFACE_MODE_TEXTURE -> MPV_SURFACE_MODE_TEXTURE
    else -> MPV_SURFACE_MODE_DEFAULT
}

/**
 * Secure setting that overrides [MPV_SURFACE_MODE] without a rebuild, so all four modes can be tried
 * in one install (adb shell settings put secure wbemby_mpv_surface_mode texture, then reopen the
 * player). Reading an unknown Settings.Secure key needs no permission, and the escape hatch goes away
 * the moment PlaybackPrefs.mpvSurfaceMode lands.
 */
internal const val MPV_SURFACE_MODE_SETTING = "wbemby_mpv_surface_mode"

/** Texture mode logs the first frame, then every so many, so a working picture is provable in logcat. */
private const val TEXTURE_FRAME_LOG_EVERY = 120

/** Printable Z order for the mode log: the whole point of the experiment is knowing which layer won. */
private fun zOrderText(mode: String): String = when (mode) {
    MPV_SURFACE_MODE_ON_TOP -> "on-top(above-window)"
    MPV_SURFACE_MODE_MEDIA_OVERLAY -> "media-overlay(above-peers,below-window)"
    MPV_SURFACE_MODE_TEXTURE -> "texture(in-window-composition)"
    else -> "default(window-behind,punch-hole)"
}

/**
 * Readable subtitle defaults for the Media3 branch: white text, black outline, 26sp, 6% bottom inset.
 *
 * Media3's `SsaParser` keeps only the *basic* ASS information (colour, bold, italic, alignment) as
 * spans — it does not run libass, so positioning, karaoke effects, transform tags and embedded fonts
 * are simply out of reach and an ASS track will never look exactly like it does in mpv. What the
 * player *can* do is stop throwing the author's styling away while keeping the result legible at
 * 10-foot distance:
 *  - [androidx.media3.ui.SubtitleView.setApplyEmbeddedStyles] keeps the cue's colour/bold/italic;
 *  - embedded font sizes are *off*: `\fs` in a signs-heavy ASS swings between 12 and 90, which reads
 *    as text that keeps changing size, so every cue shares [EXO_SUB_SP];
 *  - [androidx.media3.ui.SubtitleView.setBottomPaddingFraction] lifts the text off the bottom edge by
 *    [EXO_SUB_BOTTOM_FRACTION] so overscan and the seek bar do not clip it;
 *  - the base typeface stays [android.graphics.Typeface.DEFAULT] so embedded bold actually stands out.
 *
 * 仅降级路径可见：mpv 走 libass（[AssRenderOptions]），完全不经过这里。
 */
private fun PlayerView.applySubtitleStyle(subtitleSp: Float) {
    val view = subtitleView ?: return
    view.setStyle(
        CaptionStyleCompat(
            android.graphics.Color.WHITE,
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK,
            android.graphics.Typeface.DEFAULT,
        ),
    )
    view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleSp)
    view.setBottomPaddingFraction(EXO_SUB_BOTTOM_FRACTION)
    view.setApplyEmbeddedStyles(true)
    view.setApplyEmbeddedFontSizes(false)
    WbLog.warn("Player", "Exo 字幕样式：sp=" + subtitleSp + " outline bottom=0.06（仅 mpv 不可用时可见）")
}

/**
 * Player screen for both engines: the bundled libmpv renders into a [SurfaceView], ExoPlayer into a
 * Media3 [PlayerView]. Controls, D-pad handling, progress reporting and next-episode auto play are
 * shared, so switching the engine in settings changes only which decoder is on screen.
 */
@Composable
fun PlayerScreen(itemId: String, resumeTicks: Long, onExit: () -> Unit) {
    // 播放页整页套一层 [PlayerScaleScope]：LocalUiScale 换成封顶倍率、LocalDensity 的 fontScale
    // 按同一比例改掉，于是控制条 / 面板 / 页面内文字图标间距全在这一个点上收进播放页倍率，
    // 而首页、详情页、设置页仍然吃全站倍率。1080p 上两者都是 1.0，逐像素不变。
    PlayerScaleScope {
        PlayerContent(itemId = itemId, resumeTicks = resumeTicks, onExit = onExit)
    }
}

/** 播放页的实际内容；尺寸倍率由外层的 [PlayerScaleScope] 决定，这里不再自己算一次。 */
@Composable
private fun PlayerContent(itemId: String, resumeTicks: Long, onExit: () -> Unit) {
    val context = LocalContext.current
    val vm = remember(itemId, resumeTicks) {
        PlayerViewModel(context.applicationContext, itemId, resumeTicks)
    }
    val ui = vm.ui

    // 字幕字号随屏宽等比放大：Exo 的 setFixedTextSize 走资源密度（scaledDensity），不经过 Compose
    // 的 fontScale，所以这里必须自己算一次倍率。走 [PlayerScale.overlaySp] 而不是播放页倍率：
    // 字幕是画进画面的内容，跟画幅走（1080p 仍是 26sp、4K 52sp），不吃 [PlayerScale.MaxRatio] 封顶。
    val configuration = LocalConfiguration.current
    val subtitleSp = remember(configuration) {
        PlayerScale.overlaySp(
            EXO_SUB_SP,
            configuration.screenWidthDp,
            configuration.screenHeightDp,
        )
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableStateOf(0L) }
    var tracksOpen by remember { mutableStateOf(false) }
    var tracksHint by remember { mutableStateOf<String?>(null) }
    var barFocused by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    /** True while OK is physically held on the remote: the press reacts, the KeyUp commits. */
    var okHeld by remember { mutableStateOf(false) }
    /** A6：错误层上的「诊断」面板是否展开，以及展开时的文本（vm 那侧是唯一产出点）。 */
    var diagnosticsOpen by remember { mutableStateOf(false) }
    var diagnosticsText by remember { mutableStateOf("") }
    /** True while the D-pad sits inside the top-bar cluster, so seek must not swallow the moves. */
    var topBarFocused by remember { mutableStateOf(false) }
    /**
     * 左右键的本地预览位置。非 null 时进度条与时间文本读它而不读 [ui.positionMs]，所以按住期间显示
     * 值单调推进，播放器回读值追上来也不影响；220ms 没有新按键就提交一次并清空。
     */
    var seekPreviewMs by remember { mutableStateOf<Long?>(null) }
    /** 快进/快退图案的方向：-1 快退（左侧）、+1 快进（右侧）、0 不显示。 */
    var seekHintDir by remember { mutableStateOf(0) }
    /** 每按一次左右键 +1，用来把"最后一次按键 + 600ms"这个判定做成可重启的协程。 */
    var seekHintTick by remember { mutableStateOf(0) }

    val rootFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    /** 顶栏簇里第一个控件（返回）：上键从这里进簇，簇内左右键交给 Compose 走位。 */
    val topBarFocus = remember { FocusRequester() }

    val exitOnce: () -> Unit = {
        if (!exiting) {
            exiting = true
            vm.exit()
            onExit()
        }
    }

    // The player keeps the panel lit; MainActivity also holds this flag app-wide.
    val activity = remember(context) { context.findActivity() }
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { }
    }

    // B2：长按确认键 -> 临时倍速，松开恢复（同一个 okHeld 状态驱动，短按永远不会触发）。
    LaunchedEffect(okHeld) {
        if (!okHeld) {
            vm.endTemporarySpeed()
            return@LaunchedEffect
        }
        delay(HOLD_FOR_TEMPORARY_SPEED_MS)
        vm.beginTemporarySpeed()
    }

    // A6：错误消失（重试成功）就把诊断面板一起收掉，免得它挂在一场正常的播放上。
    LaunchedEffect(ui.error) {
        if (ui.error == null) diagnosticsOpen = false
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.onHostStop()
                Lifecycle.Event.ON_START -> vm.onHostStart()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.release()
        }
    }

    // Read once per session: the mode is fixed for the lifetime of the native handle.
    val surfaceMode = remember(vm) { vm.mpvSurfaceMode() }

    /** A modal owns the D-pad and hides the chrome. */
    val modalOpen = tracksOpen || ui.error != null || ui.ended || diagnosticsOpen

    LaunchedEffect(lastInteraction, ui.playing, modalOpen, topBarFocused) {
        // A modal, a pause or a focused top-bar button all mean "do not hide what is being used".
        if (modalOpen || !ui.playing || topBarFocused) {
            controlsVisible = true
            return@LaunchedEffect
        }
        controlsVisible = true
        delay(CONTROLS_TIMEOUT_MS)
        controlsVisible = false
    }

    // The bars are AnimatedVisibility now, so a focus node only exists once it is composed: retry a
    // few frames instead of losing the request to a not-yet-placed FocusRequester.
    LaunchedEffect(controlsVisible, modalOpen) {
        if (modalOpen) return@LaunchedEffect
        val target = if (controlsVisible) barFocus else rootFocus
        repeat(4) {
            if (runCatching { target.requestFocus() }.isSuccess) {
                return@LaunchedEffect
            }
            delay(32)
        }
    }

    fun pokeControls() {
        lastInteraction = System.currentTimeMillis()
        controlsVisible = true
    }

    /**
     * 左右键的一次累加：只动本地预览，不碰播放器。累加基线是"上一次预览值"（没有预览时才是播放器
     * 真实位置），所以连按是 0 → 10s → 20s 的单调推进而不是各自从回读位置重算；目标值 clamp 到
     * [0, ui.durationMs]。真正的 seekTo 由 [SEEK_COMMIT_DELAY_MS] 防抖提交（见下方 LaunchedEffect）。
     */
    fun previewSeek(deltaMs: Long, direction: Int) {
        // 未就绪时方向键不落到任何状态上：没有引擎就没有进度可谈，累加出来的预览值只会被提交端丢掉。
        if (!vm.readiness().canSeek) {
            WbLog.warn("Player", "方向键 seek 已忽略：还没有可用的引擎（loading=" + ui.loading + "）")
            return
        }
        // 算术集中在 PlayerKeyGuards（饱和 + clamp，片长未知时只走下界），屏幕侧不再自带一套规则。
        seekPreviewMs = PlayerKeyGuards.seekPreview(
            positionMs = seekPreviewMs ?: ui.positionMs,
            deltaMs = deltaMs,
            durationMs = ui.durationMs,
        )
        seekHintDir = direction
        seekHintTick++
        pokeControls()
    }

    fun handleKey(event: KeyEvent): Boolean {
        // Inside the top-bar cluster Compose owns the D-pad (traversal between the buttons, OK on
        // the focused one). Consuming arrows here is exactly what kept those buttons unreachable by a
        // remote, so the cluster gets them first.
        if (topBarFocused) return false
        val activate = event.key == Key.DirectionCenter || event.key == Key.Enter
        if (event.type == KeyEventType.KeyUp) {
            // Press reacts, release commits: playback toggles on the way up, so holding OK cannot
            // repeat-toggle, and a KeyUp this screen never saw go down (overlay opened mid-press,
            // focus moved) commits nothing.
            if (!activate) return false
            val held = okHeld
            okHeld = false
            if (!held) return false
            if (tracksOpen || ui.error != null || ui.ended) return true
            pokeControls()
            vm.togglePlayPause()
            return true
        }
        if (event.type != KeyEventType.KeyDown) return false
        if (tracksOpen || ui.error != null || ui.ended) return false
        when (event.key) {
            Key.DirectionLeft -> {
                // Seeking stays on KeyDown: repeat IS the feature. What changed is the *commit* - the
                // press only moves the local preview, and one seekTo lands 220ms after the last press.
                // B2：步长可调（偏好 5..60s，默认 10s），不再是写死的常量。
                previewSeek(-vm.seekStepMillis(), -1)
                return true
            }

            Key.DirectionRight -> {
                previewSeek(vm.seekStepMillis(), 1)
                return true
            }

            Key.DirectionCenter, Key.Enter -> {
                // Only a fresh press arms the commit; platform key repeats are the same press.
                if (event.nativeKeyEvent.repeatCount == 0) okHeld = true
                pokeControls()
                return true
            }

            Key.DirectionUp -> {
                pokeControls()
                // 上 = 进顶栏簇（返回 / 上一集 / 下一集）。簇里方向键交给 Compose 走位
                // （见上面 topBarFocused 的早退），往下就是回到下侧控制条——所以进来的方向换了，
                // 出去的方向也跟着换，没有"进来用上、出去只能按上"的死角。
                runCatching { topBarFocus.requestFocus() }
                return true
            }

            Key.DirectionDown -> {
                pokeControls()
                // 面板的数据源是 resolved / 轨道列表：还没解析出来时打开它只会列出一堆空行，
                // 而"空列表 + 记忆下标"正是越界的来源，所以未就绪就直接吃掉这一下。
                if (!vm.readiness().canOpenPanels) {
                    WbLog.warn("Player", "轨道面板未打开：播放信息还没就绪（loading=" + ui.loading + "）")
                    return true
                }
                seekPreviewMs = null
                tracksHint = null
                tracksOpen = true
                return true
            }

            Key.Back -> {
                exitOnce()
                return true
            }

            else -> return false
        }
    }

    // 合并提交：键一停就重启这个协程，所以只有"最后一次按键之后 220ms"才真的 seekTo 一次。提交
    // 完清空预览，显示值回到播放器读回来的真实位置（vm.commitSeek 已经把 ui.positionMs 推到目标值，
    // 所以这一下不会让进度条先回退一格）。
    LaunchedEffect(seekPreviewMs) {
        val target = seekPreviewMs ?: return@LaunchedEffect
        delay(SEEK_COMMIT_DELAY_MS)
        vm.commitSeek(target)
        seekPreviewMs = null
    }

    // 快进/快退图案的保持窗口：最后一次按键 + 600ms。连按只是把 tick 推大、协程重启，图案一直是
    // 同一份，不会叠加出多个。
    LaunchedEffect(seekHintTick) {
        if (seekHintTick == 0) return@LaunchedEffect
        delay(SEEK_HINT_HOLD_MS)
        seekHintDir = 0
    }

    // Safety net: if the key event never reaches the Compose key handler, this still exits cleanly.
    BackHandler {
        when {
            tracksOpen -> tracksOpen = false
            ui.ended && ui.nextUpTitle != null -> vm.cancelNextUp()
            else -> exitOnce()
        }
    }

    // 播放层：外框只做满屏容器，内框持有焦点与按键处理（画面、控制条、浮层都是它的子节点）。
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(rootFocus)
                .focusable()
                .onKeyEvent { event -> handleKey(event) },
        ) {
            // A：画面舞台的底色 —— **不透明纯黑**，而且必须是这个 Box 的第一个子节点（最底层）。
            //
            // 视频按比例 FIT 之后，画面上下（IMAX 片源尤其明显）多出来的那一条属于"画面区域之外"，
            // 必须是黑的。改动之前这里是空的，透出来的是 AppNav 画在 NavHost 兄弟位置的那张 app
            // backdrop（页面背景图）—— 所以黑边看起来"是我们的播放器背景"。
            //
            // 三种承载画面的方式共用这一块黑：
            //  - ExoPlayer：PlayerView 的 letterbox 区（SurfaceView 只有画面那么大，多出来的就是这里）；
            //  - mpv SurfaceView：punch hole 后面露出来的就是这层；
            //  - mpv TextureView：画面帧合成进窗口，没覆盖到的像素也是这层。
            // 加载中/首帧前同样落在它上面（那时引擎还没有画面），页面背景因此透不出来。
            // 只铺画面区域：控制条、面板都是它上面的兄弟节点，画法一点没变。
            Box(Modifier.fillMaxSize().background(Color.Black))

            // 暂停时的**画面外侧**：模糊画面 + 暗角。判据是 pauseAmbienceVisible（播放中恒 false）。
            //
            // 底图是这个条目的起播背景图（480px 缩略），由 ui/components 的 rememberScreenBackdrop
            // 在这一层真正画上屏之后录**一帧**、缩到 1/4、跑盒滤，一次性算好；之后每帧只是把那张
            // 位图画出来（PlayerPauseAmbience 里一条 drawImage + 一条径向渐变）。
            // **没有 RenderEffect、没有每帧模糊**：播放中 active = false，位图按 rememberScreenBackdrop
            // 的契约在退场后 400ms 释放，这一层连组合都不存在，画面外侧就是上面那块纯黑。
            val ambienceOn = pauseAmbienceVisible(ui.playing, ui.loading)
            val ambienceUrl = remember(ui.title) { vm.backdropUrl() }
            val ambience = rememberScreenBackdrop(active = ambienceOn) {
                // 只在暂停期间画这张裸海报：它就是录制层的画面，也是模糊还没算好时的兜底。
                if (ambienceOn) RawAmbiencePoster(ambienceUrl)
            }
            if (ambienceOn) {
                PlayerPauseAmbience(ambience, Modifier.fillMaxSize())
                // 暂停环境光（ui/components/Aura.kt）：压在暂停层之上，强度 0.22（比详情页低一档）。
                // **播放中这一行根本不存在**（ambienceOn 为 false 时整个分支不组合），所以它对播放零成本；
                // 颜色从暂停层那张模糊图里取，不录视频画面本身。
                val auraColors = rememberAuraColors(ambience)
                Box(
                    Modifier
                        .fillMaxSize()
                        .wbAura(auraColors, enabled = AURA_ENABLED, intensity = Aura.PauseIntensity),
                )
            }

            if (ui.mpvActive) {
                // libmpv draws into this surface; no Media3 object exists in this branch at all. The key
                // rebuilds the view (and thus the native window) when the surface mode changes, because a
                // Z order or a TextureView/SurfaceView swap cannot be applied to the live window. Nothing
                // sibling-shaped paints over it: this branch has no opaque Box(background(...)) later in
                // the composition, only the controls, the chips and the opt-in debug overlay.
                key(surfaceMode) {
                    MpvVideoSurface(vm = vm, mode = surfaceMode, modifier = Modifier.fillMaxSize())
                }
            } else {
                // 一次性探针：布局落定后只读一次尺寸并打一行日志，不随重组重复。
                val exoSizeLogged = remember { AtomicBoolean(false) }
                AndroidView(
                    // fillMaxSize 是居中前提：AndroidView 默认按 wrap 测量，而外层 Box 的对齐是
                    // TopStart，铺不满就会把 PlayerView 顶到左上角，画面随之贴上侧。
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                            // 画面容器自己也是不透明纯黑：letterbox（上下黑边）是这个 View 的像素，
                            // 于是它不依赖下面那层 Compose 黑底就一定不透出背景图。
                            setBackgroundColor(android.graphics.Color.BLACK)
                            applySubtitleStyle(subtitleSp)
                        }
                    },
                    update = { view ->
                        view.player = vm.player
                        // A5：缩放模式即时生效（适应 / 拉伸 / 裁剪）。
                        view.resizeMode = exoResizeMode(vm.scaleMode())
                        if (!exoSizeLogged.get()) {
                            // post 而不是直接读：update 时布局还没跑完，此刻 width/height 不可信。
                            view.post {
                                if (exoSizeLogged.compareAndSet(false, true)) {
                                    // PlayerView 在 media3 1.x 没有 getVideoSize()，尺寸挂在 player 上。
                                    val video = view.player?.videoSize
                                    val aspect =
                                        if (video != null && video.width > 0 && video.height > 0) {
                                            "${video.width}x${video.height}"
                                        } else {
                                            "0x0"
                                        }
                                    WbLog.warn(
                                        "Player",
                                        "Exo 视图尺寸：view=${view.width}x${view.height} video=$aspect",
                                    )
                                }
                            }
                        }
                    },
                    onReset = { view -> view.player = null },
                )

                // libass 画出来的 ASS 层：叠在 PlayerView 之上，只在这个分支（mpv 未接管）里存在。
                // 没有 libass（assHandler == null）时整层不合成 —— 字幕回到 PlayerView 自带的
                // SubtitleView（SsaParser），就是改动前的样子。不可聚焦、不接点击、不拦按键：
                // 键由外层 Box 的 onKeyEvent 处理，触摸这一层没有任何监听器。
                val assHandler = vm.assHandler
                if (assHandler != null) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx -> AssSubtitleOverlay(ctx, assHandler) },
                        update = { overlay -> overlay.bind(vm.player) },
                    )
                }
            }

            // 起播阶段铺该条目的背景图：不是纯黑，先给观众"我点的是哪一部"的线索。
            // 图没到之前由 WbColor.Bg 兜底；这里拿的是 480px 缩略图（全屏 + 55% 暗层 + 模糊，
            // 看不出差别，但起播时少一次全屏大图解码），blur 只在 API 31+ 才挂。
            // 音频已经在走、画面还没到时不铺这一层（黑底/背景图）：那正是用户看到的"卡在加载
            // 界面"。判据与失败边界都在 AudioFirstPolicy 里。
            PlayerLoadingLayer(visible = ui.loading && !ui.audioOnly, title = ui.title) {
                vm.backdropUrl()
            }

            if (ui.mpvActive && vm.mpvDebugOverlay()) {
                MpvDebugOverlay(
                    vm = vm,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 12.dp, top = 116.dp),
                )
            }

            // 页面式分层：上控制条滑出上边缘、淡出，进出用的是面板族那条 WbMotion.panel()（与设置面板、
            // 音轨面板同一个时长）。位移走 graphicsLayer，不重新测量任何布局。
            AnimatedVisibility(
                visible = controlsVisible && !modalOpen,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = slideInVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> -height } + fadeIn(animationSpec = wbPanelSpec()),
                exit = slideOutVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> -height } + fadeOut(animationSpec = wbPanelSpec()),
            ) {
                PlayerTopBar(
                    title = ui.title,
                    canPrevious = ui.hasPrevious,
                    canNext = ui.hasNext,
                    loadSpeedBytesPerSec = ui.loadSpeedBytesPerSec,
                    loadSpeedEstimated = ui.loadSpeedEstimated,
                    onBack = exitOnce,
                    onPrevious = {
                        pokeControls()
                        vm.playPreviousNow()
                    },
                    onNext = {
                        pokeControls()
                        vm.playNextNow()
                    },
                    firstControlFocus = topBarFocus,
                    // 焦点进入右上角按键时，方向键交给 Compose 走位，seek 不再抢键（见 handleKey）。
                    onFocusChanged = { focused ->
                        topBarFocused = focused
                        if (focused) pokeControls()
                    },
                )
            }

            NoticeBanner(
                text = ui.notice,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 104.dp),
            )

            // B4：跳过片头/片尾的一行提示贴在左上角（3 秒消失，判据在 ViewModel 的 showSkipHint）。
            // 单独一层而不是复用 NoticeBanner：那条在顶部居中，会挡住画面中间那一块。
            AnimatedVisibility(
                visible = ui.skipHint != null,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = uiDp(20.dp), top = uiDp(20.dp)),
                enter = fadeIn(animationSpec = wbPanelSpec()),
                exit = fadeOut(animationSpec = wbPanelSpec()),
            ) {
                Box(
                    Modifier
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = uiDp(14.dp), vertical = uiDp(8.dp)),
                ) {
                    Text(
                        text = ui.skipHint.orEmpty(),
                        style = WbType.Caption,
                        color = Color.White,
                    )
                }
            }

            // 中心加载圈 + 一行小字：正常显示当前加载速度（"连接中…" -> "2.4 MB/s" -> "—" 三态），
            // 失败则换成 "加载失败：<原因>" 并让圈变红停转。两个引擎共用：mpv 在 ui.loading 期间同样
            // 没有画面。
            // ui.stalled 是"引擎在等数据"（mpv paused-for-cache / ExoPlayer STATE_BUFFERING）：拖动
            // 进度条之后的重新缓冲也落在这一条上，所以它同样要能把这个圈叫出来。正常播放时两个引擎
            // 都不报 stalled，不会被闪。
            // audioOnly 只遮加载层、不遮失败：error / stalled 优先，界面上照样看得见圈和原因。
            AnimatedVisibility(
                visible = ui.error != null || ui.stalled || (ui.loading && !ui.audioOnly),
                modifier = Modifier.align(Alignment.Center),
                enter = fadeIn(animationSpec = wbPanelSpec()),
                exit = fadeOut(animationSpec = wbPanelSpec()),
            ) {
                PlayerLoadingHud(
                    speedBytesPerSec = ui.loadSpeedBytesPerSec,
                    speedPhase = ui.loadSpeedPhase,
                    failure = ui.error,
                    hint = ui.loadingHint,
                    speedEstimated = ui.loadSpeedEstimated,
                    // 起播缓冲门槛（按码率算）：不足时加载文案多一句"缓冲 x.x s / N s"。
                    bufferTargetSeconds = ui.startupBufferTargetSeconds,
                    bufferAheadSeconds = ui.bufferAheadSeconds,
                )
            }

            // 停顿已经被中间的加载圈接管了，角标只在"有缓冲但圈还没出来"时补位，不重复报同一件事。
            BufferingChip(
                visible = ui.buffering && !ui.loading && !ui.stalled,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 56.dp, bottom = 140.dp),
            )

            // 左右键调整进度时画面两侧的大图案：← 是左侧快退、→ 是右侧快进。纯图案——没有焦点节点、
            // 没有点击、不进语义树；进出都用 WbMotion.panel()（同一条曲线），且只动 alpha
            // （AnimatedVisibility 的 fade 走 graphicsLayer），不重排任何东西。
            AnimatedVisibility(
                visible = seekHintDir < 0,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = uiDp(SeekHintSidePadding)),
                enter = fadeIn(animationSpec = wbPanelSpec()),
                exit = fadeOut(animationSpec = wbPanelSpec()),
            ) {
                FastRewindGlyph(
                    tint = Color.White.copy(alpha = SEEK_HINT_ALPHA),
                    modifier = Modifier.size(uiDp(SeekHintGlyphSize)),
                )
            }
            AnimatedVisibility(
                visible = seekHintDir > 0,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = uiDp(SeekHintSidePadding)),
                enter = fadeIn(animationSpec = wbPanelSpec()),
                exit = fadeOut(animationSpec = wbPanelSpec()),
            ) {
                FastForwardGlyph(
                    tint = Color.White.copy(alpha = SEEK_HINT_ALPHA),
                    modifier = Modifier.size(uiDp(SeekHintGlyphSize)),
                )
            }

            AnimatedVisibility(
                visible = controlsVisible && !modalOpen,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> height } + fadeIn(animationSpec = wbPanelSpec()),
                exit = slideOutVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> height } + fadeOut(animationSpec = wbPanelSpec()),
            ) {
                PlayerBottomBar(
                    // 按住左右键期间显示的是本地预览（单调推进），没有预览时才是引擎回读的位置。
                    positionMs = seekPreviewMs ?: ui.positionMs,
                    durationMs = ui.durationMs,
                    bufferedMs = ui.bufferedMs,
                    playing = ui.playing,
                    focused = barFocused && !modalOpen,
                    modifier = Modifier
                        .focusRequester(barFocus)
                        .onFocusChanged { barFocused = it.isFocused }
                        .focusable()
                        .onKeyEvent { event -> handleKey(event) },
                )
            }

            // 中央「播放 / 暂停」大图标：只在控制条显示时出现，控制条收起时**一起**淡出 200ms
            // （判据是 chromeGlyphVisible，时长是 CHROME_GLYPH_FADE_MS）。纯图案：不聚焦、不接点击、
            // 不进语义树，所以 D-pad 的 OK 仍然只走 handleKey 那条播放/暂停路径。
            PlayerCenterGlyph(
                visible = chromeGlyphVisible(
                    controlsVisible = controlsVisible,
                    modalOpen = modalOpen,
                    busy = ui.loading || ui.stalled,
                ),
                playing = ui.playing,
                modifier = Modifier.align(Alignment.Center),
            )

            // 音轨/字幕面板：从下边缘升起（只走屏高 1/6，读起来像一个手势而不是跳一下），退出用同一条
            // WbMotion.panel()。前面那层 scrim 让底下画面同时压一档——面板不是"浮在死背景上"。
            // 分层：面板升起的同时底下画面也压一档（面板族同一条曲线），不是"面板在动、背景死板"。
            // 只画一层 alpha，不缩视频——mpv 是 SurfaceView，缩放要重新分配缓冲，代价远大于收益。
            AnimatedVisibility(
                visible = tracksOpen,
                enter = fadeIn(animationSpec = wbPanelSpec()),
                exit = fadeOut(animationSpec = wbPanelSpec()),
            ) {
                Box(Modifier.fillMaxSize().background(SheetScrim))
            }

            AnimatedVisibility(
                visible = tracksOpen,
                enter = slideInVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> height / 6 } + fadeIn(animationSpec = wbPanelSpec()),
                exit = slideOutVertically(
                    animationSpec = wbPanelSlideSpec(),
                ) { height -> height / 6 } + fadeOut(animationSpec = wbPanelSpec()),
            ) {
                TracksSheet(
                    // 两层：主面板是「播放微调 + 字幕/音轨各一行折叠入口」，轨道全部列在各自的二级页里
                    //（见 TrackPanelLayout）。音轨列表恢复成可点，用户手动选过的那条会写进 TrackMemory；
                    // 没选过时才轮到「优先可直通音轨 + 编码优先级」。
                    subtitleStreams = vm.subtitleStreams(),
                    audioStreams = vm.audioStreams(),
                    // 两行折叠入口回显的"当前选择"：字幕那一位含 C 的默认判定（没手动选过时就是
                    // 自动选中的那条），所以面板上写的那条与画面上那条是同一个答案。
                    subtitlePicked = vm.currentSubtitlePosition(),
                    audioPicked = vm.currentAudioPosition(),
                    hint = tracksHint,
                    onDisableSubtitles = {
                        vm.disableSubtitles()
                        tracksHint = null
                    },
                    onSelectSubtitle = { position ->
                        tracksHint = if (vm.selectSubtitle(position)) null else "当前画面没有可切换的字幕"
                    },
                    onSelectAudio = { position ->
                        tracksHint = if (vm.selectAudio(position)) null else "当前画面没有可切换的音轨"
                    },
                    onClose = { tracksOpen = false },
                    // 播放微调：倍速、快进步长、画面缩放、音频延迟，以及片头片尾打点与 ASS 开关。
                    // 需求明确"不新增顶层控件"，所以这些全部长在现有面板里。
                    actions = tracksSheetActions(vm),
                )
            }

            val error = ui.error
            if (error != null) {
                if (diagnosticsOpen) {
                    PlayerDiagnosticsOverlay(
                        text = diagnosticsText,
                        onCopy = { copyDiagnostics(context, diagnosticsText) },
                        onClose = { diagnosticsOpen = false },
                    )
                } else {
                ChoiceOverlay(
                    title = "播放失败",
                    message = error,
                    options = listOf("重试", "诊断", "返回"),
                    onChoose = { index ->
                        when (index) {
                            0 -> vm.retry()
                            // A6：点开就抓一份当前失败的快照（重试会覆盖 vm 里的那一份）。
                            1 -> {
                                diagnosticsText = vm.diagnosticsReport().orEmpty()
                                diagnosticsOpen = true
                            }

                            else -> exitOnce()
                        }
                    },
                    onBack = { exitOnce() },
                )
                }
            } else if (ui.ended) {
                val nextTitle = ui.nextUpTitle
                if (nextTitle != null && ui.countdown > 0) {
                    ChoiceOverlay(
                        title = "即将播放下一集",
                        message = "下一集：" + nextTitle + "\n" + ui.countdown + " 秒后自动播放",
                        options = listOf("立即播放", "取消"),
                        onChoose = { index -> if (index == 0) vm.playNextNow() else vm.cancelNextUp() },
                        onBack = { vm.cancelNextUp() },
                    )
                } else {
                    ChoiceOverlay(
                        title = "播放结束",
                        message = ui.title,
                        options = listOf("重播", "返回"),
                        onChoose = { index -> if (index == 0) vm.replay() else exitOnce() },
                        onBack = { exitOnce() },
                    )
                }
            }
        }
    }
}

/**
 * 暂停模糊画面的**录制层**：整屏裁切的那张海报，不带任何暗层。
 *
 * 为什么单独抽出来：这一层既是 rememberScreenBackdrop 录进 GraphicsLayer 的画面，也是模糊位图
 * 还没算好的那几帧里观众看到的东西。压暗是算完模糊之后才叠上去的（PlayerPauseAmbience），
 * 所以这里不能顺手加 scrim —— 加了就会被一起录进模糊图，等于暗角压两遍。
 */
@Composable
private fun RawAmbiencePoster(url: String?) {
    if (url.isNullOrBlank()) return
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * 起播背景层。抽成独立 composable 的理由是重建范围：它的入参只有 visible / title 和一个取 URL 的
 * lambda，位置、时长、速度那些每 200~300ms 变一次的 ui 字段不会把它卷进重组里 —— 起播时这一层是
 * 全屏的（SurfaceView + 一张图 + 暗层），让它跟着 12 个无关字段重绘没有任何收益。
 *
 * URL 只在 title 变化时取一次：起播背景不会因为进度变化换图。
 */
@Composable
private fun PlayerLoadingLayer(visible: Boolean, title: String, backdropUrl: () -> String?) {
    val url = remember(title) { backdropUrl() }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = wbPanelSpec()),
        exit = fadeOut(animationSpec = wbPanelSpec()),
    ) {
        PlayerLoadingBackdrop(url = url, modifier = Modifier.fillMaxSize())
    }
}

/**
 * The mpv picture surface, in one of the four [MPV_SURFACE_MODE] shapes. Both shapes hand the same kind
 * of object to libmpv (an `android.view.Surface` that clips to a window), so the backend, the probe and
 * the fallbacks are untouched: only which window the frames land in changes.
 */
@Composable
private fun MpvVideoSurface(vm: PlayerViewModel, mode: String, modifier: Modifier = Modifier) {
    if (mode == MPV_SURFACE_MODE_TEXTURE) {
        MpvTextureSurface(vm = vm, modifier = modifier.fillMaxSize())
    } else {
        MpvWindowedSurface(vm = vm, mode = mode, modifier = modifier.fillMaxSize())
    }
}

/**
 * [SurfaceView] branch of the experiment. Its transport is mpv's native window, so — unlike a
 * TextureView — the frame does not enter the window composition at all: it is composited by
 * SurfaceFlinger *behind* the window, in the Z order chosen here. The holder callbacks drive libmpv's
 * surface lifetime (created/changed -> `attachSurface`, destroyed -> `detachSurface`), and leaving the
 * composition detaches as well so libmpv never holds a dead surface while
 * [PlayerViewModel.release] tears it down.
 */
@Composable
private fun MpvWindowedSurface(vm: PlayerViewModel, mode: String, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val view = SurfaceView(ctx)
            view.setBackgroundColor(android.graphics.Color.BLACK)
            // Both Z-order calls are only legal before the surface exists, and the TRANSLUCENT format
            // has to be in place for the on-top surface to blend with what it covers.
            when (mode) {
                MPV_SURFACE_MODE_ON_TOP -> {
                    view.setZOrderOnTop(true)
                    view.holder.setFormat(PixelFormat.TRANSLUCENT)
                }

                MPV_SURFACE_MODE_MEDIA_OVERLAY -> view.setZOrderMediaOverlay(true)
            }
            view.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    logSurfaceState("surfaceCreated", view, mode)
                    // The SurfaceView is already laid out here in the normal case; when it is not,
                    // attachMpvSurface falls back to the holder frame and the next callback repairs it.
                    attachMpvSurface(vm, ctx, holder, view.width, view.height)
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    logSurfaceState("surfaceChanged", view, mode)
                    attachMpvSurface(vm, ctx, holder, width, height)
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    WbLog.warn("Player", "libmpv surface mode=" + mode + " callback=surfaceDestroyed")
                    vm.onMpvSurfaceDestroyed()
                }
            })
            view
        },
        onReset = { vm.onMpvSurfaceDestroyed() },
    )
    DisposableEffect(vm) {
        onDispose { vm.onMpvSurfaceDestroyed() }
    }
}

/**
 * One attach log line per callback: mode, view size, whether the Surface is usable, the Z order that
 * mode implies, and the buffer the producer is actually given (`SurfaceHolder.surfaceFrame` — `Surface`
 * itself exposes no frame-size getter, so this is the closest the platform offers).
 */
private fun logSurfaceState(callback: String, view: SurfaceView, mode: String) {
    val holder = view.holder
    val surface = holder.surface
    val frame = holder.surfaceFrame
    WbLog.warn(
        "Player",
        "libmpv surface mode=" + mode + " size=" + view.width + "x" + view.height +
            " isValid=" + (surface?.isValid == true) +
            " zOrder=" + zOrderText(mode) +
            " callback=" + callback +
            " frameSize=" + (frame?.width() ?: 0) + "x" + (frame?.height() ?: 0) +
            " source=const(" + MPV_SURFACE_MODE + ")",
    )
}

/**
 * [TextureView] branch: the mpv frame is produced into a [SurfaceTexture] owned by the view, so it is
 * composited *by the window itself* — above the app backdrop that AppNav paints first, below every
 * Compose control drawn after this view. That is the only shape where a punch hole and a Z order
 * cannot win over the picture. Cost: one extra GPU copy per frame (and hardware acceleration is
 * mandatory), which is exactly why this stays a preference instead of the default.
 */
@Composable
private fun MpvTextureSurface(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    val binder = remember(vm) { MpvTextureBinder(vm) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                // 注意：TextureView 的 setBackgroundColor / setBackground 会抛
                // UnsupportedOperationException（`TextureView doesn't support displaying a background drawable`），
                // 所以这里**不能**像 SurfaceView 分支那样涂背景色。
                // 首帧前的黑底由舞台最底层的 Box(Modifier.background(Color.Black)) 提供；
                // TextureView 未出帧时本身是透明的，露出的正是那层纯黑。
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        binder.onAvailable(texture, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                        binder.onSizeChanged(texture, width, height)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean = binder.release()

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = binder.onFrame()
                }
            }
        },
        onReset = { binder.release() },
    )
    DisposableEffect(binder) {
        onDispose { binder.release() }
    }
}

/**
 * Owns the [Surface] created on top of a [SurfaceTexture]. A Surface is a *reference* to the producer
 * side, so it has to outlive every frame mpv draws into it and be released only after
 * [PlayerViewModel.onMpvSurfaceDestroyed] has made libmpv drop the window.
 */
private class MpvTextureBinder(private val vm: PlayerViewModel) {

    private var surface: Surface? = null
    private var frameCount = 0

    fun onAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        release()
        // Buffer and window geometry are both the *measured view*, never a hardcoded 1080p: a buffer
        // smaller than the view (or a view mpv was not told about) is what turns into side bars.
        val bufferWidth = width.coerceAtLeast(1)
        val bufferHeight = height.coerceAtLeast(1)
        texture.setDefaultBufferSize(bufferWidth, bufferHeight)
        val created = Surface(texture)
        surface = created
        frameCount = 0
        WbLog.warn("Player", "libmpv view 尺寸=" + bufferWidth + "x" + bufferHeight + "（无内边距）")
        WbLog.warn(
            "Player",
            "libmpv surface mode=" + MPV_SURFACE_MODE_TEXTURE + " size=" + width + "x" + height +
                " isValid=" + created.isValid +
                " zOrder=" + zOrderText(MPV_SURFACE_MODE_TEXTURE) +
                " callback=surfaceTextureAvailable" +
                " buffer=" + bufferWidth + "x" + bufferHeight +
                " source=const(" + MPV_SURFACE_MODE + ")",
        )
        // Geometry first: libmpv reads `android-surface-size` as an option, i.e. only before init().
        // 交给上层的仍是**视图量出来的**宽高（不 clamp 成 1）：0x0 必须能传到判定里，摊平成 1x1
        // 就又把"窗口还没量出来"伪装成了"窗口是 1x1"。
        vm.onMpvSurfaceCreated(
            created,
            width.coerceAtLeast(0),
            height.coerceAtLeast(0),
            texture = true,
            fromView = width > 0 && height > 0,
        )
    }

    fun onSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        val bufferWidth = width.coerceAtLeast(1)
        val bufferHeight = height.coerceAtLeast(1)
        texture.setDefaultBufferSize(bufferWidth, bufferHeight)
        WbLog.warn(
            "Player",
            "libmpv surface mode=" + MPV_SURFACE_MODE_TEXTURE + " size=" + width + "x" + height +
                " isValid=" + (surface?.isValid == true) +
                " zOrder=" + zOrderText(MPV_SURFACE_MODE_TEXTURE) +
                " callback=surfaceTextureSizeChanged buffer=" + bufferWidth + "x" + bufferHeight,
        )
        // The live handle has to hear about it too, otherwise mpv keeps scaling for the old rectangle
        // and the picture stays letterboxed inside a window it no longer occupies. 起播阶段它还是
        // "0 尺寸那次没绑定"的重试入口，所以尺寸同样按视图原值传（见 onMpvSurfaceSizeChanged）。
        vm.onMpvSurfaceSizeChanged(width.coerceAtLeast(0), height.coerceAtLeast(0))
    }

    /** Proof from the view side that frames really are reaching the window composition. */
    fun onFrame() {
        frameCount++
        // 这条证据同时交给 ViewModel：它和 mpv 自己那条 vo-configured 是两条独立通道，加载层的幂等
        // 收敛（LoadingConvergence）读的就是"任一条成立"。
        vm.onMpvTextureFrame()
        if (frameCount == 1 || frameCount % TEXTURE_FRAME_LOG_EVERY == 0) {
            WbLog.warn("Player", "libmpv texture 已收到第 " + frameCount + " 帧（TextureView 侧确认画面在合成）")
        }
    }

    /** Returns true: the framework may release the SurfaceTexture once the Surface on top is gone. */
    fun release(): Boolean {
        val current = surface ?: return true
        surface = null
        vm.onMpvSurfaceDestroyed()
        runCatching { current.release() }
        WbLog.warn("Player", "libmpv surface mode=" + MPV_SURFACE_MODE_TEXTURE + " callback=release（已解除并释放 Surface）")
        return true
    }
}

/**
 * Semi-transparent text block with libmpv's live state. A screencap cannot capture the video layer,
 * so these lines are the on-screen counterpart of the `Player`/`MpvNative` logcat evidence: plan id,
 * vo/vo-configured, video-out-params, hwdec-current, vid/sid and the newest forwarded native line.
 * Refreshed once per second; the values only change on a reconfig, so a faster tick is pure churn.
 */
@Composable
private fun MpvDebugOverlay(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    var lines by remember(vm) { mutableStateOf(vm.mpvDebugLines()) }
    LaunchedEffect(vm) {
        while (true) {
            lines = vm.mpvDebugLines()
            delay(DEBUG_OVERLAY_REFRESH_MS)
        }
    }
    if (lines.isEmpty()) return
    Box(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(
            text = lines.joinToString("\n"),
            style = WbType.Caption,
            color = Color.White,
        )
    }
}

/**
 * libmpv reads `wid` exactly once, while it is being initialised, and then draws into whatever buffer
 * the Surface's producer opened — so a Surface whose buffer is still 0x0 (or smaller than the video)
 * gives a black picture with perfectly fine audio. The buffer size is therefore pinned *before* the
 * Surface is handed over (`SurfaceHolder.setFixedSize`, the only public way to size it: `Surface`
 * itself exposes no buffer-size call), and a Surface that is not valid yet is skipped instead of being
 * handed over anyway — the next `surfaceChanged` retries.
 */
private fun attachMpvSurface(
    vm: PlayerViewModel,
    context: Context,
    holder: SurfaceHolder,
    width: Int,
    height: Int,
) {
    val surface = holder.surface
    if (surface == null || !surface.isValid) {
        WbLog.warn("Player", "SurfaceView 的 Surface 还未 valid（isValid=false），等下一次回调再交给 libmpv")
        return
    }
    // The size the SurfaceView was already laid out at is the best base: pinning that is a no-op
    // (no needless surface teardown), while a 0x0 or stale buffer is still repaired here.
    val frame = holder.surfaceFrame
    val frameWidth = frame?.width() ?: 0
    val frameHeight = frame?.height() ?: 0
    val metrics = context.resources.displayMetrics
    val bufferWidth = when {
        width > 0 -> width
        frameWidth > 0 -> frameWidth
        else -> metrics.widthPixels
    }
    val bufferHeight = when {
        height > 0 -> height
        frameHeight > 0 -> frameHeight
        else -> metrics.heightPixels
    }
    // 这个尺寸是"量出来的"还是"退回屏幕尺寸"的：init 前那行日志的"来源"要能分辨，所以一路传下去。
    val fromView = (width > 0 || frameWidth > 0) && (height > 0 || frameHeight > 0)
    if (bufferWidth > 0 && bufferHeight > 0) {
        runCatching { /* surface buffer follows the view size; forcing setFixedSize broke rendering */ }
        WbLog.warn(
            "Player",
            "SurfaceView attach 前已固定 buffer 尺寸 " + bufferWidth + "x" + bufferHeight +
                "（来源=" + (if (fromView) "view" else "fallback") + "）",
        )
        WbLog.warn("Player", "libmpv view 尺寸=" + bufferWidth + "x" + bufferHeight + "（无内边距）")
    }
    vm.onMpvSurfaceCreated(surface, bufferWidth, bufferHeight, fromView = fromView)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
