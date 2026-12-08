package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.core.model.PlaybackInfoResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本（片源）选择：这是"用户选了某一版却没生效"那条 bug 的唯一判定点。
 *
 * 上半部分是**同一集**的几种输入（id 命中 / 记忆为空 / id 不存在 / 不可播 / 列表为空）；
 * 中间是**四级命中链**（id → 画质+分辨率+稳定序号 → 分辨率 → 画质 → 标签 → 第一项）；
 * 下半部分是**跨集**与**旧记忆退化**：每一集的 media source id 都不同，只有后四位能跨过去 ——
 * 也就是用户实测的"第一集选 B 片源，第二集被切回 A"。
 */
class PlaybackSourcePickTest {

    private fun source(
        id: String,
        name: String? = null,
        direct: Boolean = true,
        height: Int? = null,
    ) = MediaSourceDto(
        id = id,
        name = name,
        supportsDirectPlay = direct,
        directStreamUrl = if (direct) "/videos/1/stream?MediaSourceId=" + id else null,
        mediaStreams = if (height == null) emptyList() else listOf(
            MediaStreamDto(index = 0, type = "Video", height = height),
        ),
    )

    private val sources = listOf(
        source("s1", "1080p", height = 1080),
        source("s2", "4K HDR 10 HEVC", height = 2160),
        source("s3", "720p", height = 720),
    )

    /** 第一季的三版：4K HDR / 1080p HDR ×2（后两版同画质同分辨率，只能靠稳定序号区分）。 */
    private val season1 = listOf(
        source("ep1-a", "4K HDR", height = 2160),
        source("ep1-b", "1080p HDR", height = 1080),
        source("ep1-c", "1080p HDR", height = 1080),
    )

    /** 第二集/第二季的同一批版本，但服务器给的顺序不一样（第 0 项和第 2 项都是 1080p HDR）。 */
    private val season2 = listOf(
        source("ep2-x", "1080p HDR", height = 1080),
        source("ep2-y", "4K HDR", height = 2160),
        source("ep2-z", "1080p HDR", height = 1080),
    )

    // ------------------------------------------------------------------ 同一集

    @Test
    fun `a remembered source that is still listed and playable is the one used`() {
        val pick = pickMediaSource("s2", sources)
        assertEquals(1, pick.index)
        assertEquals("s2", pick.source?.id)
        assertTrue(pick.hit)
        assertEquals(SOURCE_HIT_ID, pick.hitKind)
        assertEquals(SOURCE_REASON_ID, pick.reason)
        assertEquals("", pick.detail)
    }

    @Test
    fun `no memory falls back to the first source`() {
        val pick = pickMediaSource(null, sources)
        assertEquals(0, pick.index)
        assertEquals("s1", pick.source?.id)
        assertFalse(pick.hit)
        assertEquals(SOURCE_REASON_DEFAULT, pick.reason)
        // 空白串与 null 同一个意思（旧记忆里可能写着空 id）。
        assertEquals(SOURCE_REASON_DEFAULT, pickMediaSource("   ", sources).reason)
    }

    @Test
    fun `a remembered id that is gone falls back to the first source and says why`() {
        val pick = pickMediaSource("gone", sources)
        assertEquals(0, pick.index)
        assertEquals("s1", pick.source?.id)
        assertEquals(SOURCE_REASON_FALLBACK, pick.reason)
        assertEquals(SOURCE_DETAIL_NOT_IN_LIST, pick.detail)
        assertFalse(pick.hit)
    }

