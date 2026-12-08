package com.whitebear.emby.ui.screens.player

/**
 * 断流之后的**一次性重连**状态机 + 那一行 IO 取证（纯逻辑，可进 JVM 单测）。
 *
 * 要解决的问题（用户原话）：4K HDR 直连播几分钟就报 ERROR_CODE_IO_UNSPECIFIED(2000)。起播正常、
 * 几分钟后中断 —— 这不是"地址错了"，而是中转/反代线路把那条长连接掐掉了。播放器这一刻手里什么都
 * 没做错，唯一有意义的动作是**按当前位置重新开一把**（重取 PlaybackInfo、重拼地址、从当前位置 prepare，
 * 复用 403 自愈那条路径，不造第二套）。
 *
 * 两道闸门，缺一个就会变成"断一次重连一次"的死循环：
 *  1. **已播门槛 [MIN_PLAYED_MS]**：断在起播阶段（< 60s）不算"断流"，那是起播问题，交给既有的
 *     引擎/片源兜底；只有播了一段时间之后的那次中断才值得花一次重连；
 *  2. **本场一次**：重连过之后再来一次同样的错误，就把可读错误交给界面（[Action.GIVE_UP]）。
 *     第二场播放（换集）由调用方 [reset] 复位。
 *
 * 为什么门槛用"已播时长"而不是"播放位置"：接着上次的进度继续看时，位置可能一上来就是 1800s，
 * 但真正播了 3 秒 —— 用位置判断会把"刚起播就断"误当成"播了很久才断"。
 */
internal class PlaybackIoRecovery {

    /** 命中 IO 错误之后该做什么。 */
    internal enum class Action {
        /** 不是 IO 族错误，或还没越过已播门槛：这条路不管。 */
        NONE,

        /** 本场第一次"播了一会儿才断"：按当前位置重连一次。 */
        RECONNECT,

        /** 本场已经重连过：停手，把可读错误交给界面。 */
        GIVE_UP,
    }

    private var reconnected = false

    /** 本场是不是已经把重连用掉了（日志/单测用）。 */
    val used: Boolean get() = reconnected

    /** 换场复位：新的一集/新的一部片子重新拥有一次机会。 */
    fun reset() {
        reconnected = false
    }

    /**
     * @param errorCode media3 的错误码（2000/2001/2002 才是 IO 族，见 [IO_ERROR_CODES]）
     * @param playedMs  这一场**真正播了多久**（首帧之后到现在的墙钟时间，不是播放位置）
     */
    fun onFailure(errorCode: Int, playedMs: Long): Action = when {
        !isIoErrorCode(errorCode) -> Action.NONE
        playedMs < MIN_PLAYED_MS -> Action.NONE
        !reconnected -> {
            reconnected = true
            Action.RECONNECT
        }
        else -> Action.GIVE_UP
    }

