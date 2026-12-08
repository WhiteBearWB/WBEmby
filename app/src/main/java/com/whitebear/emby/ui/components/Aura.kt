package com.whitebear.emby.ui.components

import android.util.Log
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import com.whitebear.emby.ui.theme.LocalUiAnimations
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * # 背景光学：动态环境光（Aura）+ 浮层毛玻璃的宿主判定
 *
 * ## 环境光是什么、不是什么
 *
 * 参考对象（am_atv 的 LavaBackdropView）是**自定义 GLSL**：程序化低频谱场 + 两遍可分离模糊 +
 * 低分辨率缓冲。它一件真实画面都没模糊 —— 我们也不这么干。
 *
 * 这里固定成：**预模糊底图（宿主已有）+ 2~3 个缓慢漂移的径向渐变光斑**。动画只改两样东西：
 * 光斑的位移（≤ 屏宽 6%）与它的 alpha（0.85~1.0 呼吸）。**不重建位图、不做每帧模糊、
 * 不申请 RenderEffect**（API 30 的盒子上那条路本来就是空操作，见 PanelBackdrop 的说明）。
 *
 * ## 为什么这层不会掉帧
 *
 *  - 绘制节点只做 2~3 次 drawRect(径向渐变)，没有任何位图缩放 / 模糊 / 离屏层；
 *  - 相位来自一个 InfiniteTransition 的 State<Float>，**在 draw 阶段才读**（[AuraNode.draw]），
 *    所以每帧只重画这一层，不重组、不重新布局；
 *  - 关掉动画（[LocalUiAnimations] = false）或 enabled = false 时**根本不创建动画**：
 *    [wbAura] 在 rememberInfiniteTransition 之前就返回，返回的 Modifier 里只有一个静态绘制节点
 *    （[auraElement] 的 phase == null，单测钉住）。静态一帧，一帧都不演；
 *  - 帧耗时自己量：每 [AuraLogIntervalMs] 最多一行「环境光：相位=… 帧耗时中位数=…ms」。
 *
 * 下面所有几何 / 相位 / 取色都是**纯函数**，单测在 AuraTest（JVM 单测，不需要设备）。
 */

/** 总开关（**性能护栏**）：false = 两个接入点都退化成静态一帧。 */
const val AURA_ENABLED: Boolean = true

/** 环境光的可调常量（接入点只读这里）。 */
object Aura {
    /** 一个完整漂移周期的默认时长。 */
    const val PeriodMs = 18000

    /** 详情页的默认强度。 */
    const val Intensity = 0.35f

    /** 播放页暂停层的强度（比详情页低一档：它压在画面外侧，不该抢注意力）。 */
    const val PauseIntensity = 0.22f
}

/** 漂移幅度上限：屏宽的 6%（任务书要求 ≤ 8%）。 */
internal const val AuraDriftFraction = 0.06f

/** 光斑半径：屏宽的 1.05 倍（任务书指定）。 */
internal const val AuraRadiusFraction = 1.05f

/** 呼吸下限 / 上限：0.85 ~ 1.0。 */
internal const val AuraAlphaMin = 0.85f
internal const val AuraAlphaMax = 1.0f

/** 单个光斑的峰值不透明度 = intensity × 这个增益（0.35 → 0.22；0.22 → 0.14）。 */
internal const val AuraSpotGain = 0.62f

/** 帧耗时日志的最小间隔：**每 2 秒最多一行**，绝不每帧打。 */
internal const val AuraLogIntervalMs = 2000L

/** logcat 过滤：adb logcat -s WBEmby（与全站诊断行同一路）。 */
private const val AuraTag = "WBEmby"

private const val TwoPi = (2.0 * PI).toFloat()

// ---------------------------------------------------------------------------------------------
// 相位 / 位移 / 呼吸（纯函数）
// ---------------------------------------------------------------------------------------------

/**
 * 归一化相位：tMs 在 [0, periodMs) 里的位置。
 *
 * 退化判据（任务书）：周期 ≤ 0（含负数）一律静态 → 返回 0f；tMs <= 0 也返回 0f。
 * NaN / Infinity 由 [auraPhaseOf] 的 Double 重载兜住（Int 周期本身不可能出现，但派生周期是算出来的）。
 */
internal fun auraPhase(tMs: Long, periodMs: Int): Float = auraPhaseOf(tMs, periodMs.toDouble())

