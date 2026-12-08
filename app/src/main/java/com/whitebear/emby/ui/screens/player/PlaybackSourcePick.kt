package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.PlaybackInfoResponse
import java.util.Locale

/**
 * 版本（片源）选择：**用户选过的版本必须真的被拿去开播，而且换集之后还得是同一版**。
 *
 * 改动之前没有选择可言 —— PlaybackResolver.resolve 只认 mediaSources.firstOrNull()，于是
 * 「播放选项」里换成了 4K 那一版，开播还是服务器返回的第一条（常常是 1080p）。
 *
 * 第二层是**跨集**：记忆键是一季一条（[TrackMemoryKey]），可每一集都是独立的 media source、
 * id 全不一样。只按 id 找的话，第二集必然"记忆里的 id 不在本次 sources 里"，于是回落到第一项 ——
 * 用户看到的就是"第一集选了 B 片源，第二集自动切回 A"。
 *
 * 命中链对齐 ChaiChai 的 `hs2.java:84-197`，**id 是首选键，画质/分辨率/序号只做降级兜底**：
 *
 *  ① 本次播放的显式选择 / 记忆里的 **id 精确命中**（同一集重播、这一集刚在详情页改过）
 *  ② 记忆里的 **画质 + 分辨率双匹配**，命中多条时再按**稳定序号**取（[stableSourceOrder] 里的位置）
 *  ③ 只有**分辨率**匹配
 *  ④ 只有**画质**匹配
 *  ⑤ 记忆里的**标签文本**匹配（ChaiChai 没有这一档，是我们额外保留的：源改了名、分辨率也没给时，
 *     文本是唯一还认得出来的东西）
 *  ⑥ 默认第一项（改动之前的行为）
 *
 * 这一层是纯函数：记忆 + 本次可用列表 + 可播判定 → 选中的那一条。判定之外的副作用
 * （写记忆、拼地址、打日志）都在调用方，所以"记忆为空 / id 不存在 / 缺画质分辨率 / 改名 / 序号越界 /
 * 不可播 / 列表为空"这几种情况可以在 JVM 上逐个钉住。
 *
 * 兜底一律回到列表第一项：宁可播第一条，也不能因为记忆过期就不播。
 */

/** 画质归一化标签：与 ChaiChai 的 quality 一位同一个口径（DOVI > HDR > SDR）。 */
internal const val SOURCE_QUALITY_DOVI = "DOVI"
internal const val SOURCE_QUALITY_HDR = "HDR"
internal const val SOURCE_QUALITY_SDR = "SDR"

/** 这次的选择命中的是哪一档；日志里原样打 命中=id|quality+resolution|resolution|quality|label|否。 */
internal const val SOURCE_HIT_ID = "id"
internal const val SOURCE_HIT_QUALITY_RESOLUTION = "quality+resolution"
internal const val SOURCE_HIT_RESOLUTION = "resolution"
internal const val SOURCE_HIT_QUALITY = "quality"
internal const val SOURCE_HIT_LABEL = "label"
internal const val SOURCE_HIT_NONE = "否"

/** 这次的选择是从哪来的；日志里原样打 原因=…。 */
internal const val SOURCE_REASON_ID = "同集 id 命中"
internal const val SOURCE_REASON_QUALITY_RESOLUTION = "画质+分辨率命中"
internal const val SOURCE_REASON_RESOLUTION = "分辨率命中"
internal const val SOURCE_REASON_QUALITY = "画质命中"
internal const val SOURCE_REASON_LABEL = "跨集标签命中"
internal const val SOURCE_REASON_DEFAULT = "默认"
internal const val SOURCE_REASON_FALLBACK = "回落"

/** 回落的具体成因（跟在 原因=回落 后面，便于 grep 出"为什么没用我选的那一版"）。 */
internal const val SOURCE_DETAIL_NO_SOURCES = "（本次没有任何片源）"
internal const val SOURCE_DETAIL_NOT_IN_LIST = "（记忆里的 sourceId 不在本次 sources 里）"
internal const val SOURCE_DETAIL_NOT_PLAYABLE = "（记忆里的 source 不可播）"

/** 标签比较时的最短共同前缀：低于它（"4k" / "hd"）太容易撞车，不值得当成改名。 */
private const val LABEL_PREFIX_MIN = 3

