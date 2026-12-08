package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.screens.detail.PlaybackChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 字幕候选的**单一来源**（[subtitleCandidateSetOf] / [subtitleCandidatesOf]）与
 * "详情页显示的选择 = 播放的初始期望"（[initialSubtitleExpectationOf]）的回归网。
 *
 * 这一块失败在真机上是静默的：字幕不出来、或者出来的是错的那条，没有任何报错。所以这里钉三件事：
 *  1. 详情页与播放器对同一影片同一片源拿到**同一份**候选（含 playback 为空时的兜底）；
 *  2. 默认选择按 ChaiChai 的口径（语言档 → 原始顺序，forced / IsDefault / 外挂内嵌都不加权）；
 *  3. 抽屉显示第 k 条时，播放器的初始期望就是第 k 条；而"没有字幕记忆"**不等于**"用户关闭字幕"。
 */
class SubtitleCandidatesTest {

    private fun sub(
        index: Int,
        language: String? = null,
        title: String? = null,
        codec: String = "subrip",
        external: Boolean = false,
        isDefault: Boolean = false,
        deliveryUrl: String? = null,
    ) = MediaStreamDto(
        type = "Subtitle",
        index = index,
        codec = codec,
        language = language,
        displayTitle = title,
        isDefault = isDefault,
        isExternal = external,
        deliveryUrl = deliveryUrl,
    )

    private fun audio(index: Int) = MediaStreamDto(type = "Audio", index = index, codec = "aac", language = "eng")

    private fun source(id: String, vararg streams: MediaStreamDto) =
        MediaSourceDto(id = id, name = id, mediaStreams = streams.toList())

    private fun choice(
        position: Int,
        language: String? = null,
        title: String? = null,
        forced: Boolean = false,
        external: Boolean = false,
    ) = SubtitleChoice(position, language, title, forced, isDefault = false, external = external)

    // ---------------------------------------------------------- 1. 候选单一来源

    @Test
    fun `playback side empty falls back to the selected source`() {
        val sources = listOf(source("s1", sub(0, "chi", "简体中文"), audio(1), sub(2, "eng", "English")))
        val set = subtitleCandidateSetOf(sources, "s1", playbackStreams = emptyList())
        assertEquals(listOf(0, 2), set.streams.map { it.index })
        assertEquals(0, set.playbackCount)
        assertEquals(2, set.sourceCount)
        assertFalse(set.usedItemFallback)
    }

    @Test
    fun `both sides merge with dedupe and a stable order`() {
        // 播放器侧只有一条外挂英文轨；片源自带中文（没被解析出来）+ 同一条英文轨。
        val sources = listOf(source("s1", sub(2, "chi", "简体中文"), sub(9, "eng", "English")))
        val playback = listOf(sub(9, "eng", "English", external = true, deliveryUrl = "https://x/e.srt"))
        val set = subtitleCandidateSetOf(sources, "s1", playback)
        // 播放器侧在前（顺序不动），片源侧只补缺的那条；同一条轨（Index 相同）不重复出现。
        assertEquals(listOf(9, 2), set.streams.map { it.index })
        assertEquals(1, set.playbackCount)
        assertEquals(2, set.sourceCount)
        // 顺序稳定：同样的输入再来一次，结果逐项相同。
        assertEquals(set.streams.map { it.index }, subtitleCandidateSetOf(sources, "s1", playback).streams.map { it.index })
    }

    @Test
    fun `sourceId selects which version supplies the candidates`() {
        val sources = listOf(
            source("s1", sub(0, "chi", "简体中文")),
            source("s2", sub(5, "eng", "English")),
        )
        assertEquals(listOf(5), subtitleCandidatesOf(sources, "s2", emptyList()).map { it.index })
        assertEquals(listOf(0), subtitleCandidatesOf(sources, "s1", emptyList()).map { it.index })
        // id 对不上（换了版本 / 服务器改了 id）：按第一项，别给一份空列表。
        assertEquals(listOf(0), subtitleCandidatesOf(sources, "missing", emptyList()).map { it.index })
        assertEquals(listOf(0), subtitleCandidatesOf(sources, null, emptyList()).map { it.index })
    }

    @Test
    fun `item side streams rescue a playback with no subtitles`() {
        val sources = listOf(source("s1", audio(0)))
        val itemStreams = listOf(audio(0), sub(7, "zho", "简体中文"))
        val set = subtitleCandidateSetOf(sources, "s1", playbackStreams = emptyList(), itemStreams = itemStreams)
        assertEquals(listOf(7), set.streams.map { it.index })
        assertTrue(set.usedItemFallback)
        // 兜底那一行是排障证据，形状不能变。
        assertEquals("字幕候选：playback 为空，回退 item 侧 n=1", subtitleItemFallbackLog(set))
        // 播放器侧有东西时**不**混进 item 侧（避免"多出一堆服务器没给的轨"）。
        val notEmpty = subtitleCandidateSetOf(sources, "s1", listOf(sub(3, "chi")), itemStreams)
        assertFalse(notEmpty.usedItemFallback)
        assertEquals(listOf(3), notEmpty.streams.map { it.index })
    }

