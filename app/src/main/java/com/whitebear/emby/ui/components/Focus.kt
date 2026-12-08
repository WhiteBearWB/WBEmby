package com.whitebear.emby.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import com.whitebear.emby.ui.theme.LocalUiAnimations
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 焦点放大比例，全库统一（苹果风：只轻微 1.01）。 */
const val WB_FOCUS_SCALE = WB_SOFT_FOCUS_SCALE

/** 遥控器长按 OK 的判定阈值。 */
private const val WB_LONG_PRESS_MS = 550L

/** 连按滚动期间的缩放曲线时长：短到看不出延迟，又长到不是"瞬切"。 */
private const val COMPACT_SCALE_MS = 90

/**
 * 直接缩放到 [target]：spring dampingRatio 0.55 / stiffness 900。
 *
 * 阻尼比压到 0.55（欠阻尼）让卡片"弹"到位、刚度提到 900 让它更快停住：一次焦点切换
 * 能看出轻微回弹，而不是一段匀速放大。全库唯一的缩放插值实现——[wbFocusScale] 与
 * 海报卡的三档缩放都走它，换档时只是换 targetValue，曲线手感完全一致。
 *
 * 只改目标值、不新增动画实例：animateFloatAsState 在途改目标会带着当前速度继续，
 * 所以同一行里连续按 ←/→ 不会重启弹簧、也不会抖动。
 *
 * 关闭动画（[LocalUiAnimations] = false）时：目标值是 1f 就完全不挂 graphicsLayer
 * （与原行为一致），否则直接落到目标值，不做插值。
 *
 * 第三档：[LocalCompactScrollMotion]（按住方向键连续滚动中）为 true 时改走一条 **90ms 的 tween**，
 * 连按时不跑弹簧（两张卡的欠阻尼弹簧互相拉扯就是"按住左右滚有点卡"的成因），但也**不是** `snap()`
 * ——瞬切是"有的地方会跳一下"的直接来源。90ms 只插一个标量、不碰布局，代价可以忽略，手感统一
 * （松手 120ms 内自动回到上面的 spring）。
 */
@Composable
fun Modifier.wbScaleTo(target: Float): Modifier {
    if (!LocalUiAnimations.current) {
        return if (target == 1f) this else this.graphicsLayer {
            scaleX = target
            scaleY = target
        }
    }
    // 按住方向键连续移动期间（[LocalCompactScrollMotion]）：只改目标值、不做插值。
    // 这时焦点可能每帧就换一张卡，两张卡的欠阻尼弹簧互相拉扯，再叠加每条滚动动画就是
    // 用户说的"按住左右滚有点卡"。停手 120ms 内自动恢复 spring，单击的手感一点没变。
    val compact = LocalCompactScrollMotion.current
    val spec: FiniteAnimationSpec<Float> =
        if (compact) {
            tween(durationMillis = COMPACT_SCALE_MS, easing = FastOutSlowInEasing)
        } else {
            spring(dampingRatio = 0.55f, stiffness = 900f)
        }
    val value by animateFloatAsState(
        targetValue = target,
        animationSpec = spec,
        label = "wbFocusScale",
    )
    return this.graphicsLayer {
        scaleX = value
        scaleY = value
    }
}

/** 焦点缩放：聚焦到 [scale]，未聚焦回到 1.00（只有焦点放大）。 */
@Composable
fun Modifier.wbFocusScale(focused: Boolean, scale: Float = WB_FOCUS_SCALE): Modifier =
    this.wbScaleTo(if (focused) scale else 1f)

// 焦点**描边**已经整体搬到 FocusFrame.kt：全站唯一的入口是 Modifier.wbFocusableFrame
// （共享玻璃框 / 单卡退化两条路径共用同一组常量与同一个绘制函数）。这里不再有第二套环。

/**
 * 进页面时请求初始焦点。
 * 首次 composition 期间 requestFocus 可能被焦点系统丢弃，因此在真正拿到焦点之前持续重试，
 * 保证"进页面就有焦点"。
 */
@Composable
fun RequestInitialFocus(
    focusRequester: FocusRequester,
    isFocused: Boolean,
    attempts: Int = 40,
) {
    val focused = rememberUpdatedState(isFocused)
    LaunchedEffect(focusRequester) {
        repeat(attempts) {
            if (focused.value) return@LaunchedEffect
            runCatching { focusRequester.requestFocus() }
            delay(50)
        }
    }
}

