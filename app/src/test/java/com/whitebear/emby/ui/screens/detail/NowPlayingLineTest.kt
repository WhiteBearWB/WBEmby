package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页「当前集」那一行的文案契约。
 *
 * 真机 bug：`Name` 本身就是集号时，老代码把集号写了两遍（`第 24 集 · 第 24 集`）。
 * 这里按集号的每一种形态各钉一条，另外钉住真剧名 / 空名 / 有季号 / 退化输入。
 */
class NowPlayingLineTest {

    // ---- 1. 名字就是集号 → 只写一次 ----

    @Test
    fun chineseEpisodeNameWithoutSpacesIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "第24集"))
    }

    @Test
    fun chineseEpisodeNameWithSpacesIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "第 24 集"))
    }

    @Test
    fun latinEpisodeNameEIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "E24"))
    }

    @Test
    fun latinEpisodeNameEpIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "EP24"))
    }

    @Test
    fun bareNumberEpisodeNameIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "24"))
    }

    @Test
    fun japaneseEpisodeNameIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "第24話"))
    }

    @Test
    fun simplifiedChineseEpisodeNameIsNotRepeated() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "第24话"))
    }

    @Test
    fun lowercaseAndPaddingStillCountAsEpisodeNumber() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, "  ep 24  "))
    }

    // ---- 2. 真剧名 / 空名 ----

    @Test
    fun realTitleIsAppendedOnce() {
        assertEquals("第 24 集 · 密室逃脱", nowPlayingLine(null, 24, "密室逃脱"))
    }

    @Test
    fun blankNameShowsOnlyEpisode() {
        assertEquals("第 24 集", nowPlayingLine(null, 24, ""))
        assertEquals("第 24 集", nowPlayingLine(null, 24, "   "))
        assertEquals("第 24 集", nowPlayingLine(null, 24, null))
    }

    @Test
    fun explicitPrefixPlusTitleKeepsOnlyTheTitle() {
        assertEquals("第 24 集 · 密室逃脱", nowPlayingLine(null, 24, "第24集 密室逃脱"))
        assertEquals("第 24 集 · 密室逃脱", nowPlayingLine(null, 24, "E24：密室逃脱"))
    }

    @Test
    fun bareNumberPrefixIsNotStrippedSoRealTitlesStayIntact() {
        // 「24 小时」是真剧名：裸数字不做前缀剥离，否则名字会被砍成「小时」。
        assertEquals("第 24 集 · 24 小时", nowPlayingLine(null, 24, "24 小时"))
    }

    // ---- 3. 有季号 → S01E24 ----

    @Test
    fun seasonNumberSwitchesToSxxExx() {
        assertEquals("S01E24 · 密室逃脱", nowPlayingLine(1, 24, "密室逃脱"))
    }

    @Test
    fun seasonNumberWithEpisodeNumberNameShowsOnlyTheCode() {
        assertEquals("S01E24", nowPlayingLine(1, 24, "第24集"))
        assertEquals("S01E24", nowPlayingLine(1, 24, null))
    }

    @Test
    fun seasonZeroIsSpecialsAndStillNumbered() {
        assertEquals("S00E03", nowPlayingLine(0, 3, ""))
    }

    @Test
    fun twoDigitPadding() {
        assertEquals("S12E03 · 终章", nowPlayingLine(12, 3, "终章"))
    }

    // ---- 4. 退化输入 ----

    @Test
    fun noEpisodeNumberFallsBackToRawName() {
        assertEquals("第24集", nowPlayingLine(null, 0, "第24集"))
        assertEquals("密室逃脱", nowPlayingLine(null, null, "密室逃脱"))
    }

    @Test
    fun nothingToShowReturnsNull() {
        assertNull(nowPlayingLine(null, 0, null))
        assertNull(nowPlayingLine(null, 0, "  "))
        assertNull(nowPlayingLine(1, -1, ""))
    }

    @Test
    fun negativeSeasonIsTreatedAsUnknown() {
        assertEquals("第 24 集 · 密室逃脱", nowPlayingLine(-1, 24, "密室逃脱"))
    }

    // ---- 5. 判据本身 ----

    @Test
    fun looksLikeEpisodeNumberCoversEveryReportedForm() {
        listOf("第24集", "第 24 集", "E24", "EP24", "24", "第24話", "第24话").forEach {
            assertTrue(it, looksLikeEpisodeNumber(it))
        }
        listOf("密室逃脱", "24 小时", "第24集 密室逃脱", "", "E", "第集").forEach {
            assertFalse(it, looksLikeEpisodeNumber(it))
        }
    }
}
