package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.data.PROXY_HTTP
import com.whitebear.emby.core.data.PROXY_SOCKS5
import com.whitebear.emby.core.data.ProxyConfig
import com.whitebear.emby.core.net.DirectHosts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * mpv 侧的网络：超时与代理。
 *
 * 这里的每一项都不是"写进去就好"的：mpv 不认识某个选项时会用自己的默认值、播放照旧，症状完全不
 * 变化 —— 只有日志里那个非 0 的返回码能看出来。所以选项名、值与"日志里出现什么、绝不出现什么"都在
 * 这里逐项钉住。
 */
class MpvProxyOptionsTest {

    private val http = ProxyConfig(
        type = PROXY_HTTP,
        host = "10.0.0.2",
        port = 8080,
        username = "alice",
        password = "s3cret",
    )
    private val httpNoAuth = ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 8080)
    private val socks = ProxyConfig(type = PROXY_SOCKS5, host = "proxy.example.com", port = 1080)

    private val remote = "https://media.example.com/emby/videos/1/stream?api_key=abc"
    private val lan = "http://192.168.1.9:8096/emby/videos/1/stream"

    private fun value(pairs: List<Pair<String, String>>, key: String): String? =
        pairs.firstOrNull { it.first == key }?.second

    @After
    fun tearDown() {
        // 仅直连注册表是单例：一条测试留下的钉住会污染下一条。
        DirectHosts.set(emptyList())
    }

    @Test
    fun theNetworkTimeoutIsTenSeconds() {
        assertEquals("10", value(MpvTuning.networkOptions(), "network-timeout"))
        // 网络组独立于画质档：两个 plan 都写同一组
        assertEquals(listOf("network-timeout"), MpvTuning.networkOptions().map { it.first })
        // 它不许被塞进弱机组（那一组的分界是"只影响起来之后的画质策略"）
        assertFalse(MpvTuning.options(true).any { it.first == "network-timeout" })
        assertFalse(MpvTuning.options(false).any { it.first == "network-timeout" })
    }

    @Test
    fun withNoProxyConfiguredNothingIsWritten() {
        val decision = MpvTuning.proxyDecision(ProxyConfig(), remote)
        assertNull(decision.proxyUrl)
        // 只有"清空"这一项，且调用方在"当前也没有代理"时不会写它（见 MpvPlayer.applyNetworkProxy）
        assertEquals(listOf("http-proxy" to ""), decision.options)
        assertTrue(decision.logLine, decision.logLine.startsWith("mpv 代理：未配置代理"))
    }

    @Test
    fun anHttpProxyWithoutCredentialsIsOneOption() {
        val decision = MpvTuning.proxyDecision(httpNoAuth, remote)
        assertEquals("http://10.0.0.2:8080", decision.proxyUrl)
        assertEquals(listOf("http-proxy" to "http://10.0.0.2:8080"), decision.options)
        assertEquals(
            "mpv 代理：http-proxy 已设置（无 bypass 列表，按本次 loadfile 的远端地址判定）http://10.0.0.2:8080",
            decision.logLine,
        )
    }

    @Test
    fun credentialsRideTwoSeparateOptionsAndNeverTheLog() {
        val decision = MpvTuning.proxyDecision(http, remote)
        assertEquals(
            listOf("http-proxy", "http-proxy-user", "http-proxy-password"),
            decision.options.map { it.first },
        )
        assertEquals("alice", value(decision.options, "http-proxy-user"))
        assertEquals("s3cret", value(decision.options, "http-proxy-password"))

        assertFalse("用户名不进日志", decision.logLine.contains("alice"))
        assertFalse("口令绝不进日志", decision.logLine.contains("s3cret"))

        // 写进去之后那一行（带着返回码）也必须脱敏，但返回码照旧可核对
        val written = decision.options.map { MpvTuning.Written(it.first, it.second, 0) }
        val line = MpvTuning.logLine(MpvTuning.redactForLog(written), MpvTuning.PROXY_LABEL)
        assertEquals(
            "mpv 代理选项（0=接受）：http-proxy=http://10.0.0.2:8080(0) " +
                "http-proxy-user=***(0) http-proxy-password=***(0)",
            line,
        )
        assertFalse(line.contains("alice"))
        assertFalse(line.contains("s3cret"))
    }

    @Test
    fun socks5KeepsItsScheme() {
        val decision = MpvTuning.proxyDecision(socks, remote)
        assertEquals("socks5://proxy.example.com:1080", decision.proxyUrl)
        assertEquals("socks5://proxy.example.com:1080", value(decision.options, "http-proxy"))
        // 没写用户名就没有认证两项
        assertEquals(listOf("http-proxy"), decision.options.map { it.first })
    }

    @Test
    fun aLanAddressStaysDirectEvenWithAProxyConfigured() {
        for (url in listOf(lan, "http://127.0.0.1:8096/x", "http://10.0.0.9:8096/x")) {
            val decision = MpvTuning.proxyDecision(http, url)
            assertNull("局域网/回环地址必须直连：" + url, decision.proxyUrl)
            // 显式清空：上一次 loadfile 可能留下过代理
            assertEquals(listOf("http-proxy" to ""), decision.options)
            assertTrue(decision.logLine, decision.logLine.contains("直连"))
            assertFalse(decision.logLine.contains("s3cret"))
        }
    }

    @Test
    fun aPinnedDirectHostAlsoBypassesMpv() {
        DirectHosts.set(listOf("https://media.example.com:443/emby"))
        assertNull(MpvTuning.proxyDecision(http, remote).proxyUrl)
        // 端口不同就不是同一条线路
        assertEquals(
            "http://10.0.0.2:8080",
            MpvTuning.proxyDecision(http, "https://media.example.com:9443/emby/videos/1/stream").proxyUrl,
        )
    }

    @Test
    fun theCredentialOptionsAreTheOnlyOnesRedacted() {
        assertFalse("http-proxy 本身不是凭据", MpvTuning.isCredentialOption("http-proxy"))
        assertTrue(MpvTuning.isCredentialOption("http-proxy-user"))
        assertTrue(MpvTuning.isCredentialOption("http-proxy-password"))
        // 弱机调优那一行保持原有格式（默认抬头不变）
        val tuning = MpvTuning.logLine(listOf(MpvTuning.Written("framedrop", "vo", 0)))
        assertEquals("mpv 弱机调优选项（0=接受）：framedrop=vo(0)", tuning)
    }
}
