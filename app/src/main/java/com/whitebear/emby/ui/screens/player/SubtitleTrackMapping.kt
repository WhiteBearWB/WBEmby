package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto

/** mpv `track-list` 里的一条字幕轨，只保留映射用得上的字段。 */
internal data class MpvSubtitleTrack(
    val id: Int,
    val codec: String?,
    val lang: String?,
    val title: String?,
    val external: Boolean,
)

/**
 * 面板上被点的那一条 Emby 字幕轨，连同它在"内嵌 / 外挂"两支里的序号。
 *
 * 两支必须分开数：[MpvPlayer] 只把带 `deliveryUrl` 的流交给 `sub-add`，内嵌轨本来就躺在容器里由
 * mpv 自己读出来 —— 两条合成一个下标，就是"点第 2 条换到第 3 轨"的由来。
 */
internal data class SubtitlePick(
    val position: Int,
    val codec: String?,
    val lang: String?,
    val title: String?,
    val external: Boolean,
    val externalOrdinal: Int,
    val embeddedOrdinal: Int,
)

/** 映射结果：mpv 的 track id 与判定依据（依据进日志，排查时一眼看出是怎么对上的）。 */
internal data class SubtitleMapping(val mpvId: Int, val basis: String)

internal const val SUBTITLE_BASIS_EXTERNAL = "外挂顺序"
internal const val SUBTITLE_BASIS_CODEC = "codec"
internal const val SUBTITLE_BASIS_LANG = "lang"
internal const val SUBTITLE_BASIS_TITLE = "title"
internal const val SUBTITLE_BASIS_EMBEDDED = "内嵌序号"

/**
 * Emby 字幕列表第 [position] 条 → 映射需要的描述；越界返回 null。
 *
 * 外挂判定与 [PlayerViewModel.mpvSubtitleFiles] 保持同一个口径（`deliveryUrl` 非空），否则"交给
 * sub-add 的那几条"与"这里数出来的外挂序号"就会错位。
 */
internal fun subtitlePickOf(streams: List<MediaStreamDto>, position: Int): SubtitlePick? {
    if (position < 0) return null
    val stream = streams.getOrNull(position) ?: return null
    var externalOrdinal = 0
    var embeddedOrdinal = 0
    for (index in streams.indices) {
        val candidate = streams[index]
        val external = !candidate.deliveryUrl.isNullOrBlank()
        if (index == position) {
            return SubtitlePick(
                position = position,
                codec = stream.codec?.takeIf { it.isNotBlank() },
                lang = stream.language?.takeIf { it.isNotBlank() },
                title = stream.displayTitle?.takeIf { it.isNotBlank() },
                external = external,
                externalOrdinal = externalOrdinal,
                embeddedOrdinal = embeddedOrdinal,
            )
        }
        if (external) externalOrdinal++ else embeddedOrdinal++
    }
    return null
}

/**
 * Emby position → mpv 字幕轨 id。纯 Kotlin（不碰 mpv、不碰 Android），所以映射规则本身可单测。
 *
 * 优先级：
 *  1. 外挂轨：按 `sub-add` 的投递顺序对应到 `external=true` 的第 k 条（k = 该轨在外挂列表里的序号）；
 *  2. 内嵌轨：在 `external=false` 的轨里按 codec → lang → title 依次收窄，只剩一条就用它；
 *  3. 都不唯一：回退到内嵌轨里的第 n 条（n = 该轨在内嵌列表里的序号）；
 *  4. 连第 n 条都没有（mpv 侧字幕轨比面板少）：返回 null，由调用方决定不切换。
 */
