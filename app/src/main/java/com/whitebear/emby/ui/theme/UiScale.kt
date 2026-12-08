package com.whitebear.emby.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 大屏等比缩放：把"1080p 上调好"的设计值换算成当前屏幕上的 dp。
 *
 * 全部设计值都是在 1080p 电视上校准出来的：1920x1080 @ 320dpi → 逻辑尺寸 960x540dp。
 * 4K 屏（3840x2160）的 density 通常还是 320dpi，于是逻辑宽度变成 1920dp——**同一个 dp
 * 只占一半画面**，"中"档看起来像"很小"，用户被迫手动调到"很大"才回到原来的观感。
 *
 * 倍率取 `屏宽 / 960dp`：1080p 上恰好 1.0（与改动前逐像素一致），4K 上 2.0
 * （占屏百分比不变，所以"中"在两档上视觉占比相同）。
 *
 * 两条边界：
 *  - 窄屏（手机 ~411dp）倍率**不低于** 1.0——绝对尺寸退回校准值，不因为"比例正确"
 *    把卡片缩成邮票；
 *  - 超宽屏封顶 [MaxScale]，只做防呆。
 */
object UiScale {
    /** 校准基准：1080p 电视的逻辑宽度（960x540dp）。 */
    const val ReferenceWidthDp = 960f

    /** 倍率下限：窄屏不再缩小。 */
    const val MinScale = 1f

    /** 倍率上限：8K（3840dp 逻辑宽）恰好 4.0，更大的配置只可能来自异常上报。 */
    const val MaxScale = 4f

    /**
     * 屏幕逻辑宽度 → 尺寸倍率。纯函数，1080p = 1.0 / 4K = 2.0。
     *
     * 非法输入（0 / 负数 / NaN）一律按 [MinScale] 处理——宁可保持原尺寸也不要算出
     * 0dp 的卡片把布局炸掉。
     */
    fun ratioFor(screenWidthDp: Float): Float = when {
        screenWidthDp.isNaN() || screenWidthDp <= 0f -> MinScale
        else -> (screenWidthDp / ReferenceWidthDp).coerceIn(MinScale, MaxScale)
    }

    /**
     * 取宽高里的大值当作"稳定宽度"：旋转只改这两者的先后顺序，取大值后倍率不抖。
     *
     * 电视横屏时就是宽度；手机竖屏时取高度（倍率被封顶到 1.0，方向完全不影响结果）；
     * PiP 缩窗时配置里的大多仍是全屏尺寸，取大值天然免疫。
     */
    fun stableWidthDp(widthDp: Int, heightDp: Int): Int = max(max(widthDp, 0), max(heightDp, 0))

    /**
     * 设计值 × 倍率，四舍五入到 0.1dp。
     *
     * 舍入只为让中间档位（1360dp → 1.4166x）不吐出 169.99999 这种长尾小数，
     * 1080p / 4K 两档本来就能整除。
     */
    fun scaledDp(designDp: Float, screenWidthDp: Float): Float {
        val scaled = designDp * ratioFor(screenWidthDp)
        return (scaled * 10f).roundToInt() / 10f
    }

    /**
     * 设计 sp × 倍率，四舍五入到 0.1sp。
     *
     * 和 [scaledDp] 同一套倍率：字号、dp 尺寸、卡宽因此始终按同一个百分比走，
     * 1080p 上一分不差（26sp 还是 26sp），4K 上翻倍（26sp → 52sp）。
     */
    fun scaledSp(designSp: Float, screenWidthDp: Float): Float {
        val scaled = designSp * ratioFor(screenWidthDp)
        return (scaled * 10f).roundToInt() / 10f
    }

    /**
     * 密度的 fontScale 该取多少：系统字号 × 屏宽倍率 × 卡片尺寸档。
     *
     * 1080p 上 `baseFontScale × 1.0 × 档位`（系统里设的 1.15 还是 1.15，用户的无障碍字号设置不被
     * 抹掉），4K 上再乘 2 —— 全站 TextStyle 的 sp 都靠这一次换算等比放大，dp 尺寸不受影响。
     *
     * [cardScale] 来自「卡片尺寸」档（[PosterScale.fontMultiplier]：0.88 / 0.94 / 1.00 / 1.06 / 1.12），
     * 字号没有独立设置项。顺序是**先屏宽倍率、再乘卡片档**，两个倍率相乘：4K + "很大" =
     * 2 × 1.12 = 2.24，不是"档位把 4K 覆盖掉"。默认档（"中" = 1.0）时返回值与加这个倍率之前逐位相同。
     */
    fun scaledFontScale(baseFontScale: Float, screenWidthDp: Float, cardScale: Float = 1f): Float =
        baseFontScale * ratioFor(screenWidthDp) * sanitizeCardScale(cardScale)

    /**
     * 卡片尺寸档字号的合法区间：[MinCardFontScale]～[MaxCardFontScale]（0.8～1.2）。
     *
     * 两条边界只做防呆（产品档位现在是 0.88～1.12）：坏数据或以后加档时，一个笔误不能把全站文字
     * 放大到溢出，也不能把字缩成看不见。"中"档 1.0 一定落在区间内，所以默认档永远是原样。
     * 非有限值（NaN / Infinity）一律按 1.0 —— 字缩放一旦是 NaN，整棵树都排不出来。
     */
    fun sanitizeCardScale(cardScale: Float): Float = when {
        !cardScale.isFinite() || cardScale <= 0f -> 1f
        else -> cardScale.coerceIn(MinCardFontScale, MaxCardFontScale)
    }

    /** 卡片尺寸档字号的下界（防呆，不是产品档位）。 */
    const val MinCardFontScale = 0.8f

    /** 卡片尺寸档字号的上界（防呆，不是产品档位）。 */
    const val MaxCardFontScale = 1.2f
}

/**
 * 当前屏幕的尺寸倍率，由 [WhiteBearTheme] 在根部算一次 provide 下来。
 *
 * 默认 1.0：没套主题的组合（预览、单测）行为与改动前一致。
 */
val LocalUiScale = compositionLocalOf { 1f }

/** 当前倍率（1080p = 1.0，4K = 2.0）。 */
@Composable
@ReadOnlyComposable
fun uiScale(): Float = LocalUiScale.current

/** 1080p 校准 dp → 当前屏幕上的 dp；1080p 上原样返回。 */
@Composable
@ReadOnlyComposable
fun uiDp(designDp: Dp): Dp = (designDp.value * LocalUiScale.current).dp
