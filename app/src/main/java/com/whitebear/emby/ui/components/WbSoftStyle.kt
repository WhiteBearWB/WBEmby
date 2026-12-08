package com.whitebear.emby.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.uiDp

/**
 * 「苹果美学」的样式尺子：滑块、设置面板、搜索页共用一套圆角 / 白叠加 / 焦点态。
 * 颜色仍然只从 [WbColor] 推导，不引入新的彩色。
 */

/**
 * 行、卡片圆角：20dp（苹果化的更圆一档）。[com.whitebear.emby.ui.theme.WbDimens.PosterCorner] 取同一
 * 个值，卡面 / 图片 / 骨架屏因此不会出现"内容 20、底 16"的错位。
 */
val WbSoftCardCorner = 20.dp

/**
 * 面板、浮层圆角：24dp —— 比卡片再大一档，面板要"托住"里面的卡片。
 *
 * 面板里的子项必须取同心圆角（外圆角 − 内边距），否则子项的四角会把面板的圆角啃出缺口；
 * 气泡菜单就是这么算的（见 Overlays 里的 MenuItemCorner）。
 */
val WbSoftPanelCorner = 24.dp

/** 行内留白 22dp / 行间留白 16dp / 面板内边距 28dp（更圆的同时更松）。 */
val WbSoftRowPadH = 22.dp
val WbSoftRowPadV = 16.dp
val WbSoftRowGap = 16.dp
val WbSoftPanelPad = 28.dp

/** 层次用半透明白叠加，不用实心色：常规 8%、焦点 14%（配合 2dp 强描边提一档）。 */
val WbSoftFill = Color.White.copy(alpha = 0.08f)
val WbSoftFillFocused = Color.White.copy(alpha = 0.14f)

/**
 * 选中面：实心白底 + 其上的近黑字（取代旧的全站蓝色强调面）。
 *
 * 规则只有一条——「选中 = 白底黑字，未选中 = 半透明白字」：
 * 常态纯白，焦点态白 92%（配合 2dp 白 65% 焦点环 + 1.01 缩放再提一档）。
 */
val WbSoftSelectedFill = Color.White
val WbSoftSelectedFillFocused = Color.White.copy(alpha = 0.92f)

/** 白底上的底色文字：近黑（#0B0F14），不用纯黑，避免和暗色背景断开。 */
val WbSoftOnSelected = Color(0xFF0B0F14)

/** 更浅的自绘控件底色（滑块分段、键盘按键）：白 8%，与行填充同一档。 */
val WbSoftTint = Color.White.copy(alpha = 0.08f)

/**
 * 面板底色：白 10%（提亮层，不是实心浅色）。
 *
 * 面板 = 深色基面 + 这一层白 10%：白色叠加让面板在任何背景（含设置页的模糊快照）上都保持
 * 同一个"抬起一层"的观感，换实心色则做不到。设置面板（PanelBackdrop.panelSurface）与两个浮层
 * 吃的是同一个 [WbSoftSurface]，全站面板因此是同一层灰。
 */
val WbSoftSurface = Color.White.copy(alpha = 0.10f)

/** 极低对比分隔线。 */
val WbSoftDivider = Color.White.copy(alpha = 0.05f)

/** 内描边线宽：1dp。 */
val WbSoftHairline = 1.dp

/** 内描边不透明度：白 12%（常态）。 */
const val WB_SOFT_HAIRLINE_ALPHA = 0.12f

/** 焦点态内描边不透明度：白 18%（C 方案：焦点时把内描边从 12% 提到 18%，不再画 2dp 外扩环）。 */
const val WB_SOFT_HAIRLINE_ALPHA_FOCUS = 0.18f

/**
 * 卡面的两档底色（**纯数字 token**）：常态白 8%、焦点白 16%（= 8% 底 + 8% 提亮）。
 *
 * 这两个数是 am_atv 的 FocusSurface 原值（background 8% / focusedBackground 16%）。卡片上是这么落地的：
 * 卡面底色恒定取 [WB_CARD_FILL_ALPHA]（图片不透明，底色只在不带封面的卡上看得到），
 * 焦点时再在内容**之上**叠一层 [WB_FOCUS_LIFT_ALPHA] 的提亮 —— 两者相加正好是 16%。
 */
