package com.whitebear.emby.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType

/** 海报卡名称行高（WbType.BodySmall 13sp / 19sp 行高）。 */
private val PosterTitleLine: Dp = 19.dp

/** 海报卡副信息行高（WbSoftCaption 13sp / 18sp 行高）。 */
private val PosterCaptionLine: Dp = 18.dp

/**
 * 海报行上下余量的下限。
 *
 * 1.05 焦点缩放下单侧溢出 = 卡高 × 2.5%：中号海报 225dp 卡高 → 5.6dp，
 * 再加 1dp 内描边 + 6dp 呼吸量 ≈ 12.6dp。海报尺寸调小、系统字体放大时实测行高
 * 还会略高于这里的 dp 常量，所以下限仍取 22dp（C 方案把卡片从 1.10 降到 1.05 之后，
 * 这条下限比算出来的值更宽 —— 留的是"系统字放很大"那一头的余量，不因缩小而收紧）。
 */
private val minPosterRowInset: Dp = 22.dp

/** 横版（继续观看）行上下余量的下限，1.05 时代的值，保持不变。 */
private val minBackdropRowInset: Dp = 16.dp

/**
 * 行容器在**交叉轴（上下）**为海报卡焦点缩放 [WB_POSTER_FOCUS_SCALE]（1.05）预留的余量。
 *
 * LazyRow 只裁切交叉轴，且裁剪边就是行自身的边界：item 若紧贴行顶/行底，
 * 放大后的圆角与内描边会被行边界切掉（用户第 11 条）。因此把余量放在行容器的
 * contentPadding 上，item 自身不再加任何 padding——横向贴边仍然只由
 * contentPadding(56dp) 决定，首卡左边线与标题左边缘严格对齐（用户第 9 条）。
 * 这也是"放大不被父容器裁切"的全部机关：不额外加 padding，只动 contentPadding 的上下两格。
 *
 * 公式与 libraryRowScaleInset / backdropRowScaleInset 同一个做法（用户第 5 条：不要裁切）：
 * 卡高 × (缩放 - 1) / 2 + [WbSoftHairline]（1dp 内描边）+ 6dp 呼吸量，再兜 [minPosterRowInset]。
 * 卡高按最大者算（带副信息行）：宽 × 3/2 + 8dp + 名称行 + 副信息行。
 * C 方案把卡片从 1.10 降到 1.05、描边从 2dp 环降到 1dp 内描边，余量只多不少（且仍被 22dp 下限兜住）。
 */
@Composable
@ReadOnlyComposable
fun posterRowScaleInset(): Dp {
    val cardHeight = posterWidth() * 3f / 2f + 8.dp + PosterTitleLine + PosterCaptionLine
    val overflow = cardHeight * (WB_POSTER_FOCUS_SCALE - 1f) / 2f
    return (overflow + WbSoftHairline + 6.dp).coerceAtLeast(minPosterRowInset)
}

/** 横版卡名称行高（WbType.Body 16sp / 24sp 行高 —— 跟着 Body token 走，字号一变这里先炸）。 */
private val BackdropTitleLine: Dp = 24.dp

/** 横版卡副信息行高（[WbSoftCaption] 13sp / 18sp 行高）。 */
private val BackdropCaptionLine: Dp = 18.dp

/**
 * 横版（继续观看）行在**交叉轴（上下）**需要的 inset。
 *
 * 卡片改版后总高 = 图（宽 × 9/16）+ 8dp 间隔 + 名称 + 副信息，整列文字都跟着 1.05 缩放
 * 被行容器裁，所以按"整卡高度 × 缩放余量的一半 + 1dp 内描边 + 呼吸量"重算，
 * 与 [posterRowScaleInset] / libraryRowScaleInset 同一个做法（用户第 5 条：不要裁切）。
 */
@Composable
@ReadOnlyComposable
fun backdropRowScaleInset(): Dp {
    val cardWidth = posterWidth() * 1.62f
    val cardHeight = cardWidth * 9f / 16f + 8.dp + BackdropTitleLine + BackdropCaptionLine
    val overflow = cardHeight * (WB_LIBRARY_FOCUS_SCALE - 1f) / 2f
    return (overflow + WbSoftHairline + 6.dp).coerceAtLeast(minBackdropRowInset)
}

