package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放卡顿那一行：**节奏（5s / 30s）与"未知"兜底**。
 *
 * 节奏错了，用户说的"起播就卡"会在日志里消失（第一行太晚）；兜底错了，读不到的项会变成 0，
 * 于是"丢帧 0 / 音频欠载 0"这种假证据会把结论推向"一切正常"。
 */
class StallTelemetryTest {

    @Test
    fun `the first sample lands immediately and then every five seconds`() {
        assertTrue(StallTelemetry.due(now = 1_000L, startedAt = 1_000L, lastAt = 0L))
        assertFalse(StallTelemetry.due(now = 5_999L, startedAt = 1_000L, lastAt = 1_000L))
        assertTrue(StallTelemetry.due(now = 6_000L, startedAt = 1_000L, lastAt = 1_000L))
    }

    @Test
    fun `after the first minute the cadence drops to thirty seconds`() {
        val startedAt = 1_000L
        // 起播后 61 秒：间隔变成 30 秒。
        assertFalse(StallTelemetry.due(now = 62_000L, startedAt = startedAt, lastAt = 40_000L))
        assertTrue(StallTelemetry.due(now = 70_000L, startedAt = startedAt, lastAt = 40_000L))
        assertEquals(StallTelemetry.FAST_INTERVAL_MS, StallTelemetry.intervalMs(59_000L))
        assertEquals(StallTelemetry.SLOW_INTERVAL_MS, StallTelemetry.intervalMs(60_000L))
    }

    @Test
    fun `nothing is sampled before the playback is ready`() {
        assertFalse(StallTelemetry.due(now = 9_000L, startedAt = 0L, lastAt = 0L))
        assertFalse(StallTelemetry.due(now = 500L, startedAt = 1_000L, lastAt = 0L))
    }

    @Test
    fun `the drop rate is dropped over the frames that should have been shown`() {
        // 分母是"该出现的帧数" = 丢帧 + 已解码（12 / 492 = 2.44%），不是 12 / 480。
        assertEquals(2.439, StallTelemetry.dropRatePercent(12, 480)!!, 0.001)
        assertEquals(0.0, StallTelemetry.dropRatePercent(0, 480)!!, 0.0001)
        // 一个计数器都没有 / 还没出过帧：没有比率（不是 0%）。
        assertNull(StallTelemetry.dropRatePercent(null, 480))
        assertNull(StallTelemetry.dropRatePercent(12, null))
        assertNull(StallTelemetry.dropRatePercent(0, 0))
    }

    @Test
    fun `an unreadable sample writes the word unknown everywhere`() {
        val line = StallTelemetry.line(StallTelemetry.Sample(engine = StartupTimeline.ENGINE_MPV))
        assertEquals(
            "播放卡顿：engine=mpv 丢帧=未知 已解码=未知 丢帧率=未知 加载速度=未知 缓冲=未知 " +
                "音频欠载=未知 视频队列=未知",
            line,
        )
    }

    @Test
    fun `a measured sample keeps zero where zero is real`() {
        val line = StallTelemetry.line(
            StallTelemetry.Sample(
                engine = "exo",
                droppedFrames = 12,
                decodedFrames = 480,
                loadSpeedBytesPerSec = 3.2 * 1024 * 1024,
                bufferSeconds = 0.0,
                audioUnderruns = 0,
                videoQueue = null,
            ),
        )
        assertEquals(
            "播放卡顿：engine=exo 丢帧=12 已解码=480 丢帧率=2.4% 加载速度=3.2MB/s 缓冲=0.0s " +
                "音频欠载=0 视频队列=未知",
            line,
        )
    }

    @Test
    fun `the field order is fixed`() {
        val labels = listOf(
            "engine=",
            "丢帧=",
            "已解码=",
            "丢帧率=",
            "加载速度=",
            "缓冲=",
            "音频欠载=",
            "视频队列=",
        )
        val line = StallTelemetry.line(StallTelemetry.Sample(engine = "exo"))
        val positions = labels.map { label -> line.indexOf(label) }
        assertEquals(true, positions.all { it >= 0 })
        assertEquals(positions.sorted(), positions)
    }

    @Test
    fun `a zero byte rate is unknown while a zero buffer is zero`() {
        // 0 B/s 会被读成"完全没有数据"，而这一拍只是读不到速率 —— 两件事。
        assertEquals(StallTelemetry.UNKNOWN, StallTelemetry.speedText(0.0))
        assertEquals(StallTelemetry.UNKNOWN, StallTelemetry.speedText(null))
        assertEquals("512KB/s", StallTelemetry.speedText(512.0 * 1024))
        assertEquals("0.0s", StallTelemetry.secondsText(0.0))
        assertEquals(StallTelemetry.UNKNOWN, StallTelemetry.secondsText(-1.0))
    }

    @Test
    fun `the mpv sample sums both drop counters`() {
        val stats = MpvStallStats(voDrops = 120, decoderDrops = 30, decodedFrames = 1450)
        assertEquals(150, stats.droppedTotal())
        assertEquals(9.375, stats.dropRatePercent()!!, 0.0001)
        // 一个计数器读到、另一个读不到：只算读到的那一个，不补 0 也不放弃整行。
        assertEquals(120, MpvStallStats(voDrops = 120).droppedTotal())
        assertNull(MpvStallStats().droppedTotal())
    }
}
