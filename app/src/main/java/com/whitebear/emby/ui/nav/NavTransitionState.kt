package com.whitebear.emby.ui.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.whitebear.emby.ui.components.WbMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "一次导航过渡正在进行中"这件事的**进程内唯一副本**。
 *
 * 为什么需要它：过渡窗口（[WbMotion.pageMillis]，即退出段 + 进入段的**整段**）里主线程的预算只够
 * 画已经有的东西。改前的证据是"组合只要 130ms，但从组合结束到真正上屏要 +600ms"——那 600ms 里既有
 * 整层 alpha 的离屏合成，也有"目的地首帧一次性发出的几十个图片请求 + 解码"。前者靠过渡形态改
 * （串行成"先出后进"之后，**同一帧里最多只有一个**带 alpha 的页面层），后者靠这个标志：窗口内**不发新的
 * 图片请求/解码**，窗口一结束再统一放行。
 *
 * 三条设计约束：
 *
 *  1. **状态必须可观察**：[active] 是 snapshot state，[com.whitebear.emby.ui.components.WbAsyncImage]
 *     在组合里读它，所以"窗口结束"这一刻会把这些图重新组合一遍——正是"统一恢复并触发一次重组"。
 *     读它的代价是翻转时一次可跳过（skippable）的重组，几十微秒级，远小于一次解码。
 *  2. **复位必须无懈可击**：调用方（[AppNav]）用 [begin] 拿到一个 token，在 `finally` 里 [end] 它。
 *     effect 被取消（又一次导航、页面销毁）时 `finally` 照样跑；并且 [end] 只认**自己那一代**
 *     token——取消是异步的，旧窗口的 `finally` 可能晚于新窗口的 [begin] 落地，只认 token 才不会
 *     把新窗口误关掉。另有一条 [forceEnd] 给"没有过渡可演"（动画被关掉）这条路径。
 *  3. **纯 Kotlin**：不碰 Android，只有这样它才既能在主线程被 AppNav 写，又能在 JVM 单测里被逐条验证。
 */
object NavTransitionState {
    /** 窗口尾巴（毫秒）：过渡时长之外再留一小段，让"落地那一帧"的工作也算在窗口里。 */
    const val TAIL_MS = 60L

    /**
     * **整段**过渡的时长（毫秒）= 退出段 260 + 进入段 340 = 600，与 [WbMotion.pageMillis] 是同一个数字。
     *
     * 串行之后"过渡中"**不再等于任何一段动画的时长**：只按退出段的 260ms 算，新页还在淡入时窗口就关了，
     * 图片会在新页上台的过程里恢复请求/解码——那正是这次要避免的"两个动画叠在一起"的另一副面孔。
     */
    val transitionMs: Int = WbMotion.pageMillis

    /** 一次过渡窗口的总长（毫秒）= [transitionMs] + [TAIL_MS]。开窗时就按它关窗。 */
    val windowMs: Long = transitionMs.toLong() + TAIL_MS

    /** [awaitIdle] 的默认上限：窗口时长本来就 <1s，3s 只是防"标志因为谁没复位而永久挂住"。 */
    private const val AWAIT_IDLE_MAX_MS = 3_000L

    /** 轮询步长：一个刷新周期，比它更细没有意义。 */
    private const val AWAIT_IDLE_STEP_MS = 16L

    /** 世代号：只有"当前世代"的 token 才允许把 [active] 关掉。 */
    private var generation = 0

    /** true = 正处在一次页面过渡里，此时新图片请求要推迟。 */
    var active by mutableStateOf(false)
        private set

    /** 开窗：返回本次窗口的 token，必须原样交给 [end]（哪怕在异常/取消路径上）。 */
    fun begin(): Int {
        generation++
        active = true
        return generation
    }

    /** 关窗：只认自己那一代 token，过期 token 静默忽略（见类注释第 2 条）。 */
    fun end(token: Int) {
        if (token == generation) active = false
    }

    /** 强制关窗：给"根本没有过渡可演"（uiAnimations 关掉）与任何没有 token 的兜底路径。 */
    fun forceEnd() {
        generation++
        active = false
    }

    /**
     * 等到"当前没有过渡"再继续。页面在过渡窗口里要做的事（抢焦点、bring-into-view、补一次滚动）
     * 都会在主线程上引来一次"组合一个新 item + 量它 + 滚过去"，那正是落地前几帧被切碎的原因；
     * 这里把它们推到窗口之外。已经空闲时立即返回，**不会**引入任何延迟。
     *
     * @return true = 已空闲（或本来就没有过渡）；false = 等满 [maxMs] 还没空闲（此时调用方照常继续，
     *   该做的事不能永远不做）。
     */
    suspend fun awaitIdle(maxMs: Long = AWAIT_IDLE_MAX_MS): Boolean {
        if (!active) return true
        return withTimeoutOrNull(maxMs) {
            while (active) delay(AWAIT_IDLE_STEP_MS)
            true
        } ?: false
    }
}

/**
 * "这张图在本进程里已经上过屏"的登记簿。
 *
 * 过渡窗口里我们只拒绝**新**的请求：已经上过屏的图在 Coil 内存缓存里（[com.whitebear.emby.core.net.ImageCacheConfig]
 * 显式开到 25% 内存），重新组合它只是一次内存命中，既不走网络也不解码，可以继续画；没上过屏的图
 * 才是真的解码成本，那些在窗口里改成占位，窗口结束再发。
 *
 * 只有主线程访问（组合阶段与 AsyncImage 的 onState 回调都在主线程），所以不加锁；只存 URL 字符串，
 * 满 [LIMIT] 条整体清空（宁可多放行一次，也不让这个集合无限长）。
 */
object NavImageGate {
    /** 登记簿上限（条）。internal 而不是 private：单测要按这个数字验证"不会无限长"。 */
    internal const val LIMIT = 512

    private val shownUrls = HashSet<String>(64)

    fun hasShown(url: String): Boolean = shownUrls.contains(url)

    fun markShown(url: String) {
        if (shownUrls.size >= LIMIT) shownUrls.clear()
        shownUrls.add(url)
    }

    /** 只给测试/诊断用：清空登记簿。 */
    fun clear() {
        shownUrls.clear()
    }
}
