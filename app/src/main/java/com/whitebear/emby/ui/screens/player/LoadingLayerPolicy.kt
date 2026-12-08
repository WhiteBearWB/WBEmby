package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 加载层（[PlayerUiState.loading]）的**收敛判据**，纯函数，单测钉住。
 *
 * 真机现象（43 轨的片源，`loadfile` 花了 3775ms）：`vo-configured` 与 TextureView 的首帧都到了，
 * 加载层却一直挂着。代码事实是——mpv 这一路**只有一个**地方清 `loading`（`onMpvReady`），
 * 而它是一次性事件：
 *  - MpvPlayer 那侧每代只有一条就绪通知（`awaitingFileLoaded` + `fileLoadedGeneration == loadGeneration`），
 *    消费掉之后同一代的其它画面证据一律按"重复通知"丢弃；
 *  - ViewModel 这侧还有 `released` / `!mpvMode` / `mpv == null` 三道早退。
 * 于是"那条通知没到/晚到/代已换"的每一种情况都表现为：画面在放，加载层永收不掉。
 *
 * 这里给的是**与就绪事件解耦**的第二条收敛路径：只要"画面已经成立 + 播放位置在前进 + 不是暂停"，
 * 无论那条一次性通知有没有生效过，加载层都必须收。判定幂等（`loading` 已是 false 就直接返回 false，
 * 不产生第二次状态写入），因此可以在每 200~300ms 的 ticker 里无条件调用。
 */
internal object LoadingConvergence {

    /** "位置在前进"的最小增量：小于它的差值可能只是采样抖动，不足以证明时钟在走。 */
    const val MIN_PROGRESS_SECONDS = 0.3

    /**
     * @param loading 当前是否还挂着加载层（false = 已经收掉，本次不必再写状态）
     * @param pictureVisible 画面**真的**成立：mpv 的 `vo-configured`+输出尺寸，或 TextureView 已合成过帧
     * @param paused 引擎自报暂停（paused-for-cache 不算，那是 buffering）
     * @param failureVisible 失败已经要显示（error != null）：失败提示优先于收加载层
     * @param positionSeconds 当前播放时钟（秒）
     * @param baselineSeconds 画面成立后第一个采样点的播放时钟；null = 本次还没有基线
     */
    fun shouldClear(
        loading: Boolean,
        pictureVisible: Boolean,
        paused: Boolean,
        failureVisible: Boolean,
        positionSeconds: Double,
        baselineSeconds: Double?,
    ): Boolean {
        if (!loading || !pictureVisible || paused || failureVisible) return false
        if (!positionSeconds.isFinite()) return false
        val baseline = baselineSeconds
        if (baseline == null || !baseline.isFinite()) return false
        return positionSeconds - baseline >= MIN_PROGRESS_SECONDS
    }

    /** 证据串：`位置前进（1717.200→1717.600s）`。真机上一眼能对上播放时钟到底有没有走。 */
    fun progressEvidence(baselineSeconds: Double?, positionSeconds: Double): String =
        LoadingLayerTrace.WHY_PROGRESS + "（" + clock(baselineSeconds) + "→" + clock(positionSeconds) + "s）"

    private fun clock(seconds: Double?): String =
        if (seconds != null && seconds.isFinite()) String.format(Locale.US, "%.3f", seconds) else "?"
}

/**
 * 加载层翻转的两行日志（tag=WBEmby/Player）。
 *
 * 固定格式是有原因的：这条链路上"加载层什么时候收的、依据是什么"以前只能靠推理，
 * 现在一行日志就能回答，而且 `依据=` 后面是有限集合，grep 一下就能统计各类依据。
 */
internal object LoadingLayerTrace {

    /** 首帧/就绪事件（[PlayerViewModel] 的 `onMpvReady` / `onReady`）。 */
    const val WHY_FIRST_FRAME = "首帧"

    /** ticker 里的幂等收敛（[LoadingConvergence]）。 */
    const val WHY_PROGRESS = "位置前进"

    /** 失败路径：加载层收掉，让错误提示出现。 */
    const val WHY_FAILURE = "失败"

    /** 起播：`load()` 与 `startMpvPlayback` 把加载层叫出来。 */
    const val WHY_START = "起播"

    /** 换引擎（`fallbackToExoPlayer`）：新引擎重新起播，加载层必须重新挡住。 */
    const val WHY_ENGINE_SWITCH = "换引擎"

    fun hideLine(evidence: String): String = "加载层：true→false 依据=" + evidence

    fun showLine(reason: String): String = "加载层：false→true 依据=" + reason
}
