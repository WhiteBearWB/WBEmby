package com.whitebear.emby.ui.screens.servers

/**
 * 服务器页的焦点图（纯 Kotlin，不依赖 Compose —— 单测可以直接断言每一格的落点）。
 *
 * 两张图，一套落点模型（[FocusLinks] + [FocusTarget]）：
 *
 *  - 卡片图（[cardLinks] / [CardSlot]）：卡片 → 线路 → 移除，左键原路退回。
 *    卡片自身是焦点节点、两颗按钮又在它的子树里，二维几何搜索进不去，所以这条链是显式串的。
 *    卡片里两个按钮的上下键都先回到卡片本身 —— 所以上下键不会跳进相邻卡片的按钮里；
 *    卡片之间的上下切换交回默认二维搜索（[FocusTarget.Open]），那是 LazyColumn 最擅长的一段。
 *
 *  - 面板图（[panelLinks] / [panelBands] / [PanelSlot]）：按「带」排。每带是一条横链，左右在带内走；
 *    上下跨带时 **先按同一个按钮位匹配**，那一行没有这个按钮才按列号夹到该带最近的格子 ——
 *    所以「连接 / 上移 / 下移 / 删除」宽度不同也不会跳列。
 *
 *    「带」的顺序就是屏幕上的顺序：
 *     - 0        关闭
 *     - 1..m+1   每条线路一行：[行本身, 连接, (上移), (下移), (删除)]，m = 备用线路条数
 *     - m+2      重新测速 / 用最快线路连接（两颗都禁用时这一带根本不出现，纵向直接跳过）
 *     - m+3      新增线路表单第一行：http / https / 仅直连
 *
 *    表单里的输入框保持默认几何搜索（与全站一致），所以最后一带的「下」是 [FocusTarget.Open]。
 *
 * 「停在原地」一律是 [FocusTarget.Seal]：调用点把它换成**当前节点自己的** FocusRequester，
 * 而不是 FocusRequester.Cancel —— Cancel 只是把方向键丢掉，焦点留在原地但方向事件继续往上传，
 * 父容器（列表 / 滚动）还会再处理一次，表现为"按了没反应"甚至焦点跑到遮罩背后。
 */

/** 焦点图里的一个格子。卡片与面板各有一套格位，但共用同一套落点类型。 */
internal sealed interface FocusSlot

/** 面板里的一种可聚焦位置。线路相关的槽位带行号：0 = 主线路，1.. = 备用线路。 */
internal data class PanelSlot(val kind: PanelSlotKind, val row: Int = 0) : FocusSlot

internal enum class PanelSlotKind {
    Close,
    LineRow,
    Connect,
    MoveUp,
    MoveDown,
    Delete,
    Retest,
    Fastest,
    ChipHttp,
    ChipHttps,
    DirectOnly,
}

/** 一张服务器卡片内的三个格位。 */
internal enum class CardSlot : FocusSlot {
    Card,
    Lines,
    Remove,
}

/** 一个方向上的落点。 */
internal sealed class FocusTarget {
    /** 落到另一个槽位。 */
    data class Cell(val slot: FocusSlot) : FocusTarget()

    /**
     * 停在原地：由调用点换成当前节点自己的 FocusRequester（[FocusLinks] 的说明里写了为什么不用 Cancel）。
     *
     * 不钉住的话，二维搜索会顺着几何找到**面板背后的服务器列表卡**（设置面板 panelFocus 的
     * 注释里记的是同一个现象）：焦点跑到遮罩后面，用户看到的就是"按了没反应"。
     */
    object Seal : FocusTarget()

    /** 模型不管这一段：交给默认的二维搜索（卡片之间上下切换、表单里的输入框）。 */
    object Open : FocusTarget()
}

/** 一个格位的四向落点。 */
internal data class FocusLinks(
    val left: FocusTarget,
    val right: FocusTarget,
    val up: FocusTarget,
    val down: FocusTarget,
)

/**
 * 卡片图：一张卡片内的横链。
 *
 * - 卡片：「右」进「线路」；上下交给列表（默认二维搜索）在卡片之间切换。
 * - 线路：「左」回卡片，「右」进「移除」，上下先回卡片。
 * - 移除：「左」回「线路」，再按右键停在原地（[FocusTarget.Seal]）。
 */
