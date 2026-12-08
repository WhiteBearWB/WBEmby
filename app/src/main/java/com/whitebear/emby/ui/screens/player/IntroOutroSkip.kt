package com.whitebear.emby.ui.screens.player

/**
 * B4：片头 / 片尾标记（本地打点）。
 *
 * 两个标记都是"边界"，不是"区间"：
 *  - [introEndMs]  = 正片真正开始的位置（跳过片头就是跳到它）；
 *  - [outroStartMs]= 正片结束、片尾开始的位置（到这里就算看完，直接进下一集）。
 *
 * -1 = 没打点。两颗标记都缺时整套跳过逻辑不存在，用户按左右键照旧。
 */
internal data class SkipMarkers(
    val introEndMs: Long = -1L,
    val outroStartMs: Long = -1L,
) {
    val hasIntro: Boolean get() = introEndMs > 0L
    val hasOutro: Boolean get() = outroStartMs > 0L
    val isEmpty: Boolean get() = !hasIntro && !hasOutro
}

/**
 * B4：打点校验 + 章节名兜底 + 跳过判定，全部是纯逻辑（真机验证与单测共用同一份判据）。
 *
 * 校验的三条（需求原文）：
 *  - 两个标记的间隔 ≥ [MIN_GAP_MS]（10s）：否则"片头"和"片尾"贴在一起，点一下就等于整片跳过；
 *  - 片头标记不越过半片：越过了说明用户点错了位置（或这是一部 5 分钟的短片）；
 *  - 片尾标记不早于半片：同理，反方向也拦一次。
 */
internal object IntroOutroSkip {

    /** 两颗标记之间至少 10s —— 详见类注释。 */
    const val MIN_GAP_MS = 10_000L

    /** 判定"已经到了片头结束点"的容差：跳过之后再报一次会把画面钉死在同一个位置。 */
    const val TOLERANCE_MS = 1_500L

    /** 章节名兜底用到的关键词。 */
    const val INTRO_CHAPTER = "正片"
    const val OUTRO_CHAPTER = "片尾"

    const val HINT_INTRO = "已跳过片头"
    const val HINT_OUTRO = "已跳到片尾"

    /** 校验失败的原因（null = 通过）。 */
    fun validate(introEndMs: Long, outroStartMs: Long, durationMs: Long): String? {
        if (durationMs <= 0L) return "片长未知，等播放器拿到片长再打点"
        if (introEndMs <= 0L) return "该片源没有片头标记"
        if (outroStartMs <= 0L) return "该片源没有片尾标记"
        if (introEndMs >= durationMs) return "片头标记超出片长"
        if (outroStartMs > durationMs) return "片尾标记超出片长"
        if (outroStartMs - introEndMs < MIN_GAP_MS) return "两个标记间隔不足 " + (MIN_GAP_MS / 1000L) + "s"
        val half = durationMs / 2L
        if (introEndMs > half) return "片头标记超过半片"
        if (outroStartMs < half) return "片尾标记早于半片"
        return null
    }

    /** 单个标记的即时校验（设置时只点了其中一个）。[isIntro] 决定它落在哪一半。 */
    fun validateOne(positionMs: Long, durationMs: Long, isIntro: Boolean): String? {
        if (durationMs <= 0L) return "片长未知，等播放器拿到片长再打点"
        if (positionMs <= 0L) return "位置无效"
        val half = durationMs / 2L
        return if (isIntro) {
            if (positionMs > half) "片头标记超过半片" else null
        } else {
            if (positionMs < half) "片尾标记早于半片" else null
        }
    }

    /** Emby 章节名兜底：含「正片」的第一章起点就是片头结束点。 */
    fun introEndFromChapters(chapters: List<Pair<String, Long>>): Long? =
        chapters.firstOrNull { (title, _) -> title.contains(INTRO_CHAPTER) }
            ?.second
            ?.takeIf { it > 0L }

    /** Emby 章节名兜底：含「片尾」的第一章起点就是片尾开始点。 */
    fun outroStartFromChapters(chapters: List<Pair<String, Long>>): Long? =
        chapters.firstOrNull { (title, _) -> title.contains(OUTRO_CHAPTER) }
            ?.second
            ?.takeIf { it > 0L }

    /** 章节兜底出来的两颗标记也要过同一套校验，不合格就当没有。 */
    fun markersFromChapters(chapters: List<Pair<String, Long>>, durationMs: Long): SkipMarkers {
        val intro = introEndFromChapters(chapters) ?: -1L
        val outro = outroStartFromChapters(chapters) ?: -1L
        if (intro <= 0L && outro <= 0L) return SkipMarkers()
        if (intro > 0L && outro > 0L && validate(intro, outro, durationMs) == null) {
            return SkipMarkers(intro, outro)
        }
        // 只有一半可用时也要过单点校验：一半的正确标记仍然能单独发挥作用。
        val okIntro = if (intro > 0L && validateOne(intro, durationMs, isIntro = true) == null) intro else -1L
        val okOutro = if (outro > 0L && validateOne(outro, durationMs, isIntro = false) == null) outro else -1L
        return SkipMarkers(okIntro, okOutro)
    }

    /** 跳过一次之后就别再跳：两个独立的闸门，否则 seek 之后的那一拍会把自己再触发一遍。 */
    data class Progress(
        val introSkipped: Boolean = false,
        val outroReached: Boolean = false,
    )

    sealed interface Action {
        /** 什么都不做。 */
        data object None : Action

        /** 跳到 [positionMs]（片头跳过）。 */
        data class SeekTo(val positionMs: Long, val hint: String) : Action

        /** 当作播完（片尾跳过）：由调用方走既有的"结束/下一集"通道。 */
        data class Finish(val hint: String) : Action
    }

    /**
     * 每一拍（或每一次位置变化）问一次的判定。
     *
     * 顺序：先片头后片尾。片头命中时只看片头（刚 seek 过去的那一拍不该立刻又被片尾规则命中），
     * 片尾只在"位置已经到片尾开始点之后"才触发。
     */
    fun decide(
        positionMs: Long,
        durationMs: Long,
        markers: SkipMarkers,
        skipIntro: Boolean,
        skipOutro: Boolean,
        progress: Progress,
    ): Action {
        if (durationMs <= 0L) return Action.None
        if (skipIntro && markers.hasIntro && !progress.introSkipped) {
            if (positionMs + TOLERANCE_MS < markers.introEndMs) {
                return Action.SeekTo(markers.introEndMs, HINT_INTRO)
            }
        }
        if (skipOutro && markers.hasOutro && !progress.outroReached) {
            if (positionMs + TOLERANCE_MS >= markers.outroStartMs) {
                return Action.Finish(HINT_OUTRO)
            }
        }
        return Action.None
    }
}