/**
 * 行内 LazyRow 的 state：**只组合可见项**。
 *
 * 这个 Foundation 版本（compose-foundation 1.12.1）的 `LazyRow` **没有** `beyondBoundsItemCount`
 * 参数（已对着 `LazyDefaults`/`LazyDslKt` 的签名逐个核对过），等价旋钮是 prefetch 策略上的
 * `nestedPrefetchItemCount`。行是挂在首页 LazyColumn 里的嵌套列表，父列表做预组合时会把
 * "视口外那一行"整行交给它预组合——默认值 1 意味着**每一行都多组合一张卡**（外加它的 ImageRequest）。
 * 把它设成 0 之后，行只在真的进入视口时才组出卡片。
 *
 * 收益上限要说清：过渡窗口里通常没有滚动，预组合本来就不活跃，所以这一项只省得下"父列表预组合
 * 顺手带出来的那一张卡"，量级远小于整层 alpha 与图片解码；它同时也是滚动时的稳态节省。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberVisibleOnlyRowState(initialIndex: Int = 0): LazyListState =
    rememberLazyListState(
        initialFirstVisibleItemIndex = initialIndex,
        prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 0) },
    )

/**
 * 焦点恢复锚点：把 [requester] 挂到行内第 [index] 项，并让这一项成为行首可见项。
 *
 * 页面（首页）用 rememberSaveable 记住离开前的行/项下标，返回后据此把焦点接回同一张卡。
 */
data class RowFocusRestore(val index: Int, val requester: FocusRequester)

/**
 * 列记忆的两根线（行这一侧只负责"回答几何"和"挂 requester"，怎么挑由页面决定）：
 *  - [ColumnMemory]：行把**自己这一帧的几何**（行左边线 + LazyRow 的可见项偏移/宽度）绑给它，
 *    页面在焦点变化那一刻问一次"第 i 张卡的中心 X"或"哪张卡最接近这个 X"。
 *    没有 per-card 的 onGloballyPositioned：卡的中心 X 是行已经算完的布局结果，不是量出来的；
 *  - `columnRequester`：页面按 `行 key + 下标` 给每张卡一个长期复用的 [FocusRequester]，卡片上常驻，
 *    于是页面挑好列之后直接 requestFocus 一次，既不用重组也不用等下一帧挂载点
 *    （它只登记节点、不参与测量，和上面被删掉的那次"每卡布局回调"不是一回事）。
 *
 * 和 [RowFocusRestore] 的分工：[RowFocusRestore] 是"落地时接回离开前那张卡"的一次性锚点
 * （由 !anchorRestored 把关），这里是一张常驻表，随时可以点名某一列。
 */

/**
 * 横向媒体行：行标题（WbSoftSectionTitle）+ LazyRow + "查看全部"。
 * 组件自己负责 56dp 屏幕内边距，因此调用方不要在外层再横向加边距。
 */
