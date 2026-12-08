package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「焦点只移动、按 OK 才选中、同一集再按一次才播放」的判定：全部落在纯函数上，
 * 于是"焦点移动会不会偷偷选中""第一次 OK 会不会冒出播放请求"不用真机去数播放器开了几次。
 */
class EpisodePendingTest {

    private val uhd = MediaSourceDto(id = "s2", name = "4K HDR 10 HEVC")
    private val hd = MediaSourceDto(id = "s1", name = "1080p")
    private val season1 = "season1"
    private val season2 = "season2"

    // ------------------------------------------------ 1. 焦点变化不产生选中态

    @Test
    fun `focusing an episode never selects it`() {
        assertNull("焦点落到某一集不等于选中它（要按 OK 才选中）", episodePendingOnFocus(null, "ep3"))
    }

    @Test
    fun `any focus change returns the previous selection unchanged`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        // 焦点在别的集 / 回到原集 / 离开集列表 —— 三种情况都必须原样返回，一个字节都不改。
        listOf("ep1", "ep2", "ep3", "ep4", null).forEach { focused ->
            assertSame(
                "焦点移到 " + focused + " 之后选中态必须还是 ep3",
                selected,
                episodePendingOnFocus(selected, focused),
            )
        }
    }

    @Test
    fun `moving focus around the row produces neither a selection nor a play intent`() {
        var selected: EpisodePending? = null
        listOf("ep1", "ep2", "ep3", "ep2").forEach { id -> selected = episodePendingOnFocus(selected, id) }
        // 焦点来回移动一次选中都不产生（选中只可能来自 episodePressOnOk），自然也没有 play。
        assertNull(selected)
    }

    // ------------------------------------------------ 2. 按 OK 才选中；同一集第二次 OK 才播放

    @Test
    fun `the first ok selects the episode and plays nothing`() {
        val first = episodePressOnOk(null, "ep3", season1)
        assertFalse("第一次按 OK 绝不能开播", first.play)
        assertEquals("ep3", first.pending.itemId)
        assertEquals("选中态记住它属于哪一季", season1, first.pending.seasonId)
    }

    @Test
    fun `a second ok on the same episode plays it`() {
        val first = episodePressOnOk(null, "ep3", season1)
        val second = episodePressOnOk(first.pending, "ep3", season1)
        assertTrue("同一集上的第二次 OK 才开播", second.play)
        assertEquals("ep3", second.pending.itemId)
        assertSame("开播不改变选中态", first.pending, second.pending)
    }

    @Test
    fun `ok on another episode selects it instead of playing`() {
        val first = episodePressOnOk(null, "ep3", season1)
        val other = episodePressOnOk(first.pending, "ep4", season1)
        assertFalse("换一集按 OK 只是改选，不能播错", other.play)
        assertEquals("ep4", other.pending.itemId)
        // 再回到 ep4 上按一次 OK 才是开播。
        assertTrue(episodePressOnOk(other.pending, "ep4", season1).play)
    }

    @Test
    fun `focus moving to another episode keeps the selected one`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        // 焦点移到 ep4 再移回 ep3：选中的一直是 ep3，所以这一次 OK 是开播（不是改选 ep4）。
        val afterWander = episodePendingOnFocus(episodePendingOnFocus(selected, "ep4"), "ep3")
        assertSame(selected, afterWander)
        assertTrue(episodePressOnOk(afterWander, "ep3", season1).play)
    }

    // ------------------------------------------------ 3. 焦点离开集列表：选中态与抽屉归属保持

    @Test
    fun `leaving the episode list keeps the selection`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        assertSame("焦点去抽屉 / 按钮行，选中态保留", selected, episodePendingOnFocus(selected, null))
    }

    @Test
    fun `the drawer keeps the selected episode no matter where focus is`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        // 归属只看"有没有选中集"：焦点在集列表、在抽屉、在按钮行，结果都是同一集。
        assertEquals("ep3", drawerOwnerItemId(selected, "nextup"))
        // 没有选中集（电影 / 还没按过 OK）才回落到主按钮目标。
        assertEquals("nextup", drawerOwnerItemId(null, "nextup"))
        assertNull(drawerOwnerItemId(null, null))
    }

    @Test
    fun `the source column shows the selected episode version`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        val owner = drawerOwnerItemId(selected, "nextup")
        val view = drawerSourceView(owner, selected.itemId, listOf(uhd, hd), DrawerSelection(source = 1))
        assertEquals("ep3", view.itemId)
        assertEquals(2, view.sourceCount)
        assertEquals("1080p", view.label)
        assertTrue("这一份数据是选中集的", view.pending)
    }

    // ------------------------------------------------ 4. 换季清空

    @Test
    fun `changing season clears the selection`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        assertSame("同一季里选中态保留", selected, episodePendingAfterSeasonChange(selected, season1))
        assertNull("换季清空，切回来不会自己复活", episodePendingAfterSeasonChange(selected, season2))
        assertNull(episodePendingAfterSeasonChange(null, season1))
    }

    // ------------------------------------------------ 抽屉片源列的其余展示决策

    @Test
    fun `before the episode playback info arrives the source column says it is loading`() {
        val view = drawerSourceView("ep3", "ep3", sources = null, selection = DrawerSelection())
        assertEquals("ep3", view.itemId)
        assertEquals(0, view.sourceCount)
        assertEquals(DRAWER_SOURCE_LOADING, view.label)
        assertTrue(view.pending)
    }

    @Test
    fun `an episode without any source says so instead of pretending to load`() {
        val view = drawerSourceView("ep3", "ep3", emptyList(), DrawerSelection())
        assertEquals(DRAWER_NO_SOURCE, view.label)
        assertEquals(0, view.sourceCount)
    }

    @Test
    fun `only the selected episode is drawn as selected`() {
        val selected = EpisodePending("ep3", season1)
        assertTrue(isEpisodePending("ep3", selected))
        assertFalse(isEpisodePending("ep4", selected))
        assertFalse(isEpisodePending("ep3", null))
    }

    // ------------------------------------------------ 大按钮与日志文案

    @Test
    fun `the big button names the selected episode`() {
        assertEquals("播放第 3 集", pendingPlayButtonLabel(3))
        // 集号缺失时退回中性文案，不显示"播放第 0 集"。
        assertEquals("播放", pendingPlayButtonLabel(null))
        assertEquals("播放", pendingPlayButtonLabel(0))
    }

    @Test
    fun `the same item id flows from the ok press to the drawer to the play log`() {
        val selected = episodePressOnOk(null, "ep3", season1).pending
        val owner = drawerOwnerItemId(selected, "nextup")!!
        val line = episodePendingLogLine(owner, 2, "1080p", "抽屉")
        assertTrue(line, line.contains("itemId=ep3"))
        assertTrue(line, line.contains("sources=2"))
        assertTrue(line, line.contains("片源=1080p"))
        assertTrue(line, line.contains("来源=抽屉"))
        // 开播日志写的是同一个 itemId —— 抽屉选的那一版和开播那一集对得上号。
        assertEquals("剧集开播：itemId=ep3 片源=1080p", episodePlayLogLine(owner, "1080p"))
    }

    @Test
    fun `the play log prefers a real source name over ids and placeholders`() {
        assertEquals("1080p", playSourceLabel("1080p", "s1"))
        assertEquals("s1", playSourceLabel(null, "s1"))
        assertEquals("默认", playSourceLabel(null, null))
        // 抽屉占位文案不是片源名，不能进日志。
        assertEquals("s1", playSourceLabel(DRAWER_SOURCE_LOADING, "s1"))
        assertEquals("默认", playSourceLabel(DRAWER_NO_SOURCE, null))
    }

    // ------------------------------------------------ 片源缓存

    @Test
    fun `sources are cached per item id so a selection change does not refetch`() {
        PlaybackSourceCache.clear()
        val sources = listOf(uhd, hd)
        assertNull(PlaybackSourceCache.get("ep3"))
        PlaybackSourceCache.put("ep3", sources)
        assertSame(sources, PlaybackSourceCache.get("ep3"))
        assertNull("另一集是另一份数据", PlaybackSourceCache.get("ep4"))
        PlaybackSourceCache.clear()
        assertNull(PlaybackSourceCache.get("ep3"))
    }
}
