package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记住"本机硬件档不可用"之后的**探测顺序**回归：下一场一张硬件档都不进。
 *
 * 用户实测的十几秒就是逐个硬件档试探的时间总和，所以这条记忆唯一的价值就是把那一段抹掉；同时不能
 * 把软件档也抹掉（软件档是 mpv 在这台设备上唯一能出画面的那一档，4K/HDR 之外的片源还要靠它）。
 */
class MpvHardwareSkipOrderTest {

    private fun hardwareIds(order: List<VoPlan>) = order.filter { it.hardwareDecode() }.map { it.id }

    @Test
    fun `the normal order probes every hardware plan first`() {
        val order = voProbeOrder(highLoad = false)
        val firstSoftware = order.indexOfFirst { !it.hardwareDecode() }
        assertTrue(firstSoftware > 0)
        assertTrue(order.drop(firstSoftware).none { it.hardwareDecode() })
    }

    @Test
    fun `skipping hardware leaves only the software plans`() {
        val order = voProbeOrder(highLoad = false, skipHardware = true)
        assertTrue(hardwareIds(order).isEmpty())
        assertTrue(order.isNotEmpty())
        assertEquals(listOf("gpu-soft", "gpu-auto-safe", "embed-no"), order.map { it.id })
    }

    @Test
    fun `the high load order only ever contains hardware plans`() {
        assertTrue(voProbeOrder(highLoad = true).all { it.hardwareDecode() })
    }

    @Test
    fun `a high load order with hardware skipped falls back to the software plans`() {
        // 4K/HDR 的硬件档顺序里没有软件档：过滤完是空表，必须落到软件表而不是空阶梯（空阶梯等于
        // "一张都不试就回退"，连一条日志都不知所云）。上层那条"4K 直接 ExoPlayer"才是主路。
        val order = voProbeOrder(highLoad = true, skipHardware = true)
        assertTrue(order.isNotEmpty())
        assertTrue(hardwareIds(order).isEmpty())
        assertEquals(listOf("gpu-soft", "gpu-auto-safe", "embed-no"), order.map { it.id })
    }

    @Test
    fun `the pinned ladder also keeps hardware out when the memory says so`() {
        val order = voProbeOrder(highLoad = false, skipHardware = true)
        val ladder = VoPlanFallback.ladder(voPlanById("gpu-soft")!!, order)
        assertTrue(hardwareIds(ladder).isEmpty())
        assertEquals("gpu-soft", ladder.first().id)
    }
}
