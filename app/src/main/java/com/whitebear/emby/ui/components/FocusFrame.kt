package com.whitebear.emby.ui.components

import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.LocalUiAnimations
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 焦点框：全屏共享的那一圈玻璃边（照 am_atv 的 FocusFrame 做 —— 参数与观感对齐，代码自写）。
 *
 * 全站**只有一个焦点框实现**，入口也只有一个：[wbFocusableFrame]。它自己判分支：
 *
 *  - 宿主提供了 [LocalFocusFrameController] → 把焦点项的 bounds 上报给共享框（[FocusFrameOverlay]）；
 *  - 没有宿主（或总开关关掉）→ 在同一张控件上画同一圈框（单卡退化路径）。
 *
 * 两条路径共用同一组常量（[focusFramePaint] 是唯一取值口）、同一个绘制计划
 * （[singleCardFocusPlan] / [sharedFocusPlan] → [focusFrameOps]）、同一个绘制函数
 * （[drawFocusGlassFrame]），所以"退化了"只意味着少了平滑移动，观感逐像素相同。
 *
 * 几何（**框只包图片，不包文字**）：
 *  1. 测量节点挂在**图片**节点上（海报 / 剧照 / 头像 / 横版封面），不是整列：标题与副信息留在框外；
 *  2. 图片节点在整列的缩放图层**里面**，所以用两个角点 localToRoot(0,0) 与 localToRoot(w,h) 求矩形
 *     （[frameMeasuredRect]）：两个点过的是同一次变换，宽高之差就是**视觉**尺寸而不是布局尺寸；
 *  3. 框 = 这个视觉矩形按「焦点缩放 ÷ 实测比」再撑开（[frameRemainingScale]），再四边**等量**外扩
 *     [FocusFrameInset]（4dp）；圆角 = 图片圆角 × 实测比 × 剩余比 + 4dp，恒等于「图片圆角 × 焦点缩放 + 4dp」。
 *     两段相乘恒等于焦点缩放，所以弹簧跑到一半量也不会让框偏小；四边等量 = 对准，用 [frameInsets] 量；
 *  4. 描边 [FocusFrameStroke]（2.5dp），颜色是四段线性渐变玻璃边（[FocusFrameEdgeAlphas]），左上到右下；
 *  5. 内侧再一条 [FocusFrameHighlight]（0.7dp）高光，白 37% 到透明，只覆盖上半 65%，内缩 2dp；
 *  6. 框画在内容之上、不参与布局、不吃焦点（Canvas 只画）。
 *
 * 运动（照 am_atv 的 FocusFrameMotion 语义重写，见文件末尾那一节）：
 *  1. 五条通道（left / top / width / height / radius）各走一条**阻尼振子的解析解**，不是每帧欧拉积分；
 *  2. 参数固定两组、与位移距离无关：位置 430 / 0.88，尺寸与圆角 500 / 0.92；没有速度上限；
 *  3. 一次到位（snap）只有三种触发：第一次出现、宿主明说 followImmediately、目标可见但不透明度还是 0；
 *  4. 同一 key 的坐标变化（滚动）把弹簧连同速度整体平移到新锚点 —— 框贴住卡片，且不打断滑行；
 *     换 key 永远走弹簧；中途改目标不重置时钟、不丢速度。
 * 不透明度单独按 0.065s 时间常数做指数衰减，不是线性淡入淡出。
 */

/** 共享焦点框总开关：置 false 即一键退回"每张卡自己画框"的单卡方案（观感不变）。 */
const val FOCUS_FRAME_SHARED = true

/** 框相对焦点项向外扩的距离：4dp（am_atv 同值）。 */
val FocusFrameInset: Dp = 4.dp

/** 玻璃边框宽：2.5dp。 */
val FocusFrameStroke: Dp = 2.5.dp

/** 内侧高光宽：0.7dp。 */
val FocusFrameHighlight: Dp = 0.7.dp

/** 内侧高光离框边的内缩量：2dp。 */
val FocusFrameHighlightInset: Dp = 2.dp

/** 内侧高光只覆盖框高的上半 65%（下半段透明，光是"从上面打下来的"）。 */
const val FOCUS_FRAME_HIGHLIGHT_COVER = 0.65f

/** 内侧高光起点：白 37%。 */
const val FOCUS_FRAME_HIGHLIGHT_ALPHA = 0.37f

/** 四段玻璃边的冷白（第二段 #E0F4FF）。 */
val FocusFrameCoolWhite = Color(0xFFE0F4FF)

/**
 * 玻璃边的四段 alpha：左上白 96% → 冷白 66% → 白 23% → 白 12%，沿左上到右下线性铺开。
 *
 * 不均匀的光照才是"玻璃"的特征：光在左上，右下冷而安静。四个数是 token，单测直接钉住。
 */
val FocusFrameEdgeAlphas: List<Float> = listOf(0.96f, 0.66f, 0.23f, 0.12f)

/**
 * 位置（left / top）通道的刚度与阻尼比：430 / 0.88（参考实现同值）。
 *
 * 五条通道**固定两组参数**，与位移距离无关：位置一组，尺寸与圆角一组。
 * ζ = 0.88 的解析解首次过冲量是位移的 e^(-πζ/√(1-ζ²)) = 0.297%（1200px ≈ 3.6px），一次到位；
 * 这也正是参考实现"不做距离分档"的原因：固定一组参数本身就不会甩。
 */
const val FOCUS_FRAME_POSITION_STIFFNESS = 430f
const val FOCUS_FRAME_POSITION_DAMPING = 0.88f

/** 尺寸（width / height）与圆角（radius）通道的刚度与阻尼比：500 / 0.92（参考实现同值）。 */
const val FOCUS_FRAME_SIZE_STIFFNESS = 500f
const val FOCUS_FRAME_SIZE_DAMPING = 0.92f

/**
 * 收敛阈值：离目标不到 0.05px **且**速度不到 0.5px/s → 吸附到目标、速度清零，
 * 该通道这一帧之后不再参与 moving 判定（参考实现同值）。
 */
const val FOCUS_FRAME_SETTLE_DISTANCE_PX = 0.05f
const val FOCUS_FRAME_SETTLE_VELOCITY_PX_PER_S = 0.5f

/** 不透明度的时间常数（秒）：65ms 后剩 e^(-1) ≈ 37%（参考实现同值）。 */
const val FOCUS_FRAME_OPACITY_SECONDS = 0.065f

/** 不透明度的收敛阈值：与目标的差不到 0.002 就吸附（参考实现同值）。 */
const val FOCUS_FRAME_OPACITY_EPSILON = 0.002f

/**
 * 单帧最大步长（秒）：解析解对任意步长都稳定，这一条只防病态输入
 * （例如从后台回来一帧几百毫秒把框瞬移半屏），0.25s 与参考实现同值。
 */
const val FOCUS_FRAME_MAX_STEP_SECONDS = 0.25f

