package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 稳态卡顿取证：**前 60 秒每 5 秒一行，之后每 30 秒一行**，一行里放齐"这次卡是等数据还是来不及解"。
 *
 * 为什么是这两种节奏：起播后第一分钟是用户说"还在卡"的那一段，5 秒的粒度才追得上一次次缓冲掉底；
 * 一分钟后大多数片源已经稳定，30 秒一行足够把"整场都在丢帧"和"只开头卡"分开，也不会把 logcat 淹掉。
 *
 * 字段与来源（读不到一律写 [UNKNOWN]，**绝不填 0**）：
 *  - 丢帧 / 已解码：ExoPlayer 是 AnalyticsListener 的 onDroppedVideoFrames 与
 *    onVideoFrameProcessingOffset；mpv 是 frame-drop-count + decoder-frame-drop-count 与
 *    estimated-frame-number（mpv 没有"已解码帧数"这个计数器，那一项是位置推算值）；
 *  - 丢帧率：丢帧 / (丢帧 + 已解码)。两个都在时才成立，缺一个就是未知；
 *  - 加载速度：ViewModel 的测速采样（与界面那个数字同一份）；
 *  - 缓冲：两个引擎都换算成"前方还有多少秒"（ExoPlayer 是 buffered - position，mpv 是
 *    demuxer-cache-time - time-pos）；
 *  - 音频欠载：ExoPlayer 的 onAudioUnderrun 累计次数；mpv 没有这个计数器 → 未知；
 *  - 视频队列：两个引擎都没有公开的"渲染队列深度"→ 恒为未知（写出来是为了让读者看到
 *    "这一项本来就没有"，而不是以为采集漏了）。
 */
internal object StallTelemetry {

    /** 日志前缀（tag 仍是 Player）。 */
    const val PREFIX = "播放卡顿："

    /** 没有证据时的取值，与 [StartupTimeline.UNKNOWN] 同一个词。 */
    const val UNKNOWN = "未知"

    /** 起播后的密集窗口与它的节奏。 */
    const val FAST_WINDOW_MS = 60_000L
    const val FAST_INTERVAL_MS = 5_000L

    /** 稳定期的节奏。 */
    const val SLOW_INTERVAL_MS = 30_000L

    /** 丢帧率的"高"判据（%）：与自愈闸门用同一个数，日志与动作不会各说一套。 */
    const val HIGH_DROP_RATE_PERCENT = 15.0

    /**
     * 一拍的全部输入。null = 这一拍读不到（引擎没这个计数器 / 没采到），
     * 由 [line] 写成 [UNKNOWN]。
     */
    data class Sample(
        val engine: String,
        val droppedFrames: Int? = null,
        val decodedFrames: Int? = null,
        val loadSpeedBytesPerSec: Double? = null,
        val bufferSeconds: Double? = null,
        val audioUnderruns: Int? = null,
        val videoQueue: Int? = null,
    ) {
        /** 丢帧率（%），两个计数器都在时才算得出来。 */
        val dropRatePercent: Double?
            get() = dropRatePercent(droppedFrames, decodedFrames)
    }

    /** 固定格式：播放卡顿：engine=… 丢帧=… 已解码=… 丢帧率=…% 加载速度=… 缓冲=… 音频欠载=… 视频队列=… */
    fun line(sample: Sample): String = PREFIX +
        "engine=" + engineText(sample.engine) +
        " 丢帧=" + countText(sample.droppedFrames) +
        " 已解码=" + countText(sample.decodedFrames) +
        " 丢帧率=" + rateText(sample.dropRatePercent) +
        " 加载速度=" + speedText(sample.loadSpeedBytesPerSec) +
        " 缓冲=" + secondsText(sample.bufferSeconds) +
        " 音频欠载=" + countText(sample.audioUnderruns) +
        " 视频队列=" + countText(sample.videoQueue)

    /**
     * 丢帧率（%）= 丢帧 / (丢帧 + 已解码)。
     *
     * 分母用"该出现的帧数"而不是"已解码帧数"：两者相差的正是被丢掉的那些帧，用后者算出来的
     * 比例会系统性偏小（4K 上丢 15% 会读成 13%）。两个计数器缺一个、或总数为 0（还没出过帧）时
     * 返回 null —— 这一拍没有比率，而不是 0%。
     */
    fun dropRatePercent(droppedFrames: Int?, decodedFrames: Int?): Double? {
        if (droppedFrames == null || decodedFrames == null) return null
        val dropped = droppedFrames.coerceAtLeast(0)
        val decoded = decodedFrames.coerceAtLeast(0)
        val total = dropped + decoded
        if (total <= 0) return null
        return dropped.toDouble() * 100.0 / total.toDouble()
    }

    /** 从起播（首帧）算起，这一拍该用哪个间隔。 */
    fun intervalMs(playbackElapsedMs: Long): Long =
        if (playbackElapsedMs < FAST_WINDOW_MS) FAST_INTERVAL_MS else SLOW_INTERVAL_MS

    /**
     * 这一拍该不该打。首拍（[lastAt] <= 0）立刻打：用户说的"起播就卡"必须在第一个 5 秒内留下证据，
     * 而不是等到 10 秒。
     */
    fun due(now: Long, startedAt: Long, lastAt: Long): Boolean {
        if (startedAt <= 0L) return false
        if (now < startedAt) return false
        if (lastAt <= 0L) return true
        return now - lastAt >= intervalMs(now - startedAt)
    }

    /** 2.4%；没有比率 → [UNKNOWN]（不是 0.0%）。 */
    fun rateText(percent: Double?): String {
        if (percent == null || !percent.isFinite()) return UNKNOWN
        return String.format(Locale.US, "%.1f%%", percent.coerceAtLeast(0.0))
    }

    /** 3.1MB/s 或 512KB/s；null / 非正数 → [UNKNOWN]（0 B/s 会读成"完全没有数据"，那是另一件事）。 */
    fun speedText(bytesPerSec: Double?): String {
        if (bytesPerSec == null || !bytesPerSec.isFinite() || bytesPerSec <= 0.0) return UNKNOWN
        val mega = bytesPerSec / (1024.0 * 1024.0)
        return if (mega >= 1.0) {
            String.format(Locale.US, "%.1fMB/s", mega)
        } else {
            String.format(Locale.US, "%.0fKB/s", bytesPerSec / 1024.0)
        }
    }

    /** 4.2s；null / 负数 → [UNKNOWN]。0.0s 是真实的"缓冲见底"，必须能读出来。 */
    fun secondsText(seconds: Double?): String {
        if (seconds == null || !seconds.isFinite() || seconds < 0.0) return UNKNOWN
        return String.format(Locale.US, "%.1fs", seconds)
    }

    fun countText(value: Int?): String =
        if (value == null || value < 0) UNKNOWN else value.toString()

    private fun engineText(engine: String?): String =
        StartupTimeline.engineText(engine)
}
