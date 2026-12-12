package com.whitebear.emby.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftDivider
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftFillFocused
import com.whitebear.emby.ui.components.WbSoftOnSelected
import com.whitebear.emby.ui.components.WbSoftSelectedFill
import com.whitebear.emby.ui.components.WbSoftSelectedFillFocused
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/**
 * 详情页的「片源 / 字幕 / 音轨」三列抽屉。
 *
 * 位置固定在播放按钮那一排**下方**（见 DetailScreen 的 track-drawer 区块），三列并排、整体左对齐内容区左边界。
 * 每列收起时只有**一行**（标题 + 当前值 + 展开指示），行高 = 「继续播放」按钮的高度
 * （[detailButtonHeight]，与 DetailButton 同一个测量来源）；展开时在这一行下面就地长出选项列表。
 *
 * 交互（文字版契约，状态机在 [DrawerInteraction] / [confirm] / [move]，纯 Kotlin 可单测）：
 *  - 焦点落在列上（整列是一**个**焦点节点，列内"光标"不走 Compose 焦点系统，所以方向键行为完全可控）；
 *  - 确定 = 展开这一列，光标停在当前项上（关闭字幕是字幕列的第 0 项）；
 *  - 展开后 ↑ ↓ 在列内移光标，到头停住（不跳出去）；确定 = 选中并收回，当前值那一行立刻更新；
 *  - 展开后 返回/Escape = 收回且不改变选择（**不退出详情页**）；← → 永远换列（并收回当前列）；
 *  - 未展开时 ↑ = 回到播放按钮那一排（显式落点），↓ = 交给二维焦点搜索进入内容区（季 / 剧集 / 相关影片）；
 *  - 不可展开的列（单版本片源 / 没有字幕轨 / 只有一条音轨）置灰，确定无动作，但**仍然可落焦**，
 *    否则三列之间会缺一个落点，"按右键跳不过去"。
 *
 * 确定**只有短按一种语义**（展开 / 选中并收回）：长按不再有第二个动作。上一个版本在这里挂了
 * "长按 OK = 记住本季此版本"，用户明确改成 C2 之后，本季偏好由"这一季第一次播放时自动记下那一版"决定
 * （[com.whitebear.emby.ui.screens.player.SeasonSourceMemory]），抽屉里不再有隐藏的第二种按键。
 *
 * @param onPick 选中某一列的第 [DrawerOption.position] 项（写状态 + 落盘由调用方做）。
 * @param onColumnFocus 焦点进入某一列（页面据此做纵向贴合 + 回顶判定）。
 * @param onColumnReveal 展开 / 列内光标移动后需要重新贴合（列表变高，可能被视口下缘裁掉）。
 * @param playFocus 播放按钮的 FocusRequester：未展开时按 ↑ 的显式落点。
 */
