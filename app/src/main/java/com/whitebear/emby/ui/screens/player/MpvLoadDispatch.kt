package com.whitebear.emby.ui.screens.player

/**
 * loadfile 投递判据与探测日志频率的纯逻辑部分。
 *
 * 抽出来的原因和 [MpvInitOrder] 一样：[PlayerViewModel] / [MpvPlayer] 那条链路挂在真实句柄和 Handler
 * 上，进不了单测，而"这一代到底要不要投 loadfile"正是这次真机故障的成因——内核 init 了、探测循环在等
 * track-list、看门狗在等首帧，而 `loadfile` 从来没进过命令流（文件从未打开）。
 */
internal object MpvLoadDispatch {

    /**
     * 投递 loadfile 的**唯一**判据：已 init（有画面输出绑定）、有播放地址、且本代还没有投过。
     *
     * 三个条件缺一不可，'本代投过' 由调用方持有的代号比对给出——重复投递会把正在打开的流冲掉，
     * 而漏投会让 mpv 起来一个空内核（"文件尚未打开"）。
     */
    fun shouldIssue(
        released: Boolean,
        mpvMode: Boolean,
        hasBackend: Boolean,
        surfaceAttached: Boolean,
        hasUrl: Boolean,
        generation: Int,
        submittedGeneration: Int,
    ): Boolean {
        if (released || !mpvMode) return false
        if (!hasBackend || !surfaceAttached || !hasUrl) return false
        return submittedGeneration != generation
    }

    /**
     * 探测循环里"还没有 track-list"那行日志的频率：第 1 次、第 5 次，之后每 10 次一次。
     *
     * 采样是 250ms 一拍，每拍一行会在 12s 的窗口里刷出几十行，把同一次起播里真正有用的证据
     * （plan / VO / 解码器）压掉；而"第 1 次"和"第 5 次"恰好是"刚投递"与"一秒后仍然没打开"两个判点。
     */
    fun probeLogDue(sample: Int): Boolean =
        sample == 1 || sample == 5 || (sample > 0 && sample % 10 == 0)
}