    @Test
    fun `a remembered source that cannot be played falls back to the first source`() {
        // 这一条还在列表里，但没有任何出流能力（地址与能力位全空）：交给解析器只会抛"没有可播放地址"。
        val broken = MediaSourceDto(id = "s2", name = "4K HDR 10 HEVC")
        assertFalse(mediaSourcePlayable(broken))
        val pick = pickMediaSource("s2", listOf(sources[0], broken, sources[2]))
        assertEquals(0, pick.index)
        assertEquals("s1", pick.source?.id)
        assertEquals(SOURCE_REASON_FALLBACK, pick.reason)
        assertEquals(SOURCE_DETAIL_NOT_PLAYABLE, pick.detail)
        // 判定可注入：同一条数据在"可播"的实现下就应该被选中（判据本身才是变量）。
        val optimistic = pickMediaSource("s2", listOf(sources[0], broken, sources[2])) { true }
        assertEquals(1, optimistic.index)
        assertTrue(optimistic.hit)
    }

    @Test
    fun `an empty source list still answers without throwing`() {
        val pick = pickMediaSource("s2", emptyList())
        assertEquals(0, pick.index)
        assertNull(pick.source)
        assertEquals(0, pick.position)
        assertEquals(SOURCE_REASON_FALLBACK, pick.reason)
        assertEquals(SOURCE_DETAIL_NO_SOURCES, pick.detail)
    }

    // ------------------------------------------------------------------ 画质 / 分辨率 / 稳定序号

    @Test
    fun `the quality label is inferred from the name and the video stream`() {
        assertEquals(SOURCE_QUALITY_HDR, sourceQualityOf(source("a", "4K HDR 10 HEVC", height = 2160)))
        assertEquals(SOURCE_QUALITY_SDR, sourceQualityOf(source("b", "1080p", height = 1080)))
        // Dolby Vision 的几种写法（DV / Dolby Vision / DOVI）都归一成同一档。
        assertEquals(SOURCE_QUALITY_DOVI, sourceQualityOf(source("c", "4K DV HDR", height = 2160)))
        assertEquals(SOURCE_QUALITY_DOVI, sourceQualityOf(source("d", "Dolby Vision 2160p", height = 2160)))
        assertEquals(SOURCE_QUALITY_DOVI, sourceQualityOf(source("e", "DOVI 1080p", height = 1080)))
        // 名字里含 "dvd" 不会被误判成 DV。
        assertEquals(SOURCE_QUALITY_SDR, sourceQualityOf(source("f", "DVDrip 480p", height = 480)))
        // 没有名字但有视频轨：只能判到 SDR；连视频轨都没有 = 什么都不知道（空串，不参与匹配）。
        assertEquals(SOURCE_QUALITY_SDR, sourceQualityOf(source("g", height = 1080)))
        assertEquals("", sourceQualityOf(MediaSourceDto(id = "h")))
        assertEquals("", sourceQualityOf(null))
        // 高低序：DOVI > HDR > SDR > 未知。
        assertTrue(sourceQualityRank(SOURCE_QUALITY_DOVI) > sourceQualityRank(SOURCE_QUALITY_HDR))
        assertTrue(sourceQualityRank(SOURCE_QUALITY_HDR) > sourceQualityRank(SOURCE_QUALITY_SDR))
        assertEquals(0, sourceQualityRank(""))
    }

    @Test
    fun `the resolution sort value is normalized by height`() {
        assertEquals(2160, resolutionSortValue(2160))
        // 变形 / 裁切过的 4K（2072）与 2160 是同一档，否则同一版换个数字就永远命中不了。
        assertEquals(2160, resolutionSortValue(2072))
        assertEquals(1440, resolutionSortValue(1440))
        assertEquals(1080, resolutionSortValue(1080))
        assertEquals(1080, resolutionSortValue(1081))
        assertEquals(720, resolutionSortValue(720))
        assertEquals(576, resolutionSortValue(576))
        assertEquals(480, resolutionSortValue(480))
        assertEquals(4320, resolutionSortValue(4000))
        assertEquals(0, resolutionSortValue(null as Int?))
        assertEquals(0, resolutionSortValue(0))
        // 片源级的入口取视频轨里最高那条。
        assertEquals(2160, resolutionSortValue(source("i", "4K", height = 2160)))
        assertEquals(0, resolutionSortValue(source("j")))
    }

