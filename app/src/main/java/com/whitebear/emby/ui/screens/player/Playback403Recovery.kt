package com.whitebear.emby.ui.screens.player

/**
 * 403 的**一次性自愈**状态机（纯逻辑，可进 JVM 单测）。
 *
 * 为什么要自愈：播放地址是在 load 时按当时的会话 token 拼好并缓存的。静默重登换 token 之后，
 * 缓存里那份 URL 的 api_key 就是过期值；ExoPlayer 拿它请求，服务器答 403 —— 而这既不是权限问题
 * 也不是网络问题，重取一次 PlaybackInfo 就恢复了。所以命中 403 时允许**一次**重建：清掉这次的
 * PlaybackInfo/URL 快照 → 用当前 token 重新要一次 PlaybackInfo（带 mediaSourceId）→ 从当前位置重试。
 *
 * 熔断：**每次播放最多一次**。第二次 403 就停 —— 再试第三次只会把同一份拒绝再问一遍，用户盯着的是
 * 加载圈而不是答案。宽限期（[reset]）只在换场（load）时给，换引擎/换片源不算新的一场。
 */
internal class Playback403Recovery {

    /** 命中 403 之后该做什么。 */
    internal enum class Action {
        /** 不是 403：这条路不管。 */
        NONE,

        /** 本场第一次 403：重建播放源并重试一次。 */
        HEAL,

        /** 本场已经自愈过：停手，把可读错误交给界面。 */
        GIVE_UP,
    }

    private var healed = false

    /** 本场是不是已经把自愈用掉了（日志/单测用）。 */
    val used: Boolean get() = healed

    /** 换场复位：新的一集/新的一部片子重新拥有一次机会。 */
    fun reset() {
        healed = false
    }

    /**
     * @param httpCode 这次失败携带的 HTTP 状态码（媒体栈给不出来的就是 null）。
     */
    fun onFailure(httpCode: Int?): Action = when {
        httpCode != FORBIDDEN_STATUS -> Action.NONE
        !healed -> {
            healed = true
            Action.HEAL
        }
        else -> Action.GIVE_UP
    }

    companion object {
        /** HTTP 403：服务器的拒绝（与 401 的"凭据无效"分开处理）。 */
        const val FORBIDDEN_STATUS = 403

        /** 自愈也失败时给用户的一句话（需求点名）。 */
        const val GIVE_UP_TEXT = "播放失败：服务器拒绝访问（403），请检查账号权限或重新登录"

        /** 自愈失败那一行日志（需求点名）。 */
        const val GIVE_UP_LOG = "播放403：自愈失败（已重试 1 次）"

        /** 开始自愈那一行日志：说清"因为什么、拿什么重建"。 */
        fun healLog(mediaSourceId: String?, playSessionId: String?): String =
            "播放403：开始自愈（重建 PlaybackInfo mediaSourceId=" +
                (mediaSourceId?.takeIf { it.isNotBlank() } ?: "无") +
                " playSessionId=" + (playSessionId?.takeIf { it.isNotBlank() } ?: "无") + "）"

        /** 自愈成功、重新 prepare 之后那一行：位置与新的 mediaSourceId 一起留证。 */
        fun healedLog(mediaSourceId: String?, positionMs: Long): String =
            "播放403：已重建播放源并从当前位置重试（mediaSourceId=" +
                (mediaSourceId?.takeIf { it.isNotBlank() } ?: "无") + " 位置=" + positionMs + "ms）"
    }
}
