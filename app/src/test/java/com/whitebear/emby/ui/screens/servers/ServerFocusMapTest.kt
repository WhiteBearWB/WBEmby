package com.whitebear.emby.ui.screens.servers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 服务器详情面板的焦点图契约（[panelBands] / [panelLinks]）：
 * 每一步方向键的落点都在这里被钉住，改图先改这里。
 */
class ServerFocusMapTest {

    private fun cell(kind: PanelSlotKind, row: Int = 0) = FocusTarget.Cell(PanelSlot(kind, row))

    private fun bands(backupLines: Int, retest: Boolean = true, fastest: Boolean = true) =
        panelBands(backupLines, retest, fastest)

    @Test
    fun mainLineOnlyPanelHasJustTheConnectButton() {
        val bands = bands(backupLines = 0, retest = false, fastest = false)
        assertEquals(
            listOf(
                listOf(PanelSlot(PanelSlotKind.Close)),
                listOf(PanelSlot(PanelSlotKind.LineRow, 0), PanelSlot(PanelSlotKind.Connect, 0)),
                listOf(
                    PanelSlot(PanelSlotKind.ChipHttp),
                    PanelSlot(PanelSlotKind.ChipHttps),
                    PanelSlot(PanelSlotKind.DirectOnly),
                ),
            ),
            bands,
        )
    }

    @Test
    fun backupRowsOnlyCarryTheMovesTheyCanPerform() {
        val bands = bands(backupLines = 3)
        // 第一条备用线路：不能上移（index 0），能下移，删除恒在。
        assertEquals(
            listOf(
                PanelSlot(PanelSlotKind.LineRow, 1),
                PanelSlot(PanelSlotKind.Connect, 1),
                PanelSlot(PanelSlotKind.MoveDown, 1),
                PanelSlot(PanelSlotKind.Delete, 1),
            ),
            bands[2],
        )
        // 最后一条备用线路：能上移，不能下移。
        assertEquals(
            listOf(
                PanelSlot(PanelSlotKind.LineRow, 3),
                PanelSlot(PanelSlotKind.Connect, 3),
                PanelSlot(PanelSlotKind.MoveUp, 3),
                PanelSlot(PanelSlotKind.Delete, 3),
            ),
            bands[4],
        )
    }

    @Test
    fun rightWalksRowThenConnectUpDownDelete() {
        val bands = bands(backupLines = 3)
        val row = PanelSlot(PanelSlotKind.LineRow, 2)
        val connect = PanelSlot(PanelSlotKind.Connect, 2)
        val moveUp = PanelSlot(PanelSlotKind.MoveUp, 2)
        val moveDown = PanelSlot(PanelSlotKind.MoveDown, 2)
        val delete = PanelSlot(PanelSlotKind.Delete, 2)

        assertEquals(cell(PanelSlotKind.Connect, 2), panelLinks(bands, row).right)
        assertEquals(cell(PanelSlotKind.MoveUp, 2), panelLinks(bands, connect).right)
        assertEquals(cell(PanelSlotKind.MoveDown, 2), panelLinks(bands, moveUp).right)
        assertEquals(cell(PanelSlotKind.Delete, 2), panelLinks(bands, moveDown).right)
        // 最后一个按钮再按右键停在原地。
        assertEquals(FocusTarget.Seal, panelLinks(bands, delete).right)
    }

