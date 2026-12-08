package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * libass 接线路上的纯判断：哪条字幕归 libass、失败原因怎么写、ASS 层摆在哪块矩形里。
 *
 * 这三件事都在 JVM 上可判定（AssSubtitlePolicy 不 import 任何 Android 类），而它们一旦改错，
 * 症状是“字幕消失”或“字幕位置整体偏掉”，真机上一眼看不出来是哪一层的问题 —— 所以钉在单测里。
 */
class AssSubtitlePolicyTest {

    // ---- 路由：只有外挂的 text/x-ssa 归 libass

    @Test
    fun external_ass_goes_to_libass() {
        // 外挂 .ass/.ssa：media3 侧没有容器类型（SubtitleExtractor 只设 sampleMimeType）。
        assertTrue(AssSubtitlePolicy.usesLibAss("text/x-ssa", null))
    }

    @Test
    fun embedded_mkv_ass_is_not_on_the_external_route() {
        // MatroskaExtractor 给每条轨都打 containerMimeType=video/x-matroska。这一位的含义是
        // "在外挂那条解析通道上"，所以内嵌轨必须是 false —— 它归提取器（见 embedded_libass_*）。
        assertFalse(AssSubtitlePolicy.usesLibAss("text/x-ssa", "video/x-matroska"))
        assertFalse(AssSubtitlePolicy.usesLibAss("text/x-ssa", "video/webm"))
    }

    @Test
    fun embedded_libass_needs_both_mkv_container_and_a_wired_extractor() {
        val mkv = AssSubtitlePolicy.route("text/x-ssa", "video/x-matroska")
        val external = AssSubtitlePolicy.route("text/x-ssa", null)

        assertTrue(AssSubtitlePolicy.embeddedLibass(mkv, "video/x-matroska", mkvExtractorWired = true))
        // 提取器没换上：内嵌 ASS 只能留在 SsaParser 上。
        assertFalse(AssSubtitlePolicy.embeddedLibass(mkv, "video/x-matroska", mkvExtractorWired = false))
        // 库的内嵌通道只认 video/x-matroska（AssSubtitleParserFactory.create 的那一支）。
        assertFalse(AssSubtitlePolicy.embeddedLibass(mkv, "video/webm", mkvExtractorWired = true))
        // 外挂轨不走这里：它有自己的解析通道。
        assertFalse(AssSubtitlePolicy.embeddedLibass(external, null, mkvExtractorWired = true))
    }

    @Test
    fun matroska_container_is_recognised_on_its_own() {
        assertTrue(AssSubtitlePolicy.isMatroska("video/x-matroska"))
        assertFalse(AssSubtitlePolicy.isMatroska("video/webm"))
        assertFalse(AssSubtitlePolicy.isMatroska(null))
    }

    @Test
    fun other_subtitle_formats_never_go_to_libass() {
        assertFalse(AssSubtitlePolicy.usesLibAss("application/subrip", null))
        assertFalse(AssSubtitlePolicy.usesLibAss("text/vtt", null))
        assertFalse(AssSubtitlePolicy.usesLibAss(null, null))
    }

    @Test
    fun ass_mime_variants_are_recognised() {
        assertTrue(AssSubtitlePolicy.isAssMime("text/x-ass"))
        assertTrue(AssSubtitlePolicy.isAssMime(" TEXT/X-SSA "))
        assertFalse(AssSubtitlePolicy.isAssMime(null))
        assertFalse(AssSubtitlePolicy.isAssMime(""))
    }

    @Test
    fun parsed_external_ass_keeps_its_identity_through_the_cues_mime() {
        // 提取阶段解析完之后，media3 把 sampleMimeType 换成 application/x-media3-cues、
        // 原 MIME 挪进 codecs（DefaultMediaSourceFactory 1.11.1）。只比对 sampleMimeType 时，
        // 一条已经在 libass 上的外挂轨会被日志读成 SsaParser。
        assertTrue(
            AssSubtitlePolicy.usesLibAss(
                AssSubtitlePolicy.CUES_MIME,
                null,
                codecs = "text/x-ssa",
            ),
        )
        assertTrue(AssSubtitlePolicy.isAssMime(AssSubtitlePolicy.CUES_MIME, "text/x-ssa"))
        assertFalse(AssSubtitlePolicy.isAssMime(AssSubtitlePolicy.CUES_MIME, "application/subrip"))
        // 容器里的那条仍然不归 libass：它要 AssMatroskaExtractor。
        assertFalse(
            AssSubtitlePolicy.usesLibAss(
                AssSubtitlePolicy.CUES_MIME,
                "video/x-matroska",
                codecs = "text/x-ssa",
            ),
        )
    }

