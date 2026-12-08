package com.whitebear.emby.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitebear.emby.ui.theme.WbColor

/** 自绘遥控器键盘回传的特殊键。 */
const val WB_KEY_BACKSPACE = '\b'
const val WB_KEY_SPACE = ' '
const val WB_KEY_ENTER = '\n'

/**
 * 标准键盘布局（和手机/TV 输入法一致）：
 * 字母页为主页，数字与符号放在第二页，用底行左侧的 123 / ABC 键切换。
 */
private val WB_LETTER_ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
private val WB_SYMBOL_ROWS = listOf("1234567890", ".:/-_@&?=+")

private const val WB_COLUMNS = 10
private val WB_GAP = 10.dp
private val WB_COMPACT_GAP = 6.dp
private val WB_MAX_BLOCK_WIDTH = 1100.dp

private val WB_MIN_KEY_WIDTH = 64.dp
private val WB_MAX_KEY_WIDTH = 120.dp
private val WB_MIN_KEY_HEIGHT = 32.dp
private val WB_MAX_KEY_HEIGHT = 56.dp
private val WB_COMPACT_MIN_KEY_WIDTH = 34.dp
private val WB_COMPACT_MAX_KEY_HEIGHT = 38.dp

/**
 * 标准 QWERTY 自绘键盘，字母页 ↔ 数字符号页由底行左侧按键切换。
 * 所有键可聚焦，D-pad 上下左右按"同一列/同一行"移动（短行右侧用空位补齐，保证列对齐）。
 *
 * @param keyHeight 期望行高；实际会按可用高度自适应，永不超出父容器（1080p@320dpi 只有 540dp 高度）。
 * @param compact 半屏/分栏场景用：键更窄更矮、字号 13sp。
 */
@Composable
fun OnScreenKeyboard(
    onKey: (Char) -> Unit,
    modifier: Modifier = Modifier,
    enterLabel: String = "确定",
    keyWidth: Dp = WB_MIN_KEY_WIDTH,
    keyHeight: Dp = 48.dp,
    firstKeyFocusRequester: FocusRequester? = null,
    compact: Boolean = false,
) {
    var symbolPage by remember { mutableStateOf(false) }
    val rows = if (symbolPage) WB_SYMBOL_ROWS else WB_LETTER_ROWS

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val gap = if (compact) WB_COMPACT_GAP else WB_GAP
        val block = minOf(maxWidth, WB_MAX_BLOCK_WIDTH)
        val minKey = if (compact) WB_COMPACT_MIN_KEY_WIDTH else keyWidth.coerceIn(WB_MIN_KEY_WIDTH, WB_MAX_KEY_WIDTH)
        val unit = ((block - gap * (WB_COLUMNS - 1)) / WB_COLUMNS).coerceAtLeast(minKey)
        val blockWidth = unit * WB_COLUMNS + gap * (WB_COLUMNS - 1)

        // 行数 = 内容行 + 底行；先按可用高度反算行高，再夹到可读区间，保证整块不溢出屏幕。
        val rowCount = rows.size + 1
        val heightBudget = if (maxHeight == Dp.Infinity) 260.dp else maxHeight
        val fitted = ((heightBudget - gap * (rowCount - 1)) / rowCount)
        val keyH = if (compact) {
            fitted.coerceIn(WB_MIN_KEY_HEIGHT, WB_COMPACT_MAX_KEY_HEIGHT)
        } else {
            minOf(keyHeight, fitted).coerceIn(WB_MIN_KEY_HEIGHT, WB_MAX_KEY_HEIGHT)
        }
        val fontSize = if (compact) 13.sp else 19.sp

        Column(
            modifier = Modifier.align(Alignment.Center).width(blockWidth),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            rows.forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { colIndex, ch ->
                        WbKey(
                            label = ch.toString(),
                            onClick = { onKey(ch) },
                            width = unit,
                            height = keyH,
                            fontSize = fontSize,
                            focusRequester = if (!symbolPage && rowIndex == 0 && colIndex == 0) firstKeyFocusRequester else null,
                        )
                    }
                    repeat(WB_COLUMNS - row.length) {
                        Spacer(Modifier.width(unit).height(keyH))
                    }
                }
            }

            // 标准底行：123/ABC 切换 | 空格（宽） | 删除 | 确定
            val sideWidth = unit + gap
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                WbKey(
                    label = if (symbolPage) "ABC" else "123",
                    onClick = { symbolPage = !symbolPage },
                    width = sideWidth,
                    height = keyH,
                    fontSize = if (compact) 12.sp else 16.sp,
                )
                WbKey(
                    label = "空格",
                    onClick = { onKey(WB_KEY_SPACE) },
                    width = blockWidth - sideWidth * 3 - gap * 3,
                    height = keyH,
                    fontSize = fontSize,
                )
                WbKey(
                    label = "删除",
                    onClick = { onKey(WB_KEY_BACKSPACE) },
                    width = sideWidth,
                    height = keyH,
                    fontSize = if (compact) 12.sp else 16.sp,
                )
                WbKey(
                    label = enterLabel,
                    onClick = { onKey(WB_KEY_ENTER) },
                    width = sideWidth,
                    height = keyH,
                    fontSize = if (compact) 12.sp else 16.sp,
                    primary = true,
                )
            }
        }
    }
}

@Composable
private fun WbKey(
    label: String,
    onClick: () -> Unit,
    width: Dp,
    height: Dp,
    fontSize: androidx.compose.ui.unit.TextUnit,
    primary: Boolean = false,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg by animateColorAsState(
        targetValue = when {
            focused -> WbSoftSelectedFillFocused
            primary -> WbColor.Surface3
            else -> WbColor.Surface2
        },
        animationSpec = wbColorSpec(),
        label = "keyBg",
    )
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // 焦点框必须挂在缩放图层**之前**（更外层）：否则 onGloballyPositioned 的
            // positionInRoot 带缩放、size 不带缩放，框会偏左上。规则同 Cards 等调用点。
            .wbFocusableFrame(focusKey, 10.dp, 1.03f, focused)
            .wbFocusScale(focused, scale = 1.03f)
            .clip(shape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = fontSize,
            lineHeight = fontSize * 1.2f,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            color = if (focused) WbSoftOnSelected else WbColor.TextSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}