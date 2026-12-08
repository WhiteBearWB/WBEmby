package com.whitebear.emby.core.data.impl

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.support.InMemoryPreferencesDataStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multi-server persistence on the real [SessionStoreImpl]: one record per server, newest first, with a
 * working token kept so switching back needs no re-login.
 */
class ServersStoreTest {

    private val disk = InMemoryPreferencesDataStore()

    private val serverA = Session(
        serverUrl = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        token = "mock-token-123",
        userId = "u1",
        userName = "白熊",
        serverName = "WhiteBear Mock Emby",
        serverVersion = "4.8.0.0",
        deviceId = "",
    )

    private val serverB = Session(
        serverUrl = "https://media.example.com",
        apiBase = "https://media.example.com",
        token = "tok-micu",
        userId = "u9",
        userName = "白熊二号",
        serverName = "Micu Emby",
        serverVersion = "4.9.0.0",
        deviceId = "",
    )

    @Test
    fun savingASessionAddsItToTheServerList() = runBlocking {
        val store = SessionStoreImpl(disk)
        assertTrue("新装必须没有服务器记录", store.servers.value.isEmpty())

        store.save(serverA)

        val saved = store.servers.value.single()
        assertEquals(serverA.apiBase, saved.apiBase)
        assertEquals(serverA.serverUrl, saved.address)
        assertEquals(serverA.serverName, saved.name)
        assertEquals(serverA.serverVersion, saved.version)
        assertEquals(serverA.userName, saved.userName)
        assertEquals(serverA.userId, saved.userId)
        assertEquals(serverA.token, saved.token)
        assertTrue("lastUsedAt 必须是真实时间戳", saved.lastUsedAt > 0L)
        assertTrue("设备 id 必须落到 session 里", store.session.value!!.deviceId.isNotBlank())
    }

