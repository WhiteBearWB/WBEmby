package com.whitebear.emby.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbDimens
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一次"把焦点项滚到位"的请求：**还差多少像素**（带符号），由 [RecordingBringIntoViewSpec]
 * 在焦点系统的 bring-into-view 里按**测量那一刻的真实布局**算出来。
 *
 * 这是"目标"而不是"增量"：每条都相对于当前布局，所以后一条天然覆盖前一条。
 * 旧实现用 `MutableSharedFlow` 传增量、再用 `collectLatest` 消费，有两条必丢的路径：
 * 缓冲 1 + DROP_OLDEST 会丢掉中间的增量，`collectLatest` 取消上一条动画时又丢掉那一截没走完的距离。
 * 增量是**不可重放**的，丢一条就永久少滚那么多——按住方向键一路按到行尾，就会停在
 * "差一点"的位置，最边上那张卡被右边缘裁掉（用户反馈第 2 条）。
 *
 * [serial] 单调递增：连续两次测量值恰好相同时也能被驱动协程认出来，最后一条请求不会被漏掉。
 */
internal data class RowScrollTarget(val serial: Long, val distance: Float)

/** 请求的落点：只保留**最新一条**（同帧多条自然合并），不做任何累加。 */
internal class RowScrollRequests {
    private val _target = MutableStateFlow(RowScrollTarget(0L, 0f))
    val target: StateFlow<RowScrollTarget> = _target
    private var serial = 0L

    /**
     * 驱动协程**正在执行**的目标方向：0 = 空闲，-1 / +1 = 往哪个方向滚。
     *
     * 为什么要有它（用户反馈"向上滚会被往回拉几下"）：目标还在执行时，布局一直在动，
     * 焦点系统这时再量一次，量到的是**半路快照**——方向和正在走的那一条可能正好相反。
     * 把反向快照当成新目标追下去，就是"先往回拽一下、再朝前补一截"，来回拉几次。
     * 所以执行期间只接受**同向**测量（同向 = 连按的累加，一条都不能丢，否则按住方向键
     * 会停在"差一点"的位置）；反向的一律丢给下一条真实按键。
     */
    var chaseSign: Int = 0

    fun request(distance: Float) {
        if (distance == 0f) return
        val sign = if (distance > 0f) 1 else -1
        // 有目标正在执行 → 反向的"回测"不是新目标，丢掉（同向照收）。
        if (chaseSign != 0 && sign != chaseSign) return
        serial++
        _target.value = RowScrollTarget(serial, distance)
    }
}

/** 第一帧没有"上一帧"可比时的兜底帧长（ms）。 */
private const val WB_DEFAULT_FRAME_MS = 16.7f

/**
 * 相邻两次**目标变化**的间隔小于它 → 视为"按住连按"（用户反馈第 1 条的场景）。
 *
 * 判据只看"目标真的变了"的请求：我们自己滚动时，焦点系统每帧还会再测一次
 * "残差 ≈ 正在追的值"，那不是新目标（见 [WB_PROGRESS_EPS_PX]）。
 */
internal const val WB_HOLD_GAP_MS = 80L

/** 停手之后这么久没有新目标 → 画面收工，卡片缩放从 snap() 恢复 spring。 */
internal const val WB_SETTLE_GAP_MS = 120L

/**
 * 按住期间的跟随时间常数：一帧走掉 ~80% 的余量，视觉上是"顺滑跟随"，不是"一格一停"。
 *
 * 取 10ms（不到一帧）是**故意**的：遥控器按住方向键的重复间隔约 50ms，焦点每跳一张卡，
 * 稳态滞后 ≈ 速度 × tau。滞后必须小于 56dp 贴边留白，否则按住时最边上那张卡会被右边缘裁掉
 * （用户反馈第 2 条的"按住到时裁边"）。按 2x 密度、卡距 360px、50ms 一跳算：速度 7.2px/ms，
 * 10ms 对应滞后 ≈ 72px ≈ 36dp < 112px(56dp) → 卡始终完整在屏内。
 */
internal const val WB_HOLD_TAU_MS = 10f

/** 松手 / 单点之后的时间常数：收尾手感对齐 [WbMotion.standard]（一张卡约 320ms 停稳）。 */
internal const val WB_SETTLE_TAU_MS = 55f

/** 剩余不足 1px 就认为到位，不再补（不会因为 0.x px 反复起动画）。 */
internal const val WB_SCROLL_EPS_PX = 1f

/** 判断"新目标 / 自身回测"的容差（px），见 [isNewScrollTarget]。 */
internal const val WB_PROGRESS_EPS_PX = 2f

/**
 * 这条测量是"新目标"还是"我们自己滚动的回测"？
 *
 * 我们每滚一帧，焦点系统下一帧会把同一张卡再量一次，量出来的残差必然≈我们手里剩下的量；
 * 差得多（> [WB_PROGRESS_EPS_PX]）才说明焦点真的换了卡。回测**不能**算进"按住"判据，
 * 否则一次单击也会被判成连按、卡片缩放被降级成 snap()；而把它当新目标覆盖剩余量也不会错，
 * 因为误判的误差被这条容差钉死在 ±[WB_PROGRESS_EPS_PX] 像素。
 */
