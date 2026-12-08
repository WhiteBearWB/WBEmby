package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 硬件档探测的**顺序与预算**回归（"起播又卡"那 4 秒上限）。
 *
 * 真机症状：用 MPV 起播时先卡一段。上一轮把三个硬件档各给 2s，一次全灭就是 6~7s。这一版把最不可能成的
 * `gpu-mc-copy` 挪到硬件档的最后：首次探测只剩 `gpu-mc` 与 `embed-mc` 两档 = 4s，回拷档只在两档都没出
 * 画面时再试一次。
 */
class MpvHardwareProbeTest {

    @Test
    fun `the hardware probe order is zero copy then hardware direct then copy back`() {
        val ids = MpvHardwareProbe.hardwareOrder(VO_PLANS).map { it.id }
        assertEquals(listOf("gpu-mc", "embed-mc", "gpu-mc-copy"), ids)
        // 每一档都真的是硬件档（判据与 VoPlans 同一套，不另造优先级）。
        assertTrue(MpvHardwareProbe.hardwareOrder(VO_PLANS).all { it.hardwareDecode() })
    }

    @Test
    fun `the copy back plan is the last hardware plan in both probe orders`() {
        assertEquals(listOf("gpu-mc", "embed-mc", "gpu-mc-copy"), voProbeOrder(highLoad = true).map { it.id })
        assertEquals(
            listOf("gpu-mc", "embed-mc", "gpu-mc-copy", "gpu-soft", "gpu-auto-safe", "embed-no"),
            voProbeOrder(highLoad = false).map { it.id },
        )
    }

    @Test
    fun `the first pass is exactly the zero copy and hardware direct plans`() {
        val first = MpvHardwareProbe.firstPass(VO_PLANS).map { it.id }
        assertEquals(MpvHardwareProbe.FIRST_PASS_IDS, first)
        assertEquals(listOf("gpu-mc", "embed-mc"), first)
        // 回拷档不在首轮里：它只在首轮两档都没出画面时才被追加一次。
        assertTrue(MpvHardwareProbe.RETRY_IDS.none { it in first })
    }

    @Test
    fun `the first pass budget stays under four seconds`() {
        assertEquals(2_000L, MpvHardwareProbe.PLAN_BUDGET_MS)
        assertEquals(MpvPlanFastFail.BUDGET_MS, MpvHardwareProbe.PLAN_BUDGET_MS)
        // 首轮 = 两档 × 2s = 4s：这就是"起播又卡"要压到的上限（上一轮是 3 档 ≈ 6~7s）。
        assertEquals(4_000L, MpvHardwareProbe.FIRST_PASS_BUDGET_MS)
        assertTrue(MpvHardwareProbe.FIRST_PASS_BUDGET_MS <= 4_000L)
        assertTrue(MpvHardwareProbe.firstPassBudgetMs() <= 4_000L)
        // 追加那一次仍是 2s 预算。
        assertEquals(2_000L, MpvHardwareProbe.RETRY_BUDGET_MS)
    }

    @Test
    fun `the copy back plan only runs when both first pass plans produced no picture`() {
        val order = MpvHardwareProbe.hardwareOrder(VO_PLANS)
        // 出画面就收工（succeedPlan 换档都不走）：前两档任一出画面，回拷档一次都不试。
        assertEquals(listOf("gpu-mc"), tried(order, pictureFrom = "gpu-mc"))
        assertEquals(listOf("gpu-mc", "embed-mc"), tried(order, pictureFrom = "embed-mc"))
        // 两档都没出画面 → 才追加那一次。
        assertEquals(listOf("gpu-mc", "embed-mc", "gpu-mc-copy"), tried(order, pictureFrom = "gpu-mc-copy"))
        assertEquals(order.map { it.id }, tried(order, pictureFrom = null))
    }

    @Test
    fun `a hardware plan locks on the first frame while a software plan still debounces`() {
        // 探测期间画面已经出来了：硬件档一次命中就锁定这一档，不再等第二拍（也不再等满预算）。
        assertEquals(1, MpvHardwareProbe.requiredHits(hardware = true, debounce = 2))
        // 软件档保留既有的两次去抖：抖一次就把坏方案固化成 pinned 的代价更大。
        assertEquals(2, MpvHardwareProbe.requiredHits(hardware = false, debounce = 2))
    }

    @Test
    fun `a hardware plan this build does not know yet still gets probed`() {
        // 将来往 VO_PLANS 里加了硬件档却忘了同步两张名单时，它排在后面而不是永远轮不到。
        val extra = VoPlan("gpu-mc-new", "gpu", "android", "opengl", "mediacodec")
        assertEquals(
            listOf("gpu-mc", "embed-mc", "gpu-mc-copy", "gpu-mc-new"),
            MpvHardwareProbe.hardwareOrder(VO_PLANS + extra).map { it.id },
        )
    }

    /** 阶梯的走法：顺着顺序一档一档试，[pictureFrom] 那一档一出画面就收工（= succeedPlan）。 */
    private fun tried(order: List<VoPlan>, pictureFrom: String?): List<String> {
        val tried = ArrayList<String>()
        for (plan in order) {
            tried.add(plan.id)
            if (plan.id == pictureFrom) break
        }
        return tried
    }
}