    @Test
    fun `the stable order ranks resolution first then quality then the server order`() {
        // season2 的服务器顺序是 [1080p HDR, 4K HDR, 1080p HDR]：优先级序要先按分辨率降序。
        assertEquals(listOf(1, 0, 2), stableSourceOrder(season2))
        assertEquals(2, stableIndexOf(season2, 2))
        assertEquals(0, stableIndexOf(season2, 1))
        // 同分辨率时画质高的在前：DOVI 排在 SDR 之前。
        val mixed = listOf(source("k1", "1080p", height = 1080), source("k2", "1080p DV", height = 1080))
        assertEquals(listOf(1, 0), stableSourceOrder(mixed))
        // 越界一律 -1（调用方据此不写记忆/不猜）。
        assertEquals(-1, stableIndexOf(season2, 9))
        assertEquals(-1, stableIndexOf(season2, -1))
    }

    @Test
    fun `a source memory records id, quality, resolution, stable index and label together`() {
        val memory = requireNotNull(sourceMemoryOf(season1, 2))
        assertEquals("ep1-c", memory.id)
        assertEquals(2, memory.ordinal)
        assertEquals("1080p HDR", memory.label)
        assertEquals(SOURCE_QUALITY_HDR, memory.quality)
        assertEquals(1080, memory.resolution)
        // 稳定序号是**优先级序**里的位置，不是服务器下标。
        assertEquals(stableIndexOf(season1, 2), memory.stableIndex)
        assertNull(sourceMemoryOf(season1, 9))
    }

    // ------------------------------------------------------------------ 四级命中链

    @Test
    fun `tier 2 matches quality and resolution then picks by the stable index`() {
        // 第一季那两版 1080p HDR 只能靠稳定序号区分：记忆里是第 2 位（ep1-c）。
        val memory = requireNotNull(sourceMemoryOf(season1, 2))
        val pick = pickMediaSource(memory, season2)
        assertEquals(-1, season2.indexOfFirst { it.id == memory.id })
        assertEquals(2, pick.index)
        assertEquals("ep2-z", pick.source?.id)
        assertEquals(SOURCE_HIT_QUALITY_RESOLUTION, pick.hitKind)
        assertEquals(SOURCE_REASON_QUALITY_RESOLUTION, pick.reason)
        assertTrue(pick.hit)
        // 优先级序的第一位是那条 4K（分辨率不对，不在候选里）；候选（1080p HDR）里第一条是 "ep2-x"，
        // 所以这次命中确实是"稳定序号"选出来的，而不是"取候选第一项"。
        assertEquals(1, stableSourceOrder(season2).first())
        assertEquals("ep2-y", season2[stableSourceOrder(season2).first()].id)
        assertEquals(
            "ep2-x",
            pickMediaSource(SourceMemory(quality = SOURCE_QUALITY_HDR, resolution = 1080), season2).source?.id,
        )
        assertEquals(
            "版本选择：itemId=ep2 记忆=1080p HDR(id=ep1-c) 命中=quality+resolution 采用=ep2-z 原因=画质+分辨率命中",
            sourcePickLog("ep2", pick),
        )
    }

    @Test
    fun `tier 2 without a usable stable index takes the first candidate in priority order`() {
        val memory = SourceMemory(id = "gone", quality = SOURCE_QUALITY_HDR, resolution = 1080)
        val pick = pickMediaSource(memory, season2)
        // 候选 = 两条 1080p HDR；没有稳定序号提示 → 取优先级序里的第一条（服务器第 0 项）。
        assertEquals(0, pick.index)
        assertEquals(SOURCE_HIT_QUALITY_RESOLUTION, pick.hitKind)
        // 越界的稳定序号同样不算提示，绝不越界取到别的版本。
        val outOfRange = memory.copy(stableIndex = 9)
        assertEquals(0, pickMediaSource(outOfRange, season2).index)
    }

