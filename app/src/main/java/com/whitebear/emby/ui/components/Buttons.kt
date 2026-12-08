package com.whitebear.emby.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/**
 * 主按钮 / 次按钮，自绘焦点态，不依赖 Material ripple。
 *
 * 焦点视觉全站只有一套：[wbFocusableFrame]（FocusFrame.kt 的玻璃框）。
 *  - 主按钮（[primary]）：白底黑字（[wbPrimaryButtonFill] / [wbPrimaryButtonForeground]）+ 统一焦点框 + 1.01 缩放；
 *  - 次按钮：8% → 14% 半透明白叠加 + 同一个统一焦点框，同样 1.01。
 */
@Composable
fun FocusableButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    // 焦点框的身份：跨重组稳定，控件被回收时 DisposableEffect 顺手 clear。
    val focusKey = remember { Any() }
    // 焦点底色已经由 wbSoftSurface 做过 8%→14% 过渡，这里只决定是不是白底选中面。
    val softBg = wbSoftSurface(focused)
    // 白底那一类走纯函数（单测断言过它仍是 Color.White），灰底那一类维持 8% → 14% 的叠加过渡。
    val bg = when {
        primary -> wbPrimaryButtonFill(enabled, focused)
        enabled -> softBg
        else -> WbSoftTint
    }
    val fg = when {
        primary -> wbPrimaryButtonForeground(enabled)
        enabled -> WbColor.TextPrimary
        else -> WbColor.TextTertiary
    }
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused && enabled
                onFocusChanged(it.isFocused)
            }
            .then(if (enabled) Modifier.wbClickable(onClick) else Modifier)
            // 统一焦点框：白底主按钮的「白底黑字」语义原样保留，外面那一圈换成
            // FocusFrame.kt 的玻璃框（共享框可用就上报，不可用就在本控件上画同一圈）。
            // 必须排在缩放图层**之前**：测量节点要在缩放层外面，否则框整体偏左上。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_FOCUS_SCALE, focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(bg)
            // 内描边：白底按钮上本来就看不出（白叠白），灰底 / 半透明底上补一条 1dp 白 12% 的轮廓。
            .wbSoftHairline(shape)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(text, style = WbType.Button, color = fg)
    }
}

/** 排序/筛选 chip；选中态常亮白底黑字，未选中 8% / 14% 白叠层，焦点态白描边。 */
@Composable
fun FocusableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val softBg = wbSoftSurface(focused)
    val bg = when {
        selected && focused -> WbSoftSelectedFillFocused
        selected -> WbSoftSelectedFill
        else -> softBg
    }
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // 胶囊按控件高度自动取圆角（pill = true），与卡片走同一个焦点框实现；挂在缩放图层之前。
            .wbFocusableFrame(focusKey, pill = true, scale = WB_FOCUS_SCALE, focused = focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(bg)
            .wbSoftHairline(shape)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = WbType.BodySmall,
            color = when {
                selected -> WbSoftOnSelected
                focused -> WbColor.TextPrimary
                else -> WbColor.TextSecondary
            },
        )
    }
}

/**
 * 设置页开关行（列表行）：整行可聚焦，OK 键切换。
 *
 * 焦点态是 C 方案的第二类（和卡片同一套），不再是 2dp 贴边环：
 *  - 放大到 [WbMotion.FocusScaleUp]（1.05，[WbMotion.focusSpring]，可中断）；
 *  - 提亮：叠白 4%（[wbCardFocusOverlay]）；
 *  - 内描边：1dp，12% → 18%。
 *
 * 底色因此改成**恒定** [WbSoftFill]（8%）—— 以前焦点时它自己会从 8% 爬到 14%，再叠提亮就成了 18%，
 * 比设计目标亮一倍。现在提亮只有一个来源（叠层），常态 8% + 焦点 4% = 12%。
 */
@Composable
fun FocusableToggle(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable { onToggle(!checked) }
            .wbCardFocusScale(focused)
            .wbPressScale()
            .clip(shape)
            .background(WbSoftFill)
            .wbCardFocusOverlay(focused, shape)
            // 行内边距走 token（22 / 16dp）：字号变大后行自己长高，不写死高度。
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = WbType.Body, color = WbColor.TextPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = WbType.Caption, color = WbColor.TextSecondary)
            }
        }
        ToggleTrack(checked)
    }
}

@Composable
private fun ToggleTrack(checked: Boolean) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) WbSoftSelectedFill else WbColor.Surface3,
        animationSpec = wbColorSpec(),
        label = "track",
    )
    Box(
        Modifier
            .width(48.dp)
            .height(26.dp)
            .clip(RoundedCornerShape(50))
            .background(trackColor),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .padding(horizontal = 3.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(if (checked) WbSoftOnSelected else WbColor.TextTertiary),
        )
    }
}
