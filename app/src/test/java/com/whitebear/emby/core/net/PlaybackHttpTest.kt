package com.whitebear.emby.core.net

import androidx.media3.datasource.okhttp.OkHttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the numbers behind "起播慢不是 UI 卡"：the playback stack must not fall back to a cached or unbounded client. */
class PlaybackHttpTest {

    @Test
    fun clientUsesPlaybackTimeoutsAndNoOverallDeadline() {
        val client = PlaybackHttp.client
        assertEquals(0, client.callTimeoutMillis)
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(30_000, client.readTimeoutMillis)
        assertEquals(30_000, client.writeTimeoutMillis)
    }

    @Test
    fun clientRetriesTransportFailuresAndKeepsNoCache() {
        val client = PlaybackHttp.client
        assertTrue(client.retryOnConnectionFailure)
        assertNull(client.cache)
    }

    @Test
    fun userAgentIsThePlaybackIdentity() {
        val ua = PlaybackHttp.userAgent()
        assertTrue(ua, ua.startsWith("WBEmby/1.0.0 (Android"))
        assertTrue(ua, ua.endsWith(")"))
    }

    @Test
    fun headersCarryTokenAcceptAndCallerOverrides() {
        val withToken = PlaybackHttp.headers("tok-123")
        assertEquals("tok-123", withToken["X-Emby-Token"])
        assertEquals("*/*", withToken["Accept"])

        assertFalse(PlaybackHttp.headers(null).containsKey("X-Emby-Token"))
        assertFalse(PlaybackHttp.headers("   ").containsKey("X-Emby-Token"))

        val merged = PlaybackHttp.headers("t", mapOf("Accept" to "application/vnd.apple.mpegurl", "X-Extra" to "1"))
        assertEquals("application/vnd.apple.mpegurl", merged["Accept"])
        assertEquals("1", merged["X-Extra"])
    }

    @Test
    fun factoryBuildsAFreshDataSourcePerRequest() {
        val factory = PlaybackHttp.dataSourceFactory("tok")
        // 自写数据源已删除：工厂必须是官方 media3 OkHttp 数据源，播放侧不再有第二份 HTTP 实现。
        assertTrue(factory is OkHttpDataSource.Factory)
        val first = factory.createDataSource()
        assertNotNull(first)
        assertNotNull(factory.createDataSource())
    }

    @Test
    fun tokenProviderOverloadCreatesPerRequestDataSources() {
        var reads = 0
        val factory = PlaybackHttp.dataSourceFactory {
            reads++
            "tok-live"
        }
        assertNotNull(factory.createDataSource())
        assertNotNull(factory.createDataSource())
        // 每次 createDataSource 都重新读 token：HLS 会话在播放器建好之后才拿到 token。
        assertEquals(2, reads)
    }
}
