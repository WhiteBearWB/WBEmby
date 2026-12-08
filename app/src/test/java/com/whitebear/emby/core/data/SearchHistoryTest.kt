package com.whitebear.emby.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 搜索历史（C3）的契约：去重（忽略大小写与首尾空白）、最新在前、最多 20 条、可单删可清空，
 * 并且换一个进程还读得回来。页面上的顺序就是这里的顺序，别再在 UI 里排一次。
 */
class SearchHistoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun newestQueryGoesFirstAndDeduplicates() {
        var terms = pushSearchHistory(emptyList(), "三体")
        terms = pushSearchHistory(terms, "沙丘")
        terms = pushSearchHistory(terms, "三体")
        assertEquals(listOf("三体", "沙丘"), terms)
    }

    @Test
    fun sameQueryDifferentCaseOrSpacingCountsOnce() {
        var terms = pushSearchHistory(emptyList(), "Avatar")
        terms = pushSearchHistory(terms, "  avatar ")
        // 留下的写法是"最新那次"的，位置也在最前。
        assertEquals(listOf("avatar"), terms)
    }

    @Test
    fun historyIsCappedAtTwentyNewestFirst() {
        var terms = emptyList<String>()
        for (index in 1..25) terms = pushSearchHistory(terms, "q" + index)
        assertEquals(SEARCH_HISTORY_MAX, terms.size)
        assertEquals("q25", terms.first())
        assertEquals("q6", terms.last())
    }

    @Test
    fun blankQueryIsNotRecorded() {
        assertEquals(listOf("a"), pushSearchHistory(listOf("a"), "   "))
        assertEquals(emptyList<String>(), pushSearchHistory(emptyList(), ""))
    }

    @Test
    fun deletingOneEntryRemovesEverySpellingOfIt() {
        assertEquals(listOf("b"), removeSearchHistoryEntry(listOf("A", "b"), "a"))
        assertEquals(emptyList<String>(), removeSearchHistoryEntry(listOf("A"), "a"))
    }

    @Test
    fun decodeRejectsForeignOrBrokenFiles() {
        assertEquals(listOf("x", "y"), decodeSearchHistory(encodeSearchHistory(listOf("x", "y"))))
        assertEquals(emptyList<String>(), decodeSearchHistory(""))
        assertEquals(emptyList<String>(), decodeSearchHistory("not json"))
        assertEquals(emptyList<String>(), decodeSearchHistory("{\"version\":7,\"terms\":[\"x\"]}"))
    }

    @Test
    fun historySurvivesARestartThroughTheFile() {
        val dir = tmp.newFolder()
        val file = searchHistoryFile(dir)
        assertEquals(emptyList<String>(), readSearchHistory(file))

        assertTrue(writeSearchHistory(file, listOf("三体", "沙丘")))
        assertEquals(listOf("三体", "沙丘"), readSearchHistory(file))

        // 清空：盘上也要是空的（下次启动不把旧历史又拉回来）。
        assertTrue(writeSearchHistory(file, emptyList()))
        assertEquals(emptyList<String>(), readSearchHistory(file))
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test
    fun oversizedHistoryFileIsIgnored() {
        val file = searchHistoryFile(tmp.newFolder())
        file.writeText("x".repeat(SEARCH_HISTORY_MAX_BYTES + 1))
        assertEquals(emptyList<String>(), readSearchHistory(file))
    }

    @Test
    fun processCacheKeepsWhatWasJustRecorded() {
        // 页面离开组合再进来时读的是这份进程内快照：刚记的那条不必等落盘就能看到。
        SearchHistoryCache.replace(listOf("刚搜的"))
        assertEquals(listOf("刚搜的"), SearchHistoryCache.snapshot(null))
        SearchHistoryCache.replace(emptyList())
        assertEquals(emptyList<String>(), SearchHistoryCache.snapshot(null))
    }
}
