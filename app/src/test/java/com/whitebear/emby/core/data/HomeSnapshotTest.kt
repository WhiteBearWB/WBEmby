package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.ItemDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 首页快照（C1）的**盘上契约**。
 *
 * 快照决定冷启动首帧是"上一进程的首页"还是"骨架行"，所以它必须：
 *  - 原样往返（行、库、继续观看、最新添加一条不少，库内容行还要能回连到那个库）；
 *  - 坏掉 / 版本不对 / 超大时整份丢弃（宁可闪骨架，也不画半份数据）；
 *  - 目录里不留临时文件（半截文件被当成快照读回来，首页就只剩一半内容）。
 */
class HomeSnapshotTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun library(id: String, name: String = "库" + id): ItemDto =
        ItemDto(id = id, name = name, type = "CollectionFolder")

    private fun movie(id: String): ItemDto = ItemDto(id = id, name = "片" + id, type = "Movie")

    @Test
    fun snapshotRoundTripsEveryRow() {
        val libraries = listOf(library("a"), library("b"))
        val resume = listOf(movie("r1"))
        val latest = listOf(movie("l1"), movie("l2"))
        val rows = listOf(library("a") to listOf(movie("m1")), library("b") to listOf(movie("m2")))
        val snapshot = homeSnapshotOf(libraries, resume, latest, rows)

        val bytes = encodeHomeSnapshot(snapshot)
        assertNotNull(bytes)
        val decoded = decodeHomeSnapshot(bytes!!)

        assertEquals(snapshot, decoded)
        assertEquals(libraries, decoded!!.libraries)
        assertEquals(resume, decoded.resume)
        assertEquals(latest, decoded.latest)
        // 库内容行按库 id 回连：行模型要的是"库 + 内容"成对，回连不上就等于行丢了。
        assertEquals(rows, libraryRowsOf(decoded))
    }

    @Test
    fun emptyLibraryRowsAreNotPersisted() {
        val snapshot = homeSnapshotOf(
            libraries = listOf(library("a")),
            resume = emptyList(),
            latest = emptyList(),
            libraryRows = listOf(library("a") to emptyList()),
        )
        assertEquals(0, snapshot.rows.size)
    }

    @Test
    fun ownerIsPersistedAndDistinguishesAccounts() {
        val mine = homeSnapshotOf(
            libraries = listOf(library("a")),
            resume = emptyList(),
            latest = listOf(movie("l1")),
            libraryRows = emptyList(),
            owner = homeSnapshotOwner(
                Session(serverUrl = "http://h:8096", apiBase = "http://h:8096/emby", token = "t1", userId = "u1", userName = "甲"),
            ),
        )
        val decoded = decodeHomeSnapshot(encodeHomeSnapshot(mine)!!)
        assertEquals(mine, decoded)
        assertEquals("http://h:8096/emby|u1", decoded!!.owner)

        // 另一个账号（同服务器）与另一台服务器都不认这一份。
        val otherUser = homeSnapshotOwner(
            Session(serverUrl = "http://h:8096", apiBase = "http://h:8096/emby", token = "t2", userId = "u2", userName = "乙"),
        )
        val otherServer = homeSnapshotOwner(
            Session(serverUrl = "http://x:8096", apiBase = "http://x:8096/emby", token = "t3", userId = "u1", userName = "甲"),
        )
        assertNotEquals(decoded.owner, otherUser)
        assertNotEquals(decoded.owner, otherServer)
        assertEquals("", homeSnapshotOwner(null))
    }

    @Test
    fun rowsWhoseLibraryIsGoneAreDropped() {
        // 库被删掉 / 换服务器之后，只剩内容没有库的行不能画出来：那会在首页多一行没有来源、
        // 也没有"查看全部"目标的内容。
        val snapshot = HomeSnapshot(
            libraries = listOf(library("a")),
            rows = listOf(HomeSnapshotRow("ghost", listOf(movie("m")))),
        )
        assertEquals(emptyList<Pair<ItemDto, List<ItemDto>>>(), libraryRowsOf(snapshot))
    }

    @Test
    fun oversizedSnapshotIsNeitherEncodedNorWritten() {
        val huge = HomeSnapshot(
            latest = List(400) { index -> movie("x" + index).copy(overview = "长".repeat(400)) },
        )
        assertNull(encodeHomeSnapshot(huge))
        val dir = tmp.newFolder()
        val file = homeSnapshotFile(dir)
        assertFalse(writeHomeSnapshot(file, huge))
        assertFalse(file.exists())
    }

    @Test
    fun oversizedFileOnDiskIsIgnored() {
        val file = homeSnapshotFile(tmp.newFolder())
        file.writeText("x".repeat(HOME_SNAPSHOT_MAX_BYTES + 1))
        assertNull(readHomeSnapshot(file))
    }

    @Test
    fun brokenOrForeignSnapshotIsIgnored() {
        assertNull(decodeHomeSnapshot(ByteArray(0)))
        assertNull(decodeHomeSnapshot("{\"version\":1,".encodeToByteArray()))
        // 不认识的版本不按老格式硬解：宁可用骨架。
        assertNull(decodeHomeSnapshot("{\"version\":99,\"latest\":[]}".encodeToByteArray()))
        assertFalse(homeSnapshotFile(tmp.newFolder()).exists())
        assertNull(readHomeSnapshot(homeSnapshotFile(tmp.newFolder())))
    }

    @Test
    fun writeThenReadFromDiskIsStable() {
        val dir = tmp.newFolder()
        val file = homeSnapshotFile(dir)
        assertNull(readHomeSnapshot(file))

        val first = homeSnapshotOf(
            libraries = listOf(library("a")),
            resume = listOf(movie("r1")),
            latest = listOf(movie("l1")),
            libraryRows = listOf(library("a") to listOf(movie("m1"))),
        )
        assertTrue(writeHomeSnapshot(file, first))
        assertEquals(first, readHomeSnapshot(file))

        // 覆盖写：内容变了照样写得进去，且目录里不留临时文件。
        val second = homeSnapshotOf(
            libraries = listOf(library("b")),
            resume = emptyList(),
            latest = listOf(movie("l2")),
            libraryRows = emptyList(),
        )
        assertTrue(writeHomeSnapshot(file, second))
        assertEquals(second, readHomeSnapshot(file))
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }
}
