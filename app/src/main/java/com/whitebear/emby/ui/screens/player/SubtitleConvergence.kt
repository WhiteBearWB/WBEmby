package com.whitebear.emby.ui.screens.player

/**
 * 字幕的**期望**（应该显示哪条）—— 与"实际"（引擎此刻真的在哪条上）成对存在，两者一起才是这一场
 * 字幕状态的单一事实来源。
 *
 * 为什么必须分成两个类型：改这一块的起点是用户原话「有时播放不显示字幕，退出来再播放又有字幕了」。
 * 同一片源、同一份记忆，两次结果不同 —— 那就不是"选谁"的算错了（[DefaultSubtitle] 是纯函数，两次
 * 算出的一定一样），而是**算出来的答案有没有真的落到引擎上**。旧实现在两处把这两件事写成了同一件事：
 *  - 面板那一行「字幕：xx」读的是期望（[PlayerViewModel.currentSubtitlePosition]），实际是"无"时也照样
 *    显示那条轨，于是日志里一切正常、屏幕上什么也没有；
 *  - 两条引擎都只**投递一次**期望（Exo 靠 SELECTION_FLAG_DEFAULT，mpv 靠 file-loaded 后一次 sid 写入），
 *    投递那一刻轨道列表可能还是空的/还没定型，投丢了就再没有人回头对一次。
 *
 * 把期望与实拆开之后，"对齐"变成一次幂等的状态机推进（[SubtitleConvergence]），而不是一次性的投递。
 */
internal sealed interface DesiredSubtitle {
    /** 这一场应该显示面板第 [position] 条字幕（下标与面板/轨道列表同一套坐标）。 */
    data class Position(val position: Int) : DesiredSubtitle

    /** 这一场就是不要字幕：设置里关掉了、用户关掉了、或者片源没有字幕轨。 */
    data object Off : DesiredSubtitle
}

/**
 * 引擎**实际**停在哪条字幕上 —— 只能从引擎读回来，不能从期望推导。
 *
 * [None] 与 [Off] 是两件事，混成一个会让"该有字幕但没有"看起来像"用户关掉了字幕"：
 *  - [None]：引擎报"没有任何字幕轨被选中"（mpv `sid=no` 而期望是某条轨、Exo 文本组一个都没选中）；
 *  - [Off]：字幕是**按期望**关掉的（mpv `subtitlesWanted=false` 且 `sid=no`，Exo TRACK_TYPE_TEXT disabled）。
 */
internal sealed interface AppliedSubtitle {
    data class Position(val position: Int) : AppliedSubtitle
    data object Off : AppliedSubtitle
    data object None : AppliedSubtitle
}

/** 两条引擎在日志里的写法：Exo = ExoPlayer（Media3），MPV = 内置 libmpv。 */
internal enum class SubtitleEngine(val logName: String) {
    EXO("Exo"),
    MPV("MPV"),
}

/**
 * 一次对齐尝试的全部输入 —— 都是"此刻读到的机器事实"，没有一处是推导：
 *
 * @param engine 这一场是哪条引擎，只进日志。
 * @param desired 期望（[DesiredSubtitle]）。
 * @param applied 引擎读回来的实际（[AppliedSubtitle]）。
 * @param trackCount 引擎此刻报告的**字幕**轨条数；0 = 轨道列表还没就绪（不是"没有字幕轨"）。
 * @param renderReady 画字幕的那一层就绪了没有：mpv = 已出画面且当前 VO 会画 overlay，Exo = 文本渲染器
 *   已经拿到轨道组。false 时"已选但没画"是渲染层的问题，不该再重投一次选择。
 * @param reason 这一次是由哪个时机触发的（tracks / 首帧 / 手动…），进日志的 `原因=`。
 * @param assRenderReady **这条目标轨是 ASS** 时，libass 那一层就绪了没有；null = 这一场没有 ASS 目标轨
 *   （或这个引擎的 ASS 渲染不由 libass 判断），此时整条 ASS 补投规则不参与。
 *
 *   与 [renderReady] 的分工：[renderReady] 问的是"引擎能画字幕吗"，这一位问的是"画 ASS 的那个渲染器
 *   （libass）在不在"。首播丢样式正是后者为 false：位置选对了，但 libass 还没就绪，画面退成了纯文本。
 */
internal data class SubtitleSignal(
    val engine: SubtitleEngine,
    val desired: DesiredSubtitle,
    val applied: AppliedSubtitle,
    val trackCount: Int,
    val renderReady: Boolean,
    val reason: String,
    val assRenderReady: Boolean? = null,
)

/** 状态机这一步要做的事。四种动作互斥，[WAIT] 与 [APPLY] 都算一次尝试。 */
internal enum class SubtitleAction {
    /** 已一致（或"选了但渲染层没就绪"）：什么都不做，一个引擎调用都不发。 */
    NONE,

