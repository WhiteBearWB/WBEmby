package com.whitebear.emby.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftFillFocused
import com.whitebear.emby.ui.components.WbSoftOnSelected
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.WbSoftRowPadH
import com.whitebear.emby.ui.components.WbSoftRowPadV
import com.whitebear.emby.ui.components.WbSoftSelectedFill
import com.whitebear.emby.ui.components.WbSoftSelectedFillFocused
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbColorSpec
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/** 滑块轨道（= 拇指块）高度。 */
private val SliderTrackHeight = 44.dp

/** 分段的档与档之间的缝。 */
private val SliderSegmentGap = 4.dp

private val SliderCellShape = RoundedCornerShape(12.dp)

/** 行标题：比正文更大更粗（苹果化）。 */
private val SliderTitleStyle = WbType.Section.copy(fontWeight = FontWeight.SemiBold)

/** 拇指块里的当前档文案。 */
private val SliderThumbTextStyle = WbType.BodySmall.copy(
    fontSize = 14.sp,
    fontWeight = FontWeight.SemiBold,
)

/** 非当前档的低透明度文案。 */
private val SliderIdleTextStyle = WbType.BodySmall.copy(fontSize = 12.sp)

/**
 * 换档来源的标签，只用于诊断日志。
 *
 * 有它，「引擎偏好写入」那一行才能说清是**哪一次交互**真的改了引擎（方向键 / 拖动 / OK），
 * 而不是只有一句"用户选过"。
 */
private const val TRIGGER_KEY_LEFT = "方向键左"
private const val TRIGGER_KEY_RIGHT = "方向键右"
private const val TRIGGER_DRAG_LEFT = "拖动左"
private const val TRIGGER_DRAG_RIGHT = "拖动右"
private const val TRIGGER_CLICK = "点击/OK"

/**
 * 设置页通用选项滑块：整行一个 ≥64dp 的大滑块。
 *
 * 形态：标题/说明 + 分段轨道，每档一格；当前档位有一个圆角拇指块
 * （[animateDpAsState] + spring，约 230ms 落位）平滑滑到对应格子，
 * 拇指块内居中显示当前档文案，其余档位以低透明度文字留在各自格子里。
 *
 * 交互：
 *  - 左右键逐档切换（遥控器 key repeat 的连续 KeyDown 也会逐次触发，spring 会平滑改向）；
 *  - OK / 触摸点击循环到下一档；
 *  - 触摸横向拖动，累计超过半格即切一档（[detectHorizontalDragGestures]）。
 *
 * [onChange] 的契约：**只有 [current] 对应的档位真的变了才回调**。组合期、获得焦点、以及
 * "已经到头还继续按"都不产生回调 —— 调用方可以据此把一次回调当成一次用户的真实选择。
 *
 * @param options 档位列表：持久化值 → 显示文案，顺序即左→右。
 * @param current 当前生效值；不在列表里时按第一档处理。
 * @param onChange 档位真的变了之后立即回调，调用方负责持久化。
 * @param onInteraction 可选：回调 [onChange] **之前**同步告知是哪一次交互换的档（只给诊断日志用）。
 */
