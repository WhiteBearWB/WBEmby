package com.whitebear.emby.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.whitebear.emby.ui.theme.LocalPosterScale
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// --------------------------------------------------------------- 浮层通用：动效 / 在场状态 / 条目焦点态

/**
 * 浮层的进场退场：确认框 / 长按气泡 / 播放选项 / 设置面板共用 [WbOverlayMotion] 那一组数字，
 * 这里把它们组装成 AnimatedVisibility 要的 enter / exit。
 *
 * 遮罩与面板分成两套，是因为遮罩是**满屏**的一层：只要它跟着平移 12dp，屏幕边上就会来回露一条缝。
 * 所以遮罩只淡、12dp 上浮只作用在面板本体上。
 */

/** 浮层遮罩进场：只淡入（[WbMotion.panelEnter]，320ms 缓出立方）。 */
@Composable
internal fun overlayScrimEnter(): EnterTransition =
    fadeIn(animationSpec = wbMotionSpec(WbMotion.panelEnter))

/** 浮层遮罩退场：只淡出（[WbMotion.panelExit]，220ms 缓入立方）。 */
@Composable
internal fun overlayScrimExit(): ExitTransition =
    fadeOut(animationSpec = wbMotionSpec(WbMotion.panelExit))

/** 浮层本体进场：淡入 + 12dp 上浮，与遮罩同一条曲线（[WbMotion.panelEnter]）。 */
@Composable
internal fun overlayEnter(): EnterTransition {
    val liftPx = with(LocalDensity.current) { WbOverlayMotion.lift.roundToPx() }
    return fadeIn(animationSpec = wbMotionSpec(WbMotion.panelEnter)) +
        slideInVertically(
            animationSpec = wbMotionSlideSpec(tween(WbMotion.panelEnterMs, easing = WbEaseOutCubic)),
        ) { liftPx }
}

/** 浮层本体退场：淡出 + 落回 12dp —— 进场的严格逆放（[WbMotion.panelExit]）。 */
@Composable
internal fun overlayExit(): ExitTransition {
    val liftPx = with(LocalDensity.current) { WbOverlayMotion.lift.roundToPx() }
    return fadeOut(animationSpec = wbMotionSpec(WbMotion.panelExit)) +
        slideOutVertically(
            animationSpec = wbMotionSlideSpec(tween(WbMotion.panelExitMs, easing = WbEaseInCubic)),
        ) { liftPx }
}

/** 退场 tween 走完之后再多留一帧：回调不能抢在最后一帧上屏之前。 */
private const val OverlayExitFrameGraceMs = 16L

/**
 * 浮层的「在场」状态。
 *
 * 为什么需要它：调用方（ui/screens 里）是 `if (open) 浮层(...)` 那样把整个浮层摘掉的，浮层自己
 * 没机会在「被摘掉之后」再演一次退场。所以退场必须由浮层**先**演完、再把动作交回调用方：
 * [dismiss] 把 [visible] 翻 false（AnimatedVisibility 开始演 exit），等 [WbOverlayMotion.exitMs]
 * 过去才执行回调，那边这时才拿掉浮层——于是 220ms 的退场真的看得见。
 *
 * 关掉 UI 动画（[LocalUiAnimations] = false）时不等待：退场是 snap，再 delay 只会让操作变钝。
 */
@Stable
internal class OverlayPresence internal constructor(
    private val scope: CoroutineScope,
    private val holdMs: Long,
) {
    var visible by mutableStateOf(true)
        private set

    private var closing by mutableStateOf(false)

    /** 退场演完再执行 [then]；同一次关闭里重复调用只认第一次（连按 OK 不会触发两次）。 */
    fun dismiss(then: () -> Unit) {
        if (closing) return
        closing = true
        visible = false
        scope.launch {
            if (holdMs > 0L) delay(holdMs)
            then()
        }
    }
}

/** 取一个浮层的在场状态：第一帧就在「进场中」，由 AnimatedVisibility 的 enter 演。 */
@Composable
internal fun rememberOverlayPresence(): OverlayPresence {
    val scope = rememberCoroutineScope()
    val motionOn = LocalUiAnimations.current
    return remember(scope, motionOn) {
        OverlayPresence(
            scope = scope,
            holdMs = if (motionOn) WbOverlayMotion.exitMs.toLong() + OverlayExitFrameGraceMs else 0L,
        )
    }
}