/**
 * 一次版本选择的结果。
 *
 * @param index 在原列表里的下标；调用方用它把选中的那条挪到第一位（解析器只读第一项）。
 * @param source 选中的片源；列表为空时是 null。
 * @param remembered 记忆里的那一条（id/画质/分辨率/序号/标签都在里面）。
 * @param hitKind [SOURCE_HIT_ID] / [SOURCE_HIT_QUALITY_RESOLUTION] / [SOURCE_HIT_RESOLUTION] /
 *   [SOURCE_HIT_QUALITY] / [SOURCE_HIT_LABEL] / [SOURCE_HIT_NONE]。
 * @param reason [SOURCE_REASON_ID] / [SOURCE_REASON_QUALITY_RESOLUTION] / [SOURCE_REASON_RESOLUTION] /
 *   [SOURCE_REASON_QUALITY] / [SOURCE_REASON_LABEL] / [SOURCE_REASON_DEFAULT] / [SOURCE_REASON_FALLBACK]。
 * @param detail 补充成因（回落的理由），不是回落时通常为空串。
 */
internal data class SourcePick(
    val index: Int,
    val source: MediaSourceDto?,
    val remembered: SourceMemory = SourceMemory(),
    val hitKind: String = SOURCE_HIT_NONE,
    val reason: String,
    val detail: String = "",
) {
    /** 记忆真的用上了（id / 画质+分辨率 / 分辨率 / 画质 / 标签任一条命中）。 */
    val hit: Boolean get() = hitKind != SOURCE_HIT_NONE

    /** 记忆里的 sourceId（日志与旧调用点用）；没有就是 null。 */
    val rememberedId: String? get() = remembered.id.takeIf { it.isNotBlank() }

    /** 面板文案里的"第 k 个"（1 基）；没有片源时是 0。 */
    val position: Int get() = if (source == null) 0 else index + 1
}

/**
 * 一条片源到底能不能播。
 *
 * 判据必须宽松到"服务器给了地址就当作能播"：真机上的多版本里往往只有一版标了 SupportsDirectPlay，
 * 其余靠 DirectStreamUrl / TranscodingUrl 出流。反过来，三个能力位与两个地址都空的那一条，服务器
 * 根本拼不出地址（resolve 会抛"没有返回可播放地址"）。
 */
internal fun mediaSourcePlayable(source: MediaSourceDto): Boolean =
    source.supportsDirectPlay ||
        source.supportsDirectStream ||
        source.supportsTranscoding ||
        !source.directStreamUrl.isNullOrBlank() ||
        !source.transcodingUrl.isNullOrBlank()

// ------------------------------------------------------------------ 画质 / 分辨率 / 稳定序号

/**
 * 画质归一化标签：DOVI / HDR / SDR；什么都没得推断时是空串。
 *
 * 我们的 [MediaSourceDto] 没有 VideoRange / VideoRangeType 两位（不在本单元白名单里），所以只能从
 * 服务器给的**名字**与视频轨的 DisplayTitle / Codec 里认。认法按 token 走（`4K DV HDR` /
 * `Dolby Vision` / `HDR10+` / `HLG` 都在内），避免 `DVDrip` 这种串里含 `dv` 的误判。
 * 将来 DTO 补上 VideoRange，只需要改这一个函数。
 */
internal fun sourceQualityOf(source: MediaSourceDto?): String {
    if (source == null) return ""
    val video = source.videoStreams()
    val name = source.name?.trim().orEmpty()
    // 没有名字也没有视频轨 = 什么都不知道（不猜 SDR，否则它会被 ④ 当成"画质命中"）。
    if (name.isEmpty() && video.isEmpty()) return ""
    val text = buildString {
        append(name)
        append(' ')
        video.forEach { stream ->
            append(stream.displayTitle.orEmpty())
            append(' ')
            append(stream.codec.orEmpty())
            append(' ')
        }
    }.lowercase(Locale.US)
    val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    val dolbyVision = tokens.any { token ->
        token == "dovi" || token == "dv" || token.startsWith("dolbyvision") ||
            (token == "dolby" && tokens.contains("vision"))
    }
    if (dolbyVision) return SOURCE_QUALITY_DOVI
    val hdr = tokens.any { token -> token == "hdr" || token.startsWith("hdr") || token == "hlg" }
    return if (hdr) SOURCE_QUALITY_HDR else SOURCE_QUALITY_SDR
}

