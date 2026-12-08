package com.whitebear.emby.ui.theme

import androidx.compose.ui.graphics.Color
import com.whitebear.emby.ui.components.formatClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.TimeZone
import org.junit.Test

/**
 * 主题预设 / 播放器状态显示的纯逻辑契约。
 *
 * 三条底线：
 *  - "默认深色"必须与改动前**逐位相同**（老安装看到的每一个像素都不变）；
 *  - 预设只换背景层四级，强调色 / 文字 / 焦点环一个都不在许多：见 [WbColor] 里没被动过的那几个常量，
 *    以及"白底黑字选中面"用的 WbSoftSelectedFill（不在这个文件里，也不在 [WbPalette] 里）；
 *  - 外观偏好里**不再有字号**（字号跟着「卡片尺寸」走，档位表在 UiScaleTest 里钉住），
 *    所以这里只剩主题与播放器状态两件事。
 */
class UiAppearanceTest {

    @Test
    fun darkPresetIsThePreChangePaletteBitForBit() {
        // 改动前的四级背景/卡片底：老安装不切主题时读到的就是这一组，不能有一分偏差。
        assertEquals(
            WbPalette(
                bg = Color(0xFF07090C),
                surface = Color(0xFF12161C),
                surface2 = Color(0xFF1B2129),
                surface3 = Color(0xFF222A35),
            ),
            ThemePreset.DARK.palette,
        )
        assertEquals(ThemePreset.DARK, ThemePreset.from(null))
        assertEquals(ThemePreset.DARK, UiAppearance().themePreset)
    }

    @Test
    fun presetsOnlyShiftTheBackgroundLadder() {
        // 三个预设互不相同，但明暗次序一致（bg 最深、surface3 最浅），
        // 所以"白字压在深底上"的对比与改动前同一档，不需要为新预设重调文字颜色。
        val bgs = ThemePreset.entries.map { it.palette.bg }
        assertEquals(bgs.size, bgs.toSet().size)
        for (preset in ThemePreset.entries) {
            val p = preset.palette
            assertTrue(preset.name, luminance(p.bg) < luminance(p.surface))
            assertTrue(preset.name, luminance(p.surface) < luminance(p.surface2))
            assertTrue(preset.name, luminance(p.surface2) < luminance(p.surface3))
        }
    }

    @Test
    fun unknownPresetNameFallsBackToTheDefault() {
        assertEquals(ThemePreset.DARK, ThemePreset.from("NOPE"))
        assertEquals(ThemePreset.COOL, ThemePreset.from("COOL"))
        assertEquals(ThemePreset.WARM, ThemePreset.from("WARM"))
    }

    @Test
    fun applyingAPaletteMovesTheBackgroundTokensAndRestoresThem() {
        val before = WbColor.Bg
        WbColor.applyPalette(ThemePreset.WARM.palette)
        assertEquals(ThemePreset.WARM.palette.bg, WbColor.Bg)
        assertEquals(ThemePreset.WARM.palette.surface3, WbColor.Surface3)
        // 强调色 / 文字 / 焦点环是冻结契约：换预设一个都不许动。
        assertEquals(Color(0xFF6E8BFF), WbColor.Accent)
        assertEquals(Color(0xFFF2F5F9), WbColor.TextPrimary)
        assertEquals(Color(0xFFFFFFFF), WbColor.FocusRing)
        WbColor.applyPalette(ThemePreset.DARK.palette)
        assertEquals(before, WbColor.Bg)
    }

    @Test
    fun appearanceHasNoFontTierOfItsOwn() {
        // 字号没有独立设置项：外观偏好只剩主题 + 播放器上的两个开关，默认值与改动前一致。
        val appearance = UiAppearance()
        assertEquals(ThemePreset.DARK, appearance.themePreset)
        assertTrue(appearance.showClock)
        assertTrue(appearance.showSpeed)
        // 字号唯一的来源是「卡片尺寸」档，默认"中" = 1.0（逐位不变的证据在 UiScaleTest）。
        assertEquals(1f, PosterScale.from(null).fontMultiplier, 0f)
    }

    @Test
    fun clockIsPaddedTwentyFourHourLocalTime() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2024-01-01T00:00:00Z
        assertEquals("00:00", formatClock(1_704_067_200_000L, utc))
        // 2024-01-01T09:05:00Z
        assertEquals("09:05", formatClock(1_704_099_900_000L, utc))
        // 同一个时刻在东八区是 17:05 —— 时间显示走本地时区，不是 UTC 硬编码。
        assertEquals("17:05", formatClock(1_704_099_900_000L, TimeZone.getTimeZone("GMT+08:00")))
    }

    /** 一个够用的"明暗"标尺：只比较背景色阶的相对深浅，不引入任何配色库。 */
    private fun luminance(color: Color): Float =
        0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
}