    @Test
    fun `detail and player get the same list for the same item and source`() {
        val sources = listOf(
            source("s1", sub(0, "chi", "简体中文"), sub(1, "eng", "English")),
            source("s2", sub(0, "jpn", "日本語")),
        )
        // 详情页：只有 PlaybackInfo，没有"播放器侧已解析"的流。
        val detail = subtitleCandidatesOf(sources, "s2", emptyList())
        // 播放器：同一片源，playback 侧就是它自己解析出来的那一条。
        val player = subtitleCandidatesOf(sources, "s2", listOf(sub(0, "jpn", "日本語")))
        assertEquals(detail.map { it.index }, player.map { it.index })
        assertEquals(detail.map { it.displayTitle }, player.map { it.displayTitle })
    }

    @Test
    fun `candidate log lines keep the fields the investigation needs`() {
        val sources = listOf(source("s1", sub(0, "chi", "简体中文", isDefault = true), sub(1, "eng", "English")))
        val set = subtitleCandidateSetOf(sources, "s1", emptyList())
        val line = subtitleCandidatesLog(SUBTITLE_SOURCE_DETAIL, set)
        assertTrue(line, line.startsWith("字幕候选：来源=detail n=2"))
        assertTrue(line, line.contains("首项=简体中文"))
        assertTrue(line, line.contains("语言=chi"))
        assertTrue(line, line.contains("default=1"))
        assertTrue(line, line.contains("forced=0"))
        assertEquals("字幕候选：来源=playback n=0", subtitleCandidatesLog(SUBTITLE_SOURCE_PLAYBACK, SubtitleCandidateSet()))
        assertEquals("字幕候选：来源=playback n=0（判定无字幕）", subtitleNoCandidatesLog(SUBTITLE_SOURCE_PLAYBACK))
        assertNull(subtitleItemFallbackLog(set))
    }

    // ---------------------------------------------------------- 2. 默认选择（ChaiChai 口径）

    @Test
    fun `external and embedded subtitles carry the same weight`() {
        // nt3.f() 把外挂与内嵌放进同一张候选表，排序只看语言优先级与原始下标 —— 两支没有权重差。
        val external = choice(0, "chi", "简体中文", external = true)
        val embedded = choice(1, "chi", "简体中文")
        assertEquals(0, DefaultSubtitle.pick(listOf(external, embedded)))
        assertEquals(1, DefaultSubtitle.pick(listOf(embedded, external)))
    }

    @Test
    fun `chinese language codes including chi zho cmn yue chs cht are recognised`() {
        listOf("zh", "chi", "zho", "cmn", "yue", "chs", "cht", "zh-Hans", "zh-Hant").forEach { code ->
            assertEquals(
                "语言码 [$code] 应当被当成中文（第 3 档）并压过英文",
                1,
                DefaultSubtitle.pick(listOf(choice(0, "eng", "English"), choice(1, code))),
            )
        }
        assertEquals("zh", DefaultSubtitle.baseCode("chi"))
        assertEquals("zh", DefaultSubtitle.baseCode("zho"))
        assertEquals("zh", DefaultSubtitle.baseCode("cmn"))
        assertEquals("zh", DefaultSubtitle.baseCode("yue"))
        assertEquals("zh", DefaultSubtitle.baseCode("CHS"))
        assertEquals("zh", DefaultSubtitle.baseCode("CHT"))
    }

    @Test
    fun `an empty language code falls back to the title language`() {
        // Emby 有时把没标的轨写成 null / "und"：标题是唯一线索。
        assertEquals(1, DefaultSubtitle.pick(listOf(choice(0, "eng", "English"), choice(1, null, "简体中文"))))
        assertEquals(1, DefaultSubtitle.pick(listOf(choice(0, "eng", "English"), choice(1, "und", "中文字幕"))))
        assertEquals(1, DefaultSubtitle.pick(listOf(choice(0, "eng", "English"), choice(1, "", "繁體中文"))))
        assertEquals(0, DefaultSubtitle.pick(listOf(choice(0, "eng", "English"), choice(1, null, "日本語"))))
    }

