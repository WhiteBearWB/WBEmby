package com.whitebear.emby.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.rememberUiAppearance
import com.whitebear.emby.ui.theme.uiDp
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.TimeZone

/**
 * 播放器右上角的**状态显示**：当前时间（[PlaybackClockBadge]）与实时码率（播放器顶栏里那个网速徽标）。
 *
 * 两个开关都在设置里（[com.whitebear.emby.ui.theme.UiAppearance.showClock] /
 * [com.whitebear.emby.ui.theme.UiAppearance.showSpeed]），**默认都关** —— 关着的时候这一层不占位、
 * 不画任何东西，播放器顶栏与加这两个开关之前逐像素一致。
 *
 * 位置之所以在**顶栏**而不是"常驻在画面右上角"：播放器右上角已经被顶栏那一簇（网速 / 上一集 /
 * 下一集 / 播放信息）占着，常驻层会和它叠在一起；顶栏本身就是播放器的"右上角"，随顶栏一起进出
 * 与其余 chrome 一致。时间与网速共用同一颗胶囊（[PlaybackStatusPill]），字号用现有 WbSoftCaption
 * （= WbType 的 13sp 小字号那一档），不引入新的字号或颜色。
 */

/** 状态胶囊的底色：和网速徽标同一个 6% 白。 */
private const val STATUS_PILL_ALPHA = 0.06f

/** 胶囊的最小宽度：时间固定 5 个字符宽，够稳，不随数字跳动。 */
private val StatusPillMinWidth = 76.dp

/** 时钟刷新对齐整秒：每拍睡到下一个整秒，所以秒数变化不会累积漂移。 */
private const val CLOCK_TICK_MS = 1_000L

/**
 * 时间徽标文案：本地时区的 24 小时制 `HH:mm`。
 *
 * 纯函数（时刻 + 时区进、字符串出），不读系统时钟也不碰 Compose，所以能在 JVM 单测里逐档验证；
 * 用 [Calendar] 而不是 `java.time`：minSdk 之外的地方（单测 / 预览）行为完全一致，也不需要 locale。
 */
internal fun formatClock(epochMillis: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val calendar = Calendar.getInstance(zone).apply { timeInMillis = epochMillis }
    val hour = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)
    return (if (hour < 10) "0" else "") + hour + ":" + (if (minute < 10) "0" else "") + minute
}

/**
 * 当前时刻的 `HH:mm`，按整秒推进；[enabled] 为 false 时返回 null 并且**不起协程**。
 *
 * 只在需要的时候才挂这个 ticker：关掉「显示时间」的安装不会有任何每秒唤醒。
 */
@Composable
internal fun rememberClockText(enabled: Boolean): String? {
    if (!enabled) return null
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(CLOCK_TICK_MS - nowMillis % CLOCK_TICK_MS)
        }
    }
    return formatClock(nowMillis)
}

/**
 * 状态胶囊：半透明白底 + [WbSoftCaption]，非控件。
 *
 * 和网速徽标同一套处理：不可聚焦、不可点，并且 `clearAndSetSemantics` 把节点从语义树（焦点遍历
 * 与朗读）里摘掉 —— 它是信息，不是可以按的东西。
 */
@Composable
fun PlaybackStatusPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .widthIn(min = uiDp(StatusPillMinWidth))
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = STATUS_PILL_ALPHA))
            .padding(horizontal = uiDp(10.dp), vertical = uiDp(4.dp))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = WbSoftCaption,
            color = WbColor.TextTertiary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * 当前时间徽标。设置里「显示时间」关着时**整个节点不存在**（不占位、不刷新）。
 */
@Composable
fun PlaybackClockBadge(modifier: Modifier = Modifier) {
    val appearance = rememberUiAppearance()
    val clock = rememberClockText(appearance.showClock) ?: return
    PlaybackStatusPill(text = clock, modifier = modifier)
}