internal fun cardLinks(slot: CardSlot): FocusLinks = when (slot) {
    CardSlot.Card -> FocusLinks(
        left = FocusTarget.Seal,
        right = FocusTarget.Cell(CardSlot.Lines),
        up = FocusTarget.Open,
        down = FocusTarget.Open,
    )

    CardSlot.Lines -> FocusLinks(
        left = FocusTarget.Cell(CardSlot.Card),
        right = FocusTarget.Cell(CardSlot.Remove),
        up = FocusTarget.Cell(CardSlot.Card),
        down = FocusTarget.Cell(CardSlot.Card),
    )

    CardSlot.Remove -> FocusLinks(
        left = FocusTarget.Cell(CardSlot.Lines),
        right = FocusTarget.Seal,
        up = FocusTarget.Cell(CardSlot.Card),
        down = FocusTarget.Cell(CardSlot.Card),
    )
}

/**
 * 把面板排成带（顺序 = 屏幕从上到下）。
 *
 * @param backupLines 备用线路条数（主线路不算），决定 1..m+1 这几带的形状
 * @param retestEnabled 「重新测速」当前可聚焦（测速中它是禁用的，不是焦点停靠点）
 * @param fastestEnabled 「用最快线路连接」当前可聚焦
 */
internal fun panelBands(
    backupLines: Int,
    retestEnabled: Boolean,
    fastestEnabled: Boolean,
): List<List<PanelSlot>> {
    val bands = mutableListOf<List<PanelSlot>>()
    bands += listOf(PanelSlot(PanelSlotKind.Close))
    for (row in 0..backupLines) {
        val cells = mutableListOf(
            PanelSlot(PanelSlotKind.LineRow, row),
            PanelSlot(PanelSlotKind.Connect, row),
        )
        // 与那两个 FocusableButton 的 enabled 同源：只有第 2 条起的备用线路能上移，
        // 能下移的到倒数第二条为止（最后一条下移禁用）。
        if (row >= 2) cells += PanelSlot(PanelSlotKind.MoveUp, row)
        if (row in 1 until backupLines) cells += PanelSlot(PanelSlotKind.MoveDown, row)
        if (row >= 1) cells += PanelSlot(PanelSlotKind.Delete, row)
        bands += cells
    }
    val bar = mutableListOf<PanelSlot>()
    if (retestEnabled) bar += PanelSlot(PanelSlotKind.Retest)
    if (fastestEnabled) bar += PanelSlot(PanelSlotKind.Fastest)
    if (bar.isNotEmpty()) bands += bar
    bands += listOf(
        PanelSlot(PanelSlotKind.ChipHttp),
        PanelSlot(PanelSlotKind.ChipHttps),
        PanelSlot(PanelSlotKind.DirectOnly),
    )
    return bands
}

/** 一个槽位的四向落点；不在图里的槽位恒为 [FocusTarget.Open]（保持默认搜索）。 */
internal fun panelLinks(bands: List<List<PanelSlot>>, slot: PanelSlot): FocusLinks {
    val bandIndex = bands.indexOfFirst { slot in it }
    if (bandIndex < 0) {
        return FocusLinks(FocusTarget.Open, FocusTarget.Open, FocusTarget.Open, FocusTarget.Open)
    }
    val band = bands[bandIndex]
    val column = band.indexOf(slot)
    return FocusLinks(
        left = if (column > 0) FocusTarget.Cell(band[column - 1]) else FocusTarget.Seal,
        right = if (column < band.lastIndex) FocusTarget.Cell(band[column + 1]) else FocusTarget.Seal,
        up = columnTarget(bands, bandIndex, column, -1),
        down = if (bandIndex == bands.lastIndex) {
            FocusTarget.Open
        } else {
            columnTarget(bands, bandIndex, column, 1)
        },
    )
}

/**
 * 跨带：同一按钮位优先；目标带没有这个按钮（例如上一行是第一条备用线路，没有「上移」）时
 * 按列号落到该带最近的一格（超出末位就夹到末位）；没有下一带就是外沿，收口。
 */
private fun columnTarget(
    bands: List<List<PanelSlot>>,
    bandIndex: Int,
    column: Int,
    step: Int,
): FocusTarget {
    val target = bands.getOrNull(bandIndex + step) ?: return FocusTarget.Seal
    if (target.isEmpty()) return FocusTarget.Seal
    val kind = bands[bandIndex][column].kind
    target.firstOrNull { it.kind == kind }?.let { return FocusTarget.Cell(it) }
    return FocusTarget.Cell(target[minOf(column, target.lastIndex)])
}