const val WB_CARD_FILL_ALPHA = 0.08f
const val WB_CARD_FILL_ALPHA_FOCUS = 0.16f

/** 焦点提亮：焦点时在卡面上叠一层白 8%（= 16% − 8%，见 [WB_CARD_FILL_ALPHA_FOCUS]）。 */
const val WB_FOCUS_LIFT_ALPHA = WB_CARD_FILL_ALPHA_FOCUS - WB_CARD_FILL_ALPHA

/** 卡面底色：恒定的白 8%（不再随焦点在两档之间插值——提亮那一层负责焦点）。 */
val WbSoftCardFill = Color.White.copy(alpha = WB_CARD_FILL_ALPHA)

/** 内描边颜色：白 12%（常态；焦点档见 [wbHairlineAlpha]）。 */
val WbSoftHairlineColor = Color.White.copy(alpha = WB_SOFT_HAIRLINE_ALPHA)

/**
 * 内描边的几何（单位：px）。
 *
 * 纯函数、与测量无关：线宽、内缩、圆角、描边矩形全部由控件边界推出来，所以"画一条内描边"
 * 不可能改变控件长宽 —— 这也是它走 drawBehind 而不是 padding / border 的原因。
 *
 * 几何：整条线（[strokePx] 宽）落在控件**内侧**。中心线内缩半个线宽 → 外缘正好压在边界上，
 * 内缘落在 [insetPx] 处，描边矩形的宽高因此是「控件尺寸 − 线宽」；圆角同步减半个线宽，
 * 内缘才与控件自己的圆角同心（1dp 线不会在圆角处鼓出一个小角）。
 */
internal data class WbHairlineGeometry(
    val strokePx: Float,
    val insetPx: Float,
    val cornerPx: Float,
    val widthPx: Float,
    val heightPx: Float,
)

/** 由控件尺寸 / 圆角 / 线宽推出内描边几何；控件比线还窄时把矩形夹成 0（不画，也不抛）。 */
internal fun wbHairlineGeometry(sizePx: Size, cornerPx: Float, strokePx: Float): WbHairlineGeometry {
    val stroke = strokePx.coerceAtLeast(0f)
    val inset = stroke / 2f
    return WbHairlineGeometry(
        strokePx = stroke,
        insetPx = inset,
        cornerPx = (cornerPx - inset).coerceAtLeast(0f),
        widthPx = (sizePx.width - stroke).coerceAtLeast(0f),
        heightPx = (sizePx.height - stroke).coerceAtLeast(0f),
    )
}

/**
 * 焦点进度 → 内描边不透明度（**纯函数**）：0 = 常态 12%（[WB_SOFT_HAIRLINE_ALPHA]），
 * 1 = 焦点 18%（[WB_SOFT_HAIRLINE_ALPHA_FOCUS]），中间线性。
 *
 * 两个端点由 token 决定，插值由这一条式子决定 —— 卡片 / 列表行画的那条 1dp 线就是它的返回值，
 * 单测断言的就是它（不需要渲染一帧）。
 */
fun wbHairlineAlpha(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    return WB_SOFT_HAIRLINE_ALPHA + (WB_SOFT_HAIRLINE_ALPHA_FOCUS - WB_SOFT_HAIRLINE_ALPHA) * t
}

/**
 * 焦点进度 → 提亮叠层的不透明度（**纯函数**）：0 = 不提亮，1 = 白 4%（[WB_FOCUS_LIFT_ALPHA]）。
 *
 * 提亮做成"叠一层白"而不是改图片的颜色矩阵：见 [wbCardFocusOverlay] 的理由。
 */
fun wbFocusLiftAlpha(progress: Float): Float = WB_FOCUS_LIFT_ALPHA * progress.coerceIn(0f, 1f)

/** 说明文字：字号 / 行高直接跟 [WbType.Caption]（13sp / 18sp），这里只补字重与次要色。 */
val WbSoftCaption: TextStyle = WbType.Caption.copy(
    fontWeight = FontWeight.Normal,
    color = WbColor.TextSecondary,
)

/** 行标题：19sp SemiBold，和 56dp 内容左边缘对齐（标题 Row 用 ScreenPadH）。 */
val WbSoftSectionTitle: TextStyle = WbType.Section.copy(
    fontSize = 19.sp,
    lineHeight = 24.sp,
    fontWeight = FontWeight.SemiBold,
)

