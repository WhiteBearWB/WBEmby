package com.whitebear.emby.ui.components

import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 环境光（Aura）的数值与结构契约。
 *
 * 这里钉住三件在真机上没法「看一眼就确定」的事：
 *  1. 相位 / 位移 / 呼吸的**范围与退化**（周期 ≤ 0、NaN、Infinity 一律静态）；
 *  2. enabled = false 时返回的 Modifier 元素**结构上不挂动画**（phase == null）；
 *  3. 一帧的几何：2~3 个光斑、半径 = 屏宽 × 1.05、位移 ≤ 屏宽 8%。
 *
 * 都是纯函数，不需要设备 / Robolectric。
 */
class AuraTest {

    // ---- 相位 ----

    @Test
    fun phaseIsLinearInsideThePeriod() {
        assertEquals(0f, auraPhase(0L, 18000), 1e-6f)
        assertEquals(0.25f, auraPhase(4500L, 18000), 1e-6f)
        assertEquals(0.5f, auraPhase(9000L, 18000), 1e-6f)
        // 整周期绕回 0，而不是停在 1。
        assertEquals(0f, auraPhase(18000L, 18000), 1e-6f)
        assertEquals(0.5f, auraPhase(27000L, 18000), 1e-6f)
    }

    @Test
    fun phaseDegeneratesToStaticForBadPeriods() {
        assertEquals(0f, auraPhase(4500L, 0), 1e-6f)
        assertEquals(0f, auraPhase(4500L, -18000), 1e-6f)
        // 负数时间当作「还没开始」，也是 0。
        assertEquals(0f, auraPhase(-4500L, 18000), 1e-6f)
    }

