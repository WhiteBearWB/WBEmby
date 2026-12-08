package com.whitebear.emby.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 现算模糊底衬。
 *
 * 为什么不走 `Modifier.blur()` / `graphicsLayer { renderEffect = BlurEffect(...) }`：这两条都是
 * `android.graphics.RenderEffect` 的壳，而 RenderEffect 是 **API 31+** 才有的类
 * （`api-versions.xml`: `<class name="android/graphics/RenderEffect" since="31">`）。
 * 本机是 Android 11 / SDK 30，那两条路调用了也只会静默无效。
 * （`android.graphics.Paint.imageFilter` / `ImageFilter.makeBlur` 在公开 SDK 里根本不存在，
 * 只有 @hide 版本，编译不进去。）
 *
 * 所以这里自己算：把"此刻屏幕上真正显示的画面"录进一个 [GraphicsLayer]
 * → 取成位图 → 缩到 1/[BackdropDownscale] → 三次盒滤近似高斯 → 交给面板**正后方**的那一层画出来
 * （面板自己只铺一层半透明底，见 [backdropSnapshot] / [panelSurface]）。
 * 全程 API 26+ 可用，不依赖任何新依赖。
 *
 * 诊断：整条链路的每一步都往 logcat 打 `Backdrop:` 前缀的行，真机上 `adb logcat -s Backdrop`
 * 就能一眼看出是"没录到"、"取不到位图"还是"模糊失败"。
 */

/** logcat 过滤用的 tag：`adb logcat -s Backdrop`。 */
private const val BackdropTag = "Backdrop"

/** 采样比例：先缩到 1/4 再模糊，参与运算的像素降到 1/16，一次开关只跑一遍。 */
const val BackdropDownscale = 4

/** 全分辨率下的等效高斯 sigma（面板宽 46%，再大就糊成一片）。 */
private const val BackdropSigma = 24f

/** 三次盒滤 ≈ 高斯（W3C filter 的通行做法）；每遍都是滑窗，O(1)/像素。 */
private const val BackdropBoxPasses = 4

/**
 * 录制重试次数：`settingsOpen` 翻 true 的那一刻，主页可能还没画出第一帧、
 * 也可能 GraphicsLayer 还没被 draw 初始化；每次让出一帧再重试，最多 [BackdropRecordAttempts] 次。
 */
private const val BackdropRecordAttempts = 6

/**
 * 关掉设置后多久丢掉位图。面板退场是"向左滑出 + 淡出"的弹簧，通常 200~300ms；
 * 这段时间里如果位图先没了，面板会从"半透明模糊"硬切回"不透明深色"，滑出时会闪一下。
 */
private const val BackdropReleaseDelayMs = 400L

/** 模糊快照铺在主页上的不透明度：留 8% 给底下实时画面透气，其余都是"糊过的画面"。 */
private const val BackdropAlpha = 0.92f

/**
 * 快照层的横向展开：目标宽度 = 面板宽 × 1.12。
 *
 * 面板右缘那 12% 的带子背后必须还是模糊画面，否则半透明面板的边缘会直接接上清晰的实时主页，
 * "透出的是模糊内容"当场露馅；再多就压到右侧清晰区了。
 */
const val BackdropSpread = 1.12f

/** 面板底的不透明度：留 45% 让正后方的模糊快照透上来，静止态（reveal = 1）也保持"透"。 */
private const val PanelBaseAlpha = 0.95f

/**
 * 面板内的文字暗层：压在透上来的模糊快照上再收一档。
 *
 * 0.18 已经够白字读清；某块海报亮度过高、字发虚时再往上调到 0.28 为止——再高就把"透"抹成不透明了。
 */
private const val PanelTextDimAlpha = 0.10f

// 面板三层（半透明底 / 兜底不透明底 / 文字暗层）都由 [WbColor.Bg] 现算，见 panelSurface：
// 背景色阶现在来自主题预设（WbColor.Bg 是 snapshot state），做成顶层 val 就会把启动那一刻的
// 色阶永久缓存住，换主题后面板还是旧色。

