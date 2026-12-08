package com.whitebear.emby.ui.screens.player

/**
 * 引擎粘性（纯逻辑，可单测）：**硬件解码档失败不许换引擎**，只有"这个引擎根本出不了画面"才许兜底。
 *
 * 起因是用户实测：他在设置里选了 MPV，诊断面板却写着「mpv硬件档=曾失败 → 引擎=EXO」—— 面板显示的不是
 * 他选的引擎，也不该是。mpv 硬件档失败的正确处理是**在同一引擎内退回软件解码**
 * （[MpvPlayer.forceSoftwareDecode] → VO_PROBE_ORDER_FORCED_SOFTWARE + hwdec=no），而不是悄悄换成
 * 一个用户没选的引擎：换引擎要重新 negotiate、丢掉位置与解码档记忆，用户看到的是一场"突然不是我选的
 * 那个播放器"的播放。
 *
 * 于是这里只有三件事，每一件都可以逐字断言：
 *  1. [Cause.HARDWARE_PROBE] → [Action.STAY_SOFTWARE]：**永远**不换引擎（谁选的不重要）；
 *  2. [Cause.TOTAL_FAILURE] → [Action.FALLBACK_EXO]：mpv 初始化失败 / 软解也出不了画面 / 起播看门狗
 *     超时 / 流根本打不开 —— 这时同一引擎内已经没有退路了；
 *  3. [Cause.EXO_DECODE_FAILURE] → [Action.SWITCH_TO_MPV]：反方向的那一次兜底（Exo 解不了，mpv 软解还能出画面）。
 *
 * 换引擎**必须**同时留下两样东西：一行 [FALLBACK_LOG_PREFIX] 的日志，和界面上一句一次性提示
 * （2~3 秒）——只写在诊断面板里等于没写，用户在播放时看不到面板。
 */
internal object EngineStickiness {

    /** 触发"引擎要不要动"的事件。 */
    internal enum class Cause {
        /** mpv 硬件解码档失败（硬件 VO 方案全部没出画面 / 硬件档被判定不可用）。 */
        HARDWARE_PROBE,

        /** mpv 完全无法播放：create 失败、Surface 绑不上、全部 VO 方案（含软解）都没出画面、流打不开。 */
        TOTAL_FAILURE,

        /** ExoPlayer 解不了这一条（解码类错误 / 音轨本机解不了）。 */
        EXO_DECODE_FAILURE,
    }

    /** 判决。 */
    internal enum class Action { STAY_SOFTWARE, FALLBACK_EXO, SWITCH_TO_MPV, NONE }

    /** 换引擎日志的前缀（需求：真机 grep「引擎兜底：」能看到每一次兜底）。 */
    const val FALLBACK_LOG_PREFIX = "引擎兜底："

    /** mpv 兜底到 ExoPlayer 时界面上的那句话（需求点名，1 行、2~3 秒）。 */
    const val MPV_FALLBACK_NOTICE = "MPV 无法播放该片源，已切换到 ExoPlayer"

    /** 反方向：ExoPlayer 解不了、换 mpv 软解时的那句话。 */
    const val EXO_FALLBACK_NOTICE = "ExoPlayer 无法解码，已切换到 MPV"

    /**
     * 阶梯原因（进既有「引擎判定」日志的 reason 位）：硬件档失败只在同一引擎内降级，
     * 引擎仍然是用户选的那个 mpv。
     */
    const val STAY_SOFTWARE_REASON = "mpv硬件档不可用→mpv 软解（同一引擎内退回软件解码）"

    /** 判决本体：顺序即需求 —— 先看事件是什么，硬件档那条没有任何"换引擎"的出口。 */
    fun resolve(cause: Cause): Action = when (cause) {
        Cause.HARDWARE_PROBE -> Action.STAY_SOFTWARE
        Cause.TOTAL_FAILURE -> Action.FALLBACK_EXO
        Cause.EXO_DECODE_FAILURE -> Action.SWITCH_TO_MPV
    }

    /** 这次判决要不要给界面一句提示；null = 没有换引擎，不该弹提示（软件解码已有加载层那句）。 */
    fun noticeOf(action: Action): String? = when (action) {
        Action.FALLBACK_EXO -> MPV_FALLBACK_NOTICE
        Action.SWITCH_TO_MPV -> EXO_FALLBACK_NOTICE
        Action.STAY_SOFTWARE, Action.NONE -> null
    }

    /** 硬件档失败那一行：说明"引擎没换，只把解码方式换成了软件"。 */
    fun keepSoftwareLine(cause: String): String =
        "引擎保持：mpv 硬件档不可用（原因=" + cause.ifBlank { "未知" } +
            "）→ 同一引擎内退回软件解码（hwdec=no，跳过硬件探测）"

    /** 兜底到 ExoPlayer 那一行（需求写死的格式）。 */
    fun mpvFallbackLine(reason: String): String =
        FALLBACK_LOG_PREFIX + "mpv 无法播放（原因=" + reason.ifBlank { "未知" } + "）→ 切换到 ExoPlayer"

    /** 反方向那一行。 */
    fun exoFallbackLine(reason: String): String =
        FALLBACK_LOG_PREFIX + "ExoPlayer 无法解码（原因=" + reason.ifBlank { "未知" } + "）→ 切换到 MPV"

    /** 诊断面板里的引擎短写（与 [DecodeStrategy.engineName] 同一套口径，这里用小写以便对照用户设置）。 */
    fun engineLabel(mpv: Boolean): String = if (mpv) "mpv" else "exo"

    /** 用户设置里那一栏的短写：null = 没选过（走默认 ExoPlayer）。 */
    fun choiceLabel(enginePref: String?): String = when (enginePref?.trim()?.uppercase()) {
        EngineLadder.ENGINE_MPV -> "mpv"
        EngineLadder.ENGINE_EXO -> "exo"
        else -> "未选择"
    }

    /**
     * 诊断面板新增那一行：
     *  - 没换过引擎：引擎来源：用户选择=mpv 实际=mpv 切换原因=未切换
     *  - 换过：引擎来源：用户选择=mpv 实际=exo 切换原因=mpv 无法播放（…）
     *
     * @param enginePref 用户设置里的引擎（PlaybackPrefs.playerEngine 的口径，见 [choiceLabel]）
     * @param actualMpv 这一刻**真的**在承载画面的引擎
     * @param switchReason 这一场换过引擎时的原因；没换 → null
     */
    fun sourceLine(enginePref: String?, actualMpv: Boolean, switchReason: String?): String {
        val reason = switchReason?.trim().orEmpty()
        return "引擎来源：用户选择=" + choiceLabel(enginePref) +
            " 实际=" + engineLabel(actualMpv) +
            " 切换原因=" + (if (reason.isEmpty()) "未切换" else reason)
    }
}