// ================================================================ 纯函数：几何

/**
 * 焦点项的视觉外接矩形：卡片用 graphicsLayer 缩放，布局 bounds 不变，所以按 [scale] 绕自身中心撑开。
 *
 * 前提（全站成立，见 Motion.kt / Focus.kt 的缩放图层）：**变换原点是中心**。
 * 全站没有任何一处改过 transformOrigin，默认就是 [androidx.compose.ui.graphics.TransformOrigin.Center]，
 * 所以"绕中心撑开"与屏幕上的实际视觉效果逐像素一致。若以后有人把原点改成左上，
 * 这里必须跟着改，否则框会整体偏移 —— [FocusFrameController] 的自检日志会把它打成 WARN。
 *
 * 四边扩张量严格相等（left == right、top == bottom），这是 [frameInsets] 断言的东西。
 */
fun frameVisualBounds(bounds: Rect, scale: Float): Rect {
    if (scale == 1f) return bounds
    val dx = bounds.width * (scale - 1f) / 2f
    val dy = bounds.height * (scale - 1f) / 2f
    return Rect(bounds.left - dx, bounds.top - dy, bounds.right + dx, bounds.bottom + dy)
}

/** 框的目标矩形 = [frameVisualBounds] 再向外扩 [insetPx]（就是那 4dp）。 */
fun frameTargetRect(bounds: Rect, scale: Float, insetPx: Float): Rect {
    val visual = frameVisualBounds(bounds, scale)
    return Rect(
        visual.left - insetPx,
        visual.top - insetPx,
        visual.right + insetPx,
        visual.bottom + insetPx,
    )
}

/**
 * 四边内缩量（px）：正数 = 框在卡片外面（外扩），负数 = 框压在卡片里面。
 *
 * 这是"框有没有对准"的唯一度量：四边**等量**才是对准的。用 [isSymmetric] 判，
 * 容差 [tolerancePx] 按 px 给（[frameSymmetryTolerancePx] 把 0.5dp 换成 px）。
 */
data class FrameInsets(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    /** 左右差（px）：对准时恒为 0。 */
    val horizontalSkew: Float get() = abs(left - right)

    /** 上下差（px）：对准时恒为 0。 */
    val verticalSkew: Float get() = abs(top - bottom)

    /** 四边是否等量（左右差与上下差都在 [tolerancePx] 以内）。 */
    fun isSymmetric(tolerancePx: Float): Boolean =
        horizontalSkew <= tolerancePx && verticalSkew <= tolerancePx
}

/** 框相对卡片四边的内缩量（**纯函数**）：[bounds] = 卡片矩形，[frameRect] = 框矩形。 */
fun frameInsets(bounds: Rect, frameRect: Rect): FrameInsets = FrameInsets(
    left = bounds.left - frameRect.left,
    top = bounds.top - frameRect.top,
    right = frameRect.right - bounds.right,
    bottom = frameRect.bottom - bounds.bottom,
)

/** 对称性容差：0.5dp（半个 dp 的偏心看不出来，1dp 就能看出来）。 */
const val FRAME_SYMMETRY_TOLERANCE_DP = 0.5f

/** [FRAME_SYMMETRY_TOLERANCE_DP] 转 px。 */
fun frameSymmetryTolerancePx(density: Density): Float =
    with(density) { FRAME_SYMMETRY_TOLERANCE_DP.dp.toPx() }

/**
 * 焦点框的测量口径：两个**角点**（root 坐标）→ 一个矩形（**纯函数**）。
 *
 * 为什么是两个角点、而不是 `positionInRoot() + size`：`localToRoot` 会把祖先 graphicsLayer 的
 * 缩放与位移一起算进来，而 `size` 永远是**不缩放**的布局尺寸。两个角点过的是同一次变换，
 * 所以宽高之差就是屏幕上的真实（视觉）尺寸 —— 图片被整列缩放时，框量到的正是图片那一块。
 */
fun frameMeasuredRect(topLeftInRoot: Offset, bottomRightInRoot: Offset): Rect = Rect(
    topLeftInRoot.x,
    topLeftInRoot.y,
    bottomRightInRoot.x,
    bottomRightInRoot.y,
)

/** 实测视觉缩放比 = 测量宽 ÷ 布局宽。测量点在缩放层外面时恒为 1（框自己按焦点缩放撑开）。 */
fun frameVisualScale(measured: Rect, layoutSize: Size): Float =
    if (layoutSize.width <= 0f) 1f else measured.width / layoutSize.width

/** 图片圆角跟着视觉缩放走：20dp × 1.025 = 20.5dp（单测钉住这一条）。 */
fun frameVisualCorner(cornerPx: Float, visualScale: Float): Float = cornerPx * visualScale

/**
 * 框还需要**自己**撑开多少 = 焦点缩放 ÷ 实测比（**纯函数**）。
 *
 * 实测矩形已经含了"到此刻为止"的缩放（弹簧可能还在跑），再由这一比撑到"焦点缩放"为止；
 * 两段乘起来恒等于焦点缩放本身，所以框的落点与**测量时刻无关** ——
 * 弹簧跑到一半量到的矩形，算出来的目标仍然是停稳后的那个矩形。
 */
fun frameRemainingScale(focusScale: Float, visualScale: Float): Float =
    if (visualScale <= 0f) focusScale else focusScale / visualScale

/**
 * 把"测量到的视觉矩形"反解成"布局矩形"（**纯函数**，保留）。
 *
 * 依据：缩放中心不动 → 视觉矩形与布局矩形**同心**，所以
 * 布局左上 = 视觉左上 + (视觉尺寸 − 布局尺寸) / 2。
 *
 * 两角点测量（[frameMeasuredRect]）之后这里本来就应该**恒等**：测出来的就是视觉矩形，
 * 反解回去与布局尺寸自洽。所以它现在的职责是**自检**而不是兜底 ——
 * 反解出的矩形若与实测矩形不同心，说明变换原点不是中心（[frameSelfCheck] 把它打成 WARN）。
 * 老写法（positionInRoot + size 混搭）当年靠它兜底，现在由两角点从源头解决。
 *
 * 测量节点在缩放层外面时两个尺寸相等，这个函数是恒等变换（不会改动任何既有数值）。
 */
fun frameLayoutBounds(measured: Rect, layoutSize: Size): Rect {
    val dx = (measured.width - layoutSize.width) / 2f
    val dy = (measured.height - layoutSize.height) / 2f
    val left = measured.left + dx
    val top = measured.top + dy
    return Rect(left, top, left + layoutSize.width, top + layoutSize.height)
}

/** 4dp（[FocusFrameInset]）转 px。纯函数：单测喂 Density(2f) 就能钉住"4dp = 8px"。 */
fun frameInsetPx(inset: Dp = FocusFrameInset, density: Density): Float = with(density) { inset.toPx() }

