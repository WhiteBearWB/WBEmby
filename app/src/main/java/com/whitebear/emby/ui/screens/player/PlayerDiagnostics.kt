package com.whitebear.emby.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.net.PlaybackAuth
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp
import java.util.Locale

/**
 * A6：一次失败的可读快照。字段就是"用户/维护者拿到手能直接判断下一步"的那些，不多不少：
 * 引擎、错误码、HTTP 码、URL（去 token）、解码模式、位置。
 *
 * 起播耗时**不在这里**：面板与剪贴板都不显示它（用户要求），数字只留在 logcat 的
 * `起播耗时：…` / `起播总耗时：…` 两行里。
 */
internal data class PlaybackDiagnostics(
    val engine: String = "-",
    /**
     * 引擎来源一行（[EngineStickiness.sourceLine]）：`引擎来源：用户选择=mpv 实际=exo 切换原因=…`。
     *
     * 「引擎」那一栏已经是真实引擎；这一行补的是**为什么不是用户选的那个** —— 用户上一版报告"我用的是
     * MPV，错误代码这里显示的却是 EXO"，从此面板自己回答这个问题（没换过时写 `切换原因=未切换`）。
     */
    val engineSource: String = "",
    val errorCode: String = "-",
    val httpCode: Int? = null,
    val url: String = "",
    val decodeMode: String = "-",
    /**
     * 本场的解码策略（[DecodeStrategy.summary]）：`4K/HDR=… 音轨可解=… mpv硬件档=… → 引擎=… 音频=…`。
     * 空串 = 本场还没判定。静音那一场的"为什么没声音"就在这里，诊断页与 logcat 是同一句。
     */
    val strategy: String = "",
    /**
     * 本场的卡顿归因（[MpvStallAttribution.verdict]）：`网络/缓存` 或 `解码/渲染`。
     * 空 = 还没采到（ExoPlayer 路线不写这一项）。与 logcat 里 `mpv 播放诊断` 那一行的 `归因=` 同源。
     */
    val stall: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** A7 熔断状态一行（没有就留空）。 */
    val circuit: String = "",
)

/**
 * A6：诊断文本的**唯一**产出点 —— 界面上的面板、剪贴板、logcat 的 `播放诊断：` 那一行都从 [lines]
 * 取，三处不会各说一套。
 */
internal object PlayerDiagnostics {

    /** 复制内容 = 面板内容；exo/mpv 谁在播、错在哪、地址是什么，一眼可读。 */
    fun lines(diagnostics: PlaybackDiagnostics): List<String> = buildList {
        add("引擎：" + diagnostics.engine.ifBlank { "-" })
        if (diagnostics.engineSource.isNotBlank()) add(diagnostics.engineSource)
        add("错误码：" + diagnostics.errorCode.ifBlank { "-" })
        add("HTTP：" + (diagnostics.httpCode?.toString() ?: "-"))
        add("URL：" + redact(diagnostics.url).ifBlank { "-" })
        add("解码：" + diagnostics.decodeMode.ifBlank { "-" })
        if (diagnostics.strategy.isNotBlank()) add("解码策略：" + diagnostics.strategy)
        if (diagnostics.stall.isNotBlank()) add("卡顿归因：" + diagnostics.stall)
        add("位置：" + clock(diagnostics.positionMs) + " / " + clock(diagnostics.durationMs))
        if (diagnostics.circuit.isNotBlank()) add("引擎熔断：" + diagnostics.circuit)
    }

    fun report(diagnostics: PlaybackDiagnostics): String = lines(diagnostics).joinToString("\n")

    /** logcat 一行：字段用「 | 」隔开，方便 grep 之后按行读。 */
    fun logLine(diagnostics: PlaybackDiagnostics): String =
        "播放诊断：" + lines(diagnostics).joinToString(" | ")

    /**
     * 去 token：`api_key` / `apikey` / `X-Emby-Token` 的值一律换成 `***`，其余参数原样保留
     * （时间戳、MediaSourceId 这些恰恰是排查时要看的）。
     *
     * 规则本体在 [PlaybackAuth.redact]：403 取证行（播放 HTTP 栈）与诊断面板必须打同一份码，
     * 否则"面板上这串是 ***、日志里那串是 ***"就没法拿来比对。
     */
    fun redact(url: String): String = PlaybackAuth.redact(url)

    /** mm:ss / h:mm:ss；片长未知（<=0）时给 "-"。 */
    fun clock(ms: Long): String {
        if (ms <= 0L) return "-"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}

/**
 * A6：错误层上的「诊断」面板。
 *
 * 只读：方向键/返回关掉它，确定键把整段文本放进剪贴板（复制由屏幕那一层做，面板不管 Android API）。
 * 面板本身是 [FocusableOverlay]，所以它一出现就独占地拿住 D-pad，底下的播放器不会再收到按键。
 */
@Composable
internal fun PlayerDiagnosticsOverlay(
    text: String,
    onCopy: () -> Unit,
    onClose: () -> Unit,
) {
    FocusableOverlay(
        onKey = { event ->
            when (event.key) {
                Key.DirectionCenter, Key.Enter -> {
                    onCopy()
                    true
                }

                Key.Back -> {
                    onClose()
                    true
                }

                else -> false
            }
        },
    ) {
        Column(
            Modifier
                .align(Alignment.Center)
                .width(uiDp(620.dp))
                .clip(RoundedCornerShape(20.dp))
                .background(WbColor.Surface2)
                .padding(horizontal = uiDp(32.dp), vertical = uiDp(26.dp)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("播放诊断", style = WbType.Section, color = WbColor.TextPrimary)
                Spacer(Modifier.width(12.dp))
                Text("确定 复制 · 返回 关闭", style = WbType.Caption, color = WbColor.TextTertiary)
            }
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .heightIn(max = uiDp(420.dp))
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(text, style = WbType.BodySmall, color = WbColor.TextSecondary)
            }
        }
    }
}