/**
 * 面板提亮层：苹果设置页那种微微发亮的层次，也就是全站面板底色 token（[WbSoftSurface] 白 10%）。
 *
 * 以前这里是 6% 的私有常量，和两个浮层各写各的；现在面板 = 深色基面 + 同一个白 10%，
 * 设置面板与 ConfirmPanel / 气泡菜单是同一层灰。
 */
private val BackdropLift = WbSoftSurface

/**
 * 设置面板（左侧抽屉）的形状：贴屏幕左缘，所以只有**右侧两角**是 24dp 圆角，左两角是直角。
 *
 * 这条形状在仓库里出现两次，必须逐位一致：SettingsScreen 用同样的
 * `RoundedCornerShape(topEnd = WbSoftPanelCorner, bottomEnd = WbSoftPanelCorner)` 去 clip 面板，
 * [panelSurface] 用本值算出内描边的**每个角**半径。不一致的话，1dp 内描边会在直角那一侧鼓出
 * 两段多余的小弧。
 */
internal val DrawerPanelShape = RoundedCornerShape(
    topEnd = WbSoftPanelCorner,
    bottomEnd = WbSoftPanelCorner,
)

/**
 * 浮层（确认框 / 长按气泡 / 播放选项 / 设置面板）的进场退场表：**一张表，四个浮层共用**。
 *
 * 三段直接**读** [WbMotion]（另一单元已经把面板进出的 token 立在 Motion.kt 里了：320 / 220 /
 * 12dp + 两条缓出缓入立方）——本单元不改 Motion.kt，但也不能再抄一份数字，否则同一族过渡会有
 * 两份真值。这里只留 Motion.kt 里还没有的三个数，并标了 TODO：
 *
 *  - [itemMs] / [itemScale]：面板内条目的焦点缩放（160ms / 1.02）；
 *  - [settingsLift]：设置面板内容的竖直位移（8dp）——它比浮层那一档小，因为面板整体已经在横向
 *    滑入了，竖直这一维只补一点点。
 *
 * TODO(motion): 上面三个数待并入 Motion.kt；并入时删掉它们、调用点改读 WbMotion 即可，
 * 其余代码不用动 —— 所有引用都在这一个名字上。
 */
object WbOverlayMotion {
    /** 进场时长（毫秒）= [WbMotion.panelEnterMs]（320，缓出立方）：fade + 12dp 上浮。 */
    const val enterMs = WbMotion.panelEnterMs

    /** 退场时长（毫秒）= [WbMotion.panelExitMs]（220，缓入立方）—— 进场的逆放。 */
    const val exitMs = WbMotion.panelExitMs

    /** 浮层进场上浮距离 = [WbMotion.liftDistance]（12dp）。 */
    val lift: Dp = WbMotion.liftDistance

    /** 面板内条目的焦点缩放时长（毫秒）。 */
    const val itemMs = 160

    /** 面板内条目的焦点缩放：1.02（比卡片的 1.05 轻一档，面板里条目挨得近）。 */
    const val itemScale = 1.02f

    /** 设置面板内容的进场上浮：8dp（面板整体是横向滑入，这里只补竖直那一维）。 */
    val settingsLift: Dp = 8.dp
}

/** 浮层基面不透明度（拿得到模糊图时）：72% —— 深色基面把模糊内容压成"毛玻璃"，还留得住透。 */
internal const val OverlayGlassBaseAlpha = 0.72f

/** 模糊图上再收一档的文字暗层：10%（与抽屉面板同一档）。 */
internal const val OverlayGlassDimAlpha = 0.10f

/**
 * 面板底色计划（**纯函数**，可单测）：有模糊图 → 半透明深色基面 + 文字暗层，让后方模糊内容透上来；
 * 没有 → 不透明基面、不要文字暗层（压在不透的基面上只会白糊一层）。
 *
 * [liftAlpha] 两档相同：白 10% 提亮是全站面板的同一层灰（[WbSoftSurface]），与有没有模糊图无关。
 * [idleBaseAlpha] 是"没有模糊图时"的基面不透明度：确认框 / 设置面板用 1.0（必须读得清），
 * 播放选项面板叠在视频上用 0.92（现状：留一点视频在下面）。
 */