@Composable
fun MediaRow(
    title: String,
    items: List<ItemDto>,
    onItemClick: (ItemDto) -> Unit,
    modifier: Modifier = Modifier,
    onSeeAll: (() -> Unit)? = null,
    wide: Boolean = false,
    cardWidth: Dp = posterWidth(),
    showProgress: Boolean = true,
    captionOf: ((ItemDto) -> String?)? = null,
    firstItemFocusRequester: FocusRequester? = null,
    onItemLongClick: ((ItemDto) -> Unit)? = null,
    // 长按菜单：菜单归属哪一个 item（null = 没有菜单），以及菜单本身怎么画。
    // 菜单必须挂在 item 内部才拿得到"卡片下沿"这个锚点（用户第 11 条）。
    menuForItemId: String? = null,
    contextMenu: (@Composable (ItemDto) -> Unit)? = null,
    // 行内哪一项拿到焦点（页面据此记住"离开前的焦点锚点"），以及返回页面后要接回来的那一项。
    onItemFocused: ((Int) -> Unit)? = null,
    restoreFocus: RowFocusRestore? = null,
    // 列记忆（首页纵向换行）：每张在组合里的卡把中心 X 登记进 [columnMemory]，
    // [columnRequester] 给每张卡一个长期复用的 requester——页面换行后直接 requestFocus 到挑中的列。
    columnMemory: ColumnMemory? = null,
    columnRequester: ((Int) -> FocusRequester?)? = null,
    // 只作用于横版卡与"查看全部"：焦点放大到 token [WbMotion.FocusScaleUp]（1.05）。
    // 海报卡不吃这个参数，它按行焦点下标取档（焦点 [WB_POSTER_FOCUS_SCALE] / 其余 1.00）。
    focusScale: Float = WB_LIBRARY_FOCUS_SCALE,
) {
    if (items.isEmpty()) return
    val gap = posterGap()
    // 行内焦点下标（null = 焦点不在这一行的卡片上）。
    // 海报卡按它取档：index == 焦点 → [WB_POSTER_FOCUS_SCALE]（1.05），其余 → 1.00（相邻卡不缩放）。
    // "查看全部"不是海报卡，它拿到焦点时不清空也不记入这里：最后一张海报失焦后
    // 下标自然变回 null，整行海报回到 1.00。
    var rowFocusedIndex by remember { mutableStateOf<Int?>(null) }
    // 行尾的"查看全部"也是一个 item，它拿到焦点时同样要把右边缘收进 56dp。
    val lastIndex = if (onSeeAll != null) items.size else items.size - 1
    val restoreIndex = restoreFocus?.index?.coerceIn(0, lastIndex)
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = WbDimens.ScreenPadH, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = WbSoftSectionTitle, color = WbColor.TextPrimary)
        }
        Spacer(Modifier.height(6.dp))
        // 焦点恢复的那一项要"首帧就在列表里"，否则 requestFocus 找不到挂载点。
        val listState = rememberVisibleOnlyRowState(restoreIndex ?: 0)
        // 列记忆：行左边线在 root 里量**一次**（行级 onGloballyPositioned），卡的中心 X 由
        // "行左边线 + LazyRow 已经算好的项偏移/宽度"推出来，不再给每张卡挂布局回调。
        val rowLeftPx = remember { floatArrayOf(0f) }
        val geometry = remember(listState) { { rowGeometryOf(listState, rowLeftPx[0]) } }
        SideEffect { columnMemory?.geometry = geometry }
        // 焦点卡片的横向贴边留白仍按 56dp 算（[RowBringIntoViewSpec]），但滚动动画由我们自己驱动：
        // 规范把距离记下来并对系统返回 0（系统就不动），这里再用 [WbMotion.standard] 弹簧滚过去——
        // 一次焦点切换只有一条动画，不会"系统滚一段 + 再补一段"地二次跳动。
        ProvideSpringRowScroll(listState) {
            LazyRow(
                state = listState,
                // 只量这一行的左边线：整行的卡共用同一个原点，量一次就够（per-card 那次已删）。
                modifier = Modifier.onGloballyPositioned { rowLeftPx[0] = it.positionInRoot().x },
                // 56dp 贴边同时由 contentPadding 提供：首/末项正好停在 56dp 时 spec 返回 0，
                // 不会再补第二段滚动。item 上不加任何横向偏移，滚到最左时首卡左边线 =
                // 标题左边缘 = 56dp；上下余量留给焦点缩放（海报卡 / 横版卡都是 1.05）。
                // 横向 56dp 也够 1.05 用：单侧溢出 = 卡宽 × 2.5% ≈ 4dp < 56dp，
                // 焦点卡最靠边时缩放后的边缘仍在视口内。
                contentPadding = PaddingValues(
                    horizontal = WbDimens.ScreenPadH,
                    vertical = if (wide) backdropRowScaleInset() else posterRowScaleInset(),
                ),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                items(items.size) { index ->
                    // 取证：这一行到底组合出了几个条目（懒加载后只有可见的那几个）。
                    ComposeWorkTrace.itemComposed(LocalComposeWorkOwner.current)
                    val item = items[index]
                    val itemRequester = when {
                        // 接回离开前那张卡优先：它是一次性锚点，挂到别的下标上就接不回来了。
                        index == restoreIndex -> restoreFocus?.requester
                        // 首项 requester（骨架 / 空态 / 锚点兜底都靠它）不能被列记忆顶掉：
                        // 它拿不到焦点就等于整个首页没有初始落焦。列记忆只是"换行后补一次"。
                        index == 0 -> firstItemFocusRequester ?: columnRequester?.invoke(index)
                        else -> columnRequester?.invoke(index)
                    }
                    Box(
                        Modifier.onFocusChanged { state ->
                            if (state.hasFocus) {
                                rowFocusedIndex = index
                                onItemFocused?.invoke(index)
                            } else if (rowFocusedIndex == index) {
                                // 焦点离开整行（而不是移到同一行另一张卡）→ 全部回到 1.00。
                                rowFocusedIndex = null
                            }
                        },
                    ) {
                        if (wide) {
                            BackdropCard(
                                item = item,
                                onClick = { onItemClick(item) },
                                caption = captionOf?.invoke(item),
                                showProgress = showProgress,
                                focusRequester = itemRequester,
                                onLongClick = onItemLongClick?.let { cb -> { cb(item) } },
                                focusScale = focusScale,
                            )
                        } else {
                            PosterCard(
                                item = item,
                                onClick = { onItemClick(item) },
                                caption = captionOf?.invoke(item),
                                showProgress = showProgress,
                                width = cardWidth,
                                focusRequester = itemRequester,
                                onLongClick = onItemLongClick?.let { cb -> { cb(item) } },
                                // 海报卡不传 focusScale：它按行焦点下标取档
                                // （焦点 [WB_POSTER_FOCUS_SCALE] / 其余 1.00，见 PosterCard）。
                                scaleState = posterScaleStateOf(index, rowFocusedIndex),
                            )
                        }
                        // 气泡菜单以这个 Box（= 卡片本身）为锚点定位，Popup 自成一个窗口，
                        // 不会被 LazyRow 的交叉轴裁剪切掉。
                        if (contextMenu != null && menuForItemId == item.id) {
                            contextMenu(item)
                        }
                    }
                }
                if (onSeeAll != null) {
                    // "查看全部"放在行尾而不是标题栏：D-pad 上从卡片按 Right 就能到，up 到不了标题栏。
                    item {
                        Box(
                            Modifier.onFocusChanged {
                                if (it.hasFocus) {
                                    onItemFocused?.invoke(items.size)
                                }
                            },
                        ) {
                            SeeAllTile(
                                onClick = onSeeAll,
                                width = if (wide) cardWidth * 1.62f else cardWidth,
                                wide = wide,
                                focusRequester = if (restoreIndex == items.size) restoreFocus?.requester else null,
                                focusScale = focusScale,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 行尾"查看全部"卡片：和海报卡一样高，D-pad 从最后一个卡片按 Right 即可到达。 */
@Composable
fun SeeAllTile(
    onClick: () -> Unit,
    width: Dp,
    wide: Boolean = false,
    modifier: Modifier = Modifier,
    label: String = "查看全部",
    focusRequester: FocusRequester? = null,
    focusScale: Float = WB_LIBRARY_FOCUS_SCALE,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Column(
        modifier = modifier
            .width(width)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // "查看全部"是卡片形态，焦点态与海报卡同一套（C 方案）：缩放挂整列。
            .wbCardFocusScale(focused, focusScale)
            .wbPressScale(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(if (wide) 16f / 9f else 2f / 3f)
                // 框只包封面那一块（与海报卡同一条规则：测量点挂图片节点，文字留在框外）。
                .wbFocusableFrame(focusKey, WbSoftCardCorner, focusScale, focused)
                .clip(shape)
                .background(WbSoftCardFill)
                // 提亮 8%，画在内容之上；轮廓交给焦点框。
                .wbCardFocusOverlay(focused, shape, hairline = false),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = WbType.BodySmall, color = WbColor.TextPrimary)
                Spacer(Modifier.height(4.dp))
                Text("›", style = WbType.Title, color = if (focused) WbColor.TextPrimary else WbColor.TextTertiary)
            }
        }
    }
}

/** 行内可见的"查看全部"文字链（非焦点元素，仅作提示）。 */
@Composable
fun SeeAllLink(onClick: () -> Unit, modifier: Modifier = Modifier, label: String = "查看全部") {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Row(
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // 文字链也是焦点项：同一个焦点框（胶囊圆角按高度算），挂在缩放图层之前。
            .wbFocusableFrame(focusKey, pill = true, scale = WB_FOCUS_SCALE, focused = focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(wbSoftSurface(focused))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WbType.Caption, color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary)
        Spacer(Modifier.width(6.dp))
        Text("›", style = WbType.BodySmall, color = if (focused) WbColor.TextPrimary else WbColor.TextTertiary)
    }
}