    /** 轨道列表还没就绪：等下一个时机，别拿下标去猜轨。 */
    WAIT,

    /** 期望与实不一致：把期望投给引擎（幂等，调用方负责落地）。 */
    APPLY,

    /** 这一场的对齐结束了（重试上限/窗口用尽，或轨道始终没出现）：由调用方打放弃日志。 */
    GIVE_UP,
}

/**
 * 一次 [SubtitleConvergence.onSignal] 的结论。
 *
 * @param line 收敛日志那一行（**只在状态变化时非空**，见 [SubtitleConvergence]）。
 * @param giveUp 放弃的那一行；只有 [SubtitleAction.GIVE_UP] 这一次非空。
 * @param attempts 到这一步为止一共尝试过几次。
 */
internal data class SubtitleOutcome(
    val action: SubtitleAction,
    val line: String?,
    val giveUp: String? = null,
    val attempts: Int = 0,
)

/**
 * 字幕对齐的状态机：**幂等收敛**，不是"再投一次试试"。
 *
 * 每一拍都问同一句话——「期望与实一致吗？」：
 *  - 一致 → [SubtitleAction.NONE]，一个引擎调用都不发（这是"不会把用户手动选择弹回去"的全部保证：
 *    用户点了第 2 条之后，下一拍读回来的实际就是第 2 条，机器什么都不做）；
 *  - 不一致且轨道列表就绪 → [SubtitleAction.APPLY]；
 *  - 不一致且轨道列表还是空的 → [SubtitleAction.WAIT]（**不**拿面板下标去猜引擎 id）；
 *  - 两种"不一致"都受同一个预算约束：最多 [maxAttempts] 次尝试、且第一次尝试之后不超过 [windowMs]
 *    毫秒。预算用尽或时间窗口走完 → [SubtitleAction.GIVE_UP] 并且**锁住**（同一个期望不再重试）。
 *
 * 为什么放弃要"锁住"而不是"下次信号再来一轮"：轨道列表变化本身就是一次次信号，若每来一次就重置预算，
 * "上限"就等于没有，日志里也永远看不到那句放弃。锁在 [reset] 处打开 —— 换期望（用户改了选择）、
 * 换一场播放、换引擎，这三件事都该拿到新的预算。
 *
 * 状态机自己不发任何引擎调用、不读任何引擎、不碰 Android：给定（期望、轨道快照序列、已应用值）就能
 * 在 JVM 单测里逐步钉住"每步动作"（见 SubtitleConvergenceTest）。
 */
