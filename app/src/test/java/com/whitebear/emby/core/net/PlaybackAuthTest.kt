package com.whitebear.emby.core.net

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 单一 token 事实来源：URL 的 api_key 与 X-Emby-Token 头**永不同时出现**，且都来自当前会话 token。
 *
 * 同时钉住"同源才动、跨源一个字节都不动"这条边界：CDN / 签名地址的 api_key 换成会话 token 只会让
 * 第三方校验失败，所以那种地址连头都不该收到我们的凭据。
 */
class PlaybackAuthTest {

    private val base = "http://h:8096"

    // ---------------------------------------------------------------- URL/头互斥（同源）

    @Test
    fun urlWithApiKeySendsNoTokenHeader() {
        val url = "$base/videos/1/master.m3u8?MediaSourceId=x&api_key=tok-live"

        assertNull("URL 已有 api_key 时绝不加头", PlaybackAuth.headerTokenFor(url, "tok-live"))

        val rewritten = PlaybackAuth.rewrite(request(url, "tok-live"), "tok-live", base)
        assertEquals(url, rewritten.request.url.toString())
        assertNull("头必须被摘掉（两份凭据是服务器可以判 403 的形态）", rewritten.request.header("X-Emby-Token"))
    }

    @Test
    fun urlWithoutApiKeySendsTheHeader() {
        val url = "$base/videos/1/stream?Static=true&MediaSourceId=x"

        assertEquals("tok-live", PlaybackAuth.headerTokenFor(url, "tok-live"))

        val rewritten = PlaybackAuth.rewrite(request(url, null), "tok-live", base)
        assertEquals("tok-live", rewritten.request.header("X-Emby-Token"))
        assertEquals("URL 不该被改写", url, rewritten.request.url.toString())
        assertNull(PlaybackAuth.urlToken(rewritten.request.url.toString()))
    }

    @Test
    fun blankSessionTokenLeavesTheRequestUntouched() {
        val url = "$base/videos/1/stream?api_key=old"
        val rewritten = PlaybackAuth.rewrite(request(url, "old"), "", base)

        assertEquals(url, rewritten.request.url.toString())
        assertEquals("没有可换的 token 时不许把头摘掉", "old", rewritten.request.header("X-Emby-Token"))
        assertNull(rewritten.rotation)
    }

    // ---------------------------------------------------------------- 同源刷新 / 同源补全

    @Test
    fun rotationReplacesOnlyTheApiKeyValueAndKeepsParameterOrder() {
        val url = "$base/videos/1/master.m3u8?MediaSourceId=src-1&PlaySessionId=ps-9&api_key=old-token-abcd&VideoCodec=h264"

        val rewritten = PlaybackAuth.rewrite(request(url, null), "new-token-wxyz", base)

        assertEquals(
            "http://h:8096/videos/1/master.m3u8?MediaSourceId=src-1&PlaySessionId=ps-9&api_key=new-token-wxyz&VideoCodec=h264",
            rewritten.request.url.toString(),
        )
        assertEquals("old-token-abcd", rewritten.rotation?.oldToken)
        assertTrue(rewritten.rotation?.rotated == true)
        assertFalse("旧 token 不许留在地址里", rewritten.request.url.toString().contains("old-token-abcd"))
        assertNull("URL 鉴权的请求不带本会话 token 头", rewritten.request.header("X-Emby-Token"))
    }

    @Test
    fun sameTokenIsANoOp() {
        val url = "$base/videos/1/stream?api_key=same"
        val refresh = PlaybackAuth.refreshUrl(url, "same")

        assertEquals(url, refresh.url)
        assertFalse(refresh.changed)
        assertFalse(refresh.rotated)
    }

    @Test
    fun refreshNeverInventsAnApiKey() {
        // 只替换、不新增：没有 api_key 的地址原样回去，那条路要加的是请求头（见 urlWithoutApiKeySendsTheHeader）。
        val url = "$base/videos/1/stream?Static=true"
        val refresh = PlaybackAuth.refreshUrl(url, "tok")

        assertEquals(url, refresh.url)
        assertFalse(refresh.changed)
    }

    @Test
    fun mpvUrlAlwaysEndsUpCarryingTheCurrentToken() {
        // libmpv 不认 X-Emby-Token 头：交给它的地址必须自己带 api_key，缺了就得补上。
        assertEquals(
            "http://h:8096/videos/1/stream?Static=true&api_key=tok",
            PlaybackAuth.ensureUrlToken("$base/videos/1/stream?Static=true", "tok").url,
        )
        assertEquals(
            "http://h:8096/videos/1/stream?api_key=tok",
            PlaybackAuth.ensureUrlToken("$base/videos/1/stream", "tok").url,
        )
        // 已经有（过期的）api_key：换成当前 token，不重复添加。
        val rotated = PlaybackAuth.ensureUrlToken("$base/videos/1/stream?api_key=old-abcd", "new-wxyz")
        assertEquals("http://h:8096/videos/1/stream?api_key=new-wxyz", rotated.url)
        assertTrue(rotated.rotated)
        assertEquals(1, rotated.url.split("api_key=").size - 1)
    }

    @Test
    fun apikeySpellingIsAlsoCovered() {
        assertEquals("old", PlaybackAuth.urlToken("$base/x?apikey=old"))
        assertEquals("$base/x?apikey=new", PlaybackAuth.refreshUrl("$base/x?apikey=old", "new").url)
    }

