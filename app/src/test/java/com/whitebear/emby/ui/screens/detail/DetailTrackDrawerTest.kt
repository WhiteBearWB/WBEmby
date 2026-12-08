package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.theme.WbType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三列抽屉（片源 / 字幕 / 音轨）的契约：
 * 展开后的选项列表怎么拼、选中之后回显是不是同一个值、以及"按确定 → 展开 → 上下选 → 确定写回 → 返回收回"
 * 这条按键路径（用户实测缺失的那一环）。
 *
 * 全部是纯函数，不需要真机：上一版把交互逻辑埋在 Composable 里，按键路径没有任何测试覆盖。
 */
class DetailTrackDrawerTest {

    // ---- 测试数据：两个版本、两条字幕、两条音轨 ----

    private val uhd = MediaSourceDto(id = "s2", name = "4K HDR 10 HEVC", container = "mkv", bitrate = 24_000_000L)
    private val hd = MediaSourceDto(id = "s1", name = "1080p", container = "mp4", bitrate = 8_000_000L)
    private val single = MediaSourceDto(id = "s1", name = "深海的童话 (1993)", container = "mkv")

    private val zh = MediaStreamDto(type = "Subtitle", index = 3, displayTitle = "简体中文 ASS", language = "chi")
    private val en = MediaStreamDto(
        type = "Subtitle", index = 4, displayTitle = "English SRT", language = "eng", isExternal = true,
    )
    private val aac = MediaStreamDto(
        type = "Audio", index = 1, displayTitle = "AAC stereo (Default)", language = "eng",
        codec = "aac", channels = 2, isDefault = true,
    )
    private val ac3 = MediaStreamDto(
        type = "Audio", index = 2, displayTitle = "AC3 5.1", language = "eng", codec = "ac3", channels = 6,
    )

    private fun model(
        sources: List<MediaSourceDto> = listOf(uhd, hd),
        sourceIndex: Int = 0,
        subtitles: List<MediaStreamDto> = listOf(zh, en),
        subtitleIndex: Int = 0,
        audio: List<MediaStreamDto> = listOf(aac, ac3),
        audioIndex: Int = 0,
    ) = buildDrawerModel(sources, sourceIndex, subtitles, subtitleIndex, audio, audioIndex)

    // ------------------------------------------------------------------ 尺寸

    /**
     * 列宽 = **改动前**三列等分宽度的 2/3，且整体仍然左对齐、右边留白（不拉开填充整行）。
     *
     * 1080p 电视：内容区 960 − 2×48 = 864dp，列间距沿用 14dp，改动前每列 (864 − 28)/3 ≈ 278.7dp。
     */
    @Test
    fun columnWidthIsTwoThirdsOfTheOldEvenShare() {
        val content = 864f
        val gap = 14f
        val before = (content - gap * 2) / 3f
        val after = drawerColumnWidthDp(content, gap, 3)
        assertEquals(before * 2f / 3f, after, 0.01f)
        assertEquals(185.78f, after, 0.05f)
        // 三列 + 两个间距仍在一行之内，右侧留出三分之一：左对齐，不撑满。
        val used = after * 3f + gap * 2f
        assertTrue(used < content)
        assertEquals(content - used, before, 0.01f)
    }

    @Test
    fun columnWidthToleratesDegenerateInput() {
        assertEquals(0f, drawerColumnWidthDp(0f, 14f, 3), 0.001f)
        assertEquals(0f, drawerColumnWidthDp(864f, 14f, 0), 0.001f)
    }

    /**
     * 列高 = 「继续播放」按钮高度：按钮的内部 token 是「WbType.Button」的行高 + 上下各 13dp 内边距，
     * 抽屉读同一份（detailButtonHeightDp），所以两处高度不可能对不上。
     */
    @Test
    fun cardHeightIsThePlayButtonHeight() {
        // 按钮用的就是这一条行高（15sp/20sp 的 WbType.Button）；它变了这里先炸，抽屉跟着变。
        assertEquals(20f, WbType.Button.lineHeight.value, 0.001f)
        assertEquals(46f, detailButtonHeightDp(WbType.Button.lineHeight.value, 1f), 0.001f)
        // 上下各 13dp，不是"差不多 13dp"。
        assertEquals(13f, DETAIL_BUTTON_PAD_V_DP, 0.001f)
        // 大字号（系统字体缩放 2x）：按钮长高，抽屉同步长高 —— 仍然是同一个等式。
        assertEquals(66f, detailButtonHeightDp(WbType.Button.lineHeight.value, 2f), 0.001f)
    }

    // ------------------------------------------------------------------ 展开后的选项列表

