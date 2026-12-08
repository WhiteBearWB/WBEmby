package com.whitebear.emby.ui.screens.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DV P7 → HEVC 基底层的**判定**：什么时候改、什么时候必须一动不动。
 *
 * 这张表是这次改动的全部风险面：多改一条轨（P5/P8/非 DV）就是"本来能放的片子放不了"，
 * 少改一条轨就是"DV P7 还是黑屏"。而这两种症状在真机上都只是一句"播放失败"，看不出是哪一层 ——
 * 所以每一条都钉在这里。
 */
class DvHevcFallbackTest {

    @After
    fun restoreSwitch() {
        // 开关是进程级单例：任何一个用例改过它，后面的用例都会被污染。
        DvHevcFallback.enabled = true
    }

    // ---- profile 7 命中

    @Test
    fun profile7_rewrites_to_hevc_base_layer() {
        val codecs = DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.07.06")

        assertEquals(DvHevcFallback.HEVC_BASE_LAYER_CODECS, codecs)
        // 目标 mime 是 HEVC，不是 DV。
        assertEquals("video/hevc", DvHevcFallback.HEVC_MIME)
        assertEquals("video/dolby-vision", DvHevcFallback.DV_MIME)
    }

    @Test
    fun profile7_is_read_from_the_codec_string() {
        // dvhe = DV in HEVC；07 = profile 7；06 = DV level（不搬进 HEVC 的 codecs）。
        assertEquals(7, DvHevcFallback.profileOf("dvhe.07.06"))
        assertEquals(7, DvHevcFallback.profileOf("DVHE.07.06"))
        // dvh1 是同一族（ISO base 的写法），profile 7 同样命中。
        assertEquals(7, DvHevcFallback.profileOf("dvh1.07.06"))
        assertNotNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvh1.07.06"))
    }

    @Test
    fun codec_string_without_dv_level_still_counts_as_profile7() {
        // dvhe.07（省略 level）：profile 仍然读得出来，仍然命中。
        assertEquals(7, DvHevcFallback.profileOf("dvhe.07"))
        assertNotNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.07"))
    }

    // ---- P5 / P8：一个字节都不许动

    @Test
    fun profile5_is_left_alone() {
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.05.06"))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvh1.05.07"))
    }

    @Test
    fun profile8_is_left_alone() {
        // P8 的 codec 串常见 dvhe.08.06 / dvh1.08.03 —— 它虽然也是 HEVC 基，但按 P7 那条路径改
        // 会丢掉 BT.2100 的色彩标记（本机不支持 DV，也不该把 P8 变成"看起来能放"）。
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.08.06"))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvh1.08.03"))
    }

    @Test
    fun avc_based_dolby_vision_is_not_rewritten() {
        // dvav / dva1 = AVC 基的 DV（profile 9/10）：根本不是 HEVC，改了就真放不了。
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvav.09.06"))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dva1.10.06"))
        assertNull(DvHevcFallback.profileOf("dvav.09.06"))
    }

    // ---- 非 DV 轨

    @Test
    fun non_dv_mime_is_never_touched() {
        // 即使 codecs 里写着 dvhe.07.06，mime 不是 DV 就不是我们要管的轨。
        assertNull(DvHevcFallback.rewrite("video/hevc", "dvhe.07.06"))
        assertNull(DvHevcFallback.rewrite("video/avc", "avc1.640028"))
        assertNull(DvHevcFallback.rewrite("audio/eac3", "eac3"))
        assertNull(DvHevcFallback.rewrite(null, "dvhe.07.06"))
    }

    // ---- 解析失败：保守放过

    @Test
    fun unparsable_codecs_pass_through() {
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, null))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, ""))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "   "))
        // 有 DV 名字但 profile 位不是数字：宁可不改，也不猜一个 profile。
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.xx.yy"))
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe"))
        // 普通 HEVC 串（没有 DV 信息）同样不动。
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "hvc1.2.4.L153.B0"))
        assertNull(DvHevcFallback.profileOf(null))
        assertNull(DvHevcFallback.profileOf("hvc1.2.4.L153.B0"))
    }

    @Test
    fun dv_token_is_found_inside_a_comma_separated_codec_list() {
        // Format.codecs 允许逗号分隔的多条；DV 那条照样能被挑出来。
        assertEquals(7, DvHevcFallback.profileOf("hvc1.2.4.L153.B0, dvhe.07.06"))
    }

    // ---- 开关

    @Test
    fun switch_off_means_no_rewrite() {
        DvHevcFallback.enabled = false

        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.07.06"))
        // 关掉之后连"如果开着会怎样"的答案都不能给出来。
        assertNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.07.06", enabledFlag = false))
        assertNotNull(DvHevcFallback.rewrite(DvHevcFallback.DV_MIME, "dvhe.07.06", enabledFlag = true))
    }

    // ---- 日志

    @Test
    fun hit_log_names_both_sides_of_the_rewrite() {
        val line = DvHevcFallback.hitLog("dvhe.07.06")

        assertTrue(line.contains("profile=7"))
        assertTrue(line.contains("codec=dvhe.07.06"))
        assertTrue(line.contains("video/hevc 基底层"))
        assertTrue(line.contains("生效=是"))
    }

    @Test
    fun miss_log_carries_the_original_codec_and_the_reason() {
        assertEquals("DV 降级：未命中（codec=dvhe.05.06）", DvHevcFallback.missLog("dvhe.05.06"))
        assertTrue(DvHevcFallback.missLog("dvhe.07.06", "开关=关").contains("开关=关"))
        assertTrue(DvHevcFallback.missLog(null).contains("codec=无"))
    }

    @Test
    fun factory_chain_log_shows_both_layers() {
        val both = DvHevcFallback.factoryChainLog(assWired = true)

        // "两层都在"这行日志要能证明：ASS 换上了、DV 开着。
        assertTrue(both.contains("ASS 内嵌=已换"))
        assertTrue(both.contains("DV 降级=开"))
        assertTrue(DvHevcFallback.factoryChainLog(assWired = false).contains("ASS 内嵌=未换"))
        assertTrue(
            DvHevcFallback.factoryChainLog(assWired = true, dvEnabled = false)
                .contains("DV 降级=关"),
        )
    }
}