    @Test
    fun `tier 3 falls back to the resolution alone`() {
        // 只记得"要 4K"（画质没记过，或者服务器这一集没给画质）：分辨率仍然能认出版本。
        val memory = SourceMemory(id = "ep1-a", resolution = 2160)
        val pick = pickMediaSource(memory, season2)
        assertEquals(1, pick.index)
        assertEquals("ep2-y", pick.source?.id)
        assertEquals(SOURCE_HIT_RESOLUTION, pick.hitKind)
        assertEquals(SOURCE_REASON_RESOLUTION, pick.reason)
    }

    @Test
    fun `tier 4 falls back to the quality alone`() {
        val hdrSources = listOf(
            source("q1", "1080p", height = 1080),
            source("q2", "1080p DV", height = 1080),
            source("q3", "4K HDR", height = 2160),
        )
        // 只记得"要 Dolby Vision"：分辨率没记过也能命中那一版。
        val memory = SourceMemory(id = "gone", quality = SOURCE_QUALITY_DOVI)
        val pick = pickMediaSource(memory, hdrSources)
        assertEquals(1, pick.index)
        assertEquals("q2", pick.source?.id)
        assertEquals(SOURCE_HIT_QUALITY, pick.hitKind)
        assertEquals(SOURCE_REASON_QUALITY, pick.reason)
    }

    @Test
    fun `tier 5 keeps the label as the last text fallback`() {
        // 这一档 ChaiChai 没有，是我们额外保留的：源改了名、画质/分辨率也没记过时，文本还认得出。
        val memory = SourceMemory(id = "ep1-s2", ordinal = 1, label = "1080p")
        val pick = pickMediaSource(memory, listOf(source("ep2-s1", "4K HDR 10 HEVC", height = 2160), source("ep2-s2", "1080p", height = 1080)))
        assertEquals(1, pick.index)
        assertEquals("ep2-s2", pick.source?.id)
        assertEquals(SOURCE_HIT_LABEL, pick.hitKind)
        assertEquals(SOURCE_REASON_LABEL, pick.reason)
        // 改名（大小写 + 后缀 + 括号）也命得中。
        val renamed = listOf(source("ep2-s1", "4K HDR 10 HEVC", height = 2160), source("ep2-s2", "1080P HEVC", height = 1080))
        assertEquals(1, pickMediaSource(memory, renamed).index)
        val bracketed = listOf(source("ep2-s1", "4K HDR 10 HEVC (Dolby Vision)", height = 2160))
        val memory4k = SourceMemory(id = "ep1-s1", ordinal = 0, label = "4K HDR 10 HEVC")
        assertEquals(0, pickMediaSource(memory4k, bracketed).index)
        // 归一化本身：小写、去空白、去括号。
        assertEquals("4khdr10hevc", normalizeSourceLabel("4K  HDR 10 HEVC （Dolby Vision）"))
        assertEquals("1080phevc", normalizeSourceLabel("1080P HEVC"))
    }

    @Test
    fun `tier 6 falls back to the first source and names every missed step`() {
        val memory = SourceMemory(
            id = "ep1-s3",
            label = "8K DV",
            quality = SOURCE_QUALITY_DOVI,
            resolution = 4320,
            stableIndex = 0,
        )
        val pick = pickMediaSource(memory, season2)
        assertEquals(0, pick.index)
        assertEquals(SOURCE_REASON_FALLBACK, pick.reason)
        assertEquals(SOURCE_HIT_NONE, pick.hitKind)
        assertFalse(pick.hit)
        // 每一步都点名（画质 → 分辨率 → label 的顺序与命中链一致，且 id 也在）。
        assertEquals("（id 未命中 / 画质未命中 / 分辨率未命中 / label 未命中）", pick.detail)
        assertEquals(
            "版本选择：itemId=ep2 记忆=8K DV(id=ep1-s3) 命中=否 采用=ep2-x 原因=回落" +
                "（id 未命中 / 画质未命中 / 分辨率未命中 / label 未命中）",
            sourcePickLog("ep2", pick),
        )
    }

