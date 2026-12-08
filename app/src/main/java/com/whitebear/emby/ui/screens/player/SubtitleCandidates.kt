package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto

/**
 * 字幕候选列表的**唯一来源** —— 详情页抽屉与播放器都调 [subtitleCandidateSetOf]，
 * 同一影片、同一片源必须拿到同一份列表（顺序也一样），否则"抽屉里显示第 2 条、播放器按第 3 条选"
 * 这种错位会重新出现。
 *
 * 为什么需要抽出来：改动前两侧各拼一份 —— 详情页吃 `PlaybackInfo.MediaSources[选中].MediaStreams`，
 * 播放器吃 `ResolvedPlayback.subtitleStreams`（同样是 MediaSources 的第一项，但这个"第一项"是
 * [com.whitebear.emby.core.play.PlaybackResolver] 自己挑的）。两处一旦对"哪一版 / 怎么过滤"理解不同，
 * 用户看到的就是"详情页明明有字幕，进去却判定没有字幕 → 关闭"。
 *
 * 合并口径（顺序即面板下标，不能随意重排）：
 *  1. 播放器侧已经解析出来的字幕轨（`ResolvedPlayback.subtitleStreams`）在前，保持原顺序；
 *  2. 选中片源自带的字幕轨接在后面，只补前一段里没有的（按 Emby 的 `Index` 认同一轨）；
 *  3. 前两段都为空时才用 item 侧（`ItemDto.MediaSources`）的流兜底一次 —— 这一步是为了
 *     "PlaybackInfo 的 streams 为空/少"那类片源：宁可多给一条候选，也不要直接判定"无字幕 → 关闭"。
 */
internal const val SUBTITLE_SOURCE_DETAIL = "detail"
internal const val SUBTITLE_SOURCE_PLAYBACK = "playback"

/**
 * 一次候选计算的结果。
 *
 * @param streams 合并后的字幕候选（下标 = 面板/抽屉坐标）。
 * @param playbackCount 播放器侧进来的字幕轨条数。
 * @param sourceCount 选中片源自带的字幕轨条数。
 * @param itemCount item 侧兜底流的条数（全部类型，已在这里过滤成 Subtitle）。
 */
internal data class SubtitleCandidateSet(
    val streams: List<MediaStreamDto> = emptyList(),
    val playbackCount: Int = 0,
    val sourceCount: Int = 0,
    val itemCount: Int = 0,
) {
    /** playback 与片源侧都没给、真正落到 item 兜底：日志要显式说一句。 */
    val usedItemFallback: Boolean get() = playbackCount == 0 && sourceCount == 0 && itemCount > 0
}

/**
 * 字幕候选：`sources`（PlaybackInfo 的全部版本）+ `selectedSourceId`（当前这一版）+ 两侧的流。
 *
 * @param sources 服务器返回的全部片源（PlaybackInfo.MediaSources）。
 * @param selectedSourceId 当前选中的片源 id；null / 不存在时按第一项。
 * @param playbackStreams 播放器侧已解析的字幕轨（可为空）。
 * @param itemStreams item 侧的流（`ItemDto.MediaSources.flatMap { it.mediaStreams }`），只用于兜底。
 */
internal fun subtitleCandidateSetOf(
    sources: List<MediaSourceDto>,
    selectedSourceId: String?,
    playbackStreams: List<MediaStreamDto>,
    itemStreams: List<MediaStreamDto> = emptyList(),
): SubtitleCandidateSet {
    val source = selectedSourceOf(sources, selectedSourceId)
    val fromPlayback = subtitlesOf(playbackStreams)
    val fromSource = subtitlesOf(source?.mediaStreams.orEmpty())
    val fromItem = subtitlesOf(itemStreams)
    // LinkedHashMap = 顺序稳定 + 去重：同一片源里两个来源描述的是同一条轨时只留第一次出现的那一份。
    val merged = LinkedHashMap<String, MediaStreamDto>()
    fromPlayback.forEach { merged.putIfAbsent(candidateKeyOf(it), it) }
    fromSource.forEach { merged.putIfAbsent(candidateKeyOf(it), it) }
    if (merged.isEmpty()) {
        fromItem.forEach { merged.putIfAbsent(candidateKeyOf(it), it) }
    }
    return SubtitleCandidateSet(
        streams = merged.values.toList(),
        playbackCount = fromPlayback.size,
        sourceCount = fromSource.size,
        itemCount = fromItem.size,
    )
}

/** 只要列表的入口（详情页与播放器绝大多数调用点）。 */
internal fun subtitleCandidatesOf(
    sources: List<MediaSourceDto>,
    selectedSourceId: String?,
    playbackStreams: List<MediaStreamDto>,
    itemStreams: List<MediaStreamDto> = emptyList(),
): List<MediaStreamDto> =
    subtitleCandidateSetOf(sources, selectedSourceId, playbackStreams, itemStreams).streams

/** 选中那一版：id 命中就用它，否则第一项（与 [com.whitebear.emby.core.play.PlaybackResolver] 同口径）。 */
internal fun selectedSourceOf(sources: List<MediaSourceDto>, selectedSourceId: String?): MediaSourceDto? {
    val wanted = selectedSourceId?.trim()?.takeIf { it.isNotEmpty() }
    if (wanted != null) {
        sources.firstOrNull { it.id?.trim() == wanted }?.let { return it }
    }
    return sources.firstOrNull()
}

private fun subtitlesOf(streams: List<MediaStreamDto>): List<MediaStreamDto> =
    streams.filter { it.type?.equals("Subtitle", ignoreCase = true) == true }

/**
 * 同一轨的识别键：Emby 的 [MediaStreamDto.index] 在一个片源内唯一，所以有 index 就只认 index；
 * 没有（异常的服务器响应 / 手工构造）时才退到"编码 + 语言 + 标题"。
 */
private fun candidateKeyOf(stream: MediaStreamDto): String =
    if (stream.index >= 0) {
        "i=" + stream.index
    } else {
        "k=" + stream.codec.orEmpty() + "|" + stream.language.orEmpty() + "|" + stream.displayTitle.orEmpty()
    }

/**
 * 日志行：`字幕候选：来源=detail|playback n=? 首项=… 语言=… default=… forced=…`。
 *
 * 这两行是排"详情页有、播放器没有"的**证据**：两侧各打一次，n 不一样就是候选来源分叉了。
 */
internal fun subtitleCandidatesLog(source: String, set: SubtitleCandidateSet): String {
    val head = "字幕候选：来源=" + source + " n=" + set.streams.size
    val first = set.streams.firstOrNull() ?: return head
    return head +
        " 首项=" + (first.displayTitle?.takeIf { it.isNotBlank() } ?: "-") +
        " 语言=" + (first.language?.takeIf { it.isNotBlank() } ?: "-") +
        " default=" + (if (first.isDefault) 1 else 0) +
        " forced=" + (if (DefaultSubtitle.isForced(first.displayTitle)) 1 else 0)
}

/** 兜底那一行：只在真的用 item 侧流时非空。 */
internal fun subtitleItemFallbackLog(set: SubtitleCandidateSet): String? =
    if (set.usedItemFallback) "字幕候选：playback 为空，回退 item 侧 n=" + set.streams.size else null

/** 候选为空时的那一行（"判定无字幕 → 关闭"必须留证据，不能静默）。 */
internal fun subtitleNoCandidatesLog(source: String): String =
    "字幕候选：来源=" + source + " n=0（判定无字幕）"
