package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASS 渲染设置的回归：字体家族列表怎么解析、样式选项的取值有没有被改坏。
 *
 * 这两组值都是纯数据（不碰 Android / JNI），所以可以在 JVM 上直接钉死，不用真机。
 */
class AssRenderOptionsTest {

    /** 只有 CJK 全量字体时，家族列表 = 它 + 通用兜底，且兜底永远在最后一位。 */
    @Test
    fun cjk_font_is_followed_by_the_generic_fallback() {
        val families = AssRenderOptions.fontFamilies(setOf("NotoSansCJK-Regular.ttc", "Roboto-Regular.ttf"))

        assertEquals("Noto Sans CJK SC,sans-serif", families)
    }

    /** 同一个家族名命中两个文件时只出现一次；靠前的文件优先。 */
    @Test
    fun one_family_is_listed_once() {
        val families = AssRenderOptions.fontFamilies(
            setOf("NotoSansCJK-Regular.ttc", "NotoSansCJKsc-Regular.otf", "DroidSansFallback.ttf"),
        )

        assertEquals("Noto Sans CJK SC,Droid Sans Fallback,sans-serif", families)
    }

    /** 一个中文字体都没有（读目录失败/目录为空）时只剩兜底家族名，绝不返回空串。 */
    @Test
    fun missing_fonts_leave_the_generic_fallback() {
        assertEquals("sans-serif", AssRenderOptions.fontFamilies(emptySet()))
        assertEquals("sans-serif", AssRenderOptions.fontFamilies(setOf("Roboto-Regular.ttf")))
    }

    @Test
    fun matched_files_are_reported_in_priority_order() {
        val matched = AssRenderOptions.matchedFontFiles(
            setOf("DroidSansFallback.ttf", "NotoSansSC-Regular.otf", "SomethingElse.otf"),
        )

        assertEquals(listOf("NotoSansSC-Regular.otf", "DroidSansFallback.ttf"), matched)
    }

    /**
     * "样式全错"的直接原因就是 sub-ass-override 不是 no：mpv 会用用户样式覆盖 ASS 自带的样式。
     * 这几条取值一起构成"ASS 排版说了算"，改任何一条都要先改掉这个测试。
     */
    @Test
    fun style_options_pin_ass_geomertry_and_fonts() {
        val options = AssRenderOptions.styleOptions("/system/fonts", "Noto Sans CJK SC,sans-serif").toMap()

        assertEquals("no", options["sub-ass-override"])
        assertEquals("no", options["sub-ass-vsfilter-aspect-compat"])
        assertEquals("1.0", options["sub-scale"])
        assertEquals("no", options["sub-scale-with-window"])
        assertEquals("yes", options["sub-use-margins"])
        assertEquals("100", options["sub-pos"])
        assertEquals("yes", options["sub-visibility"])
        assertEquals("/system/fonts", options["sub-fonts-dir"])
        assertEquals("Noto Sans CJK SC,sans-serif", options["sub-font"])
    }

    /** 1080p 的默认倍数必须还是 1.0（逐字符一致）。 */
    @Test
    fun sub_scale_defaults_to_one_on_1080p() {
        assertEquals("1.0", AssRenderOptions.formatSubScale(1f))
        assertEquals(
            "1.0",
            AssRenderOptions.styleOptions("/system/fonts", "sans-serif").toMap()["sub-scale"],
        )
    }

    /** 4K（屏宽倍率 2.0）字幕同比例放大，其余 libass 参数一律不动。 */
    @Test
    fun sub_scale_follows_screen_width_ratio_only() {
        assertEquals("2.0", AssRenderOptions.formatSubScale(2f))
        val options = AssRenderOptions
            .styleOptions("/system/fonts", "sans-serif", subScale = 2f)
            .toMap()

        assertEquals("2.0", options["sub-scale"])
        assertEquals("no", options["sub-ass-override"])
        assertEquals("no", options["sub-ass-vsfilter-aspect-compat"])
        assertEquals("no", options["sub-scale-with-window"])
        assertEquals("yes", options["sub-use-margins"])
        assertEquals("100", options["sub-pos"])
        assertEquals("yes", options["sub-visibility"])
        assertEquals("/system/fonts", options["sub-fonts-dir"])
        assertEquals("sans-serif", options["sub-font"])
    }

    /** 中间档（1360dp → 1.4166x）写成两位小数，末尾的 0 掐掉但不丢 .0。 */
    @Test
    fun sub_scale_text_is_compact_but_keeps_one_decimal() {
        assertEquals("1.42", AssRenderOptions.formatSubScale(1.4166f))
        assertEquals("1.2", AssRenderOptions.formatSubScale(1.2f))
        assertEquals("3.0", AssRenderOptions.formatSubScale(3f))
    }

    /** 选项顺序固定（起播日志按这个顺序读），且不再出现旧的 sub-visibility 单点写法。 */
    @Test
    fun style_options_keep_their_order() {
        val keys = AssRenderOptions.styleOptions(AssRenderOptions.FONTS_DIR, "sans-serif").map { it.first }

        assertEquals(
            listOf(
                "sub-ass-override",
                "sub-ass-vsfilter-aspect-compat",
                "sub-scale",
                "sub-scale-with-window",
                "sub-use-margins",
                "sub-pos",
                "sub-visibility",
                "sub-fonts-dir",
                "sub-font",
            ),
            keys,
        )
        assertTrue(keys.contains("sub-visibility"))
    }
}
