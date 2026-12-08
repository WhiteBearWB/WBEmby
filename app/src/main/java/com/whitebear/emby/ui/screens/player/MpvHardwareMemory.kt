package com.whitebear.emby.ui.screens.player

/**
 * 「这台设备的 mpv **硬件档**不可用」的记忆（纯逻辑，可单测）。
 *
 * 真机症状（用户原话）："都会卡，但4K比较严重，1080P过个十几秒还能缓过来"。那十几秒正是**逐个硬件档
 * 试探的时间总和** —— 每个硬件档都要等起播看门狗的预算（硬解 4s + 重设尺寸 1.5s 宽限）才判失败。
 * 所以结论要记住，下次别再试；而记住的结论只能挂在**真正决定探针结果**的因子上。
 *
 * 版本戳 = <阶梯版本>:<mpv 版本>:<设备型号>。三段换掉任何一段都可能改变探针结论：
 *  - 阶梯版本（[LADDER_VERSION]）：方案表/顺序一变，旧结论未必还是新阶梯的结论；
 *  - mpv 版本（`mpv-version` 的读回值）：换了 libmpv，硬解能力可能变了。读不到时记 [UNKNOWN_VERSION]，
 *    这一项不参与判定（"这一轮还没起过 mpv"不是"版本变了"）；
 *  - 设备型号：结论属于"这一台设备"，换机不能沿用。读不到时记 [UNKNOWN_MODEL]，同样不参与判定。
 *
 * **版本码（versionCode）刻意不在戳里。** 上一版把 versionCode 写进了戳，而内置 libmpv 随 APK 一起升级，
 * 于是每装一次新包结论就作废一次：升级后的**第一场播放**要把硬件档重新探一遍（三个档 × 2s ≈ 6~7s），
 * 用户看到的就是"起播又卡"（versionCode 69 → 76 那几天每天复现一次）。应用升级本身不改变硬件解码
 * 可用性，所以新版去掉它 —— 装新包不再触发重探。
 *
 * 旧戳兼容：上一版写盘的是 `stamp=<versionCode>:<阶梯版本>:<mpv 版本>|u=1`。读到旧戳时**只用它做一次性
 * 判断，然后重写成新戳**（`stamp2=...`）：既不因为一次升级就把结论丢掉（那正是这次要修的病），也不
 * 每次播放都重探一次（那等于记忆没生效）。versionCode 那一段不参与新旧两种格式的比较。
 *
 * 编码（一条 String，永不抛）：stamp2=<阶梯>:<mpv 版本>:<设备型号>|u=1。解析时任何一段认不出来就当
 * 没有记忆 —— 手改坏了一条偏好只应该让记忆失效，不能让播放崩。
 */
internal object MpvHardwareMemory {

    /** 阶梯版本：与 [VO_PLAN_TABLE_VERSION] 同一个值（方案表变了，旧结论就不作数）。 */
    const val LADDER_VERSION = VO_PLAN_TABLE_VERSION

    /** mpv 版本读不回来时的占位：这一项不参与戳的判定。 */
    const val UNKNOWN_VERSION = "?"

    /** 设备型号读不回来时的占位：这一项不参与戳的判定。 */
    const val UNKNOWN_MODEL = "?"

    /** 新格式的戳字段（无 versionCode）与旧格式的戳字段（含 versionCode，只为兼容读取）。 */
    const val FIELD_STAMP_V2 = "stamp2"
    const val FIELD_STAMP = "stamp"

    /** 结论字段。 */
    const val FIELD_UNUSABLE = "u"

    /**
     * 日志里那一句"本机已判不可用"的用词（需求写死）。
     *
     * 与 [VoPlans.HARDWARE_FAILED]（= 曾失败，那句说的是"历史测量"）刻意分开：这里说的是**这一台设备
     * 的 mpv 硬件档**这个结论本身，词不能混着一处改一处。
     */
    const val HARDWARE_UNAVAILABLE = "不可用"

    /** 一条记忆：结论挂在哪个版本戳上、硬件档到底可不可用、是不是从旧格式（含 versionCode）读出来的。 */
    data class Record(val stamp: String, val hardwareUnusable: Boolean, val legacy: Boolean = false)

    /**
     * 一次判定的结果：调用方据此决定"沿用 / 重写 / 重探"，三件事都只在这一处定义。
     *
     * @param usable false = 本机硬件档不可用；null = 没有可比对的结论（本轮重探）
     * @param rewrite 旧戳被采纳时的**新戳**（调用方把它写回去，一次性迁移）；null = 不用重写
     * @param recordedStamp 记录里原来那个戳（日志用；没有记录时 null）
     */
    data class Judgment(val usable: Boolean?, val rewrite: String?, val recordedStamp: String?)

