package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.PROXY_HTTP
import com.whitebear.emby.core.data.PROXY_NONE
import com.whitebear.emby.core.data.PROXY_SOCKS5
import com.whitebear.emby.core.data.ProxyConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * D4 的网络侧：no_proxy 判定、按配置构建 java.net.Proxy、选购器逐请求决策、代理口令、以及日志格式。
 *
 * 全部离线：代理地址用 `createUnresolved` 保存，所以这里连 DNS 都不会碰。
 */
class ProxySettingsTest {

    private val http = ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 8080, username = "u", password = "s3cret")
    private val socks = ProxyConfig(type = PROXY_SOCKS5, host = "proxy.example.com", port = 1080)

    @After
    fun tearDown() {
        // 注册表是单例：一条测试留下的"仅直连"会污染下一条。
        DirectHosts.set(emptyList())
    }

    @Test
    fun loopbackAndPrivateRangesNeverUseTheProxy() {
        assertTrue(isNoProxyHost("127.0.0.1"))
        assertTrue(isNoProxyHost("localhost"))
        assertTrue(isNoProxyHost("LOCALHOST"))
        assertTrue(isNoProxyHost("::1"))
        assertTrue(isNoProxyHost("10.1.2.3"))
        assertTrue(isNoProxyHost("10.255.255.254"))
        assertTrue(isNoProxyHost("172.16.0.1"))
        assertTrue(isNoProxyHost("172.31.255.255"))
        assertTrue(isNoProxyHost("192.168.1.12"))

        assertFalse(isNoProxyHost("172.32.0.1"))
        assertFalse(isNoProxyHost("172.15.255.255"))
        assertFalse(isNoProxyHost("192.169.0.1"))
        assertFalse(isNoProxyHost("11.0.0.1"))
        assertFalse(isNoProxyHost("8.8.8.8"))
        assertFalse(isNoProxyHost("media.example.com"))
        // 主机名不做"解析后再判断"：那会把 split-horizon DNS 搞坏
        assertFalse(isNoProxyHost("nas.local"))
        // 空/未知主机 → 直连（宁可不通，也不把本机请求塞进代理）
        assertTrue(isNoProxyHost(null))
        assertTrue(isNoProxyHost(""))
    }

    @Test
    fun anIncompleteConfigurationBuildsNoProxyAtAll() {
        assertNull(javaProxyFor(ProxyConfig()))
        assertNull(javaProxyFor(ProxyConfig(type = PROXY_HTTP)))
        assertNull(javaProxyFor(ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 0)))
        assertNull(javaProxyFor(ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 70000)))
        // 认不出的类型 = 没配
        assertNull(javaProxyFor(ProxyConfig(type = "SSH", host = "10.0.0.2", port = 22)))
        // 选择器与口令也一起消失，否则客户端会带着一个空选择器
        assertNull(proxySelectorFor(ProxyConfig()))
        assertNull(proxyAuthenticatorFor(ProxyConfig()))
    }

    @Test
    fun theConfiguredTypesMapOntoHttpAndSocksProxies() {
        val httpProxy = javaProxyFor(http)
        assertNotNull(httpProxy)
        assertEquals(Proxy.Type.HTTP, httpProxy!!.type())
        val address = httpProxy.address() as InetSocketAddress
        assertEquals("10.0.0.2", address.hostString)
        assertEquals(8080, address.port)
        assertTrue("代理主机名不该在构建请求时就被解析", address.isUnresolved)

        assertEquals(Proxy.Type.SOCKS, javaProxyFor(socks)!!.type())
        // 小写/带空格的类型串也认
        assertEquals(Proxy.Type.SOCKS, javaProxyFor(socks.copy(type = " socks5 "))!!.type())
    }

    @Test
    fun theSelectorDecidesPerRequestAndHonoursPinnedDirectHosts() {
        val selector = proxySelectorFor(http)!!
        val proxied = ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 8080)

        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.1.12:8096/emby/System/Info/Public")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:8096/health")))
        assertEquals(listOf(javaProxyFor(proxied)), selector.select(URI("http://media.example.com/emby/Users")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(null))

        // 仅直连：一个公网主机被显式钉成"不走代理"
        DirectHosts.set(listOf("https://media.example.com:8443/emby"))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://media.example.com:8443/emby/Users")))
        // 端口不同就不是同一条线路
        assertEquals(listOf(javaProxyFor(proxied)), selector.select(URI("https://media.example.com:9443/emby/Users")))
    }

    @Test
    fun theProxyAuthenticatorAnswersOnceWithBasicCredentials() {
        assertNull("没写用户名就不该有 Authenticator", proxyAuthenticatorFor(socks))

        val authenticator = proxyAuthenticatorFor(http)!!
        val request = okhttp3.Request.Builder().url("http://media.example.com/emby/Users").build()
        val response = okhttp3.Response.Builder()
            .request(request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .body("".toResponseBody(null))
            .build()

        val retried = authenticator.authenticate(null, response)!!
        assertEquals(okhttp3.Credentials.basic("u", "s3cret"), retried.header("Proxy-Authorization"))

        // 已经带过凭据还 407 = 凭据是错的，不能再重试
        val again = authenticator.authenticate(
            null,
            response.newBuilder().request(retried).build(),
        )
        assertNull(again)
    }

    @Test
    fun theLogLinesNameTheConfigurationAndNeverTheCredentials() {
        assertEquals("type=HTTP host=10.0.0.2:8080", http.describe())
        assertEquals("代理配置：type=HTTP host=10.0.0.2:8080 测试=成功", proxyTestLog(http, true))
        assertEquals("代理配置：type=SOCKS5 host=proxy.example.com:1080 测试=失败", proxyTestLog(socks, false))
        assertEquals("代理配置：type=HTTP host=10.0.0.2:8080 生效=下一次请求", proxyApplyLog(http))
        assertFalse("口令绝不能进日志", proxyApplyLog(http).contains("s3cret"))
        assertEquals("type=NONE host=:0", ProxyConfig().describe())
        assertEquals(PROXY_NONE, ProxyConfig().normalizedType())
    }
}
