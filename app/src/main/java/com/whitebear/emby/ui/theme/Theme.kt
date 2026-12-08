package com.whitebear.emby.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ServiceLocator
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 全站配色。分成两组，边界是**冻结与否**：
 *
 *  - 背景层四级（[Bg] / [Surface] / [Surface2] / [Surface3]）来自当前主题预设
 *    （[ThemePreset]，见 [UiAppearance]）：在组合期读它们会订阅主题，切换预设当场生效；
 *  - 强调色、文字三级、分隔线、焦点环、危险色是**冻结**的全站契约，任何主题预设都不许改 ——
 *    "白底黑字选中态"用的也是 [com.whitebear.emby.ui.components.WbSoftSelectedFill] 那一组纯白常量，
 *    与这里无关。
 *
 * 背景层用 snapshot state 而不是四个常量：调用点遍布全站（含不改动的冻结页面），
 * 让它们在读的那一刻取到当前色阶，切换主题就只需要改这一处状态，任何页面都不用动一行。
 */
object WbColor {
    private val paletteState = mutableStateOf(ThemePreset.DARK.palette)

    val Bg: Color get() = paletteState.value.bg
    val Surface: Color get() = paletteState.value.surface
    val Surface2: Color get() = paletteState.value.surface2
    val Surface3: Color get() = paletteState.value.surface3
    val Accent = Color(0xFF6E8BFF)
    val AccentDim = Color(0xFF3A4A80)
    val Progress = Color(0xFFF5C36B)
    val TextPrimary = Color(0xFFF2F5F9)
    val TextSecondary = Color(0xFFA7B0BE)
    val TextTertiary = Color(0xFF6F7885)
    val Divider = Color(0xFF232A33)
    val FocusRing = Color(0xFFFFFFFF)
    val Danger = Color(0xFFFF6B6B)

    /** 当前生效的背景层色阶（只读，给诊断与单测用）。 */
    val palette: WbPalette get() = paletteState.value

    /**
     * 换一套背景层色阶。**唯一的写入口**在 [WhiteBearTheme]，值相同就不写（不制造多余的失效）。
     *
     * 这是"在组合期写状态"的极少数正当用法：写的一方（[WhiteBearTheme]）自己不读它，
     * 读的一方（子树里的每个 WbColor.Bg）都在写之后才组合，所以本帧拿到的就是新色阶，不会闪一帧旧色。
     */
    internal fun applyPalette(next: WbPalette) {
        if (paletteState.value != next) paletteState.value = next
    }
}

/**
 * 卡片尺寸五档。
 *
 * [baseWidth] 是**1080p（960dp 逻辑宽）上**的校准值，屏幕上的实际宽度由
 * [com.whitebear.emby.ui.components.posterWidth] 乘上当前屏幕倍率（见 [UiScale]）得到：
 * 1080p 上原样 88/104/120/136/152dp，4K 上翻倍，占屏百分比与 1080p 相同。
 * 枚举名同时是落盘值，不要改。
 *
 * [fontMultiplier] 是**字号**倍率：卡片做大，配在卡片上下的字也跟着做大，否则"很大"档的卡
 * 上会压着一行显得越来越小的字。它只影响 sp（[WhiteBearTheme] 把它乘进密度的 fontScale），
 * 卡宽仍然只由 [baseWidth] 决定 —— 文字跟卡片走，卡片不跟文字走。
 *
 * 档位阶梯以"中"为 1.00、每档 ±0.06 线性展开（0.88 / 0.94 / 1.00 / 1.06 / 1.12），
 * 因为**默认档就是"中"**：默认安装的字号必须与加这个倍率之前逐位相同。
 */
enum class PosterScale(val baseWidth: Dp, val label: String, val fontMultiplier: Float) {
    // Rebased on user feedback: what used to be "中" (168dp) is now "很小", i.e. every label renders
    // two steps (~32dp) smaller than the previous ladder.
    XS(88.dp, "很小", 0.88f),
    SMALL(104.dp, "小", 0.94f),
    MEDIUM(120.dp, "中", 1f),
    LARGE(136.dp, "大", 1.06f),
    XL(152.dp, "很大", 1.12f),
    ;

    companion object {
        fun from(value: String?): PosterScale = entries.firstOrNull { it.name == value } ?: MEDIUM
    }
}

