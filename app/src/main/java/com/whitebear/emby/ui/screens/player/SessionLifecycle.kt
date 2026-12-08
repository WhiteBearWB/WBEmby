package com.whitebear.emby.ui.screens.player

/**
 * 会话残留的三个纯判定：切场收尾、心跳终态、上报生命周期的 Start/Stop 守恒。
 *
 * 单独放一个文件（而不是塞在 [PlayerViewModel] 里）的唯一原因：它们必须能在
 * `testDebugUnitTest` 里被直接断言 —— ViewModel 要 Android Context 与 Compose 快照状态，JVM
 * 单测里根本构造不出来。判定在这里，发包仍在 ViewModel 的上报调用点。
 */

/** 切场原因。日志里必须能一眼看出是这三种里的哪一种。 */
internal enum class SessionSwitchReason(val label: String) {
    /** 切集：下一集 / 上一集 / 自动连播 / 片尾倒计时。 */
    EPISODE("切集"),

    /** 换片源：转码 ↔ 直连。 */
    SOURCE("换片源"),

    /** 用户点了重试。 */
    RETRY("重试"),
}

/**
 * 一场上报的完整快照。切场收尾**必须**用它：ViewModel 的 itemId / resolved 两处字段马上就会被
 * 新一场覆盖，覆盖之后再读就只剩"新一场的 id + 新一场的 PlaySessionId"，Stop 发出去等于没发。
 */
internal data class ReportTarget(
    val itemId: String,
    val playSessionId: String,
    val playMethod: String,
    val mediaSourceId: String?,
)

/** `会话收尾：上一场 itemId=… playSessionId=… 原因=切集` —— 一行 grep 就能数清关掉了几个会话。 */
internal fun sessionTeardownLog(reason: SessionSwitchReason, target: ReportTarget): String =
    "会话收尾：上一场 itemId=" + target.itemId +
        " playSessionId=" + target.playSessionId +
        " 原因=" + reason.label

/**
 * 一场播放的上报生命周期。
 *
 * 不变式：**Start 与 Stop 一一对应**。服务器上的会话就是靠这一对开关计数的，任何一次
 * "只 Start 不 Stop" 都会留下一个僵尸会话（追一季 = N 个），任何一次"两个 Stop 一个 Start"
 * 则会让服务器把已经关掉的会话又续一次命。
 *
 * 三条路径全在这里收敛：
 *  - [start]：引擎就绪，发 Start；
 *  - [stop]：停播 / 退出 / 释放，同一场只发一次（[stopReported] 守卫）；
 *  - [switchTo]：进入新一场之前，先用**旧快照**把上一场收尾；
 *  - [resume]：从后台回来，后台那一次 Stop 已经关过会话了，允许重新 Start。
 */
internal class ReportLifecycle(
    private val emitStart: (ReportTarget) -> Unit,
    private val emitStop: (ReportTarget, Boolean) -> Unit,
) {
    var target: ReportTarget? = null
        private set

    var started: Boolean = false
        private set

    var stopReported: Boolean = false
        private set

    /** 引擎就绪：真正发一次 Start。这一场已经 Start 过、或者已经 Stop 过，都不再发。 */
    fun start(fresh: ReportTarget): Boolean {
        if (started || stopReported) return false
        target = fresh
        started = true
        emitStart(fresh)
        return true
    }

    /**
     * 收尾当下这一场；同一场只发一次 Stop。
     *
     * @param playedToCompletion 看到片尾 = true（切集那一拍 [PlayerViewModel] 传的是 ui.ended）
     * @return 真的收尾掉的那一场；没有可收尾的会话（没 Start 过 / 已经 Stop 过）时是 null
     */
    fun stop(playedToCompletion: Boolean): ReportTarget? {
        if (!started || stopReported) return null
        val current = target ?: return null
        stopReported = true
        emitStop(current, playedToCompletion)
        return current
    }

    /**
     * 进入新一场之前先把上一场收尾（Stop 用旧快照发），再把状态复位成"这一场还没开始"。
     *
     * @return 真的发出过 Stop 的那一场；没有可收尾的会话时是 null —— 调用方据此决定要不要打
     *         [sessionTeardownLog]（首次进播放页就没有上一场，不该打出"收尾了 0 个"的噪音）
     */
    fun switchTo(reason: SessionSwitchReason, playedToCompletion: Boolean): ReportTarget? {
        val closed = stop(playedToCompletion)
        target = null
        started = false
        stopReported = false
        return closed
    }

    /**
     * 回前台。后台那一次 Stop 已经把服务器会话关掉了，这里必须把两个标记都放掉，下一拍才能真的
     * 重新 Start + 起重心跳 —— 否则 [start] 会一直早退（页面显示在播、服务器上却没有任何会话），
     * 而退出时又会再发一次 Stop（= 一次前后台多一条 Stop）。
     *
     * @return 这次回前台是否真的需要重建上报（上一次确实 Stop 过）
     */
    fun resume(): Boolean {
        if (!stopReported) return false
        stopReported = false
        started = false
        return true
    }
}

/** 心跳的一拍：要么给出下一次的间隔，要么整条循环退出（终态）。 */
internal sealed class Heartbeat {
    internal data class Tick(val intervalMs: Long) : Heartbeat()

    internal data class Stopped(val reason: String) : Heartbeat()
}

/**
 * 进度心跳的节拍与终态判据。
 *
 * 旧实现的循环条件只有 `released/reportingStarted/stopReported`：一场报错或播完之后，它照样
 * 每 10s 给那条死会话发一条 TimeUpdate —— 服务器因此永远不会把这个会话判成超时，用户却早就不看了。
 */
internal object ProgressHeartbeat {
    /** 正常播放：10s 一条。 */
    const val ACTIVE_INTERVAL_MS = 10_000L

    /**
     * 暂停时降频到 60s（**不**停）。
     *
     * 暂停 ≠ 结束：用户可能正起身倒水，会话必须活着才能让服务器记住进度；但"活着"只要别超过
     * 服务器的会话超时，10s 一条纯属白烧流量。60s 落在 Emby 默认会话超时之内，噪音小一个数量级。
     */
    const val PAUSED_INTERVAL_MS = 60_000L

    const val REASON_ENDED = "已结束"
    const val REASON_ERROR = "已出错"

    /** 上报被服务器拒（423/429）：这一场再发也没用了。 */
    const val REASON_BLOCKED = "上报受限"

    fun decide(ended: Boolean, error: String?, paused: Boolean): Heartbeat = when {
        // 出错优先：报错那一次 ui.ended 往往还是上一场的值，先按"已出错"判更准。
        error != null -> Heartbeat.Stopped(REASON_ERROR)
        ended -> Heartbeat.Stopped(REASON_ENDED)
        paused -> Heartbeat.Tick(PAUSED_INTERVAL_MS)
        else -> Heartbeat.Tick(ACTIVE_INTERVAL_MS)
    }

    /** `进度心跳：停止（原因=已结束|已出错）` */
    fun stopLog(reason: String): String = "进度心跳：停止（原因=" + reason + "）"
}
