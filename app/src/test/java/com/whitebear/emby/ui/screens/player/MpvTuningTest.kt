package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 弱机调优组：写了哪些 mpv 选项、哪些**故意不写**、以及"这一次到底写了什么"的那一行日志。
 *
 * 这一组的价值全在"别写错"上——写错一个名字 mpv 会用自己的默认值而播放照旧，症状不会有任何变化，
 * 只有 logcat 里那个非 0 的返回码能看出来。所以格式与集合在这里逐项钉住。
 */
class MpvTuningTest {

    private fun keys(pairs: List<Pair<String, String>>): List<String> = pairs.map { it.first }

    private fun value(pairs: List<Pair<String, String>>, key: String): String? =
        pairs.firstOrNull { it.first == key }?.second

    @Test
    fun `the always applied group keeps audio first and the decoder threads automatic`() {
        val always = MpvTuning.alwaysOptions()
        // framedrop=vo：解码跟不上就丢帧，而不是整条管线停下来等（默认 no 会"整个卡住"）。
        assertEquals("vo", value(always, "framedrop"))
        // video-sync=audio：时钟压在音频设备上，画面追声音。
        assertEquals("audio", value(always, "video-sync"))
        // vd-lavc-threads=0 = 自动；钉死 4 的那一版真机首帧多了 1.7s。
        assertEquals("0", value(always, "vd-lavc-threads"))
        // 两项 mpv 默认就是 no，显式写出来是防回归（deband / interpolation 都是逐帧的额外负载）。
        assertEquals("no", value(always, "deband"))
        assertEquals("no", value(always, "interpolation"))
        assertEquals(
            listOf("framedrop", "video-sync", "vd-lavc-threads", "deband", "interpolation"),
            keys(always),
        )
    }

    @Test
    fun `the cheap scalers are only written for the software decode plan`() {
        val software = MpvTuning.options(softwareDecode = true)
        assertEquals("bilinear", value(software, "scale"))
        assertEquals("bilinear", value(software, "cscale"))
        assertEquals("bilinear", value(software, "dscale"))
        // 软件档的 HDR：不算峰值、用 clip 截断，省算力。
        assertEquals("clip", value(software, "tone-mapping"))
        assertEquals("no", value(software, "hdr-compute-peak"))

        // 硬件档一个字都不改：那条路上的缩放/色调映射是已经验证过的画面。
        val hardware = MpvTuning.options(softwareDecode = false)
        assertFalse(keys(hardware).contains("scale"))
        assertFalse(keys(hardware).contains("cscale"))
        assertFalse(keys(hardware).contains("dscale"))
        assertFalse(keys(hardware).contains("tone-mapping"))
        assertFalse(keys(hardware).contains("hdr-compute-peak"))
        // 但硬件档照样吃 always 那一组。
        assertEquals("vo", value(hardware, "framedrop"))
    }

    @Test
    fun `the historical slow values are never reintroduced by this group`() {
        // 真机对照：cache-secs/readahead/probesize 往小改**更慢**（v13 4707ms → v14 6404ms）。
        // 这一组是"起来之后"的策略，必须与起播窗口那几个数完全无关。
        val forbidden = setOf(
            "cache-secs",
            "cache",
            "cache-pause",
            "cache-pause-wait",
            "demuxer-readahead-secs",
            "demuxer-lavf-probesize",
            "demuxer-max-bytes",
            "demuxer-max-back-bytes",
        )
        for (software in listOf(true, false)) {
            val written = keys(MpvTuning.options(software))
            assertTrue("这一组碰了起播窗口：" + written, written.none { forbidden.contains(it) })
        }
        // 线程数也不许再被钉成 4。
        for (software in listOf(true, false)) {
            assertFalse(MpvTuning.options(software).any { it.first == "vd-lavc-threads" && it.second == "4" })
        }
    }

    @Test
    fun `the tuning log line carries the value and the return code of every option`() {
        val line = MpvTuning.logLine(
            listOf(
                MpvTuning.Written("framedrop", "vo", 0),
                MpvTuning.Written("scale", "bilinear", -2),
            ),
        )
        assertEquals("mpv 弱机调优选项（0=接受）：framedrop=vo(0) scale=bilinear(-2)", line)
    }
}

/** `mpv 播放诊断：…` 那一行：格式、读不到的写法、以及 5s / plan 变更的节流。 */
class MpvPlaybackDiagnosticsTest {

    @Test
    fun `the steady state line matches the agreed format`() {
        val line = MpvPlaybackDiagnostics.line(
            plan = "gpu-mc",
            hwdecCurrent = "mediacodec",
            voConfigured = true,
            outWidth = 3840,
            outHeight = 1604,
            fps = 23.976,
            decoderDrops = 0,
            voDrops = 0,
            cacheSeconds = 4.2,
            bufferingState = 100,
        )
        assertEquals(
            "mpv 播放诊断：plan=gpu-mc hwdec-current=mediacodec vo-configured=yes vo=3840x1604 " +
                "fps=23.98 丢帧=0/0 缓存=4.2s 归因=解码/渲染",
            line,
        )
    }

