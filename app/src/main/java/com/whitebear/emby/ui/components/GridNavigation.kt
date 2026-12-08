package com.whitebear.emby.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 焦点**兜底**重试的帧数上限。
 *
 * 不是主路径：正常按键在 [GridRowScrollDriver.press] 里同一帧就把焦点落上去。这几帧只兜
 * "requestFocus 打空"（组合/挂载比按键慢一帧）的边角情况；拿到焦点立刻退出，不会空转。
 */
private const val FOCUS_RETRY_FRAMES = 12

/**
 * 一次按键收尾时 `isChasing` 还要多压的帧数。
 *
 * 焦点系统的 bring-into-view 在**布局阶段**才回调规范（[GridBringIntoViewSpec]）。动画期间我们
 * 恒返回 0，动画一结束就交还 56dp 规范；滚动的下一次布局可能正好落在动画结束之后，多压两帧把它
 * 盖住，之后照旧交还默认规范。动画关掉时（一次 `scrollToItem` 到位）这一步是**唯一**的抑制窗口。
 */
private const val RELEASE_FRAMES = 2

/**
 * 网格上下方向键的**唯一**驱动：按键 → 立刻落焦点 → 一条 Compose 列表动画。
 *
 * 旧实现自己逐帧驱（`TargetBasedAnimation` + 每帧 `scrollBy` + 速度接力）。在这台设备上
 * （32 位进程 / Adreno 618 / 1080p），它每帧都要跑一次协程体 + 一次 `scrollBy` + 一次布局测量，
 * 再和焦点缩放动画、2dp 焦点环重绘、十几张卡的合成挤进同一帧 → 连按时掉帧。
 * 现在滚动整个交给 Compose 自己的列表动画（[LazyGridState.animateScrollToItem]）：
 *  - 一次按键 = 一条 Compose 动画；我们不持帧、不再自己 `scrollBy`、不再做速度接力；
 *  - 目标用 **item 下标**表达（锚点同行 ±1 行），落点用 **`-padPx`** 偏移，即目标行上沿停在
 *    距顶 `padPx`（56dp）。上下两个方向都用这个落点：若下行改用 0 偏移，目标行上沿会停在 0，
 *    而 0 < 56dp，焦点系统在我们释放抑制后会立刻按 56dp 再要一次 → 看上去就是"滚完又被往回
 *    抽一下"；
 *  - 焦点仍然**立即**请求（紧跟按键，绝不等滚动落定）；动画期间 [GridBringIntoViewSpec] 恒
 *    返回 0，抑制 bring-into-view 的**反向测量**——这是"不回拉"的关键，必须保留；
 *  - 上行保留可达性判断（[planUpScroll]）：顶留白（26dp）小于 56dp 舒适区，滚到 0 时首行到不了
 *    56dp，那条要求**不可达**；不可达时就一像素都不滚，绝不让 `animateScrollToItem` 去要一个
 *    到不了的位置（否则落点被夹在 maxValue，下一帧焦点系统又量出同一条要求）；
 *  - 连续按键重定向同一个 [LazyGridState] 的滚动（Compose 会取消上一条动画、从当前位置接着走），
 *    不会每条按键都从静止重启到旧落点。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ProvideGridVerticalNav(
    gridState: LazyGridState,
    columns: Int,
    itemCount: Int,
    focusedIndex: () -> Int,
    requesters: List<FocusRequester>,
    scope: CoroutineScope,
    padPx: Float = 0f,
    topInsetPx: Float,
    animated: Boolean = true,
    content: @Composable (Modifier) -> Unit,
) {
    val nav = remember(gridState) { GridRowScrollDriver(gridState) }
    val spec = remember(padPx, nav) { GridBringIntoViewSpec(padPx) { nav.isChasing } }
    DisposableEffect(nav) { onDispose { nav.cancel() } }
    val modifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val up = when (event.key) {
            Key.DirectionUp -> true
            Key.DirectionDown -> false
            else -> return@onPreviewKeyEvent false
        }
        val anchor = nav.anchor(focusedIndex())
        if (anchor < 0 || anchor >= itemCount) return@onPreviewKeyEvent false
        val target = if (up) anchor - columns else anchor + columns
        // 越界（第一行按上 / 最后一行按下）不消费事件：交给默认处理（去排序 chip / 去页脚）。
        if (target < 0 || target >= itemCount) return@onPreviewKeyEvent false
        nav.press(
            scope = scope,
            anchor = anchor,
            target = target,
            up = up,
            columns = columns,
            itemCount = itemCount,
            padPx = padPx,
            topInsetPx = topInsetPx,
            animated = animated,
            requesters = requesters,
            focusedIndex = focusedIndex,
        )
        true
    }
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides spec,
        LocalCompactScrollMotion provides nav.chasing.value,
    ) {
        content(modifier)
    }
}

/**
 * 网格换行该滚多少像素（带符号；0 = 目标行已经在舒适区间里，一像素都不滚）。
 *
 * 两条约束都是**单向**的：向上只允许负位移、向下只允许正位移。以前的公式是"把目标行精确摆到
 * 56dp 上"，目标行已经落在区间里时也会算出一个**反向**的微调量——用户看到的就是"按上却先
 * 往下抽一下"。收口成双向 0 之后，一次按键只可能有一路位移。
 *
 * 滚动本身已经交给 Compose（[LazyGridState.animateScrollToItem]），这个量只再用于
 * [planUpScroll] 的**可达性**判断；公式与单测（`GridRowScrollDeltaTest`）保持原样。
 *
 * @param refHeight 参照项的槽高（= 卡高 + 上下 GridInset，比视觉卡片高一点，收口更保守）
 */