/** 画质的高低序（②④ 与 [stableSourceOrder] 用）：DOVI 3 > HDR 2 > SDR 1 > 未知 0。 */
internal fun sourceQualityRank(quality: String): Int = when (quality.trim().uppercase(Locale.US)) {
    SOURCE_QUALITY_DOVI -> 3
    SOURCE_QUALITY_HDR -> 2
    SOURCE_QUALITY_SDR -> 1
    else -> 0
}

/**
 * 分辨率排序值：按高度归一到"2160 / 1440 / 1080 / 720 / 576 / 480"，其余按原高；0 = 未知。
 *
 * 归一而不是直接用高度：同一版在服务器上可能写成 2160 / 2161 / 2072，比较原值等于永远不命中。
 */
internal fun resolutionSortValue(height: Int?): Int = when {
    height == null || height <= 0 -> 0
    height >= 4000 -> 4320
    height >= 2000 -> 2160
    height >= 1400 -> 1440
    height >= 1000 -> 1080
    height >= 700 -> 720
    height >= 560 -> 576
    height >= 460 -> 480
    else -> height
}

/** 一条片源的分辨率排序值（取视频轨里最高的那条）。 */
internal fun resolutionSortValue(source: MediaSourceDto?): Int =
    resolutionSortValue(source?.videoStreams()?.mapNotNull { it.height }?.maxOrNull())

/**
 * 候选的**优先级序**：分辨率高 → 画质高 → 原始序号小。
 *
 * 为什么要一个显式顺序：② 里"画质+分辨率都相同"的两版只能靠位置区分，而这个位置必须在**各集之间**
 * 含义一致（服务器给各集的排序常常不一样）。所以用它算 [SourceMemory.stableIndex]，
 * 而不是直接拿服务器返回的下标。
 */
internal fun stableSourceOrder(sources: List<MediaSourceDto>): List<Int> =
    sources.indices.sortedWith(
        compareByDescending<Int> { resolutionSortValue(sources[it]) }
            .thenByDescending { sourceQualityRank(sourceQualityOf(sources[it])) }
            .thenBy { it },
    )

/** 原列表下标 -> 优先级序里的位置；越界返回 -1。 */
internal fun stableIndexOf(sources: List<MediaSourceDto>, sourceIndex: Int): Int {
    if (sourceIndex < 0 || sourceIndex > sources.lastIndex) return -1
    return stableSourceOrder(sources).indexOf(sourceIndex)
}

/**
 * 把"列表里第 index 项"整体描述成一条版本记忆（用户显式"记住本季此版本"时写的就是它）。
 *
 * @return 越界返回 null（调用方据此不写记忆）。
 */
internal fun sourceMemoryOf(sources: List<MediaSourceDto>, index: Int): SourceMemory? {
    val source = sources.getOrNull(index) ?: return null
    return SourceMemory(
        id = source.id?.trim().orEmpty(),
        ordinal = index,
        label = sourceLabelOf(source),
        quality = sourceQualityOf(source),
        resolution = resolutionSortValue(source),
        stableIndex = stableIndexOf(sources, index),
    )
}

// ------------------------------------------------------------------ 选源

/**
 * 选片源（只要 id 的老入口）：转发给 [pickMediaSource] 的完整版本，方便旧调用点与旧断言。
 *
 * @param rememberedId 记忆里的 sourceId，null 或空白 = 没记过。
 */
internal fun pickMediaSource(
    rememberedId: String?,
    sources: List<MediaSourceDto>,
    playable: (MediaSourceDto) -> Boolean = ::mediaSourcePlayable,
): SourcePick = pickMediaSource(SourceMemory(id = rememberedId.orEmpty()), sources, playable)

/**
 * 选片源：**id → 画质+分辨率 → 分辨率 → 画质 → 标签 → 第一项**（判据见文件头）。
 *
 * @param remembered 记忆里的那一条；[SourceMemory.isEmpty] 时按"没记过"处理。
 * @param sources 本次 PlaybackInfo 返回的列表（下标一律是**这个列表**里的下标）。
 * @param playable 可播判定，单测注入假实现用。
 */