    @Test
    fun leftWalksBackAndStopsOnTheRowItself() {
        val bands = bands(backupLines = 3)
        assertEquals(cell(PanelSlotKind.MoveDown, 2), panelLinks(bands, PanelSlot(PanelSlotKind.Delete, 2)).left)
        assertEquals(cell(PanelSlotKind.Connect, 2), panelLinks(bands, PanelSlot(PanelSlotKind.MoveUp, 2)).left)
        assertEquals(cell(PanelSlotKind.LineRow, 2), panelLinks(bands, PanelSlot(PanelSlotKind.Connect, 2)).left)
        // 行本身是最左一格：再按左键不出面板，也不掉到背后的服务器列表上。
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.LineRow, 2)).left)
    }

    @Test
    fun verticalKeepsTheSameButtonPosition() {
        val bands = bands(backupLines = 3)
        assertEquals(cell(PanelSlotKind.Connect, 2), panelLinks(bands, PanelSlot(PanelSlotKind.Connect, 1)).down)
        assertEquals(cell(PanelSlotKind.LineRow, 2), panelLinks(bands, PanelSlot(PanelSlotKind.LineRow, 1)).down)
        // 删除在每一行都有：上/下都落在删除上，不会因为行内按钮宽度不同而跑到「下移」。
        assertEquals(cell(PanelSlotKind.Delete, 2), panelLinks(bands, PanelSlot(PanelSlotKind.Delete, 1)).down)
        assertEquals(cell(PanelSlotKind.Delete, 1), panelLinks(bands, PanelSlot(PanelSlotKind.Delete, 2)).up)
    }

    @Test
    fun verticalFallsBackToTheNearestColumnWhenTheButtonIsMissing() {
        val bands = bands(backupLines = 3)
        // 第一条备用线路没有「上移」：从第 2 条的上移按上键，落到同一列号的「下移」。
        assertEquals(cell(PanelSlotKind.MoveDown, 1), panelLinks(bands, PanelSlot(PanelSlotKind.MoveUp, 2)).up)
        // 上一行没有这个按钮位时按列号夹到末位：第 1 行的「删除」按上键落到主线路的「连接」。
        assertEquals(cell(PanelSlotKind.Connect, 0), panelLinks(bands, PanelSlot(PanelSlotKind.Delete, 1)).up)
        // 第一行再往上就是顶部那一带（只有「关闭」）。
        assertEquals(cell(PanelSlotKind.Close), panelLinks(bands, PanelSlot(PanelSlotKind.LineRow, 0)).up)
        assertEquals(cell(PanelSlotKind.LineRow, 0), panelLinks(bands, PanelSlot(PanelSlotKind.Close)).down)
    }

    @Test
    fun lastRowDropsIntoTheActionBar() {
        val bands = bands(backupLines = 3)
        assertEquals(cell(PanelSlotKind.Fastest), panelLinks(bands, PanelSlot(PanelSlotKind.Connect, 3)).down)
        assertEquals(
            cell(PanelSlotKind.LineRow, 3),
            panelLinks(bands, PanelSlot(PanelSlotKind.Retest)).up,
        )
        assertEquals(
            cell(PanelSlotKind.Connect, 3),
            panelLinks(bands, PanelSlot(PanelSlotKind.Fastest)).up,
        )
    }

    @Test
    fun disabledActionBarIsSkippedEntirely() {
        val bands = bands(backupLines = 0, retest = false, fastest = false)
        assertEquals(3, bands.size)
        // 测速中 && 没有最快线路：这一带不存在，按下键直接进表单第一行。
        assertEquals(cell(PanelSlotKind.ChipHttps), panelLinks(bands, PanelSlot(PanelSlotKind.Connect, 0)).down)
    }

    @Test
    fun panelEdgesSealSoFocusCannotLeakBehindThePanel() {
        val bands = bands(backupLines = 3)
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.Close)).up)
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.Close)).left)
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.Close)).right)
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.ChipHttp)).left)
        assertEquals(FocusTarget.Seal, panelLinks(bands, PanelSlot(PanelSlotKind.DirectOnly)).right)
    }

    @Test
    fun lastBandHandsOffToTheDefaultSearch() {
        val bands = bands(backupLines = 3)
        assertEquals(FocusTarget.Open, panelLinks(bands, PanelSlot(PanelSlotKind.ChipHttp)).down)
        assertEquals(FocusTarget.Open, panelLinks(bands, PanelSlot(PanelSlotKind.DirectOnly)).down)
    }

    @Test
    fun unknownSlotKeepsDefaultSearch() {
        // 图里没有的槽位（这一行没有上移按钮）不吃方向键：保持默认二维搜索。
        val links = panelLinks(bands(backupLines = 0), PanelSlot(PanelSlotKind.MoveUp, 1))
        assertEquals(FocusTarget.Open, links.left)
        assertEquals(FocusTarget.Open, links.down)
    }

    @Test
    fun mainLineConnectIsTheLastCellOfItsRow() {
        // 主线路没有上移 / 下移 / 删除：右键走到「连接」就到头了。
        val bands = bands(backupLines = 0)
        val connect = PanelSlot(PanelSlotKind.Connect, 0)
        assertEquals(cell(PanelSlotKind.Connect, 0), panelLinks(bands, PanelSlot(PanelSlotKind.LineRow, 0)).right)
        assertEquals(FocusTarget.Seal, panelLinks(bands, connect).right)
    }

    @Test
    fun everyDirectionPointsAtACellThatExists() {
        // 死角兜底：任何一格的落点要么是图里真实存在的格，要么是「原地」/「交给默认搜索」，
        // 不会指向一个没上电的 requester（那种就是"按了没反应"）。
        for (backupLines in 0..3) {
            val bands = bands(backupLines)
            val all = bands.flatten().toSet()
            for (slot in all) {
                val links = panelLinks(bands, slot)
                for (target in listOf(links.left, links.right, links.up, links.down)) {
                    if (target is FocusTarget.Cell) {
                        assertTrue("$slot -> $target 不在图里", target.slot in all)
                    }
                }
            }
        }
    }

    // ---- 卡片图（ServerCard：卡片 → 线路 → 移除）----

    @Test
    fun cardRightEntersTheLinesButtonAndLeftComesBack() {
        assertEquals(FocusTarget.Cell(CardSlot.Lines), cardLinks(CardSlot.Card).right)
        assertEquals(FocusTarget.Cell(CardSlot.Card), cardLinks(CardSlot.Lines).left)
    }

    @Test
    fun cardChainWalksLinesThenRemoveAndStopsOnTheLastButton() {
        assertEquals(FocusTarget.Cell(CardSlot.Remove), cardLinks(CardSlot.Lines).right)
        assertEquals(FocusTarget.Cell(CardSlot.Lines), cardLinks(CardSlot.Remove).left)
        // 「移除」是链上最后一格：再按右键停在原地。
        assertEquals(FocusTarget.Seal, cardLinks(CardSlot.Remove).right)
    }

    @Test
    fun cardInnerButtonsNeverLeaveTheirOwnCardVertically() {
        // 卡片内的按钮上下键先回到卡片本身：不会跳进相邻卡片的按钮里。
        assertEquals(FocusTarget.Cell(CardSlot.Card), cardLinks(CardSlot.Lines).up)
        assertEquals(FocusTarget.Cell(CardSlot.Card), cardLinks(CardSlot.Lines).down)
        assertEquals(FocusTarget.Cell(CardSlot.Card), cardLinks(CardSlot.Remove).up)
        assertEquals(FocusTarget.Cell(CardSlot.Card), cardLinks(CardSlot.Remove).down)
        // 卡片之间的上下切换交回默认二维搜索（整行卡片就是最贴近的目标）。
        assertEquals(FocusTarget.Open, cardLinks(CardSlot.Card).up)
        assertEquals(FocusTarget.Open, cardLinks(CardSlot.Card).down)
    }

    @Test
    fun cardLeftEdgeSeals() {
        assertEquals(FocusTarget.Seal, cardLinks(CardSlot.Card).left)
    }
}