internal fun gridRowScrollDelta(
    up: Boolean,
    refHeight: Float,
    targetTop: Float,
    viewportPx: Float,
    padPx: Float,
): Float = if (up) {
    if (targetTop < padPx) targetTop - padPx else 0f
} else {
    // 向下：把目标行往上推（正位移）到 "下沿 = viewport - pad" 为止。
    val limit = viewportPx - padPx
    val bottom = targetTop + refHeight
    if (bottom > limit) bottom - limit else 0f
}

/** 上行"到顶"的判定容差（px）：不足这个量就当没有可滚空间，避免 0.x px 反复起动画。 */
private const val UP_REACH_EPS_PX = 0.5f

/**
 * 一次**上行**按键的滚动计划（[delta] ≤ 0；0 = 一像素都不滚）。
 *
 * [atTop] 是这套判断的关键：目标行的 56dp 舒适位**不可达**（已经滚到内容顶端，再往上只会被
 * `LazyGridState` 的 maxValue 夹住）。这时必须放弃舒适区——只要求目标行完整可见，并且**不再发
 * 任何后续对位**。旧写法不看可达性，照 56dp 要一个到不了的位置：`scrollBy` 吃不下 → 动画半路
 * 收工 → 焦点系统按新布局又量出同一条要求 → "往回拉几下 + 停几下"。
 */
internal class UpScrollPlan(
    val delta: Float,
    /** 目标行已经完整可见（上沿在视口里）：落定后一像素都不再动。 */
    val fullyVisible: Boolean,
    /** 已经到顶：56dp 不可达，放弃它。 */
    val atTop: Boolean,
)

/** 量不到目标行位置时的上行计划：不滚、不对位（焦点照样在同一帧移动）。 */
private val NO_UP_SCROLL = UpScrollPlan(0f, fullyVisible = false, atTop = true)