/** [auraPhase] 的 Double 版：真正承载 NaN / Infinity / 负周期的退化判据。 */
internal fun auraPhaseOf(tMs: Long, periodMs: Double): Float {
    if (!periodMs.isFinite() || periodMs <= 0.0) return 0f
    if (tMs <= 0L) return 0f
    val phase = ((tMs.toDouble() % periodMs) / periodMs).toFloat()
    return if (phase.isFinite() && phase >= 0f && phase < 1f) phase else 0f
}

/** 相位归一化到 [0, 1)：NaN / Infinity → 0f，负数绕回。动画与纯函数都先过这一道。 */
internal fun auraPhaseSanitized(phase: Float): Float {
    if (!phase.isFinite()) return 0f
    val wrapped = phase % 1f
    return if (wrapped < 0f) wrapped + 1f else wrapped
}

/**
 * 一个周期内的余弦式漂移：sin(2π·phase) × amplitudePx，取值落在 ±amplitudePx。
 *
 * 退化：phase 非有限 → 0f；amplitude 非有限 → 0f；amplitude 取绝对值（方向只由调用方的比值决定）。
 */
internal fun auraOffset(phase: Float, amplitudePx: Float): Float {
    if (!amplitudePx.isFinite()) return 0f
    val amplitude = abs(amplitudePx)
    if (amplitude == 0f) return 0f
    return sin(TwoPi * auraPhaseSanitized(phase)) * amplitude
}

/** 呼吸不透明度：范围严格落在 [AuraAlphaMin, AuraAlphaMax]。 */
internal fun auraAlpha(phase: Float): Float {
    val breathe = 0.5f + 0.5f * sin(TwoPi * auraPhaseSanitized(phase))
    return AuraAlphaMin + (AuraAlphaMax - AuraAlphaMin) * breathe.coerceIn(0f, 1f)
}

/** 强度夹取：落在 [0, 1]；NaN / Infinity → 0（= 不画）。 */
internal fun auraIntensity(value: Float): Float =
    if (!value.isFinite()) 0f else value.coerceIn(0f, 1f)

/**
 * 组合层门控：**为 true 才会创建动画节点**。
 *
 * 三个条件缺一不可：宿主打开（enabled）、系统没要求「移除动画」（uiAnimations，即
 * [LocalUiAnimations]）、周期合法（> 0）。
 */
internal fun auraAnimated(enabled: Boolean, uiAnimations: Boolean, periodMs: Int): Boolean =
    enabled && uiAnimations && periodMs > 0

// ---------------------------------------------------------------------------------------------
// 取色
// ---------------------------------------------------------------------------------------------

/** 拿不到海报取色时的兜底两色：深蓝 + 中性灰（任务书指定）。 */
internal val AuraFallbackColors: List<Color> = listOf(Color(0xFF16223C), Color(0xFF3B4048))

/** 取到的颜色亮度下限（0~255）：太暗的海报色当作「取不到」。 */
private const val PaletteMinLuminance = 20.0

/** 提亮增益上限：把暗海报的色相提到能当光斑用的程度，但不放大成噪点。 */
private const val PaletteMaxGain = 5.0

/** 提亮目标亮度：光斑颜色要比海报本体更亮一点才看得见。 */
private const val PaletteTargetLuminance = 78.0

/** 从一张位图取两色：拿不到（null / 读不出像素 / 太暗）就退回深蓝 + 中性灰。 */
internal fun auraColors(backdrop: ImageBitmap?): List<Color> {
    if (backdrop == null) return AuraFallbackColors
    val pixels = runCatching {
        val bitmap = backdrop.asAndroidBitmap()
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) {
            IntArray(0)
        } else {
            val buffer = IntArray(width * height)
            bitmap.getPixels(buffer, 0, width, 0, 0, width, height)
            buffer
        }
    }.getOrNull()
    if (pixels == null || pixels.isEmpty()) return AuraFallbackColors
    return auraColorsFromPixels(pixels)
}

/**
 * 从一串 ARGB 像素里取两色（**纯函数**）：偏冷一色 + 偏暖一色，各自按饱和度加权求均值再提亮。
 *
 * 判据全在明处，单测可钉：
 *  - 全透明 / 空数组 → [AuraFallbackColors]；
 *  - 某一侧（冷 / 暖）没有样本 → 那一侧用对应的兜底色，另一侧仍用海报色；
 *  - 两侧都太暗（亮度 < [PaletteMinLuminance]）→ 整体退回 [AuraFallbackColors]。
 */
