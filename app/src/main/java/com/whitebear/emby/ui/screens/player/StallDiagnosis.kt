package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 卡顿归因（纯函数，可单测）：**带宽不足 / 解码能力不足 / 两者都有 / 正常**。
 *
 * 两个引擎同时卡，说明大概率不是"引擎选错了"，而是这条流本身超出了机器或线路。这三条判据就是把这个
 * 问题用数字切开（需求给的定义）：
 *  - A 带宽不足：加载速度 < 码率 x 1.2，**或**缓冲反复掉到 0（前方不足 1 秒）；
 *  - B 解码能力不足：丢帧率高（> 15%）而缓冲充足（>= 3 秒）、且音频欠载为 0；
 *  - C 两者都有：上面两条同时成立。
 *
 * 边界一律"不满足即不成立"：丢帧率正好 15%、缓冲正好 3 秒、速度正好等于 1.2 倍码率，都**不算**证据。
 * 缺证据（null）不是"没问题"：一整拍都读不到时结论是 [Kind.UNKNOWN]，日志里不会出现一个假的"正常"。
 */
internal object StallVerdict {

    enum class Kind {
        /** 有证据且两条都不成立。 */
        NORMAL,

        /** A：线路喂不满。 */
        BANDWIDTH,

        /** B：解码/渲染来不及。 */
        DECODE,

        /** C：两条都成立。 */
        BOTH,

        /** 这一拍没有可用证据（计数器/码率/速率至少缺一项）。 */
        UNKNOWN,
    }

    /** 缓冲低于这一秒数 = "前方没存货"（A 的第二条判据）。 */
    const val LOW_BUFFER_SECONDS = 1.0

    /** B 要求缓冲"充足"：低于这个秒数时丢帧高也可能是 A 造成的，不能归给解码器。 */
    const val SUFFICIENT_BUFFER_SECONDS = 3.0

    /** 加载速度必须比码率高出这个倍数才算喂得满（需求写死的 1.2）。 */
    const val LOAD_SPEED_MARGIN = 1.2

    /** 丢帧率高于这个百分比才算"解码跟不上"（严格大于）。 */
    const val HIGH_DROP_RATE_PERCENT = StallTelemetry.HIGH_DROP_RATE_PERCENT

    /**
     * A 的判据。任一条成立即是：缓冲掉到 [LOW_BUFFER_SECONDS] 以下，或
     * 加载速度 < 码率 x [LOAD_SPEED_MARGIN]（两者换算到同一单位：字节/秒）。
     *
     * @return true / false = 有证据的结论；null = 两条判据都没有证据（码率未知且缓冲读不到）。
     */
    fun bandwidthBound(
        loadSpeedBytesPerSec: Double?,
        bitrateBitsPerSecond: Long?,
        bufferSeconds: Double?,
    ): Boolean? {
        var evidenced = false
        if (bufferSeconds != null && bufferSeconds.isFinite()) {
            evidenced = true
            if (bufferSeconds < LOW_BUFFER_SECONDS) return true
        }
        if (loadSpeedBytesPerSec != null && loadSpeedBytesPerSec.isFinite() &&
            bitrateBitsPerSecond != null && bitrateBitsPerSecond > 0L
        ) {
            evidenced = true
            val needed = bitrateBitsPerSecond.toDouble() * LOAD_SPEED_MARGIN / 8.0
            if (loadSpeedBytesPerSec < needed) return true
        }
        return if (evidenced) false else null
    }

    /**
     * B 的判据：丢帧率 > [HIGH_DROP_RATE_PERCENT]，且缓冲充足（>= [SUFFICIENT_BUFFER_SECONDS]），
     * 且音频没有欠载（"音频欠载为 0"是需求写的必要条件；读不到欠载计数时不额外否决 —— 那是 mpv 的
     * 常态，它没有这个计数器，凭空否决会让 mpv 这一路永远判不出 B）。
     *
     * @return null = 丢帧率读不到（这一拍算不出比例）。
     */
    fun decodeBound(
        dropRatePercent: Double?,
        bufferSeconds: Double?,
        audioUnderruns: Int?,
    ): Boolean? {
        if (dropRatePercent == null || !dropRatePercent.isFinite()) return null
        val bufferOk = bufferSeconds != null && bufferSeconds.isFinite() &&
            bufferSeconds >= SUFFICIENT_BUFFER_SECONDS
        val audioOk = audioUnderruns == null || audioUnderruns == 0
        return dropRatePercent > HIGH_DROP_RATE_PERCENT && bufferOk && audioOk
    }

    /** 三条判据的合并结果（见类型 KDoc 的 A/B/C 定义）。 */
    fun classify(
        loadSpeedBytesPerSec: Double?,
        bitrateBitsPerSecond: Long?,
        bufferSeconds: Double?,
        dropRatePercent: Double?,
        audioUnderruns: Int?,
    ): Kind {
        val bandwidth = bandwidthBound(loadSpeedBytesPerSec, bitrateBitsPerSecond, bufferSeconds)
        val decode = decodeBound(dropRatePercent, bufferSeconds, audioUnderruns)
        if (bandwidth == null && decode == null) return Kind.UNKNOWN
        if (bandwidth == true && decode == true) return Kind.BOTH
        if (bandwidth == true) return Kind.BANDWIDTH
        if (decode == true) return Kind.DECODE
        return Kind.NORMAL
    }

