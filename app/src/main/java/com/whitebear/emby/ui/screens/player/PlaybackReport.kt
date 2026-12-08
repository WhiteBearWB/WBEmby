package com.whitebear.emby.ui.screens.player

/**
 * A3：一次会话上报要带的四个新字段，每个都有确定的真值来源。
 *
 * 单独拎出来是因为 [PlayerViewModel] 本身跑不进纯 JVM 单测（一构造就要 Android 的 SystemClock 和
 * Compose 状态），而"服务器收到的到底是不是真值"必须能被断言。这里的输入就是 ViewModel 手里已有的
 * 字段，输出就是交给 [com.whitebear.emby.core.play.ProgressReporter] 的参数。
 */
internal data class ReportParams(
    /** 当前生效倍速（1.0 = 原速），对应 body 的 PlaybackRate。 */
    val playbackRate: Double,
    /** 当前条目的片长，0 = 未知（0 不进 body）。 */
    val runTimeTicks: Long,
    /** 剧集才有：下一集 id 列表（空 = 不上报 NowPlayingQueue）。 */
    val nextEpisodeIds: List<String>,
    /** 只有 Stop 用：是否看到了片尾。 */
    val playedToCompletion: Boolean,
)

internal object PlaybackReport {

    /** Emby 里"剧集"的类型名（[com.whitebear.emby.core.model.ItemDto.type]）。 */
    const val ITEM_EPISODE = "Episode"

    /**
     * 当前生效的倍速档位（千分比）：长按的临时倍速优先，松手回到记住的那一档。
     *
     * 引擎侧（mpv 的 `speed` / Exo 的 `setPlaybackSpeed`）与上报侧都只认这一个函数，所以
     * "界面上显示的倍速 / 引擎真的在跑的倍速 / 服务器收到的倍速"三者不会分家。
     */
    fun permille(temporarySpeed: Boolean, rememberedPermille: Int): Int =
        if (temporarySpeed) PlaybackSpeed.TEMPORARY_PERMILLE else PlaybackSpeed.normalizePermille(rememberedPermille)

    /**
     * 上报用的倍速，直接进 body。
     *
     * 刻意算成 `permille / 1000.0` 而不是把引擎那个 Float 转成 Double：这样它和 [PlaybackSpeed.label]
     * 显示的完全是同一个数（不会出现服务器收到 1.3330000638961792 这种值），而 500..3000 这一族档位
     * 在 Float 里本来就能精确表示，两条路数值相等。
     */
    fun rate(temporarySpeed: Boolean, rememberedPermille: Int): Double =
        permille(temporarySpeed, rememberedPermille) / 1000.0

    /**
     * 片长只认 item 的 `RunTimeTicks`。
     *
     * mpv 的 `duration` 与 Exo 的 `duration` 都可能是转码切片后的长度（mpv 还可能是 0 或未定状态），
     * 那不是这条片子的片长；取不到就是 0（= 不上报）。
     */
    fun runTimeTicks(itemTicks: Long?): Long = itemTicks?.takeIf { it > 0L } ?: 0L

    /**
     * 只有"这条是剧集"且"真的解析出了下一集"才报队列。
     *
     * 电影 / 最后一集 / 解析失败一律空列表：NowPlayingQueue 是给客户端的续播提示，报一个错的下一集
     * 比不报更糟。
     */
    fun nextEpisodeIds(itemType: String?, nextEpisodeId: String?): List<String> =
        if (itemType == ITEM_EPISODE && !nextEpisodeId.isNullOrBlank()) listOf(nextEpisodeId) else emptyList()

    /**
     * Stop 的 PlayedToCompletion：真的放到片尾才算。两个判据任一成立即可，因为两条路都真实存在：
     *  - 播放器已经报过结束（自然放完 / 跳到片尾 → [PlayerUi.ended]）；
     *  - 位置已经到达片长（引擎的结束回调还没回到 ViewModel，用户就切后台或退出了，走这条）。
     * 片长未知（<= 0）时只有前者能作证，绝不猜。
     */
    fun playedToCompletion(positionTicks: Long, runTimeTicks: Long, ended: Boolean): Boolean {
        if (ended) return true
        if (runTimeTicks <= 0L) return false
        return positionTicks >= runTimeTicks
    }

    /** 四个字段一次组装：调用点只负责给"原始事实"，换算全在这里。 */
    fun params(
        temporarySpeed: Boolean,
        rememberedPermille: Int,
        itemType: String?,
        itemTicks: Long?,
        nextEpisodeId: String?,
        positionTicks: Long,
        ended: Boolean,
    ): ReportParams {
        val runTime = runTimeTicks(itemTicks)
        return ReportParams(
            playbackRate = rate(temporarySpeed, rememberedPermille),
            runTimeTicks = runTime,
            nextEpisodeIds = nextEpisodeIds(itemType, nextEpisodeId),
            playedToCompletion = playedToCompletion(positionTicks, runTime, ended),
        )
    }
}
