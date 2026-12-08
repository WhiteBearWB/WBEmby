package com.whitebear.emby.ui.screens.player

/**
 * 播放器的"能不能对按键作出反应"，以及按键路径上所有算术的**全函数**版本（纯 Kotlin，单测钉住）。
 *
 * 为什么需要它：真机上"卡在加载页 + 按几次遥控键就崩"是一条只有按键能触发的路径，
 * 而按键处理里读的是**引擎状态**（时长 / 轨道列表 / 播放器实例），这些在"还没就绪"时要么是 0、
 * 要么根本不存在。旧代码在绝大多数地方已经自己判过（例如 `durationMs > 0` 才 clamp），
 * 但那是一处一处补的，看不到"未就绪状态下这些入口都安全"这个整体结论。
 *
 * 于是把判据集中到这一层，屏幕与 ViewModel 只问它；单测则可以直接枚举"未就绪"的每一种形态。
 */
internal data class PlayerReadiness(
    /** 引擎实例存在（mpv 句柄或 ExoPlayer）。false = 还没有任何东西可以 seek。 */
    val enginePresent: Boolean,
    /** 播放地址已解析（[PlayerViewModel.resolved] 非 null）：轨道面板有数据可列。 */
    val mediaResolved: Boolean,
    /** 仍在起播（加载层挂着）。它不阻止 seek——用户在长起播里快进是正常需求。 */
    val loading: Boolean,
) {
    /** 按键可以落到引擎上（seek / 暂停切换）。 */
    val canSeek: Boolean get() = enginePresent

    /** 可以打开轨道面板：没有解析结果时面板里一行数据都没有，读下标就是越界风险。 */
    val canOpenPanels: Boolean get() = mediaResolved

    /** 可以切轨：同上，并且必须有真实的轨道列表。 */
    val canSwitchTracks: Boolean get() = mediaResolved
}

internal object PlayerKeyGuards {

    fun readiness(
        released: Boolean,
        mpvMode: Boolean,
        mpvHandlePresent: Boolean,
        exoPresent: Boolean,
        mediaResolved: Boolean,
        loading: Boolean,
    ): PlayerReadiness {
        if (released) return PlayerReadiness(enginePresent = false, mediaResolved = false, loading = loading)
        val engine = if (mpvMode) mpvHandlePresent else exoPresent
        return PlayerReadiness(enginePresent = engine, mediaResolved = mediaResolved, loading = loading)
    }

    /**
     * 一次方向键的预览累加：单调、clamp 到 `[0, duration]`、并且对极端值安全。
     *
     * `durationMs <= 0`（片长还没到）时只做下界 clamp —— 旧代码在 `PlayerScreen.previewSeek` 里
     * 自己写过这条判断，这里是同一份规则的唯一实现。
     */
    fun seekPreview(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        var target = saturatingAdd(positionMs.coerceAtLeast(0L), deltaMs)
        if (target < 0L) target = 0L
        if (durationMs > 0L && target > durationMs) target = durationMs
        return target
    }

    /** 提交给引擎的绝对位置：同样的 clamp 规则，`durationMs` 未知时不设上界。 */
    fun seekTarget(targetMs: Long, durationMs: Long): Long {
        var target = targetMs.coerceAtLeast(0L)
        if (durationMs > 0L && target > durationMs) target = durationMs
        return target
    }

    /**
     * 面板下标 → 真实下标：越界返回 null（调用方早退），**绝不**把下标直接拿去索引。
     * 记忆里的下标来自上一场播放，"换了版本/片源之后偏大"是常态。
     */
    fun trackPosition(position: Int, size: Int): Int? =
        if (size > 0 && position in 0 until size) position else null

    /** Long 相加的饱和版本：按键连按不该因为溢出翻成负数。 */
    private fun saturatingAdd(base: Long, delta: Long): Long {
        val sum = base + delta
        // 溢出检测：两个加数同号而结果异号。
        return if (((base xor sum) and (delta xor sum)) < 0L) {
            if (delta > 0L) Long.MAX_VALUE else Long.MIN_VALUE
        } else {
            sum
        }
    }
}
