package com.whitebear.emby.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 403 取证行**逐字**钉住：字段、顺序、脱敏、截断。
 *
 * 这一行是"设备离线、抓不到现场"时唯一的证据链：下一次真机复现，grep `播放403：` 就该能直接读出
 * "哪两份凭据、哪一个 playSessionId、服务器说了什么"，不需要再猜。
 */
class Playback403ProbeTest {

    private val url = "http://127.0.0.1:8096/videos/abc/master.m3u8" +
        "?MediaSourceId=src-id&PlaySessionId=ps-9&api_key=old-token-abcd"

    @Test
    fun lineIsByteExactWithUrlCredentialsOnly() {
        // URL 鉴权（libmpv / 刷新后的 ExoPlayer 请求）：头没有 token，URL 里有 api_key。
        val line = Playback403Probe.line(
            url = url,
            headerToken = null,
            urlToken = "old-token-abcd",
            playSessionId = "ps-9",
            mediaSourceId = "src-id",
            body = "{\"error\":\"Forbidden\",\"api_key\":\"old-token-abcd\"}",
        )

        assertEquals(
            "播放403：url=http://127.0.0.1:8096/videos/abc/master.m3u8" +
                "?MediaSourceId=src-id&PlaySessionId=ps-9&api_key=***" +
                " 头token尾4=无 URLtoken尾4=abcd 一致=是" +
                " playSessionId=ps-9 mediaSourceId=src-id" +
                " 响应体={\"error\":\"Forbidden\",\"api_key\":\"***\"}",
            line,
        )
    }

    @Test
    fun mismatchedCredentialsAreCalledOut() {
        // 这正是改动前的形态：URL 里是旧 token，头上是另一份 —— 服务器同时收到两份凭据。
        val line = Playback403Probe.line(
            url = url,
            headerToken = "live-token-wxyz",
            urlToken = "old-token-abcd",
            playSessionId = "ps-9",
            mediaSourceId = "src-id",
            body = "",
        )

        assertTrue(line, line.contains("头token尾4=wxyz URLtoken尾4=abcd 一致=否"))
        assertTrue(line, line.endsWith("响应体=(空)"))
    }

    @Test
    fun fieldOrderIsFixedAndMissingContextReadsAsWu() {
        val line = Playback403Probe.line(
            url = url,
            headerToken = null,
            urlToken = null,
            playSessionId = null,
            mediaSourceId = "",
            body = null,
        )

        var last = -1
        for (marker in FIELDS) {
            val at = line.indexOf(marker)
            assertTrue(marker + " 不在这一行里：" + line, at >= 0)
            assertTrue(marker + " 的顺序错了：" + line, at > last)
            last = at
        }
        assertTrue(line, line.startsWith("播放403：url="))
        assertTrue(line, line.contains(" playSessionId=无 mediaSourceId=无 响应体=(空)"))
    }

    @Test
    fun bodyIsRedactedAndCappedAt120Chars() {
        val body = "Forbidden\n" + "x".repeat(400) + " api_key=secret-token"
        val line = Playback403Probe.line(url, null, "secret-token", "ps-9", "src-id", body)
        val shown = line.substringAfter("响应体=")

        assertEquals(Playback403Probe.BODY_CHARS, shown.length)
        assertFalse("凭据不许出现在日志里：" + shown, shown.contains("secret-token"))
        assertFalse("换行必须压成空格，一行才好 grep：" + shown, shown.contains('\n'))
    }

    @Test
    fun onlyTwoPresentCredentialsCanConflict() {
        assertTrue(Playback403Probe.consistent(null, "any"))
        assertTrue(Playback403Probe.consistent("any", null))
        assertTrue(Playback403Probe.consistent("same", "same"))
        assertFalse(Playback403Probe.consistent("a", "b"))
    }

    @Test
    fun headerLineNamesTheEdgeOrSaysItIsNotOne() {
        // CDN/反代自己会打 Via / X-Cache / CF-Ray：命中就该在日志里点名，这正是"换条线路就通了"的判据。
        assertEquals(
            "播放403：响应头 Server=cloudflare Via=1.1 google X-Cache=Error from cloudfront" +
                " CF-Ray=8f2a1b7c9d-HKG 来源=CDN/反代（命中 Via/X-Cache/CF-Ray）",
            Playback403Probe.headersLine(
                mapOf(
                    "Server" to "cloudflare",
                    "Via" to "1.1 google",
                    "X-Cache" to "Error from cloudfront",
                    "CF-Ray" to "8f2a1b7c9d-HKG",
                ),
            ),
        )
    }

    @Test
    fun headerLineIsHonestWhenNoEdgeHeaderIsPresent() {
        // 只有 Server / X-Powered-By：没有 CDN 特征，就该说"更像 Emby 自己拒绝"，不许反过来暗示是线路。
        assertEquals(
            "播放403：响应头 Server=Emby/4.8.0.80 X-Powered-By=ASP.NET 来源=非CDN特征（更像 Emby 自己拒绝）",
            Playback403Probe.headersLine(
                mapOf("Server" to "Emby/4.8.0.80", "x-powered-by" to "ASP.NET"),
            ),
        )
    }

    @Test
    fun headerLineIsAbsentWhenNothingKeyWasSent() {
        // 一个关键头都没有：不写一行"响应头=无"的空话（那只会把有用的行挤出窗口）。
        assertNull(Playback403Probe.headersLine(emptyMap()))
        assertNull(Playback403Probe.headersLine(mapOf("Content-Type" to "application/json")))
    }

    @Test
    fun headerValuesAreFlattenedToOneLine() {
        val line = Playback403Probe.headersLine(mapOf("Via" to "1.1 edge\r\nX-Injected: 1"))
        assertTrue("换行必须压成空格，一行才好 grep：" + line, !line!!.contains('\n'))
        assertTrue(line, line.contains("Via=1.1 edge X-Injected: 1"))
    }

    private companion object {
        val FIELDS = listOf(
            "播放403：url=",
            " 头token尾4=",
            " URLtoken尾4=",
            " 一致=",
            " playSessionId=",
            " mediaSourceId=",
            " 响应体=",
        )
    }
}