internal fun pickMediaSource(
    remembered: SourceMemory,
    sources: List<MediaSourceDto>,
    playable: (MediaSourceDto) -> Boolean = ::mediaSourcePlayable,
): SourcePick {
    if (sources.isEmpty()) {
        return SourcePick(
            index = 0,
            source = null,
            remembered = remembered,
            hitKind = SOURCE_HIT_NONE,
            reason = SOURCE_REASON_FALLBACK,
            detail = SOURCE_DETAIL_NO_SOURCES,
        )
    }
    if (remembered.isEmpty) {
        return SourcePick(0, sources.first(), remembered, SOURCE_HIT_NONE, SOURCE_REASON_DEFAULT)
    }
    val order = stableSourceOrder(sources)
    val id = remembered.id.trim()
    // ① 记忆里的 id 命中：同一集重播（或详情页这一次带的显式选择）。
    if (id.isNotEmpty()) {
        val at = sources.indexOfFirst { it.id == id }
        if (at >= 0) {
            if (playable(sources[at])) {
                return SourcePick(at, sources[at], remembered, SOURCE_HIT_ID, SOURCE_REASON_ID)
            }
            return SourcePick(
                0, sources.first(), remembered, SOURCE_HIT_NONE,
                SOURCE_REASON_FALLBACK, SOURCE_DETAIL_NOT_PLAYABLE,
            )
        }
    }
    val wantQuality = remembered.quality.trim()
    val wantResolution = remembered.resolution
    val haveQuality = wantQuality.isNotBlank()
    val haveResolution = wantResolution > 0

    /**
     * ②③④ 共用的取法：按**优先级序**筛出可播且匹配的候选，再按记忆里的稳定序号取那一条；
     * 序号没记过（或那条不在候选里）就取优先级序里的第一条 —— 判定必须确定。
     */
    fun firstMatch(match: (MediaSourceDto) -> Boolean): Int {
        val pool = order.filter { index -> playable(sources[index]) && match(sources[index]) }
        if (pool.isEmpty()) return -1
        val hint = remembered.indexHint
        if (hint >= 0) {
            val atHint = order.getOrNull(hint)
            if (atHint != null && pool.contains(atHint)) return atHint
        }
        return pool.first()
    }

    // ② 画质 + 分辨率双匹配，再按稳定序号取。
    val both = firstMatch { source ->
        haveQuality && haveResolution &&
            sourceQualityOf(source) == wantQuality && resolutionSortValue(source) == wantResolution
    }
    if (both >= 0) {
        return SourcePick(both, sources[both], remembered, SOURCE_HIT_QUALITY_RESOLUTION, SOURCE_REASON_QUALITY_RESOLUTION)
    }
    // ③ 只有分辨率匹配（画质记不上/服务器没给画质时这一档才生效）。
    val byResolution = firstMatch { source -> haveResolution && resolutionSortValue(source) == wantResolution }
    if (byResolution >= 0) {
        return SourcePick(byResolution, sources[byResolution], remembered, SOURCE_HIT_RESOLUTION, SOURCE_REASON_RESOLUTION)
    }
    // ④ 只有画质匹配。
    val byQuality = firstMatch { source -> haveQuality && sourceQualityOf(source) == wantQuality }
    if (byQuality >= 0) {
        return SourcePick(byQuality, sources[byQuality], remembered, SOURCE_HIT_QUALITY, SOURCE_REASON_QUALITY)
    }
    // ⑤ 标签文本：我们额外保留的一档（源改名、分辨率也没给时仍能认回同一版）。
    val labelAt = labelMatchIndex(remembered.label, sources)
    if (labelAt >= 0 && playable(sources[labelAt])) {
        return SourcePick(labelAt, sources[labelAt], remembered, SOURCE_HIT_LABEL, SOURCE_REASON_LABEL)
    }
    // ⑥ 一档都没命中：回到第一项，并把"哪一步没命中"写进 detail。
    val notes = ArrayList<String>(4)
    if (id.isNotEmpty()) notes += "id 未命中"
    if (haveQuality) notes += "画质未命中"
    if (haveResolution) notes += "分辨率未命中"
    if (remembered.label.isNotBlank()) notes += "label 未命中"
    return SourcePick(
        index = 0,
        source = sources.first(),
        remembered = remembered,
        hitKind = SOURCE_HIT_NONE,
        reason = SOURCE_REASON_FALLBACK,
        // 只有 id 一位的旧记忆保持改动前那句话（便于对旧日志）。
        detail = if (id.isNotEmpty() && !haveQuality && !haveResolution && remembered.label.isBlank()) {
            SOURCE_DETAIL_NOT_IN_LIST
        } else {
            "（" + notes.joinToString(" / ").ifEmpty { "记忆里没有可比的位" } + "）"
        },
    )
}

