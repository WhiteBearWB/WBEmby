package com.whitebear.emby.ui.screens.player

/**
 * 硬件档探测的**顺序与预算**（纯逻辑，可单测）。
 *
 * 上一轮的阶梯是 `gpu-mc` → `gpu-mc-copy` → `embed-mc`，三个档各等 2s（[MpvPlanFastFail.BUDGET_MS]）：
 * 一次全灭就是 6~7s，正是用户说的"起播又卡"。这一版把最不可能成的那一档挪到最后：
 *
 *  1. `gpu-mc`：零拷贝硬解，解码器的输出直接进 GL 纹理，少一次全帧回拷 —— 4K 上最可能跟得上的那一档；
 *  2. `embed-mc`：`mediacodec_embed`，解码器缓冲直接进 Surface，唯一的硬件直出档；
 *  3. `gpu-mc-copy`：`mediacodec-copy`，解码帧先拷回系统内存再上传 —— 历史上在这台机器明确失败，
 *     只在前两档都没出画面时**再试一次**。
 *
 * 于是"首次探测"（无条件要等的那一段）从 3 档压到 2 档：[FIRST_PASS_BUDGET_MS] = 4s 是硬上限。
 * [RETRY_BUDGET_MS] 那 2s 只在"前两档都没出画面"时才会发生，而一旦量到结论就被 [MpvHardwareMemory]
 * 记住（版本戳里已经没有 versionCode，装新包不再作废），不会再出现在下一场播放里。
 */
internal object MpvHardwareProbe {

    /** 每一档的独立预算：2s —— 判据就是 [MpvPlanFastFail] 那条快失败。 */
    const val PLAN_BUDGET_MS = MpvPlanFastFail.BUDGET_MS

    /** 首轮无条件要探的两档：零拷贝 → 硬件直出。 */
    val FIRST_PASS_IDS: List<String> = listOf("gpu-mc", "embed-mc")

    /** 前两档都没出画面才追加的那一次。 */
    val RETRY_IDS: List<String> = listOf("gpu-mc-copy")

    /** 首次探测的总预算：两档 × 2s = 4s（"起播又卡"要压到的上限，单测钉住 ≤ 4s）。 */
    const val FIRST_PASS_BUDGET_MS = PLAN_BUDGET_MS * 2

    /** 追加那一次的预算：仍是 2s。 */
    const val RETRY_BUDGET_MS = PLAN_BUDGET_MS

    /**
     * 硬件档的探测顺序：[FIRST_PASS_IDS] → [RETRY_IDS] → 表里剩下的硬件档（按传入顺序，保证不漏档）。
     *
     * 落在后面那一段是"这一版没有、将来加了的硬件档"：它不会因为这两张名单没同步就永远轮不到。
     */
    fun hardwareOrder(plans: List<VoPlan>): List<VoPlan> {
        val hardware = plans.filter { it.hardwareDecode() }
        val ordered = ArrayList<VoPlan>(hardware.size)
        for (id in FIRST_PASS_IDS + RETRY_IDS) {
            hardware.firstOrNull { it.id == id }?.let { ordered.add(it) }
        }
        ordered.addAll(hardware.filterNot { plan -> ordered.any { it.id == plan.id } })
        return ordered
    }

    /** 首次探测要探的那两档（顺序同 [hardwareOrder] 的前一段）：[FIRST_PASS_BUDGET_MS] 覆盖的就是它们。 */
    fun firstPass(plans: List<VoPlan>): List<VoPlan> = hardwareOrder(plans).filter { it.id in FIRST_PASS_IDS }

    /** 首次探测的档数：预算 = 档数 × 每档 2s。 */
    fun firstPassBudgetMs(plans: List<VoPlan> = VO_PLANS): Long =
        firstPass(plans).size.toLong() * PLAN_BUDGET_MS

    /**
     * 这一档要几次"连续命中"才算锁定：**硬件档一次就够**。
     *
     * 画面真的出来了（vo-configured=true + 输出尺寸 > 0 + 视频轨已选），这一档的能力问题就答完了：
     * 再等第二次采样只是让用户多等一拍，所以硬件档探测期间画面一出现就立刻锁定、不再等满预算。
     * 软件档保留既有的两次去抖（它没有"硬件档探测"这个时间窗，抖一次就会把一条坏方案固化成下次
     * 直接用的 pinned 方案）；pinned 方案本来就只要一次。
     *
     * @param debounce 软件档的去抖次数（调用方的 REQUIRED_CONSECUTIVE_SAMPLES）
     */
    fun requiredHits(hardware: Boolean, debounce: Int): Int = if (hardware) 1 else debounce
}