val LocalPosterScale = androidx.compose.runtime.compositionLocalOf { PosterScale.MEDIUM }
val LocalUiAnimations = androidx.compose.runtime.compositionLocalOf { true }

/**
 * 尺寸 token。圆角只有两档：卡片 20dp / 面板 24dp（唯一来源是 WbSoftStyle 的
 * [com.whitebear.emby.ui.components.WbSoftCardCorner] / WbSoftPanelCorner，这里只保存同一组数值），
 * 焦点描边全库统一 2dp（WbSoftStyle.WbSoftRingWidth）。
 *
 * 卡片形状直接引用下面的 [PosterCorner] / [BackdropCorner]：卡面、图片、骨架屏因此永远同值，
 * 圆角调大时不会出现"内容 20 / 底 16"的错位。
 */
object WbDimens {
    /** 水平内容内边距的 1080p 校准值；屏幕上的实际值见 [ScreenPadH]。 */
    val ScreenPadHDesign = 56.dp

    /**
     * 水平内容内边距：1080p 上 56dp，4K 上 112dp。
     *
     * 卡片宽度已经按屏宽比例放大（见 [UiScale]），内边距如果写成死数，4K 上内容会贴边得
     * 比 1080p 更狠 —— 所以它跟卡片走同一套倍率，左右留白占屏百分比在两档上相同。
     *
     * 横向滚动贴边规范（ui/components 的 rememberRowBringIntoViewSpec）的默认 pad 就是这一条：
     * 行留白与滚回规范永远同值，不会出现"留白 56、规范 48"的分叉。
     */
    val ScreenPadH: Dp
        @Composable
        @ReadOnlyComposable
        get() = uiDp(ScreenPadHDesign)

    /** 上下内容边距的 1080p 校准值（纵向留白不跟屏宽缩放，它是页面呼吸，不是卡片尺寸）。 */
    val ScreenPadV = 40.dp
    val PosterWidth = 168.dp
    /** 2:3 海报卡圆角 = 卡片圆角档（20dp，与 WbSoftCardCorner 同值）。 */
    val PosterCorner = 20.dp
    /** 16:9 横版卡圆角：同属"卡片"档（20dp），与海报卡同一个圆。 */
    val BackdropCorner = 20.dp
    val RowGap = 16.dp
    val CardGap = 18.dp
    /** Focus outline used by player controls and other non-soft-styled widgets. */
    val FocusRingWidth = 2.dp
}

/**
 * 全站字号。这里的 sp 都是 **1080p 校准值**：屏幕上实际字号由 [WhiteBearTheme] 在根部把
 * 密度的 fontScale 乘上屏宽倍率、再乘「卡片尺寸」档推导出的字号倍率决定（1080p ×1.0 原样，
 * 4K ×2.0 翻倍，"很大"再 ×1.12；见 [UiScale.scaledFontScale] 与 [PosterScale.fontMultiplier]）。
 *
 * 选密度而不是逐个乘以 [UiScale.scaledSp]：WbType 的调用点遍布全站（含不改动的冻结页面），
 * 而字重/行高/字距都挂在同一份 TextStyle 上随 fontSize 一起换算 —— 密度层面等比缩放既
 * 保住了行高比例，也不需要碰任何调用点。
 */
object WbType {
    /** 大标题：36sp / 42sp 行高，SemiBold，字距 -0.8sp（越大越紧，苹果式"沉"）。 */
    val Display = TextStyle(fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp)

    /** 页面 / 面板标题：28sp / 34sp 行高，SemiBold，字距 -0.2sp。 */
    val Title = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val Section = TextStyle(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Body = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
    val BodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp)

    /** 说明文字：13sp / 18sp 行高（比 [BodySmall] 少 1sp 行高，字重与颜色由调用点给）。 */
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val Button = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
}

/**
 * Material 的 colorScheme 必须在**每次组合**时重建：它在构造时就把 [WbColor.Bg] 这类值抄成常量，
 * 做成顶层 `val` 的话换了主题预设它还是旧色（Material 组件就会和自绘控件色阶不一致）。
 */
@Composable
private fun wbColorScheme(): ColorScheme = darkColorScheme(
    primary = WbColor.Accent,
    onPrimary = Color(0xFF0B1020),
    secondary = WbColor.Progress,
    background = WbColor.Bg,
    onBackground = WbColor.TextPrimary,
    surface = WbColor.Surface,
    onSurface = WbColor.TextPrimary,
    surfaceVariant = WbColor.Surface2,
    onSurfaceVariant = WbColor.TextSecondary,
    error = WbColor.Danger,
)