    @Test
    fun `language tiers are applied in the ChaiChai order`() {
        // 简中 1 < 简中双语 2 < 中文 3 < 中文双语 4 < 繁体 5 < 繁体双语 6 < 英日韩 7 < 其它 8
        val ladder = listOf(
            choice(0, null, "Other"),          // 8 其它
            choice(1, "jpn", "日本語"),        // 7 英日韩
            choice(2, "zh-TW", "繁體中文&英文"), // 6 繁体双语
            choice(3, "zh-TW", "繁體中文"),    // 5 繁体
            choice(4, "zh", "中英"),           // 4 中文双语
            choice(5, "zh", "中文"),           // 3 中文
            choice(6, "zh-CN", "简体中文&英文"), // 2 简中双语
            choice(7, "zh-CN", "简体中文"),    // 1 简中
        )
        assertEquals(listOf(8, 7, 6, 5, 4, 3, 2, 1), ladder.map { DefaultSubtitle.tierOf(it) })
        assertEquals(7, DefaultSubtitle.pick(ladder))
        // 档位与顺序无关：列表倒过来排，答案仍然是"简中那条"（它的 position 不随列表顺序变）。
        assertEquals(7, DefaultSubtitle.pick(ladder.reversed()))
    }

    // ---------------------------------------------------------- 3. 详情页显示 == 播放初始期望

    @Test
    fun `the subtitle the drawer shows is the one playback starts with`() {
        val sources = listOf(
            source("s1", sub(0, "eng", "English", isDefault = true), sub(1, "chi", "简体中文"), audio(2)),
        )
        val subtitlesEnabled = true
        // ① 详情页：候选 + 中文优先判定 = 抽屉里显示的那一条
        val detailCandidates = subtitleCandidatesOf(sources, "s1", emptyList())
        val shown = DefaultSubtitle.pick(subtitleChoices(detailCandidates), subtitlesEnabled = subtitlesEnabled)
        assertEquals("抽屉显示的是中文字幕（不是服务器的 IsDefault 英文轨）", 1, shown)
        // ② 详情页把显示值发布成"本次播放的显式期望"
        val published = PlaybackChoice.Choice(
            itemId = "m1",
            sourceId = "s1",
            audioStreamIndex = null,
            audioPosition = null,
            subtitleStreamIndex = detailCandidates[shown].index,
            subtitlePosition = shown,
            subtitleKnown = true,
        )
        // ③ 播放器：同一 itemId / 同一 sourceId 下，初始期望就是抽屉显示的那个位置
        val expectation = initialSubtitleExpectationOf(
            detailChoiceKnown = published.subtitleKnown,
            detailChoiceOff = published.subtitlesOff,
            detailChoicePosition = published.subtitlePosition,
            memory = null,
        )
        assertEquals(shown, expectation.pick)
        assertFalse(expectation.off)
        // ④ 播放器侧用自己的候选再算一次自动答案，位置也一致（两侧候选同源）
        val playerCandidates = subtitleCandidatesOf(sources, "s1", sources[0].mediaStreams)
        assertEquals(detailCandidates.map { it.index }, playerCandidates.map { it.index })
        assertEquals(shown, DefaultSubtitle.pick(subtitleChoices(playerCandidates), subtitlesEnabled))
    }

    @Test
    fun `a detail choice without a subtitle selection does not turn subtitles off`() {
        // 回归：旧实现把"没有字幕记忆"（两项都是 null）当成"用户关闭字幕"，
        // 于是详情页里明明显示着字幕，播放器一进来就 disableSubtitles()。
        val noSubtitleChoice = PlaybackChoice.Choice(
            itemId = "m1",
            sourceId = "s1",
            audioStreamIndex = 1,
            audioPosition = 0,
            subtitleStreamIndex = null,
            subtitlePosition = null,
        )
        assertFalse(noSubtitleChoice.subtitleKnown)
        assertFalse(noSubtitleChoice.subtitlesOff)
        assertTrue("音轨那一位仍然有话要说", noSubtitleChoice.hasTrackChoice)
        val expectation = initialSubtitleExpectationOf(
            detailChoiceKnown = noSubtitleChoice.subtitleKnown,
            detailChoiceOff = noSubtitleChoice.subtitlesOff,
            detailChoicePosition = noSubtitleChoice.subtitlePosition,
            memory = null,
        )
        assertNull("没有期望 → 交给自动判定，而不是关闭", expectation.pick)
        assertFalse(expectation.off)
    }

    // ---------------------------------------------------------- 4. 幂等：手动关闭不回弹

