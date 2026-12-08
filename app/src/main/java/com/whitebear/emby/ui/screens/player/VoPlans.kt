package com.whitebear.emby.ui.screens.player

/**
 * One probeable video-output combination: the mpv options that decide where decoded frames go.
 *
 * [vo] is always a bare output driver name: mpv >= 0.23 rejects sub-options in the `vo` value
 * ("this option does not accept sub-options"), so `gpu-context`/`gpu-api` travel as their own
 * options and `hwdec` stays a separate option as well.
 */
internal data class VoPlan(
    val id: String,
    val vo: String,
    val gpuContext: String?,
    val gpuApi: String?,
    val hwdec: String,
)

/**
 * Every combination this build tries, in the order it was agreed on. `mediacodec_embed` writes the
 * decoder's own buffers straight into the Surface (cheapest, always hardware); `gpu` is the only
 * output that draws mpv's OSD and libass subtitles, which is why the probe order below visits the
 * GPU plans first: a device that can render through `gpu` then keeps subtitles.
 *
 * `gpu-mc` 是本版新增的**零拷贝硬解**档：`vo=gpu` + `hwdec=mediacodec`，解码器的输出直接进 GL 纹理，
 * 中间不做一次回拷。历史上只验证过 `gpu-mc-copy`（`mediacodec-copy`，解码帧先拷回系统内存再上传），
 * 它在这台设备上出不了画面，于是阶梯一路退到 `gpu-soft`（软件解码）—— 零拷贝这一档**从没被尝试过**。
 * 它排在 copy 之前：少一次全帧回拷，4K 上正是这一步决定跟不跟得上。
 */
internal val VO_PLANS = listOf(
    VoPlan("embed-mc", "mediacodec_embed", null, null, "mediacodec"),
    VoPlan("gpu-mc", "gpu", "android", "opengl", "mediacodec"),
    VoPlan("gpu-mc-copy", "gpu", "android", "opengl", "mediacodec-copy"),
    VoPlan("gpu-soft", "gpu", "android", "opengl", "no"),
    VoPlan("gpu-auto-safe", "gpu", "android", "opengl", "auto-safe"),
    VoPlan("embed-no", "mediacodec_embed", null, null, "no"),
)

/**
 * 轮转顺序（**本表本身**）：硬件档在前（[MpvHardwareProbe.hardwareOrder]：零拷贝 → 硬件直出 → 回拷），
 * 软件档排在最后兜底。
 *
 * 与上一版的差别只有一处，但那一处就是"起播又卡"：回拷档 `gpu-mc-copy`（历史上在这台机器明确失败）
 * 过去排在 `embed-mc`（唯一的硬件直出档）前面，三档各 2s 的首次探测因此永远要多烧一次 2s。现在它排在
 * 硬件档的最后，只在前两档都没出画面时才试。
 *
 * 注意：真正拿去探测的顺序**不是**这一张，而是 [voProbeOrder] —— 常规片源用 [VO_PROBE_ORDER_NORMAL]
 * （硬件档全部在前），4K/HDR 用 [VO_PROBE_ORDER_HIGH_LOAD]（只留硬件档）。本表只作为两者的原始顺序。
 */
internal val VO_PROBE_ORDER: List<VoPlan> =
    MpvHardwareProbe.hardwareOrder(VO_PLANS) + VO_PLANS.filterNot { it.hardwareDecode() }

/**
 * 方案表版本：**阶梯变了就必须重探**。
 *
 * 版本戳（`阶梯版本:mpv 版本:设备型号`，见 [MpvSupportStamp]）由本值一起构成。没有它，
 * 旧版本用旧阶梯量出来的结论（"本机 pinned=gpu-soft"）会被当成新阶梯的结论 —— 而 gpu-soft 是**软件档**，
 * 读成"硬件档也不行"就正好把新加的零拷贝档一次都试不到。
 *
 * 本版**不抬**这个值：这次只改了硬件档之间的**试的顺序**（[MpvHardwareProbe]），"这台设备的硬件档到底行
 * 不行"的判据没变（仍然是三个硬件档全灭），旧结论照样成立。抬一版等于让每个装了新包的人在升级后的第一
 * 场播放里再白等一次重探 —— 那正是这一版要修的症状。
 */
internal const val VO_PLAN_TABLE_VERSION = 2

