package com.whitebear.emby.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.LocalUiAnimations
import kotlin.math.roundToInt

/**
 * 全站唯一的动效表：**一张时长表 + 两条弹簧**，没有别的数字。
 *
 * 过渡只有两档，都是 tween + FastOutSlowInEasing：换页拆成串行的 260 + 340，面板一条 420ms。
 *
 *  - [pageExit] / [pageEnter] — 换页，**串行两段**：exit / popExit 走 [pageExit]（[pageExitMs] = 260ms），
 *               enter / popEnter 走 [pageEnter]（[pageEnterMs] = 340ms，且**延迟** [pageExitMs] 才起）。
 *               旧页先彻底消失，新页再出现；合起来是 [pageMillis] = 600ms。
 *  - [panel] — 同页浮层：设置面板、音轨/字幕面板、播放信息抽屉、上下控制条、NoticeBanner、加载圈 /
 *              快进图案，[panelMillis] = 420ms。
 *
 * 为什么是 tween 而不是弹簧："进出等长"必须是**字面**的数字，弹簧的停稳时间由位移距离决定，同一根
 * 弹簧推 12% 屏宽和推 4% 屏宽的用时会不一样，写不出"等长"这个约束——这正是改前"返回比前进快一截"
 * 的成因，也是"面板 362ms / 页面 520ms"那种两个家族并存的成因。
 *
 * 位移量不在这一层写死：它是**四个方向共用的一个 X**（[com.whitebear.emby.ui.nav.PageSlideFraction]，
 * 2% 屏宽），前进与返回只差一个整体符号。时长和 X 分居两处不是疏忽——时长是"这一段多久"，X 是
 * "这张页从哪儿来/往哪儿去"，后者的镜像关系由 `pageSlidePx(width, forward, entering)` 一个表达式保证。
 *
 * 交互手感（**不是**过渡）才是弹簧，因为它们没有"时长"可言，只有"多快回到原位"：
 *
 *  - [standard] — 焦点描边、焦点底色、滑块落位、滚动收尾、季卡焦点环（wbScaleTo 的缩放另有
 *                 0.55 / 900 的欠阻尼弹簧，那是唯一一处缩放插值，专为海报卡调过）。
 *  - [snappy]   — 按压反馈（wbPressable），停稳时间就是 [pressMillis] = 183ms。
 *
 * 换页的**两段各认一条** spec（退出段 [pageExit] / 进入段 [pageEnter]，后者的 delay 就是两者的接缝）；
 * 面板这类同页浮层进出**同一条** spec：关闭 = 打开的反向播放，不存在"退回更快"的变体。
 *
 * 关掉 UI 动画（LocalUiAnimations = false）时，换页四个方向全部退化成一帧到位（Transition.None），
 * 面板这类浮层退化成 snap，一次都不演。
 */