    companion object {

        /**
         * "断流"的已播门槛：60 秒。低于它归起播问题（引擎/片源兜底那条路），高于它才是"播到一半断"。
         */
        const val MIN_PLAYED_MS = 60_000L

        /**
         * 跑在这条路上的错误码。media3 只从 IOException 一族里产出这三个：
         *  - 2000 IO_UNSPECIFIED：其余 IOException（连接被 reset、流被截断、TLS 握手中断…）；
         *  - 2001 NETWORK_CONNECTION_FAILED：ConnectException/UnknownHostException（DNS 抖动）；
         *  - 2002 NETWORK_CONNECTION_TIMEOUT：SocketTimeoutException（含 30s/60s 的 read timeout）。
         * 2003（服务器回了个不是媒体的东西）、2004（HTTP 状态码）不在里面：它们已经有各自的路
         * （4xx 探针、403 自愈）。
         */
        val IO_ERROR_CODES = setOf(2000, 2001, 2002)

        /** 需求点名的错误码（文案里逐字出现）。 */
        const val IO_UNSPECIFIED = 2000

        /** 取证行的前缀（真机 grep 这一行）。 */
        const val LOG_PREFIX = "播放IO错误："

        /** 读不到的字段一律写这个，不写 0（0 是一个会骗人的值：它看起来像"没读过任何字节"）。 */
        const val UNKNOWN = "未知"

        /** 重连也用掉之后给用户的一句话（需求点名，逐字）。 */
        const val GIVE_UP_TEXT = "播放失败：网络连接中断（HTTP IO 2000），请重试或切换线路"

        /** message 只取前 80 字：异常 message 偶尔带一长串 header，grep 的人不需要它。 */
        const val MESSAGE_MAX_CHARS = 80

        /** 断流重连的失败日志前缀（后面接异常 message 与右括号）。 */
        const val FAIL_LOG_HEAD = "播放IO：断流重连未能完成（"

        fun isIoErrorCode(errorCode: Int): Boolean = errorCode in IO_ERROR_CODES

        /**
         * 那一行取证（需求逐字给的结构）：
         * 播放IO错误：cause=… message=… 位置=…s 缓冲=…s 已读字节=… 请求Range=… 引擎=exo|mpv
         *
         * @param cause 最内层异常类名（[rootCauseName]）
         * @param message 最内层异常的 message（压成一行、最多 [MESSAGE_MAX_CHARS] 字）
         * @param positionMs 播放位置；null = 读不到
         * @param bufferedAheadMs 前方缓冲（buffered - position）；null = 读不到
         * @param bytesRead 这次请求已读字节；null = 读不到（mpv 侧没有这个量）
         * @param range 请求的 Range；null = 没有
         * @param engine "exo" / "mpv"（[EngineStickiness.engineLabel] 的口径）
         */
        fun ioErrorLog(
            cause: String?,
            message: String?,
            positionMs: Long?,
            bufferedAheadMs: Long?,
            bytesRead: Long?,
            range: String?,
            engine: String?,
        ): String = LOG_PREFIX +
            "cause=" + text(cause) +
            " message=" + shortMessage(message) +
            " 位置=" + seconds(positionMs) +
            " 缓冲=" + seconds(bufferedAheadMs) +
            " 已读字节=" + bytes(bytesRead) +
            " 请求Range=" + text(range) +
            " 引擎=" + text(engine)

        /** 开始重连那一行：说清"播了多久才断、从哪个位置重连"。 */
        fun reconnectLog(playedMs: Long, positionMs: Long, engine: String?): String =
            "播放IO：断流重连（已播=" + (playedMs.coerceAtLeast(0L) / 1000L) + "s 位置=" +
                positionMs.coerceAtLeast(0L) + "ms 引擎=" + text(engine) + "）"

        /** 重连成功、重新 prepare 之后那一行：位置与新的 mediaSourceId 一起留证。 */
        fun reconnectedLog(mediaSourceId: String?, positionMs: Long): String =
            "播放IO：已按位置重连（mediaSourceId=" + text(mediaSourceId) + " 位置=" + positionMs + "ms）"

        /** 重连也用掉了：这一行与可读错误一起出现，方便把 logcat 和用户看到的那句话对上。 */
        fun giveUpLog(): String = "播放IO：重连已用尽（本场 1 次），不再重试"

        /** 最内层异常（沿 cause 链走到头）：取证行里的 cause/message 读的是它。 */
        fun rootCause(error: Throwable?): Throwable? {
            var current = error
            var depth = 0
            while (current?.cause != null && current.cause !== current && depth < MAX_CAUSE_DEPTH) {
                current = current.cause
                depth++
            }
            return current
        }

        /** 取证行的 cause 位：最内层异常的类名；读不到写 [UNKNOWN]。 */
        fun rootCauseName(error: Throwable?): String? = rootCause(error)?.javaClass?.simpleName

        /** 取证行的 message 位：最内层异常的 message（它是 socket/SSL 层真正的那句话）。 */
        fun rootCauseMessage(error: Throwable?): String? = rootCause(error)?.message

        /** cause 链最多走这么深：防止构造出来的循环 cause 把日志线程转住。 */
        const val MAX_CAUSE_DEPTH = 8

        private fun text(value: String?): String =
            value?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN

        private fun shortMessage(value: String?): String {
            val flat = value?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (flat.isEmpty()) return UNKNOWN
            return flat.take(MESSAGE_MAX_CHARS)
        }

        private fun seconds(ms: Long?): String =
            if (ms == null || ms < 0L) UNKNOWN else (ms / 1000L).toString() + "s"

        private fun bytes(value: Long?): String =
            if (value == null || value < 0L) UNKNOWN else value.toString()
    }
}