    /** mpv 版本串归一：空/空白一律给 [UNKNOWN_VERSION]（戳里不会出现空段）。 */
    fun versionText(mpvVersion: String?): String = cleanPart(mpvVersion) ?: UNKNOWN_VERSION

    /** 设备型号归一：空/空白一律给 [UNKNOWN_MODEL]。 */
    fun modelText(deviceModel: String?): String = cleanPart(deviceModel) ?: UNKNOWN_MODEL

    /**
     * 戳里的一段：去掉分隔符（`:` / `|`）与多余空白。分隔符混进来会把一段拆成两段，读回来就成了
     * "另一个戳"，于是每场都重探 —— 归一在这一处做完，编码侧不再做第二次。
     */
    private fun cleanPart(value: String?): String? =
        value?.replace(':', ' ')?.replace('|', ' ')?.replace(WHITESPACE, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private val WHITESPACE = Regex("\\s+")

    /**
     * 版本戳：<阶梯版本>:<mpv 版本>:<设备型号>。
     *
     * 三段都是"换掉就可能改变探针结论"的因子；**版本码不在里面**（理由见类注释）。
     */
    fun stamp(
        ladderVersion: Int = LADDER_VERSION,
        mpvVersion: String? = null,
        deviceModel: String? = null,
    ): String = ladderVersion.toString() + ":" + versionText(mpvVersion) + ":" + modelText(deviceModel)

    fun encode(record: Record): String {
        val field = if (record.legacy) FIELD_STAMP else FIELD_STAMP_V2
        return field + "=" + record.stamp + "|" + FIELD_UNUSABLE +
            "=" + (if (record.hardwareUnusable) 1 else 0)
    }

    /** 容错解析：没有戳字段或 u= 就当没有记忆（返回 null），绝不当成"可用"。两种戳都认。 */
    fun decode(raw: String?): Record? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        var stampV2: String? = null
        var stampV1: String? = null
        var unusable: Boolean? = null
        text.split('|').forEach { chunk ->
            val name = chunk.substringBefore('=', "").trim().lowercase()
            if (name.isEmpty()) return@forEach
            val value = chunk.substringAfter('=', "").trim()
            when (name) {
                FIELD_STAMP_V2 -> if (value.isNotEmpty()) stampV2 = value
                FIELD_STAMP -> if (value.isNotEmpty()) stampV1 = value
                FIELD_UNUSABLE -> unusable = when (value) {
                    "1", "true", "yes" -> true
                    "0", "false", "no" -> false
                    else -> null
                }
            }
        }
        val flag = unusable ?: return null
        stampV2?.let { return Record(it, flag, legacy = false) }
        stampV1?.let { return Record(it, flag, legacy = true) }
        return null
    }

    /**
     * 新格式的戳还作不作数：阶梯版本与设备型号必须相等，mpv 版本只在**两端都读得到**时才参与判定。
     *
     * [observedVersion] = 本次进程里 mpv 真的报出来的版本（还没起过 mpv 时传 null）：读不到就不比，
     * 免得"这一轮还没读到 mpv-version"被当成"版本变了"，把记忆每场都作废一次。
     * [deviceModel] 同一条规则：读不到（null）就不比。
     */
    fun matches(
        recordStamp: String,
        ladderVersion: Int = LADDER_VERSION,
        observedVersion: String? = null,
        deviceModel: String? = null,
    ): Boolean {
        val parts = recordStamp.split(':')
        if (parts.size < 3) return false
        val ladder = parts.first().trim().toIntOrNull() ?: return false
        if (ladder != ladderVersion) return false
        val recordedVersion = parts.drop(1).dropLast(1).joinToString(":").trim()
        val observed = cleanPart(observedVersion)
        if (observed != null && recordedVersion.isNotEmpty() &&
            recordedVersion != UNKNOWN_VERSION && recordedVersion != observed
        ) {
            return false
        }
        val recordedModel = parts.last().trim()
        val model = cleanPart(deviceModel)
        if (model != null && recordedModel != UNKNOWN_MODEL && recordedModel != model) return false
        return true
    }

