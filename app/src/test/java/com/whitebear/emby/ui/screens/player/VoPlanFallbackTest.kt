package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * pinned plan 的降级顺序回归。
 *
 * 真机机制：固化之后探测顺序只有一条，VO 起不来就"plan 用尽"直接回退 ExoPlayer，其它方案一次都没试过。
 * 这里钉住三件事：pinned 方案后面挂着轮转顺序里剩下的方案（最多 3 个，够走到 embed-mc）、顺序与轮转
 * 一致且不重复、换 plan 的总次数不超过 4（含首次）。
 */
class VoPlanFallbackTest {

    private val pinned = voPlanById("gpu-mc-copy")!!

    @Test
    fun `a pinned plan is no longer a single attempt`() {
        val ladder = VoPlanFallback.ladder(pinned)
        // 新增零拷贝档 gpu-mc 之后，硬件档在前（见 VoPlanFallback.hardwareFirst）：pinned 之后先试剩下的
        // 硬件档（gpu-mc、硬件直出 embed-mc），软件档排在它们后面。
        assertEquals(listOf("gpu-mc-copy", "gpu-mc", "embed-mc", "gpu-soft"), ladder.map { it.id })
        assertEquals(VoPlanFallback.MAX_PLAN_SWITCHES, ladder.size)
        assertEquals(VoPlanFallback.MAX_EXTRA_PLANS, ladder.size - 1)
    }

    @Test
    fun `the hardware output plan is reachable from every gpu start`() {
        // 真机 versionCode=13：只试前 2 个时阶梯是 gpu-mc-copy → gpu-soft → gpu-auto-safe，
        // mediacodec_embed（embed-mc）一次都轮不到。这一条把它钉住。
        for (id in listOf("gpu-mc-copy", "gpu-soft", "gpu-auto-safe")) {
            val ids = VoPlanFallback.ladder(voPlanById(id)!!).map { plan -> plan.id }
            assertTrue(id + " 的阶梯里没有 embed-mc：" + ids, ids.contains("embed-mc"))
        }
    }

    @Test
    fun `the probe order decides what comes after the pinned plan`() {
        // 顺序仍是轮转顺序（跳过已失败的那一条），只是硬件档整体排在软件档之前 —— 不另造一套优先级。
        val expected = VoPlanFallback
            .hardwareFirst(VO_PROBE_ORDER.filterNot { it.id == pinned.id })
            .take(VoPlanFallback.MAX_EXTRA_PLANS)
        assertEquals(expected.map { it.id }, VoPlanFallback.ladder(pinned).drop(1).map { it.id })
        assertEquals(VoPlanFallback.extras(pinned).map { it.id }, VoPlanFallback.ladder(pinned).drop(1).map { it.id })
    }

    @Test
    fun `the ladder puts every hardware plan before the software ones`() {
        // 软件档在 4K/HDR 上必然跑不动，在普通片源上也比硬件直出慢 —— 降级时它必须排在最后。
        for (plan in VO_PROBE_ORDER) {
            // pinned 自己不算（它已经证明过，允许本身是软件档）；比较的是它后面那几条的次序。
            val ranks = VoPlanFallback.ladder(plan).drop(1).map { it.hardwareDecode() }
            val firstSoftware = ranks.indexOf(false)
            if (firstSoftware >= 0) {
                assertTrue(
                    plan.id + " 的阶梯把软件档排在了硬件档前面：" + VoPlanFallback.ladder(plan).map { it.id },
                    ranks.drop(firstSoftware).none { it },
                )
            }
        }
    }

    @Test
    fun `a pinned software plan still tries the hardware direct plan next`() {
        // 真机 versionCode=13 的教训：软件档固化之后，"硬件直出"这一条必须还在阶梯里。
        val ids = VoPlanFallback.ladder(voPlanById("gpu-soft")!!).map { plan -> plan.id }
        assertEquals(listOf("gpu-soft", "gpu-mc", "embed-mc", "gpu-mc-copy"), ids)
    }

    @Test
    fun `the ladder never repeats the pinned plan`() {
        val ids = VoPlanFallback.ladder(pinned).map { it.id }
        assertEquals(ids.distinct(), ids)
        // 换一条 pinned 方案，起点跟着换，后面仍按轮转顺序补齐。
        val other = voPlanById("gpu-auto-safe")!!
        assertEquals(
            listOf("gpu-auto-safe", "gpu-mc", "embed-mc", "gpu-mc-copy"),
            VoPlanFallback.ladder(other).map { it.id },
        )
    }

    @Test
    fun `the switch cap is four attempts including the first`() {
        assertEquals(4, VoPlanFallback.MAX_PLAN_SWITCHES)
        assertEquals(3, VoPlanFallback.MAX_EXTRA_PLANS)
        // 一次播放内不会比这更长：再多就是把"plan 抖动"放回来了。
        assertTrue(VoPlanFallback.ladder(pinned).size <= VoPlanFallback.MAX_PLAN_SWITCHES)
    }

    @Test
    fun `every ladder entry is a plan this build knows about`() {
        for (plan in VoPlanFallback.ladder(pinned)) {
            assertEquals(plan.id, voPlanById(plan.id)?.id)
        }
    }

    @Test
    fun `the demotion line names both plans and the cause`() {
        assertEquals(
            "起播降级：plan=gpu-mc-copy → plan=gpu-soft（原因=VO 未出画面）",
            VoPlanFallback.switchLine("gpu-mc-copy", "gpu-soft"),
        )
    }

    @Test
    fun `the reselect line names the plan that will be pinned next time`() {
        val line = VoPlanFallback.reselectLine(voPlanById("gpu-soft")!!, "gpu-mc-copy")
        assertTrue(line.startsWith("VO 方案改选："))
        assertTrue(line.contains("gpu-mc-copy → gpu-soft"))
        assertTrue(line.contains("下次起播直接用它"))
    }
}