    @Test
    fun `unreadable properties say so instead of pretending to be zero`() {
        val line = MpvPlaybackDiagnostics.line(
            plan = "embed-mc",
            hwdecCurrent = null,
            voConfigured = null,
            outWidth = 0,
            outHeight = 0,
            fps = null,
            decoderDrops = null,
            voDrops = null,
            cacheSeconds = null,
            bufferingState = null,
        )
        assertEquals(
            "mpv 播放诊断：plan=embed-mc hwdec-current=读回失败 vo-configured=读回失败 vo=读回失败 " +
                "fps=读回失败 丢帧=读回失败/读回失败 缓存=读回失败 归因=解码/渲染",
            line,
        )
        assertTrue(line.startsWith(MpvPlaybackDiagnostics.PREFIX))
    }

    @Test
    fun `the first line of a playback is emitted immediately and then every five seconds`() {
        // 首次（每次 loadfile 都重置成 0）：立刻打，需求要的"每次播放的第一条 plan"。
        assertTrue(MpvPlaybackDiagnostics.due(lastEmittedAt = 0L, now = 1_000L, planChanged = false))
        assertEquals(5_000L, MpvPlaybackDiagnostics.INTERVAL_MS)
        // 未到间隔：不打。
        assertFalse(MpvPlaybackDiagnostics.due(lastEmittedAt = 1_000L, now = 5_999L, planChanged = false))
        // 到点：打。
        assertTrue(MpvPlaybackDiagnostics.due(lastEmittedAt = 1_000L, now = 6_000L, planChanged = false))
        // plan 变更：不等间隔，立刻再打一条（这一条才说明这场落在哪一档）。
        assertTrue(MpvPlaybackDiagnostics.due(lastEmittedAt = 5_990L, now = 6_000L, planChanged = true))
    }

    @Test
    fun `a resolution needs both numbers`() {
        assertEquals("1920x1080", MpvPlaybackDiagnostics.resolution(1920, 1080))
        assertEquals(DecodeObservability.UNREAD, MpvPlaybackDiagnostics.resolution(1920, 0))
    }
}

/** 卡顿归因：缓存见底 → 网络/缓存，否则解码/渲染；"长期"要连续两次诊断采样。 */
class MpvStallAttributionTest {

    @Test
    fun `a cache under one second is blamed on the network`() {
        assertEquals(MpvStallAttribution.NETWORK, MpvStallAttribution.verdict(0.3, 100))
        // 恰好 1s 不算"见底"。
        assertEquals(MpvStallAttribution.DECODE, MpvStallAttribution.verdict(1.0, 100))
        assertEquals(MpvStallAttribution.DECODE, MpvStallAttribution.verdict(6.5, 100))
    }

    @Test
    fun `mpv rebuffering below one hundred is the same verdict`() {
        assertEquals(MpvStallAttribution.NETWORK, MpvStallAttribution.verdict(8.0, 42))
        assertEquals(MpvStallAttribution.DECODE, MpvStallAttribution.verdict(8.0, 100))
    }

    @Test
    fun `no evidence never becomes a network verdict`() {
        // 读不到就是读不到：没有证据时不改归因，默认落在解码/渲染（丢帧计数才是那一侧的判据）。
        assertEquals(MpvStallAttribution.DECODE, MpvStallAttribution.verdict(null, null))
    }

    @Test
    fun `the sustained verdict needs two consecutive low samples`() {
        val tracker = MpvStallAttribution.Tracker()
        assertFalse(tracker.observe(0.4, 100))
        assertEquals(1, tracker.streak)
        assertTrue(tracker.observe(0.4, 100))
        assertEquals(2, tracker.streak)
        // 中途缓回来一次就清零：一次抖动不是"长期"。
        assertFalse(tracker.observe(6.0, 100))
        assertEquals(0, tracker.streak)
        assertFalse(tracker.observe(0.2, 30))
    }

    @Test
    fun `the attribution lines use the agreed words`() {
        assertEquals("mpv 卡顿归因=网络/缓存", MpvStallAttribution.line(MpvStallAttribution.NETWORK))
        assertEquals("mpv 卡顿归因=解码/渲染", MpvStallAttribution.line(MpvStallAttribution.DECODE))
        assertEquals(
            "（连续 2 次诊断采样，缓存=0.3s cache-buffering-state=42）",
            MpvStallAttribution.evidence(0.3, 42, 2),
        )
        assertEquals(DecodeObservability.UNREAD, MpvStallAttribution.cacheText(null))
    }
}