internal data class PanelGlassPlan(
    val blurVisible: Boolean,
    val baseAlpha: Float,
    val dimAlpha: Float,
    val liftAlpha: Float,
)

internal fun overlayGlassPlan(hasBackdrop: Boolean, idleBaseAlpha: Float = 1f): PanelGlassPlan =
    if (hasBackdrop) {
        PanelGlassPlan(
            blurVisible = true,
            baseAlpha = OverlayGlassBaseAlpha,
            dimAlpha = OverlayGlassDimAlpha,
            liftAlpha = WbSoftSurface.alpha,
        )
    } else {
        // 降级路径：深色基面 100% 不透明（或调用方指定的现状值）→ 一定画得出一块可读的底，
        // 绝不出现"面板透明成一片背景"的帧。
        PanelGlassPlan(false, baseAlpha = idleBaseAlpha, dimAlpha = 0f, liftAlpha = WbSoftSurface.alpha)
    }

/** 录制结果：故意用普通类而不是 snapshot state —— 这些值在 draw 阶段写，不该反过来触发重绘。 */
private class BackdropRecording {
    var captured = false
    var width = 0
    var height = 0
}

/**
 * 把 [content] 当前的画面录成一张模糊位图。位图拿不到时返回 null（调用方回退纯色）。
 *
 * 只在 [active] 由 false 翻到 true 的那一刻录**一帧**（不是每帧录，代价太大）：录的是"你此刻
 * 看到的画面"，所以它和静态预烘图有本质区别——主页换了行、滚了位置、播了别的片，模糊底衬就跟着变。
 * [active] 回到 false 后等退场动画演完（[BackdropReleaseDelayMs]）再把位图丢掉，不让它常驻内存。
 *
 * 打开设置的瞬间调用方通常还看不见面板（面板从宽度外滑入且 alpha = 0），录到的是干净的主页。
 */
@Composable
fun rememberScreenBackdrop(active: Boolean, content: @Composable () -> Unit): ImageBitmap? {
    val layer = rememberGraphicsLayer()
    // 录一帧的请求旗标：只在 draw 阶段读，翻转它只会让这一层重画一次，不触发重组。
    val pending = remember { mutableStateOf(false) }
    val recording = remember { BackdropRecording() }
    var backdrop by remember { mutableStateOf<ImageBitmap?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .drawWithContent {
                drawContent()
                if (pending.value) {
                    pending.value = false
                    val width = size.width.roundToInt()
                    val height = size.height.roundToInt()
                    if (width > 0 && height > 0) {
                        Log.d(BackdropTag, "record start size=${width}x$height")
                        recording.captured = runCatching {
                            layer.record(this, layoutDirection, IntSize(width, height)) {
                                this@drawWithContent.drawContent()
                            }
                        }.onFailure {
                            Log.w(BackdropTag, "record failed: ${it.message}")
                        }.isSuccess
                        recording.width = width
                        recording.height = height
                    } else {
                        recording.captured = false
                        Log.w(BackdropTag, "record skipped size=${width}x$height")
                    }
                }
            },
    ) { content() }

    LaunchedEffect(active) {
        if (!active) {
            // 等退场动画演完再丢：否则滑出过程中面板会从半透明硬切回不透明深色。
            delay(BackdropReleaseDelayMs)
            backdrop = null
            return@LaunchedEffect
        }
        val source = captureBackdrop(layer, pending, recording)
        if (source == null) {
            Log.w(BackdropTag, "bitmap null（回退纯色）")
            backdrop = null
            return@LaunchedEffect
        }
        val blurred = withContext(Dispatchers.Default) {
            runCatching { blurForBackdrop(source) }
                .onFailure { Log.w(BackdropTag, "blur failed: ${it.message}") }
                .getOrNull()
        }
        if (blurred == null) {
            Log.w(BackdropTag, "bitmap null（回退纯色）blur failed")
            backdrop = null
            return@LaunchedEffect
        }
        Log.d(
            BackdropTag,
            "bitmap ready=${recording.width}x${recording.height} blur=${blurred.width}x${blurred.height}",
        )
        backdrop = blurred
    }
    return backdrop
}