@Composable
internal fun DetailTrackDrawer(
    model: DrawerModel,
    onPick: (DrawerColumn, Int) -> Unit,
    onColumnFocus: (String) -> Unit,
    onColumnReveal: (String) -> Unit,
    modifier: Modifier = Modifier,
    firstFocusRequester: FocusRequester? = null,
    playFocus: FocusRequester? = null,
    onExitUp: (() -> Unit)? = null,
    onExitDown: (() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val requesters = remember { List(DrawerColumn.entries.size) { FocusRequester() } }
    val firstColumnFocus = firstFocusRequester ?: requesters[0]
    // 只有一个展开位：展开 B 就自动收起 A，屏幕上永远不会同时出现两份长列表。
    var interaction by remember { mutableStateOf(DrawerInteraction()) }
    // 列高 = 「继续播放」按钮高度（同一测量来源，见 DetailParts.detailButtonHeight）。
    val cardHeight = detailButtonHeight()

    // 数据换代（换片源 / 换集 / 取数完成）：收起展开态，别把上一份数据的选项留在屏上。
    LaunchedEffect(model) { interaction = DrawerInteraction() }

    /** 换列：先收起当前列，再把焦点交给目标列。 */
    fun focusColumn(target: Int) {
        interaction = interaction.close()
        runCatching {
            if (target == 0) firstColumnFocus.requestFocus() else requesters[target].requestFocus()
        }
    }

    /** 未展开时按 ↑：显式回到播放按钮那一排；按钮此刻不可聚焦（禁用）才退回二维搜索。 */
    fun exitUp() {
        if (onExitUp != null) {
            onExitUp()
            return
        }
        val requested = playFocus != null && runCatching { playFocus.requestFocus() }.getOrDefault(false)
        if (!requested) focusManager.moveFocus(FocusDirection.Up)
    }

    /**
     * 确定：未展开 → 展开到当前项；已展开 → 选中光标那一项并收回。
     *
     * 同一个入口同时挂在按键与点击上（见 [DrawerColumnCard]），所以"按键到了却没有展开"这种缺口
     * 在结构上不可能出现：两条输入路径都收敛到这一个函数。
     */
    fun activate(index: Int, columnState: DrawerColumnState) {
        val column = columnState.column
        val wasOpen = interaction.isOpen(column)
        val result = interaction.confirm(model, column)
        interaction = result.state
        result.pick?.let { onPick(it.column, it.position) }
        // 不可展开的列（置灰）：按确定什么都不发生，也不发贴合/滚动。
        if (!wasOpen && result.state.expanded == null) return
        // 选完把焦点留在这一列上，用户可以直接接着按上/下换项。
        if (wasOpen) runCatching {
            if (index == 0) firstColumnFocus.requestFocus() else requesters[index].requestFocus()
        }
        onColumnReveal(column.title)
    }

    /** 三列共用的按键契约（见本函数上方注释里的文字版路径）。 */
    fun handleKey(index: Int, columnState: DrawerColumnState, event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val column = columnState.column
        val open = interaction.isOpen(column)
        return when (event.key) {
            // 到头不循环：夹在第一列 / 最后一列，事件照样吃掉，焦点不会漏到页面上。
            Key.DirectionLeft -> {
                if (index > 0) focusColumn(index - 1)
                true
            }

            Key.DirectionRight -> {
                if (index < requesters.lastIndex) focusColumn(index + 1)
                true
            }

            Key.DirectionUp -> {
                if (open) {
                    // 夹在 0：第一个选项上再按上也不会掉出列外。
                    interaction = interaction.move(model, column, -1)
                    onColumnReveal(column.title)
                    true
                } else {
                    exitUp()
                    true
                }
            }

            Key.DirectionDown -> {
                if (open) {
                    interaction = interaction.move(model, column, +1)
                    onColumnReveal(column.title)
                    true
                } else {
                    if (onExitDown != null) {
                        onExitDown()
                        true
                    } else {
                        focusManager.moveFocus(FocusDirection.Down)
                    }
                }
            }

            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                // 短按一种语义：展开 / 选中并收回。按住时平台补发的 repeatCount > 0 事件也走这里
                // （重复"选中并收回"是幂等的），不再有"长按记住整季"这第二种动作。
                activate(index, columnState)
                true
            }

            Key.Back, Key.Escape -> {
                // 展开时只收回列表，不退出详情页；收起时把返回键留给页面自己处理。
                if (open) {
                    interaction = interaction.close()
                    true
                } else {
                    false
                }
            }

            else -> false
        }
    }

    BoxWithConstraints(modifier) {
        // 列宽 = **改动前**三列等分宽度的 2/3（横向缩短三分之一）；三列仍并排、间距不变、左对齐。
        val columnWidth = drawerColumnWidthDp(
            contentWidthDp = maxWidth.value,
            gapDp = DrawerColumnGap.value,
            count = model.columns.size,
        ).dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DrawerColumnGap),
            // 展开时三列顶端对齐：只有一列变高，另外两列的标题行不能跟着下移。
            verticalAlignment = Alignment.Top,
        ) {
            model.columns.forEachIndexed { index, columnState ->
                val column = columnState.column
                DrawerColumnCard(
                    state = columnState,
                    expanded = interaction.isOpen(column),
                    cursor = if (interaction.isOpen(column)) interaction.cursor else -1,
                    width = columnWidth,
                    cardHeight = cardHeight,
                    focusRequester = if (index == 0) firstColumnFocus else requesters[index],
                    onKey = { event -> handleKey(index, columnState, event) },
                    onActivate = { activate(index, columnState) },
                    onFocused = { focused ->
                        if (focused) {
                            onColumnFocus(column.title)
                        } else if (interaction.isOpen(column)) {
                            // 焦点离开抽屉（回到播放按钮 / 掉进内容区）：顺手收起，别留下一个孤零零的展开态。
                            interaction = interaction.close()
                        }
                    },
                    onReveal = { onColumnReveal(column.title) },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ 尺寸（全部 1080p 上量出来的 dp）

/** 三列之间的横向间距：与动作行的 12dp、行间 14dp 同一档取中。 */
private val DrawerColumnGap = 14.dp

/** 列卡内边距：横向 16dp 让三列并排后仍有呼吸；纵向不再由内边距决定，而是固定成按钮高度。 */
private val DrawerCardPadH = 16.dp

/** 标题行与当前值行之间（同一行内）的间隔。 */
private val DrawerHeaderGap = 6.dp

/** 展开时：头部 → 分隔线 → 第一项，两段各 8dp。 */
private val DrawerSectionGap = 8.dp

/** 展开态底部的呼吸位（收起态靠按钮高度定高，没有额外内边距）。 */
private val DrawerCardBottomPad = 10.dp

/** 展开列表里一行选项的内边距与行间距。 */
private val DrawerOptionPadH = 14.dp
private val DrawerOptionPadV = 10.dp
private val DrawerOptionGap = 6.dp

/** 选项行圆角：比列卡（16dp）小一档，层次上明确"这是列里的东西"。 */
private val DrawerOptionCorner = 12.dp

/**
 * 展开列表的高度上限：**一屏内可见**是硬要求，所以这里是"最多同时露 5 行"。
 *
 * 5 × (10 + 19 + 10) + 4 × 6 = 219dp，取 220dp。加上列头（= 播放按钮高度 46dp）与两段 8dp + 1dp 分隔线，
 * 展开态整块约 284dp；1080p 屏（540dp 高）减顶栏 64dp 与列表上内边距 12dp 后视口约 464dp ——
 * 展开后整块仍在一屏内，页面侧 onColumnReveal 只补最小必要位移。
 */
private val DrawerOptionListMax = 220.dp

/** 展开态的展开指示：可展开才画，展开时朝上。 */
private const val DRAWER_GLYPH_COLLAPSED = "▼"
private const val DRAWER_GLYPH_EXPANDED = "▲"

/**
 * 一列：整列是**一个**焦点节点（而不是每行一个），所以列内光标的移动完全由 [onKey] 决定，
 * 不会出现"方向键把焦点甩到别的区块"这种事。
 */
@Composable
private fun DrawerColumnCard(
    state: DrawerColumnState,
    expanded: Boolean,
    cursor: Int,
    width: Dp,
    cardHeight: Dp,
    focusRequester: FocusRequester,
    onKey: (KeyEvent) -> Boolean,
    onActivate: () -> Unit,
    onFocused: (Boolean) -> Unit,
    onReveal: () -> Unit,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = if (focused || expanded) WbSoftFillFocused else WbSoftFill
    // 展开 / 光标移动不会改变"哪个节点有焦点"，但列会变高，可能被视口下缘裁掉：交给页面再贴合一次。
    LaunchedEffect(expanded, cursor) {
        if (expanded && focused) onReveal()
    }
    Column(
        modifier = Modifier
            .width(width)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                onFocused(it.isFocused)
            }
            // 预览阶段吃掉方向键/确定：同一列里的光标自己走，不交给二维焦点搜索。
            .onPreviewKeyEvent(onKey)
            .wbClickable(onActivate)
            // 列头也走统一焦点框（与播放按钮同一圈玻璃边），并排在缩放图层之前：
            // 测量节点必须在缩放层外面，否则框整体偏左上。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused, WB_SOFT_FOCUS_SCALE)
            .clip(shape)
            .background(bg),
    ) {
        DrawerColumnHeader(state = state, expanded = expanded, height = cardHeight)
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(horizontal = DrawerCardPadH)) {
                Spacer(Modifier.height(DrawerSectionGap))
                Box(Modifier.fillMaxWidth().height(1.dp).background(WbSoftDivider))
                Spacer(Modifier.height(DrawerSectionGap))
                DrawerOptionList(options = state.options, cursor = cursor, focused = focused)
            }
            Spacer(Modifier.height(DrawerCardBottomPad))
        }
    }
}

