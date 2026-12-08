package com.whitebear.emby.ui.screens.player

/**
 * A7：哪些 Media3 错误码值得"保位置切 mpv"，以及切了几次之后必须停下来。
 *
 * 命中集合是需求的原文：2000(IO_UNSPECIFIED) / 2001(NETWORK_CONNECTION_FAILED) /
 * 2002(NETWORK_CONNECTION_TIMEOUT) / 2004(BAD_HTTP_STATUS) / 3003(CONTAINER_UNSUPPORTED)。
 * **2003(INVALID_HTTP_CONTENT_TYPE) 故意不在里面**：那是"服务器回了一个不是媒体的东西"
 * （登录页 HTML、错误页），换解码器救不了，只会在两个引擎之间来回跳一次、白等十几秒。
 */
internal object EngineErrorPolicy {

    const val IO_UNSPECIFIED = 2000
    const val IO_NETWORK_CONNECTION_FAILED = 2001
    const val IO_NETWORK_CONNECTION_TIMEOUT = 2002
    const val IO_INVALID_HTTP_CONTENT_TYPE = 2003
    const val IO_BAD_HTTP_STATUS = 2004
    const val PARSING_CONTAINER_UNSUPPORTED = 3003

    val SWITCHABLE_CODES = setOf(
        IO_UNSPECIFIED,
        IO_NETWORK_CONNECTION_FAILED,
        IO_NETWORK_CONNECTION_TIMEOUT,
        IO_BAD_HTTP_STATUS,
        PARSING_CONTAINER_UNSUPPORTED,
    )

    /** 被明确排除的那一个：留成常量是为了让测试和日志都能点名它。 */
    val EXCLUDED_CODES = setOf(IO_INVALID_HTTP_CONTENT_TYPE)

    fun shouldSwitchToMpv(code: Int): Boolean = code in SWITCHABLE_CODES
}

/**
 * A7：ExoPlayer → mpv 这条路的熔断器。
 *
 * 判据（需求原文）：**同一 item 连续失败 2 次**，或**30 分钟内失败过**，就不再切，直接把错误交给界面。
 * 为什么不能只留"每场一次"那个闸门：那个闸门每场播放都会复位，用户连点三次「重试」就能把一台
 * 出不了画面的设备拖进三次 12 秒的探测预算里；熔断器跨播放有效，30 分钟窗口一到自动恢复。
 *
 * 时间由调用方注入（[clock]），所以这一整块能在纯 JVM 单测里跑，不依赖 android.os.SystemClock。
 */
internal class EngineCircuitBreaker(
    private val clock: () -> Long,
    private val windowMs: Long = WINDOW_MS,
    private val limit: Int = MAX_CONSECUTIVE_FAILURES,
) {

    /** 一个 item 的失败记录：[consecutive] 次连续失败，最后一次发生在 [atMs]。 */
    data class Failure(val consecutive: Int, val atMs: Long)

    private val failures = HashMap<String, Failure>()

    /** 现在允许切换吗？只读，不记账（记账在真正发起切换时由 [recordFailure] 做）。 */
    fun allowSwitch(itemId: String, nowMs: Long = clock()): Boolean {
        val entry = failures[itemId] ?: return true
        return allowed(entry.consecutive, entry.atMs, nowMs, windowMs, limit)
    }

    fun recordFailure(itemId: String, nowMs: Long = clock()) {
        val previous = failures[itemId]
        val consecutive = if (previous != null && withinWindow(previous.atMs, nowMs)) previous.consecutive + 1 else 1
        failures[itemId] = Failure(consecutive, nowMs)
    }

    /** mpv 真的出画面了：这个 item 的失败账清零（下一次失败重新从 1 开始记）。 */
    fun recordSuccess(itemId: String) {
        failures.remove(itemId)
    }

    fun snapshot(itemId: String): Failure? = failures[itemId]

    /** 日志/诊断面板一行：熔断状态必须可解释，否则"为什么这次没切"永远是黑箱。 */
    fun line(itemId: String, nowMs: Long = clock()): String {
        val entry = failures[itemId] ?: return "熔断=未记账"
        val allowedNow = allowed(entry.consecutive, entry.atMs, nowMs, windowMs, limit)
        val ageSeconds = ((nowMs - entry.atMs).coerceAtLeast(0L)) / 1000L
        return "熔断=" + (if (allowedNow) "放行" else "熔断") +
            "（连续失败=" + entry.consecutive + " 距今=" + ageSeconds + "s 窗口=" + (windowMs / 1000L) + "s 上限=" + limit + "）"
    }

    private fun withinWindow(atMs: Long, nowMs: Long): Boolean = nowMs - atMs <= windowMs

    companion object {
        /** 30 分钟。 */
        const val WINDOW_MS = 30L * 60L * 1000L

        /** 同一 item 连续失败两次就不再切。 */
        const val MAX_CONSECUTIVE_FAILURES = 2

        /**
         * 纯判定：**连续失败达到上限**，或**窗口内失败过**，都不放行。
         *
         * @param consecutive 已记录的连续失败次数
         * @param lastFailureAtMs 最后一次失败的时刻（与 [nowMs] 同一时钟）
         */
        fun allowed(
            consecutive: Int,
            lastFailureAtMs: Long,
            nowMs: Long,
            windowMs: Long = WINDOW_MS,
            limit: Int = MAX_CONSECUTIVE_FAILURES,
        ): Boolean {
            if (consecutive >= limit) return false
            return nowMs - lastFailureAtMs > windowMs
        }
    }
}