/**
 * 录一帧并取成位图：每轮"请求录制 → 让出两帧等 draw 收尾 → 取位图"，任一轮成功就返回。
 * 全失败返回 null，由调用方回退纯色；每一轮的失败原因都单独打日志，方便定位是哪一步断的。
 */
private suspend fun captureBackdrop(
    layer: GraphicsLayer,
    pending: MutableState<Boolean>,
    recording: BackdropRecording,
): ImageBitmap? {
    repeat(BackdropRecordAttempts) { attempt ->
        val round = attempt + 1
        // 先清旗标：draw 里只有在 record() 真正成功时才会把它置回 true。
        recording.captured = false
        pending.value = true
        // 帧回调先于同一帧的 draw 执行：让出一帧录，再让一帧等那一帧的 draw 收尾。
        withFrameNanos { }
        withFrameNanos { }
        if (!recording.captured) {
            Log.w(BackdropTag, "record not captured attempt=$round")
            return@repeat
        }
        val shot = runCatching { layer.toImageBitmap() }
            .onFailure { Log.w(BackdropTag, "toImageBitmap failed attempt=$round: ${it.message}") }
            .getOrNull()
        if (shot != null) return shot
    }
    return null
}

/**
 * 面板**正后方**那一层模糊快照：方案 A 的关键一步。
 *
 * 面板自己是半透明的，但它透出来的不能是清晰的实时主页——所以先在这一层把画面糊掉，面板再压上去，
 * 合起来就是"半透明 + 背后是模糊快照"。这一层必须画在面板**外面**（面板之前的兄弟节点）：
 * 以前把它画在面板自己的 drawBehind 里、下面还垫一层不透明 [WbColor.Bg]，结果就是滑入过程中看着透、
 * 一停下来（alpha = 1）完全不透。
 *
 * 裁切 / 缩放（[panelFraction] = 面板占屏宽的比例，0.46）：
 *  - 源矩形：快照的「原屏幕左 46% × 满高」——只取主页左侧那一条，右边清晰的半屏不动；
 *  - 目标矩形：本节点（满屏）的左上角起、宽 `panelFraction × [BackdropSpread]`≈ 51.5% 屏宽、满高，
 *    左对齐铺满。比面板略宽是给面板右缘留 12% 的模糊垫子，避免面板边缘突然接上清晰主页。
 *
 * 位移/淡入不在这里做：调用方用和面板同一个 reveal 值驱动 graphicsLayer，两层共用一条曲线，
 * 所以不会出现"背景先单独露一帧"。位图为 null 时这一层什么都不画（面板自己退化为不透明底）。
 */
@Composable
fun Modifier.backdropSnapshot(backdrop: ImageBitmap?, panelFraction: Float): Modifier {
    // 只在"有没有模糊图"翻转时打一行：draw 每帧都跑，逐帧打会把 logcat 刷满。
    val logged = remember { intArrayOf(-1) }
    return drawBehind {
        val present = backdrop != null
        if (logged[0] != (if (present) 1 else 0)) {
            logged[0] = if (present) 1 else 0
            Log.d(BackdropTag, "draw backdrop layer=${if (present) "present" else "absent"}")
        }
        if (backdrop == null) return@drawBehind
        val dstWidth = (size.width * panelFraction * BackdropSpread).roundToInt().coerceAtLeast(1)
        val dstHeight = size.height.roundToInt().coerceAtLeast(1)
        val srcWidth = (backdrop.width * panelFraction).roundToInt().coerceAtLeast(1)
        drawImage(
            image = backdrop,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(srcWidth, backdrop.height),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(dstWidth, dstHeight),
            alpha = BackdropAlpha,
            filterQuality = FilterQuality.Low,
        )
    }
}