    @Test
    fun `a memory that only has an id never invents a quality match`() {
        // 只有 id 的旧记忆：id 不命中就回落（不会因为"没记过画质"被 ④ 判成命中任意一条）。
        val memory = SourceMemory(id = "gone")
        val pick = pickMediaSource(memory, sources)
        assertEquals(0, pick.index)
        assertEquals(SOURCE_HIT_NONE, pick.hitKind)
        assertEquals(SOURCE_REASON_FALLBACK, pick.reason)
        assertEquals(SOURCE_DETAIL_NOT_IN_LIST, pick.detail)
    }

    // ------------------------------------------------------------------ 旧记忆（无画质/分辨率）

    @Test
    fun `a legacy memory without quality or resolution degrades to the label and never throws`() {
        // 上一版只有 id + ordinal + label：画质/分辨率是"没记过"，命中链退化到第 ⑤ 档。
        val memory = TrackMemoryCodec
            .get(TrackMemoryCodec.put(null, "abc|season1", TrackPick(source = "ep1-s2", sourceOrdinal = 1, sourceLabel = "1080p")), "abc|season1")
            ?.sourceMemory
        assertEquals(SourceMemory(id = "ep1-s2", ordinal = 1, label = "1080p"), memory)
        val pick = pickMediaSource(requireNotNull(memory), season2)
        assertEquals(SOURCE_HIT_LABEL, pick.hitKind)
        assertEquals(0, pick.index)
        // 标签也认不出时退回第一项（不崩、不抛）。
        val unknown = requireNotNull(memory).copy(label = "8K DV", id = "gone")
        assertEquals(SOURCE_REASON_FALLBACK, pickMediaSource(unknown, season2).reason)
        assertEquals(0, pickMediaSource(unknown, season2).index)
    }

    @Test
    fun `a legacy ordinal is used as the stable index hint when the new slot is missing`() {
        // 旧记忆只写过原始下标：同一批候选取"最接近的位置"，而不是干脆不取。
        val memory = SourceMemory(id = "gone", ordinal = 2, quality = SOURCE_QUALITY_HDR, resolution = 1080)
        assertEquals(2, memory.indexHint)
        assertEquals(2, pickMediaSource(memory, season2).index)
        // 新记忆有 stableIndex 时以它为准。
        assertEquals(0, memory.copy(stableIndex = 0).indexHint)
        assertEquals(0, pickMediaSource(memory.copy(stableIndex = 0), season2).index)
    }

    // ------------------------------------------------------------------ 显式选择 / 换序 / 日志

    @Test
    fun `the explicit pick of this run wins over the remembered id`() {
        // ① 详情页这一次的显式选择（同集的临时覆盖）只在 id 上盖过记忆，其余位仍然留着兜底。
        val memory = SourceMemory(
            id = "ep1-s2",
            ordinal = 1,
            label = "1080p HDR",
            quality = SOURCE_QUALITY_HDR,
            resolution = 1080,
            stableIndex = 2,
        )
        val preference = sourcePreferenceOf("ep1-s1", memory)
        assertEquals("ep1-s1", preference.id)
        assertEquals(1080, preference.resolution)
        assertEquals(2, preference.stableIndex)
        assertEquals("1080p HDR", preference.label)
        // 没有记忆时就是一条纯 id。
        assertEquals(SourceMemory(id = "x"), sourcePreferenceOf("x", null))
        // 没有显式选择时原样用记忆。
        assertEquals(memory, sourcePreferenceOf(null, memory))
        assertEquals(SourceMemory(), sourcePreferenceOf("  ", null))
        // id 换成这一集的那条之后，② 仍然按记忆里的画质/分辨率/序号取 —— 服务器换了 id 也不丢版本。
        assertEquals(2, pickMediaSource(sourcePreferenceOf("ep2-missing", memory), season2).index)
    }

