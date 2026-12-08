package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 硬件档的**快速失败**判据（纯逻辑，可单测）：每一档只给 2s，判据一成立就立刻换下一档。
 *
 * 为什么需要它：起播看门狗的预算是硬解 4s + 重设尺寸 1.5s 宽限，三个硬件档串起来就是十几秒 ——
 * 用户看到的"1080P 过个十几秒才缓过来"正是这段时间。而"这一档根本没用上硬解"这件事，两秒内就已经
 * 有铁证：
 *  - vo-configured 仍是 false：VO 压根没建出输出；
 *  - hwdec-current 仍是 no/空：解码器没被硬件接管（mpv 把 hwdec=auto-safe 静默降级成软解时只有它看得出来）。
 *
 * 两条边界必须守住，否则快失败会把"能出画的档"误杀（比慢更糟）：
 *  - 只对**硬件档**生效：软件档（gpu-soft）准备本来就慢，需求也要求它保留现有起播预算；
 *  - 只有 track-list 已经出现（文件真的打开了）才判：文件还没打开时 hwdec-current 必然是空，那不是
 *    "硬解失败"，是"还没开始解码"。
 */
internal object MpvPlanFastFail {

    /** 硬件档的独立短预算：2.0s（需求给的区间是 2.0~2.5s，取下界）。 */
    const val BUDGET_MS = 2_000L

    /** 日志前缀：真机上 grep 这一串就能把每一档的快失败连起来读。 */
    const val PREFIX = "libmpv plan 快失败："

    /** 失败成因（进 [MpvPlayer.failCurrentPlan] 的括号里，与既有 "libmpv plan 失败" 那一行同一套）。*/
    const val CAUSE = "快失败"

    /** mpv 在 hwdec-current 上报"没在用硬件解码"的几个取值（大小写不敏感）。 */
    val SOFTWARE_HWDEC_VALUES = listOf("no", "none", "null", "false", "0")

    /** hwdec-current 读不到 / 为空 / 明确是软解 —— 都算"硬件解码没被用上"。 */
    fun hardwareUnused(hwdecCurrent: String?): Boolean {
        val value = hwdecCurrent?.trim()?.lowercase() ?: return true
        if (value.isEmpty()) return true
        return value in SOFTWARE_HWDEC_VALUES
    }

    /**
     * 这一档现在能不能判失败。
     *
     * @param hardware 当前 plan 是不是硬件档（软件档恒 false：它保留原有起播预算）
     * @param waitedMs 本档从 loadfile 起等了多久
     * @param trackCount track-list 的条数：0 = 文件还没打开，这一拍的 hwdec-current 不作数
     * @param voConfigured vo-configured 的读回值（null = 读不回来）
     * @param hwdecCurrent hwdec-current 的读回值（null = 读不回来）
     */
    fun shouldFail(
        hardware: Boolean,
        waitedMs: Long,
        trackCount: Int,
        voConfigured: Boolean?,
        hwdecCurrent: String?,
    ): Boolean {
        if (!hardware) return false
        if (waitedMs < BUDGET_MS) return false
        if (trackCount <= 0) return false
        return voConfigured != true || hardwareUnused(hwdecCurrent)
    }

    /** 日志里的等待时长：毫秒换成一位小数的秒（2.0s / 2.4s）。 */
    fun waitedText(waitedMs: Long): String =
        String.format(Locale.US, "%.1fs", waitedMs.coerceAtLeast(0L) / 1000.0)

    /**
     * 固定格式：libmpv plan 快失败：plan=gpu-mc 等待=2.0s vo-configured=false hwdec-current=no。
     *
     * 三项读回值都要出现在同一行上：plan 说明是哪一档，vo-configured 说明 VO 有没有建出输出，
     * hwdec-current 说明硬解到底有没有被用上 —— 这三个正是判据本身。
     */
    fun line(planId: String, waitedMs: Long, voConfigured: Boolean?, hwdecCurrent: String?): String =
        PREFIX + "plan=" + planId +
            " 等待=" + waitedText(waitedMs) +
            " vo-configured=" + (voConfigured?.toString() ?: "null") +
            " hwdec-current=" + VoProbeState.valueOrUnread(hwdecCurrent)
}