/**
 * 面板本体：**半透明**底 [PanelBaseAlpha] → 文字暗层 [PanelTextDimAlpha] → 白 10% 提亮 →
 * 贴内侧 1dp 白 12% 的轮廓（[WbSoftHairlineColor]）。
 *
 * 轮廓这条线过去的版本只在右缘画一道竖线，用户当时看到的是"右边有一条隐约的灰线"，于是被拿掉了。
 * 现在它回来了，但换了一种画法：**跟着面板自己的形状走**（[DrawerPanelShape]，右两角 24dp、左缘
 * 与屏幕边重合），四边一整圈、贴内侧 1dp、白 12%——和全站行 / 卡片 / 按钮上的 [wbSoftHairline]
 * 是同一档，作用是把面板与它正前方的画面分开，而不是单独标一条边。
 *
 * 这里不再画模糊图、也不再垫不透明底：面板只负责"压暗 + 保可读"，画面本身来自它正后方那层
 * [backdropSnapshot]，所以静止态（reveal = 1）依然是透的，透出来的是糊过的内容。
 *
 * [shape] 必须与调用方 clip 面板用的形状一致，否则内描边的角不会与面板的圆角同心。
 *
 * [backdrop] 为 null（首帧还没算好 / 录制失败）时退化为不透明 [WbColor.Bg]，绝不回退到静态图；
 * 日志由 [rememberScreenBackdrop] 打「bitmap null（回退纯色）」，这里再补一行 panel base。
 */
@Composable
fun Modifier.panelSurface(
    backdrop: ImageBitmap?,
    shape: RoundedCornerShape = DrawerPanelShape,
): Modifier {
    val logged = remember { intArrayOf(-1) }
    // 在这里（组合期）读 WbColor.Bg：换主题预设 → 本组合重组 → draw 拿到新色阶。
    // 放到 draw 里读虽然也能重绘，但 panelSurface 的日志与兜底判定都依赖这次组合，统一在组合期读。
    val base = WbColor.Bg.copy(alpha = PanelBaseAlpha)
    val opaque = WbColor.Bg
    val textDim = WbColor.Bg.copy(alpha = PanelTextDimAlpha)
    val hairline = WbSoftHairlineColor
    val hairlineWidth = WbSoftHairline
    return drawBehind {
        val present = backdrop != null
        if (logged[0] != (if (present) 1 else 0)) {
            logged[0] = if (present) 1 else 0
            Log.d(BackdropTag, "panel base=${if (present) "translucent" else "opaque（回退纯色）"}")
        }
        drawRect(if (present) base else opaque)
        if (present) drawRect(textDim)
        drawRect(BackdropLift)
        drawPanelHairline(shape, hairline, hairlineWidth.toPx())
    }
}