/**
 * 顶部栏 / 播放器圆形图标按钮：1080p 上直径 44dp / 图标 20dp（按钮间距 12dp 不缩放，它是
 * 按钮之间的呼吸，不参与图标本身的可点面积）。
 *
 * 尺寸跟屏宽走同一套倍率（见 [com.whitebear.emby.ui.theme.UiScale]）：1080p 原样，4K 翻倍，
 * 否则按钮旁边按倍率放大的文字会把它挤成一个小圆点。
 */
val WbSoftIconButtonSize: Dp
    @Composable
    @ReadOnlyComposable
    get() = uiDp(44.dp)

val WbSoftIconSize: Dp
    @Composable
    @ReadOnlyComposable
    get() = uiDp(20.dp)
val WbSoftIconGap = 12.dp

/**
 * 焦点缩放：轻微 1.01，不做强对比撞色。
 *
 * **只留给按钮 / chip / 顶栏图标 / 设置行这类"小控件"**：它们的父容器余量是按 1.01 算的
 * （例如设置面板的 FocusScaleSlack），换成 1.05 会横向溢出被面板裁掉。
 * 卡片与列表行走 [WbMotion.FocusScaleUp]（1.025），见下面三个常量。
 */
const val WB_SOFT_FOCUS_SCALE = 1.01f

/**
 * 库卡 / 继续观看卡 / "查看全部"的焦点缩放：就是 token [WbMotion.FocusScaleUp]（1.025）。
 *
 * 以前这里是独立的字面量，现在直接引用动效 token："卡片放大多少"全仓只有一个数。
 * 行内上下留白按它重算（见 libraryRowScaleInset / backdropRowScaleInset）。
 */
const val WB_LIBRARY_FOCUS_SCALE = WbMotion.FocusScaleUp

/**
 * 海报卡的焦点缩放（只作用于 [PosterCard]：首页海报行 + 媒体库网格）。
 *
 * 海报卡曾经单独放大到 1.10，后来收成 1.05，这一轮跟 am_atv 的焦点框对齐再收到
 * [WbMotion.FocusScaleUp] = 1.025：**一切卡片同一个放大档**，"选中"的对比交给那一圈玻璃框。
 * 行内上下留白仍按这个值算（[posterRowScaleInset]），父容器的裁切余量因此只多不少。
 */
const val WB_POSTER_FOCUS_SCALE = WbMotion.FocusScaleUp

/** 紧邻焦点卡的那一张（行内 / 网格内 index ±1）的缩放：同为 1.025（相邻档不再单独一档）。 */
const val WB_POSTER_NEIGHBOUR_SCALE = WbMotion.FocusScaleUp

/**
 * 强焦点描边的宽度与透明度（2dp 白 65%）——**全站默认**。
 *
 * 用户：「卡片选中的线条是变粗了，但其他的部分呢，其他的UI也要改」。
 * 以前卡片走 2dp/70%、其它控件走 1dp/30%，两套并存看着不像同一个设计。
 * 现在海报卡 / 横版卡 / 库卡 / 设置行 / 按钮 / chip / 滑块 / 顶栏图标 /
 * 季卡 / 集卡 / 演员卡 / 播放选项 / 服务器卡 / 搜索框全部走这一档。
 */
val WbSoftRingWidth = 2.dp
const val WB_SOFT_RING_ALPHA = 0.65f

/**
 * 外扩焦点环的间隙：环的**内缘**落在控件边界之外 3dp（见 [wbSoftFocusRingOutside]）。
 * 只给「白底选中态」用；线宽与不透明度与贴边环**完全一致**（2dp / 65%），差别只有这条 3dp 暗缝。
 *
 * 用户：「白底黑字的那些按键选中的时候框线不明显…框线需要稍微大一圈，让框线和按键之间有点
 * 间隙」。白底按钮上 2dp 白环贴边描一道，环几乎并进按钮里；把环整体推到边界之外，中间那条
 * 3dp 的暗缝就是「选中」的唯一可见证据。所以这个值不是装饰，改小就退回原症状。
 */
val WbSoftRingOutset = 3.dp