internal fun auraColorsFromPixels(pixels: IntArray, maxSamples: Int = 4096): List<Color> {
    if (pixels.isEmpty()) return AuraFallbackColors
    val stride = maxOf(1, pixels.size / maxSamples.coerceAtLeast(1))
    var coolR = 0.0
    var coolG = 0.0
    var coolB = 0.0
    var coolW = 0.0
    var warmR = 0.0
    var warmG = 0.0
    var warmB = 0.0
    var warmW = 0.0
    var index = 0
    while (index < pixels.size) {
        val pixel = pixels[index]
        index += stride
        val alpha = (pixel ushr 24) and 0xFF
        if (alpha == 0) continue
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        // 权重 = 饱和度（max-min），至少 1：灰底子不该把有彩的部分稀释掉。
        val weight = (maxOf(r, g, b) - minOf(r, g, b)).toDouble().coerceAtLeast(1.0)
        if (b > r) {
            coolR += r * weight
            coolG += g * weight
            coolB += b * weight
            coolW += weight
        } else {
            warmR += r * weight
            warmG += g * weight
            warmB += b * weight
            warmW += weight
        }
    }
    val cool = if (coolW > 0) liftPaletteColor(coolR / coolW, coolG / coolW, coolB / coolW) else null
    val warm = if (warmW > 0) liftPaletteColor(warmR / warmW, warmG / warmW, warmB / warmW) else null
    if (cool == null && warm == null) return AuraFallbackColors
    return listOf(cool ?: AuraFallbackColors[0], warm ?: AuraFallbackColors[1])
}

/** 提亮到能当光斑用：亮度低于 [PaletteMinLuminance] 视为取不到（返回 null）。 */
private fun liftPaletteColor(r: Double, g: Double, b: Double): Color? {
    val luminance = 0.299 * r + 0.587 * g + 0.114 * b
    if (luminance < PaletteMinLuminance) return null
    val gain = (PaletteTargetLuminance / luminance).coerceIn(1.0, PaletteMaxGain)
    return Color(
        red = (r * gain).roundToInt().coerceIn(0, 255),
        green = (g * gain).roundToInt().coerceIn(0, 255),
        blue = (b * gain).roundToInt().coerceIn(0, 255),
    )
}

// ---------------------------------------------------------------------------------------------
// 一帧的几何（纯函数）
// ---------------------------------------------------------------------------------------------

/** 一个光斑的固定位置与漂移方向：位置是屏宽/屏高的比例，方向是 ±1 的比例（再乘幅度）。 */
internal data class AuraSpotSpec(
    val centerX: Float,
    val centerY: Float,
    val colorIndex: Int,
    val phaseShift: Float,
    val driftX: Float,
    val driftY: Float,
)

/**
 * 2~3 个光斑的布局：左上偏冷、右下偏暖、第三个贴底把画面下半部也带活。
 *
 * 位置刻意**不对称**（左 26% / 右 76% / 中 52%）：同心对称的三团会看出「一个圈在转」，
 * 错开之后是「背景在慢慢流动」。
 */
internal val AuraSpotSpecs: List<AuraSpotSpec> = listOf(
    AuraSpotSpec(0.26f, 0.30f, 0, 0.00f, 1.0f, 0.55f),
    AuraSpotSpec(0.76f, 0.66f, 1, 0.37f, -0.85f, -0.60f),
    AuraSpotSpec(0.52f, 0.88f, 2, 0.71f, 0.35f, -1.00f),
)

/** 某一帧里一个光斑要画成的样子（像素坐标 + 半径 + alpha）。 */
internal data class AuraSpotFrame(
    val color: Color,
    val centerX: Float,
    val centerY: Float,
    val radius: Float,
    val alpha: Float,
)

/**
 * 一帧的绘制计划：**纯函数**，给定调色板 / 强度 / 相位 / 画布尺寸，算出每个光斑的像素位置与 alpha。
 *
 * 退化：尺寸非有限或 ≤ 0、强度为 0、颜色表为空（走兜底）→ 按下面的规则给出计划或空计划。
 * 位移上限：|dx| ≤ 屏宽 × [AuraDriftFraction]，单测按相位扫一遍钉住。
 */