    @Test
    fun subtitleColumnPutsSubtitlesOffFirst() {
        val column = model(subtitleIndex = 1).subtitle
        assertTrue(column.expandable)
        assertEquals(3, column.options.size)
        // 第 0 项固定是「关闭字幕」，且此刻不是当前项。
        assertEquals("关闭字幕", column.options[0].label)
        assertEquals(0, column.options[0].position)
        assertFalse(column.options[0].current)
        // 真实轨道依次排在后面，position 带 1 的偏移。
        assertEquals("简体中文 ASS", column.options[1].label)
        assertEquals(1, column.options[1].position)
        assertEquals("English SRT", column.options[2].label)
        assertTrue(column.options[2].current)
    }

    @Test
    fun subtitlesOffIsCurrentWhenNoSubtitleIsSelected() {
        val column = model(subtitleIndex = -1).subtitle
        assertTrue(column.options[0].current)
        assertEquals("关闭字幕", column.value)
    }

    @Test
    fun singleSourceColumnIsGreyedOutWithNoOptions() {
        val m = model(
            sources = listOf(single), subtitles = emptyList(), subtitleIndex = -1,
            audio = listOf(aac), audioIndex = 0,
        )
        // 只有 1 个版本：不可展开、选项列表为空，但当前版本名照常显示。
        assertFalse(m.source.expandable)
        assertTrue(m.source.options.isEmpty())
        // 列头就是当前值，但不带「（当前）」后缀（后缀已删：列头本身已经说明"现在播的是哪一版"）。
        assertEquals("深海的童话 (1993)", m.source.value)
        // 只有一条音轨、没有任何字幕轨：同样没有第二项可选。
        assertFalse(m.audio.expandable)
        assertTrue(m.audio.options.isEmpty())
        assertFalse(m.subtitle.expandable)
        assertTrue(m.subtitle.options.isEmpty())
        assertEquals("关闭字幕", m.subtitle.value)
    }

    @Test
    fun multiSourceColumnListsEveryVersionAndMarksTheCurrentOne() {
        val column = model(sources = listOf(hd, uhd), sourceIndex = 1).source
        assertTrue(column.expandable)
        assertEquals(2, column.options.size)
        assertEquals("1080p", column.options[0].label)
        assertFalse(column.options[0].current)
        assertEquals("4K HDR 10 HEVC", column.options[1].label)
        assertTrue(column.options[1].current)
        // 列头显示当前片源的名字，**不带**「（当前）」后缀；"哪一个"由 options[current] 标出。
        assertEquals("4K HDR 10 HEVC", column.value)
        assertFalse(column.value.contains("（当前）"))
        assertFalse(column.options.any { it.label.contains("（当前）") })
    }

    @Test
    fun audioColumnListsEveryTrack() {
        val column = model(audioIndex = 1).audio
        assertTrue(column.expandable)
        assertEquals(listOf("AAC stereo (Default)", "AC3 5.1"), column.options.map { it.label })
        assertTrue(column.options[1].current)
        assertEquals("AC3 5.1", column.value)
    }

    // ------------------------------------------------------------------ 选中 → 回显一致

    @Test
    fun pickedSubtitleReadsBackAsTheColumnValue() {
        val before = DrawerSelection(source = 0, subtitle = -1, audio = 0)
        // 选「English SRT」= 字幕列的 position 2（0 是关闭字幕）。
        val after = applyDrawerPick(before, DrawerColumn.Subtitle, 2, 2, 2, 2)
        assertEquals(1, after.subtitle)

        val shown = buildDrawerModel(
            listOf(uhd, hd), after.source, listOf(zh, en), after.subtitle, listOf(aac, ac3), after.audio,
        )
        // 写进去的那一条，就是当前值那一行显示的那一条。
        assertEquals(subtitleValueOf(en), shown.subtitle.value)
        assertTrue(shown.subtitle.options[2].current)
        assertFalse(shown.subtitle.options[1].current)
    }

    @Test
    fun pickingSubtitlesOffReadsBackAsSubtitlesOff() {
        val after = applyDrawerPick(DrawerSelection(0, 1, 0), DrawerColumn.Subtitle, 0, 2, 2, 2)
        assertEquals(-1, after.subtitle)
        val shown = buildDrawerModel(
            listOf(uhd, hd), after.source, listOf(zh, en), after.subtitle, listOf(aac, ac3), after.audio,
        )
        assertEquals("关闭字幕", shown.subtitle.value)
        assertTrue(shown.subtitle.options[0].current)
    }

    @Test
    fun pickedSourceAndAudioReadBack() {
        // 版本列表是 [4K, 1080p]，选第 2 项 = 1080p。
        val afterSource = applyDrawerPick(DrawerSelection(0, -1, 0), DrawerColumn.Source, 1, 2, 2, 2)
        assertEquals(1, afterSource.source)
        assertEquals(
            "1080p",
            buildDrawerModel(listOf(uhd, hd), afterSource.source, emptyList(), -1, emptyList(), -1).source.value,
        )

        val afterAudio = applyDrawerPick(DrawerSelection(0, -1, 0), DrawerColumn.Audio, 1, 2, 2, 2)
        assertEquals(1, afterAudio.audio)
        assertEquals(
            "AC3 5.1",
            buildDrawerModel(listOf(uhd, hd), 0, emptyList(), -1, listOf(aac, ac3), afterAudio.audio).audio.value,
        )
    }

