package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 面板分段顺序：**字幕、音轨在最上面**，播放微调的动作行排在它们下面。
 *
 * 需求原文（用户）：「把字幕和音轨选项放到最上面」。这条在真机上不容易被看出错：顺序换一下，
 * 面板照样能打开、能滚动、能选 —— 错的是"用户要找的那一行在不在第一屏"。所以 [mainRowOutline]
 * （面板真正画出来的那一份行序，而不是一句常量表）必须钉住：
 *
 *   轨道（字幕 → 音轨）→ 播放微调（倍速 / 步长 / 缩放 / 延迟 / 打点 / ASS …）
 *
 * ⚠ [TrackPanelLayout.mainSections] 与 [TrackPanelLayout.TITLE] 仍是改动前的顺序（那两行不在本次
 * 改动的白名单里）。面板已经**不再拿它们当绘制依据**，最后一条测试就是防止有人又把绘制接回去；
 * 把它们一起翻过来是后续的一行改动。
 */
class TrackPanelLayoutTest {

    @Test
    fun `subtitles and audio are drawn above the tuning actions`() {
        val outline = mainRowOutline(
            actions = listOf(action("倍速"), action("快进步长"), action("画面缩放")),
            subtitleSummary = "关闭字幕",
            audioSummary = "English AAC stereo",
        )
        assertEquals(
            listOf(
                "#" + TrackPanelLayout.SECTION_TRACKS,
                TrackPanelLayout.SECTION_SUBTITLE,
                TrackPanelLayout.SECTION_AUDIO,
                "#" + TrackPanelLayout.SECTION_TUNING,
                "倍速",
                "快进步长",
                "画面缩放",
            ),
            outline,
        )
        // 两段标题各在自己那一段的头上，且"字幕 / 音轨"这两行确实排在"播放微调"标题之前。
        assertEquals(0, outline.indexOf("#" + TrackPanelLayout.SECTION_TRACKS))
        assertTrue(
            "字幕与音轨必须排在播放微调那一段之前：" + outline,
            outline.indexOf(TrackPanelLayout.SECTION_SUBTITLE) <
                outline.indexOf("#" + TrackPanelLayout.SECTION_TUNING),
        )
        assertTrue(
            "音轨要排在字幕之后：" + outline,
            outline.indexOf(TrackPanelLayout.SECTION_SUBTITLE) <
                outline.indexOf(TrackPanelLayout.SECTION_AUDIO),
        )
    }

    @Test
    fun `no audio track means no audio row`() {
        assertEquals(
            listOf(
                "#" + TrackPanelLayout.SECTION_TRACKS,
                TrackPanelLayout.SECTION_SUBTITLE,
                "#" + TrackPanelLayout.SECTION_TUNING,
                "倍速",
            ),
            mainRowOutline(listOf(action("倍速")), subtitleSummary = "无字幕轨", audioSummary = null),
        )
    }

    @Test
    fun `subtitles and audio live in their own pages`() {
        assertEquals("字幕", TrackPanelLayout.pageTitle(subtitles = true))
        assertEquals("音轨", TrackPanelLayout.pageTitle(subtitles = false))
        // 二级页的标题就是那一段的名字，主面板里那两行折叠入口用的也是同一对常量。
        assertEquals(TrackPanelLayout.SECTION_SUBTITLE, TrackPanelLayout.pageTitle(subtitles = true))
        assertEquals(TrackPanelLayout.SECTION_AUDIO, TrackPanelLayout.pageTitle(subtitles = false))
        // 折叠入口的两行 + 字幕页第一行（「关闭字幕」）都是稳定文案，测试里直接钉住。
        assertEquals("关闭字幕", TrackPanelLayout.SUBTITLE_OFF)
        assertEquals("无字幕轨", TrackPanelLayout.NO_SUBTITLE_TRACKS)
        assertEquals("无音轨", TrackPanelLayout.NO_AUDIO_TRACKS)
    }

    @Test
    fun `the drawn order never comes from the stale section list`() {
        // mainSections() 还写着改动前的顺序：面板一旦拿它当绘制依据，"改顺序"就会变成
        // 改一处、另一处仍是旧的。绘制顺序的唯一来源是 mainRows（见 mainRowOutline）。
        val source = readSource(SHEET)
        assertFalse(
            "面板不能再调用 mainSections()：" + foundLines(source) { it.contains("mainSections(") },
            source.contains("mainSections("),
        )
        assertTrue("面板的行序必须由 mainRows 产出", source.contains("private fun mainRows("))
    }

    // ============================================================ 小工具

    private fun action(label: String): SheetAction = SheetAction(label = label, detail = "1.0x", choose = { null })

    private fun foundLines(source: String, predicate: (String) -> Boolean): String =
        source.lines().filter(predicate).joinToString(" | ") { it.trim() }

    private fun readSource(relativePath: String): String {
        for (root in repositoryRoots()) {
            val file = File(root, relativePath)
            if (file.isFile) return file.readText()
        }
        throw AssertionError("找不到 " + relativePath + "；工作目录=" + File(".").absolutePath)
    }

    /** 单元测试的工作目录可能是模块目录（app/），也可能是仓库根 —— 往上找 `app/src/main/java`。 */
    private fun repositoryRoots(): List<File> {
        val starts = linkedSetOf(File(".").absoluteFile, File(System.getProperty("user.dir") ?: ".").absoluteFile)
        val roots = LinkedHashSet<File>()
        for (start in starts) {
            var dir: File? = start
            var depth = 0
            while (dir != null && depth < 8) {
                if (File(dir, "app/src/main/java").isDirectory) roots.add(dir)
                dir = dir.parentFile
                depth++
            }
        }
        return roots.toList()
    }

    private companion object {
        const val SHEET = "app/src/main/java/com/whitebear/emby/ui/screens/player/TracksSheet.kt"
    }
}