    @Test
    fun route_gives_ass_and_external_from_one_decision() {
        val external = AssSubtitlePolicy.route("text/x-ssa", null)
        assertTrue(external.ass)
        assertTrue(external.external)
        assertTrue(external.libass)

        val embedded = AssSubtitlePolicy.route("text/x-ssa", "video/x-matroska")
        assertTrue(embedded.ass)
        assertFalse(embedded.external)
        assertFalse(embedded.libass)

        val srt = AssSubtitlePolicy.route("application/subrip", null)
        assertFalse(srt.ass)
        assertTrue(srt.external)
        assertFalse(srt.libass)
    }

    @Test
    fun hit_log_from_a_route_cannot_contradict_itself() {
        val route = AssSubtitlePolicy.route("text/x-ssa", null)

        assertEquals(
            "字幕命中：ASS 渲染路径=libass 外挂=true 轨道=3/chi",
            AssSubtitlePolicy.hitLog(route, libass = true, track = "3/chi"),
        )
        // libass 不可用时路径必须落回 SsaParser，但"外挂"这一位仍然来自同一次判定。
        assertEquals(
            "字幕命中：ASS 渲染路径=SsaParser 外挂=true 轨道=3/chi",
            AssSubtitlePolicy.hitLog(route, libass = false, track = "3/chi"),
        )
    }

    @Test
    fun embedded_detection_matches_the_two_container_mimes() {
        assertTrue(AssSubtitlePolicy.isEmbedded("video/x-matroska"))
        assertTrue(AssSubtitlePolicy.isEmbedded("video/webm"))
        assertFalse(AssSubtitlePolicy.isEmbedded(null))
        assertFalse(AssSubtitlePolicy.isEmbedded("audio/mp4"))
    }

    // ---- 日志：三行各自可辨认，且都带得动排查信息

    @Test
    fun started_log_names_library_render_type_and_abi() {
        val line = AssSubtitlePolicy.startedLog()

        assertTrue(line, line.contains("Exo ASS 渲染：libass=启用"))
        assertTrue(line, line.contains("render=OVERLAY_CANVAS"))
        assertTrue(line, line.contains("ass-kt 0.5.1"))
        assertTrue(line, line.contains("v7a"))
    }

    @Test
    fun fallback_log_carries_the_reason() {
        assertEquals(
            "Exo ASS 渲染：libass 不可用，退回 SsaParser（原因=test-reason）",
            AssSubtitlePolicy.fallbackLog("test-reason"),
        )
    }

    @Test
    fun hit_log_distinguishes_path_and_external_flag() {
        assertEquals(
            "字幕命中：ASS 渲染路径=libass 外挂=true 轨道=2/chi",
            AssSubtitlePolicy.hitLog(libass = true, external = true, track = "2/chi"),
        )
        assertEquals(
            "字幕命中：ASS 渲染路径=SsaParser 外挂=false 轨道=1",
            AssSubtitlePolicy.hitLog(libass = false, external = false, track = "1"),
        )
    }

    @Test
    fun embedded_log_says_why_it_is_not_libass() {
        val line = AssSubtitlePolicy.embeddedLog("1/chi")

        assertTrue(line, line.contains("内嵌 ASS 暂走 SsaParser"))
        assertTrue(line, line.contains("需 AssMatroskaExtractor"))
    }

    @Test
    fun embedded_libass_log_and_failure_log_are_opposites_and_never_share_a_wording() {
        val ok = AssSubtitlePolicy.embeddedLibassLog("1/chi")
        val bad = AssSubtitlePolicy.embeddedExtractorFailLog("ExceptionInInitializerError")

        assertEquals("内嵌 ASS 已接 libass：轨道=1/chi（mkv）", ok)
        assertEquals("内嵌 ASS 接入失败，退回 SsaParser（原因=ExceptionInInitializerError）", bad)
        assertFalse(ok, ok.contains("退回"))
        assertFalse(bad, bad.contains("已接"))
    }

