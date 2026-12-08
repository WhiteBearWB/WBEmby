package com.whitebear.emby.ui.screens.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.components.WB_KEY_BACKSPACE
import com.whitebear.emby.ui.components.WB_KEY_ENTER
import com.whitebear.emby.ui.components.WB_KEY_SPACE
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/**
 * 搜索页左栏用的紧凑遥控器键盘（10 列，按键宽度按栏宽等分）。
 *
 * 为什么不直接用 ui/components 的 [com.whitebear.emby.ui.components.OnScreenKeyboard]：
 * 它在 2026-10-20 被改成最小键宽 64dp 的整块布局（64×10 + 9×10 = 730dp 最小块宽），
 * 而搜索页左栏按 40/60 分栏只有约 300dp —— 整块缩放后键面只有约 6sp，TV 距离不可读。
 * 这里复用同一套焦点视觉（白 16% 填充、1.05 缩放、弱档 1dp 白 30% 描边）和同一套按键常量，
 * onKey 回调契约与 OnScreenKeyboard 完全一致。
 */
@Composable
fun CompactSearchKeyboard(
    onKey: (Char) -> Unit,
    modifier: Modifier = Modifier,
    enterLabel: String = "确定",
) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeyGap),
    ) {
        KEY_ROWS.forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(KeyGap),
            ) {
                row.forEach { ch ->
                    WbCompactKey(
                        label = ch.toString(),
                        onClick = { onKey(ch) },
                        modifier = Modifier.weight(1f),
                    )
                }
                // 短行补空槽，保证 D-pad 上下移动时按键严格按列对齐。
                repeat(KEY_COLUMNS - row.length) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KeyGap),
        ) {
            WbCompactKey(
                label = "删除",
                onClick = { onKey(WB_KEY_BACKSPACE) },
                modifier = Modifier.weight(2f),
            )
            WbCompactKey(
                label = "空格",
                onClick = { onKey(WB_KEY_SPACE) },
                modifier = Modifier.weight(5f),
            )
            WbCompactKey(
                label = enterLabel,
                onClick = { onKey(WB_KEY_ENTER) },
                modifier = Modifier.weight(3f),
                primary = true,
            )
        }
    }
}

private const val KEY_COLUMNS = 10
private val KeyGap = 4.dp
private val KeyHeight = 34.dp

/** 与 OnScreenKeyboard 相同的行布局：数字 / 符号 / QWERTY 三行。 */
private val KEY_ROWS = listOf(
    "1234567890",
    ".:/-_@&?=+",
    "qwertyuiop",
    "asdfghjkl",
    "zxcvbnm",
)

@Composable
private fun WbCompactKey(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
) {
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    // 苹果化：焦点靠白色填充高亮 + 弱档 1dp 细描边，不用强调色撞色。
    val bg by animateColorAsState(
        targetValue = when {
            focused -> Color.White.copy(alpha = 0.16f)
            primary -> Color.White.copy(alpha = 0.10f)
            else -> WbSoftTint
        },
        animationSpec = tween(140),
        label = "compactKeyBg",
    )
    Box(
        modifier = modifier
            .height(KeyHeight)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // 同一个焦点框：全屏只有一个，不会像旧的每键一圈那样连成白带。
            // 框排在缩放图层之前：测量节点必须在缩放层外面，否则框整体偏左上。
            .wbFocusableFrame(focusKey, 8.dp, 1.05f, focused)
            .wbFocusScale(focused, scale = 1.05f)
            .clip(shape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = WbType.BodySmall,
            color = if (focused || primary) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