    /**
     * 读出来的这条记忆这一次算不算数（三种结论都在这里，调用方只照着做）：
     *
     *  - 新格式：按 [matches] 比阶梯 / mpv 版本 / 设备型号 —— **构建版本怎么变都不影响**，这正是
     *    "装新包不再重探"的那一刀；
     *  - 旧格式（含 versionCode）：versionCode 那一段直接忽略，只比阶梯与 mpv 版本，比得上就采纳并给出
     *    [Judgment.rewrite]（新戳）—— 一次性迁移，只重写不重探；
     *  - 比不上的任何一种：usable = null = 本轮重探，且 rewrite 为 null（不作废别人的结论，只作废自己的）。
     */
    fun judge(
        raw: String?,
        ladderVersion: Int = LADDER_VERSION,
        observedVersion: String? = null,
        deviceModel: String? = null,
    ): Judgment {
        val record = decode(raw) ?: return Judgment(null, null, null)
        if (!record.legacy) {
            val usable = if (matches(record.stamp, ladderVersion, observedVersion, deviceModel)) {
                !record.hardwareUnusable
            } else {
                null
            }
            return Judgment(usable, null, record.stamp)
        }
        val parts = record.stamp.split(':')
        val ladder = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return Judgment(null, null, record.stamp)
        if (ladder != ladderVersion) return Judgment(null, null, record.stamp)
        val recordedVersion = parts.drop(2).joinToString(":").trim()
        val observed = cleanPart(observedVersion)
        if (observed != null && recordedVersion.isNotEmpty() &&
            recordedVersion != UNKNOWN_VERSION && recordedVersion != observed
        ) {
            return Judgment(null, null, record.stamp)
        }
        // 采纳：新戳照"当初量出这条结论的那个 mpv 版本"写（读不到就沿用 ?），设备型号用当前设备 ——
        // 迁移发生在同一次安装里，"这一台设备"不会变。
        val rewritten = stamp(ladderVersion, recordedVersion, deviceModel)
        return Judgment(!record.hardwareUnusable, rewritten, record.stamp)
    }

    /** 固定格式：mpv 硬件档：本机已判不可用（版本戳=…）→ 直接软件档（需求写死的那一行）。 */
    fun skipLine(stamp: String): String =
        "mpv 硬件档：本机已判" + HARDWARE_UNAVAILABLE + "（版本戳=" + stamp + "）→ 直接软件档"

    /**
     * 判定阶段的那一行（每场播放一次，不论最后交给哪个引擎）：
     * 本机硬件档已判不可用（版本戳=…）→ 本次跳过硬件探测。
     *
     * 与 [skipLine] 分开写：[skipLine] 说"这一场 mpv 直接进软件档"，而判定阶段只说明"这台机器的硬件档
     * 已判不可用"—— 引擎本身由 [EngineStickiness] 的粘性规则决定（硬件档失败不换引擎），
     * 两句话不能合成一句，否则日志会说谎。
     */
    fun skipDecisionLine(stamp: String): String =
        "mpv 硬件档：本机已判" + HARDWARE_UNAVAILABLE + "（版本戳=" + stamp + "）→ 本次跳过硬件探测"

    /** 固定格式：mpv 硬件档：本机已判不可用（版本戳=…）→ 已记住，下次播放跳过硬件探测。 */
    fun recordLine(stamp: String): String =
        "mpv 硬件档：本机已判" + HARDWARE_UNAVAILABLE + "（版本戳=" + stamp + "）→ 已记住，下次播放跳过硬件探测"

    /**
     * 固定格式：mpv 硬件档：结论沿用（戳=… 旧戳=… 原因=构建版本变化不影响探针结果）。
     *
     * 这一行是"升级不再重探"的唯一证据：旧戳里带着上一次安装的 versionCode，戳里已经没有它了，
     * 结论照样沿用。真机上 grep `结论沿用` 就能确认这一次没有重探。
     */
    fun reuseLine(stamp: String, recordStamp: String?): String =
        "mpv 硬件档：结论沿用（戳=" + stamp +
            (if (recordStamp.isNullOrBlank() || recordStamp == stamp) "" else " 旧戳=" + recordStamp) +
            " 原因=构建版本变化不影响探针结果）"

    /** 戳不匹配（换阶梯 / 换 mpv 版本 / 换设备）：旧结论作废，这一轮重探。 */
    fun staleLine(
        recordStamp: String,
        ladderVersion: Int = LADDER_VERSION,
        mpvVersion: String? = null,
        deviceModel: String? = null,
    ): String =
        "mpv 硬件档：旧结论作废（记录戳=" + recordStamp + "，当前戳=" +
            stamp(ladderVersion, mpvVersion, deviceModel) + "）→ 本轮重新探测"

    /** 手动/自愈清掉结论：下次播放重新探测。 */
    fun clearedLine(reason: String): String =
        "mpv 硬件档：已清除本机结论（" + reason + "）→ 下次播放重新探测"
}
