package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页纵向区块顺序的契约（用户要求：把集选项挪到季选项上面）。
 *
 * 区块下标就是 DetailScreen 里 LazyColumn 的 item 下标：焦点上下相邻关系、滚动贴合、「回顶」
 * 全都按它算，所以"集列表在季列表之前、演员在相关影片之前"可以直接钉在这几个常量上。
 * 这些 item 恒定存在（不适用时高度为 0），下标因此不会随条目类型 / 有没有季 / 有没有演员漂移。
 */
class DetailBlockOrderTest {

    private val blocks = listOf(
        HeadIndex,
        NowPlayingIndex,
        ActionsIndex,
        OptionsIndex,
        EpisodesIndex,
        SeasonsIndex,
        PeopleIndex,
        SimilarIndex,
    )

    @Test
    fun `blocks are laid out top to bottom without gaps or drift`() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), blocks)
    }

    @Test
    fun `the episode list sits above the season list`() {
        assertTrue("集列表必须在季列表上面", EpisodesIndex < SeasonsIndex)
        assertEquals("季列表紧贴在集列表下面", EpisodesIndex + 1, SeasonsIndex)
        // 集选项上移不等于挪到抽屉上面：抽屉仍然在两者之上。
        assertTrue("三列抽屉仍在剧集列表上面", OptionsIndex < EpisodesIndex)
    }

    @Test
    fun `the cast row comes before the similar row`() {
        assertTrue("演员在「你可能还喜欢」上面", PeopleIndex < SimilarIndex)
    }
}