/**
 * 描边实现：只差 width/alpha，淡入淡出走 WbMotion.standard（与缩放同一条 spring）。
 *
 * ⚠ 非播放器页面**不要**再用这两个环（[wbSoftFocusRing] / [wbSoftFocusRingOutside]）：
 * 全站的焦点视觉只有一个入口 [com.whitebear.emby.ui.components.wbFocusableFrame]
 * （FocusFrame.kt 的玻璃框）。它们现在只服务播放器（全屏视频上不适合再叠一圈玻璃边，
 * 会跟画面抢视觉），是唯一被保留的第二套焦点视觉。
 */
@Composable
private fun Modifier.wbSoftBorder(
    focused: Boolean,
    shape: Shape,
    width: Dp,
    focusedAlpha: Float,
    label: String,
): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (focused) focusedAlpha else 0f,
        // 焦点描边走 WbMotion.standard（全站焦点手感就这一条），关掉动画时 snap —— 不再是一个
        // 自成一套的 200ms tween：描边、底色、缩放三者的停稳时间必须是同一个数。
        animationSpec = wbMotionSpec(WbMotion.standard),
        label = label,
    )
    if (alpha <= 0.01f) return this
    return this.border(width, WbColor.FocusRing.copy(alpha = alpha), shape)
}

/** 默认焦点描边：2dp 白 65%，standard 曲线淡入淡出。 */
@Composable
fun Modifier.wbSoftFocusRing(focused: Boolean, shape: Shape): Modifier =
    wbSoftBorder(focused, shape, WbSoftRingWidth, WB_SOFT_RING_ALPHA, "wbSoftFocusRing")

/**
 * 内描边：贴控件**内侧**画 1dp 白 12% 的轮廓（[WbSoftHairline] / [WB_SOFT_HAIRLINE_ALPHA]）。
 *
 * 为什么走 drawBehind 而不是 [border] / padding：**不参与布局**。控件尺寸、位置、内边距一个像素
 * 都不变，多出来的只是一圈绘制（几何由 [wbHairlineGeometry] 这个纯函数算，可单测）。
 *
 * 与焦点环的关系：
 *  - 贴边环（[wbSoftFocusRing]）是 2dp 画在边界上，而整条内描边（1dp，中心线内缩 0.5dp）都落在
 *    它的线宽之内、被完整盖住 —— 焦点态不会出现"双线"；
 *  - 外扩环（[wbSoftFocusRingOutside]）画在边界之外 [WbSoftRingOutset] 处，与内侧这条根本不重叠。
 *
 * 这一条是**静态轮廓**（恒定 12% / [WB_SOFT_HAIRLINE_ALPHA]），只服务"画在控件底下也不会被盖住"的面：
 * 面板 / 行 / 按钮 / 胶囊。焦点态要把它提到 18% 的那些控件（图片卡 / 列表行）走 [wbCardFocusOverlay]：
 * 那条线画在内容**之上**（图片卡的不透明内容会整块盖住 drawBehind），并按焦点进度在 12% ⇄ 18% 插值。
 *
 * 调用顺序：clip(shape) 之后（描边跟着控件圆角裁）、background(fill) 之后、padding(...) 之前 ——
 * 图层压在填充上、内容下。
 */
fun Modifier.wbSoftHairline(
    shape: RoundedCornerShape,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return this
    return drawBehind {
        if (size.width <= 0f || size.height <= 0f) return@drawBehind
        val geometry = wbHairlineGeometry(size, shape.topStart.toPx(size, this), WbSoftHairline.toPx())
        if (geometry.widthPx <= 0f || geometry.heightPx <= 0f) return@drawBehind
        drawRoundRect(
            color = WbSoftHairlineColor,
            topLeft = Offset(geometry.insetPx, geometry.insetPx),
            size = Size(geometry.widthPx, geometry.heightPx),
            cornerRadius = CornerRadius(geometry.cornerPx, geometry.cornerPx),
            style = Stroke(geometry.strokePx),
        )
    }
}

