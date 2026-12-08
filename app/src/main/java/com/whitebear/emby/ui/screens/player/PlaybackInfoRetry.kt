package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto

/**
 * PlaybackInfo 二次请求的判定与文案（纯函数）。
 *
 * 背景：PlaybackResolver 只认 mediaSources 的第一项，版本选择把选中的那条换到第一位就够了吗？
 * 对直连够；对**转码 / 直连重封装**不够 —— 那些地址是服务器在 PlaybackInfo 里按某个版本
 * 生成的，请求里没带 MediaSourceId 时它按默认版本生成。所以选中的版本若不是列表第一项，
 * 要再问一次并带上 MediaSourceId，拿第二次的响应开播。
 *
 * 这里只放"要不要问 / 用哪次响应 / 日志怎么写"，网络与副作用都在 PlayerViewModel 里，
 * 于是这几种组合（第一项 / 非第一项 / 有记忆 / 二次失败）可以在 JVM 上逐个钉住。
 */

/** 日志里的 原因=（需求点名的三态）。 */
internal const val SECOND_INFO_REASON_NOT_DEFAULT = "版本非默认"
internal const val SECOND_INFO_REASON_NO_NEED = "无需"
internal const val SECOND_INFO_REASON_FAILED = "失败回落"

/** 最终用哪一次的响应：[FIRST] 第一次、[SECOND] 第二次、[FALLBACK] 二次失败回落第一次。 */
internal enum class PlaybackInfoAttempt { FIRST, SECOND, FALLBACK }

/**
 * 一次判定。
 *
 * @param wanted 要不要发第二次请求（[attempt] 在请求完成前没有意义，调用方先读这个）。
 * @param attempt 用哪一次的响应。
 * @param reason 日志里的 原因=。
 */
internal data class SecondInfoDecision(
    val wanted: Boolean,
    val attempt: PlaybackInfoAttempt,
    val reason: String,
)

/**
 * 给定（选中 index、是否有记忆、二次请求是否成功）→ 要不要问、用哪一次。
 *
 * 触发条件只有一条：**选中的不是列表第一项**（[selectedIndex] > 0）。
 *
 * 记忆命中但落在第一项时**不再问**：那一版本来就是第一次请求返回的默认版本，再带一次
 * MediaSourceId 只会把起播时间多拖一个来回（实测每次播放都要多等一次请求，用户反馈"起播更容易卡"）。
 * hasMemory 参数保留只为调用点兼容，不再单独构成触发条件。
 *
 * @param secondSucceeded 第二次请求是否拿到了响应；**请求还没发出**时传 false —— 此时只读 [wanted]。
 */
internal fun decideSecondPlaybackInfo(
    selectedIndex: Int,
    hasMemory: Boolean,
    secondSucceeded: Boolean,
): SecondInfoDecision {
    val wanted = selectedIndex > 0
    if (!wanted) return SecondInfoDecision(false, PlaybackInfoAttempt.FIRST, SECOND_INFO_REASON_NO_NEED)
    return if (secondSucceeded) {
        SecondInfoDecision(true, PlaybackInfoAttempt.SECOND, SECOND_INFO_REASON_NOT_DEFAULT)
    } else {
        SecondInfoDecision(true, PlaybackInfoAttempt.FALLBACK, SECOND_INFO_REASON_FAILED)
    }
}

/**
 * 二次响应里到底有没有我们要的那一版（日志里的 命中=）。
 *
 * 服务器完全不认 MediaSourceId 时，返回的仍是默认版本的那一条：那是"问了但没命中"，
 * 与"没问"是两回事，排查时要能分开。
 */
internal fun secondInfoHit(mediaSourceId: String?, sources: List<MediaSourceDto>): Boolean {
    val wanted = mediaSourceId?.takeIf { it.isNotBlank() } ?: return false
    return sources.any { it.id == wanted }
}

/** `PlaybackInfo 二次请求：mediaSourceId=… 命中=是/否 耗时=…ms 原因=版本非默认|无需|失败回落`。 */
internal fun secondInfoLog(
    mediaSourceId: String?,
    hit: Boolean,
    elapsedMs: Long,
    reason: String,
): String = "PlaybackInfo 二次请求：mediaSourceId=" + (mediaSourceId?.takeIf { it.isNotBlank() } ?: "无") +
    " 命中=" + (if (hit) "是" else "否") +
    " 耗时=" + elapsedMs + "ms" +
    " 原因=" + reason