    // ------------------------------------------------------------------ 按键路径：确定 → 展开 → 选 → 收回

    @Test
    fun confirmOpensTheColumnOnTheCurrentItem() {
        val m = model(sourceIndex = 1)
        val result = DrawerInteraction().confirm(m, DrawerColumn.Source)
        assertEquals(DrawerColumn.Source, result.state.expanded)
        // 光标停在当前项（第 2 项），而不是从第一项开始。
        assertEquals(1, result.state.cursor)
        assertNull(result.pick)
    }

    @Test
    fun greyedColumnDoesNotOpen() {
        val m = model(
            sources = listOf(single), subtitles = emptyList(), subtitleIndex = -1,
            audio = listOf(aac), audioIndex = 0,
        )
        listOf(DrawerColumn.Source, DrawerColumn.Subtitle, DrawerColumn.Audio).forEach { column ->
            val result = DrawerInteraction().confirm(m, column)
            assertNull(result.state.expanded)
            assertNull(result.pick)
        }
    }

    @Test
    fun cursorMovesAndStopsAtBothEnds() {
        val m = model()
        var state = DrawerInteraction().open(m, DrawerColumn.Subtitle)
        assertEquals(1, state.cursor) // 当前是简体中文 ASS = 第 1 项
        state = state.move(m, DrawerColumn.Subtitle, +1)
        assertEquals(2, state.cursor)
        // 到底再按下：原地不动（不会掉到列外）。
        state = state.move(m, DrawerColumn.Subtitle, +1)
        assertEquals(2, state.cursor)
        state = state.move(m, DrawerColumn.Subtitle, -1).move(m, DrawerColumn.Subtitle, -1)
        assertEquals(0, state.cursor)
        state = state.move(m, DrawerColumn.Subtitle, -1)
        assertEquals(0, state.cursor)
    }

    @Test
    fun confirmAfterMovingWritesTheCursorItemAndCollapses() {
        val m = model()
        var state = DrawerInteraction().open(m, DrawerColumn.Subtitle)
        state = state.move(m, DrawerColumn.Subtitle, +1) // → English SRT (position 2)
        val result = state.confirm(m, DrawerColumn.Subtitle)
        assertNull(result.state.expanded)
        assertEquals(DrawerColumn.Subtitle, result.pick?.column)
        assertEquals(2, result.pick?.position)

        // 写回之后当前值就是那一条。
        val picked = applyDrawerPick(DrawerSelection(0, -1, 0), DrawerColumn.Subtitle, 2, 2, 2, 2)
        val shown = buildDrawerModel(listOf(uhd, hd), 0, listOf(zh, en), picked.subtitle, listOf(aac, ac3), 0)
        assertEquals(subtitleValueOf(en), shown.subtitle.value)
    }

    @Test
    fun backCollapsesWithoutPicking() {
        val m = model()
        val open = DrawerInteraction().open(m, DrawerColumn.Audio)
        val closed = open.close()
        assertNull(closed.expanded)
        // 收起不产生写入：光标也回到初值，下次展开重新落在当前项上。
        assertEquals(0, closed.cursor)
    }

    @Test
    fun switchingColumnCollapsesTheOpenOne() {
        val m = model()
        val open = DrawerInteraction().open(m, DrawerColumn.Subtitle)
        assertEquals(DrawerColumn.Subtitle, open.expanded)
        // 左右换列 = 先 close() 再落到新列：屏幕上永远只有一份展开列表。
        assertNull(open.close().expanded)
        // 换到另一列之后按确定，展开的是新列。
        assertEquals(DrawerColumn.Audio, open.close().confirm(m, DrawerColumn.Audio).state.expanded)
    }

    @Test
    fun openingAnotherColumnReplacesThePreviousOne() {
        val m = model()
        val first = DrawerInteraction().open(m, DrawerColumn.Subtitle)
        val second = first.confirm(m, DrawerColumn.Audio).state
        // 上一列已经展开时按另一列的确定 = 换展开位（光标落在该列当前项），不会同时展开两列。
        assertEquals(DrawerColumn.Audio, second.expanded)
        assertEquals(0, second.cursor)
    }

    @Test
    fun openingAnEmptyColumnKeepsEverythingCollapsed() {
        val m = pendingDrawerModel("读取中…")
        listOf(DrawerColumn.Source, DrawerColumn.Subtitle, DrawerColumn.Audio).forEach { column ->
            val opened = DrawerInteraction().open(m, column)
            assertNull(opened.expanded)
        }
    }
}
