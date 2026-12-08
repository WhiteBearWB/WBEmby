package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 起播参数的回归：v13 的三个取值（真机 4707ms 首帧那一版）与那一行汇总日志。
 *
 * 这三个数改错不会有异常，只会让起播变慢 —— 真机上同一台机器、同一条 deep link：
 *  - v13（5 / 8 / 1.5M，不覆盖 vd-lavc-threads）：起播总耗时 5525ms、loadfile→首帧 4707ms；
 *  - v14（2 / 2 / 512K / vd-lavc-threads=4）：退化到 7588ms / 6404ms。
 * 所以"把缓存窗口往小调"在这台设备上是反向优化，钉在这里防止再被调一次。
 */
class StartupTuningTest {

    @Test
    fun `the three startup values are the v13 ones`() {
        assertEquals("5", MpvPlayer.STARTUP_CACHE_SECS)
        assertEquals("8", MpvPlayer.STARTUP_READAHEAD_SECS)
        // 1.5MB
        assertEquals("1572864", MpvPlayer.LAVF_PROBE_BYTES)
    }

    @Test
    fun `the tuning line reports the three values that were written`() {
        assertEquals(
            "起播参数（软解调优）：cache-secs=5 readahead=8 probesize=1.5M",
            SoftDecodeTuning.line(
                cacheSecs = MpvPlayer.STARTUP_CACHE_SECS,
                readaheadSecs = MpvPlayer.STARTUP_READAHEAD_SECS,
                probeBytes = MpvPlayer.LAVF_PROBE_BYTES,
            ),
        )
    }

    @Test
    fun `the thread count is gone from the tuning line`() {
        // 解码线程数交回 mpv 自动：日志里再出现 vd-lavc-threads 就说明有人把覆盖加回去了。
        val line = SoftDecodeTuning.line(cacheSecs = "5", readaheadSecs = "8", probeBytes = "1572864")
        assertTrue(!line.contains("threads"))
    }

    @Test
    fun `a sub-mebibyte probe size stays in kilobytes and a stray value is echoed`() {
        assertEquals(
            "起播参数（软解调优）：cache-secs=5 readahead=8 probesize=512K",
            SoftDecodeTuning.line(cacheSecs = "5", readaheadSecs = "8", probeBytes = "524288"),
        )
        assertEquals(
            "起播参数（软解调优）：cache-secs=5 readahead=8 probesize=2M",
            SoftDecodeTuning.line(cacheSecs = "5", readaheadSecs = "8", probeBytes = "2097152"),
        )
        assertTrue(
            SoftDecodeTuning.line(cacheSecs = "5", readaheadSecs = "8", probeBytes = "default")
                .contains("probesize=default"),
        )
    }
}