/**
 * 上行滚动量：**先判可达，再决定要不要 56dp**。
 *
 * 舒适位要求 = 把目标行上沿摆到距顶 [padPx]，也就是往回滚 `rowTop - padPx` 像素；而当前最多
 * 只能往回滚 [backRoomPx]（= 滚动位置）。两者一比就知道可达性：
 *  - 要 ≤ 能给 → 精确收到 [padPx]（[UpScrollPlan.atTop] = false）；
 *  - 要 > 能给 → 顶多滚到内容顶端，只保证整行可见，并且**到此为止**（[UpScrollPlan.atTop]
 *    = true）。现在的驱动拿到 `delta == 0` 就干脆不动，不会再去要那个到不了的位置。
 *
 * 下行没有这个问题：[LibraryScreen] 的底部留白（64dp）比 [padPx]（56dp）大，"下沿 = viewport -
 * pad" 永远可达。
 *
 * @param rowTop 目标行上沿在**视口坐标系**里的位置（负值 = 还在视口上方）
 * @param backRoomPx 当前还能往回滚多少像素（`POSITIVE_INFINITY` = 首项还没进可视区，够用）
 */
internal fun planUpScroll(rowTop: Float, padPx: Float, backRoomPx: Float): UpScrollPlan {
    // 收口公式与下行共用同一份实现（[gridRowScrollDelta] 有单测钉着）：up 分支只读 targetTop / padPx。
    val want = gridRowScrollDelta(
        up = true,
        refHeight = 0f,
        targetTop = rowTop,
        viewportPx = 0f,
        padPx = padPx,
    )
    if (want == 0f) return UpScrollPlan(0f, fullyVisible = rowTop >= 0f, atTop = false)
    val room = if (backRoomPx.isFinite()) backRoomPx else -want
    // 一点往回滚的空间都没有 = 已经到顶：放弃 56dp，也别再发新目标。
    if (room <= UP_REACH_EPS_PX) return UpScrollPlan(0f, fullyVisible = rowTop >= 0f, atTop = true)
    return if (-want <= room) {
        UpScrollPlan(want, fullyVisible = false, atTop = false)
    } else {
        UpScrollPlan(-room, fullyVisible = false, atTop = true)
    }
}

/**
 * 网格的 bring-into-view 规范：**我们自己正在滚的时候恒返回 0**——不测量、不发新目标，
 * 焦点系统在这段时间里一像素都不动，网格上就只有一个驱动。
 *
 * 其余时候（焦点不经过本驱动入场：数据加载完的首次落焦点、页脚重试按钮等）退回 56dp 贴边规范，
 * 让焦点系统照旧兜住，别让"抑制"变成"没人滚"。
 */
private class GridBringIntoViewSpec(
    padPx: Float,
    private val chasing: () -> Boolean,
) : BringIntoViewSpec {
    private val math = RowBringIntoViewSpec(padPx)

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (chasing()) 0f else math.calculateScrollDistance(offset, size, containerSize)
}

/**
 * 按键那一刻量到的网格度量（全部来自当前布局，不含任何推测）。
 *
 * 只服务上行：目标行还没被组合出来也能算它的上沿——锚点行一定在可视区里，按行距外推即可。
 */
private class RowMetrics(
    val pitch: Float,
    val refIndex: Int,
    val refTop: Float,
)

/** 相邻两行的行距（= 槽高 + 行间距），从可视项里直接量；只看得到一行时返回 0。 */
private fun rowPitch(items: List<LazyGridItemInfo>, columns: Int): Float {
    val tops = HashMap<Int, Int>(items.size * 2)
    for (item in items) tops[item.index] = item.offset.y
    for ((index, top) in tops) {
        val next = tops[index + columns] ?: continue
        if (next > top) return (next - top).toFloat()
    }
    return 0f
}

/**
 * 一次按键 = 一个任务（**先落焦点 → 再一条 Compose 动画**）。
 *
 * 字段全部跨任务复用，所以连按时按键能接力：新按键取消旧任务（`animateScrollToItem` 随之被
 * 取消），目标行号从上一按键的落点接着算，不会每次都从旧焦点重推一行。
 */
private class GridRowScrollDriver(private val gridState: LazyGridState) {