internal fun auraFrame(
    colors: List<Color>,
    intensity: Float,
    phase: Float,
    widthPx: Float,
    heightPx: Float,
): List<AuraSpotFrame> {
    if (!widthPx.isFinite() || !heightPx.isFinite()) return emptyList()
    if (widthPx <= 0f || heightPx <= 0f) return emptyList()
    val strength = auraIntensity(intensity)
    if (strength <= 0f) return emptyList()
    val palette = when {
        colors.isEmpty() -> AuraFallbackColors
        colors.size == 1 -> listOf(colors[0], colors[0])
        else -> colors
    }
    val spots = palette.size.coerceIn(2, 3)
    val amplitude = widthPx * AuraDriftFraction
    val radius = widthPx * AuraRadiusFraction
    val breathe = auraAlpha(phase)
    val baseAlpha = (strength * AuraSpotGain * breathe).coerceIn(0f, 1f)
    return AuraSpotSpecs.take(spots).map { spec ->
        val spotPhase = auraPhaseSanitized(phase + spec.phaseShift)
        val dx = auraOffset(spotPhase, amplitude) * spec.driftX.coerceIn(-1f, 1f)
        val dy = auraOffset(spotPhase + 0.25f, amplitude) * spec.driftY.coerceIn(-1f, 1f)
        AuraSpotFrame(
            color = palette[spec.colorIndex.coerceIn(0, palette.size - 1)],
            centerX = widthPx * spec.centerX + dx,
            centerY = heightPx * spec.centerY + dy,
            radius = radius,
            alpha = baseAlpha,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// 绘制节点（Modifier）
// ---------------------------------------------------------------------------------------------

/**
 * 环境光绘制节点：**唯一的绘制动作**就是 2~3 个超大径向渐变矩形。
 *
 * 语义等价于 Modifier.drawBehind（先画内容、再在它上面画光斑）；写成节点是因为"这个 Modifier
 * 带不带动画来源"必须能被单测直接断言（见 [AuraElement.animated]）。
 *
 * phase 为 null = 静态一帧（不读任何动画状态）；非 null = 每帧在 draw 阶段读它的当前值。
 * 读 State 发生在 draw 里，所以帧推进只重画这一层，不触发组合或布局。
 */
internal class AuraNode(
    var colors: List<Color>,
    var intensity: Float,
    var phase: State<Float>?,
) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() {
        drawContent()
        drawAura(colors, intensity, phase?.value ?: 0f)
    }
}

/**
 * 环境光的 Modifier 元素。
 *
 * [animated] 是**结构性判据**：phase == null 意味着返回的 Modifier 里没有任何动画来源
 * （组合里也没创建 InfiniteTransition），单测直接断言它，不需要跑 UI。
 */
internal class AuraElement(
    private val colors: List<Color>,
    private val intensity: Float,
    private val phase: State<Float>?,
) : ModifierNodeElement<AuraNode>() {
    val animated: Boolean get() = phase != null

    override fun create(): AuraNode = AuraNode(colors, intensity, phase)

    override fun update(node: AuraNode) {
        node.colors = colors
        node.intensity = intensity
        node.phase = phase
    }

    override fun equals(other: Any?): Boolean =
        other is AuraElement && other.colors == colors &&
            other.intensity == intensity && other.phase === phase

    override fun hashCode(): Int = 31 * (31 * colors.hashCode() + intensity.hashCode()) + phase.hashCode()
}

/** 按相位来源构造 Modifier 元素：phase == null 就是静态一帧（结构上不挂动画）。 */
internal fun auraElement(colors: List<Color>, intensity: Float, phase: State<Float>?): AuraElement =
    AuraElement(colors, intensity, phase)

/**
 * 动态环境光：在**已有的预模糊底图之上**叠 2~3 个缓慢漂移的径向光斑。
 *
 * @param colors 光斑颜色（海报取色，拿不到就用 [AuraFallbackColors]：深蓝 + 中性灰）。
 * @param enabled 宿主开关；false = 画一帧静态，不创建任何动画。
 * @param periodMs 一个完整漂移周期；≤ 0 同样退化为静态。
 * @param intensity 光斑强度，夹取到 [0, 1]。
 */
@Composable
fun Modifier.wbAura(
    colors: List<Color>,
    enabled: Boolean = true,
    periodMs: Int = Aura.PeriodMs,
    intensity: Float = Aura.Intensity,
): Modifier {
    val uiAnimations = LocalUiAnimations.current
    // 先判门控，再决定要不要创建动画：关掉时连 rememberInfiniteTransition 都不调用。
    if (!auraAnimated(AURA_ENABLED && enabled, uiAnimations, periodMs)) {
        return auraElement(colors, intensity, phase = null)
    }
    val transition = rememberInfiniteTransition(label = "wbAura")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wbAuraPhase",
    )
    AuraPerfProbe(phase, periodMs)
    return auraElement(colors, intensity, phase)
}

/** 画这一帧的光斑：每个光斑一条满屏径向渐变（中心是颜色，边缘透明），只有 2~3 次填充。 */
private fun DrawScope.drawAura(colors: List<Color>, intensity: Float, phase: Float) {
    val spots = auraFrame(colors, intensity, phase, size.width, size.height)
    if (spots.isEmpty()) return
    spots.forEach { spot ->
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(spot.color.copy(alpha = spot.alpha), Color.Transparent),
                center = Offset(spot.centerX, spot.centerY),
                radius = spot.radius,
            ),
        )
    }
}