/**
 * 卡片 / 列表行的焦点叠层：**提亮 + （可选）内描边**，画在内容**之上**。
 *
 * 共用同一条焦点曲线 [WbMotion.focusSpring]，和 [rememberFocusScale] 的放大是同一时刻停稳的两件事：
 *
 *  - **提亮**：叠一层白 8%（[wbFocusLiftAlpha]，卡面因此从白 8% 走到白 16%）。为什么不用 graphicsLayer
 *    的颜色矩阵 / RenderEffect：那会把这张卡变成一次**离屏合成**（先渲进缓冲、再带颜色变换贴回来），
 *    一屏十几张卡就是十几个离屏缓冲；白叠加只是在同一个绘制节点里多画一条 rect，代价是常数级的。
 *  - **内描边**（[hairline] = true 时的 1dp，常态 12% → 焦点 18%）：几何复用 [wbHairlineGeometry]。
 *
 * [hairline] 默认 true，但**内置卡片传 false**：卡片的轮廓现在已经由 [wbFocusableFrame] 那一圈
 * 2.5dp 玻璃边 + 0.7dp 内侧高光承担（见 FocusFrame.kt）。卡自己再画一条 1dp 线，会在玻璃框里面
 * 多出一道平行的浅线，看起来像"双框"——用户上一轮说的"框看不见"，不是要把第二条线也留着。
 *
 * 只画，不测量：都在 `drawWithContent` 里，控件尺寸 / 位置 / 内边距一个像素都不变（不引起布局跳动）。
 * 调用顺序：`.clip(shape)` **之后**（叠层跟着控件圆角裁）、`.background(fill)` 之后，并且挂在**图片那个
 * 节点**上（海报卡是图片 Box、库卡是封面 Box）—— 它要让图片亮起来，不是让文字亮起来。
 */
@Composable
fun Modifier.wbCardFocusOverlay(
    focused: Boolean,
    shape: RoundedCornerShape,
    hairline: Boolean = true,
): Modifier {
    val progress by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = wbMotionSpec(WbMotion.focusSpring),
        label = "wbCardFocusOverlay",
    )
    return this.drawWithContent {
        drawContent()
        val lift = wbFocusLiftAlpha(progress)
        if (lift > 0f) drawRect(Color.White, alpha = lift)
        if (!hairline) return@drawWithContent
        if (size.width <= 0f || size.height <= 0f) return@drawWithContent
        val geometry = wbHairlineGeometry(size, shape.topStart.toPx(size, this), WbSoftHairline.toPx())
        if (geometry.widthPx <= 0f || geometry.heightPx <= 0f) return@drawWithContent
        drawRoundRect(
            color = Color.White.copy(alpha = wbHairlineAlpha(progress)),
            topLeft = Offset(geometry.insetPx, geometry.insetPx),
            size = Size(geometry.widthPx, geometry.heightPx),
            cornerRadius = CornerRadius(geometry.cornerPx, geometry.cornerPx),
            style = Stroke(geometry.strokePx),
        )
    }
}

/**
 * 外扩焦点环：环画在控件边界**之外** [WbSoftRingOutset]（3dp）处，不是贴边描一道。
 *
 * 几何（全部由 [shape] 与 [width] 推出来，调用方不用自己算圆角）：
 *  - 环宽 = [width]（默认 [WbSoftRingWidth] 2dp），颜色 = [WbColor.FocusRing] × [ringAlpha]
 *    （默认 [WB_SOFT_RING_ALPHA] 65%）—— **只动几何，配色一个字没改**；
 *  - 环内缘距控件边界 3dp，所以环的**中心线**在 `3dp + width/2` 处（2dp 环 → 4dp）；
 *  - 环的圆角 = 控件圆角 + 中心线偏移：控件圆角按原始尺寸由 `shape.topStart.toPx(size)` 求出，
 *    加上 `3dp + width/2` 后继续同心，内缘正好是「控件圆角 + 3dp」；
 *    `RoundedCornerShape(50)` 这种百分比圆角也自动成立（原始圆角 = minDim/2，外扩后 =
 *    minDim/2 + 4dp）。
 *
 * 为什么用 drawBehind 而不是 padding：**不参与布局**。控件尺寸、位置、对齐一个像素都不变，
 * 多出来的那一圈只是绘制。
 *
 * ⚠ 调用顺序：必须放在 `.clip(shape)` **之前**（链上越靠前越外层）。放在 clip 之后会被自己的
 * 圆角裁掉外扩的那 5dp；放在 `graphicsLayer { alpha }`（设置页的 wbStaggerIn 就是）之后则会按图层
 * 边界裁——两种情况都退回「看不见外扩」。父容器的裁切余量见
 * [com.whitebear.emby.ui.screens.settings.FocusScaleSlack]。
 *
 * 只给「选中面」用：白底黑字的按钮 / chip / 选项行。灰底与透明底的大面积行、海报卡、
 * 顶栏图标、输入框继续走贴边的 [wbSoftFocusRing]，避免顺手改掉别的页面观感。
 */
