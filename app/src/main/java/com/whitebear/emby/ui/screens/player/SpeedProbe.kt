package com.whitebear.emby.ui.screens.player

/**
 * 测速来源，声明顺序即优先级顺序：越靠前越可靠。
 *
 *  - [CACHE_SPEED]：mpv 的 I/O 速率（bytes/s）。mpv 没有"累计已下载字节"，所以由 [MpvPlayer]
 *    按轮询时钟积分成单调累计字节——这是**唯一**在真实 mpv 上实际存在的东西。
 *  - [CACHE_BYTES]：如果这台构建真的报得出，它本身就是累计字节，不需要积分。
 *  - [DEMUXER_CACHE_TIME]：demuxer 缓存里有多少**秒**的媒体，乘估算码率换成字节。播放稳定时
 *    读得快、播得也快，缓存深度会停在窗口上限（增长→0），所以它不如前两者，但起播阶段涨得很猛。
 *  - [FILE_SIZE]：文件总字节 × 已播放比例。这是最不可靠的一条（把所有交付都当成"按顺序下完"），
 *    只在前面三条全军覆没时兜底。
 */
internal enum class SpeedSource(val id: String) {
    CACHE_SPEED("cache-speed"),
    CACHE_BYTES("cache-bytes"),
    DEMUXER_CACHE_TIME("demuxer-cache-time"),
    FILE_SIZE("file-size"),
    NONE("none"),
}

internal val SPEED_SOURCE_PRIORITY = listOf(
    SpeedSource.CACHE_SPEED,
    SpeedSource.CACHE_BYTES,
    SpeedSource.DEMUXER_CACHE_TIME,
    SpeedSource.FILE_SIZE,
)

/** 一个来源要连续"读不到"这么多拍才算真的没了（mpv 在换片段时会短暂读不出值）。 */
internal const val SPEED_SOURCE_MISS_LIMIT = 3

/**
 * 多源自动选择。
 *
 * 规则只有三条，都是为了"不要让来源在两拍之间来回抖"：
 *  - 当前来源读得到就**一直用它**（哪怕更高优先级的来源也读得到）；
 *  - 当前来源连续 [missLimit] 拍读不到才换（换到当前可用的最高优先级，一个都没有就换到 [SpeedSource.NONE]）；
 *  - 更高优先级的来源连续 [missLimit] 拍都读得到，才**升级**过去。
 *
 * 纯 Kotlin，不碰 mpv 也不碰 Android：换源这套判定是整个"为什么还是没有数字"里最容易出错的一环，
 * 所以它必须能单测。
 */
internal class SpeedSourceSelector(
    private val priority: List<SpeedSource> = SPEED_SOURCE_PRIORITY,
    private val missLimit: Int = SPEED_SOURCE_MISS_LIMIT,
) {

    /** 一次观测的结果：[source] 是这一拍要用的来源，[switch] 非空表示这一拍发生了换源（要打日志）。 */
    internal data class Decision(val source: SpeedSource, val switch: Switch?)

    internal data class Switch(val from: SpeedSource, val to: SpeedSource, val reason: String)

    private var current: SpeedSource = SpeedSource.NONE
    private var misses = 0
    private var promotions = 0

    fun reset() {
        current = SpeedSource.NONE
        misses = 0
        promotions = 0
    }

    fun observe(readable: Map<SpeedSource, Boolean>): Decision {
        val available = priority.filter { readable[it] == true }
        val best = available.firstOrNull() ?: SpeedSource.NONE
        if (current == SpeedSource.NONE) {
            if (best == SpeedSource.NONE) return Decision(SpeedSource.NONE, null)
            current = best
            misses = 0
            promotions = 0
            return Decision(current, Switch(SpeedSource.NONE, best, "首个可读来源"))
        }
        if (readable[current] == true) {
            misses = 0
            val better = available.firstOrNull()?.takeIf { priority.indexOf(it) < priority.indexOf(current) }
            if (better == null) {
                promotions = 0
                return Decision(current, null)
            }
            promotions++
            if (promotions < missLimit) return Decision(current, null)
            val from = current
            current = better
            promotions = 0
            return Decision(current, Switch(from, better, better.id + " 优先级更高"))
        }
        // 当前来源这一拍读不到：容忍 missLimit 拍，之后才换源。
        misses++
        if (misses < missLimit) return Decision(current, null)
        val from = current
        current = best
        misses = 0
        promotions = 0
        val reason = if (best == SpeedSource.NONE) "所有来源都读不到" else from.id + " 读不到"
        return Decision(current, Switch(from, best, reason))
    }
}

/**
 * "所有字节源都读不到"时的兜底：按码率推算**平均**速率。
 *
 * 喂给采样器的不是"播放位置的字节当量"（那会在用户快进 10 分钟时变成一次 10 分钟的下载），而是
 * 一个只按**真实经过的时间**前进的计数器：每拍最多推进 `min(媒体前进的秒数, 墙上走过的秒数) × 码率`。
 * 于是
 *  - 正常 1× 播放时它每拍都涨，速率≈码率；
 *  - 暂停/缓冲时媒体不前进，它就原地不动，采样器按 hold 规则先沿用最近速率、再落回没有速率；
 *  - 快进/后退都被 `min` 夹住，永远不会造出一个荒唐的瞬时速率。
 *
 * 纯 Kotlin，可单测。
 */
internal class BitrateProgressCounter {

    private var bytes = 0.0
    private var at = 0L
    private var decoded = 0.0

    fun reset() {
        bytes = 0.0
        at = 0L
        decoded = 0.0
    }

    fun sample(now: Long, decodedSeconds: Double, bytesPerSecond: Double): Double {
        if (at > 0L && now > at && bytesPerSecond > 0.0) {
            val elapsed = (now - at) / 1000.0
            val mediaDelta = decodedSeconds - decoded
            if (mediaDelta > 0.0) bytes += minOf(mediaDelta, elapsed) * bytesPerSecond
        }
        at = now
        decoded = if (decodedSeconds.isFinite()) decodedSeconds else decoded
        return bytes
    }
}
