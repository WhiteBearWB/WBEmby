package com.whitebear.emby.ui.screens.detail

/**
 * 详情页 → 播放器 的一次性选择传递（进程内单例）。
 *
 * 为什么不用导航参数：`onPlay(itemId, resumeTicks)` 的签名由 AppNav 持有，不能改；
 * 详情页把选择 [put] 进来，播放器侧在解出 playbackInfo 之后 [consume] 一次（读完即清空），
 * 这样"没有选择就沿用服务器默认轨"和"选了就用选中的"两种情况都成立。
 *
 * 下标约定（两套都给，播放器按自己手上的数据取用）：
 *  - `audioStreamIndex` / `subtitleStreamIndex` 是 Emby 的绝对流号（[com.whitebear.emby.core.model.MediaStreamDto.index]），
 *    和 media3 trackGroup.id 对得上，跨片源也稳定可比；
 *  - `audioPosition` / `subtitlePosition` 是该片源内 Audio/Subtitle 过滤后的顺序号，
 *    可直接喂给 `PlayerViewModel.selectAudio(position)` / `selectSubtitle(position)`；
 *  - `subtitlePosition == null && subtitleStreamIndex == null` 表示用户选了"关闭字幕"。
 */
object PlaybackChoice {

    /** 一次播放选择。 */
    data class Choice(
        /** 要播放的条目 id（电影是自身，剧集是那一集）。播放器用它校验这份选择是不是给自己的。 */
        val itemId: String,
        /** 片源 id：`MediaSourceDto.id`，可能为空（服务器没给）。 */
        val sourceId: String?,
        /** 音轨的 Emby 绝对流号。 */
        val audioStreamIndex: Int?,
        /** 音轨在该片源 Audio 轨里的顺序号（0 基）。 */
        val audioPosition: Int?,
        /** 字幕的 Emby 绝对流号；null = 关闭字幕。 */
        val subtitleStreamIndex: Int?,
        /** 字幕在该片源 Subtitle 轨里的顺序号（0 基）；null = 关闭字幕。 */
        val subtitlePosition: Int?,
        /**
         * 详情页是否**替这一场定了字幕**（抽屉里显示的那一条，含"关闭字幕"）。
         *
         * 这一位是"详情页明明选了字幕，进去还是没字幕"的根因修复点：旧实现只看
         * `subtitleStreamIndex == null && subtitlePosition == null` 就认定"用户要关闭字幕"，
         * 而"详情页没有这条记忆"同样会产出两个 null —— 于是**没选过字幕**的影片被当成
         * "用户关掉了字幕"，播放器一开始就 disableSubtitles()。
         *
         * 现在只有详情页真的显示了某条字幕（或「关闭字幕」）时这一位才为 true；
         * 为 false 时播放器按自己的默认判定（[com.whitebear.emby.ui.screens.player.DefaultSubtitle]）走。
         */
        val subtitleKnown: Boolean = false,
    ) {
        /** 用户是否明确要求关闭字幕（必须配合 [subtitleKnown] 看，见上面的说明）。 */
        val subtitlesOff: Boolean
            get() = subtitleKnown && subtitleStreamIndex == null && subtitlePosition == null

        /** 这份选择对"轨道"有没有话说：没有的话播放器仍要走轨道记忆/默认判定。 */
        val hasTrackChoice: Boolean
            get() = audioPosition != null || audioStreamIndex != null || subtitleKnown
    }

    @Volatile
    private var pending: Choice? = null

    /**
     * 详情页此刻**显示**的选择（按 itemId，进程内、不落盘）。
     *
     * 与 [pending] 的区别：[pending] 是"要交给播放器的那一份"，而这里是"抽屉此刻长什么样"。
     * 两者必须一致 —— 所以详情页每次算出/改动显示值都写一份进来，主按钮直连播放时
     * [com.whitebear.emby.ui.screens.detail.rememberedChoice] 优先读它：
     * **抽屉显示第 k 条，播放就用第 k 条**，中间不再经过"有没有写进记忆"这道容易漏的关卡。
     */
    private val shown = java.util.concurrent.ConcurrentHashMap<String, Choice>()

    /** 详情页写入选择（覆盖上一次未消费的选择）。 */
    fun put(choice: Choice) {
        pending = choice
    }

    /** 播放器读取并清空；没有选择时返回 null（走服务器默认轨）。 */
    fun consume(): Choice? {
        val value = pending
        pending = null
        return value
    }

    /** 记录"详情页此刻显示的选择"（同一个 itemId 覆盖）。 */
    fun noteShown(choice: Choice) {
        if (choice.itemId.isBlank()) return
        shown[choice.itemId] = choice
    }

    /** 读回"详情页此刻显示的选择"；没有（没进过详情页 / 已清理）时是 null。 */
    fun shown(itemId: String): Choice? = shown[itemId]

    /** 离开详情页时清掉这一条的显示快照（不落盘，也不影响已 put 的一次性选择）。 */
    fun clearShown(itemId: String) {
        shown.remove(itemId)
    }
}
