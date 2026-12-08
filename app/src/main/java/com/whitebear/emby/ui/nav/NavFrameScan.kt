package com.whitebear.emby.ui.nav

import kotlin.math.roundToInt

/**
 * 一次导航过渡的帧统计：**纯数据 + 纯字符串**，不碰 Android，所以这条日志的格式与舍入可以在 JVM
 * 单测里逐字验证（见 NavFrameScanTest）。
 *
 * [frames] 数的是"帧间隔"的个数（n 帧对应 n-1 个间隔）；[janky] 只数超过 [FRAME_BUDGET_MS] 的间隔
 * ——那是"这一帧没赶上 60Hz 刷新"的直接证据，比平均帧率诚实：过渡被 4 个 40ms 的长帧卡住时，平均值
 * 可能只掉 3 帧的观感，而掉帧数会直接说 4。
 */
internal class NavFrameScan {
    var frames: Int = 0
        private set

    /** 过渡期间最长的一帧（毫秒）。 */
    var longestMs: Double = 0.0
        private set

    /** 超过 [FRAME_BUDGET_MS] 的帧数。 */
    var janky: Int = 0
        private set

    /** 记一帧间隔。首帧的间隔由调用方补齐（它没有"上一帧"）。 */
    fun record(deltaMs: Double) {
        if (deltaMs <= 0.0) return
        frames++
        if (deltaMs > longestMs) longestMs = deltaMs
        if (deltaMs > FRAME_BUDGET_MS) janky++
    }

    /** 汇总成一行 `过渡性能：pop=library→home 帧=30 最长=41.3ms 掉帧=4（>16.7ms）`。 */
    fun summary(label: String): String =
        "过渡性能：" + label + " 帧=" + frames + " 最长=" + oneDecimal(longestMs) + "ms 掉帧=" + janky +
            "（>" + FRAME_BUDGET_MS + "ms）"

    /** 一位小数、固定用 '.' 分隔：不用 String.format，避免跟着系统 Locale 变成逗号。 */
    private fun oneDecimal(value: Double): String {
        val tenths = (value * 10.0).roundToInt()
        return (tenths / 10).toString() + "." + (tenths % 10)
    }

    companion object {
        /** 60Hz 一帧的预算（毫秒）。超过它 = 这一帧漏了。 */
        const val FRAME_BUDGET_MS = 16.7
    }
}
