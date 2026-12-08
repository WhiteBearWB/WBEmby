package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C：默认字幕的唯一判定路径（口径照 ChaiChai 的默认语言优先级表）。
 *
 * 这一块的失败在真机上是"静默"的：字幕没出来（或出来的是错的那条）不会有任何报错，只有用户看得出。
 * 所以语言优先级表的每一档、档内 forced、"服务器 IsDefault 不再参与"、无中文回退、以及"记忆最高
 *（连记忆为关闭一起）"都在这里逐个钉死。
 */
class DefaultSubtitleTest {

    private fun track(
        position: Int,
        language: String? = null,
        title: String? = null,
        forced: Boolean = false,
        isDefault: Boolean = false,
    ) = SubtitleChoice(position, language, title, forced, isDefault)

    // ---------------------------------------------------------- 服务器 IsDefault 不再参与默认选择

    @Test
    fun `a chinese track outranks the english track the server marked default`() {
        val tracks = listOf(
            track(0, "zh", "简体中文"),
            track(1, "eng", "English", isDefault = true),
            track(2, "jpn", "日本語"),
        )
        // 上一轮"服务器标了默认就是它"已经删掉：默认字幕回到中文优先。
        assertEquals(0, DefaultSubtitle.pick(tracks))
        // 顺序无关：中文在第二条也照样是它。
        assertEquals(
            1,
            DefaultSubtitle.pick(listOf(track(0, "eng", "English", isDefault = true), track(1, "chi", "简体中文"))),
        )
    }

    @Test
    fun `the server default is not even a tie breaker inside one language tier`() {
        // 同档两条简中：IsDefault 落在第二条上也不改变次序 —— 档内是 forced 然后原始顺序。
        val tracks = listOf(
            track(0, "zh-CN", "简体中文"),
            track(1, "zh-CN", "简体中文", isDefault = true),
        )
        assertEquals(0, DefaultSubtitle.pick(tracks))
    }

    // ---------------------------------------------------------- 语言优先级表

