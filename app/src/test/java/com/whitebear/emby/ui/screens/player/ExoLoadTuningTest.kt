package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ExoPlayer 缓冲档位：**只有高码率才抬门槛**，字节红线不变。
 *
 * 抬错的症状是双向的：低码率也抬 → 1080p 起播白等一秒；高码率不抬 → 40Mbps 片源出画即缓冲。
 */
class ExoLoadTuningTest {

    private val mb = 1024 * 1024
    private val mbps = 1_000_000L

    @Test
    fun `a normal bitrate keeps the media3 defaults`() {
        val params = ExoLoadTuning.params(lowRam = false, bitrateBitsPerSecond = 10 * mbps, bufferBytes = 128 * mb)
        assertEquals(1_000, params.bufferForPlaybackMs)
        assertEquals(2_000, params.bufferForRebufferMs)
        assertEquals(15_000, params.minBufferMs)
        assertEquals(60_000, params.maxBufferMs)
        assertEquals(15_000, params.backBufferMs)
        assertFalse(params.highBitrate)
    }

    @Test
    fun `twenty megabits is already the high bitrate tier`() {
        assertTrue(ExoLoadTuning.isHighBitrate(20 * mbps))
        assertFalse(ExoLoadTuning.isHighBitrate(20 * mbps - 1))
        val params = ExoLoadTuning.params(lowRam = false, bitrateBitsPerSecond = 20 * mbps, bufferBytes = 128 * mb)
        // 需求：起播 1500~2500ms（这里取 2000）、重缓冲后 3000ms、maxBufferMs 调大。
        assertTrue(params.bufferForPlaybackMs in 1_500..2_500)
        assertEquals(3_000, params.bufferForRebufferMs)
        assertEquals(90_000, params.maxBufferMs)
        assertTrue(params.highBitrate)
    }

    @Test
    fun `a low ram device keeps its smaller window even at high bitrate`() {
        val params = ExoLoadTuning.params(lowRam = true, bitrateBitsPerSecond = 40 * mbps, bufferBytes = 64 * mb)
        assertEquals(10_000, params.minBufferMs)
        assertEquals(60_000, params.maxBufferMs)
        assertEquals(8_000, params.backBufferMs)
        assertEquals(2_000, params.bufferForPlaybackMs)
    }

    @Test
    fun `the byte red line is passed through untouched`() {
        // 时间窗口放大之后，兜住 32 位进程内存的仍然是字节红线（[ExoBufferBudget]）。
        assertEquals(
            128 * mb,
            ExoLoadTuning.params(lowRam = false, bitrateBitsPerSecond = 80 * mbps, bufferBytes = 128 * mb).bufferBytes,
        )
        assertEquals(
            64 * mb,
            ExoLoadTuning.params(lowRam = true, bitrateBitsPerSecond = 80 * mbps, bufferBytes = 64 * mb).bufferBytes,
        )
    }

    @Test
    fun `an unknown bitrate stays on the standard tier`() {
        val params = ExoLoadTuning.params(lowRam = false, bitrateBitsPerSecond = null, bufferBytes = 128 * mb)
        assertFalse(params.highBitrate)
        assertEquals(1_000, params.bufferForPlaybackMs)
    }

    @Test
    fun `the log line names the tier and the byte ceiling`() {
        val high = ExoLoadTuning.logLine(
            ExoLoadTuning.params(lowRam = false, bitrateBitsPerSecond = 40 * mbps, bufferBytes = 128 * mb),
            lowRam = false,
        )
        assertEquals(
            "ExoPlayer 缓冲参数：min=15000ms max=90000ms 起播=2000ms 重缓冲后=3000ms 回退缓冲=15000ms " +
                "码率档=高码率(>=20Mbps) 字节上限=128MB 低内存=否",
            high,
        )
        val standard = ExoLoadTuning.logLine(
            ExoLoadTuning.params(lowRam = true, bitrateBitsPerSecond = 8 * mbps, bufferBytes = 64 * mb),
            lowRam = true,
        )
        assertTrue(standard.contains("码率档=标准"))
        assertTrue(standard.contains("字节上限=64MB 低内存=是"))
    }
}
