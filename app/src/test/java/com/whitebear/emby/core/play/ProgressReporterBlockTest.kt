package com.whitebear.emby.core.play

import com.whitebear.emby.support.BlockedReportRepository
import com.whitebear.emby.support.FailingReportRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 423/429 短路：服务器说"这台设备的会话额度满了"时，ProgressReporter 必须把这一场判死并交出一个
 * 可诊断的原因，调用方（进度心跳循环）据此停掉循环 —— 而不是每 10s 再去撞一次。
 */
class ProgressReporterBlockTest {

    @Test
    fun a423StopsTheSessionAndLeavesADiagnosableReason() {
        val blocked = BlockedReportRepository(423)
        val reporter = ProgressReporter(blocked)
        runBlocking {
            reporter.start("item", "ps", 0L, "DirectPlay", null).join()
            assertEquals("Start 被 423 拒掉就必须立刻判定这一场作废", "423 设备/并发受限", reporter.blockedReason)
            assertEquals(
                "进度上报：停止（原因=423 设备/并发受限）",
                reportBlockedLogLine(reporter.blockedReason!!),
            )
            // 循环停在半路上的一次也照样上报失败：仍然只留一个原因，不抛给调用方
            reporter.progress("item", "ps", 1L, false, "DirectPlay", null).join()
            assertEquals("423 设备/并发受限", reporter.blockedReason)
        }
        reporter.cancel()
        assertTrue("失败仍然只发生在上报通道里，不会被抛给播放器", blocked.attempts >= 2)
    }

    @Test
    fun a429IsAlsoShortCircuited() {
        val reporter = ProgressReporter(BlockedReportRepository(429))
        runBlocking { reporter.start("item", "ps", 0L, "DirectPlay", null).join() }
        reporter.cancel()
        assertEquals("429 请求受限", reporter.blockedReason)
        assertEquals("进度上报：停止（原因=429 请求受限）", reportBlockedLogLine("429 请求受限"))
    }

    /** 普通网络故障不清屏：它不是"这台设备被封了"，心跳必须照旧。 */
    @Test
    fun anOrdinaryFailureDoesNotBlockTheSession() {
        val reporter = ProgressReporter(FailingReportRepository())
        runBlocking {
            reporter.start("item", "ps", 0L, "DirectPlay", null).join()
            reporter.progress("item", "ps", 1L, false, "DirectPlay", null).join()
        }
        reporter.cancel()
        assertNull(reporter.blockedReason)
    }

    /** 新一场开始时复位：上一场被判限流不该把这一场也一起关掉。 */
    @Test
    fun aNewStartClearsThePreviousBlock() {
        val reporter = ProgressReporter(BlockedReportRepository(423))
        runBlocking { reporter.start("item", "ps", 0L, "DirectPlay", null).join() }
        assertEquals("423 设备/并发受限", reporter.blockedReason)
        reporter.resetBlock()
        assertNull(reporter.blockedReason)
        reporter.cancel()
    }

    @Test
    fun onlyLimitStatusesAreBlocking() {
        assertEquals("423 设备/并发受限", reportBlockedReason(423))
        assertEquals("429 请求受限", reportBlockedReason(429))
        assertNull(reportBlockedReason(0))
        assertNull(reportBlockedReason(401))
        assertNull(reportBlockedReason(500))
    }
}