/** 面板内条目：常态白 6%、焦点白 14%（焦点只差这一档填充，不再叠外扩环）。 */
internal val WbPanelItemFill = Color.White.copy(alpha = 0.06f)
internal val WbPanelItemFillFocused = Color.White.copy(alpha = 0.14f)

/** 面板内条目的焦点内描边：白 18%（比面板自己的白 12% 提一档，才看得出「选中的是这一项」）。 */
internal const val WB_PANEL_ITEM_HAIRLINE_ALPHA = 0.18f

/**
 * 面板内条目的焦点缩放：1.02 / 160ms。
 *
 * 比全站卡片的 1.05 轻、比按钮的 1.01 重：面板里条目挨得近（气泡菜单只有 6dp 内边距），缩放再大
 * 就会顶到旁边的条目或压到面板圆角上；160ms 也比焦点环那条 spring 更短，按一下就走完。
 *
 * TODO(motion): 1.02 / 160ms 待并入 Motion.kt（另一单元正在统一焦点 / 动效组件）。
 */
@Composable
internal fun Modifier.wbPanelItemScale(focused: Boolean): Modifier {
    val scale by animateFloatAsState(
        targetValue = if (focused) WbOverlayMotion.itemScale else 1f,
        animationSpec = wbMotionSpec(tween(WbOverlayMotion.itemMs, easing = FastOutSlowInEasing)),
        label = "wbPanelItemScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * 面板内条目的焦点内描边：1dp 白 18%，160ms 淡入淡出，**不画外扩环**。
 *
 * 外扩环（[wbSoftFocusRingOutside]）是给「白底黑字」的主按钮用的：它在控件外再留 3dp 暗缝，
 * 面板条目贴着面板内边距时那道缝会被面板自己的圆角切掉半截。所以面板条目只用
 * 「填充阶梯 + 内描边 + 1.02 缩放」三样把焦点说清。
 *
 * 几何直接复用 [wbHairlineGeometry]（与 [wbSoftHairline] 同一套：整条线落在内侧、圆角同心），
 * 这里只是换掉颜色与亮度。
 */
@Composable
internal fun Modifier.wbPanelItemHairline(shape: RoundedCornerShape, focused: Boolean): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (focused) WB_PANEL_ITEM_HAIRLINE_ALPHA else 0f,
        animationSpec = wbMotionSpec(tween(WbOverlayMotion.itemMs, easing = FastOutSlowInEasing)),
        label = "wbPanelItemHairline",
    )
    if (alpha <= 0.01f) return this
    val color = Color.White.copy(alpha = alpha)
    return this.drawBehind {
        if (size.width <= 0f || size.height <= 0f) return@drawBehind
        val geometry = wbHairlineGeometry(size, shape.topStart.toPx(size, this), WbSoftHairline.toPx())
        if (geometry.widthPx <= 0f || geometry.heightPx <= 0f) return@drawBehind
        drawRoundRect(
            color = color,
            topLeft = Offset(geometry.insetPx, geometry.insetPx),
            size = Size(geometry.widthPx, geometry.heightPx),
            cornerRadius = CornerRadius(geometry.cornerPx, geometry.cornerPx),
            style = Stroke(geometry.strokePx),
        )
    }
}

/**
 * 全屏确认面板：深色遮罩 + 居中毛玻璃卡片 + 两个可聚焦按钮。
 * 用于"移除服务器"这类需要二次确认的破坏性操作。
 *
 * 进场 / 退场走 [WbOverlayMotion]（淡入 + 12dp 上浮 320ms；退场 220ms 反向），两个按钮的回调都
 * 由 [OverlayPresence] 兜住：**退场演完才回调**，所以调用方那边拿掉面板时动画已经演过了。
 *
 * @param backdrop 宿主录下来的模糊图（[rememberScreenBackdrop]）。给到就是真毛玻璃（深色基面压在
 *   糊过的画面上）；不给就是改前那块不透明深色面板，见 [overlayGlassFill] 的降级条款。
 *
 * 首页"继续观看"的移除不再用这个面板，改成卡片下方的气泡菜单（见 [ResumeContextMenu]）。
 */