internal class SubtitleConvergence(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val windowMs: Long = WINDOW_MS,
) {

    private var attemptsUsed = 0

    /** 第一次尝试的时刻；[NO_ATTEMPT] = 还没有尝试过（不能拿 0 当哨兵：调用方传进来的时刻可能是 0）。 */
    private var firstAttemptAt = NO_ATTEMPT
    private var gaveUp = false
    private var lastLine: String? = null

    /** 判定是 ASS、libass 那一层还没就绪：记下"待重应用"，等它就绪后补投一次。 */
    private var assReapplyPending = false

    /** 补投已经做过：**只做一次**（这是幂等位，不是计数器）。 */
    private var assReapplied = false

    /** 换期望/换一场：预算与放弃标记归位，日志去重也重来（下一拍一定打一行）。 */
    fun reset() {
        attemptsUsed = 0
        firstAttemptAt = NO_ATTEMPT
        gaveUp = false
        lastLine = null
        assReapplyPending = false
        assReapplied = false
    }

    /** 已经放弃过：同一个期望不再重试（[reset] 才解锁）。调用方据此跳过整段对齐。 */
    val isGivenUp: Boolean get() = gaveUp

    fun onSignal(nowMs: Long, signal: SubtitleSignal): SubtitleOutcome {
        if (gaveUp) return SubtitleOutcome(SubtitleAction.NONE, null, null, attemptsUsed)

        // 0. 首播 ASS：位置已经选对，但 libass 那一层还没就绪（或刚刚就绪）—— 这是"字幕回来了、样式没回来"
        //    的那一格。它与 (a)(b)(c) 都不同：不是选择投丢了，是**同一份选择换了个渲染器**，所以要补投
        //    一次引擎调用（幂等、只一次），让引擎在 libass 就绪之后重新应用这条轨。
        assReapplyReason(signal)?.let { reason -> return reapply(nowMs, signal, reason) }

        // 1. 一致就什么都不做。渲染层没就绪也走这一支：再投一次选择救不了没画出来的那一场，
        //    只会在日志里制造"重试成功"的假象。
        if (settled(signal)) {
            val reason = if (signal.renderReady) REASON_SETTLED else REASON_RENDER_PENDING
            return publish(signal, SubtitleAction.NONE, reason)
        }

        // 2. 预算用尽（次数或时间窗口）→ 放弃，并锁住。
        val outOfAttempts = attemptsUsed >= maxAttempts
        val outOfWindow = firstAttemptAt != NO_ATTEMPT && nowMs - firstAttemptAt >= windowMs
        if (outOfAttempts || outOfWindow) {
            gaveUp = true
            return SubtitleOutcome(
                action = SubtitleAction.GIVE_UP,
                line = null,
                giveUp = if (signal.trackCount <= 0) {
                    giveUpNoTracksLine(signal)
                } else {
                    giveUpLimitLine(signal, attemptsUsed)
                },
                attempts = attemptsUsed,
            )
        }

        // 3. 记一次尝试，再决定是"等轨道"还是"投递期望"。
        attemptsUsed++
        if (firstAttemptAt == NO_ATTEMPT) firstAttemptAt = nowMs
        if (signal.trackCount <= 0) {
            return publish(signal, SubtitleAction.WAIT, REASON_NO_TRACKS)
        }
        return publish(signal, SubtitleAction.APPLY, signal.reason)
    }

    /**
     * 首播 ASS 补投的那一拍要不要发，以及进日志的 `原因=`。
     *
     * 三个前提缺一不可：这一场**有** ASS 目标轨（[SubtitleSignal.assRenderReady] 非 null）、期望与实
     * 在**位置**上已经一致（位置不一致走下面常规的 APPLY，不抢）、而且还没有补投过。满足之后只有两个
     * 时机非空：
     *  - libass 还没就绪 → [REASON_ASS_PENDING]，记"待重应用"；
     *  - libass 就绪了而"待重应用"还挂着 → [REASON_ASS_REAPPLY]，这一次真的补投。
     *
     * 已经是 ASS 且从来没有待重应用的那一场（正常情况）**永远不补投**：幂等位 [assReapplied] 只由这一次
     * 补投置上，之后的每一拍都落回常规分支。
     */
    private fun assReapplyReason(signal: SubtitleSignal): String? {
        val ready = signal.assRenderReady ?: return null
        if (signal.desired !is DesiredSubtitle.Position) return null
        if (!settled(signal)) return null
        if (assReapplied) return null
        return when {
            !ready && !assReapplyPending -> REASON_ASS_PENDING
            ready && assReapplyPending -> REASON_ASS_REAPPLY
            else -> null
        }
    }

    /**
     * 补投那一拍：预算与常规重试**是同一份**（[maxAttempts] / [windowMs]），用尽一样锁住并放弃 ——
     * "ASS 补投"不是第二条重试通道，它只是同一个状态机里的一支。
     */
    private fun reapply(nowMs: Long, signal: SubtitleSignal, reason: String): SubtitleOutcome {
        val outOfAttempts = attemptsUsed >= maxAttempts
        val outOfWindow = firstAttemptAt != NO_ATTEMPT && nowMs - firstAttemptAt >= windowMs
        if (outOfAttempts || outOfWindow) {
            gaveUp = true
            return SubtitleOutcome(
                action = SubtitleAction.GIVE_UP,
                line = null,
                giveUp = giveUpLimitLine(signal, attemptsUsed),
                attempts = attemptsUsed,
            )
        }
        attemptsUsed++
        if (firstAttemptAt == NO_ATTEMPT) firstAttemptAt = nowMs
        if (reason == REASON_ASS_REAPPLY) {
            assReapplied = true
            assReapplyPending = false
        } else {
            assReapplyPending = true
        }
        return publish(signal, SubtitleAction.APPLY, reason)
    }

    /**
     * 同一份状态不重复打日志：内容相同的行只出一次。
     *
     * 这一条是硬要求（"只在状态变化时打，禁止每帧打"）：ticker 与 onTracksChanged 都会反复来，而
     * [SubtitleSignal] 里的每一位都是离散值，所以"这一行与上一行一样"就等于"状态没变"。
     */
    private fun publish(signal: SubtitleSignal, action: SubtitleAction, reason: String): SubtitleOutcome {
        val line = line(signal, reason, attemptsUsed)
        val changed = line != lastLine
        lastLine = line
        return SubtitleOutcome(action, if (changed) line else null, null, attemptsUsed)
    }

    /**
     * 期望与实**选择**是否一致 —— 不看渲染层。
     *
     * 渲染层没就绪时"选对了但没画出来"，再发一次选择也不会好；所以这种状态同样算 settled，
     * 动作是 NONE，只在日志的 `已应用=` 上体现为"否"。
     */
    private fun settled(signal: SubtitleSignal): Boolean = when (val desired = signal.desired) {
        is DesiredSubtitle.Off -> signal.applied is AppliedSubtitle.Off
        is DesiredSubtitle.Position ->
            signal.applied is AppliedSubtitle.Position && signal.applied.position == desired.position
    }

    internal companion object {
        const val MAX_ATTEMPTS = 5
        const val WINDOW_MS = 2_000L

        /** "还没有第一次尝试"的哨兵值（时间戳可能是 0，不能用 0）。 */
        private const val NO_ATTEMPT = -1L

        const val REASON_SETTLED = "已一致"
        const val REASON_RENDER_PENDING = "渲染层未就绪"

        /** 判定是 ASS、libass 还没就绪：记"待重应用"（**不**在这一拍宣称已应用）。 */
        const val REASON_ASS_PENDING = "ASS 渲染器未就绪"

        /** libass 就绪之后把同一条轨补投一次（只一次）。 */
        const val REASON_ASS_REAPPLY = "ASS 渲染器就绪后重应用"
        const val REASON_NO_TRACKS = "轨道未就绪"
        const val GIVEUP_NO_TRACKS = "轨道始终未就绪"
        const val GIVEUP_LIMIT = "重试上限"

        /** 收敛日志的那一行。字段顺序是需求钉死的，改它等于改排查口径。 */
        fun line(signal: SubtitleSignal, reason: String, attempts: Int): String {
            val applied = settledText(signal)
            return "字幕就绪：engine=" + signal.engine.logName +
                " 期望=" + desiredText(signal.desired) +
                " 实际=" + appliedText(signal.applied) +
                " tracks=" + signal.trackCount +
                " 已应用=" + (if (applied) "是" else "否") +
                " 重试=" + attempts +
                " 原因=" + reason
        }

        /** 放弃：轨道始终没出现。形状是需求里点名的 `原因=轨道始终未就绪 期望=… tracks=0`。 */
        fun giveUpNoTracksLine(signal: SubtitleSignal): String =
            "字幕对齐：放弃（原因=" + GIVEUP_NO_TRACKS +
                " 期望=" + desiredText(signal.desired) +
                " tracks=" + signal.trackCount + "）"

        /** 放弃：轨道有了，但期望始终没落上去（例如引擎每次读回都还是旧轨）。 */
        fun giveUpLimitLine(signal: SubtitleSignal, attempts: Int): String =
            "字幕对齐：放弃（原因=" + GIVEUP_LIMIT +
                " 期望=" + desiredText(signal.desired) +
                " 实际=" + appliedText(signal.applied) +
                " tracks=" + signal.trackCount +
                " 重试=" + attempts + "）"

        /**
         * 日志里的 `已应用=`：**选对了并且画的那一层也好了**才算"是"。
         *
         * 它比 [SubtitleConvergence.settled] 多一个 [SubtitleSignal.renderReady]：
         * `已应用=否 原因=渲染层未就绪` 那一行表示"选是选对了，画的那一层还没好" —— 这正是 (c) 类
         * （ASS 渲染层迟到）与 (a)(b) 类在日志上的分界线。
         */
        private fun settledText(signal: SubtitleSignal): Boolean = when (val desired = signal.desired) {
            is DesiredSubtitle.Off -> signal.applied is AppliedSubtitle.Off
            is DesiredSubtitle.Position ->
                signal.renderReady &&
                    signal.applied is AppliedSubtitle.Position &&
                    signal.applied.position == desired.position
        }

        private fun desiredText(desired: DesiredSubtitle): String = when (desired) {
            is DesiredSubtitle.Position -> "位置" + desired.position
            DesiredSubtitle.Off -> "关闭"
        }

        private fun appliedText(applied: AppliedSubtitle): String = when (applied) {
            is AppliedSubtitle.Position -> "位置" + applied.position
            AppliedSubtitle.Off -> "关闭"
            AppliedSubtitle.None -> "无"
        }
    }
}

/**
 * 期望字幕的唯一算法入口：**用户关掉的那一位压过一切**（[DefaultSubtitle] 里"记忆为关闭"的那条
 * 规矩在这里再确认一遍，因为这条路上还有"详情页带过来的一次性选择"和"全局开关"两个输入）。
 *
 * @param subtitlesEnabled 设置里的「字幕默认开启」。
 * @param userClosed 用户已经明确关掉了这一场的字幕（记忆 / 详情页 / 面板）。
 * @param explicit 面板或详情页带来的显式选择（null = 没有）。
 * @param autoPosition [DefaultSubtitle] 算出来的自动答案（null = 没有字幕可显示）。
 */
internal fun desiredSubtitleOf(
    subtitlesEnabled: Boolean,
    userClosed: Boolean,
    explicit: Int?,
    autoPosition: Int?,
): DesiredSubtitle {
    if (!subtitlesEnabled || userClosed) return DesiredSubtitle.Off
    val picked = explicit?.takeIf { it >= 0 } ?: autoPosition?.takeIf { it >= 0 }
    return picked?.let { DesiredSubtitle.Position(it) } ?: DesiredSubtitle.Off
}