/**
 * A7：崩溃守卫。
 *
 * 上一次进程退出是**原生崩溃**、而且崩溃时 mpv 正在播（[com.whitebear.emby.core.data.PlaybackPrefs.mpvPlayingMark]
 * 为 true），这一次启动就默认不启用 mpv：一个会在 libmpv 里把进程带走的片源，第二次进去只会再崩一次。
 * 判定做成纯函数，读取 `ActivityManager.getHistoricalProcessExitReasons` 的部分留在 ViewModel。
 */
internal object MpvCrashGuard {

    /** `ApplicationExitInfo.REASON_CRASH`（Java 崩溃）：不归 mpv 背，不参与判定。 */
    const val REASON_CRASH = 4

    /** `ApplicationExitInfo.REASON_CRASH_NATIVE`：原生崩溃，唯一会让 mpv 停用一轮的成因。 */
    const val REASON_CRASH_NATIVE = 5

    fun shouldDisableMpv(lastExitReason: Int?, mpvWasPlaying: Boolean): Boolean =
        mpvWasPlaying && lastExitReason == REASON_CRASH_NATIVE

    fun reasonName(reason: Int?): String = when (reason) {
        0 -> "未知"
        1 -> "被用户强杀"
        2 -> "系统内存不足"
        3 -> "ANR"
        REASON_CRASH -> "Java 崩溃"
        REASON_CRASH_NATIVE -> "原生崩溃"
        6 -> "初始化失败"
        7 -> "权限变更"
        8 -> "系统退出"
        9 -> "其他应用覆盖安装"
        10 -> "用户主动退出"
        else -> "原因=" + (reason?.toString() ?: "-")
    }

    fun disableLogLine(reason: Int?): String =
        "上次退出原因=" + reasonName(reason) + "，且当时 libmpv 正在播放：本次启动默认不启用 mpv（本轮只走 ExoPlayer）"
}

/**
 * A4：ASS 崩溃/黑屏自愈。
 *
 * libass 这条管线出问题的表现只有两种：进程被带走（下一次启动什么都不记得），或者画面黑着但音频在走。
 * 无论哪一种，界面上都是"这条片子的 ASS 字幕有问题"，所以记号按 **mediaId + 字幕标签** 记：
 *  - 连续 2 次 -> 该条目对该字幕**不再走 libass**，回退 media3 的 SsaParser，并打一行点名日志；
 *  - 成功一次（这次 libass 出画面了）-> 计数清零，一次瞬态的失败不会把一部剧永久降级。
 *
 * 作用域是本进程（见 [LIMITATION]）：跨进程持久化要按条目落盘一份 map，收益远小于它带来的写盘量，
 * 而"这一次播放别再黑屏"这个需求在进程内就已经满足。
 */
internal class AssFailureGuard {

    private val counts = HashMap<String, Int>()

    fun key(mediaId: String?, label: String?): String =
        (mediaId?.trim().orEmpty().ifBlank { "-" }) + "|" + (label?.trim().orEmpty().ifBlank { "-" })

    fun recordFailure(key: String): Int {
        val next = (counts[key] ?: 0) + 1
        counts[key] = next
        return next
    }

    fun recordSuccess(key: String) {
        counts.remove(key)
    }

    fun count(key: String): Int = counts[key] ?: 0

    fun disabled(key: String): Boolean = shouldDisable(count(key))

    fun failureLogLine(key: String, count: Int): String =
        "libass 连续失败：" + key + " 第 " + count + " 次（上限=" + LIMIT + "，" +
            (if (shouldDisable(count)) "本条目改用 SsaParser" else "仍会再试一次 libass") + "）"

    companion object {
        /** 连续 2 次就停用这个条目的 libass。 */
        const val LIMIT = 2

        const val LIMITATION = "计数只在本进程内有效（不跨进程持久化）"

        fun shouldDisable(count: Int): Boolean = count >= LIMIT
    }
}

/**
 * E3：切回前台要不要恢复播放。
 *
 * 判据只有一条，但它在真机上有一种错法，所以单独钉住：切后台时**没在播**（用户自己按了暂停，或者
 * 已经播完）的，回前台绝不能自己开始放 —— 否则用户按下的暂停会被系统的一次 ON_START 抹掉。
 */
internal object ForegroundResume {

    /**
     * @param wasPlayingBefore 进后台那一刻真的在播（ViewModel 在 ON_STOP 记下的快照）
     * @param ended 这一场已经结束（片尾 / 跳过片尾），恢复播放没有意义
     */
    fun shouldResume(wasPlayingBefore: Boolean, ended: Boolean): Boolean = wasPlayingBefore && !ended
}