@Composable
fun ConfirmPanel(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    cancelLabel: String = "取消",
    backdrop: ImageBitmap? = null,
) {
    val presence = rememberOverlayPresence()
    val confirmFocus = remember { FocusRequester() }
    var confirmFocused by remember { mutableStateOf(false) }
    RequestInitialFocus(confirmFocus, confirmFocused)
    val shape = RoundedCornerShape(WbSoftPanelCorner)
    Box(
        modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        // 遮罩是满屏层：只淡、不平移（平移会在屏幕边上让出一条 12dp 的缝）。
        AnimatedVisibility(
            visible = presence.visible,
            enter = overlayScrimEnter(),
            exit = overlayScrimExit(),
        ) {
            Box(Modifier.fillMaxSize().background(Color(0xC0000000)))
        }
        AnimatedVisibility(
            visible = presence.visible,
            enter = overlayEnter(),
            exit = overlayExit(),
        ) {
            Column(
                Modifier
                    .width(480.dp)
                    // 浮层 = 面板圆角（24dp）+ 深色基面 + 后方模糊内容 + 白 10% 提亮，
                    // 再加一圈贴内侧的 1dp 白 12% 内描边（有模糊图时基面半透明，透出来的是糊过的画面）。
                    .overlayGlassFill(shape, backdrop)
                    .wbSoftHairline(shape)
                    .padding(horizontal = 26.dp, vertical = 22.dp),
            ) {
                Text(title, style = WbType.Title, color = WbColor.TextPrimary, maxLines = 2)
                Spacer(Modifier.height(10.dp))
                Text(message, style = WbType.BodySmall, color = WbColor.TextSecondary, textAlign = TextAlign.Start)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FocusableButton(
                        text = confirmLabel,
                        onClick = { presence.dismiss(onConfirm) },
                        primary = true,
                        focusRequester = confirmFocus,
                        onFocusChanged = { confirmFocused = it },
                    )
                    FocusableButton(text = cancelLabel, onClick = { presence.dismiss(onCancel) }, primary = false)
                }
            }
        }
    }
}

/** 轻提示药丸，页面自己控制显示时长。 */
@Composable
fun WbToast(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE6202530))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = WbType.BodySmall, color = WbColor.TextPrimary)
    }
}

/** 气泡菜单与卡片之间的缝。 */
private val MenuAnchorGap = 10.dp

/** 气泡菜单的面板内边距：内项圆角要减掉这个数，内项才与面板同心（见 [MenuItemCorner]）。 */
private val MenuPanelPad = 6.dp

/** 气泡菜单内项的圆角 = 面板圆角 − 面板内边距（同心圆角，内项四角不会啃进面板的圆角）。 */
private val MenuItemCorner = WbSoftPanelCorner - MenuPanelPad

/**
 * 菜单宽度：跟着海报尺寸微调，但始终落在 220~260dp（用户第 11 条要求的手掌尺寸）。
 *
 * 夹取必须在 **1080p 基准值**上做、最后再乘屏幕倍率：否则 4K 上 `posterWidth()` 已经
 * 翻倍，先乘 1.9 再夹到 260dp，菜单就永远只有屏宽的 13.5%，看起来比卡片小一大截。
 */
@Composable
@ReadOnlyComposable
fun contextMenuWidth(): Dp =
    uiDp((LocalPosterScale.current.baseWidth * 1.9f).coerceIn(220.dp, 260.dp))

/**
 * 长按卡片弹出的"小气泡菜单"：锚在卡片正下方，只有一个动作 + 一行关闭提示。
 *
 * 交互铁律（用户第 11 条）：
 *  - 长按**只负责弹出菜单**，动作必须在菜单里再按一次 OK/点一次才执行；
 *  - **松手绝不能执行**。菜单抢到焦点时用户手里的 OK 还没松开，那个 KeyUp 会落到菜单项上
 *    （Compose 的 clickable 把 KeyUp 当点击），所以这里吞掉"菜单打开后、还没见过一次全新按下
 *    （repeatCount == 0）之前"的第一个 OK KeyUp。按住的持续时间多长都不影响判定；
 *  - BACK = 关闭菜单，什么都不做。
 *
 * @param label 唯一动作的文案。
 * @param onDismiss 菜单关闭（BACK / 点空白处）。不做任何业务动作。
 * @param onConfirm 用户在菜单里明确按下动作。
 * @param backdrop 宿主录下来的模糊图；给到就是毛玻璃气泡，不给就是改前那块不透明深色气泡
 *   （降级条款见 [overlayGlassFill]）。两个回调都先演完 [WbOverlayMotion.exitMs] 的退场才执行。
 */