/** 实测比与焦点缩放的容差：2%（再小肉眼分不出来，再大框就明显没贴合图片）。 */
const val FOCUS_FRAME_SCALE_TOLERANCE = 0.02f

/**
 * 一次测量的自检结论（[frameSelfCheck] 的产物）：
 * 四边是否等量、实测比是否就是焦点缩放、反解是否与实测同心。
 */
class FrameSelfCheck(
    val insets: FrameInsets,
    val symmetric: Boolean,
    val scaleOk: Boolean,
    val concentric: Boolean,
)

/**
 * 焦点框自检（**纯函数**）：真机上那一行日志的全部数字都由它算出来。
 *
 *  - [insets]：框相对**实测视觉矩形**四边各多出去多少 —— 四边等量才是对准的，
 *    实测比与焦点缩放相符时它恒等于 4dp 外扩；
 *  - [scaleOk]：测量点在缩放层里面时实测比应当就是焦点缩放；在层外时实测比恒为 1、
 *    撑开由框自己做，所以此时"该有的比"也是 1（不会给按钮 / 设置行刷 WARN）；
 *  - [concentric]：[frameLayoutBounds] 反解出来的布局矩形必须与实测矩形同心，否则变换原点不是中心。
 */
fun frameSelfCheck(
    measured: Rect,
    layoutSize: Size,
    focusScale: Float,
    insetPx: Float,
    tolerancePx: Float,
): FrameSelfCheck {
    val visualScale = frameVisualScale(measured, layoutSize)
    val insets = frameInsets(
        measured,
        frameTargetRect(measured, frameRemainingScale(focusScale, visualScale), insetPx),
    )
    val expected = if (abs(visualScale - 1f) <= FOCUS_FRAME_SCALE_TOLERANCE) 1f else focusScale
    val recovered = frameLayoutBounds(measured, layoutSize)
    return FrameSelfCheck(
        insets = insets,
        symmetric = insets.isSymmetric(tolerancePx),
        scaleOk = abs(visualScale - expected) <= FOCUS_FRAME_SCALE_TOLERANCE,
        concentric = abs(recovered.center.x - measured.center.x) <= tolerancePx &&
            abs(recovered.center.y - measured.center.y) <= tolerancePx,
    )
}

// ================================================================ 纯函数：绘制计划（两条路径共用）

/**
 * 焦点框的全部笔宽 / 外扩量（px）。**唯一取值口**：[focusFramePaint]。
 *
 * 共享框与单卡框都从这一个对象取数，所以"两套参数"在类型上就不可能出现：
 * [FocusFrameOverlay] 用它，[wbFocusableFrame] 的退化路径也用它。
 */
@Stable
class FocusFramePaint(
    val insetPx: Float,
    val strokePx: Float,
    val highlightPx: Float,
    val highlightInsetPx: Float,
)

/** 建造 [FocusFramePaint]：所有 dp 常量在这一处转 px（两条路径唯一的换算点）。 */
fun focusFramePaint(density: Density): FocusFramePaint = FocusFramePaint(
    insetPx = frameInsetPx(FocusFrameInset, density),
    strokePx = with(density) { FocusFrameStroke.toPx() },
    highlightPx = with(density) { FocusFrameHighlight.toPx() },
    highlightInsetPx = with(density) { FocusFrameHighlightInset.toPx() },
)

/** 一次绘制的完整描述：矩形 + 圆角 + 笔宽。两条路径产出的都是它。 */
@Stable
class FocusFrameDrawPlan(
    val rect: Rect,
    val cornerPx: Float,
    val paint: FocusFramePaint,
)

/**
 * 共享框的计划（**布局矩形版**）：bounds 按 scale 撑开、外扩 [FocusFramePaint.insetPx]，圆角同步长出同样的量。
 *
 * 生产路径走的是 [measuredFocusPlan]（视觉矩形 + 剩余比）；这一支留在纯函数层做交叉校验 ——
 * 同一张图"布局矩形 × 焦点缩放"与"视觉矩形 × 剩余比"必须给出同一个矩形。
 */
fun sharedFocusPlan(
    bounds: Rect,
    scale: Float,
    itemCornerPx: Float,
    paint: FocusFramePaint,
): FocusFrameDrawPlan = FocusFrameDrawPlan(
    rect = frameTargetRect(bounds, scale, paint.insetPx),
    cornerPx = itemCornerPx * scale + paint.insetPx,
    paint = paint,
)

/**
 * 单卡退化路径的计划：控件自身的绘制尺寸按 [scale] 撑开，再外扩 [FocusFramePaint.insetPx]。
 *
 * [scale] = "还差多少撑开"（[frameRemainingScale]）：节点在祖先缩放图层里面时，图层已经把那几个
 * 像素一起放大了，自己只补差额；在层外时实测比是 1，补的就是焦点缩放本身 —— 与共享路径同一个公式。
 * 每帧由 [wbSingleCardFocusFrame] 按实测比传入；scale = 1 时就是"框贴着控件"。
 *
 * 与 [sharedFocusPlan] 用同一套外扩语义（同一个 [frameTargetRect]），所以同一张卡两条路径
 * **逐像素等价**（单测比对 [focusFrameOps] 完全相等）。
 */
fun singleCardFocusPlan(
    sizePx: Size,
    itemCornerPx: Float,
    paint: FocusFramePaint,
    scale: Float = 1f,
): FocusFrameDrawPlan = FocusFrameDrawPlan(
    rect = frameTargetRect(Rect(0f, 0f, sizePx.width, sizePx.height), scale, paint.insetPx),
    cornerPx = itemCornerPx * scale + paint.insetPx,
    paint = paint,
)

/**
 * 共享框的目标，**从一次测量直接算出来**（**纯函数**：上报端与单测共用这一个口径）。
 *
 * 三项各管一件事，合起来保证"框 = 图片的视觉矩形 + 四边 4dp"：
 *  - [FocusFrameTarget.bounds] = 两角点量到的**视觉**矩形（已含祖先缩放）；
 *  - [FocusFrameTarget.cornerPx] = 图片圆角 × 实测比（20dp × 1.025 = 20.5dp）；
 *  - [FocusFrameTarget.scale] = 只差"还多少"（[frameRemainingScale]），弹簧跑一半量也不缩水。
 */
fun measuredFocusTarget(
    key: Any,
    measured: Rect,
    visualScale: Float,
    itemCornerPx: Float,
    focusScale: Float,
): FocusFrameTarget = FocusFrameTarget(
    key = key,
    bounds = measured,
    cornerPx = frameVisualCorner(itemCornerPx, visualScale),
    scale = frameRemainingScale(focusScale, visualScale),
)

/** 一次上报最终要画的两个数：矩形 + 圆角（[FocusFrameMotion] 与 [measuredFocusPlan] 共用同一个算法）。 */
class FocusFrameGoals(val rect: Rect, val cornerPx: Float)