object WbMotion {
    val standard: SpringSpec<Float> = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)
    val snappy: SpringSpec<Float> = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium)

    // 同一条 standard 曲线的颜色通道：焦点描边、焦点底色、开关槽色都走它，参数与 [standard] 逐位一致，
    // 只是被插值的类型从 Float 换成 Color（physics 不由类型决定，所以手感是同一条）。
    val standardColor: SpringSpec<Color> = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)

    // 同一条 standard 曲线，按被插值的类型各记一份：位移（IntOffset，slide 过渡用）与 Dp（滑块落位用）。
    // spring 是泛型的，physics 与上面那条 Float 逐位相同，只是动画向量的类型不同。
    val standardSlide: SpringSpec<IntOffset> =
        spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)
    val standardDp: SpringSpec<Dp> = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)

    /**
     * 退出段的时长（毫秒）：**旧页独自淡出**这一段，NavHost 的 exit / popExit 用它，且不带 delay。
     */
    const val pageExitMs = 260

    /**
     * 进入段的时长（毫秒）：**新页淡入 + 从 2% 外侧归位**这一段，NavHost 的 enter / popEnter 用它，
     * 并且整段**延迟 [pageExitMs]** 才开始——这就是"串行"的全部机关（见 [pageEnter]）。
     */
    const val pageEnterMs = 340

    /**
     * 整段页面过渡的时长（毫秒）= [pageExitMs] + [pageEnterMs] = 600。
     *
     * 它**不等于任何一段动画自己的时长**，而是"旧页开始淡出 → 新页完全到位"的总窗长。所以凡是按
     * "过渡期间"办事的东西（[com.whitebear.emby.ui.nav.NavTransitionState] 的图片门控窗口、
     * [com.whitebear.emby.ui.nav.NavFrameTrace] 的取样窗、HomeScreen 的 NAV_SETTLE_MS）都必须用它：
     * 窗口只按单段（260ms）算，图片会在新页还在淡入时就提前恢复请求。
     */
    const val pageMillis = pageExitMs + pageEnterMs

    /**
     * 面板级过渡的时长（毫秒）= 页面整段 600 的 0.7 倍。
     *
     * 面板（设置面板、音轨/字幕面板、播放信息抽屉、上下控制条、NoticeBanner、加载圈/快进图案）盖住的
     * 是**同一页**里的一块，不是换了一页，所以它比页面整段短一档；这个比例让它仍然是"同一个家族"
     * ——长过渡略长、短过渡略短，不会退回到改前那种"面板 362ms / 页面 520ms"的两个家族。
     * 进和出走**同一条** spec，关闭就是打开的反向播放。
     */
    const val panelMillis = 420

    /**
     * 按压反馈（[com.whitebear.emby.ui.components.wbPressable]）的停稳时间（毫秒）。
     *
     * 不是另起一个时长，而是从 [snappy] 的弹簧参数**算**出来的：阻尼比 0.65、刚度
     * [Spring.StiffnessMedium]（= 1500）下包络 exp(-ζ·ω·t) 衰减到 1% 的时间，
     * t = ln(100) / (ζ·√k) = 4.605 / (0.65 × 38.73) = 183ms。所以"按压 183ms"与
     * "按压用 snappy 弹簧"是同一件事的两种说法，不是两套数字。
     */
    val pressMillis: Int = MotionMath.settleMillis(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium)

    /**
     * 退出段的 spec：`tween(pageExitMs)`，**没有 delay**——它必须在进入段开始之前演完。
     *
     * 用 tween 而不是弹簧：两段各自的时长在这里必须是**字面**的数字，弹簧的停稳时间由位移与
     * 参数共同决定，同一根弹簧推 +X 和推 -X 的用时会不一样，写不出"四个方向同一个 X"这个约束。
     */
    fun <T> pageExit(): FiniteAnimationSpec<T> = tween<T>(pageExitMs, easing = FastOutSlowInEasing)

    /**
     * 进入段的 spec：`tween(pageEnterMs, delayMillis = pageExitMs)`——**delay 就是串行的机关**。
     *
     * Compose 的 transition 把 delay 算进这条动画的总时长
     * （`VectorizedDurationBasedAnimationSpec.getDurationNanos = (delayMillis + durationMillis) × 1e6`），
     * 而 `Transition` 的总时长取所有通道的最大值。于是同一个 transition 里：
     *
     *  - 进入段的每一条通道（alpha、位移）在 delay 期间停在**初值**：alpha = 0、位移 = ±2%；
     *  - 退出段 `tween(pageExitMs)` 在第 260ms 走到 alpha = 0，并冻结在终值上；
     *  - 整条 transition 的时长 = max(260, 260 + 340) = 600ms = [pageMillis]。
     *
     * 所以任何一帧都不会出现"两页同时半透明"：t < 260 只有旧页可见，t ≥ 260 才轮到新页。
     */
    fun <T> pageEnter(): FiniteAnimationSpec<T> =
        tween<T>(pageEnterMs, delayMillis = pageExitMs, easing = FastOutSlowInEasing)

    /**
     * 面板级过渡的 spec：`tween([panelMillis], FastOutSlowInEasing)`——与 [pageExit] / [pageEnter] 同一条曲线，只短一档。
     *
     * 四个面板类过渡（设置面板、音轨/字幕面板、播放信息抽屉、上下控制条 + NoticeBanner + 加载圈/快进
     * 图案）全部改用它，代替以前的 `gentle` 弹簧：弹簧的停稳时间由位移决定，写不出"整族面板同一个
     * 时长"，而这正是用户说的"面板和页面不是一个家族"。
     */
    fun <T> panel(): FiniteAnimationSpec<T> = tween<T>(panelMillis, easing = FastOutSlowInEasing)

    // ================================================================ 第二步：焦点 / 按压 / 面板进出
    //
    // 下面这一组是「第二步：动效系统 + 焦点态（C 方案）」的 token。与上面那一段的分界是**冻结与否**：
    // 上面的 pageExitMs / pageEnterMs / pageMillis / panelMillis 是冻结项（换页 260 + 340 两段、
    // 面板 420 一整条），它们已经被 AppNav 与播放器 / 设置页的调用点钉死，本文件这一轮**一个数都没动**；
    // 这一组是新增的焦点家族，白名单内的组件先迁过来。
    //
    // 焦点家族只有四件事，彼此不共用时长（它们的"停稳"含义不同）：
    //  - 放大 / 回弹 [focusSpring]（阻尼 0.82 / 刚度 380）：比临界阻尼多一点生气、比 0.55 少很多抖；
    //  - 按下 [pressSpec]（90ms tween）：按下是"命令已收到"的确认，不该等弹簧停稳；
    //  - 面板进出 [panelEnter] / [panelExit]（320 / 220，缓出立方 / 缓入立方）：进慢出快；
    //  - 淡入淡出 [fadeSpec]（200ms）与面板进场的位移量 [liftDistance]（12dp）。
    //
    // 面板进出这一对**不是** [panel] 的替代：panel 那 420ms 的四个调用点（设置页 / 播放器 /
    // 音轨面板 / 播放信息抽屉）在别的单元的白名单里，本单元不改它们；新面板要动效时用这一对。

    /**
     * 焦点放大：1.00 → 1.025。全站卡片 / 列表行共用这一档（按钮仍是 1.01，见 WB_SOFT_FOCUS_SCALE）。
     *
     * 从 1.05 收到 1.025 是跟 am_atv 的焦点框对齐：**框**已经承担了"选中"的全部对比，
     * 卡片本身再放 5% 会显得躁；1.025 只负责让卡轻轻"顶起来"一下。
     */
    const val FocusScaleUp = 1.025f

    /** 按下的回缩（焦点态）：乘在焦点缩放之上，焦点卡按下是 1.025 × 0.972 ≈ 0.996。 */
    const val FocusScaleDown = 0.972f

    /** 按下的回缩（非焦点态）：没有焦点缩放可乘，直接 0.985。 */
    const val FocusScaleDownIdle = 0.985f

    /**
     * 焦点放大 / 回弹的弹簧：阻尼比 0.82、刚度 [FOCUS_FRAME_POSITION_STIFFNESS]（430）。
     *
     * 阻尼比 0.82 是"看得出一点回弹但不停在抖动上"的一档：比 1.0（临界阻尼）多一点生气，
     * 比旧的缩放曲线（0.55）安静得多 —— 一屏十几张卡同时换档时，欠阻尼弹簧会互相拉扯成抖动。
     * 刚度从 380 提到 430（= 全屏焦点框那条弹簧）：**框和卡必须同一时刻停稳**，
     * 否则框先到位、卡还在长，看起来像框没贴住卡。一次焦点切换因此约 170ms 内停稳。
     */
    val focusSpring: SpringSpec<Float> = spring(dampingRatio = 0.82f, stiffness = FOCUS_FRAME_POSITION_STIFFNESS)

    /**
     * 按压的 spec：90ms tween（FastOutSlowIn）。
     *
     * 用 tween 不用弹簧：按下是"命令已收到"的即时确认，必须在松开之前就到位；弹簧的停稳时间
     * 由位移决定，按得越轻停得越久，手感会漂。90ms 同时也是连按滚动期间焦点缩放的降级档
     * （[wbFocusScaleSpec] 的 compactScroll 分支）：那时焦点可能每帧换一张卡。
     */
    val pressSpec: TweenSpec<Float> = tween(90, easing = FastOutSlowInEasing)

    /** 面板出现：320ms，缓出立方（[WbEaseOutCubic]）—— 进得慢、落得稳。 */
    const val panelEnterMs = 320

    /** 面板消失：220ms，缓入立方（[WbEaseInCubic]）—— 退得比进快一档。 */
    const val panelExitMs = 220

    /** 面板出现的 spec：tween(320, EaseOutCubic)。 */
    val panelEnter: TweenSpec<Float> = tween(panelEnterMs, easing = WbEaseOutCubic)

    /** 面板消失的 spec：tween(220, EaseInCubic)。 */
    val panelExit: TweenSpec<Float> = tween(panelExitMs, easing = WbEaseInCubic)

    /** 淡入淡出的时长（毫秒）：[fadeSpec] = tween(200)。 */
    const val fadeMs = 200

    /** 淡入淡出：200ms tween（首尾同一档，没有"进快出慢"之分）。 */
    val fadeSpec: TweenSpec<Float> = tween(fadeMs)

    /** 面板进场的位移量：12dp（从下方抬起 12dp + 淡入，与 [panelEnter] 同一条曲线）。 */
    val liftDistance: Dp = 12.dp
}