/**
 * 记忆 + 本次显式选择 → 真正拿来选源的那一条。
 *
 * 显式选择（详情页这一次点的那一版 / 同一集的临时覆盖）只带 id，所以它盖过记忆里的 **id**，
 * 但记忆里的画质/分辨率/稳定序号/标签要留着：服务器换了 id 之后，这些降级位仍然能把用户送回同一版。
 */
internal fun sourcePreferenceOf(explicitId: String?, memory: SourceMemory?): SourceMemory {
    val explicit = explicitId?.trim().orEmpty()
    if (explicit.isEmpty()) return memory ?: SourceMemory()
    return memory?.copy(id = explicit) ?: SourceMemory(id = explicit)
}

// ------------------------------------------------------------------ 标签与日志

/**
 * 片源的可读标签：服务器给的名字优先，其次"分辨率 编码"，都没有才留空串。
 *
 * 空串（而不是"未命名"）很重要：标签是**跨集比较的键**，一个占位串会让两部不相干的版本被判成同一版。
 */
internal fun sourceLabelOf(source: MediaSourceDto?): String {
    if (source == null) return ""
    source.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val video = source.videoStreams()
    val height = video.mapNotNull { it.height }.maxOrNull()
    val resolution = when {
        height == null -> ""
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> height.toString() + "p"
    }
    val codec = video.mapNotNull { it.codec }.firstOrNull { it.isNotBlank() }
        ?.uppercase(Locale.US).orEmpty()
    return listOf(resolution, codec).filter { it.isNotBlank() }.joinToString(" ")
}

/**
 * 标签归一化：小写、去空白、去括号内容（`()`/`（）`/`[]`/`【】`）。
 *
 * 服务器在每一集上写的版本名可能只差一个后缀（`1080p` vs `1080P HEVC`）或多一个括号说明
 * （`4K HDR 10 HEVC (Dolby Vision)`），直接比原串等于永远不命中。
 */
internal fun normalizeSourceLabel(raw: String): String {
    if (raw.isBlank()) return ""
    val builder = StringBuilder(raw.length)
    var depth = 0
    raw.forEach { ch ->
        when {
            ch == '(' || ch == '（' || ch == '[' || ch == '【' -> depth++
            ch == ')' || ch == '）' || ch == ']' || ch == '】' -> if (depth > 0) depth--
            depth > 0 -> Unit
            ch.isWhitespace() -> Unit
            else -> builder.append(ch.lowercaseChar())
        }
    }
    return builder.toString()
}

/**
 * 记忆里的标签在本次列表里落在第几项（-1 = 没命中）。
 *
 * 两级：先比归一化后的**全等**（最常见），再允许"一侧是另一侧的前缀"（服务器给同一版换了名字，
 * 例如 `1080p` → `1080P HEVC`）。前缀一级只在唯一/最接近的候选上生效，多个候选取长度差最小的，
 * 差值相同取列表里靠前的那个 —— 判定必须确定，否则同样的数据两次选源可能不同。
 */
internal fun labelMatchIndex(rememberedLabel: String, sources: List<MediaSourceDto>): Int {
    val want = normalizeSourceLabel(rememberedLabel)
    if (want.isEmpty()) return -1
    val normalized = sources.map { normalizeSourceLabel(sourceLabelOf(it)) }
    normalized.indexOfFirst { it == want }.let { if (it >= 0) return it }
    if (want.length < LABEL_PREFIX_MIN) return -1
    var best = -1
    var bestDelta = Int.MAX_VALUE
    normalized.forEachIndexed { index, text ->
        if (text.length < LABEL_PREFIX_MIN) return@forEachIndexed
        if (!text.startsWith(want) && !want.startsWith(text)) return@forEachIndexed
        val delta = kotlin.math.abs(text.length - want.length)
        if (delta < bestDelta) {
            bestDelta = delta
            best = index
        }
    }
    return best
}