/** 目标 → 落点：矩形按剩余比撑开、四边各外扩 [insetPx]；圆角同乘剩余比再加外扩量。 */
fun focusFrameGoals(target: FocusFrameTarget, insetPx: Float): FocusFrameGoals = FocusFrameGoals(
    rect = frameTargetRect(target.bounds, target.scale, insetPx),
    cornerPx = target.cornerPx * target.scale + insetPx,
)

/**
 * 共享框的绘制计划：与 [singleCardFocusPlan] 同一套外扩语义（同一个 [frameTargetRect]、
 * 同一个"圆角 × 比例 + 外扩"），所以同一张图片两条路径产出的图元**逐字段相等**（单测钉住）。
 */
fun measuredFocusPlan(target: FocusFrameTarget, paint: FocusFramePaint): FocusFrameDrawPlan {
    val goals = focusFrameGoals(target, paint.insetPx)
    return FocusFrameDrawPlan(rect = goals.rect, cornerPx = goals.cornerPx, paint = paint)
}

/** 一次绘制里的两个图元：玻璃边 + 内侧高光。 */
enum class FocusFrameOpKind { EDGE, HIGHLIGHT }

/** 一个图元（框的局部坐标）：两条路径都只由 [focusFrameOps] 产出，绘制函数只解释它。 */
@Stable
class FocusFrameOp(
    val kind: FocusFrameOpKind,
    val topLeft: Offset,
    val size: Size,
    val cornerPx: Float,
    val strokePx: Float,
) {
    // 单测要按值比较两份计划，逐字段写清楚（@Stable 的普通类不会自动给 equals）。
    override fun equals(other: Any?): Boolean = other is FocusFrameOp &&
        kind == other.kind &&
        topLeft == other.topLeft &&
        size == other.size &&
        cornerPx == other.cornerPx &&
        strokePx == other.strokePx

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + topLeft.hashCode()
        result = 31 * result + size.hashCode()
        result = 31 * result + cornerPx.hashCode()
        result = 31 * result + strokePx.hashCode()
        return result
    }
}

/**
 * 把计划展开成图元（**纯函数**，单测比对两条路径等价的地方）：
 * 玻璃边永远是第一个，内侧高光在框够大的时候才有第二个。
 */
fun focusFrameOps(plan: FocusFrameDrawPlan): List<FocusFrameOp> {
    val paint = plan.paint
    if (plan.rect.width <= 0f || plan.rect.height <= 0f) return emptyList()
    val ops = ArrayList<FocusFrameOp>(2)
    ops += FocusFrameOp(
        kind = FocusFrameOpKind.EDGE,
        topLeft = Offset.Zero,
        size = Size(plan.rect.width, plan.rect.height),
        cornerPx = plan.cornerPx.coerceAtLeast(0f),
        strokePx = paint.strokePx,
    )
    val innerWidth = (plan.rect.width - paint.highlightInsetPx * 2f).coerceAtLeast(0f)
    val innerHeight = (plan.rect.height - paint.highlightInsetPx * 2f).coerceAtLeast(0f)
    if (innerWidth > 0f && innerHeight > 0f) {
        ops += FocusFrameOp(
            kind = FocusFrameOpKind.HIGHLIGHT,
            topLeft = Offset(paint.highlightInsetPx, paint.highlightInsetPx),
            size = Size(innerWidth, innerHeight),
            cornerPx = (plan.cornerPx - paint.highlightInsetPx).coerceAtLeast(0f),
            strokePx = paint.highlightPx,
        )
    }
    return ops
}

// ================================================================ 控制器

/**
 * 一个焦点项的几何：**视觉** bounds（两角点量到的，已含祖先缩放）、同一比例的圆角、还差多少撑开。
 *
 * 存视觉矩形而不是布局矩形：测量点是图片节点本身，它在整列的缩放图层里面，
 * 所以量到的就是屏幕上那一块；[scale] 只剩"焦点缩放 ÷ 实测比"这一点尾巴（见 [measuredFocusTarget]）。
 */
@Stable
class FocusFrameTarget(
    val key: Any,
    val bounds: Rect,
    val cornerPx: Float,
    val scale: Float,
)

/**
 * 全屏唯一的焦点框状态：谁被选中（[state]）由控件上报，画在哪里由 [FocusFrameOverlay] 决定。
 *
 * 用 staticCompositionLocalOf 提供：这个对象在整棵树里恒定，放进去一次就再也不换，
 * 所以它变化时不会触发任何重组 —— [state] 只在帧循环与绘制里被读到，滚动时最多多一次重绘。
 */
@Stable
class FocusFrameController {
    /** 当前目标；null = 屏幕上没有焦点项（框淡出）。 */
    var state by mutableStateOf<FocusFrameTarget?>(null)
        private set

    /**
     * 上报一个焦点项（几何口径见 [measuredFocusTarget]）：[FocusFrameTarget.bounds] 是**视觉**矩形
     * （两角点量到的），[FocusFrameTarget.cornerPx] 已乘过实测比，[FocusFrameTarget.scale] 只剩"还差多少"。
     *
     * 同一目标、坐标变化不足 0.75px 时不写状态：滚动停下后的重复布局回调不该产生任何失效。
     */
    fun report(target: FocusFrameTarget) {
        val bounds = target.bounds
        if (bounds.width <= 0f || bounds.height <= 0f) return
        val current = state
        if (current != null &&
            current.key === target.key &&
            abs(current.bounds.left - bounds.left) < STATE_EPSILON_PX &&
            abs(current.bounds.top - bounds.top) < STATE_EPSILON_PX &&
            abs(current.bounds.width - bounds.width) < STATE_EPSILON_PX &&
            abs(current.bounds.height - bounds.height) < STATE_EPSILON_PX &&
            abs(current.cornerPx - target.cornerPx) < STATE_EPSILON_PX &&
            current.scale == target.scale
        ) {
            return
        }
        state = target
    }

    /** 字段版上报：等价于现搭一个 [FocusFrameTarget] 再交给 [report]。 */
    fun report(key: Any, bounds: Rect, cornerPx: Float, scale: Float = 1f) {
        report(FocusFrameTarget(key, bounds, cornerPx, scale))
    }

    /** 清除目标：只清自己那一个（A 失焦与 B 得焦会同时发生，晚到的 clear 不能把 B 的框抹掉）。 */
    fun clear(key: Any) {
        if (state?.key === key) state = null
    }
}

/** 有值的宿主 = 共享框在跑；null（默认）= 没有共享框，控件退回单卡玻璃框。 */
val LocalFocusFrameController = staticCompositionLocalOf<FocusFrameController?> { null }

/** 宿主建造控制器：总开关关掉时给 null（于是 [wbFocusableFrame] 走单卡退化路径）。 */
@Composable
fun rememberFocusFrameController(): FocusFrameController? {
    if (!FOCUS_FRAME_SHARED) return null
    return remember { FocusFrameController() }
}

