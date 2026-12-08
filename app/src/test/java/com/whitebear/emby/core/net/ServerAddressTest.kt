package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.EmbyException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure address normalisation: needs no server, so it must hold on every run. */
class ServerAddressTest {

    @Test
    fun bareHostGetsSchemeAndDefaultPort() {
        assertEquals("http://192.168.1.10:8096", ServerAddress.normalize("192.168.1.10"))
        assertEquals("http://nas.local:8096", ServerAddress.normalize("nas.local"))
        assertEquals("http://192.168.1.12:8096", ServerAddress.normalize("  192.168.1.12  "))
    }

    @Test
    fun httpWithoutPortUses8096() {
        assertEquals("http://host:8096", ServerAddress.normalize("http://host"))
        assertEquals("http://host:8096", ServerAddress.normalize("http://host/"))
        assertEquals("http://nas.local:8096/emby", ServerAddress.normalize("nas.local/emby"))
    }

    /** The real-server case: https must stay on 443, otherwise https://media.example.com becomes :8096 and fails. */
    @Test
    fun httpsWithoutPortStaysOn443() {
        assertEquals("https://media.example.com", ServerAddress.normalize("https://media.example.com"))
        assertEquals("https://media.example.com", ServerAddress.normalize("  https://media.example.com/  "))
        assertEquals("https://nas.local", ServerAddress.normalize("https://nas.local"))
        assertEquals("https://media.example.com/emby", ServerAddress.normalize("https://media.example.com/emby"))
    }

    @Test
    fun explicitPortsAreNeverRewritten() {
        assertEquals("https://host:8920", ServerAddress.normalize("https://host:8920"))
        assertEquals("http://192.168.1.12:8097", ServerAddress.normalize("http://192.168.1.12:8097"))
        assertEquals("http://nas.local:9000/emby", ServerAddress.normalize("http://nas.local:9000/emby/"))
        assertEquals("https://media.example.com:8443/emby", ServerAddress.normalize("https://media.example.com:8443/emby"))
    }

    @Test
    fun subPathIsKept() {
        assertEquals("http://host:8096/emby", ServerAddress.normalize("http://host/emby/"))
        assertEquals("https://host/emby", ServerAddress.normalize("https://host//emby//"))
    }

    @Test
    fun candidatesCoverRootAndEmbyPrefix() {
        assertEquals(listOf("http://h:8096", "http://h:8096/emby"), ServerAddress.candidates("http://h:8096"))
        assertEquals(listOf("https://h", "https://h/emby"), ServerAddress.candidates("https://h/"))
        assertEquals(listOf("http://h:8096/emby"), ServerAddress.candidates("http://h:8096/emby/"))
    }

    @Test
    fun garbageIsRejectedWithChineseText() {
        assertEquals(
            "请输入服务器地址",
            assertThrows(EmbyException::class.java) { ServerAddress.normalize("   ") }.message,
        )
        assertEquals(
            "服务器地址只支持 http 或 https",
            assertThrows(EmbyException::class.java) { ServerAddress.normalize("ftp://host") }.message,
        )
        val message = assertThrows(EmbyException::class.java) { ServerAddress.normalize("http://") }.message
        assertTrue(message!!.contains("这不是有效的 Emby 服务器地址"))
    }

    /**
     * A bare host is usually a public reverse proxy on 443, so https is probed first; the LAN pair
     * (http:8096) stays in the chain as candidate 3/4.
     */
    @Test
    fun bareHostProbesHttpsFirst() {
        assertEquals(
            listOf(
                "https://media.example.com",
                "https://media.example.com/emby",
                "http://media.example.com:8096",
                "http://media.example.com:8096/emby",
            ),
            ServerAddress.probeCandidates("media.example.com"),
        )
        assertEquals(
            listOf(
                "https://192.168.1.12",
                "https://192.168.1.12/emby",
                "http://192.168.1.12:8096",
                "http://192.168.1.12:8096/emby",
            ),
            ServerAddress.probeCandidates("  192.168.1.12  "),
        )
        // Bare host that already spells the prefix: no duplicated /emby on the http side.
        assertEquals(
            listOf("https://host/emby", "http://host:8096/emby"),
            ServerAddress.probeCandidates("host/emby"),
        )
    }

    /** Anything the user actually spelled out is probed as-is: no scheme switching, no extra requests. */
    @Test
    fun explicitSchemeOrPortIsNeverCrossTried() {
        assertEquals(
            listOf("http://192.168.1.10:8096", "http://192.168.1.10:8096/emby"),
            ServerAddress.probeCandidates("http://192.168.1.10:8096"),
        )
        assertEquals(
            listOf("https://host", "https://host/emby"),
            ServerAddress.probeCandidates("https://host"),
        )
        assertEquals(
            listOf("https://media.example.com:8443/emby"),
            ServerAddress.probeCandidates("https://media.example.com:8443/emby"),
        )
        // A port without a scheme is still an explicit choice.
        assertEquals(
            listOf("http://host:9000", "http://host:9000/emby"),
            ServerAddress.probeCandidates("host:9000"),
        )
    }
}
