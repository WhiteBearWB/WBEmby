package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.support.InMemorySessionStore
import com.whitebear.emby.support.MockEmby
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Real HTTP against the mock Emby server: prefix probing and login.
 * Pure address normalisation lives in [ServerAddressTest] so it runs without any server.
 */
class ProbeLoginTest {

    @Before
    fun setUp() {
        MockEmby.requireRunning()
    }

    @Test
    fun probeResolvesRootPrefix() = runBlocking {
        val repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        val info = repository.probeServer("127.0.0.1:8096")
        assertEquals("WhiteBear Mock Emby", info.serverName)
        assertEquals("4.8.0.0", info.version)
        assertNotNull(info.id)
    }

    @Test
    fun probeResolvesEmbyPrefix() = runBlocking {
        val repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        val info = repository.probeServer("  http://127.0.0.1:8096/emby/  ")
        assertEquals("WhiteBear Mock Emby", info.serverName)
    }

    @Test
    fun loginReusesTheProbedPrefixForEveryLaterCall() = runBlocking {
        val repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        repository.probeServer("http://127.0.0.1:8096/emby")

        val session = repository.login("http://127.0.0.1:8096/emby", MockEmby.USER, MockEmby.PASSWORD)

        assertEquals("http://127.0.0.1:8096/emby", session.apiBase)
        assertEquals(MockEmby.TOKEN, session.token)
        assertEquals("u1", session.userId)
        assertEquals("WhiteBear Mock Emby", session.serverName)
        assertEquals("4.8.0.0", session.serverVersion)
        assertTrue(session.deviceId.isNotBlank())
        // Every endpoint built on top of that prefix answers.
        assertEquals(3, repository.views().size)
    }

    @Test
    fun loginPersistsTheSessionInTheStore() = runBlocking {
        val store = InMemorySessionStore()
        val repository = EmbyRepositoryImpl(null, store)
        val session = repository.login("127.0.0.1:8096", MockEmby.USER, MockEmby.PASSWORD)

        assertEquals(session, store.session.value)
    }

    @Test
    fun wrongPasswordIsReportedInChinese() {
        val store = InMemorySessionStore()
        val repository = EmbyRepositoryImpl(null, store)
        val error = assertThrows(EmbyException::class.java) {
            runBlocking { repository.login("127.0.0.1:8096", MockEmby.USER, "wrong-password") }
        }
        assertEquals("用户名或密码错误 / 登录已过期", error.message)
        assertEquals(401, error.statusCode)
        assertEquals(null, store.session.value)
    }

    @Test
    fun deadPortIsReportedAsInvalidServer() {
        val repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        val error = assertThrows(EmbyException::class.java) {
            runBlocking { repository.probeServer("127.0.0.1:1") }
        }
        assertEquals("这不是有效的 Emby 服务器地址（未找到 System/Info/Public）", error.message)
    }
}