    // ---------------------------------------------------------------- 跨源：一个字节都不动

    @Test
    fun crossOriginUrlKeepsItsOwnApiKeyAndGetsNoSessionHeader() {
        val url = "http://cdn.example.com/live/master.m3u8?api_key=cdn-signature-1234&token=cdn-2"

        val rewritten = PlaybackAuth.rewrite(request(url, "live-token-wxyz"), "live-token-wxyz", base)

        assertEquals("跨源 URL 必须逐字不变（签名 key 不能换成会话 token）", url, rewritten.request.url.toString())
        assertTrue(rewritten.request.url.toString().contains("api_key=cdn-signature-1234"))
        assertNull("不许把本会话 token 送到第三方", rewritten.request.header("X-Emby-Token"))
        assertNull(rewritten.rotation)
        assertEquals("cdn.example.com:80", rewritten.crossOriginHost)
    }

    @Test
    fun crossOriginKeepsAHeaderThatIsNotOurs() {
        val url = "http://cdn.example.com/live/master.m3u8?api_key=cdn-signature-1234"

        val rewritten = PlaybackAuth.rewrite(request(url, "cdn-own-token"), "live-token-wxyz", base)

        assertEquals("调用方自己给第三方的头不许动", "cdn-own-token", rewritten.request.header("X-Emby-Token"))
        assertEquals(url, rewritten.request.url.toString())
    }

    @Test
    fun crossOriginMpvUrlIsNotTouchedEither() {
        // libmpv 那条路也要守同一条边界：跨源地址不补 api_key、不换 key。
        val url = "http://cdn.example.com/live/stream.mkv?token=cdn-2"
        assertFalse(PlaybackAuth.sameOrigin(url, base))
        assertNotNull(PlaybackAuth.hostOf(url))
    }

    @Test
    fun sameOriginComparesHostAndPortOnly() {
        assertTrue(PlaybackAuth.sameOrigin("http://h:8096/videos/1", base))
        assertTrue(PlaybackAuth.sameOrigin("https://h:8096/videos/1", base))
        assertFalse("端口不同就是另一个部署", PlaybackAuth.sameOrigin("http://h:8097/videos/1", base))
        assertFalse(PlaybackAuth.sameOrigin("http://cdn.example.com/videos/1", base))
        // 不知道会话地址时按同源处理（维持改动前的行为，不能因为"不知道"就放弃刷新凭据）。
        assertTrue(PlaybackAuth.sameOrigin("http://cdn.example.com/videos/1", null))
        assertTrue(PlaybackAuth.sameOrigin("http://cdn.example.com/videos/1", ""))
        assertEquals(crossOriginLine(), PlaybackAuth.crossOriginLine("cdn.example.com:80", hasApiKey = true))
        assertEquals(
            "播放 URL：跨源地址不改写（host=cdn.example.com:80 api_key=无）",
            PlaybackAuth.crossOriginLine("cdn.example.com:80", hasApiKey = false),
        )
    }

    // ---------------------------------------------------------------- 日志

    @Test
    fun tokenTailsAndRotationLineAreByteExact() {
        assertEquals("abcd", PlaybackAuth.tail4("old-token-abcd"))
        assertEquals("tok", PlaybackAuth.tail4("tok"))
        assertEquals("无", PlaybackAuth.tail4(null))
        assertEquals("无", PlaybackAuth.tail4("   "))
        assertEquals(
            "播放 URL：token 已刷新（旧尾4=abcd 新尾4=wxyz）",
            PlaybackAuth.rotationLine("abcd", "wxyz"),
        )
    }

    @Test
    fun redactionMasksEveryCredentialButKeepsTheRestOfTheQuery() {
        assertEquals(
            "http://h:8096/videos/1/stream?MediaSourceId=x&PlaySessionId=ps&api_key=***&apikey=***&Token=***",
            PlaybackAuth.redact(
                "http://h:8096/videos/1/stream?MediaSourceId=x&PlaySessionId=ps&api_key=secret" +
                    "&apikey=secret2&Token=secret3",
            ),
        )
        assertEquals("http://h:8096/videos/1/stream", PlaybackAuth.redact("http://h:8096/videos/1/stream"))
        assertEquals("", PlaybackAuth.redact(""))
    }

    @Test
    fun bodyRedactionCoversQueryAndJsonShapes() {
        assertEquals(
            """{"error":"Forbidden","api_key":"***"}""",
            PlaybackAuth.redactBody("""{"error":"Forbidden","api_key":"abcdef"}"""),
        )
        assertEquals(
            "http=403 api_key=*** MediaSourceId=x",
            PlaybackAuth.redactBody("http=403 api_key=abcdef MediaSourceId=x"),
        )
        assertEquals("第一行 第二行", PlaybackAuth.redactBody("第一行\n第二行"))
        assertEquals(120, PlaybackAuth.redactBody("a".repeat(400)).length)
    }

    private fun crossOriginLine(): String = "播放 URL：跨源地址不改写（host=cdn.example.com:80 api_key=保留）"

    private fun request(url: String, headerToken: String?): Request {
        val builder = Request.Builder().url(url)
        if (headerToken != null) builder.header(PlaybackAuth.TOKEN_HEADER, headerToken)
        return builder.build()
    }
}
