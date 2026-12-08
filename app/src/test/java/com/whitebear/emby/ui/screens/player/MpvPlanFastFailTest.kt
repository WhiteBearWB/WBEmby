package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 硬件档**快失败**的回归：判据、预算、以及那行能一眼确认的日志。
 *
 * 真机症状：1080p 也要先卡十几秒才顺。那十几秒是逐个硬件档试探的时间总和（每档等看门狗 4s +
 * 重设尺寸宽限 1.5s）。这里钉住新的判据：硬件档 2.0s 内只要"VO 没建出输出"或"硬解没被用上"，
 * 就立刻判这一档失败；软件档不受影响（它本来就要慢慢准备）。
 */
class MpvPlanFastFailTest {

    @Test
    fun `the budget is two seconds`() {
        assertEquals(2_000L, MpvPlanFastFail.BUDGET_MS)
        assertEquals("2.0s", MpvPlanFastFail.waitedText(MpvPlanFastFail.BUDGET_MS))
    }

    @Test
    fun `a hardware plan fails as soon as the budget is spent without a vo`() {
        assertTrue(
            MpvPlanFastFail.shouldFail(
                hardware = true,
                waitedMs = MpvPlanFastFail.BUDGET_MS,
                trackCount = 2,
                voConfigured = false,
                hwdecCurrent = "mediacodec",
            ),
        )
    }

    @Test
    fun `a hardware plan fails when hardware decoding was never engaged`() {
        assertTrue(
            MpvPlanFastFail.shouldFail(
                hardware = true,
                waitedMs = 2_400L,
                trackCount = 3,
                voConfigured = true,
                hwdecCurrent = "no",
            ),
        )
        assertTrue(MpvPlanFastFail.hardwareUnused(null))
        assertTrue(MpvPlanFastFail.hardwareUnused("  "))
        assertTrue(MpvPlanFastFail.hardwareUnused("no"))
        assertTrue(MpvPlanFastFail.hardwareUnused(" NO "))
        assertFalse(MpvPlanFastFail.hardwareUnused("mediacodec"))
        assertFalse(MpvPlanFastFail.hardwareUnused("mediacodec-copy"))
    }

    @Test
    fun `a working hardware plan is never failed early`() {
        assertFalse(
            MpvPlanFastFail.shouldFail(
                hardware = true,
                waitedMs = 2_000L,
                trackCount = 2,
                voConfigured = true,
                hwdecCurrent = "mediacodec",
            ),
        )
    }

    @Test
    fun `the budget is not spent yet`() {
        assertFalse(
            MpvPlanFastFail.shouldFail(
                hardware = true,
                waitedMs = MpvPlanFastFail.BUDGET_MS - 1L,
                trackCount = 2,
                voConfigured = false,
                hwdecCurrent = "no",
            ),
        )
    }

    @Test
    fun `the file has not opened yet so hwdec is not evidence`() {
        // track-list 还是 0 = 文件根本没打开：这一拍的 hwdec-current 必然是空，不是"硬解失败"。
        assertFalse(
            MpvPlanFastFail.shouldFail(
                hardware = true,
                waitedMs = 5_000L,
                trackCount = 0,
                voConfigured = false,
                hwdecCurrent = null,
            ),
        )
    }

    @Test
    fun `a software plan keeps its original startup budget`() {
        // gpu-soft（hwdec=no）首帧本来就要 4.7s，快失败它会永远被判死。
        assertFalse(
            MpvPlanFastFail.shouldFail(
                hardware = false,
                waitedMs = 9_000L,
                trackCount = 2,
                voConfigured = false,
                hwdecCurrent = "no",
            ),
        )
    }

    @Test
    fun `every plan of the table is classified the same way as the ladder`() {
        VO_PLANS.forEach { plan ->
            val expected = plan.hardwareDecode()
            val actual = MpvPlanFastFail.shouldFail(
                hardware = plan.hardwareDecode(),
                waitedMs = MpvPlanFastFail.BUDGET_MS,
                trackCount = 1,
                voConfigured = false,
                hwdecCurrent = "no",
            )
            assertEquals(plan.id, expected, actual)
        }
    }

    @Test
    fun `the log line carries plan wait and both read-backs`() {
        val line = MpvPlanFastFail.line(
            planId = "gpu-mc",
            waitedMs = MpvPlanFastFail.BUDGET_MS,
            voConfigured = false,
            hwdecCurrent = "no",
        )
        assertEquals(
            "libmpv plan 快失败：plan=gpu-mc 等待=2.0s vo-configured=false hwdec-current=no",
            line,
        )
    }

    @Test
    fun `an unreadable property is spelled like the rest of the probe logs`() {
        val line = MpvPlanFastFail.line("embed-mc", 2_050L, null, null)
        assertTrue(line.contains("等待=2.1s"))
        assertTrue(line.contains("vo-configured=null"))
        assertTrue(line.contains("hwdec-current=" + VoProbeState.UNREAD))
    }
}