/**
 * 共享框要不要接管（**纯函数**，两个输入就是两条退化条件）：
 * 总开关 [FOCUS_FRAME_SHARED] 与"宿主有没有提供 controller"同时成立才走共享路径。
 */
fun focusFrameUsesShared(hasController: Boolean): Boolean = FOCUS_FRAME_SHARED && hasController

// ================================================================ 唯一入口

/**
 * 全站唯一的焦点视觉入口：**任何可获得焦点的控件都挂它这一个**。
 *
 * 调用点不写两套 —— 共享框可用就上报 bounds，不可用就在控件自己身上画同一圈框：
 *
 *  - 共享路径：只在 [focused] 时挂 onGloballyPositioned —— 全屏恒为一个布局回调，
 *    不是每卡一个（首页那行 perCardMeasures 的护栏继续成立）。失焦时 DisposableEffect
 *    顺手 clear，A 到 B 的切换在同一帧里完成 from 到 to 的交接，中间不会空一帧。
 *  - 退化路径（没有 controller / 总开关关掉）：画在控件自己身上，参数与共享框逐位相同。
 *
 * ⚠ 挂载位置（用户「选中框会框住图底下的字」的修复点）：
 *   ① 有图片的控件挂在**图片节点**上（海报 / 剧照 / 头像 / 横版封面），不是整列 ——
 *      框只包图片，标题与副信息留在框外；
 *   ② 图片节点通常落在整列的缩放图层**里面**，这是**对的**：两角点（[frameMeasuredRect]）
 *      量到的正是图片此刻的视觉矩形，框跟着图片走，不跟文字走；
 *   ③ 仍然排在 .clip(shape) **之前**（链上越靠前越外层），否则退化路径那 4dp 外扩会被自己的圆角裁掉。
 * 纯文字控件（按钮 / 设置行 / 键盘键）本来就没有图片可包，继续挂在控件自身最外层。
 *
 * 早年挂错的那一刻（positionInRoot 被缩放、size 不被缩放，两个数混起来）已经不可能再发生：
 * 两个角点过的是同一次变换，宽高之差就是视觉尺寸；[frameLayoutBounds] 留给自检证明同心。
 *
 * @param key 控件身份（remember 出来的稳定对象）：跨重组不变，回收时自动 clear。
 * @param cornerRadius 控件自己的圆角（布局尺寸下的那个）；[pill] = true 时忽略它，按尺寸取半高（胶囊）。
 * @param scale 该控件焦点态的视觉缩放目标值（不是动画中间值）：框按"焦点缩放 ÷ 实测比"补足剩下的量。
 */
@Composable
fun Modifier.wbFocusableFrame(
    key: Any,
    cornerRadius: Dp = WbSoftCardCorner,
    scale: Float = WbMotion.FocusScaleUp,
    focused: Boolean = true,
    pill: Boolean = false,
): Modifier {
    val host = LocalFocusFrameController.current
    // 两条退化条件都在这一行判完：宿主没提供 controller，或者总开关关掉。
    if (host == null || !focusFrameUsesShared(hasController = true)) {
        return this.wbSingleCardFocusFrame(focused, cornerRadius, scale, key, pill)
    }
    if (!focused) return this
    DisposableEffect(host, key) {
        onDispose { host.clear(key) }
    }
    val density = LocalDensity.current
    val cornerPx = with(density) { cornerRadius.toPx() }
    val paint = remember(density) { focusFramePaint(density) }
    val tolerancePx = frameSymmetryTolerancePx(density)
    val label = remember(key) { focusFrameLabel(key) }
    val selfCheck = remember { FocusFrameSelfCheck() }
    return this.onGloballyPositioned { coordinates ->
        val layoutSize = Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())
        // 两个角点各过一次 localToRoot：祖先 graphicsLayer 的缩放与位移都算进来了，
        // 于是这一个矩形的宽高就是**视觉**尺寸（布局尺寸绝不参与拼接）。
        val measured = frameMeasuredRect(
            topLeftInRoot = coordinates.localToRoot(Offset.Zero),
            bottomRightInRoot = coordinates.localToRoot(Offset(layoutSize.width, layoutSize.height)),
        )
        if (measured.width <= 0f || measured.height <= 0f) return@onGloballyPositioned
        val visualScale = frameVisualScale(measured, layoutSize)
        // 胶囊 = 半高：圆形头像的圆角与"视觉比"一起走，量到的仍是正圆（同比缩放）。
        val itemCornerPx = if (pill) min(layoutSize.width, layoutSize.height) / 2f else cornerPx
        host.report(measuredFocusTarget(key, measured, visualScale, itemCornerPx, scale))
        if (selfCheck.shouldLog(key, measured, visualScale)) {
            val check = frameSelfCheck(measured, layoutSize, scale, paint.insetPx, tolerancePx)
            val line = focusFrameSelfCheckLine(label, measured, layoutSize, check)
            when {
                !check.symmetric -> Log.w(FOCUS_FRAME_TAG, line + " ← 四边不等量：框偏了")
                !check.scaleOk -> Log.w(FOCUS_FRAME_TAG, line + " ← 实测缩放与焦点缩放不符")
                !check.concentric -> Log.w(FOCUS_FRAME_TAG, line + " ← 反解不同心：变换原点不是中心")
                else -> Log.i(FOCUS_FRAME_TAG, line)
            }
        }
    }
}

/**
 * 共享路径上报端的自检闸门：**只在目标 / 几何真的变化时**返回 true
 * （滚动停下后的重复布局回调一行都不写，也没有每帧开销）。
 *
 * 缩放比也算进"几何"：弹簧跑到一半时量到的矩形与停稳后的不同，两行都要留在设备日志里。
 */
internal class FocusFrameSelfCheck {
    private var key: Any? = null
    private var measured: Rect? = null
    private var visualScale = 0f

    fun shouldLog(key: Any, measured: Rect, visualScale: Float): Boolean {
        val previous = this.measured
        if (previous != null &&
            this.key === key &&
            sameRect(previous, measured) &&
            abs(this.visualScale - visualScale) < SCALE_EPSILON
        ) {
            return false
        }
        this.key = key
        this.measured = measured
        this.visualScale = visualScale
        return true
    }
}

/** 自检闸门里"缩放比变没变"的容差：千分之一（远小于任何可见差异，又不会因 float 噪声每帧重打）。 */
private const val SCALE_EPSILON = 0.001f

private fun sameRect(a: Rect, b: Rect): Boolean =
    abs(a.left - b.left) < STATE_EPSILON_PX &&
        abs(a.top - b.top) < STATE_EPSILON_PX &&
        abs(a.width - b.width) < STATE_EPSILON_PX &&
        abs(a.height - b.height) < STATE_EPSILON_PX

/**
 * 单卡退化路径：在控件自己身上画同一圈玻璃框。
 *
 * 走 drawWithContent：框画在内容之上，且不参与布局（一个像素都不改尺寸 / 位置）。
 * 绘制计划来自 [singleCardFocusPlan]，与共享框的 [sharedFocusPlan] 共用同一个 [drawFocusGlassFrame]。
 */