    @Test
    fun `the picked source is moved to the front so the resolver sees it`() {
        val pick = pickMediaSource("s3", sources)
        val ordered = PlaybackInfoResponse(mediaSources = sources, playSessionId = "ps-1")
            .withPickedSourceFirst(pick)
        assertEquals(listOf("s3", "s1", "s2"), ordered.mediaSources.map { it.id })
        // 其它字段与列表长度都不动：sources=N 的日志、进度上报的 playSessionId 照旧。
        assertEquals(sources.size, ordered.mediaSources.size)
        assertEquals("ps-1", ordered.playSessionId)
        // 已经是第一项 / 空列表：原样返回（同一个实例，不做无意义的复制）。
        val info = PlaybackInfoResponse(mediaSources = sources)
        assertSame(info, info.withPickedSourceFirst(pickMediaSource("s1", sources)))
        val empty = PlaybackInfoResponse()
        assertSame(empty, empty.withPickedSourceFirst(pickMediaSource(null, emptyList())))
    }

    @Test
    fun `the selection and readiness lines carry the fields the requirement names`() {
        val pick = pickMediaSource("s2", sources)
        assertEquals(
            "版本选择：itemId=ep1 记忆=s2 命中=id 采用=s2 原因=同集 id 命中",
            sourcePickLog("ep1", pick),
        )
        assertEquals(
            "版本选择：itemId=ep1 记忆=gone 命中=否 采用=s1 原因=回落" + SOURCE_DETAIL_NOT_IN_LIST,
            sourcePickLog("ep1", pickMediaSource("gone", sources)),
        )
        // 没有记忆：记忆=无、命中=否、原因=默认。
        assertEquals(
            "版本选择：itemId=ep1 记忆=无 命中=否 采用=s1 原因=默认",
            sourcePickLog("ep1", pickMediaSource(null, sources)),
        )
        assertEquals(
            "播放信息就绪：itemId=ep1 mediaSourceId=s2 sources=3 版本=第2个(4K HDR 10 HEVC)",
            sourceReadyLog("ep1", pick, sources),
        )
        // 没有名字时退回分辨率；列表为空时写"无"，不会打出"第0个()"。
        assertEquals(
            "播放信息就绪：itemId=m mediaSourceId=only sources=1 版本=第1个(4K)",
            sourceReadyLog("m", pickMediaSource(null, listOf(source("only", height = 2160))), listOf(source("only"))),
        )
        assertTrue(sourceReadyLog("m", pickMediaSource(null, emptyList()), emptyList()).endsWith("版本=无"))
    }

    @Test
    fun `the playing source is the one mediaSourceId names not simply the first entry`() {
        // 面板的"片源大小 / 编码 / 字幕"都挂在**实际开播**的那一条上：二次请求的响应顺序由服务器
        // 决定，first() 可能落在另一版上（体积也就跟着错）。
        assertEquals("s3", playingSource(sources, "s3")?.id)
        // 解析时服务器没给 id：认第一项，而不是返回 null 让整块信息空掉。
        assertEquals("s1", playingSource(sources, null)?.id)
        assertEquals("s1", playingSource(sources, "   ")?.id)
        // id 在这份列表里找不到（跨服务器/换集）：同样退回第一项。
        assertEquals("s1", playingSource(sources, "gone")?.id)
        assertNull(playingSource(emptyList(), "s1"))
    }

    @Test
    fun `the label is readable even when the server gives the source no name`() {
        // 没有 Name 时标签退回"分辨率 编码"，跨集比较仍然有东西可比。
        val unnamed = MediaSourceDto(
            id = "u1",
            supportsDirectPlay = true,
            mediaStreams = listOf(
                MediaStreamDto(index = 0, type = "Video", height = 2160, codec = "hevc"),
                MediaStreamDto(index = 1, type = "Audio", codec = "eac3"),
            ),
        )
        assertEquals("4K HEVC", sourceLabelOf(unnamed))
        // 什么都没有 = 空串（不是"未命名"：占位串会让两部不相干的版本被判成同一版）。
        assertEquals("", sourceLabelOf(MediaSourceDto(id = "u2")))
        assertEquals("", sourceLabelOf(null))
    }
}