@Composable
fun Modifier.wbSoftFocusRingOutside(
    focused: Boolean,
    shape: RoundedCornerShape,
    width: Dp = WbSoftRingWidth,
    ringAlpha: Float = WB_SOFT_RING_ALPHA,
    label: String = "wbSoftFocusRingOutside",
): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (focused) ringAlpha else 0f,
        // 与贴边环同一条 WbMotion.standard：两种环的淡入淡出必须停稳在同一时刻。
        animationSpec = wbMotionSpec(WbMotion.standard),
        label = label,
    )
    if (alpha <= 0.01f) return this
    return this.drawBehind {
        val stroke = width.toPx()
        // 中心线 = 内缘间隙 + 半个环宽；圆角同步长出同样的量，内外两缘才同心。
        val centerline = WbSoftRingOutset.toPx() + stroke / 2f
        val corner = shape.topStart.toPx(size, this) + centerline
        drawRoundRect(
            color = WbColor.FocusRing.copy(alpha = alpha),
            topLeft = Offset(-centerline, -centerline),
            size = Size(size.width + centerline * 2f, size.height + centerline * 2f),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(stroke),
        )
    }
}

/** 填充高亮（8% → 14%）+ 默认描边（2dp 白 65%）+ 轻微缩放。⚠ 只剩播放器在用，见 [wbSoftBorder]。 */
@Composable
fun Modifier.wbSoftFocus(
    focused: Boolean,
    shape: Shape,
    scale: Float = WB_SOFT_FOCUS_SCALE,
): Modifier = this.wbFocusScale(focused, scale).wbSoftFocusRing(focused, shape)

/**
 * 面板 / 浮层底：深色基面 + [WbSoftSurface]（白 10%）提亮，**不换实心浅色**。
 *
 * 两段都不能省：只铺白色 10% 会变成一块半透明灰片，压在任何背景上白字都读不清；只铺深色基面，
 * 面板与背景之间就没有"抬起一层"的界线。设置面板（PanelBackdrop.panelSurface）用的是同一条公式。
 *
 * [base] 可以自带透明度（播放选项面板用 92% 透出后面的视频），提亮层叠在它上面，不影响那份透。
 * 只画，不参与布局：clip + 两层 background，没有任何尺寸 / 位置语义。
 */
fun Modifier.wbSoftPanelFill(shape: Shape, base: Color = WbColor.Surface): Modifier =
    clip(shape).background(base).background(WbSoftSurface)

/**
 * 白底主按钮的底色（**纯函数**，C 方案第 1 条：主按钮的"白底黑字"一个字都不改）。
 *
 *  - 可用：纯白 [WbSoftSelectedFill]（就是 [Color.White]）；
 *  - 焦点：白 92% [WbSoftSelectedFillFocused]，配合外扩 3dp 环（[wbSoftFocusRingOutside]）；
 *  - 不可用：8% 白 [WbSoftTint]。
 *
 * 抽成纯函数是为了让"主按钮仍是白底"这条契约能被单测直接钉住（断言 fill 还是 White）。
 */
fun wbPrimaryButtonFill(enabled: Boolean, focused: Boolean): Color = when {
    !enabled -> WbSoftTint
    focused -> WbSoftSelectedFillFocused
    else -> WbSoftSelectedFill
}

/** 白底主按钮的字色（纯函数）：可用 = 近黑 [WbSoftOnSelected]，不可用 = 三级文字色。 */
fun wbPrimaryButtonForeground(enabled: Boolean): Color =
    if (enabled) WbSoftOnSelected else WbColor.TextTertiary

/** 焦点态背景：8% → 14% 白叠加，颜色走 standard 曲线（与描边、缩放同一组参数）。 */
@Composable
fun wbSoftSurface(
    focused: Boolean,
    idle: Color = WbSoftFill,
    focusedColor: Color = WbSoftFillFocused,
): Color {
    val color by animateColorAsState(
        targetValue = if (focused) focusedColor else idle,
        animationSpec = wbColorSpec(),
        label = "wbSoftSurface",
    )
    return color
}