internal fun mapSubtitleTrack(pick: SubtitlePick, tracks: List<MpvSubtitleTrack>): SubtitleMapping? {
    if (tracks.isEmpty()) return null
    if (pick.external) {
        val hit = tracks.filter { it.external }.getOrNull(pick.externalOrdinal) ?: return null
        return SubtitleMapping(hit.id, SUBTITLE_BASIS_EXTERNAL)
    }
    val embedded = tracks.filter { !it.external }
    var candidates = embedded
    var basis: String? = null
    narrow(candidates, pick.codec) { it.codec }?.let {
        candidates = it
        basis = SUBTITLE_BASIS_CODEC
    }
    if (candidates.size > 1) {
        narrow(candidates, pick.lang) { it.lang }?.let {
            candidates = it
            basis = SUBTITLE_BASIS_LANG
        }
    }
    if (candidates.size > 1) {
        narrow(candidates, pick.title) { it.title }?.let {
            candidates = it
            basis = SUBTITLE_BASIS_TITLE
        }
    }
    if (basis != null && candidates.size == 1) return SubtitleMapping(candidates[0].id, basis)
    val fallback = embedded.getOrNull(pick.embeddedOrdinal) ?: return null
    return SubtitleMapping(fallback.id, SUBTITLE_BASIS_EMBEDDED)
}

/**
 * mpv 侧"实际停在哪条字幕"反查回面板位置 —— [mapSubtitleTrack] 的逆运算，只是不另写一套规则：
 * 逐个面板位置走**同一个**正映射，谁的 mpv id 等于当前 sid 就是谁。
 *
 * 为什么不能直接拿 sid 当位置：mpv 的 track id 是它自己的编号（内嵌轨与 sub-add 进来的外挂轨混在一个
 * 序列里），与面板下标本来就不是一回事。用正映射反查，两边的口径永远只有一个。
 *
 * @param mpvId 当前 `sid`（null / "no" 由调用方翻成 null）。
 * @return 对得上的面板位置；mpv 停在"无字幕"、或没有任何位置能映射到 [mpvId] 时是 null。
 */
internal fun matchMpvSubtitlePosition(
    streams: List<MediaStreamDto>,
    tracks: List<MpvSubtitleTrack>,
    mpvId: Int?,
): Int? {
    if (mpvId == null || streams.isEmpty() || tracks.isEmpty()) return null
    for (position in streams.indices) {
        val pick = subtitlePickOf(streams, position) ?: continue
        if (mapSubtitleTrack(pick, tracks)?.mpvId == mpvId) return position
    }
    return null
}

/**
 * Media3 的一个文本轨道组，只留"反查面板位置"用得上的三位。
 *
 * 单独抽一个 DTO（而不是在判定里直接吃 `Tracks.Group`）的理由和 [SubtitlePick] 一样：反查规则要能在
 * 纯 JVM 单测里钉住，而 Media3 的轨道对象在单测里既造不出来也不必造。
 */
internal data class ExoTextGroup(
    /** `group.mediaTrackGroup.id`：外挂字幕在这一侧就是 Emby 的 stream index。 */
    val id: String?,
    val selected: Boolean,
    val supported: Boolean,
)

/**
 * ExoPlayer 侧"实际停在哪条字幕"反查回面板位置。
 *
 * 判据与 [PlayerViewModel.applyTrackOverride] 落地时用的是同一套，只是方向相反：外挂轨按 `id ==
 * stream.index` 认，内嵌轨退回"文本组里的第 n 个"。两边各写一套就会重现"点第 2 条换到第 3 轨"。
 *
 * @return 被选中的那条对应的面板位置；一个都没选中（渲染器什么也没选）时是 null。
 */
internal fun matchExoSubtitlePosition(
    streams: List<MediaStreamDto>,
    groups: List<ExoTextGroup>,
): Int? {
    if (streams.isEmpty() || groups.isEmpty()) return null
    val index = groups.indexOfFirst { it.selected && it.supported }
    if (index < 0) return null
    val group = groups[index]
    val byId = group.id?.let { id -> streams.indexOfFirst { it.index.toString() == id } } ?: -1
    if (byId >= 0) return byId
    // 内嵌轨没有可认的 id：退回"文本组里的第 n 个"，与 applyTrackOverride 落地时的次序同一套。
    return index.takeIf { it < streams.size }
}

/** 按一个特征收窄候选；期望值为空、或一条都对不上时返回 null，表示这一步不参与收窄。 */
private fun narrow(
    candidates: List<MpvSubtitleTrack>,
    wanted: String?,
    value: (MpvSubtitleTrack) -> String?,
): List<MpvSubtitleTrack>? {
    val target = wanted?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return candidates.filter { value(it)?.trim()?.lowercase() == target }.takeIf { it.isNotEmpty() }
}