/**
 * 缓出立方：CSS 的 cubic-bezier(0.215, 0.61, 0.355, 1)（ease-out-cubic）。
 *
 * 自己写而不是引用 `androidx.compose.animation.core` 里的同名 easing：这里的四个控制点是 **token**，
 * 要能被单测钉住、被 grep 到，也要能在不改任何调用点的前提下换一条曲线。
 */
val WbEaseOutCubic: Easing = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)

/** 缓入立方：CSS 的 cubic-bezier(0.55, 0.055, 0.675, 0.19)（ease-in-cubic）。 */
val WbEaseInCubic: Easing = CubicBezierEasing(0.55f, 0.055f, 0.675f, 0.19f)

// ================================================================ 焦点缩放（C 方案）

/**
 * 焦点缩放的目标值（**纯函数**）：焦点 → [WbMotion.FocusScaleUp]（1.05），常态 → 1.00。
 *
 * 抽成纯函数是为了让"焦点是 1.05、非焦点是 1.00"这条契约能被单测直接钉住，不必渲染一帧。
 */
fun wbFocusScaleTarget(focused: Boolean): Float = if (focused) WbMotion.FocusScaleUp else 1f

/**
 * 焦点缩放的曲线（**纯函数**），三个分支各自对应一种"这次移动要不要演"：
 *
 *  - [animationsEnabled] = false（系统 / 设置把动画移除）：`snap()` —— 第一帧就是目标值，一次都不演；
 *  - [compactScroll]（按住方向键连续滚动）：[WbMotion.pressSpec]（90ms）—— 连按时焦点可能每帧换一张卡，
 *    两张卡的弹簧互相拉扯就是"按住左右滚有点卡"的成因，但也不 snap（瞬切会"跳一下"）；
 *  - 其余：[WbMotion.focusSpring]，全站唯一的焦点弹簧。
 */