@Composable
private fun Modifier.wbSingleCardFocusFrame(
    focused: Boolean,
    cornerRadius: Dp,
    scale: Float,
    key: Any,
    pill: Boolean,
): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = wbMotionSpec(WbMotion.focusSpring),
        label = "wbSingleCardFocusFrame",
    )
    // 退化路径照样打日志（共享=否）：控件自己画框时没有"统一的移动时长"，记 -1；
    // 这样设备上看到哪一行就知道现在跑的是哪套路径。
    val label = remember(key) { focusFrameLabel(key) }
    val logged = remember { arrayOfNulls<String>(1) }
    SideEffect {
        val now = if (focused) label else null
        if (now != null && now != logged[0]) {
            logged[0] = now
            Log.i("WBEmby", focusFrameLogLine(shared = false, target = now, moveMs = -1L))
        }
    }
    if (alpha <= 0.01f) return this
    val density = LocalDensity.current
    val paint = remember(density) { focusFramePaint(density) }
    val cornerPx = with(density) { cornerRadius.toPx() }
    // 本节点若落在某个祖先的缩放图层里（图片节点就是这种情况），图层会替我们把框一起放大，
    // 所以先量一次实测比，自己只补「焦点缩放 ÷ 实测比」那一点 —— 与共享路径同一个公式。
    val visualScale = remember { mutableFloatStateOf(1f) }
    return this
        .onGloballyPositioned { coordinates ->
            val layoutSize = Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())
            val measured = frameMeasuredRect(
                topLeftInRoot = coordinates.localToRoot(Offset.Zero),
                bottomRightInRoot = coordinates.localToRoot(Offset(layoutSize.width, layoutSize.height)),
            )
            visualScale.floatValue = frameVisualScale(measured, layoutSize)
        }
        .drawWithContent {
            drawContent()
            val itemCorner = if (pill) min(size.width, size.height) / 2f else cornerPx
            drawFocusGlassFrame(
                singleCardFocusPlan(size, itemCorner, paint, frameRemainingScale(scale, visualScale.floatValue)),
                alpha,
            )
        }
}

// ================================================================ 全屏唯一的那一个框

/**
 * 全屏唯一的焦点框。宿主的用法：Box { 内容; FocusFrameOverlay() } —— 放最后一个子节点，
 * 于是它画在内容之上；它是 Canvas，不参与布局、不挂焦点、不吃按键。
 *
 * ⚠ 它读的是 [LocalFocusFrameController]，必须**和内容处在同一个 provider 作用域里**
 * （放在 provider 外面读到的就是外层的 null，一个节点都不组合 → 整页没有框）。
 *
 * 采样不在组合里发生：帧循环只写 [FocusFrameMotion] 的 snapshot state，Canvas 在绘制阶段
 * 读它 —— 所以焦点移动 / 滚动都只失效一次绘制，不会重组任何控件。
 */