/** 无 ripple 的可点击，同时让元素可聚焦并响应遥控器 OK。 */
@Composable
fun Modifier.wbClickable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return this.clickable(interactionSource = source, indication = null, onClick = onClick)
}

/**
 * 可点击 + 可长按（触摸长按走 combinedClickable；遥控器长按 OK 走按键 repeatCount）。
 * 长按触发后吞掉随之而来的 OK KeyUp，避免"长按顺带触发一次点击"。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.wbCombinedClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    val source = remember { MutableInteractionSource() }
    if (onLongClick == null) {
        return this.clickable(interactionSource = source, indication = null, onClick = onClick)
    }
    val scope = rememberCoroutineScope()
    var longJob by remember { mutableStateOf<Job?>(null) }
    var swallowClick by remember { mutableStateOf(false) }
    return this
        .onFocusChanged {
            if (!it.isFocused) {
                longJob?.cancel()
                longJob = null
                swallowClick = false
            }
        }
        .onPreviewKeyEvent { event ->
            val isOk = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
            if (!isOk) return@onPreviewKeyEvent false
            when (event.type) {
                // 按住 OK 超过阈值即视为长按；按住期间的重复 KeyDown 不会重复起计时器。
                KeyEventType.KeyDown -> {
                    if (longJob == null && !swallowClick) {
                        longJob = scope.launch {
                            delay(WB_LONG_PRESS_MS)
                            swallowClick = true
                            longJob = null
                            onLongClick()
                        }
                    }
                    false
                }

                KeyEventType.KeyUp -> {
                    longJob?.cancel()
                    longJob = null
                    false
                }

                else -> false
            }
        }
        .combinedClickable(
            interactionSource = source,
            indication = null,
            onClick = {
                if (swallowClick) swallowClick = false else onClick()
            },
            onLongClick = onLongClick,
        )
}

/**
 * Press feedback + release commit — "按下有反馈，松手才触发".
 *
 * While the key (or the finger) is held the element dips to [pressScale]; the dip is a spring
 * ([WbMotion.snappy]) so it springs back on release. The action fires when the press *ends*, never
 * when it starts: a held OK cannot repeat-toggle, and on touch a release outside the element cancels
 * instead of firing.
 *
 *  - Remote: `DirectionCenter / Enter / NumPadEnter` KeyDown -> pressed, KeyUp -> released + [onClick].
 *    A repeated KeyDown while held (`nativeKeyEvent.repeatCount > 0`) only keeps the dip alive; it is
 *    the same press, not a new one.
 *  - Touch: `detectTapGestures` press/release, same rule — the tap is the commit.
 *
 * Both key phases are *consumed*, which is what stops an outer `clickable` from firing a second time
 * for the same key: never put [wbPressable] and [wbClickable] on the same element.
 *
 * [scale] is the resting scale the call site wants (e.g. the focused 1.10). It rides on top of any
 * outer scale layer, so an element that already applies its own focus scale leaves this at 1f instead
 * of squaring both.
 */
@Composable
fun Modifier.wbPressable(
    scale: Float = 1f,
    pressScale: Float = 0.96f,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val currentOnClick by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) pressed = false }
    val dip by wbAnimate(
        target = if (enabled && pressed) pressScale else scale,
        spec = WbMotion.snappy,
    )
    return this
        .graphicsLayer {
            scaleX = dip
            scaleY = dip
        }
        .onFocusChanged { if (!it.isFocused) pressed = false }
        .onPreviewKeyEvent { event ->
            if (!enabled) return@onPreviewKeyEvent false
            val activate = event.key == Key.DirectionCenter ||
                event.key == Key.Enter ||
                event.key == Key.NumPadEnter
            if (!activate) return@onPreviewKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (event.nativeKeyEvent.repeatCount == 0) pressed = true
                    true
                }

                KeyEventType.KeyUp -> {
                    val wasPressed = pressed
                    pressed = false
                    // Release commits, but only a release that this element actually saw go down.
                    if (wasPressed) currentOnClick()
                    true
                }

                else -> false
            }
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectTapGestures(
                onPress = {
                    pressed = true
                    try {
                        tryAwaitRelease()
                    } finally {
                        pressed = false
                    }
                },
                onTap = { currentOnClick() },
            )
        }
}
