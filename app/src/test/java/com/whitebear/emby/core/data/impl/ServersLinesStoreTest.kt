package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.MAIN_LINE
import com.whitebear.emby.core.data.ServerLine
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
 * D1 的持久化闭环：备用线路的新增/删除/上下移、切线路后的会话端点、以及"重新登录不能把线路弄丢"。
 */
class ServersLinesStoreTest {

    private val disk = InMemoryPreferencesDataStore()

    private val session = Session(
        serverUrl = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        token = "mock-token-123",
        userId = "u1",
        userName = "白熊",
        serverName = "WhiteBear Mock Emby",
        serverVersion = "4.8.0.0",
        deviceId = "",
    )

    private fun line(host: String = "192.168.1.13", alias: String = "家里") =
        ServerLine(alias = alias, host = host, port = 8096, path = "emby")

    @Test
    fun anAddedLineIsPersistedAndSurvivesARestart() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)

        assertTrue(store.addLine(session.apiBase, line()))

        val saved = store.servers.value.single().lines.single()
        assertEquals("家里", saved.alias)
        assertEquals("http://192.168.1.13:8096/emby", saved.endpoint())
        val reopened = SessionStoreImpl(disk).servers.value.single()
        assertEquals(1, reopened.lines.size)
        assertEquals("http://192.168.1.13:8096/emby", reopened.lines.single().endpoint())
        assertEquals("新装的线路默认是主线路在用", MAIN_LINE, reopened.activeLine)
    }

    @Test
    fun aLineWithoutAHostIsRefused() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)

        assertFalse(store.addLine(session.apiBase, ServerLine(alias = "空", host = "  ")))
        assertFalse("未知服务器也不能加线路", store.addLine("https://nowhere.example/emby", line()))
        assertTrue(store.servers.value.single().lines.isEmpty())
    }

    @Test
    fun linesCanBeRemovedAndBadIndexesAreRefused() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line("192.168.1.13"))
        store.addLine(session.apiBase, line("192.168.1.14"))

        assertFalse(store.removeLine(session.apiBase, 5))
        assertTrue(store.removeLine(session.apiBase, 0))

        val left = store.servers.value.single().lines.single()
        assertEquals("http://192.168.1.14:8096/emby", left.endpoint())
    }

    @Test
    fun movingALineKeepsTheActiveLineOnTheSameEndpoint() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line("192.168.1.13", "A"))
        store.addLine(session.apiBase, line("192.168.1.14", "B"))
        assertTrue(store.switchToLine(session.apiBase, 0, "http://192.168.1.13:8096/emby"))
        assertEquals(0, store.servers.value.single().activeLine)

        assertTrue(store.moveLine(session.apiBase, 0, 1))

        val moved = store.servers.value.single()
        assertEquals(listOf("B", "A"), moved.lines.map { it.alias })
        assertEquals("A 被挪到 #2，active 也要跟着走", 1, moved.activeLine)
        assertFalse("越界的移动必须被拒绝", store.moveLine(session.apiBase, 1, 1))
    }

    @Test
    fun removingTheActiveLineFallsBackToTheMainLine() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line("192.168.1.13"))
        store.addLine(session.apiBase, line("192.168.1.14"))
        assertTrue(store.switchToLine(session.apiBase, 1, "http://192.168.1.14:8096/emby"))

        assertTrue(store.removeLine(session.apiBase, 1))

        assertEquals("删掉正在用的线路 = 回主线路", MAIN_LINE, store.servers.value.single().activeLine)
        // 当前这次会话仍停在原端点上（它已经建好了），下一次切换才回主线路
        assertTrue(store.switchTo(session.apiBase))
        assertEquals(session.apiBase, store.session.value?.apiBase)
    }

    @Test
    fun switchingToALineConnectsOnTheEndpointThatAnswered() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, ServerLine(alias = "无路径", host = "192.168.1.13", port = 8096, path = ""))

        // 测速发现只有 /emby 答话，于是把那个端点记下来
        assertTrue(store.switchToLine(session.apiBase, 0, "http://192.168.1.13:8096/emby"))

        val restored = store.session.value
        assertNotNull(restored)
        assertEquals("http://192.168.1.13:8096/emby", restored!!.apiBase)
        assertEquals(session.token, restored.token)
        assertEquals(session.userId, restored.userId)

        val reopened = SessionStoreImpl(disk)
        assertEquals("落盘后仍是这条线路", "http://192.168.1.13:8096/emby", reopened.session.value?.apiBase)
        assertEquals(0, reopened.servers.value.single().activeLine)
        assertEquals(
            "测出来的端点要记住",
            "http://192.168.1.13:8096/emby",
            reopened.servers.value.single().lines.single().settledApiBase,
        )
    }

    @Test
    fun switchingBackToAServerUsesTheRememberedLine() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line("192.168.1.13"))
        store.switchToLine(session.apiBase, 0, "http://192.168.1.13:8096/emby")
        store.clear()
        assertNull(store.session.value)

        assertTrue(store.switchTo(session.apiBase))

        assertEquals("切回来还是上次那条线路", "http://192.168.1.13:8096/emby", store.session.value?.apiBase)
    }

    @Test
    fun switchingToAnUnknownLineIsRefused() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)

        assertFalse(store.switchToLine(session.apiBase, 3, ""))
        assertFalse("未知服务器", store.switchToLine("https://nowhere.example/emby", MAIN_LINE, ""))
        assertEquals(session.apiBase, store.session.value?.apiBase)
    }

    @Test
    fun aFreshLoginKeepsTheLinesAndThePassword() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line())
        store.rememberPassword(session.apiBase, "123456")

        // 重新登录（同一个地址、同一个 apiBase）
        store.save(session.copy(token = "tok-2", userName = "白熊"))

        val record = store.servers.value.single()
        assertEquals("登录不能把备用线路弄丢", 1, record.lines.size)
        assertEquals("口令也要留着，静默重登靠它", "123456", record.password)
        assertEquals("tok-2", record.token)
        assertEquals(
            "重新登录落在主线路",
            MAIN_LINE,
            record.activeLine,
        )
    }

    @Test
    fun thePasswordIsFoundThroughTheActiveLineAsWell() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)
        store.addLine(session.apiBase, line("192.168.1.13"))
        store.rememberPassword(session.apiBase, "123456")

        assertEquals("123456", store.password(session.apiBase))
        assertEquals(
            "会话停在备用线路上时，也要能找到这台服务器的口令",
            "123456",
            store.password("http://192.168.1.13:8096/emby"),
        )
        assertNull(store.password("https://nowhere.example/emby"))
    }

    @Test
    fun aSingleLineInstallBehavesExactlyLikeBefore() = runBlocking {
        val store = SessionStoreImpl(disk)
        store.save(session)

        val record = store.servers.value.single()
        assertTrue(record.lines.isEmpty())
        assertEquals(MAIN_LINE, record.activeLine)
        assertNull("没登过就没有口令", store.password(session.apiBase))

        store.clear()
        assertTrue(store.switchTo(session.apiBase))
        assertEquals("单线路切换仍然是主线路直连", session.apiBase, store.session.value?.apiBase)
    }
}