    /** 结论短写：进日志与诊断页的同一句。 */
    fun text(kind: Kind): String = when (kind) {
        Kind.BANDWIDTH -> "A 带宽不足"
        Kind.DECODE -> "B 解码能力不足"
        Kind.BOTH -> "C 两者都有"
        Kind.NORMAL -> "正常"
        Kind.UNKNOWN -> "证据不足"
    }

    /** 需求要的那一行：结论 + 那四个关键数字（读不到的照旧写"未知"）。 */
    fun line(
        kind: Kind,
        loadSpeedBytesPerSec: Double?,
        bitrateBitsPerSecond: Long?,
        bufferSeconds: Double?,
        dropRatePercent: Double?,
    ): String = "卡顿结论：" + text(kind) +
        "（加载速度=" + StallTelemetry.speedText(loadSpeedBytesPerSec) +
        " 码率=" + StartupTimeline.bitrateText(bitrateBitsPerSecond) +
        " 缓冲=" + StallTelemetry.secondsText(bufferSeconds) +
        " 丢帧率=" + StallTelemetry.rateText(dropRatePercent) + "）"
}

/**
 * 起播最少缓冲秒数：**按码率给门槛**，不足时加载文案直接说出来还差多少。
 *
 * 为什么按码率而不是固定秒数：同样 2 秒缓冲，8Mbps 只是 2MB（Wi-Fi 抖一下就有），40Mbps 是 10MB
 * —— 后者在前 2 秒里根本来不及填，用户看到的就是"加载圈不动"。需求给的两档是
 * >= 20Mbps 取 3 秒、>= 40Mbps 取 5 秒；这里补上最低档 2 秒与更高的 80Mbps 档（8 秒），
 * 四档单调，好让"10/20/40/80Mbps"各有一个确定的答案，也避免 80Mbps 落到和 40Mbps 一样的门槛。
 *
 * 它只影响**加载文案**与门槛判定，不改任何缓冲参数（参数在 [ExoLoadTuning] / mpv 那一侧）。
 */
internal object StartupBufferTarget {

    /** 最低档：码率未知或很低时给 2 秒，比 media3 默认的 1 秒略保守。 */
    const val BASE_SECONDS = 2

    /** 高码率两档（需求写死）。 */
    const val MID_SECONDS = 3
    const val HIGH_SECONDS = 5

    /** 超高码率（>= 80Mbps）再加一档，否则 4K 原盘的 80Mbps 与 40Mbps 会共用一个门槛。 */
    const val ULTRA_SECONDS = 8

    const val MID_BITRATE_BPS = 20_000_000L
    const val HIGH_BITRATE_BPS = 40_000_000L
    const val ULTRA_BITRATE_BPS = 80_000_000L

    /** 码率 → 最少缓冲秒数（单调不减）。码率未知/0 时取最低档。 */
    fun minSeconds(bitrateBitsPerSecond: Long?): Int {
        val bits = bitrateBitsPerSecond ?: 0L
        return when {
            bits >= ULTRA_BITRATE_BPS -> ULTRA_SECONDS
            bits >= HIGH_BITRATE_BPS -> HIGH_SECONDS
            bits >= MID_BITRATE_BPS -> MID_SECONDS
            else -> BASE_SECONDS
        }
    }

    /**
     * 加载层上那半句：不足时 "缓冲 1.2 s / 3 s"，够了（或读不到 / 没有门槛）时 null。
     *
     * "够了就不显示"是有意的：这个数字只在**用户正在等**的时候有意义，缓冲齐了它只会挤掉速度那一行。
     */
    fun text(bufferAheadSeconds: Double?, targetSeconds: Int): String? {
        if (targetSeconds <= 0) return null
        if (bufferAheadSeconds == null || !bufferAheadSeconds.isFinite()) return null
        val ahead = bufferAheadSeconds.coerceAtLeast(0.0)
        if (ahead >= targetSeconds) return null
        return "缓冲 " + String.format(Locale.US, "%.1f", ahead) + " s / " + targetSeconds + " s"
    }
}

/**
 * 4K/HDR + 服务器不给转码时的那一行**起播限制**：这一场没有任何"降码率"的余地，只能直连。
 *
 * 为什么必须写出来：用户报的是"两个引擎都卡"。若这一场本来就只能直连 4K，那么换引擎、调缓冲都只是
 * 缓解，真正的上限在服务器权限与线路上 —— 没有这一行，下一个人会在引擎参数里继续找原因。
 */
internal object DirectPlayNotice {

    /** 需求写死的那一句（作为一行的后半段出现）。 */
    const val DIRECT_4K = "直连 4K，服务器无转码权限，无法降低码率"

    /** 前缀，便于 grep。 */
    const val PREFIX = "起播限制："

    /** 直连的两种 playMethod（[PlaybackResolver] 的口径）。 */
    fun isDirect(playMethod: String?): Boolean {
        val value = playMethod?.trim()?.lowercase(Locale.US) ?: return false
        return value == "directplay" || value == "directstream"
    }

    /**
     * @param highLoadVideo 4K/HDR（[HighLoadVideo]）
     * @param playMethod 这一场解析出来的播放方式
     * @param supportsTranscoding 服务器声明的转码能力（false = 没有权限/没装编码器）
     * @return 需要写进日志的一行；null = 这一场不适用（非 4K，或服务器能转码，或已经转码）
     */
    fun line(highLoadVideo: Boolean, playMethod: String?, supportsTranscoding: Boolean): String? {
        if (!highLoadVideo) return null
        if (!isDirect(playMethod)) return null
        if (supportsTranscoding) return null
        return PREFIX + DIRECT_4K
    }
}