/** 整屏位图 → 1/4 缩小 → 盒滤模糊 → Compose 位图。 */
private fun blurForBackdrop(source: ImageBitmap): ImageBitmap {
    // 录制回来的位图可能是 HARDWARE config，先在软件位图上落一份，后面整套像素运算才是确定的。
    val raw = source.asAndroidBitmap()
    val full = if (raw.config == Bitmap.Config.HARDWARE) {
        raw.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        raw
    }
    val smallWidth = (full.width / BackdropDownscale).coerceAtLeast(1)
    val smallHeight = (full.height / BackdropDownscale).coerceAtLeast(1)
    val small = Bitmap.createBitmap(smallWidth, smallHeight, Bitmap.Config.ARGB_8888)
    Canvas(small).drawBitmap(
        full,
        Rect(0, 0, full.width, full.height),
        Rect(0, 0, smallWidth, smallHeight),
        Paint(Paint.FILTER_BITMAP_FLAG),
    )
    val pixels = IntArray(smallWidth * smallHeight)
    small.getPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
    blurPixels(pixels, smallWidth, smallHeight, boxRadius(BackdropSigma / BackdropDownscale))
    // Frosted glass reads as translucent only when the sample is lifted: the home page behind
    // the panel is mostly dark, so an un-boosted blur blends into the dark panel base and looks
    // opaque. A gain + offset makes the blur a visible milky texture without revealing details.
    for (index in pixels.indices) {
        val color = pixels[index]
        val a = (color ushr 24) and 0xFF
        val r = (((color shr 16) and 0xFF) * 2.30f + 26f).toInt().coerceAtMost(255)
        val g = (((color shr 8) and 0xFF) * 2.30f + 26f).toInt().coerceAtMost(255)
        val b = ((color and 0xFF) * 2.30f + 26f).toInt().coerceAtMost(255)
        pixels[index] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    small.setPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
    return small.asImageBitmap()
}

/** 三次可分离盒滤，结果留在 [pixels] 里。 */
private fun blurPixels(pixels: IntArray, width: Int, height: Int, radius: Int) {
    if (radius < 1 || width < 2 || height < 2) return
    val scratch = IntArray(pixels.size)
    repeat(BackdropBoxPasses) {
        boxBlurAxis(pixels, scratch, width, height, radius, horizontal = true)
        boxBlurAxis(scratch, pixels, width, height, radius, horizontal = false)
    }
}

/** 一个方向上的滑窗盒滤：进一个像素、出一个像素，边缘按 clamp 取值。 */
private fun boxBlurAxis(
    source: IntArray,
    target: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    horizontal: Boolean,
) {
    val lineCount = if (horizontal) height else width
    val lineLength = if (horizontal) width else height
    val step = if (horizontal) 1 else width
    val lineStep = if (horizontal) width else 1
    val window = 2 * radius + 1
    val last = lineLength - 1

    for (line in 0 until lineCount) {
        val origin = line * lineStep
        var a = 0
        var r = 0
        var g = 0
        var b = 0
        for (k in -radius..radius) {
            val color = source[origin + k.coerceIn(0, last) * step]
            a += (color ushr 24) and 0xFF
            r += (color ushr 16) and 0xFF
            g += (color ushr 8) and 0xFF
            b += color and 0xFF
        }
        for (i in 0 until lineLength) {
            target[origin + i * step] =
                ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
            val out = source[origin + (i - radius).coerceIn(0, last) * step]
            val into = source[origin + (i + radius + 1).coerceIn(0, last) * step]
            a += ((into ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
            r += ((into ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
            g += ((into ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
            b += (into and 0xFF) - (out and 0xFF)
        }
    }
}

/** N 次盒滤逼近 sigma 所需的（奇数）窗口半径。 */
private fun boxRadius(sigma: Float): Int {
    if (sigma <= 0f) return 0
    val ideal = floor(sqrt(12f * sigma * sigma / BackdropBoxPasses + 1f)).toInt()
    val odd = if (ideal % 2 == 0) ideal - 1 else ideal
    return ((odd - 1) / 2).coerceAtLeast(0)
}

/**
 * 浮层面板底：**裁剪到 [shape] → 后方模糊内容 → 深色基面 → 文字暗层 → 白 10% 提亮**。
 *
 * [backdrop] 是宿主用 [rememberScreenBackdrop] 录下来的那张模糊图（设置面板就是这么用的：那份
 * 快照录的是"浮层出现之前的这一屏"）。拿得到 → 真毛玻璃，面板是 72% 的深色基面压在糊过的画面上；
 * 拿不到（默认 null / 首帧还没算好 / 录制失败）→ 按 [overlayGlassPlan] 退化回改前的样式：
 * 不透明深色基面 + 白 10%。两种情况下都不会出现"面板透明成一片背景"的帧。
 *
 * 模糊图按**整张铺进面板**（不裁源矩形）：抽屉那层 [backdropSnapshot] 只取屏幕左侧 46%（面板自己
 * 就在左边），而浮层是画面中央的一块，取整张才对应"它压住的那片画面"。
 */
@Composable
fun Modifier.overlayGlassFill(
    shape: RoundedCornerShape,
    backdrop: ImageBitmap?,
    idleBaseAlpha: Float = 1f,
): Modifier {
    // 组合期读主题色阶与计划：换主题 / 模糊图就位 → 重组 → draw 拿新值（与 panelSurface 同一套约定）。
    val base = WbColor.Surface
    val dim = WbColor.Bg
    val plan = overlayGlassPlan(backdrop != null, idleBaseAlpha)
    return this.clip(shape).drawBehind {
        val image = backdrop
        if (plan.blurVisible && image != null) {
            drawImage(
                image = image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(image.width, image.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(
                    size.width.roundToInt().coerceAtLeast(1),
                    size.height.roundToInt().coerceAtLeast(1),
                ),
                alpha = 1f,
                filterQuality = FilterQuality.Low,
            )
        }
        drawRect(base.copy(alpha = plan.baseAlpha))
        if (plan.dimAlpha > 0f) drawRect(dim.copy(alpha = plan.dimAlpha))
        drawRect(BackdropLift)
    }
}

/**
 * 贴内侧 1dp 内描边，**每个角单独取半径**（[color] / [strokeWidth] 由调用方给）。
 *
 * 为什么不用 [wbSoftHairline]：那个只吃一个角半径（`shape.topStart`），而抽屉面板四个角是两两不同的
 * （右 24dp、左直角）。单个半径画出来会在左边鼓出两段多余弧线，所以这里按四角各自取半径。
 * 几何与 [wbSoftHairline] 一致：整条线落在控件内侧（中心线内缩半个线宽），圆角同步减半个线宽，
 * 内缘才与控件自己的圆角同心。
 */
private fun DrawScope.drawPanelHairline(shape: RoundedCornerShape, color: Color, strokeWidth: Float) {
    val half = strokeWidth / 2f
    val width = size.width - strokeWidth
    val height = size.height - strokeWidth
    if (half <= 0f || width <= 0f || height <= 0f) return
    fun radiusOf(corner: CornerSize): Float =
        (corner.toPx(this.size, this) - half).coerceAtLeast(0f)
    val outline = RoundRect(
        left = half,
        top = half,
        right = half + width,
        bottom = half + height,
        topLeftCornerRadius = CornerRadius(radiusOf(shape.topStart)),
        topRightCornerRadius = CornerRadius(radiusOf(shape.topEnd)),
        bottomRightCornerRadius = CornerRadius(radiusOf(shape.bottomEnd)),
        bottomLeftCornerRadius = CornerRadius(radiusOf(shape.bottomStart)),
    )
    drawPath(
        path = Path().apply { addRoundRect(outline) },
        color = color,
        style = Stroke(strokeWidth),
    )
}

/**
 * 设置面板的位移层：进场从 +8dp 浮上来，退场落回 +8dp（[WbOverlayMotion.settingsLift]）。
 *
 * 只加位移，**不叠加第二条 alpha 通道**：面板自己的 reveal（进场）和外层 exit 的 `fadeOut` 已经是
 * 面板曲线（`WbMotion.panel()` 420ms），再压一条 220ms 的 alpha 会把还没滑完的面板提前抹掉 ——
 * 退场就从"滑出去"变成"原地消失"。所以这里只补需求里缺的那一维（竖直 8dp）。
 *
 * 起点**不是** 0：面板第一次组合时就该站在 +8dp 上，再往 0 走，所以用 [Animatable] 而不是
 * `animateFloatAsState`（后者第一帧直接取目标值，进场那一趟会被吃掉）。
 * 关掉 UI 动画时直接落到目标值，一次都不演。
 */
@Composable
internal fun Modifier.settingsPanelLift(visible: Boolean): Modifier {
    val liftPx = with(LocalDensity.current) { WbOverlayMotion.settingsLift.toPx() }
    val motionOn = LocalUiAnimations.current
    val offset = remember { Animatable(liftPx) }
    LaunchedEffect(visible, motionOn) {
        val target = if (visible) 0f else liftPx
        if (!motionOn) {
            offset.snapTo(target)
            return@LaunchedEffect
        }
        offset.animateTo(
            targetValue = target,
            // 进 / 出各用 WbMotion 里那两条面板 spec（320 缓出立方 / 220 缓入立方）。
            animationSpec = if (visible) WbMotion.panelEnter else WbMotion.panelExit,
        )
    }
    return this.graphicsLayer { translationY = offset.value }
}