fun wbFocusScaleSpec(
    animationsEnabled: Boolean = true,
    compactScroll: Boolean = false,
): FiniteAnimationSpec<Float> = when {
    !animationsEnabled -> snap()
    compactScroll -> WbMotion.pressSpec
    else -> WbMotion.focusSpring
}

/**
 * 焦点缩放：**唯一入口**，返回一个可中断的 [State]。
 *
 * 用 `animateFloatAsState` 而不是 `Animatable.animateTo` 队列：在途改目标会带着当前速度继续，
 * 所以快速连按时不会排队、不会先跳到中途再重来一次（C 方案第 4 条）。
 *
 * 动画关掉时 [wbFocusScaleSpec] 给的就是 `snap()`：目标值当帧到位，没有插值，也不会有多余的重组。
 * [focusedScale] 默认是 token 档 1.05；[com.whitebear.emby.ui.components.PosterCard] 传它自己的档位，
 * 换档只改 targetValue，动画实例不变。
 */
@Composable
fun rememberFocusScale(
    focused: Boolean,
    focusedScale: Float = WbMotion.FocusScaleUp,
): State<Float> {
    val spec = wbFocusScaleSpec(
        animationsEnabled = LocalUiAnimations.current,
        compactScroll = LocalCompactScrollMotion.current,
    )
    val target = if (focused) focusedScale else 1f
    return animateFloatAsState(targetValue = target, animationSpec = spec, label = "wbFocusScale")
}

/**
 * 卡片 / 列表行的**焦点缩放图层**（C 方案唯一入口）。
 *
 * 只挂一个 `graphicsLayer`（不改测量、不参与布局），值来自 [rememberFocusScale]：焦点 1.05、常态 1.00，
 * 曲线是 [WbMotion.focusSpring]。动画关掉且不需要缩放时**一个节点都不挂**（与旧 wbScaleTo 同一条取舍）。
 *
 * 缩放会向四周溢出：父容器（LazyRow / LazyColumn）必须在交叉轴留出余量，见
 * [com.whitebear.emby.ui.components.posterRowScaleInset] 等 inset 函数。
 */
