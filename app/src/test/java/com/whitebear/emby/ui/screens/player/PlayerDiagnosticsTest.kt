package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A6：诊断文本是「面板 / 剪贴板 / logcat」三处共用的同一份内容，所以它自己的格式（以及去 token）必须
 * 在这里被钉住 —— 少一个字段，用户在微信里发过来的截图就少一条排查依据。
 */
class PlayerDiagnosticsTest {

    private val sample = PlaybackDiagnostics(
        engine = "ExoPlayer",
        engineSource = "引擎来源：用户选择=mpv 实际=exo 切换原因=mpv 无法播放（原因=全部 VO 方案都没出画面）",
        errorCode = "ERROR_CODE_IO_BAD_HTTP_STATUS(2004)",
        httpCode = 403,
        url = "https://emby.example.com/emby/videos/1/stream?api_key=SECRET&Static=true",
        decodeMode = "自动(codec=hevc)",
        positionMs = 754_000L,
        durationMs = 2_700_000L,
        circuit = "熔断=放行（连续失败=0 距今=0s 窗口=1800s 上限=2）",
    )

    @Test
    fun `the report carries every diagnostic field`() {
        val text = PlayerDiagnostics.report(sample)
        assertTrue(text.contains("引擎：ExoPlayer"))
        assertTrue(text.contains("错误码：ERROR_CODE_IO_BAD_HTTP_STATUS(2004)"))
        assertTrue(text.contains("HTTP：403"))
        assertTrue(text.contains("解码：自动(codec=hevc)"))
        assertTrue(text.contains("位置：12:34 / 45:00"))
        // 起播耗时只留在 logcat（起播耗时：… / 起播总耗时：…），面板与复制内容里都不出现。
        assertFalse(text.contains("起播耗时"))
        assertFalse(PlayerDiagnostics.logLine(sample).contains("起播耗时"))
        assertTrue(text.contains("引擎熔断：熔断=放行"))
        // 用户上一版报告"我用的是 MPV，错误代码这里显示的却是 EXO"：面板必须自己回答"为什么不是他选的"。
        assertTrue(
            text.contains("引擎来源：用户选择=mpv 实际=exo 切换原因=mpv 无法播放（原因=全部 VO 方案都没出画面）"),
        )
        // 顺序：引擎来源紧跟「引擎」那一栏，读起来是同一个话题。
        val lines = PlayerDiagnostics.lines(sample)
        assertEquals(0, lines.indexOfFirst { it.startsWith("引擎：") })
        assertEquals(1, lines.indexOfFirst { it.startsWith("引擎来源：") })
    }

    @Test
    fun `the token never leaves the device`() {
        val text = PlayerDiagnostics.report(sample)
        assertTrue(!text.contains("SECRET"))
        // 其余参数原样保留：时间戳、MediaSourceId 才是排查要看的。
        assertTrue(text.contains("api_key=***"))
        assertTrue(text.contains("Static=true"))
    }

    @Test
    fun `redaction keeps urls without a query intact`() {
        assertEquals("https://h/videos/1", PlayerDiagnostics.redact("https://h/videos/1"))
        assertEquals("", PlayerDiagnostics.redact(""))
        assertEquals(
            "https://h/v?MediaSourceId=9&apikey=***&X-Emby-Token=***",
            PlayerDiagnostics.redact("https://h/v?MediaSourceId=9&apikey=t&X-Emby-Token=u"),
        )
    }

    @Test
    fun `the engine source line survives the logcat funnel`() {
        // 面板、剪贴板、logcat 同一份内容：logcat 那一行里也必须带着引擎来源。
        val line = PlayerDiagnostics.logLine(sample)
        assertTrue(line, line.contains(" | 引擎来源：用户选择=mpv 实际=exo 切换原因="))
    }

    @Test
    fun `the log line is one line with separated fields`() {
        val line = PlayerDiagnostics.logLine(sample)
        assertTrue(line.startsWith("播放诊断："))
        assertTrue(!line.contains("\n"))
        assertTrue(line.contains(" | 错误码："))
    }

    @Test
    fun `clocks degrade to a dash when unknown`() {
        assertEquals("-", PlayerDiagnostics.clock(0L))
        assertEquals("-", PlayerDiagnostics.clock(-5L))
        assertEquals("00:05", PlayerDiagnostics.clock(5_000L))
        assertEquals("1:02:03", PlayerDiagnostics.clock(3_723_000L))
    }
}