/** hwdec 家族：`mediacodec`（零拷贝）与 `mediacodec-copy`（回拷）都是硬件解码。 */
internal fun VoPlan.hardwareDecode(): Boolean =
    hwdec.trim().lowercase().startsWith("mediacodec")

/** 软件档（`hwdec=no`）：4K/HDR 上必然跑不动，见 [VO_PROBE_ORDER_HIGH_LOAD]。 */
internal fun VoPlan.softwareDecode(): Boolean = hwdec.trim().equals("no", ignoreCase = true)

/**
 * 4K/HDR 的探测顺序：**只留硬件档**，软件档一条都不进。
 *
 * 依据是真机症状：4K HDR 片源交给 mpv 软件解码 = 有声音、画面一直卡。留着软件档只会把用户按在加载圈
 * 上十几秒，然后仍然要回退；还不如让硬件档全失败之后直接交给上层回退 ExoPlayer —— 那条路用的是系统
 * MediaCodec（同一颗解码器），至少 4K HEVC 是硬解。
 */
internal val VO_PROBE_ORDER_HIGH_LOAD: List<VoPlan> = VO_PROBE_ORDER.filter { it.hardwareDecode() }

/**
 * 常规片源的探测顺序：**硬件档全部排在软件档之前**，软件档（`gpu-soft` / `embed-no`）退到最后。
 *
 * 与 [VO_PROBE_ORDER] 的差别只有一处，但那一处是真机上的"硬件档被跳过"：轮转顺序里 `gpu-soft`（软件
 * 解码）排在第 3 位，而 `embed-mc`（mediacodec_embed，解码器缓冲直接进 Surface，唯一的硬件直出档）排在
 * 第 5 位。零拷贝与回拷两档都出不了画面时，第 3 位那条软解**会先被选中**——1080p 上它勉强能出画面，
 * 于是被固化成 pinned 方案，这一代连硬件直出那一次尝试都没有发生。
 *
 * 排序用的是既有的 [VoPlanFallback.hardwareFirst]（与 pinned 阶梯同一个判据），不另造一套优先级：
 * 硬件档内部仍保持轮转顺序，软件档同理。
 */
internal val VO_PROBE_ORDER_NORMAL: List<VoPlan> = VoPlanFallback.hardwareFirst(VO_PROBE_ORDER)

/** 只有软件档的那一张：[skipHardware] 为 true（本机硬件档已判不可用）时用。 */
internal val VO_PROBE_ORDER_SOFTWARE: List<VoPlan> = VO_PROBE_ORDER.filterNot { it.hardwareDecode() }

/**
 * **本片源只能软件解码**（10-bit H.264 等，判定见 [VideoDecodeSupport]）时用的那一张：只留
 * `hwdec=no` 的档。
 *
 * 与 [VO_PROBE_ORDER_SOFTWARE] 的差别是要点：那一张还留着 `gpu-auto-safe`（`hwdec=auto-safe`），
 * 而 auto-safe 会**先去试硬件**再回退 —— 对本片源来说那次尝试必然失败，白花的就是用户看到的等待。
 * 这张表里一张会试硬件的档都没有。
 */
internal val VO_PROBE_ORDER_FORCED_SOFTWARE: List<VoPlan> = VO_PLANS.filter { it.softwareDecode() }

/**
 * 本场该按哪张顺序探测：4K/HDR → 硬件档顺序，其余 → [VO_PROBE_ORDER_NORMAL]（同样硬件档在前）。
 *
 * [skipHardware] = 这台设备的硬件档**已经判过不可用**（[MpvHardwareMemory] 的结论，带版本戳：换阶梯 /
 * 换 mpv 版本 / 换设备才作废，**装新包不作废**）。此时一张硬件档都不进 —— 用户实测那十几秒就是逐个硬件档
 * 试探的时间总和，
 * 已经量到结论的设备不该每场都再交一次这个学费。4K/HDR 的硬件档顺序本来就只有硬件档，过滤完是空表，
 * 于是落到 [VO_PROBE_ORDER_SOFTWARE]（引擎不会因此被换掉：见 [EngineStickiness]，硬件档失败只降解码方式）。
 */
internal fun voProbeOrder(highLoad: Boolean, skipHardware: Boolean = false): List<VoPlan> {
    if (skipHardware) {
        return (if (highLoad) VO_PROBE_ORDER_HIGH_LOAD else VO_PROBE_ORDER_NORMAL)
            .filterNot { it.hardwareDecode() }
            .ifEmpty { VO_PROBE_ORDER_SOFTWARE }
    }
    return if (highLoad) VO_PROBE_ORDER_HIGH_LOAD else VO_PROBE_ORDER_NORMAL
}