/**
 * 帧耗时取样：**每 [AuraLogIntervalMs] 一行**，不每帧打。
 *
 * 用 [withFrameNanos]（Compose 的帧时钟，底层就是 Choreographer）：每帧只做一次减法与一次入列，
 * 不分配对象、不打日志，所以这一层测量本身不会制造掉帧。中位数比均值更能反映卡不卡：
 * 偶发的一两帧长尾不该把结论带偏。
 */
@Composable
private fun AuraPerfProbe(phase: State<Float>, periodMs: Int) {
    LaunchedEffect(phase, periodMs) {
        val samples = ArrayList<Float>(240)
        var lastFrameNs = 0L
        var windowStartNs = 0L
        while (true) {
            val nowNs = withFrameNanos { it }
            if (lastFrameNs != 0L) samples.add((nowNs - lastFrameNs) / 1_000_000f)
            lastFrameNs = nowNs
            if (windowStartNs == 0L) windowStartNs = nowNs
            if (nowNs - windowStartNs < AuraLogIntervalMs * 1_000_000L) continue
            val median = medianMs(samples)
            if (median != null) {
                Log.d(
                    AuraTag,
                    "环境光：相位=" + String.format(Locale.US, "%.2f", phase.value) +
                        " 帧耗时中位数=" + String.format(Locale.US, "%.1f", median) + "ms" +
                        " 样本=" + samples.size + " 周期=" + periodMs + "ms",
                )
            }
            samples.clear()
            windowStartNs = nowNs
        }
    }
}

/** 中位数（ms）；空表返回 null（那一窗没有帧就什么都不打）。 */
internal fun medianMs(samples: List<Float>): Float? {
    if (samples.isEmpty()) return null
    val sorted = samples.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2f
}

/**
 * 取当前宿主页的光斑颜色：从**已经算好的模糊底图**里取（不额外解码任何图片）。
 *
 * 位图换一张（换片 / 换集）才重新取一次色 —— 取色是一次 getPixels + 采样，与每帧绘制无关；
 * 拿不到就是 [AuraFallbackColors]（深蓝 + 中性灰）。
 */
@Composable
fun rememberAuraColors(backdrop: ImageBitmap?): List<Color> {
    // 尺寸也进键：同一张位图被换掉（Coil / 录制层复用）时颜色要跟着换。
    val width = backdrop?.width ?: 0
    val height = backdrop?.height ?: 0
    return remember(backdrop, width, height) { auraColors(backdrop) }
}

// ---------------------------------------------------------------------------------------------
// 浮层毛玻璃：宿主判定（纯函数）+ 一行日志
// ---------------------------------------------------------------------------------------------

/**
 * 一个浮层宿主的毛玻璃结论：[effective] = 真正传了模糊图（生效），否则是降级。
 *
 * [reason] 只写事实，不写推测：生效时是「已录到 WxH 模糊图」，降级时是「未录到（首帧未就绪 /
 * 录制失败）」—— 现场必须能分清「没接上」和「接了但没录到」。
 */
internal data class OverlayFrost(val effective: Boolean, val reason: String)

/** 宿主判定（**纯函数**，单测可钉）：有模糊图就是真毛玻璃，没有就是降级。 */
internal fun overlayFrost(backdropWidth: Int, backdropHeight: Int): OverlayFrost =
    if (backdropWidth > 0 && backdropHeight > 0) {
        OverlayFrost(true, "已录到 " + backdropWidth + "x" + backdropHeight + " 模糊图")
    } else {
        OverlayFrost(false, "未录到模糊图（首帧未就绪 / 录制失败），保持不传")
    }

/** 日志行格式（任务书指定）：浮层毛玻璃：page=detail 生效=是/否 原因=… */
internal fun overlayFrostLogLine(page: String, frost: OverlayFrost): String =
    "浮层毛玻璃：page=" + page + " 生效=" + (if (frost.effective) "是" else "否") + " 原因=" + frost.reason

/** 宿主页调用一次：模糊图就位 / 消失时各打**一行**（按位图身份翻转，不按帧）。 */
@Composable
fun OverlayFrostLog(page: String, backdrop: ImageBitmap?) {
    LaunchedEffect(backdrop) {
        val frost = overlayFrost(backdrop?.width ?: 0, backdrop?.height ?: 0)
        Log.d(AuraTag, overlayFrostLogLine(page, frost))
    }
}