    @Test
    fun `simplified chinese outranks traditional chinese regardless of order`() {
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, "zh-TW", "繁體中文"), track(1, "zh-CN", "简体中文"))))
        assertEquals(0, DefaultSubtitle.pick(listOf(track(0, "zh-CN", "简体中文"), track(1, "zh-TW", "繁體中文"))))
        // 三字码同理（chs=简 / cht=繁）。
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, "cht", "繁体"), track(1, "chs", "简体"))))
    }

    @Test
    fun `plain simplified chinese outranks simplified bilingual but bilingual still beats plain chinese`() {
        // 第 1 档（简中）< 第 2 档（简中双语），与顺序无关。
        assertEquals(
            1,
            DefaultSubtitle.pick(listOf(track(0, "zh-CN", "简体中文&英文"), track(1, "zh-CN", "简体中文"))),
        )
        assertEquals(
            0,
            DefaultSubtitle.pick(listOf(track(0, "zh-CN", "简体中文"), track(1, "zh-CN", "简体中文&英文"))),
        )
        // 但双语仍然压过"中文"/"繁体"：第 2 档 < 第 3 / 5 档。
        assertEquals(
            0,
            DefaultSubtitle.pick(
                listOf(track(0, "zh-CN", "简英双语"), track(1, "zh", "中文"), track(2, "zh-TW", "繁體中文")),
            ),
        )
    }

    @Test
    fun `forced is not a weight inside the same language tier`() {
        // ChaiChai 的 forced 只出现在"引擎轨 ↔ API 流"的配对打分里（nt3.java:869-871 的 +20），
        // 排序比较器 zk0 只比 语言优先级 → 格式优先级（默认全 1 → hasFormatPriority=false）→ 原始下标。
        // 所以同档同语言的 forced 轨既不靠前也不靠后：位置由列表顺序决定。
        assertEquals(
            0,
            DefaultSubtitle.pick(listOf(track(0, "zh", "简体中文"), track(1, "zh", "简体中文", forced = true))),
        )
        assertEquals(
            0,
            DefaultSubtitle.pick(listOf(track(0, "zh", "简体中文", forced = true), track(1, "zh", "简体中文"))),
        )
    }

    @Test
    fun `forced never lifts a track into a better language tier`() {
        // 繁体 forced 仍然排在简体后面。
        assertEquals(
            1,
            DefaultSubtitle.pick(listOf(track(0, "zh-TW", "繁體中文", forced = true), track(1, "zh-CN", "简体中文"))),
        )
        // 英文 forced 仍然排在中文后面（forced 只是档内次序，不是"强制"这道过滤）。
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, "eng", "English", forced = true), track(1, "zh", "中文"))))
    }

    @Test
    fun `english japanese korean share one tier above every other language`() {
        // 英/日/韩同在第 7 档：全英日韩时排在最前的那条（这里是英文）胜出。
        assertEquals(
            0,
            DefaultSubtitle.pick(listOf(track(0, "en", "English"), track(1, "ja", "日本語"), track(2, "ko", "한국어"))),
        )
        // 第 7 档压过"其它"档（法/德）。
        assertEquals(
            2,
            DefaultSubtitle.pick(
                listOf(track(0, "fr", "Français"), track(1, "de", "Deutsch"), track(2, "eng", "English")),
            ),
        )
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, "rus", "Русский"), track(1, "jpn", "日本語"))))
    }

    @Test
    fun `with no chinese and no english japanese korean the first track still wins`() {
        val tracks = listOf(track(0, "fr", "Français"), track(1, "de", "Deutsch"), track(2, "rus", "Русский"))
        // 全体落进"其它"档：取第一条，而不是落回「关闭字幕」。
        assertEquals(0, DefaultSubtitle.pick(tracks))
        assertTrue(DefaultSubtitle.pick(tracks) != DefaultSubtitle.OFF)
    }

    @Test
    fun `three letter and region tagged chinese all count as chinese`() {
        listOf(
            "zh", "chi", "zho", "zh-CN", "zh-Hans", "zh_SG", "cmn", "yue",
            "CHS", "zh-TW", "zh-Hant", "CHT",
        ).forEach { code ->
            assertEquals(
                "语言码 [$code] 应当被当成中文",
                1,
                DefaultSubtitle.pick(listOf(track(0, "eng", "English"), track(1, code))),
            )
        }
        assertTrue(DefaultSubtitle.isChinese("zh-Hant"))
        assertFalse(DefaultSubtitle.isChinese("eng"))
        assertEquals("zh", DefaultSubtitle.baseCode("CHS"))
        assertEquals("zh", DefaultSubtitle.baseCode("zh-CN"))
        assertEquals("zh", DefaultSubtitle.baseCode("zh_SG"))
        assertEquals("en", DefaultSubtitle.baseCode("eng"))
    }

    @Test
    fun `bilingual chinese is recognised from the title alone`() {
        // 没有语言码、标题只写"中英"：仍然是中文（第 4 档），不是"其它"。
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, "eng", "English"), track(1, null, "中英"))))
        // 第 4 档（中文双语）压过第 5 档（繁体），但输给第 3 档（纯中文）。
        assertEquals(0, DefaultSubtitle.pick(listOf(track(0, null, "中英"), track(1, "zh-TW", "繁體中文"))))
        assertEquals(1, DefaultSubtitle.pick(listOf(track(0, null, "中英"), track(1, "zh", "中文"))))
        // "简体&英文" = 简中双语（第 2 档），压过纯繁体（第 5 档）。
        assertEquals(0, DefaultSubtitle.pick(listOf(track(0, "zh-CN", "简体&英文"), track(1, "zh-TW", "繁體中文"))))
        // 标题直接写"双语"也算双语。
        assertTrue(DefaultSubtitle.isBilingual(track(0, "zh", "双语字幕")))
        assertFalse(DefaultSubtitle.isBilingual(track(0, "zh", "简体中文")))
        assertFalse(DefaultSubtitle.isBilingual(track(0, "eng", "English")))
    }

    @Test
    fun `forced is read off the title`() {
        assertTrue(DefaultSubtitle.isForced("Forced"))
        assertTrue(DefaultSubtitle.isForced("中文(强制)"))
        assertFalse(DefaultSubtitle.isForced("简体中文"))
        assertFalse(DefaultSubtitle.isForced(null))
    }

    @Test
    fun `all forced still picks one instead of turning subtitles off`() {
        val tracks = listOf(
            track(0, "eng", "Forced", forced = true),
            track(1, "jpn", "日本語", forced = true),
        )
        assertEquals(0, DefaultSubtitle.pick(tracks))
    }

    // ---------------------------------------------------------- 关闭

    @Test
    fun `the setting off or no subtitle track at all turns subtitles off`() {
        assertEquals(DefaultSubtitle.OFF, DefaultSubtitle.pick(emptyList()))
        // 设置里关掉「字幕默认开启」= 明确不要字幕，有轨（哪怕带 isDefault）也不选。
        assertEquals(
            DefaultSubtitle.OFF,
            DefaultSubtitle.pick(listOf(track(0, "zh", "简体中文", isDefault = true)), subtitlesEnabled = false),
        )
        // 记忆里是"关闭字幕"：设置开着也不许自动打开。
        assertEquals(
            DefaultSubtitle.OFF,
            DefaultSubtitle.pick(listOf(track(0, "zh")), remembered = SubtitleMemory.Off),
        )
    }

    // ---------------------------------------------------------- 记忆

    @Test
    fun `a remembered pick outranks the language ladder and the server default`() {
        val tracks = listOf(
            track(0, "zh", "简体中文"),
            track(1, "eng", "English", isDefault = true),
        )
        // 记忆里是第 1 条（英文）：中文那条不许覆盖它。
        assertEquals(1, DefaultSubtitle.pick(tracks, remembered = SubtitleMemory.Track(1)))
        // 记忆的下标越界（换了片源/轨道少了）：作废，回到自动判定（简中第 0 条）。
        assertEquals(0, DefaultSubtitle.pick(tracks, remembered = SubtitleMemory.Track(7)))
        // 记忆为关闭：任何自动判定都不许打开。
        assertEquals(DefaultSubtitle.OFF, DefaultSubtitle.pick(tracks, remembered = SubtitleMemory.Off))
        assertEquals(
            DefaultSubtitle.OFF,
            DefaultSubtitle.pick(tracks, subtitlesEnabled = true, remembered = SubtitleMemory.Off),
        )
    }

    // ---------------------------------------------------------- Emby → 判定输入

    @Test
    fun `emby streams map onto the picker with forced read off the title`() {
        val streams = listOf(
            MediaStreamDto(type = "Subtitle", index = 3, codec = "subrip", language = "chi", displayTitle = "Forced"),
            MediaStreamDto(type = "Subtitle", index = 4, codec = "ass", language = "chi", displayTitle = "简体中文"),
            MediaStreamDto(type = "Subtitle", index = 5, codec = "hdmv_pgs_subtitle", language = "eng"),
        )
        val choices = subtitleChoices(streams)
        assertEquals(listOf(0, 1, 2), choices.map { it.position })
        assertEquals(listOf(true, false, false), choices.map { it.forced })
        // 第 0 条是 forced 中文（第 3 档），第 1 条是简体（第 1 档）→ 简体那条。
        assertEquals(1, DefaultSubtitle.pick(choices))
        // 只剩英文轨：它就是答案。
        assertEquals(0, DefaultSubtitle.pick(subtitleChoices(streams.drop(2))))
    }

    @Test
    fun `emby isDefault is carried through but no longer decides`() {
        val streams = listOf(
            MediaStreamDto(
                type = "Subtitle",
                index = 1,
                codec = "ass",
                language = "eng",
                displayTitle = "English",
                isDefault = true,
            ),
            MediaStreamDto(type = "Subtitle", index = 2, codec = "subrip", language = "zho", displayTitle = "简体中文"),
        )
        val choices = subtitleChoices(streams)
        // 字段与解析都还在……
        assertEquals(listOf(true, false), choices.map { it.isDefault })
        // ……但默认选择只看语言优先级表。
        assertEquals(1, DefaultSubtitle.pick(choices))
    }
}