/**
 * True when this plan's video output draws mpv's own overlay — libass subtitles and the OSD — i.e.
 * it is a `gpu` plan. `mediacodec_embed` hands the decoder's buffers straight to the Surface and
 * never goes through the GL renderer, so it renders no overlay at all.
 */
internal fun VoPlan.rendersOverlay(): Boolean = vo == VO_GPU

internal fun voPlanById(id: String): VoPlan? = VO_PLANS.firstOrNull { it.id == id }

internal const val VO_EMBED = "mediacodec_embed"
internal const val VO_GPU = "gpu"

/**
 * 固化了 VO 方案（pinned plan）之后的降级策略。
 *
 * 真机机制：这一版把"最近一次出过画面的方案"固化下来，于是起播只有**一个** plan。一旦这个方案的 VO
 * 起不来（日志里 `vo/gpu/opengl: Initializing GPU context 'android'` 之后就没有下文），
 * `planIndex + 1 >= probeOrder.size` 立刻成立 —— 从来没试过其它方案就直接回退 ExoPlayer。用户看到的
 * 是"mpv 明明认得 h264+aac，却换成了另一个引擎"。
 *
 * 所以 pinned 方案的探测顺序不再是单条，而是"它自己 + 轮转顺序里剩下的、最多 [MAX_EXTRA_PLANS] 个"：
 * 先按已证明过的方案起播（那是大概率对的那条），VO 没出画面才按 [VO_PROBE_ORDER] 往下走，
 * 全部失败才回退 ExoPlayer。换 plan 的总次数含首次不超过 [MAX_PLAN_SWITCHES]。
 *
 * 只多试 2 个的真实后果（versionCode=13 真机）：pinned=gpu-mc-copy 时阶梯只有
 * gpu-mc-copy → gpu-soft → gpu-auto-safe，`embed-mc`（mediacodec_embed：解码器缓冲直接进 Surface，
 * 唯一的硬件直出方案）根本轮不到就判"plan 用尽"回退 ExoPlayer。所以 [ladder] 把**硬件档排在软件档
 * 之前**（[hardwareFirst]）：补上新增的零拷贝档之后，硬件直出仍在 [MAX_PLAN_SWITCHES] 之内轮得到。
 */
internal object VoPlanFallback {

    /** 一次播放内最多换几次 plan（含首次）：1 + [MAX_EXTRA_PLANS]。 */
    const val MAX_PLAN_SWITCHES = 4

    /**
     * pinned 方案失败之后最多再试几个：够把剩下的硬件档（含 `embed-mc`，硬件直出）都试一次 ——
     * 也就是"硬件直出也试过"之后才回退 ExoPlayer。
     */
    const val MAX_EXTRA_PLANS = 3

    /** 降级原因：这一版唯一会用到的成因（VO 起来了、但没出画面）。 */
    const val CAUSE_VO_NO_PICTURE = "VO 未出画面"

    /**
     * pinned 方案的探测顺序：pinned 打头（已证明过，优先），后面接剩下的方案，**硬件档排在软件档之前**
     * （[hardwareFirst]），最多 [MAX_PLAN_SWITCHES] 条。
     *
     * 硬件优先是需求，也是这根阶梯存在的理由：软件档在 4K/HDR 上必然跑不动，在普通片源上也远慢于硬件
     * 直出。按这条路排之后，`embed-mc`（解码器缓冲直接进 Surface，唯一的硬件直出方案）在
     * [MAX_PLAN_SWITCHES] 之内一定轮得到 —— 这正是 versionCode=13 真机丢掉的那一次尝试。
     */
    fun ladder(pinned: VoPlan, order: List<VoPlan> = VO_PROBE_ORDER): List<VoPlan> =
        (listOf(pinned) + hardwareFirst(order.filterNot { it.id == pinned.id })).take(MAX_PLAN_SWITCHES)

    /** 硬件档在前、软件档在后；同一档内保持传进来的顺序（顺序本身是需求，不在这里重排）。 */
    fun hardwareFirst(plans: List<VoPlan>): List<VoPlan> =
        plans.filter { it.hardwareDecode() } + plans.filterNot { it.hardwareDecode() }