    /** 有按键正在执行（滚动动画 + 落焦点）：卡片缩放据此降级成 snap。 */
    val chasing: MutableState<Boolean> = mutableStateOf(false)

    /** 已经按下、但焦点还没落上去的目标项；连按时按它接力，不会每次都从旧焦点重算一行。 */
    private var pending: Int? = null

    private var task: Job? = null
    private var generation = 0

    /** 逻辑锚点：有在途按键时是它指向的那一项，否则就是当前焦点项。 */
    fun anchor(focusedIndex: Int): Int = pending ?: focusedIndex

    /** 有滚动正在执行：网格的 bring-into-view 规范据此让路（见 [GridBringIntoViewSpec]）。 */
    val isChasing: Boolean get() = chasing.value

    fun cancel() {
        generation++
        task?.cancel()
        task = null
        pending = null
        chasing.value = false
    }

    /**
     * 一次按键的时序（用户反馈"按上下选择框要过一会才切过去"）：
     *
     * 1. [FocusRequester.requestFocus]——**同一帧**请求，不等任何滚动。相邻行至少露出一条边走位，
     *    目标项几乎总是已经组合，焦点框当帧就移动；目标项是刚被滚进来的那种，焦点在一两个帧后
     *    落上（[retryFocus]），仍然远早于滚动结束。
     * 2. [LazyGridState.animateScrollToItem] 把目标行放到"距顶 [padPx]"的舒适位——**与焦点请求
     *    并行**，焦点绝不等滚动。
     * 3. 动画落定后再补一次焦点请求（那时目标项一定已经组合），并多压 [RELEASE_FRAMES] 帧抑制
     *    （见 [RELEASE_FRAMES]）。
     *
     * [chasing] 在按键那一刻就置 true，所以焦点移动触发的 bring-into-view 在这段时间里恒为 0：
     * 焦点先动不会带出第二个滚动驱动，网格上仍然只有这一个。
     */
    fun press(
        scope: CoroutineScope,
        anchor: Int,
        target: Int,
        up: Boolean,
        columns: Int,
        itemCount: Int,
        padPx: Float,
        topInsetPx: Float,
        animated: Boolean,
        requesters: List<FocusRequester>,
        focusedIndex: () -> Int,
    ) {
        pending = target
        val gen = ++generation
        task?.cancel()
        chasing.value = true
        task = scope.launch {
            try {
                requestFocusNow(target, requesters)
                coroutineScope {
                    // 兜底：真的没落上才按帧重试，不阻塞滚动。
                    if (focusedIndex() != target) {
                        launch { retryFocus(target, requesters, focusedIndex) }
                    }
                    scrollToRow(
                        anchor = anchor,
                        target = target,
                        up = up,
                        columns = columns,
                        itemCount = itemCount,
                        padPx = padPx,
                        topInsetPx = topInsetPx,
                        animated = animated,
                    )
                }
                // 滚动落定：目标项此刻一定已经组合，还没落上就再要一次（抑制窗口仍然有效）。
                if (focusedIndex() != target) requestFocusNow(target, requesters)
                repeat(RELEASE_FRAMES) { withFrameNanos { } }
            } finally {
                // 只有最新的那个任务负责收尾：被抢占的旧任务不许把新任务的现场清掉。
                if (gen == generation) {
                    pending = null
                    chasing.value = false
                }
            }
        }
    }

    /**
     * 把目标行滚到舒适位：**一次** [LazyGridState.animateScrollToItem]（动画关时
     * [LazyGridState.scrollToItem] 一次到位）。
     *
     * 偏移取 `-padPx`（目标行上沿停在距顶 padPx 处），两个方向共用：
     *  - 上行先用 [planUpScroll] 判可达性——到顶（56dp 不可达）就一像素都不滚，别去要那个位置；
     *  - 下行恒滚：底部留白 64dp > 56dp，落点永远可达，每次按键正好推进一行。
     */
    private suspend fun scrollToRow(
        anchor: Int,
        target: Int,
        up: Boolean,
        columns: Int,
        itemCount: Int,
        padPx: Float,
        topInsetPx: Float,
        animated: Boolean,
    ) {
        if (up && upPlan(anchor, target, columns, itemCount, padPx, topInsetPx).delta == 0f) return
        val offset = -padPx.roundToInt()
        if (animated) gridState.animateScrollToItem(target, offset) else gridState.scrollToItem(target, offset)
    }