@Composable
fun FocusFrameOverlay(controller: FocusFrameController? = LocalFocusFrameController.current) {
    if (controller == null || !focusFrameUsesShared(hasController = true)) return
    val density = LocalDensity.current
    val animations = LocalUiAnimations.current
    val motion = remember { FocusFrameMotion() }
    val paint = remember(density) { focusFramePaint(density) }

    LaunchedEffect(controller, animations, paint) {
        var previousNanos = 0L
        var observed: FocusFrameTarget? = null
        var loggedKey: Any? = null
        var moveStartNanos = -1L
        var pendingLabel: String? = null
        while (isActive) {
            val target = controller.state
            // 停稳且目标没变：挂起等下一次上报，一帧回调都不烧。
            if (!motion.moving && target === observed) {
                snapshotFlow { controller.state }.first { it !== observed }
                previousNanos = 0L
                continue
            }
            observed = target
            val key = target?.key
            if (key !== loggedKey) {
                // 只在目标变化时记一行：起点时间取下一帧，避免把等待时间算进"移动"。
                loggedKey = key
                pendingLabel = key?.let { focusFrameLabel(it) }
                moveStartNanos = -1L
            }
            withFrameNanos { now ->
                // 用真实帧间隔（纳秒）：解析解对任意步长稳定，掉帧不会改变曲线形状。
                val deltaNanos = if (previousNanos == 0L) 0L else now - previousNanos
                previousNanos = now
                if (moveStartNanos < 0L) moveStartNanos = now
                val moving = motion.advance(
                    deltaNanos = deltaNanos,
                    target = target,
                    insetPx = paint.insetPx,
                    animate = animations,
                )
                val label = pendingLabel
                if (!moving && label != null) {
                    pendingLabel = null
                    Log.i(
                        "WBEmby",
                        focusFrameLogLine(
                            shared = true,
                            target = label,
                            moveMs = (now - moveStartNanos) / 1_000_000L,
                        ),
                    )
                }
            }
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        val opacity = motion.opacity.floatValue
        if (opacity <= 0.01f) return@Canvas
        val left = motion.left.floatValue
        val top = motion.top.floatValue
        val width = motion.width.floatValue
        val height = motion.height.floatValue
        if (width <= 0f || height <= 0f) return@Canvas
        drawFocusGlassFrame(
            FocusFrameDrawPlan(
                rect = Rect(left, top, left + width, top + height),
                cornerPx = motion.corner.floatValue,
                paint = paint,
            ),
            opacity,
        )
    }
}

/**
 * 画一圈玻璃焦点框：**全站唯一的绘制实现**（共享框与单卡框都走它）。
 *
 * 只动 transform + alpha：
 *  - 位置靠 withTransform { translate }，两种刷子的渐变定义在框的局部坐标里（0,0 到 w,h），
 *    于是移动时 shader 不需要重建（[ShaderBrush] 按尺寸缓存）；
 *  - 透明度靠 drawRoundRect(alpha = ...)，颜色本身是常量，不每帧 new Color / new Brush；
 *  - 不建 Path、不重绘位图：drawRoundRect 直接画圆角矩形，图元由 [focusFrameOps] 给。
 */
fun DrawScope.drawFocusGlassFrame(plan: FocusFrameDrawPlan, alpha: Float) {
    if (alpha <= 0.01f) return
    val ops = focusFrameOps(plan)
    if (ops.isEmpty()) return
    withTransform({ translate(plan.rect.left, plan.rect.top) }) {
        ops.forEach { op ->
            val brush = when (op.kind) {
                FocusFrameOpKind.EDGE -> FocusFrameEdgeBrush
                FocusFrameOpKind.HIGHLIGHT -> FocusFrameHighlightBrush
            }
            drawRoundRect(
                brush = brush,
                topLeft = op.topLeft,
                size = op.size,
                cornerRadius = CornerRadius(op.cornerPx),
                style = Stroke(width = op.strokePx),
                alpha = alpha,
            )
        }
    }
}

/**
 * 玻璃边刷子：渐变定义在框的局部坐标里（0,0 到 w,h），[ShaderBrush] 按尺寸缓存 shader，
 * 所以框平移时不会每帧重建 shader —— 这就是"只允许 transform/alpha 变化"的落点。
 */
private object FocusFrameEdgeBrush : ShaderBrush() {
    private val colors = listOf(
        Color.White.copy(alpha = FocusFrameEdgeAlphas[0]),
        FocusFrameCoolWhite.copy(alpha = FocusFrameEdgeAlphas[1]),
        Color.White.copy(alpha = FocusFrameEdgeAlphas[2]),
        Color.White.copy(alpha = FocusFrameEdgeAlphas[3]),
    )

    override fun createShader(size: Size): Shader = LinearGradientShader(
        from = Offset.Zero,
        to = Offset(size.width, size.height),
        colors = colors,
    )
}

/** 内侧高光刷子：垂直方向，白 37% 到透明，终点停在框高的 65% 处。 */
private object FocusFrameHighlightBrush : ShaderBrush() {
    private val colors = listOf(
        Color.White.copy(alpha = FOCUS_FRAME_HIGHLIGHT_ALPHA),
        Color.Transparent,
    )

    override fun createShader(size: Size): Shader = LinearGradientShader(
        from = Offset.Zero,
        to = Offset(0f, size.height * FOCUS_FRAME_HIGHLIGHT_COVER),
        colors = colors,
    )
}

// ================================================================ 采样：解析解弹簧（照 am_atv 的 FocusFrameMotion 语义重写）

/** 五条通道，顺序与参考实现一致：left / top / width / height / radius。 */
enum class FocusFrameChannel { LEFT, TOP, WIDTH, HEIGHT, RADIUS }

/** 该通道的刚度：位置 430、尺寸与圆角 500（只有通道这一个输入 —— 不存在「按距离换档」）。 */
internal fun channelStiffness(channel: FocusFrameChannel): Float =
    if (channel == FocusFrameChannel.LEFT || channel == FocusFrameChannel.TOP) {
        FOCUS_FRAME_POSITION_STIFFNESS
    } else {
        FOCUS_FRAME_SIZE_STIFFNESS
    }

/** 该通道的阻尼比：位置 0.88、尺寸与圆角 0.92。 */
internal fun channelDamping(channel: FocusFrameChannel): Float =
    if (channel == FocusFrameChannel.LEFT || channel == FocusFrameChannel.TOP) {
        FOCUS_FRAME_POSITION_DAMPING
    } else {
        FOCUS_FRAME_SIZE_DAMPING
    }

/** 上报去重的容差（px）：滚动停下后的重复布局回调不产生任何状态写。 */
private const val STATE_EPSILON_PX = 0.75f

/** 解析解一次推进的结果：位移（相对目标）与速度。 */
internal data class SpringSample(val value: Float, val velocity: Float)

/**
 * 阻尼振子的**解析解**（纯函数）：给定当前位移 / 速度，直接算出 [seconds] 秒之后的值。
 *
 * ω = √k，λ = ζω，ωd = ω√(1-ζ²)
 *   x(t) = e^(-λt) · ( d·cos(ωd t) + (v + λd)/ωd · sin(ωd t) )
 *   v(t) = e^(-λt) · ( v·cos(ωd t) − (λv + kd)/ωd · sin(ωd t) )
 *
 * 为什么是解析解而不是每帧欧拉积分：t 只改变结果、不改变稳定性 —— 掉一帧到 100ms 与稳跑 16ms
 * 走的是同一条曲线，帧率不会改变形状。欧拉积分两样都得作弊：步长一大就发散，夹了子步长又
 * 跟不上墙钟（时间被吃掉），大位移时速度一直被夹在上限上，看起来就是「匀速平移」。
 */
internal fun springSample(
    displacement: Float,
    velocity: Float,
    stiffness: Float,
    damping: Float,
    seconds: Double,
): SpringSample {
    val frequency = sqrt(stiffness.toDouble())
    val decay = damping * frequency
    val damped = frequency * sqrt(1.0 - damping * damping)
    val envelope = exp(-decay * seconds)
    val c = cos(damped * seconds)
    val s = sin(damped * seconds)
    return SpringSample(
        value = (envelope * (displacement * c + (velocity + decay * displacement) / damped * s)).toFloat(),
        velocity = (envelope * (velocity * c - (decay * velocity + stiffness * displacement) / damped * s)).toFloat(),
    )
}

/**
 * 框的采样器：5 条通道各走一条解析解弹簧，外加一条按 0.065s 时间常数指数衰减的不透明度。
 *
 * 三条不可动摇的规则（都来自参考实现的语义）：
 *  1. 参数固定：位置 430 / 0.88，尺寸与圆角 500 / 0.92 —— 没有距离感知、没有分档、没有速度上限；
 *  2. snap（当帧到位 + 速度清零）只有三种触发：第一次出现、宿主明说 [advance] 的 followImmediately、
 *     以及「目标可见但不透明度还是 0」（框刚从淡出里回来，不该从旧位置飞过来）；
 *  3. 重定向不重置时钟也不丢速度：换目标只换 target，[springSample] 接着用当前值与速度往下算。
 *
 * 同一 key 的坐标变化（滚动、行把卡片挪进视口）不是一次新的焦点切换：把弹簧整体平移到新锚点
 * （values += Δ锚点），位移与速度都不变 —— 框一像素不差地贴住卡片，同时不打断正在进行的滑行。
 * 换 key 永远走弹簧。
 */
@Stable
internal class FocusFrameMotion {
    /** 采样出来的矩形 / 圆角：snapshot state，Canvas 在绘制阶段读（只失效绘制，不重组控件）。 */
    val left = mutableFloatStateOf(0f)
    val top = mutableFloatStateOf(0f)
    val width = mutableFloatStateOf(0f)
    val height = mutableFloatStateOf(0f)
    val corner = mutableFloatStateOf(0f)
    val opacity = mutableFloatStateOf(0f)

    private val channels = FocusFrameChannel.values()
    private val values = FloatArray(5)
    private val velocities = FloatArray(5)
    private val anchor = FloatArray(5)
    private var anchorKey: Any? = null
    private var initialized = false
    private var retainedRect: Rect? = null
    private var retainedCornerPx = 0f

    /** 这一帧之后还有东西在动（任一通道没收敛，或透明度没到目标）。 */
    var moving = false
        private set

    /** 某条通道当前的值（px）。 */
    internal fun value(channel: FocusFrameChannel): Float = values[channel.ordinal]

    /** 某条通道当前的速度（px/s）：重定向保留速度的断言读它。 */
    internal fun velocity(channel: FocusFrameChannel): Float = velocities[channel.ordinal]

    /**
     * 推进一帧。[deltaNanos] 是真实帧间隔（纳秒，夹在 [0, FOCUS_FRAME_MAX_STEP_SECONDS]）；
     * [target] = null 表示焦点项已消失 —— 位置留着继续收敛到上一次的目标，只把不透明度衰减掉。
     */
    fun advance(
        deltaNanos: Long,
        target: FocusFrameTarget?,
        insetPx: Float,
        animate: Boolean = true,
        followImmediately: Boolean = false,
    ): Boolean {
        // 落点只有一套算法（[focusFrameGoals]）：测量矩形按剩余比撑开 + 四边等量外扩。
        val reached = target?.let { focusFrameGoals(it, insetPx) }
        val visible = reached != null
        if (reached != null) {
            retainedRect = reached.rect
            retainedCornerPx = reached.cornerPx
        }
        // 一个目标都没出现过：没有可采样的位置，保持静默（框还不可见）。
        val destination = reached?.rect ?: retainedRect ?: return false
        val destinationRadius = reached?.cornerPx ?: retainedCornerPx

        val snap = !animate || !initialized || followImmediately ||
            (visible && opacity.floatValue == 0f)
        initialized = true
        // 解析解对任意步长稳定：这里夹的只是「从后台回来一帧几百毫秒」这类病态输入。
        val seconds = (deltaNanos / 1_000_000_000.0)
            .coerceIn(0.0, FOCUS_FRAME_MAX_STEP_SECONDS.toDouble())
        val goals = floatArrayOf(
            destination.left,
            destination.top,
            destination.width,
            destination.height,
            destinationRadius,
        )
        val key = target?.key
        var movingChannels = false
        for (index in values.indices) {
            val channel = channels[index]
            val goal = goals[index]
            // 同一个对象的布局位移（滚动）：整条弹簧跟着锚点平移，位移与速度都不变。
            if (key != null && key == anchorKey) values[index] += goal - anchor[index]
            anchor[index] = goal
            if (snap) {
                values[index] = goal
                velocities[index] = 0f
                continue
            }
            val sample = springSample(
                displacement = values[index] - goal,
                velocity = velocities[index],
                stiffness = channelStiffness(channel),
                damping = channelDamping(channel),
                seconds = seconds,
            )
            values[index] = goal + sample.value
            velocities[index] = sample.velocity
            if (abs(values[index] - goal) < FOCUS_FRAME_SETTLE_DISTANCE_PX &&
                abs(velocities[index]) < FOCUS_FRAME_SETTLE_VELOCITY_PX_PER_S
            ) {
                values[index] = goal
                velocities[index] = 0f
            } else {
                movingChannels = true
            }
        }
        anchorKey = key

        val targetOpacity = if (visible) 1f else 0f
        opacity.floatValue = when {
            !animate -> targetOpacity
            snap && visible -> 1f
            else -> (
                targetOpacity +
                    (opacity.floatValue - targetOpacity) *
                    exp(-seconds / FOCUS_FRAME_OPACITY_SECONDS.toDouble())
                ).toFloat()
        }
        if (abs(opacity.floatValue - targetOpacity) < FOCUS_FRAME_OPACITY_EPSILON) {
            opacity.floatValue = targetOpacity
        }

        left.floatValue = values[0]
        top.floatValue = values[1]
        width.floatValue = values[2]
        height.floatValue = values[3]
        corner.floatValue = values[4]
        moving = movingChannels || opacity.floatValue != targetOpacity
        return moving
    }
}
// ================================================================ 日志

/** 目标的可读名：Number 直接用；String 原样（截断）；其余用身份哈希，例如 card#1234。 */
fun focusFrameLabel(key: Any): String = when (key) {
    is Number -> "card#" + key
    is String -> if (key.length <= FOCUS_FRAME_LABEL_MAX) key else key.substring(0, FOCUS_FRAME_LABEL_MAX)
    else -> "card#" + (System.identityHashCode(key) and 0xFFFF)
}

/**
 * 设备实测日志（只在目标变化时打一行）：
 * 焦点框：共享=是 目标=card#12 移动=142ms
 *
 * [moveMs] 是"目标变化那一帧到框停稳那一帧"的墙钟时间（含行把它滚进视口的那一段，
 * 所以除了纯焦点切换，读数会比弹簧的停稳时间略长）；共享 = 否 时是单卡框，
 * 那时没有统一的移动时长（每张卡各自一条弹簧、各演各的），固定记 -1。
 */
fun focusFrameLogLine(shared: Boolean, target: String, moveMs: Long): String =
    "焦点框：共享=" + (if (shared) "是" else "否") + " 目标=" + target + " 移动=" + moveMs + "ms"

/**
 * 焦点框自检一行（**只在目标 / 几何变化时写一行**；长度一律 px 保留一位小数）：
 * 焦点框自检：目标=card#12 图片矩形=(120.0,340.0,570.0,855.0) 布局=(570.0,855.0) 缩放=1.025
 *   四边=(8.0,8.0,8.0,8.0) 对称=是
 *
 * [imageRect] = 两角点量到的**图片视觉矩形**；[layoutSize] = 同一节点的布局尺寸（不带缩放）；
 * 缩放 = imageRect.width ÷ layoutSize.width（测量点在缩放层里时就是焦点缩放，在层外恒为 1）；
 * 四边 = 框相对图片视觉矩形四边各多出去多少 —— 四边等量才是对准的（[FrameInsets.isSymmetric]），
 * 实测比与焦点缩放相符时它就恒等于 4dp 外扩。
 */
fun focusFrameSelfCheckLine(
    target: String,
    imageRect: Rect,
    layoutSize: Size,
    check: FrameSelfCheck,
): String = "焦点框自检：目标=" + target +
    " 图片矩形=(" + f1(imageRect.left) + "," + f1(imageRect.top) +
    "," + f1(imageRect.width) + "," + f1(imageRect.height) + ")" +
    " 布局=(" + f1(layoutSize.width) + "," + f1(layoutSize.height) + ")" +
    " 缩放=" + f3(frameVisualScale(imageRect, layoutSize)) +
    " 四边=(" + f1(check.insets.left) + "," + f1(check.insets.top) +
    "," + f1(check.insets.right) + "," + f1(check.insets.bottom) + ")" +
    " 对称=" + (if (check.symmetric) "是" else "否")

/** px 保留一位小数（自检日志专用；固定 Locale.US，日志不受系统语言影响）。 */
private fun f1(value: Float): String = String.format(Locale.US, "%.1f", value)

/** 缩放比保留三位小数：1.025 要能一眼看出来（一位小数会把 1.025 打成 1.0）。 */
private fun f3(value: Float): String = String.format(Locale.US, "%.3f", value)

/** 日志 tag：与全站其它诊断日志同一个（logcat -s WBEmby）。 */
private const val FOCUS_FRAME_TAG = "WBEmby"

/** 日志里目标名的最大长度（超长的 item id 会把这个行撑爆）。 */
private const val FOCUS_FRAME_LABEL_MAX = 24