internal fun isNewScrollTarget(measured: Float, remaining: Float): Boolean =
    abs(measured - remaining) > WB_PROGRESS_EPS_PX

/**
 * 本帧朝目标走多少像素（带符号，永不越过目标）。
 *
 * 指数逼近：`step = 剩余 × (1 - e^(-dt/tau))`。它没有"从 0 速起跳"这一说——每帧都接着上一帧
 * 的速度走，所以连按方向键时不会像旧实现那样"每条请求重启一次弹簧、弹一帧就停"
 * （旧实现 `animateScrollBy` 每次都从 initialVelocity = 0 开始，这正是"一顿一顿"的根因）。
 */
internal fun rowScrollStep(remaining: Float, dtMs: Float, tauMs: Float): Float {
    if (remaining == 0f || tauMs <= 0f) return remaining
    val fraction = 1f - exp(-dtMs.coerceAtLeast(1f) / tauMs)
    val step = remaining * fraction
    return if (abs(step) >= abs(remaining)) remaining else step
}

/**
 * 把 [RowBringIntoViewSpec] 算出的距离**记下来**，然后对系统返回 0。
 *
 * 返回 0 之后焦点系统认为"已经没有要补的距离"，于是它自己不做滚动动画；真正的滚动交给
 * [ProvideSpringRowScroll] / [ProvideSpringGridScroll] 里的驱动协程。距离公式一个字没改
 * （[RowBringIntoViewSpec] 仍是同一份实现，也有单测钉着）。
 */
@OptIn(ExperimentalFoundationApi::class)
private class RecordingBringIntoViewSpec(
    padPx: Float,
    private val requests: RowScrollRequests,
) : BringIntoViewSpec {
    private val math = RowBringIntoViewSpec(padPx)

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val distance = math.calculateScrollDistance(offset, size, containerSize)
        if (distance != 0f) requests.request(distance)
        return 0f
    }
}

/**
 * 连续快速滚动期间为 true：卡片缩放改走 `snap()`（见 [wbScaleTo]）。
 *
 * 按住方向键时焦点可能每帧就换一张卡，两张卡的欠阻尼缩放弹簧互相拉扯，叠加每条滚动动画
 * 就是用户看到的"卡"。这一档只在"目标连续变化"期间生效，停手 120ms 内自动恢复 spring。
 *
 * 用动态 [compositionLocalOf]（不是 static）：只有真正读它的卡片会重组。
 */
internal val LocalCompactScrollMotion = compositionLocalOf { false }

/**
 * 弹簧滚动 [distance] 像素（负值往前滚）：[LocalUiAnimations] 关掉时直接到位，一像素都不插值。
 *
 * 只给"一次离散的位移"用（例如 [GridNavigation] 换整行），不参与按住连按的逐帧跟随——
 * 那条路径见 [driveRowScroll]。
 */
internal suspend fun wbSpringScrollBy(state: ScrollableState, distance: Float, animated: Boolean) {
    if (distance == 0f) return
    if (animated) state.animateScrollBy(distance, WbMotion.standard) else state.scrollBy(distance)
}

/**
 * 横向行的滚动驱动：焦点切换时按 [RowBringIntoViewSpec] 算出的距离把焦点项追到 56dp 内。
 * **只包 LazyRow 本身**（与 [ProvideRowBringIntoViewSpec] 的用法一致）。
 */
@Composable
internal fun ProvideSpringRowScroll(
    listState: LazyListState,
    content: @Composable () -> Unit,
) {
    ProvideSpringScroll(listState, content)
}