    @Test
    fun `a remembered off is never reopened by the automatic pick`() {
        val memoryOff = TrackPick(subtitlesOff = true)
        val expectation = initialSubtitleExpectationOf(false, false, null, memoryOff)
        assertNull(expectation.pick)
        assertTrue(expectation.off)
        // 自动判定听到同一份记忆也是关闭（不需要额外分支）。
        val candidates = listOf(choice(0, "chi", "简体中文"))
        assertEquals(
            DefaultSubtitle.OFF,
            DefaultSubtitle.pick(candidates, remembered = SubtitleMemory.Off),
        )
        // 详情页把「关闭字幕」显示出来时同样传 off，而不是"两个 null"。
        val detailOff = PlaybackChoice.Choice(
            itemId = "m1",
            sourceId = "s1",
            audioStreamIndex = null,
            audioPosition = null,
            subtitleStreamIndex = null,
            subtitlePosition = null,
            subtitleKnown = true,
        )
        assertTrue(detailOff.subtitlesOff)
        val fromDetail = initialSubtitleExpectationOf(
            detailChoiceKnown = true,
            detailChoiceOff = detailOff.subtitlesOff,
            detailChoicePosition = detailOff.subtitlePosition,
            memory = null,
        )
        assertTrue(fromDetail.off)
        assertNull(fromDetail.pick)
    }

    // ---------------------------------------------------------- 5. 两部失败影片的数据快照（旧行为 → 新行为）

    @Test
    fun `snapshot A - multi subtitle movie with no server default is no longer off by default`() {
        // 数据快照（mock 造同形态，等价于真实 PlaybackInfo.MediaSources[0].MediaStreams 的字幕段）：
        //   idx=3 chi  ass    "简体中文"        IsDefault=false
        //   idx=4 chi  ass    "简体中文(简体)"   IsDefault=false
        //   idx=5 eng  subrip "English"        IsDefault=false
        val streams = listOf(
            sub(3, "chi", "简体中文", codec = "ass"),
            sub(4, "chi", "简体中文(简体)", codec = "ass"),
            sub(5, "eng", "English", codec = "subrip"),
        )
        val sources = listOf(source("s1", *streams.toTypedArray()))
        // 旧详情页判据：indexOfFirst { it.isDefault }，一条都没有 → -1（显示「关闭字幕」）；
        // 旧播放器又把这个"两个 null"当成"用户关闭字幕" → 整场没有字幕。
        val oldIsDefault = streams.indexOfFirst { it.isDefault }
        assertEquals("旧口径：没有 IsDefault 轨就等于「关闭字幕」", -1, oldIsDefault)
        // 新口径：候选同源 + 中文优先 → 抽屉显示第 0 条（简体中文），并作为播放初始期望。
        val candidates = subtitleCandidatesOf(sources, "s1", emptyList())
        val shown = DefaultSubtitle.pick(subtitleChoices(candidates), subtitlesEnabled = true)
        assertEquals(0, shown)
        assertEquals("简体中文", candidates[shown].displayTitle)
        val expectation = initialSubtitleExpectationOf(true, false, shown, memory = null)
        assertEquals(0, expectation.pick)
        assertFalse(expectation.off)
    }

    @Test
    fun `snapshot B - external chinese srt beats the embedded english default track`() {
        // 数据快照（外挂 + 内嵌混排，IsDefault 落在英文内嵌轨上）：
        //   idx=2 eng  subrip           "English"     IsDefault=true
        //   idx=3 eng  hdmv_pgs_subtitle "English PGS" IsDefault=false
        //   idx=4 chi  subrip           "简体中文"      IsDefault=false, DeliveryUrl=…（外挂）
        val externalUrl = "https://server/subtitles/4.srt"
        val streams = listOf(
            sub(2, "eng", "English", codec = "subrip", isDefault = true),
            sub(3, "eng", "English PGS", codec = "hdmv_pgs_subtitle"),
            sub(4, "chi", "简体中文", codec = "subrip", external = true, deliveryUrl = externalUrl),
        )
        val sources = listOf(source("s1", *streams.toTypedArray()))
        // 旧口径：抽屉直接取 IsDefault 那条（第 0 条 = 英文）；播放器收到的是"关闭字幕"的选择。
        assertEquals(0, streams.indexOfFirst { it.isDefault })
        // 新口径：外挂中文字幕（外挂与内嵌同权，靠语言档胜出）是抽屉显示值，也是播放初始期望。
        val candidates = subtitleCandidatesOf(sources, "s1", emptyList())
        val shown = DefaultSubtitle.pick(subtitleChoices(candidates), subtitlesEnabled = true)
        assertEquals(4, candidates[shown].index)
        assertEquals("简体中文", candidates[shown].displayTitle)
        assertTrue("外挂轨被判定为外挂", candidates[shown].isExternal)
        val expectation = initialSubtitleExpectationOf(true, false, shown, memory = null)
        assertEquals(shown, expectation.pick)
    }

    @Test
    fun `a remembered track is honoured when the detail page has no expectation`() {
        val memory = TrackPick(subtitle = 2)
        val expectation = initialSubtitleExpectationOf(false, false, null, memory)
        assertEquals(2, expectation.pick)
        assertFalse(expectation.off)
        // 详情页有期望时压过记忆（显示什么就播什么）。
        val fromDetail = initialSubtitleExpectationOf(true, false, 0, memory)
        assertEquals(0, fromDetail.pick)
    }
}