/**
 * 把选中的片源挪到第一位。
 *
 * 为什么是"换序"而不是改解析器：PlaybackResolver 只读第一项，而选中的这条
 * 必须同时进入**流地址构造**（DirectStream / Transcoding 都挂在这一条上）、音频字幕列表、码率与
 * 4K 判据。只改其中一处，就会出现"地址是 A、字幕列表是 B"的错配。列表长度与其余顺序都不变，
 * `sources=N` 的日志照旧成立。
 */
internal fun PlaybackInfoResponse.withPickedSourceFirst(pick: SourcePick): PlaybackInfoResponse {
    val at = pick.index
    if (at <= 0 || at >= mediaSources.size) return this
    val ordered = ArrayList<MediaSourceDto>(mediaSources.size)
    ordered += mediaSources[at]
    mediaSources.forEachIndexed { index, source -> if (index != at) ordered += source }
    return copy(mediaSources = ordered)
}

/**
 * 这一场**实际在播的那一条片源**：按 [mediaSourceId] 命中，命中不了才退回列表第一项。
 *
 * 为什么不直接 first()：换序只发生在选完之后（[withPickedSourceFirst]），而"二次请求带版本号"
 * 那次响应里的顺序、乃至条数都由服务器决定；只要有一次没换序，first() 给的就是服务器排的默认版，
 * 体积/编码/字幕列表会整体落到另一条片源上。媒体源 id 是唯一可靠的锚点，读不到它才认第一项。
 *
 * @param mediaSourceId [ResolvedPlayback.mediaSourceId]（解析时的口径，可能被服务器规范成 itemId）。
 */
internal fun playingSource(sources: List<MediaSourceDto>, mediaSourceId: String?): MediaSourceDto? {
    if (sources.isEmpty()) return null
    val id = mediaSourceId?.trim().orEmpty()
    if (id.isEmpty()) return sources.first()
    return sources.firstOrNull { it.id == id } ?: sources.first()
}

/** 片源的显示名：服务器给的名字优先，其次分辨率，都没有才写"未命名"。 */
internal fun sourceDisplayName(source: MediaSourceDto?): String {
    if (source == null) return "无"
    source.name?.takeIf { it.isNotBlank() }?.let { return it }
    val height = source.videoStreams().mapNotNull { it.height }.maxOrNull()
    return when {
        height == null -> "未命名"
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> height.toString() + "p"
    }
}

/** 一条片源里的视频轨（判定画质/分辨率都只认它们）。 */
private fun MediaSourceDto.videoStreams() =
    mediaStreams.filter { it.type?.equals("Video", ignoreCase = true) == true }

/**
 * `版本选择：itemId=ep2 记忆=1080p(id=s2-b) 命中=quality+resolution 采用=s2-b2 原因=画质+分辨率命中`
 * —— 需求点名的那一行（兜底时 原因=回落 后面还会跟着"哪一步没命中"）。
 */
internal fun sourcePickLog(itemId: String, pick: SourcePick): String =
    "版本选择：itemId=" + itemId +
        " 记忆=" + pick.remembered.describe +
        " 命中=" + pick.hitKind +
        " 采用=" + (pick.source?.id?.takeIf { it.isNotBlank() } ?: "无") +
        " 原因=" + pick.reason + pick.detail

/**
 * `播放信息就绪：itemId=… mediaSourceId=… sources=N 版本=第k个(<名字/分辨率>)`。
 *
 * 这一行在**选完之后**打：响应刚回来时还不知道用哪一条（记忆要等 item / 详情页选择到齐），
 * 那时打出来的 mediaSourceId 只能是"服务器排第一的那条"—— 正是这次要修的那个错。
 */
internal fun sourceReadyLog(itemId: String, pick: SourcePick, sources: List<MediaSourceDto>): String {
    val version = if (pick.source == null) {
        "无"
    } else {
        "第" + pick.position + "个(" + sourceDisplayName(pick.source) + ")"
    }
    return "播放信息就绪：itemId=" + itemId +
        " mediaSourceId=" + pick.source?.id.orEmpty() +
        " sources=" + sources.size +
        " 版本=" + version
}