/** 网格的同一套驱动：上下换行、左右换卡都是同一条"追到目标"的跟随。 */
@Composable
internal fun ProvideSpringGridScroll(
    gridState: LazyGridState,
    content: @Composable () -> Unit,
) {
    ProvideSpringScroll(gridState, content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProvideSpringScroll(
    state: ScrollableState,
    content: @Composable () -> Unit,
) {
    // 动画开关可能在会话中途被改（设置页）：收集协程不重启，所以按最新值读。
    val animated = rememberUpdatedState(LocalUiAnimations.current)
    val requests = remember { RowScrollRequests() }
    // 按住连按期间置 true，供卡片缩放降级（[LocalCompactScrollMotion]）。
    val compact = remember { mutableStateOf(false) }
    val padPx = with(LocalDensity.current) { WbDimens.ScreenPadH.roundToPx().toFloat() }
    val spec = remember(padPx, requests) { RecordingBringIntoViewSpec(padPx, requests) }
    LaunchedEffect(requests, state) { driveRowScroll(state, requests, animated, compact) }
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides spec,
        LocalCompactScrollMotion provides compact.value,
    ) {
        content()
    }
}

/**
 * 逐帧"追到目标为止"的驱动。
 *
 * 外层：挂起等一条新请求（不占帧、不唤醒 vsync）。内层：每帧读一次最新目标、按
 * [rowScrollStep] 走一步、按**实际走掉的像素**扣减剩余量，直到剩余 ≤ [WB_SCROLL_EPS_PX]。
 *
 * 帧纪律：只有"还有剩余量要走"的帧才占帧。到位之后按住期间的那 120ms 等待**挂在请求流上**
 * （`withTimeoutOrNull` + `first`），不再 continue 到下一帧空转——连按时以前大部分帧都在
 * "醒一次、读一次 StateFlow、什么都不滚"，这是本文件里唯一纯开销的每帧工作。
 *
 * 为什么这里没有换成 `animateScrollBy` / `animateScrollToItem`：Compose 的列表动画每帧
 * 同样要 `scrollBy` + 一次布局测量，帧成本与本循环相当，换过去省不掉那一帧的活；而本循环
 * 换来的是几件必须保住的行为——目标式（非增量）覆盖、行尾 56dp 收口、到边不空转、
 * `uiAnimations = false` 一次到位。真正能减掉同帧负担的是降复杂度的项（缩放 snap、焦点环
 * 预算、少合成），那些不在本文件的职责里。
 *
 * - 目标（不是增量）覆盖式更新：连按时永远不会丢滚动量，收敛结果就是"焦点项停在 56dp"。
 * - 一帧内多条请求只认最后一条（[StateFlow] 自带合并），不需要额外节流器。
 * - 已经滚到行尾 / 行首时 `scrollBy` 返回 0（吃不下），直接结束本轮，不会空转。
 * - 动画关闭时（[LocalUiAnimations] = false）一次到位，与旧行为一致。
 */
private suspend fun driveRowScroll(
    state: ScrollableState,
    requests: RowScrollRequests,
    animated: State<Boolean>,
    compact: MutableState<Boolean>,
) {
    var seen = requests.target.value.serial
    while (true) {
        // 空闲时挂起在这里；StateFlow 只保留最新值，所以最后一条请求也不会被丢掉。
        val first = requests.target.first { it.serial != seen }
        seen = first.serial
        if (!animated.value) {
            if (first.distance != 0f) state.scrollBy(first.distance)
            continue
        }
        var remaining = first.distance
        var prevFrame = 0L
        var lastTargetFrame = 0L
        var holding = false
        try {
            while (true) {
                val now = withFrameNanos { it }
                val target = requests.target.value
                if (target.serial != seen) {
                    val gapMs = if (lastTargetFrame == 0L) {
                        Long.MAX_VALUE
                    } else {
                        (now - lastTargetFrame) / 1_000_000L
                    }
                    // 自身滚动带来的"残差回测"不是新目标：不能算进按住判据，否则一次单击
                    // 也会被判成连按、缩放被降级成 snap。
                    if (isNewScrollTarget(target.distance, remaining)) {
                        holding = gapMs < WB_HOLD_GAP_MS
                        lastTargetFrame = now
                        remaining = target.distance
                    }
                    seen = target.serial
                } else if (lastTargetFrame == 0L) {
                    lastTargetFrame = now
                }
                val dtMs = if (prevFrame == 0L) WB_DEFAULT_FRAME_MS else (now - prevFrame) / 1_000_000f
                prevFrame = now
                compact.value = holding
                if (abs(remaining) <= WB_SCROLL_EPS_PX) {
                    remaining = 0f
                    // 已经到位 = 没有正在执行的方向，下一条测量（任意方向）都是真新目标。
                    requests.chaseSign = 0
                    // 到位后按住期间先不退出（下一条请求马上就来），停手 120ms 才收工。这段等待
                    // **挂起在请求流上**，不占帧：以前这里 continue 到下一帧只是再读一次目标，
                    // 连按时大部分帧都在空转（每帧一次帧回调 + 一次协程体 + 一次 StateFlow 读）。
                    if (!holding) break
                    val left = WB_SETTLE_GAP_MS - (now - lastTargetFrame) / 1_000_000L
                    if (left <= 0L) break
                    if (withTimeoutOrNull(left) { requests.target.first { it.serial != seen } } == null) break
                    // 等到了新目标：从"一个新的动画起点"重新计时，别把这段空等算成步长。
                    prevFrame = 0L
                    continue
                }
                val tauMs = if (holding) WB_HOLD_TAU_MS else WB_SETTLE_TAU_MS
                // 执行期间只接同向测量（见 [RowScrollRequests.chaseSign]）。
                requests.chaseSign = if (remaining > 0f) 1 else -1
                val consumed = state.scrollBy(rowScrollStep(remaining, dtMs, tauMs))
                // 吃不下 = 已经到边：本轮结束，等下一次测量再判断（不会因为"差 56dp"而死循环）。
                remaining = if (consumed == 0f) 0f else remaining - consumed
            }
        } finally {
            requests.chaseSign = 0
            compact.value = false
        }
    }
}