@Composable
fun Modifier.wbCardFocusScale(
    focused: Boolean,
    focusedScale: Float = WbMotion.FocusScaleUp,
): Modifier {
    if (!LocalUiAnimations.current && (!focused || focusedScale == 1f)) return this
    val scale by rememberFocusScale(focused, focusedScale)
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * 按压回缩：按住时整体乘到 [WbMotion.FocusScaleDown]（0.98），走 [WbMotion.pressSpec]（90ms）。
 *
 * 只观察、**不消费**任何事件：遥控器的 OK / Enter（`repeatCount > 0` 的重复按下不算新的一次）改变
 * 按下状态，点击语义仍然归外层的 [wbClickable] / [wbCombinedClickable]，所以两者可以挂在同一个元素上。
 * 失焦时立即复位（否则"按住 OK 换卡"会把 0.98 带到下一张卡上）。
 *
 * 触摸没有接这一层：`detectTapGestures` 会消费 down / up，和同节点上的 clickable 打架；
 * 遥控器是这台设备的主输入，触摸那份由外层 clickable 自己负责。
 *
 * 动画关掉时直接不挂图层：移除动画的语义就是"不要这层反馈"。
 */
@Composable
fun Modifier.wbPressScale(enabled: Boolean = true): Modifier {
    if (!enabled || !LocalUiAnimations.current) return this
    var pressed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // 焦点卡按下 0.972、非焦点卡按下 0.985（am_atv 的两档）：焦点卡本来就大了一圈，
    // 再按同样比例回缩会显得"陷进去"，所以它的回缩量小一点。
    val target = when {
        !pressed -> 1f
        focused -> WbMotion.FocusScaleDown
        else -> WbMotion.FocusScaleDownIdle
    }
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = wbMotionSpec(WbMotion.pressSpec),
        label = "wbPressScale",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .onFocusChanged {
            focused = it.isFocused
            if (!it.isFocused) pressed = false
        }
        .onPreviewKeyEvent { event ->
            val activate = event.key == Key.DirectionCenter ||
                event.key == Key.Enter ||
                event.key == Key.NumPadEnter
            if (activate) {
                when (event.type) {
                    KeyEventType.KeyDown -> if (event.nativeKeyEvent.repeatCount == 0) pressed = true
                    KeyEventType.KeyUp -> pressed = false
                    else -> Unit
                }
            }
            false
        }
}

/**
 * 弹簧停稳时间的解析式，只给 [WbMotion.pressMillis] 用：包络 exp(-ζ·ω·t) 衰减到 [threshold]
 * 所需的时间。做成独立对象是为了能在 JVM 单测里直接验证这条换算（[WbMotion] 自身依赖 Compose
 * 动画库，但这条公式只涉及 Float）。
 */
object MotionMath {
    /** 停稳判据：振幅衰减到目标的 1%。 */
    const val SETTLE_THRESHOLD = 0.01

    fun settleMillis(dampingRatio: Float, stiffness: Float, threshold: Double = SETTLE_THRESHOLD): Int {
        val omega = kotlin.math.sqrt(stiffness.toDouble())
        val decay = (dampingRatio * omega).coerceAtLeast(1e-3)
        return (kotlin.math.ln(1.0 / threshold) / decay * 1000.0).roundToInt()
    }
}

/**
 * Spring-animates [target] and returns it as a [State] — the single entry point for "a value that
 * moves", so no call site has to remember which spec, or that animation can be switched off.
 *
 * The initial value *is* the first [target], so nothing animates on first composition (a bar does not
 * fly in just because the screen was opened). A re-target mid-flight keeps the running velocity, so an
 * interrupted spring continues from where it was instead of restarting at rest; [initialVelocity] only
 * overrides that when a caller passes a non-zero one (a fling, a release, a continuation).
 *
 * With animations switched off (`prefs.uiAnimations == false`) this degenerates to a plain value: the
 * target is returned as-is, with no interpolator and no invalidations.
 */
@Composable
fun wbAnimate(
    target: Float,
    spec: FiniteAnimationSpec<Float> = WbMotion.standard,
    initialVelocity: Float = 0f,
): State<Float> {
    if (!LocalUiAnimations.current) {
        return remember(target) { mutableStateOf(target) }
    }
    val animatable = remember { Animatable(target) }
    LaunchedEffect(animatable, target) {
        animatable.animateTo(
            targetValue = target,
            animationSpec = spec,
            initialVelocity = if (initialVelocity != 0f) initialVelocity else animatable.velocity,
        )
    }
    return remember(animatable) {
        object : State<Float> {
            override val value: Float get() = animatable.value
        }
    }
}

/** [spec], or `snap()` when the user turned UI animation off. For a transition's float channel. */
@Composable
fun wbMotionSpec(spec: FiniteAnimationSpec<Float> = WbMotion.standard): FiniteAnimationSpec<Float> =
    if (LocalUiAnimations.current) spec else snap<Float>()

/** [spec], or `snap()` when the user turned UI animation off. For a slide's IntOffset channel. */
@Composable
fun wbMotionSlideSpec(
    spec: FiniteAnimationSpec<IntOffset> = WbMotion.standardSlide,
): FiniteAnimationSpec<IntOffset> =
    if (LocalUiAnimations.current) spec else snap<IntOffset>()

/**
 * 面板过渡的两条通道，**唯一入口**：[WbMotion.panel] 一条曲线，进和出、位移和透明度全用它。
 *
 * 之所以包一层而不是让调用点直接写 `wbMotionSpec(WbMotion.panel())`：面板过渡是"整族一个时长"
 * 这件事必须能一行 grep 出来，也让 uiAnimations=false 的 None 分支只有一处。
 */
@Composable
fun wbPanelSpec(): FiniteAnimationSpec<Float> = wbMotionSpec(WbMotion.panel())

@Composable
fun wbPanelSlideSpec(): FiniteAnimationSpec<IntOffset> = wbMotionSlideSpec(WbMotion.panel())

/** 颜色通道：开着动画时用 [WbMotion.standardColor]，关掉时一次到位（`snap`）。 */
@Composable
fun wbColorSpec(): FiniteAnimationSpec<Color> =
    if (LocalUiAnimations.current) WbMotion.standardColor else snap<Color>()

/**
 * 面板打开时的"分层"进度：0 = 面板关着，1 = 面板完全展开，中间走 [WbMotion.panel]。
 *
 * 与面板自身共用同一个时长，所以底层页面的缩放/压暗和面板的滑入是**同一条**动作的两半，而不是
 * "面板在动、背景死板"。关掉 UI 动画时直接给终值，不插值。
 */
@Composable
fun wbPanelProgress(active: Boolean): State<Float> = wbAnimate(
    target = if (active) 1f else 0f,
    spec = WbMotion.panel(),
)

/**
 * 面板打开期间底层内容的那一层：[progress] 0 → 1 时压暗（等效"内容 alpha 1.00 → 0.88"）。
 *
 * **只有压暗，没有缩放，也没有整层 alpha**——与页面过渡（[com.whitebear.emby.ui.nav.PageSlideFraction]
 * 那一族）同一条取舍：全屏缩放每帧都要按新尺寸重新采样整整一层。
 *
 * 这里还额外去掉了 alpha：给一整棵内容树设 `alpha < 1` 会让 Compose 把这一层包进一个**离屏层**，
 * 面板滑入的 420ms 里每帧都要把"一整屏内容"重新合成一遍（先画进离屏缓冲、再带 alpha 混回来）。
 * 改成在同一个绘制节点里多画一条黑色半透明 rect（[PANEL_UNDERLAY_DIM] × progress），
 * 视觉分量一致（同一屏、同一条曲线、同样的 0 → 12% 压暗），而每帧只多一次满屏填充、不需要离屏缓冲。
 *
 * 只动绘制，不动布局：底层页面不会因为面板打开而重新测量，滚动位置与焦点几何都不受影响。
 */
@Composable
fun Modifier.wbPanelUnderlay(progress: Float): Modifier {
    if (progress <= 0f) return this
    val dim = PANEL_UNDERLAY_DIM * progress
    return this.drawWithContent {
        drawContent()
        drawRect(Color.Black, alpha = dim)
    }
}

/** 底层在面板完全展开时的压暗量：12%。 */
private const val PANEL_UNDERLAY_DIM = 0.12f

/**
 * 1.00 -> [peak] -> 1.00 pulse for a waiting indicator ("正在打开…").
 *
 * A loop cannot be a spring — a spring settles by definition — so this one uses a reversible tween.
 * It is not a transition between two layout states, it is a continuous hint that something is still
 * running; with animations off it collapses to a flat 1.00 and nothing invalidates.
 */
@Composable
fun wbBreathingScale(peak: Float = 1.02f, periodMs: Int = 900): Float {
    if (!LocalUiAnimations.current) return 1f
    val transition = rememberInfiniteTransition(label = "wbBreath")
    val value by transition.animateFloat(
        initialValue = 1f,
        targetValue = peak,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMs, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "wbBreathScale",
    )
    return value
}