private val WbTypography = Typography(
    displaySmall = WbType.Display,
    headlineMedium = WbType.Title,
    titleMedium = WbType.Section,
    bodyMedium = WbType.Body,
    bodySmall = WbType.BodySmall,
    labelSmall = WbType.Caption,
    labelLarge = WbType.Button,
)

/**
 * 全站主题，并在根部算一次"尺寸倍率"（[LocalUiScale]）provide 下去。
 *
 * 只用**见过的最宽的一档**（1080p = 1.0 / 4K = 2.0）：旋转、PiP 缩窗都只会让配置变小，
 * 记峰值就能保证倍率在整个会话里不往回掉，布局不会跟着抖。
 * 峰值存在普通数组里而不是 snapshot state：它只在 Configuration 变化（必然重组）时推进，
 * 不需要也不能反过来触发重组。
 */
@Composable
fun WhiteBearTheme(content: @Composable () -> Unit) {
    val configuration = LocalConfiguration.current
    // 主题预设：在这里把色阶推给 [WbColor]，子树里每个 WbColor.Bg / Surface 都是新值（当场生效）。
    val appearance = rememberUiAppearance()
    WbColor.applyPalette(appearance.themePreset.palette)
    val peakWidthDp = remember { intArrayOf(0) }
    val stableWidthDp = UiScale.stableWidthDp(configuration.screenWidthDp, configuration.screenHeightDp)
    if (stableWidthDp > peakWidthDp[0]) peakWidthDp[0] = stableWidthDp
    val scale = UiScale.ratioFor(peakWidthDp[0].toFloat())
    // 字号跟着「卡片尺寸」：档位本身没有单独的设置项，卡片做大字就做大。改档位 → prefs 变 →
    // 这里重组 → 全站字号当场跟着变。
    val cardScale = rememberPosterScale()
    // 字号：sp → px 的换算发生在密度里（density 不动，只有 fontScale 乘上倍率），所以全站
    // TextStyle 的 sp 一起等比放大；dp 尺寸由各自调用点的 uiDp(...) 负责，两者不会互相叠加。
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density,
        // 字号 = 系统字号 × 屏宽倍率（4K 上 ×2）× 卡片尺寸档（0.88 / 0.94 / 1.00 / 1.06 / 1.12）。
        // 先把 4K 倍率算进去再乘档位：4K 选"很大"是 2.24，不是被档位覆盖成 1.12。
        fontScale = UiScale.scaledFontScale(
            baseDensity.fontScale,
            peakWidthDp[0].toFloat(),
            cardScale.fontMultiplier,
        ),
    )
    CompositionLocalProvider(
        LocalUiScale provides scale,
        LocalDensity provides scaledDensity,
    ) {
        MaterialTheme(colorScheme = wbColorScheme(), typography = WbTypography, content = content)
    }
}

/** ServiceLocator 还没注入时的替身（单测 / Preview）：默认 prefs = 默认"中"档 = 字号不变。 */
private val fallbackPrefs = MutableStateFlow(PlaybackPrefs())

/**
 * 当前「卡片尺寸」档 —— 字号的唯一来源（[PosterScale.fontMultiplier]）。
 *
 * 读的是 [ServiceLocator.prefsStore] 的同一条 StateFlow（设置页写的就是它），所以改档位当场生效。
 * 直接读 prefs 而不是 [LocalPosterScale]：那个 compositionLocal 由 AppNav 在主题**里面** provide，
 * 而主题本身在它上面，组合期读不到。也不经过 ui/components 的 rememberWbPrefs —— ui/theme 是被
 * ui/components 依赖的一方，反过来引用会绕出一个包级环。
 * 拿不到 store（JVM 单测里没初始化）时退回 [PlaybackPrefs] 的默认值，即"中"档、字号与改动前一致。
 */
@Composable
private fun rememberPosterScale(): PosterScale {
    val flow = remember {
        runCatching { ServiceLocator.prefsStore.prefs }.getOrNull() ?: fallbackPrefs
    }
    return PosterScale.from(flow.collectAsState().value.posterScale)
}