    @Test
    fun savingTheSameServerTwiceUpsertsInsteadOfDuplicating() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverA.copy(userName = "改名了", token = "tok-2"))

        val saved = store.servers.value.single()
        assertEquals("同一个 apiBase 只能有一条记录", serverA.apiBase, saved.apiBase)
        assertEquals("改名了", saved.userName)
        assertEquals("tok-2", saved.token)
    }

    @Test
    fun serversAreKeptNewestFirst() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)

        assertEquals(listOf(serverB.apiBase, serverA.apiBase), store.servers.value.map { it.apiBase })
        assertEquals(serverB.apiBase, store.session.value?.apiBase)
    }

    @Test
    fun serversSurviveARestart() = runBlocking {
        val first = SessionStoreImpl(disk)
        first.save(serverA)
        first.save(serverB)

        val reopened = SessionStoreImpl(disk)

        assertEquals(listOf(serverB.apiBase, serverA.apiBase), reopened.servers.value.map { it.apiBase })
        assertEquals(serverB.token, reopened.servers.value.first().token)
        assertEquals(serverB.userName, reopened.servers.value.first().userName)
        assertEquals(serverB.serverName, reopened.servers.value.first().name)
    }

    @Test
    fun clearLogsOutButKeepsTheServerList() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)

        store.clear()

        assertNull(store.session.value)
        assertEquals("登出不能删服务器", 2, store.servers.value.size)
        val reopened = SessionStoreImpl(disk)
        assertNull(reopened.session.value)
        assertEquals("服务器列表必须跨登出保留", 2, reopened.servers.value.size)
    }

    @Test
    fun switchToARememberedServerRestoresItsSession() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)
        store.clear()
        assertNull(store.session.value)

        assertTrue(store.switchTo(serverA.apiBase))

        val restored = store.session.value
        assertNotNull(restored)
        assertEquals(serverA.apiBase, restored!!.apiBase)
        assertEquals(serverA.serverUrl, restored.serverUrl)
        assertEquals(serverA.token, restored.token)
        assertEquals(serverA.userId, restored.userId)
        assertEquals(serverA.userName, restored.userName)
        assertEquals(serverA.serverName, restored.serverName)
        assertEquals(store.deviceId(), restored.deviceId)
        assertEquals("切换结果必须落盘", serverA.apiBase, SessionStoreImpl(disk).session.value?.apiBase)
    }

    @Test
    fun switchToAServerWithoutATokenFails() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB.copy(token = "", userId = ""))
        store.clear()

        assertFalse("没有 token 必须返回 false", store.switchTo(serverB.apiBase))
        assertNull("没有 token 不能伪造登录态", store.session.value)
        assertNotNull("失败不能删掉服务器记录", store.servers.value.firstOrNull { it.apiBase == serverB.apiBase })
    }

    @Test
    fun switchToAServerWithoutAUserIdFails() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverB.copy(userId = "")) // 残缺记录：有 token，没有 userId
        store.save(serverA)
        store.clear()
        assertTrue(store.switchTo(serverA.apiBase))

        assertFalse("userId 为空必须返回 false", store.switchTo(serverB.apiBase))

        assertEquals("失败的切换不能动当前登录", serverA.apiBase, store.session.value?.apiBase)
        assertEquals(serverA.userId, store.session.value?.userId)
        assertEquals(serverA.token, store.session.value?.token)
        assertNotNull("失败不能删掉服务器记录", store.servers.value.firstOrNull { it.apiBase == serverB.apiBase })
    }

    @Test
    fun switchToAnUnknownServerFails() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)

        assertFalse(store.switchTo("https://nowhere.example/emby"))
        assertEquals("失败的切换不能动当前登录", serverA.apiBase, store.session.value?.apiBase)
    }

    @Test
    fun switchToMarksTheChosenServerAsMostRecent() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)
        assertEquals(serverB.apiBase, store.servers.value.first().apiBase)

        assertTrue(store.switchTo(serverA.apiBase))

        assertEquals(serverA.apiBase, store.servers.value.first().apiBase)
        assertEquals("最近使用顺序必须落盘", serverA.apiBase, SessionStoreImpl(disk).servers.value.first().apiBase)
    }

    @Test
    fun forgetKeepsTheCurrentLoginWhenItIsAnotherServer() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)

        store.forget(serverA.apiBase)

        assertEquals(listOf(serverB.apiBase), store.servers.value.map { it.apiBase })
        assertEquals("删掉别的服务器不能把当前登录踢掉", serverB.apiBase, store.session.value?.apiBase)
        assertEquals("删除必须落盘", 1, SessionStoreImpl(disk).servers.value.size)
    }

    @Test
    fun forgettingTheCurrentServerLogsOut() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)
        store.save(serverB)

        store.forget(serverB.apiBase)

        assertNull("删掉当前服务器等于登出", store.session.value)
        assertEquals(listOf(serverA.apiBase), store.servers.value.map { it.apiBase })
        assertNull(SessionStoreImpl(disk).session.value)
    }

    @Test
    fun forgettingAnUnknownServerChangesNothing() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(serverA)

        store.forget("https://nowhere.example/emby")

        assertEquals(1, store.servers.value.size)
        assertEquals(serverA.apiBase, store.session.value?.apiBase)
    }

    @Test
    fun legacySingleSessionIsMigratedIntoAServerRecord() = runBlocking {
        // A file written before the multi-server upgrade: only the single-session keys exist.
        disk.edit { prefs ->
            prefs[stringPreferencesKey(StoreCodec.SERVER_URL)] = serverA.serverUrl
            prefs[stringPreferencesKey(StoreCodec.API_BASE)] = serverA.apiBase
            prefs[stringPreferencesKey(StoreCodec.TOKEN)] = serverA.token
            prefs[stringPreferencesKey(StoreCodec.USER_ID)] = serverA.userId
            prefs[stringPreferencesKey(StoreCodec.USER_NAME)] = serverA.userName
            prefs[stringPreferencesKey(StoreCodec.SERVER_NAME)] = serverA.serverName
            prefs[stringPreferencesKey(StoreCodec.SERVER_VERSION)] = serverA.serverVersion
        }

        val store = SessionStoreImpl(disk)

        assertEquals("旧数据仍须保持登录态", serverA.apiBase, store.session.value?.apiBase)
        val migrated = store.servers.value.single()
        assertEquals(serverA.apiBase, migrated.apiBase)
        assertEquals(serverA.serverUrl, migrated.address)
        assertEquals(serverA.token, migrated.token)
        assertEquals(serverA.userId, migrated.userId)
        assertEquals(serverA.userName, migrated.userName)
        assertEquals(serverA.serverName, migrated.name)
        assertEquals(serverA.serverVersion, migrated.version)
        assertEquals("迁移结果必须落盘", 1, SessionStoreImpl(disk).servers.value.size)
    }
}
