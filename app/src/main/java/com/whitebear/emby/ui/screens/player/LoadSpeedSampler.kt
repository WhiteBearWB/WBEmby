package com.whitebear.emby.ui.screens.player

/**
 * 速度窗口的容量，单位是**采样点**（不是区间）：保留最新的 4 个点，也就是最多 3 个区间。
 *
 * 这是唯一的窗口常量。旧实现还额外拿"采样周期"（起播 200ms / 稳定 600ms）去卡采样点入窗，
 * 于是窗口可见的点数和相位判定都要跟着 ticker 的 delay 走——ticker 一旦按 200/300ms 跑而
 * 判定按 600ms 卡，两者就永远对不上。现在采样点在每次调用时无条件入窗，速率用窗口**自己的**
 * 时间戳差计算，所以这个文件里没有任何"周期"常量，窗口行为与 ticker 的快慢无关。
 */
internal const val LOAD_SPEED_WINDOW_POINTS = 4

/**
 * 最近一次非零速率在"计数器不再增长"之后还能撑多久。够长，缓冲满时不会在两个预读 burst 之间
 * 闪成 —；够短，暂停/播完不会一直谎报速率。
 */
internal const val LOAD_SPEED_HOLD_MS = 5_000L

/**
 * 「连接中…」最多等这么久：过了还没有任何字节增长，就承认这一拍报不出速率。
 *
 * 1.5 秒是**用户可见的语义**，不只是超时值：这个文案只在"真的刚连上"那一小段里诚实时出现，再往后
 * 就轮到实测速率或者码率估算（见 [PlayerViewModel] 的兜底），所以它必须很快让位。
 */
internal const val LOAD_SPEED_CONNECT_TIMEOUT_MS = 1_500L

/**
 * 三态速度表的核心，纯粹用"时刻 + 字节计数"喂，不碰 Android、不碰 Compose，因此可单测。
 *
 * 判定规则只有一条：**窗口里至少 2 个采样点（= 1 个区间）且算出的 rate > 0** 就是
 * [LoadSpeedPhase.MEASURED]；样本不足 2 或算不出正增长才去看 hold / 连接中 / —。
 *
 * 三个失败方向都各有归属，日志里一眼可分：
 *  - 计数器为 null（引擎报不出）-> 不会清空窗口，先 hold，再按 [connectTimeoutMs] 落到 —
 *  - 计数器有值但不增长（缓冲满、本地文件）-> 先 hold 最近的非零速率，超时后 —
 *  - 窗口被清空 -> 只有 [reset] 会做，调用点只有换片（见 PlayerViewModel.load）
 */
internal class LoadSpeedSampler(
    private val windowPoints: Int = LOAD_SPEED_WINDOW_POINTS,
    private val holdMs: Long = LOAD_SPEED_HOLD_MS,
    private val connectTimeoutMs: Long = LOAD_SPEED_CONNECT_TIMEOUT_MS,
) {

    /** 一次判定的结果：速率（null = 没有可显示的速率）+ 相位 + 当前窗口里的采样点数。 */
    internal data class Reading(
        val bytesPerSec: Double?,
        val phase: LoadSpeedPhase,
        val samples: Int,
    )

    private val at = ArrayDeque<Long>()
    private val counters = ArrayDeque<Double>()

    private var lastNonZeroRate = 0.0
    private var lastNonZeroRateAt = 0L
    private var connectStartedAt = 0L

    /** 换片时调用一次：清窗口、清 hold、重新开始给「连接中…」计时。 */
    fun reset(now: Long): Reading {
        at.clear()
        counters.clear()
        lastNonZeroRate = 0.0
        lastNonZeroRateAt = 0L
        connectStartedAt = now
        return Reading(null, LoadSpeedPhase.CONNECTING, 0)
    }

    /**
     * 喂一个采样点。[counter] 是引擎的字节计数（累计、单调），null 表示这一刻引擎报不出来。
     *
     * 无条件把 [counter] 入窗：采样节奏由调用方（ticker）决定，而速率只用样本自己的时间戳差
     * 计算，所以窗口不需要也不应该再按某个"周期常量"拒绝样本。
     */
    fun sample(now: Long, counter: Double?): Reading {
        if (connectStartedAt == 0L) connectStartedAt = now
        if (counter != null && counter.isFinite()) {
            at.addLast(now)
            counters.addLast(counter)
            while (at.size > windowPoints) {
                at.removeFirst()
                counters.removeFirst()
            }
            val rate = rateInWindow()
            if (rate != null) {
                lastNonZeroRate = rate
                lastNonZeroRateAt = now
                return Reading(rate, LoadSpeedPhase.MEASURED, at.size)
            }
        }
        // 走到这里只有两种可能：这一刻没有计数器（null），或者窗口里没有任何正增长。
        // 两者都不清窗口——清了就再也算不回速率，这正是上一轮"永远 —"的一半原因。
        val held = lastNonZeroRate.takeIf { it > 0.0 && now - lastNonZeroRateAt <= holdMs }
        if (held != null) return Reading(held, LoadSpeedPhase.MEASURED, at.size)
        val stillConnecting = lastNonZeroRate <= 0.0 && now - connectStartedAt < connectTimeoutMs
        return Reading(
            null,
            if (stillConnecting) LoadSpeedPhase.CONNECTING else LoadSpeedPhase.UNAVAILABLE,
            at.size,
        )
    }

    /**
     * 只累加**正**增长：mpv 的 demuxer 缓存会被解码器吃掉、ExoPlayer 的 bufferedPosition 是移动窗口，
     * 两者都会经常往下跳；把下降也算进去会把"预读 - 播放"算成负速率。1 个区间就够出速率，
     * 不再要求 3 个样本。
     */
    private fun rateInWindow(): Double? {
        if (at.size < 2) return null
        var growth = 0.0
        var previous = counters.first()
        for (index in 1 until counters.size) {
            val current = counters.elementAt(index)
            val delta = current - previous
            if (delta > 0.0) growth += delta
            previous = current
        }
        val elapsed = (at.last() - at.first()).toDouble()
        if (elapsed <= 0.0) return null
        val rate = growth * 1000.0 / elapsed
        return rate.takeIf { it.isFinite() && it > 0.0 }
    }
}