    @Test
    fun external_ass_preferred_log_names_who_yields() {
        assertEquals(
            "外挂 ASS 优先：选中 id=3 label=Chinese Simplified (Default ASS)（内嵌 id=1 让位）",
            AssSubtitlePolicy.externalAssPreferredLog(
                pickedId = "3",
                pickedLabel = "Chinese Simplified (Default ASS)",
                embeddedId = "1",
            ),
        )
        // 没有内嵌 ASS 与之竞争：不说"让位"，免得日志读成"有一条轨被丢掉了"。
        assertEquals(
            "外挂 ASS 优先：选中 id=3 label=-",
            AssSubtitlePolicy.externalAssPreferredLog(pickedId = "3", pickedLabel = null, embeddedId = null),
        )
    }

    // ---- 取证：Format 原样打出来，路由只有一个判据来源

    @Test
    fun format_log_carries_every_forensic_field() {
        val line = AssSubtitlePolicy.formatLog(
            id = "3",
            sampleMimeType = "text/x-ssa",
            containerMimeType = null,
            codecs = null,
            language = "chi",
            label = "Chinese Simplified (Default ASS)",
            url = "http://host/videos/1/Subtitles/3/0/Stream.ass?api_key=***",
        )

        assertEquals(
            "字幕 Format：id=3 sampleMimeType=text/x-ssa containerMimeType=- codecs=- language=chi" +
                " label=Chinese Simplified (Default ASS)" +
                " url=http://host/videos/1/Subtitles/3/0/Stream.ass?api_key=***",
            line,
        )
    }

    @Test
    fun track_created_log_names_libass_and_the_external_flag() {
        assertEquals(
            "libass 轨道已建：id=3 外挂=true containerMimeType=-",
            AssSubtitlePolicy.trackCreatedLog(id = "3", external = true),
        )
    }

    @Test
    fun timeout_reason_carries_the_budget() {
        assertEquals("native 初始化超时（>2000ms 未返回）", AssSubtitlePolicy.timeoutReason(2000L))
    }

    // ---- 失败原因：具体类型必须排在 LinkageError 之前，否则原因会被写糊

    @Test
    fun unsatisfied_link_error_keeps_its_own_name() {
        val reason = AssSubtitlePolicy.reasonOf(UnsatisfiedLinkError("dlopen failed: library \"libasskt.so\" not found"))

        assertTrue(reason, reason.startsWith("UnsatisfiedLinkError"))
        assertTrue(reason, reason.contains("libasskt.so"))
    }

    @Test
    fun missing_class_is_reported_as_missing_class() {
        val reason = AssSubtitlePolicy.reasonOf(NoClassDefFoundError("io/github/peerless2012/ass/media/AssHandler"))

        assertTrue(reason, reason.startsWith("NoClassDefFoundError"))
        assertTrue(reason, reason.contains("AssHandler"))
    }

    @Test
    fun ordinary_exceptions_fall_back_to_type_plus_message() {
        val reason = AssSubtitlePolicy.reasonOf(IllegalStateException("Ass already released"))

        assertEquals("IllegalStateException：Ass already released", reason)
    }

    // ---- 几何：libass 的 frameSize 必须等于画面矩形，而不是整屏

    @Test
    fun wide_video_gets_letterboxed_on_the_vertical_axis() {
        // 1080p 屏放 1920x800：上下各留 140，字幕矩形就是整屏宽 x 800 高。
        assertArrayEquals(
            intArrayOf(0, 140, 1920, 940),
            AssSubtitlePolicy.videoRect(1920, 1080, 1920, 800),
        )
    }

    @Test
    fun tall_video_gets_pillarboxed_on_the_horizontal_axis() {
        // 1:1 的片子放进 16:9 的屏幕：宽度收成 1080，左右各留 420。
        assertArrayEquals(
            intArrayOf(420, 0, 1500, 1080),
            AssSubtitlePolicy.videoRect(1920, 1080, 1080, 1080),
        )
    }

    @Test
    fun matching_aspect_ratio_fills_the_view() {
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), AssSubtitlePolicy.videoRect(1920, 1080, 1920, 1080))
    }

    @Test
    fun unknown_video_size_falls_back_to_the_whole_view() {
        // 尺寸还没回：ASS 此刻没有帧，铺满没有副作用；等 onVideoSizeChanged 会再算一次。
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), AssSubtitlePolicy.videoRect(1920, 1080, 0, 0))
        assertArrayEquals(intArrayOf(0, 0, 0, 0), AssSubtitlePolicy.videoRect(0, 0, 1920, 1080))
    }
}
