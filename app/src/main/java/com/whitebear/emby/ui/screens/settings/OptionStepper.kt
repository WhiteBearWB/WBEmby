package com.whitebear.emby.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbColorSpec
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/** 轨道高度 / 格间缝 / 格子圆角：与 [OptionSlider] 的滑块轨道同一套尺寸，两行并排看是一族。 */
private val StepperTrackHeight = 44.dp
private val StepperCellGap = 4.dp
private val StepperCellShape = RoundedCornerShape(12.dp)

/** 行标题与 [OptionSlider] 完全一致（比正文更大的半粗标题）。 */
private val StepperTitleStyle = WbType.Section.copy(fontWeight = FontWeight.SemiBold)

/** 中间那一格（当前值）的文案：和滑块的拇指块同一档字号。 */
private val StepperValueTextStyle = WbType.BodySmall.copy(
    fontSize = 14.sp,
    fontWeight = FontWeight.SemiBold,
)

/** 两侧的 − / ＋ 标记。 */
private val StepperArrowStyle = WbType.BodySmall.copy(
    fontSize = 18.sp,
    fontWeight = FontWeight.SemiBold,
)

/**
 * 把任意值对齐到 [range] 上"以 [step] 为一格"的那条梯子（越界先夹回端点）。
 *
 * 为什么需要它：音频延迟这类值域有 101 档、倍速有 51 档，列表式分段滑块会被挤成一片点阵，
 * 所以这几项改用 [OptionStepper]。但存储里的历史值不一定正好落在梯子上（播放器面板也会写同一个键），
 * 于是显示与步进都先对齐一次 —— 界面上出现的永远是**会真正落盘的那个值**。
 */
internal fun stepperAlign(value: Int, range: IntRange, step: Int): Int {
    val size = if (step > 0) step else 1
    val clamped = value.coerceIn(range.first, range.last)
    val snapped = range.first + ((clamped - range.first + size / 2) / size) * size
    return snapped.coerceIn(range.first, range.last)
}

/**
 * 设置页的数值步进行：同一张卡片、同一条 44dp 轨道，但轨道是「− 当前值 ＋」三格。
 *
 * 交互与 [OptionSlider] 一致：
 *  - 左右键按 [step] 走一格（按住方向的 key repeat 逐次触发，到头停住、不循环）；
 *  - OK / 点击加一格；
 *  - 值真的变了才回调 [onChange]：组合期、获得焦点、以及到头继续按都不会漏出一次写入。
 *
 * @param value 当前值（会被 [stepperAlign] 对齐后显示）
 * @param range 允许的值域（端点即到头）
 * @param step 一次走多少
 * @param valueText 值的显示文案（默认就是数字本身）
 */
@Composable
fun OptionStepper(
    title: String,
    value: Int,
    range: IntRange,
    step: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueText: (Int) -> String = { it.toString() },
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val rowBg = wbSoftSurface(focused, idle = WbSoftFill, focusedColor = WbSoftFillFocused)
    val shown = stepperAlign(value, range, step)

    // 换值只发生在长生命周期的键回调里，用 rememberUpdatedState 读最新档，避免闭包拿到过期值。
    val latestShown by rememberUpdatedState(shown)
    val latestOnChange by rememberUpdatedState(onChange)

    val stepRef = rememberUpdatedState<(Int) -> Unit> { delta ->
        val next = stepperAlign(latestShown + delta * step, range, step)
        if (next != latestShown) latestOnChange(next)
    }

    Column(
        modifier = modifier
            // 3dp 余量：焦点态放大 + 2dp 描边不会被滚动视口 / 行容器裁掉（与 OptionSlider 同一条理由）。
            .then(FocusScaleSlack)
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionRight -> {
                        stepRef.value(1)
                        true
                    }

                    Key.DirectionLeft -> {
                        stepRef.value(-1)
                        true
                    }

                    else -> false
                }
            }
            .wbClickable { stepRef.value(1) }
            // 与 [OptionSlider] 同一个焦点框：两行并排看，焦点态必须是同一个样子。
            // 框排在缩放图层之前，缩放仍在 clip 之外：测量节点要在缩放层外面，
            // 而放大后的圆角填充与描边也不能被自己的 clip(shape) 切掉。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused, WB_SOFT_FOCUS_SCALE)
            .clip(shape)
            .background(rowBg)
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
    ) {
        Text(title, style = StepperTitleStyle, color = WbColor.TextPrimary)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = WbSoftCaption, color = WbColor.TextSecondary)
        }
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth().height(StepperTrackHeight),
            horizontalArrangement = Arrangement.spacedBy(StepperCellGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepperArrow("−", Modifier.weight(1f))
            // 中间格 = 当前值的选中面：白底黑字（焦点态白 92%），与滑块拇指块同一条规则。
            val valueFill by animateColorAsState(
                targetValue = if (focused) WbSoftSelectedFillFocused else WbSoftSelectedFill,
                animationSpec = wbColorSpec(),
                label = "optionStepperValueFill",
            )
            Box(
                Modifier
                    .weight(1.7f)
                    .fillMaxHeight()
                    .clip(StepperCellShape)
                    .background(valueFill)
                    .border(1.dp, Color.White.copy(alpha = 0.28f), StepperCellShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    valueText(shown),
                    style = StepperValueTextStyle,
                    color = WbSoftOnSelected,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StepperArrow("＋", Modifier.weight(1f))
        }
    }
}

/** 轨道两侧的 − / ＋ 格：非当前档的低对比色（[WbSoftTint] 底 + 次要色文字）。 */
@Composable
private fun StepperArrow(symbol: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxHeight()
            .clip(StepperCellShape)
            .background(WbSoftTint),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            symbol,
            style = StepperArrowStyle,
            color = WbColor.TextSecondary.copy(alpha = 0.75f),
            maxLines = 1,
        )
    }
}