    @Test
    fun phaseDegeneratesForNonFinitePeriods() {
        assertEquals(0f, auraPhaseOf(4500L, Double.NaN), 1e-6f)
        assertEquals(0f, auraPhaseOf(4500L, Double.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0f, auraPhaseOf(4500L, Double.NEGATIVE_INFINITY), 1e-6f)
        assertEquals(0f, auraPhaseOf(4500L, 0.0), 1e-6f)
        assertEquals(0.25f, auraPhaseOf(4500L, 18000.0), 1e-6f)
    }

    @Test
    fun phaseSanitizerWrapsAndKillsNonFinite() {
        assertEquals(0f, auraPhaseSanitized(Float.NaN), 1e-6f)
        assertEquals(0f, auraPhaseSanitized(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0.25f, auraPhaseSanitized(1.25f), 1e-6f)
        assertEquals(0.75f, auraPhaseSanitized(-0.25f), 1e-6f)
    }

    // ---- 位移 ----

    @Test
    fun offsetStaysInsideTheAmplitude() {
        var step = 0
        while (step <= 400) {
            val phase = step / 400f
            val offset = auraOffset(phase, 120f)
            assertTrue("phase=" + phase + " offset=" + offset, abs(offset) <= 120f + 1e-3f)
            step++
        }
        // 四分之一周期到峰值，四分之三周期到谷值。
        assertEquals(120f, auraOffset(0.25f, 120f), 1e-3f)
        assertEquals(-120f, auraOffset(0.75f, 120f), 1e-3f)
    }

    @Test
    fun offsetDegeneratesOnBadInput() {
        assertEquals(0f, auraOffset(Float.NaN, 100f), 1e-6f)
        assertEquals(0f, auraOffset(0.25f, Float.NaN), 1e-6f)
        assertEquals(0f, auraOffset(0.25f, 0f), 1e-6f)
        // 负幅度取绝对值：方向只由调用方的比值决定。
        assertEquals(100f, auraOffset(0.25f, -100f), 1e-3f)
    }

    // ---- 呼吸 ----

    @Test
    fun alphaBreathesBetween085AndOne() {
        var step = 0
        while (step <= 400) {
            val alpha = auraAlpha(step / 400f)
            assertTrue("alpha=" + alpha, alpha >= AuraAlphaMin - 1e-6f && alpha <= AuraAlphaMax + 1e-6f)
            step++
        }
        assertEquals(AuraAlphaMax, auraAlpha(0.25f), 1e-3f)
        assertEquals(AuraAlphaMin, auraAlpha(0.75f), 1e-3f)
    }

    @Test
    fun alphaFallsBackToTheStaticFrameValue() {
        val staticFrame = auraAlpha(0f)
        assertEquals(staticFrame, auraAlpha(Float.NaN), 1e-6f)
        assertEquals(0.925f, staticFrame, 1e-3f)
    }

    // ---- 强度夹取 ----

    @Test
    fun intensityIsClamped() {
        assertEquals(0f, auraIntensity(-3f), 1e-6f)
        assertEquals(0f, auraIntensity(Float.NaN), 1e-6f)
        assertEquals(1f, auraIntensity(9f), 1e-6f)
        assertEquals(0.35f, auraIntensity(0.35f), 1e-6f)
        assertEquals(0.22f, auraIntensity(Aura.PauseIntensity), 1e-6f)
    }

    // ---- 组合层门控 ----

    @Test
    fun animationIsOnlyCreatedWhenEverythingIsSane() {
        assertTrue(auraAnimated(enabled = true, uiAnimations = true, periodMs = 18000))
        assertFalse("宿主关闭", auraAnimated(enabled = false, uiAnimations = true, periodMs = 18000))
        assertFalse("系统要求移除动画", auraAnimated(enabled = true, uiAnimations = false, periodMs = 18000))
        assertFalse("周期为 0", auraAnimated(enabled = true, uiAnimations = true, periodMs = 0))
        assertFalse("周期为负", auraAnimated(enabled = true, uiAnimations = true, periodMs = -1))
    }

    // ---- 结构性断言：enabled = false 的 Modifier 不挂动画 ----

    @Test
    fun staticAuraElementCarriesNoAnimation() {
        val element = auraElement(AuraFallbackColors, Aura.Intensity, phase = null)
        assertFalse(element.animated)
    }

    @Test
    fun animatedAuraElementCarriesThePhaseState() {
        val element = auraElement(AuraFallbackColors, Aura.Intensity, FixedPhase(0.5f))
        assertTrue(element.animated)
    }

    // ---- 一帧的几何 ----

    @Test
    fun frameDriftNeverExceedsEightPercentOfWidth() {
        val width = 1920f
        val height = 1080f
        val limit = width * 0.08f
        var step = 0
        while (step <= 200) {
            val phase = step / 200f
            val frame = auraFrame(AuraFallbackColors, Aura.Intensity, phase, width, height)
            assertEquals("spots at phase=" + phase, 2, frame.size)
            frame.forEachIndexed { index, spot ->
                val spec = AuraSpotSpecs[index]
                val dx = abs(spot.centerX - width * spec.centerX)
                val dy = abs(spot.centerY - height * spec.centerY)
                assertTrue("phase=" + phase + " spot=" + index + " dx=" + dx, dx <= limit + 1e-2f)
                assertTrue("phase=" + phase + " spot=" + index + " dy=" + dy, dy <= limit + 1e-2f)
                assertTrue("alpha=" + spot.alpha, spot.alpha >= 0f && spot.alpha <= 1f)
            }
            step++
        }
    }

    @Test
    fun frameUsesTwoOrThreeHugeSpots() {
        val width = 1280f
        val height = 720f
        assertEquals(2, auraFrame(AuraFallbackColors, 0.35f, 0f, width, height).size)
        assertEquals(2, auraFrame(listOf(Color(0xFF2040A0)), 0.35f, 0f, width, height).size)
        assertEquals(3, auraFrame(listOf(Color.Red, Color.Green, Color.Blue), 0.35f, 0f, width, height).size)
        // 超过三个也只要三个：每帧的填充次数是常数。
        assertEquals(3, auraFrame(listOf(Color.Red, Color.Green, Color.Blue, Color.White), 1f, 0f, width, height).size)
        auraFrame(AuraFallbackColors, 0.35f, 0f, width, height).forEach {
            assertEquals(width * AuraRadiusFraction, it.radius, 1e-2f)
        }
    }

    @Test
    fun frameDegeneratesToNothing() {
        assertTrue(auraFrame(AuraFallbackColors, 0.35f, 0f, 0f, 720f).isEmpty())
        assertTrue(auraFrame(AuraFallbackColors, 0.35f, 0f, 1280f, -1f).isEmpty())
        assertTrue(auraFrame(AuraFallbackColors, 0.35f, 0f, Float.NaN, 720f).isEmpty())
        assertTrue(auraFrame(AuraFallbackColors, 0f, 0f, 1280f, 720f).isEmpty())
        assertTrue(auraFrame(AuraFallbackColors, Float.NaN, 0f, 1280f, 720f).isEmpty())
    }

    @Test
    fun frameAlphaScalesWithIntensity() {
        val strong = auraFrame(AuraFallbackColors, 0.35f, 0.25f, 1280f, 720f).first().alpha
        val weak = auraFrame(AuraFallbackColors, Aura.PauseIntensity, 0.25f, 1280f, 720f).first().alpha
        assertTrue("strong=" + strong + " weak=" + weak, strong > weak)
        assertEquals(0.35f * AuraSpotGain, strong, 1e-4f)
    }

    // ---- 取色 ----

    @Test
    fun paletteFallsBackWhenThereIsNothingToSample() {
        assertEquals(AuraFallbackColors, auraColorsFromPixels(IntArray(0)))
        // 全透明（alpha = 0）等于没有样本。
        assertEquals(AuraFallbackColors, auraColorsFromPixels(IntArray(32) { 0x00123456 }))
        assertEquals(AuraFallbackColors, auraColors(null))
    }

    @Test
    fun paletteFallsBackWhenThePosterIsTooDark() {
        assertEquals(AuraFallbackColors, auraColorsFromPixels(IntArray(64) { 0xFF000000.toInt() }))
        assertEquals(AuraFallbackColors, auraColorsFromPixels(IntArray(64) { 0xFF050607.toInt() }))
    }

    @Test
    fun paletteSplitsIntoOneCoolAndOneWarmColor() {
        val pixels = IntArray(128) { index ->
            if (index % 2 == 0) 0xFF2040A0.toInt() else 0xFFC08030.toInt()
        }
        val colors = auraColorsFromPixels(pixels)
        assertEquals(2, colors.size)
        val cool = colors[0]
        val warm = colors[1]
        assertTrue("cool 应该偏蓝：" + cool, cool.blue > cool.red)
        assertTrue("warm 应该偏暖：" + warm, warm.red > warm.blue)
        // 提亮后仍落在合法通道区间（Color 的 red/green/blue 是 0..1 的 Float）。
        listOf(cool, warm).forEach {
            assertTrue(it.red in 0f..1f && it.green in 0f..1f && it.blue in 0f..1f)
            // 至少要亮到能当光斑用（PaletteMinLuminance = 20 / 255）。
            val luminance = 0.299f * it.red + 0.587f * it.green + 0.114f * it.blue
            assertTrue("luminance=" + luminance, luminance > 20f / 255f)
        }
    }

    // ---- 浮层毛玻璃的宿主判定 ----

    @Test
    fun overlayFrostIsEffectiveWithABackdrop() {
        val frost = overlayFrost(512, 288)
        assertTrue(frost.effective)
        assertEquals("浮层毛玻璃：page=home 生效=是 原因=已录到 512x288 模糊图", overlayFrostLogLine("home", frost))
    }

    @Test
    fun overlayFrostDegradesWithoutABackdrop() {
        val frost = overlayFrost(0, 0)
        assertFalse(frost.effective)
        val line = overlayFrostLogLine("detail", frost)
        assertTrue(line, line.startsWith("浮层毛玻璃：page=detail 生效=否 原因="))
    }

    // ---- 帧耗时日志的中位数 ----

    @Test
    fun medianHandlesOddEvenAndEmptyWindows() {
        assertEquals(17f, medianMs(listOf(16f, 17f, 40f))!!, 1e-4f)
        assertEquals(17f, medianMs(listOf(18f, 16f))!!, 1e-4f)
        assertNull(medianMs(emptyList()))
    }

    /** 固定相位：绕开 Compose 的动画，只验证「元素带不带动画来源」这一条结构事实。 */
    private class FixedPhase(private val fixed: Float) : State<Float> {
        override val value: Float get() = fixed
    }
}
