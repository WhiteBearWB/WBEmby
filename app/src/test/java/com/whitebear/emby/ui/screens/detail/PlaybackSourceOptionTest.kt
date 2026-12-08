package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「片源」那一列在抽屉里的文案：**只写名字，不挂「（当前）」后缀**。
 *
 * "哪个是当前"的信息在列头里已经有了（收起状态下列头显示的就是当前这一版的名字），
 * 展开后每一行再加后缀只会把名字顶宽、在多版本片子上被列宽截断。
 */
class PlaybackSourceOptionTest {

    private val uhd = MediaSourceDto(id = "s2", name = "4K HDR 10 HEVC")
    private val hd = MediaSourceDto(id = "s1", name = "1080p")

    @Test
    fun `the current source shows its plain name`() {
        // 片源列表顺序 = [4K, 1080p]：列头显示的是 sourceIndex 那一版的名字，没有后缀。
        assertEquals("4K HDR 10 HEVC", columnValue(listOf(uhd, hd), 0))
        assertEquals("1080p", columnValue(listOf(uhd, hd), 1))
    }

    @Test
    fun `no option row or column header carries the current suffix`() {
        val column = buildDrawerModel(listOf(uhd, hd), 1, emptyList(), -1, emptyList(), -1).source
        assertEquals(listOf("4K HDR 10 HEVC", "1080p"), column.options.map { it.label })
        assertTrue(column.options[1].current)
        column.options.forEach { assertFalse(it.label, it.label.contains("（当前）")) }
        assertFalse(column.value, column.value.contains("（当前）"))
    }

    @Test
    fun `a nameless source keeps the fallback label`() {
        val anonymous = MediaSourceDto(id = "s9")
        assertEquals("片源 s9", sourceLabel(anonymous))
        assertEquals("片源 s9", columnValue(listOf(anonymous), 0))
        // 连 id 都没有：兜底文案同样没有后缀。
        assertEquals("片源 默认", sourceLabel(MediaSourceDto()))
    }

    private fun columnValue(sources: List<MediaSourceDto>, sourceIndex: Int): String =
        buildDrawerModel(sources, sourceIndex, emptyList(), -1, emptyList(), -1).source.value
}
