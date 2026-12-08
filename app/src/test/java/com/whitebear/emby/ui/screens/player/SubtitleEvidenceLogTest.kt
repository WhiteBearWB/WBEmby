package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 两行取证的**逐字**形状。真机排查是一条 grep，所以字段顺序、分隔符、以及"读不到写未知"都必须钉住：
 * 日志一改，上一轮的经验就全废了。
 */
class SubtitleEvidenceLogTest {

    @Test
    fun `the route line keeps the dispatch field order`() {
        val line = SubtitleRouteEvidence.routeLine(
            source = SubtitleRouteEvidence.SOURCE_EXTERNAL,
            decision = SubtitleRouteDecision(SubtitleKind.ASS, SubtitleRouteBasis.EXTENSION),
            track = "idx1(ass)",
            engine = "MPV",
        )
        assertEquals("字幕路由：来源=外挂 判定=ASS 依据=扩展名 轨道=idx1(ass) 引擎=MPV", line)
    }

    @Test
    fun `the route line writes unknown instead of guessing`() {
        val line = SubtitleRouteEvidence.routeLine(
            source = SubtitleRouteEvidence.UNREAD,
            decision = SubtitleRouteDecision(SubtitleKind.UNKNOWN, SubtitleRouteBasis.UNKNOWN),
            track = null,
            engine = null,
        )
        assertEquals("字幕路由：来源=未知 判定=未知 依据=未知 轨道=未知 引擎=未知", line)
    }

    @Test
    fun `the renderer line keeps the dispatch field order`() {
        val line = SubtitleRouteEvidence.rendererLine(
            AssRendererState(
                status = AssRendererStatus.INITIALIZED,
                fontCount = 5,
                firstLoadMs = 812L,
            ),
        )
        assertEquals("字幕渲染器：libass=已初始化 字体数=5 首次加载耗时=812ms", line)
    }

    @Test
    fun `a renderer that is not ready yet reads as not initialised with unknown numbers`() {
        val line = SubtitleRouteEvidence.rendererLine(
            AssRendererState(status = AssRendererStatus.NOT_INITIALIZED),
        )
        assertEquals("字幕渲染器：libass=未初始化 字体数=未知 首次加载耗时=未知", line)
    }

    @Test
    fun `a failed renderer carries its reason`() {
        val line = SubtitleRouteEvidence.rendererLine(
            AssRendererState(
                status = AssRendererStatus.FAILED,
                reason = "UnsatisfiedLinkError（libass.so 未加载）",
                fontCount = 0,
                firstLoadMs = 12L,
            ),
        )
        assertEquals(
            "字幕渲染器：libass=失败(原因=UnsatisfiedLinkError（libass.so 未加载）) 字体数=0 首次加载耗时=12ms",
            line,
        )
    }
}
