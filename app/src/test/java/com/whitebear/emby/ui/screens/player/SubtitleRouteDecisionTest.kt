package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * "这条字幕是不是 ASS"的判定纯函数 —— 首播丢样式的**判定那一半**。
 *
 * 为什么这一半必须钉死：判定如果退化成"文本"，libass 根本不会被叫起来，画面上就是纯文本字幕
 * （定位/字体/描边/特效全丢），后面所有渲染器的努力都白搭。所以这里逐条钉住五类证据，并且特别钉住
 * "一个都对不上 = **未知**，不是文本" —— 把未知读成文本正是这次要修的那种错。
 */
class SubtitleRouteDecisionTest {

    @Test
    fun `ass extension on the delivery url is recognised as ASS`() {
        for (extension in listOf("ass", "ssa")) {
            val decision = SubtitleRouteEvidence.decide(
                deliveryUrl = "/Videos/1/2/Subtitles/3/0/Stream." + extension + "?api_key=x",
            )
            assertEquals(SubtitleKind.ASS, decision.kind)
            assertEquals(SubtitleRouteBasis.EXTENSION, decision.basis)
        }
    }

    @Test
    fun `emby codec ass or ssa is recognised as ASS`() {
        for (codec in listOf("ass", "ssa", "ASS", " SSA ")) {
            val decision = SubtitleRouteEvidence.decide(codec = codec)
            assertEquals(SubtitleKind.ASS, decision.kind)
            assertEquals(SubtitleRouteBasis.MIME, decision.basis)
        }
    }

    @Test
    fun `a display title carrying ASS is recognised as ASS`() {
        for (title in listOf("简体 ASS", "ASS", "Chinese SSA", "chs-ass")) {
            val decision = SubtitleRouteEvidence.decide(displayTitle = title)
            assertEquals(SubtitleKind.ASS, decision.kind)
            assertEquals(SubtitleRouteBasis.DISPLAY_TITLE, decision.basis)
        }
    }

    @Test
    fun `a title that merely contains the letters ass is not ASS`() {
        // "CLASSIC"/"ASSERT" 里也有 ass 三个字母：当成 ASS 会把一条普通字幕送去 libass。
        for (title in listOf("CLASSIC", "ASSERT", "简体中文")) {
            val decision = SubtitleRouteEvidence.decide(displayTitle = title)
            assertEquals("displayTitle=" + title, SubtitleKind.UNKNOWN, decision.kind)
        }
    }

    @Test
    fun `the media3 ssa mime is recognised as ASS`() {
        val decision = SubtitleRouteEvidence.decide(mime = "text/x-ssa")
        assertEquals(SubtitleKind.ASS, decision.kind)
        assertEquals(SubtitleRouteBasis.MIME, decision.basis)
    }

    @Test
    fun `a plain text mime is recognised as text rather than left unknown`() {
        val decision = SubtitleRouteEvidence.decide(mime = "application/x-subrip")
        assertEquals(SubtitleKind.TEXT, decision.kind)
        assertEquals(SubtitleRouteBasis.MIME, decision.basis)
    }

    @Test
    fun `the first line of an ass file alone is enough to recognise it`() {
        val decision = SubtitleRouteEvidence.decide(firstContentLine = "[Script Info]")
        assertEquals(SubtitleKind.ASS, decision.kind)
        assertEquals(SubtitleRouteBasis.FIRST_LINE, decision.basis)
    }

    @Test
    fun `nothing recognisable is unknown and never text`() {
        val decision = SubtitleRouteEvidence.decide()
        assertEquals(SubtitleKind.UNKNOWN, decision.kind)
        assertEquals(SubtitleRouteBasis.UNKNOWN, decision.basis)
        // 认不出的编码/标题同样是未知：**不是**文本（否则"该交给 libass"的那一场会被静默降级）。
        val puzzled = SubtitleRouteEvidence.decide(
            deliveryUrl = "/Videos/1/2/Subtitles/3/0/Stream.bin",
            codec = "pgssub",
            displayTitle = "简体中文",
        )
        assertEquals(SubtitleKind.UNKNOWN, puzzled.kind)
        assertEquals(SubtitleRouteBasis.UNKNOWN, puzzled.basis)
    }

    @Test
    fun `a delivery url decides external versus embedded`() {
        assertEquals(
            SubtitleRouteEvidence.SOURCE_EXTERNAL,
            SubtitleRouteEvidence.sourceOf("/Videos/1/2/Subtitles/3/0/Stream.ass"),
        )
        assertEquals(SubtitleRouteEvidence.SOURCE_EMBEDDED, SubtitleRouteEvidence.sourceOf(null))
        assertEquals(SubtitleRouteEvidence.SOURCE_EMBEDDED, SubtitleRouteEvidence.sourceOf("  "))
    }

    @Test
    fun `the strongest available evidence wins and the basis names it`() {
        // mime 先于扩展名：两者都在时依据必须是 mime。
        assertEquals(
            SubtitleRouteBasis.MIME,
            SubtitleRouteEvidence.decide(
                mime = "text/x-ssa",
                deliveryUrl = "/Videos/1/2/Subtitles/3/0/Stream.ass",
            ).basis,
        )
        // 扩展名先于 displayTitle。
        assertEquals(
            SubtitleRouteBasis.EXTENSION,
            SubtitleRouteEvidence.decide(
                deliveryUrl = "/Videos/1/2/Subtitles/3/0/Stream.ass",
                displayTitle = "简体 ASS",
            ).basis,
        )
    }
}