@Composable
fun <T> OptionSlider(
    title: String,
    options: List<Pair<T, String>>,
    current: T,
    onChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    focusRequester: FocusRequester? = null,
    onInteraction: ((String) -> Unit)? = null,
) {
    if (options.isEmpty()) return

    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val rowBg = wbSoftSurface(focused, idle = WbSoftFill, focusedColor = WbSoftFillFocused)
    val index = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
    val animations = LocalUiAnimations.current

    // 键 repeat / 拖动都发生在长生命周期的闭包里，用 rememberUpdatedState 读最新档位，
    // 避免闭包持有首次组合时的过期 index。
    val latestIndex by rememberUpdatedState(index)
    val latestOnChange by rememberUpdatedState(onChange)
    val latestOptions by rememberUpdatedState(options)
    val latestInteraction by rememberUpdatedState(onInteraction)

    // 换档的**唯一**出口：档位没变就什么都不做。
    //
    // 这条判据是设置页"写入只能来自用户的真实选择"的地基：组合期、焦点变化、以及已经在末档
    // 还继续按方向键（键 repeat 很容易多按一次）都不会漏出一次 onChange。三种交互（方向键 /
    // 拖动 / 点击）都从这里走，所以任何一个档位都不可能被"空动作"写盘。
    val stepRef = rememberUpdatedState<(Int, String) -> Unit> { delta, trigger ->
        val next = (latestIndex + delta).coerceIn(0, latestOptions.lastIndex)
        if (next != latestIndex) {
            latestInteraction?.invoke(trigger)
            latestOnChange(latestOptions[next].first)
        }
    }

    // 点击 / OK：循环到下一档（布尔项就是开关）。同样先判"变了没有"——只有单档的滑块
    // （size == 1）会走到"没变"这一支，此时绝不能再回调一次同值。
    val cycleRef = rememberUpdatedState<(String) -> Unit> { trigger ->
        if (latestOptions.size > 1) {
            latestInteraction?.invoke(trigger)
            latestOnChange(latestOptions[(latestIndex + 1) % latestOptions.size].first)
        }
    }

    // 滑块的落位用全站那条 WbMotion.standard（与焦点描边、底色同一组参数）；关掉动画时直接吸附。
    val slideSpec: AnimationSpec<Dp> = if (animations) WbMotion.standardDp else snap()

    Column(
        modifier = modifier
            // 3dp 余量（FocusScaleSlack）：焦点态放大 + 2dp 描边不会被滚动视口 / 行容器裁掉。
            .then(FocusScaleSlack)
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    // 到头停住，不循环，避免误触跳过首尾档；按住时 repeat 的 KeyDown 逐次触发。
                    Key.DirectionRight -> {
                        stepRef.value(1, TRIGGER_KEY_RIGHT)
                        true
                    }

                    Key.DirectionLeft -> {
                        stepRef.value(-1, TRIGGER_KEY_LEFT)
                        true
                    }

                    // OK / 确定交给 wbClickable 的 clickable 语义 → 循环到下一档。
                    else -> false
                }
            }
            .wbClickable { cycleRef.value(TRIGGER_CLICK) }
            // 焦点态 = 提亮（rowBg 8% → 14%）+ 全站统一的那一圈玻璃框。
            // 框排在缩放图层之前（测量节点要在缩放层外面），缩放仍在 clip 之外，
            // 圆角填充与描边不会被自己的 clip 切掉（用户第 2 条）。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused, WB_SOFT_FOCUS_SCALE)
            .clip(shape)
            .background(rowBg)
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
    ) {
        Text(title, style = SliderTitleStyle, color = WbColor.TextPrimary)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = WbSoftCaption, color = WbColor.TextSecondary)
        }
        Spacer(Modifier.height(10.dp))

        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(SliderTrackHeight)
                .pointerInput(options.size) {
                    var dragged = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = { dragged = 0f },
                        onDragCancel = { dragged = 0f },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragged += dragAmount
                            val half = size.width.toFloat() / options.size / 2f
                            while (dragged >= half) {
                                dragged -= half * 2f
                                stepRef.value(1, TRIGGER_DRAG_RIGHT)
                            }
                            while (dragged <= -half) {
                                dragged += half * 2f
                                stepRef.value(-1, TRIGGER_DRAG_LEFT)
                            }
                        },
                    )
                },
        ) {
            val count = options.size
            val gap = SliderSegmentGap
            val cell = (maxWidth - gap * (count - 1)) / count
            val thumbOffset by animateDpAsState(
                targetValue = (cell + gap) * index,
                animationSpec = slideSpec,
                label = "optionSliderThumb",
            )

            // 分段轨道：每档一格，低透明度文字留在自己的格子里。
            Row(
                Modifier.fillMaxWidth().fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                options.forEachIndexed { i, option ->
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(SliderCellShape)
                            .background(WbSoftTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (i != index) {
                            Text(
                                option.second,
                                style = SliderIdleTextStyle,
                                color = WbColor.TextSecondary.copy(alpha = 0.55f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // 拇指块 = 当前档的选中面：白底黑字（焦点态白 92%），和播放选项 / 按钮同一套规则。
            val thumbFill by animateColorAsState(
                targetValue = if (focused) WbSoftSelectedFillFocused else WbSoftSelectedFill,
                animationSpec = wbColorSpec(),
                label = "optionSliderThumbFill",
            )
            Box(
                Modifier
                    .offset(x = thumbOffset)
                    .width(cell)
                    .fillMaxHeight()
                    .clip(SliderCellShape)
                    .background(thumbFill)
                    .border(1.dp, Color.White.copy(alpha = 0.28f), SliderCellShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    options[index].second,
                    style = SliderThumbTextStyle,
                    color = WbSoftOnSelected,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