    /** 除 pinned 之外还能试哪几个（日志里要说清楚"下一次会试什么"）。 */
    fun extras(pinned: VoPlan, order: List<VoPlan> = VO_PROBE_ORDER): List<VoPlan> =
        ladder(pinned, order).drop(1)

    /** 固定格式：起播降级：plan=gpu-mc-copy → plan=gpu-soft（原因=VO 未出画面）。 */
    fun switchLine(from: String, to: String, cause: String = CAUSE_VO_NO_PICTURE): String =
        "起播降级：plan=" + from + " → plan=" + to + "（原因=" + cause + "）"

    /**
     * 固定格式：VO 方案改选：…（降级之后出画面的那一版，从此成为新的 pinned 方案）。
     *
     * 走的是既有的 `onPlanPinned` 通道（上层据此写 prefs），这里只负责把结论写进日志。
     */
    fun reselectLine(plan: VoPlan, previous: String?): String =
        "VO 方案改选：" + (previous?.takeIf { it.isNotBlank() } ?: "无") + " → " + plan.id +
            "（vo=" + plan.vo + " hwdec=" + plan.hwdec + "，已出画面，下次起播直接用它）"
}

/**
 * 硬件档的**既有结论**（纯函数，可单测）：mpv 的硬件解码这条路上，这台机器到底行不行。
 *
 * 只读两样已有的持久化事实，不加新偏好：
 *  - `mpvVideoSupported=false` —— 阶梯整个走完都没出画面，硬件档当然也没成；
 *  - 固化下来的方案（`mpvVoPlan`）是**软件档** —— 探测时硬件档全都失败了才轮到它。
 *
 * 判 `null`（未知）而不是 `false` 是有意的：新方案表 / 新版本还没有任何可信测量时，必须允许本轮重探，
 * 否则一次旧结论就会永久关掉这台设备上的硬件解码（与 [PlaybackPrefs.mpvSupportStamp] 同一条规则）。
 *
 * @param pinnedPlanId 已固化的方案 id（`null` = 本版本还没有可信结论，见调用方的版本戳判定）
 * @param mpvPictureSupported 本版本可信的"mpv 能不能出画面"结论
 */
internal object VoPlans {

    /** 日志/诊断里 `mpv硬件档=` 的三个取值。 */
    const val HARDWARE_OK = "可用"
    const val HARDWARE_FAILED = "曾失败"
    const val HARDWARE_UNKNOWN = "未探测"

    fun hardwareVerdict(pinnedPlanId: String?, mpvPictureSupported: Boolean?): Boolean? {
        if (mpvPictureSupported == false) return false
        val pinned = pinnedPlanId?.trim().orEmpty().takeIf { it.isNotEmpty() }?.let { voPlanById(it) }
        if (pinned != null) return pinned.hardwareDecode()
        return null
    }

    /** `可用` / `曾失败` / `未探测`。 */
    fun hardwareText(verdict: Boolean?): String = when (verdict) {
        true -> HARDWARE_OK
        false -> HARDWARE_FAILED
        else -> HARDWARE_UNKNOWN
    }
}

/**
 * `mpv 解码计划` 那一行：这次起播到底按哪张顺序探测、为什么。
 *
 * 4K/HDR 的那句文案就是需求写死的那句 —— 真机上 grep `4K/HDR → 硬件优先` 就能确认这一场走的是硬件档。
 */
internal object VoPlanDecodePlan {

    const val HIGH_LOAD = "mpv 解码计划：4K/HDR → 硬件优先（hwdec=mediacodec）"

    const val NORMAL = "mpv 解码计划：常规 → 完整阶梯（硬件档全部在前，软件档最后兜底）"

    /**
     * 本片源只能软件解码（10-bit H.264）：**没有**硬件档探测这一段。
     *
     * 单独一句而不是复用 [NORMAL] 的原因：那句"硬件档全部在前"在这一场是假的，而下一轮排查会拿它去
     * 解释"为什么这次起播没有 2 秒的硬件档等待"。
     */
    const val SOFTWARE_ONLY = "mpv 解码计划：10-bit 软解 → 只走软件档（hwdec=no，跳过硬件探测）"

    fun line(highLoad: Boolean, order: List<VoPlan>): String =
        (if (highLoad) HIGH_LOAD else NORMAL) +
            " 顺序=" + order.joinToString(" -> ") { plan ->
                plan.id + "(hwdec=" + plan.hwdec + ")"
            }
}