    /** 上行的一次按键量：量不到目标行位置时不滚、不对位（[NO_UP_SCROLL]）。 */
    private fun upPlan(
        anchor: Int,
        target: Int,
        columns: Int,
        itemCount: Int,
        padPx: Float,
        topInsetPx: Float,
    ): UpScrollPlan {
        val metrics = measureRow(anchor, columns, itemCount) ?: return NO_UP_SCROLL
        if (metrics.pitch <= 0f) return NO_UP_SCROLL
        val rowTop = metrics.refTop + (target / columns - metrics.refIndex / columns) * metrics.pitch
        return planUpScroll(rowTop, padPx, scrollBackRoom(topInsetPx))
    }

    /**
     * 现在还能**往回**（向上）滚多少像素 = 当前滚动位置。
     *
     * 首项（index 0）在可视区里时能精确算出来：它的上沿 = 顶留白 - 滚动位置，
     * 所以滚动位置 = 顶留白 - offset.y。首项还没进可视区 → 至少还有一整屏，够用
     * （[Float.POSITIVE_INFINITY]）。
     */
    private fun scrollBackRoom(topInsetPx: Float): Float {
        val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
        if (first.index != 0) return Float.POSITIVE_INFINITY
        return (topInsetPx - first.offset.y).coerceAtLeast(0f)
    }

    /** 量一次当前布局：参照项与行距（量不到返回 null）。 */
    private fun measureRow(anchor: Int, columns: Int, itemCount: Int): RowMetrics? {
        val layout = gridState.layoutInfo
        if (layout.viewportSize.height <= 0) return null
        // 页脚跨整行（span = maxLineSpan），它的 index / columns 不是行号，不能当参照。
        val visible = layout.visibleItemsInfo.filter { it.index < itemCount }
        if (visible.isEmpty()) return null
        // 参照项优先取锚点自己（它一定在可视区里），否则取可视区里同列的第一项——这样即使
        // 目标行还没被组合出来，也能用行距外推出它的位置。
        val ref = visible.firstOrNull { it.index == anchor }
            ?: visible.firstOrNull { it.index % columns == anchor % columns }
            ?: visible.first()
        return RowMetrics(
            pitch = rowPitch(visible, columns),
            refIndex = ref.index,
            refTop = ref.offset.y.toFloat(),
        )
    }

    /**
     * 这一帧就把焦点落上去。`requestFocus` 在"没有挂上任何节点"时不抛异常（只打印一条告警），
     * 所以是否真的落上由 [press] 传进来的焦点下标确认。
     */
    private fun requestFocusNow(target: Int, requesters: List<FocusRequester>) {
        val requester = requesters.getOrNull(target) ?: return
        runCatching { requester.requestFocus() }
    }

    /**
     * 焦点**兜底**重试：只在"已经请求过一次、但焦点确实没落上"时才跑。
     *
     * 主路径在按键的同一帧就请求焦点，这里只处理"组合/挂载比按键慢一帧"的边角情况：拿到焦点
     * 立刻退出；顺带把滚动的 bring-into-view 继续抑制住，避免它自己再补一段。
     */
    private suspend fun retryFocus(
        target: Int,
        requesters: List<FocusRequester>,
        focusedIndex: () -> Int,
    ) {
        val requester = requesters.getOrNull(target) ?: return
        repeat(FOCUS_RETRY_FRAMES) {
            if (focusedIndex() == target) return
            runCatching { requester.requestFocus() }
            withFrameNanos { }
        }
    }
}