@Composable
fun ResumeContextMenu(
    label: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "按 BACK 关闭",
    backdrop: ImageBitmap? = null,
) {
    val presence = rememberOverlayPresence()
    val shape = RoundedCornerShape(WbSoftPanelCorner)
    val itemShape = RoundedCornerShape(MenuItemCorner)
    val gapPx = with(LocalDensity.current) { MenuAnchorGap.roundToPx() }
    val focus = remember { FocusRequester() }
    var itemFocused by remember { mutableStateOf(false) }
    RequestInitialFocus(focus, itemFocused)
    // 菜单打开后是否见过"一次全新的按下"（repeatCount == 0）。没见过就说明用户还没松手，
    // 那个 KeyUp 属于长按本身，必须吞掉——否则"按住弹菜单、松手就执行"的老 bug 会回来。
    var sawFreshKeyDown by remember { mutableStateOf(false) }
    var pendingSwallow by remember { mutableStateOf(true) }
    val positionProvider = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                // 默认贴卡片下沿；底部放不下时翻到卡片上方，避免菜单被屏幕裁掉。
                val below = anchorBounds.bottom + gapPx
                val fitsBelow = below + popupContentSize.height <= windowSize.height
                val y = if (fitsBelow) {
                    below
                } else {
                    (anchorBounds.top - gapPx - popupContentSize.height).coerceAtLeast(0)
                }
                val x = anchorBounds.left
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                return IntOffset(x, y)
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        // 点空白处也是一种"关闭"，同样先把退场演完（见 OverlayPresence）。
        onDismissRequest = { presence.dismiss(onDismiss) },
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visible = presence.visible,
            enter = overlayEnter(),
            exit = overlayExit(),
        ) {
            Column(
                modifier
                    .onPreviewKeyEvent { event ->
                        val isOk = event.key == Key.DirectionCenter ||
                            event.key == Key.Enter ||
                            event.key == Key.NumPadEnter
                        when {
                            // 只认「新按下」（repeatCount == 0）。按住 OK 时平台会持续补发重复 KeyDown，
                            // 那些重复事件必须视为「还是同一次按住」，否则松手就会被当成一次点击执行掉。
                            isOk && event.type == KeyEventType.KeyDown -> {
                                if (event.nativeKeyEvent.repeatCount == 0) sawFreshKeyDown = true
                                false
                            }

                            isOk && event.type == KeyEventType.KeyUp -> {
                                // 菜单打开后还没见过「新按下」→ 这个 KeyUp 是长按松手带过来的，吞掉。
                                val throwAway = pendingSwallow && !sawFreshKeyDown
                                pendingSwallow = false
                                throwAway
                            }

                            (event.key == Key.Back || event.key == Key.Escape) &&
                                event.type == KeyEventType.KeyUp -> {
                                presence.dismiss(onDismiss)
                                true
                            }

                            else -> false
                        }
                    }
                    .width(contextMenuWidth())
                    // 毛玻璃面板：有模糊图 → 半透明基面压着糊过的画面；没有 → 改前那块不透明深色面板。
                    .overlayGlassFill(shape, backdrop)
                    // 原来那道 1dp 白 5% 的分隔线并进内描边：同一个位置、同一个作用，白 12% 更清楚。
                    .wbSoftHairline(shape)
                    .padding(MenuPanelPad),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { itemFocused = it.isFocused }
                        .wbClickable { presence.dismiss(onConfirm) }
                        // 面板内条目：1.02 缩放 + 白 6% → 白 14% 填充 + 1dp 白 18% 内描边，没有外扩环。
                        // 外扩环那 3dp 暗缝在只有 6dp 内边距的气泡里会被面板圆角切掉半截。
                        .wbPanelItemScale(itemFocused)
                        .clip(itemShape)
                        .background(if (itemFocused) WbPanelItemFillFocused else WbPanelItemFill)
                        .wbPanelItemHairline(itemShape, itemFocused)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        label,
                        style = WbType.BodySmall,
                        color = if (itemFocused) WbColor.Danger else WbColor.TextPrimary,
                        maxLines = 1,
                    )
                }
                Text(
                    hint,
                    style = WbType.Caption,
                    color = WbColor.TextTertiary,
                    modifier = Modifier.padding(start = 14.dp, top = 2.dp, bottom = 6.dp),
                )
            }
        }
    }
}
