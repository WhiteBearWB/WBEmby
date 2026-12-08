package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.PROXY_HTTP
import com.whitebear.emby.core.data.PROXY_NONE
import com.whitebear.emby.core.data.PROXY_SOCKS5
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ProxyConfig
import com.whitebear.emby.core.net.EmbyHttp
import com.whitebear.emby.support.InMemoryPreferencesDataStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D4 的持久化与"默认行为完全一致"的证据：
 *  - 没有代理键的文件解出来就是 [ProxyConfig] 的默认值（NONE）；
 *  - 配置能完整往返；
 *  - 保存后 [EmbyHttp] 里装的正是这份配置（下一次请求生效的那一半）。
 */
class ProxyPrefsCodecTest {

    @After
    fun tearDown() {
        // 代理是进程级状态：一条测试留下的配置会污染下一条（也会污染别的测试类）。
        EmbyHttp.setProxy(ProxyConfig())
    }

    @Test
    fun aFileWithoutProxyKeysDecodesToNoProxy() {
        val decoded = StoreCodec.decodePrefs(emptyMap())

        assertEquals(ProxyConfig(), decoded.proxy)
        assertEquals(PROXY_NONE, decoded.proxy.type)
        assertFalse("默认安装不许有代理", decoded.proxy.enabled)
        assertEquals("已配置代理" , false, decoded.proxy.enabled)
    }

    @Test
    fun theConfigurationRoundTripsThroughThePrefsMap() {
        val config = ProxyConfig(
            type = PROXY_SOCKS5,
            host = " proxy.example.com ",
            port = 1080,
            username = "white",
            password = "bear",
        )
        val values = StoreCodec.encodePrefs(PlaybackPrefs(proxy = config))

        assertEquals(PROXY_SOCKS5, values[StoreCodec.PROXY_TYPE])
        assertEquals(" proxy.example.com ", values[StoreCodec.PROXY_HOST])
        assertEquals(1080, values[StoreCodec.PROXY_PORT])
        assertEquals("white", values[StoreCodec.PROXY_USER])
        assertEquals("bear", values[StoreCodec.PROXY_PASS])

        assertEquals(config, StoreCodec.decodePrefs(values).proxy)
        assertTrue(StoreCodec.decodePrefs(values).proxy.enabled)
    }

    @Test
    fun anUnrecognisedTypeReadsAsNoProxy() {
        val values = StoreCodec.encodePrefs(
            PlaybackPrefs(proxy = ProxyConfig(type = "SSH", host = "10.0.0.2", port = 22)),
        )

        val decoded = StoreCodec.decodePrefs(values).proxy
        assertEquals(PROXY_NONE, decoded.normalizedType())
        assertFalse(decoded.enabled)
    }

    @Test
    fun savingTheConfigurationPutsItIntoTheHttpStack() = runBlocking {
        val disk = InMemoryPreferencesDataStore()
        val store = PrefsStoreImpl(disk)
        assertEquals("启动时默认直连", ProxyConfig(), EmbyHttp.proxyConfig())

        val config = ProxyConfig(type = PROXY_HTTP, host = "10.0.0.2", port = 8080)
        store.update { it.copy(proxy = config) }

        assertEquals("保存即生效（下一次请求用它）", config, EmbyHttp.proxyConfig())
        assertEquals("同时落盘", config, PrefsStoreImpl(disk).prefs.value.proxy)

        // 改回直连：HTTP 栈也回到"没有代理"这一支
        store.update { it.copy(proxy = ProxyConfig()) }
        assertEquals(ProxyConfig(), EmbyHttp.proxyConfig())
    }

    @Test
    fun anUnrelatedSaveDoesNotSneakInAProxy() = runBlocking {
        val disk = InMemoryPreferencesDataStore()
        val store = PrefsStoreImpl(disk)

        store.update { it.copy(autoPlayNext = false) }

        assertEquals("只写变了的键：代理仍是默认", ProxyConfig(), PrefsStoreImpl(disk).prefs.value.proxy)
        assertEquals(ProxyConfig(), EmbyHttp.proxyConfig())
    }
}
