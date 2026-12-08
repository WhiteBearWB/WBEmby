package com.whitebear.emby.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.delay

/**
 * 遥控器优先的输入框：
 * - 本体是可聚焦的自绘行，D-pad 输入走 [OnScreenKeyboard]，不会弹系统 IME 遮住界面；
 * - 在该行上按 OK 才装载真实的 BasicTextField 并把焦点交给它，唤起系统 IME —— 触屏 / 实体键盘输入依然可用；
 * - 不在"输入法模式"时树里没有文本域，因此不可能出现 IME 抢焦点。
 */
@Composable
fun WbTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    mask: Boolean = false,
    height: Dp = 52.dp,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val shape = RoundedCornerShape(10.dp)
    val imeFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    // 统一焦点框的身份（跨重组稳定）。
    val focusKey = remember { Any() }
    var imeActive by remember { mutableStateOf(false) }
    var imeHadFocus by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = if (focused || imeActive) WbColor.Surface3 else WbColor.Surface2,
        animationSpec = wbColorSpec(),
        label = "fieldBg",
    )
    Column(modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            Text(label, style = WbType.Caption, color = WbColor.TextTertiary, modifier = Modifier.padding(bottom = 6.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .focusRequester(rowFocus)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                }
                .wbClickable { imeActive = true }
                // 统一焦点框；缩放值必须与 wbFocusScale 用同一个数（框要贴住放大后的控件），
                // 并且排在缩放图层之前（测量节点要落在缩放层外面）。
                .wbFocusableFrame(focusKey, 10.dp, 1.01f, focused)
                .wbFocusScale(focused, scale = 1.01f)
                .clip(shape)
                .background(bg)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val shown = if (mask) "●".repeat(value.length) else value
            Text(
                text = shown.ifEmpty { placeholder },
                style = WbType.Body,
                color = if (shown.isEmpty()) WbColor.TextTertiary else WbColor.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (imeActive) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = WbType.Body.copy(color = Color.Transparent),
                cursorBrush = SolidColor(Color.Transparent),
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f)
                    .focusRequester(imeFocus)
                    .onPreviewKeyEvent { event ->
                        // 系统输入法拿着焦点时方向键会被文本域吃掉，按方向键就退回自绘行，避免焦点被锁死。
                        if (event.type == KeyEventType.KeyDown && event.key.isDirectionKey()) {
                            imeActive = false
                            imeHadFocus = false
                            keyboard?.hide()
                            runCatching { rowFocus.requestFocus() }
                            true
                        } else {
                            false
                        }
                    }
                    .onFocusChanged { state ->
                        // 首次 composition 会先回调 isFocused=false，必须等真正拿到过焦点后再判断失焦。
                        if (state.isFocused) {
                            imeHadFocus = true
                        } else if (imeHadFocus) {
                            imeActive = false
                            imeHadFocus = false
                        }
                    },
            )
        }
    }
    LaunchedEffect(imeActive) {
        if (imeActive) {
            delay(60)
            runCatching { imeFocus.requestFocus() }
        }
    }
}

private fun Key.isDirectionKey(): Boolean =
    this == Key.DirectionUp || this == Key.DirectionDown || this == Key.DirectionLeft || this == Key.DirectionRight
