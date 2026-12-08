package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 卡顿归因 A/B/C：**把"带宽不够"和"解码不够"用数字分开**。
 *
 * 两个引擎同时卡，说明大概率不是引擎选择问题。判定只读四个数：加载速度、码率、缓冲秒数、丢帧率
 * （音频欠载是 B 的必要条件之一）。这里的每个边界都必须"不满足即不成立"—— 阈值模糊一次，结论就会
 * 在两个方向上都错。
 */
class StallVerdictTest {

    /** 1MB/s（缓冲速率的口径是字节/秒）。 */
    private val oneMbPerSec = 1024.0 * 1024.0

    /** 20Mbps 的 1.2 倍需要多少 B/s（= 3_000_000）。 */
    private val twentyNeeded = 20_000_000.0 * StallVerdict.LOAD_SPEED_MARGIN / 8.0

    @Test
    fun `slow loading with a healthy decoder is case A`() {
        val kind = StallVerdict.classify(
            loadSpeedBytesPerSec = oneMbPerSec,
            bitrateBitsPerSecond = 20_000_000L,
            bufferSeconds = 4.0,
            dropRatePercent = 0.5,
            audioUnderruns = 0,
        )
        assertEquals(StallVerdict.Kind.BANDWIDTH, kind)
        assertEquals("A 带宽不足", StallVerdict.text(kind))
    }

    @Test
    fun `a buffer that keeps dropping to zero is case A even when the speed looks fine`() {
        val kind = StallVerdict.classify(
            loadSpeedBytesPerSec = 10 * oneMbPerSec,
            bitrateBitsPerSecond = 20_000_000L,
            bufferSeconds = 0.4,
            dropRatePercent = null,
            audioUnderruns = null,
        )
        assertEquals(StallVerdict.Kind.BANDWIDTH, kind)
    }

    @Test
    fun `a high drop rate with a full buffer and no audio underrun is case B`() {
        val kind = StallVerdict.classify(
            loadSpeedBytesPerSec = 10 * oneMbPerSec,
            bitrateBitsPerSecond = 40_000_000L,
            bufferSeconds = 6.0,
            dropRatePercent = 22.5,
            audioUnderruns = 0,
        )
        assertEquals(StallVerdict.Kind.DECODE, kind)
        assertEquals("B 解码能力不足", StallVerdict.text(kind))
    }

    @Test
    fun `both conditions are case C`() {
        val kind = StallVerdict.classify(
            loadSpeedBytesPerSec = oneMbPerSec,
            bitrateBitsPerSecond = 40_000_000L,
            bufferSeconds = 6.0,
            dropRatePercent = 30.0,
            audioUnderruns = 0,
        )
        assertEquals(StallVerdict.Kind.BOTH, kind)
        assertEquals("C 两者都有", StallVerdict.text(kind))
    }

    @Test
    fun `everything healthy is normal`() {
        assertEquals(
            StallVerdict.Kind.NORMAL,
            StallVerdict.classify(
                loadSpeedBytesPerSec = 10 * oneMbPerSec,
                bitrateBitsPerSecond = 20_000_000L,
                bufferSeconds = 6.0,
                dropRatePercent = 1.0,
                audioUnderruns = 0,
            ),
        )
    }

    @Test
    fun `the drop rate boundary is strictly greater than fifteen percent`() {
        // 正好 15% 不算 B（否则每一次轻微掉帧都会被当成解码问题）。
        assertEquals(false, decodeBound(dropRate = StallVerdict.HIGH_DROP_RATE_PERCENT))
        assertEquals(true, decodeBound(dropRate = StallVerdict.HIGH_DROP_RATE_PERCENT + 0.1))
    }

    @Test
    fun `three seconds of buffer is already sufficient`() {
        assertEquals(true, decodeBound(dropRate = 20.0, buffer = StallVerdict.SUFFICIENT_BUFFER_SECONDS))
        assertEquals(false, decodeBound(dropRate = 20.0, buffer = StallVerdict.SUFFICIENT_BUFFER_SECONDS - 0.1))
    }

    @Test
    fun `an audio underrun vetoes case B`() {
        // 欠载 > 0 说明音频也在挨饿：那是带宽/调度问题，不能归给解码器。
        assertEquals(false, decodeBound(dropRate = 30.0, audioUnderruns = 2))
        // 读不到欠载计数（mpv 没有这个计数器）时不否决。
        assertEquals(true, decodeBound(dropRate = 30.0, audioUnderruns = null))
    }

    @Test
    fun `exactly the required load speed is not bandwidth bound`() {
        // 判定是"小于 1.2 倍"，正好等于不算。
        assertEquals(false, StallVerdict.bandwidthBound(twentyNeeded, 20_000_000L, 4.0))
        assertEquals(true, StallVerdict.bandwidthBound(twentyNeeded - 1.0, 20_000_000L, 4.0))
    }

    @Test
    fun `no evidence at all is unknown never normal`() {
        val kind = StallVerdict.classify(
            loadSpeedBytesPerSec = null,
            bitrateBitsPerSecond = null,
            bufferSeconds = null,
            dropRatePercent = null,
            audioUnderruns = null,
        )
        assertEquals(StallVerdict.Kind.UNKNOWN, kind)
        assertEquals("证据不足", StallVerdict.text(kind))
    }

    @Test
    fun `the verdict line carries the four key numbers`() {
        val line = StallVerdict.line(
            kind = StallVerdict.Kind.BANDWIDTH,
            loadSpeedBytesPerSec = oneMbPerSec,
            bitrateBitsPerSecond = 40_000_000L,
            bufferSeconds = 0.4,
            dropRatePercent = 3.0,
        )
        assertEquals(
            "卡顿结论：A 带宽不足（加载速度=1.0MB/s 码率=40.0Mbps 缓冲=0.4s 丢帧率=3.0%）",
            line,
        )
    }

    private fun decodeBound(
        dropRate: Double,
        buffer: Double = 6.0,
        audioUnderruns: Int? = 0,
    ): Boolean? = StallVerdict.decodeBound(dropRate, buffer, audioUnderruns)
}
