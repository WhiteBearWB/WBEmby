package com.whitebear.emby.ui.screens.player

/**
 * 「mpv 能不能出画面 / 已固化的 VO 方案」这条结论的版本戳（纯逻辑，可单测）。
 *
 * 与 [MpvHardwareMemory] 同一把刀、同一套口径：`<阶梯版本>:<mpv 版本>:<设备型号>`，**不含 versionCode**。
 * 上一版是 `<versionCode>:<mpvVoPlan>:<阶梯版本>`，于是每装一次新包（versionCode 变了）就把"这台设备的
 * mpv 出得了画面 / pinned 的是哪套 VO"整条作废：升级后的第一场播放要把整条 VO 阶梯重新试一遍，pinned
 * 快路径丢掉，用户看到的就是"起播又慢"。应用升级本身不改变"这台设备的 mpv 出不出得了画面"，所以去掉它。
 *
 * 三段里换掉任何一段都可能改变结论：
 *  - 阶梯版本（[VO_PLAN_TABLE_VERSION]）：方案表/顺序一变，旧结论未必还是新阶梯的结论；
 *  - mpv 版本：换了 libmpv，出画面能力可能变了（读不到时记 `?`，这一项不参与判定）；
 *  - 设备型号：结论属于"这一台设备"，换机不能沿用（读不到同样记 `?`）。
 *
 * 旧戳兼容：读到旧格式时**只用它做一次性判断，然后重写成新戳**。旧戳里只有阶梯版本那一段可比
 * （versionCode 直接被忽略，mpv 版本与设备型号当初没记），比得上就采纳 —— 既不因为一次升级把结论丢掉
 * （那正是这次要修的病），也不每场都重探。
 */
internal object MpvSupportStamp {

    /** 旧戳的段数：`<versionCode>:<mpvVoPlan>:<阶梯版本>`（只读兼容）。 */
    private const val LEGACY_PARTS = 3

    /**
     * 一次判定的结果：调用方据此决定"沿用 / 重写 / 重探"。
     *
     * @param adopt true = 沿用了记录里的结论（`mpvVideoSupported` / `mpvVoPlan` 都可以读）；null = 不沿用（本轮重探）
     * @param rewrite 旧戳被采纳时的**新戳**（调用方写回去，一次性迁移）；null = 不用重写
     * @param recordedStamp 记录里原来那个戳（日志用；没有记录时 null）
     */
    data class Judgment(val adopt: Boolean?, val rewrite: String?, val recordedStamp: String?)

    /**
     * 新戳：`<阶梯版本>:<mpv 版本>:<设备型号>`。
     *
     * 直接复用 [MpvHardwareMemory.stamp]：两处记忆挂在同一批因子上，戳的归一化（分隔符、空白、读不到时
     * 的 `?`）只应该有一份实现 —— 两份长得像的戳一旦分叉，"装新包不作废"就只在一半的路径上成立。
     */
    fun stamp(
        ladderVersion: Int = VO_PLAN_TABLE_VERSION,
        mpvVersion: String? = null,
        deviceModel: String? = null,
    ): String = MpvHardwareMemory.stamp(ladderVersion, mpvVersion, deviceModel)

    /**
     * 记录下来的这条结论这一次算不算数。
     *
     *  - 新格式：按 [MpvHardwareMemory.matches] 比阶梯 / mpv 版本 / 设备型号 —— **构建版本怎么变都不影响**；
     *  - 旧格式：versionCode 那一段忽略，只比阶梯版本，比得上就采纳并给出 [Judgment.rewrite]（一次性迁移）；
     *  - 比不上的任何一种：adopt = null = 本轮重探，且 rewrite 为 null（不作废别人的结论，只作废自己的）。
     */
    fun judge(
        recorded: String?,
        ladderVersion: Int = VO_PLAN_TABLE_VERSION,
        observedVersion: String? = null,
        deviceModel: String? = null,
    ): Judgment {
        val text = recorded?.trim().orEmpty()
        if (text.isEmpty()) return Judgment(null, null, null)
        if (MpvHardwareMemory.matches(text, ladderVersion, observedVersion, deviceModel)) {
            return Judgment(true, null, text)
        }
        // 旧格式：最后一段是阶梯版本，第一段是 versionCode（只用来认格式，不参与判定）。
        val parts = text.split(':')
        if (parts.size != LEGACY_PARTS) return Judgment(null, null, text)
        val ladder = parts.last().trim().toIntOrNull() ?: return Judgment(null, null, text)
        if (ladder != ladderVersion) return Judgment(null, null, text)
        // 采纳并迁移：mpv 版本那一位旧戳里没有 → 记 "?"（不参与判定），设备型号用当前设备
        // （迁移发生在同一次安装里，"这一台设备"不会变）。
        return Judgment(
            adopt = true,
            rewrite = stamp(ladderVersion, MpvHardwareMemory.UNKNOWN_VERSION, deviceModel),
            recordedStamp = text,
        )
    }

    /** 固定格式：`mpv 支持结论：沿用（旧戳=… 新戳=… 原因=构建版本变化不影响结论）`。 */
    fun reuseLine(stamp: String, recordStamp: String?): String =
        "mpv 支持结论：沿用（旧戳=" + (recordStamp?.takeIf { it.isNotBlank() } ?: "无") +
            " 新戳=" + stamp + " 原因=构建版本变化不影响结论）"

    /** 戳不匹配（换阶梯 / 换 mpv 版本 / 换设备）：旧结论作废，这一轮重探。 */
    fun staleLine(recordStamp: String, currentStamp: String): String =
        "mpv 支持结论：旧结论作废（记录戳=" + recordStamp + "，当前戳=" + currentStamp + "）→ 本轮重新探测"
}