/**
 * 列头：**一行**，高度 = 「继续播放」按钮高度（[cardHeight]）。
 *
 * 标题与当前值都是单行 + 省略号：文案再长也不许换行、不许把这一行撑高 —— 否则列高就跟播放按钮
 * 对不上了，而"两处高度肉眼完全一致"是需求 A3 的硬要求。
 */
@Composable
private fun DrawerColumnHeader(state: DrawerColumnState, expanded: Boolean, height: Dp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = DrawerCardPadH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DrawerHeaderGap),
    ) {
        Text(
            text = state.title,
            style = WbSoftCaption,
            color = if (state.expandable) WbColor.TextSecondary else WbColor.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = state.value,
            style = WbType.BodySmall,
            // 不可展开 = 没有第二项可选（单版本 / 无字幕轨 / 单音轨）：整列置灰，明说"这里没得选"。
            color = if (state.expandable) WbColor.TextPrimary else WbColor.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (state.expandable) {
            Text(
                text = if (expanded) DRAWER_GLYPH_EXPANDED else DRAWER_GLYPH_COLLAPSED,
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 展开后的竖列表：最多 5 行可见（见 [DrawerOptionListMax]），超过就在列内滚动。 */
@Composable
private fun DrawerOptionList(options: List<DrawerOption>, cursor: Int, focused: Boolean) {
    val listState = rememberLazyListState()
    // 光标移到列表外才滚：只补最小必要位移，不把已经可见的行重新顶到最上面。
    LaunchedEffect(cursor) {
        val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == cursor }
        if (!visible) runCatching { listState.animateScrollToItem(cursor) }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = DrawerOptionListMax),
        verticalArrangement = Arrangement.spacedBy(DrawerOptionGap),
    ) {
        itemsIndexed(options) { index, option ->
            DrawerOptionRow(
                option = option,
                current = option.current,
                cursorOn = focused && index == cursor,
            )
        }
    }
}

/**
 * 一行选项：当前项 = 白底黑字（光标停在上面时白 92%），其余 = 白 8% / 12% 叠层 + 白字。
 *
 * 焦点视觉：与 DetailButton 完全同一个入口（[wbFocusableFrame]）—— 白底 / 灰底都只画那一圈
 * 玻璃框，不再按底色分两套环。
 */
@Composable
private fun DrawerOptionRow(option: DrawerOption, current: Boolean, cursorOn: Boolean) {
    val shape = RoundedCornerShape(DrawerOptionCorner)
    val focusKey = remember { Any() }
    val bg = when {
        current && cursorOn -> WbSoftSelectedFillFocused
        current -> WbSoftSelectedFill
        cursorOn -> WbSoftFillFocused
        else -> WbSoftFill
    }
    Box(
        Modifier
            .fillMaxWidth()
            // 光标停在当前项 = 焦点；其余行不画框（只有一格框，全屏同时最多一个）。
            .wbFocusableFrame(focusKey, DrawerOptionCorner, 1f, cursorOn)
            .clip(shape)
            .background(bg)
            .padding(horizontal = DrawerOptionPadH, vertical = DrawerOptionPadV),
    ) {
        Text(
            text = option.label,
            style = WbType.BodySmall,
            color = if (current) WbSoftOnSelected else WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
