package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.PROXY_HTTP
import com.whitebear.emby.core.data.PROXY_SOCKS5
import com.whitebear.emby.core.data.ProxyConfig
import okhttp3.Authenticator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.net.URI

/**
 * 播放侧代理：REST 与媒体流必须用同一个代理，且**改了代理不用重启**。
 *
 * 全部离线：代理地址用 createUnresolved 保存（见 ProxySettings），这里连 DNS 都不会碰。
 */
class PlaybackProxyTest {

    private val http = ProxyConfig(
        type = PROXY_HTTP,
        host = "10.0.0.2",
        port = 8080,
        username = "alice",
        password = "s3cret",
    )
    private val socks = ProxyConfig(type = PROXY_SOCKS5, host = "proxy.example.com", port = 1080)

    @After
    fun tearDown() {
        // 两个都是单例：一条测试留下的代理/仅直连会污染下一条。
        EmbyHttp.setProxy(ProxyConfig())
        DirectHosts.set(emptyList())
    }

    @Test
    fun directInstallsNeitherSelectorNorAuthenticator() {
        EmbyHttp.setProxy(ProxyConfig())
        val client = PlaybackHttp.client
        // 直连 = 口令与 selector 都不装（同一条件 [proxySelectorFor] / [proxyAuthenticatorFor]）
        assertSame(Authenticator.NONE, client.proxyAuthenticator)
        assertNull("直连不该有 proxySelector", proxySelectorFor(ProxyConfig()))
        assertEquals("播放代理：类型=直连 host=- port=0 生效=否", playbackProxyLog(ProxyConfig(), false))
    }

    @Test
    fun aChangedProxyRebuildsThePlaybackClient() {
        EmbyHttp.setProxy(ProxyConfig())
        val direct = PlaybackHttp.client
        EmbyHttp.setProxy(http)
        val proxied = PlaybackHttp.client

        // 改了代理 → 换了 client（否则用户得重启 App 才生效）
        assertNotSame("改了代理必须重建播放 client", direct, proxied)
        // 口令也一起装上了：407 时由它应答
        assertNotSame(Authenticator.NONE, proxied.proxyAuthenticator)
        // 没改 → 复用同一个 client（不做无谓重建）
        assertSame(proxied, PlaybackHttp.client)
        // 播放侧读到的就是应用那一份配置，mpv 侧与它同源
        assertEquals(PROXY_HTTP, PlaybackHttp.proxyConfig().normalizedType())
    }

    @Test
    fun theInstalledSelectorKeepsTheLanDirectAndProxiesTheRest() {
        val selector = proxySelectorFor(http)!!
        assertEquals(
            listOf(Proxy.NO_PROXY),
            selector.select(URI("http://192.168.1.9:8096/emby/videos/1/stream")),
        )
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:8096/x")))
        val picked = selector.select(URI("https://media.example.com/emby/videos/1/stream"))
        assertTrue("远端媒体必须走代理", picked.single() != Proxy.NO_PROXY)
        assertEquals(Proxy.Type.HTTP, picked.single().type())
    }

    @Test
    fun socks5LandsInTheSameSelector() {
        val selector = proxySelectorFor(socks)!!
        assertEquals(Proxy.Type.SOCKS, selector.select(URI("https://media.example.com/x")).single().type())
        assertEquals("播放代理：类型=SOCKS5 host=proxy.example.com port=1080 生效=是", playbackProxyLog(socks, true))
    }

    @Test
    fun thePlaybackProxyLogNeverCarriesCredentials() {
        val line = playbackProxyLog(http, true)
        assertEquals("播放代理：类型=HTTP host=10.0.0.2 port=8080 生效=是", line)
        assertFalse("用户名不进日志", line.contains("alice"))
        assertFalse("口令绝不进日志", line.contains("s3cret"))
        // 半个配置：类型认得出，但没装进去 —— 不许写成"生效=是"
        assertEquals(
            "播放代理：类型=HTTP host=- port=0 生效=否",
            playbackProxyLog(ProxyConfig(type = PROXY_HTTP), false),
        )
    }

    /** mpv 侧拿到的就是这一个值（[playbackProxyLog] 与它同源，规则也是同一套 no_proxy）。 */
    @Test
    fun theMpvProxyValueFollowsTheSameNoProxyRules() {
        assertNull("没配代理", proxyUrlFor(ProxyConfig(), "https://media.example.com/emby/videos/1/stream"))
        assertEquals(
            "http://10.0.0.2:8080",
            proxyUrlFor(http, "https://media.example.com/emby/videos/1/stream"),
        )
        assertEquals("socks5://proxy.example.com:1080", proxyUrlFor(socks, "https://media.example.com/x"))

        // 局域网 / 回环 / 没有主机：直连（mpv 自己没有 bypass 列表，所以这一层判断在这里做）
        assertNull(proxyUrlFor(http, "http://192.168.1.9:8096/emby/videos/1/stream"))
        assertNull(proxyUrlFor(http, "http://10.0.0.9:8096/x"))
        assertNull(proxyUrlFor(http, "http://127.0.0.1:8096/x"))
        assertNull(proxyUrlFor(http, null))
        assertNull(proxyUrlFor(http, "not a url"))

        // 仅直连清单同样生效
        DirectHosts.set(listOf("https://media.example.com:443/emby"))
        assertNull(proxyUrlFor(http, "https://media.example.com/emby/videos/1/stream"))
        assertEquals("http://10.0.0.2:8080", proxyUrlFor(http, "https://media.example.com:9443/x"))

        // 认证信息走两个独立选项（http-proxy-user/-password），不塞进这个 URL
        assertFalse(proxyUrlFor(http, "https://media.example.com:9443/x")!!.contains("s3cret"))
    }
}
