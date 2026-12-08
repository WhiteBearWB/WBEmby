package com.whitebear.emby.ui.screens.home

import com.whitebear.emby.core.model.ItemDto
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页行模型与取证行的**契约**。
 *
 * 真机上的毫秒数只有跑起来才有，但"行按什么顺序排、空行要不要生成、key 唯不唯一、命中缓存时
 * 行模型会不会白重建一次"这些不依赖设备的部分必须在这里钉住：首页的懒加载（LazyColumn + items）
 * 和焦点锚点（行 key → 行下标）都直接建立在这个模型上，它一变形，掉帧修复就会退回去。
 */
class HomeRowsTest {

    private fun library(id: String, name: String = "库" + id): ItemDto =
        ItemDto(id = id, name = name, type = "CollectionFolder")

    private fun movie(id: String): ItemDto = ItemDto(id = id, name = "片" + id, type = "Movie")

    @Test
    fun rowsFollowTheHomeOrderAfterBackNavigation() {
        val rows = buildHomeRows(
            libraries = listOf(library("a"), library("b")),
            resume = listOf(movie("r1")),
            latest = listOf(movie("l1")),
            libraryRows = listOf(library("a") to listOf(movie("m1")), library("b") to listOf(movie("m2"))),
        )

        assertEquals(
            listOf(
                ROW_KEY_LIBRARIES,
                ROW_KEY_RESUME,
                ROW_KEY_LATEST,
                libraryRowKeyOf("a"),
                libraryRowKeyOf("b"),
            ),
            rows.map { it.key },
        )
        assertEquals(
            listOf(
                HomeRowKind.LIBRARIES,
                HomeRowKind.RESUME,
                HomeRowKind.LATEST,
                HomeRowKind.LIBRARY_CONTENT,
                HomeRowKind.LIBRARY_CONTENT,
            ),
            rows.map { it.kind },
        )
    }

    @Test
    fun emptyRowsAreNotEmittedAtAll() {
        // 空行留在列表里就会白占一个懒加载槽位：组合出一个只有标题的 MediaRow，什么也不显示。
        val rows = buildHomeRows(
            libraries = emptyList(),
            resume = emptyList(),
            latest = emptyList(),
            libraryRows = listOf(library("a") to emptyList(), library("b") to listOf(movie("m1"))),
        )

        assertEquals(listOf(libraryRowKeyOf("b")), rows.map { it.key })
        assertTrue(rows.none { it.items.isEmpty() })
    }

    @Test
    fun libraryContentRowsCarryTheirLibrarySoSeeAllStillWorks() {
        val movies = library("m", "电影")
        val rows = buildHomeRows(
            libraries = listOf(movies),
            resume = emptyList(),
            latest = emptyList(),
            libraryRows = listOf(movies to listOf(movie("m1"))),
        )

        val contentRow = rows.first { it.kind == HomeRowKind.LIBRARY_CONTENT }
        assertEquals("电影", contentRow.title)
        assertEquals(movies, contentRow.source)
    }

    @Test
    fun duplicateLibraryIdsStillProduceUniqueKeys() {
        // LazyColumn 遇到重复 item key 会直接抛异常；服务器给重复视图时不能把整页弄崩。
        val dup = library("same")
        val rows = buildHomeRows(
            libraries = listOf(dup),
            resume = emptyList(),
            latest = emptyList(),
            libraryRows = listOf(dup to listOf(movie("m1")), dup to listOf(movie("m2"))),
        )

        assertEquals(rows.size, rows.map { it.key }.toSet().size)
        assertEquals(libraryRowKeyOf("same"), rows[1].key)
        assertNotEquals(rows[1].key, rows[2].key)
    }

    @Test
    fun theAnchorRowCanBeFoundWithoutWalkingTheComposition() {
        // 焦点接回靠"行 key → 行下标"一次 indexOf：找不到就退回第一张库卡，绝不无限重试。
        val rows = buildHomeRows(
            libraries = listOf(library("a")),
            resume = emptyList(),
            latest = emptyList(),
            libraryRows = listOf(library("a") to listOf(movie("m1"))),
        )

        assertEquals(0, rows.indexOfFirst { it.key == ROW_KEY_LIBRARIES })
        assertEquals(1, rows.indexOfFirst { it.key == libraryRowKeyOf("a") })
        assertEquals(-1, rows.indexOfFirst { it.key == libraryRowKeyOf("gone") })
    }

    @Test
    fun cachedDataProducesAnEqualRowListSoTheStateIsNotRewritten() {
        // pop 命中的是 HomeCache：同一批数据必须算出"相等"的行模型，
        // 否则后台刷新会把 libraryRows 换成一个新实例，再白重组一次整个滚动区。
        val libraries = listOf(library("a"), library("b"))
        val resume = listOf(movie("r1"))
        val latest = listOf(movie("l1"))
        val libraryRows = listOf(library("a") to listOf(movie("m1")))

        assertEquals(
            buildHomeRows(libraries, resume, latest, libraryRows),
            buildHomeRows(
                libraries.toList(),
                resume.toList(),
                latest.toList(),
                libraryRows.toList(),
            ),
        )
    }

    @Test
    fun traceLineMatchesTheAgreedLogLine() {
        assertEquals(
            "主页重组取证：条目=18 行=3 组合=42ms 数据=0ms 图片请求=18",
            homeTraceLine(items = 18, rows = 3, composeMs = 42L, dataMs = 0L, images = 18),
        )
    }

    @Test
    fun firstScreenTakesOnlyTheVisibleRowsAndTheRestKeepsServerOrder() {
        // 首屏只预取 3 个库：真机上 12 个库串行请求是 6860ms 的来源，第一批必须短。
        val libraries = (1..12).map { library("$it") }
        val (first, rest) = splitLibraryFetch(libraries)

        assertEquals(3, HOME_FIRST_SCREEN_LIBRARY_ROWS)
        assertEquals(listOf("1", "2", "3"), first.map { it.id })
        assertEquals((4..12).map { "$it" }, rest.map { it.id })
        // 两段拼回来就是原列表：切分不能丢库、不能换序。
        assertEquals(libraries, first + rest)
    }

    @Test
    fun splitLibraryFetchClampsToTheListSize() {
        // 库比首屏预算少时，全部进首批、其余为空（调用方不必自己判空）。
        val two = (1..2).map { library("$it") }
        assertEquals(two to emptyList<ItemDto>(), splitLibraryFetch(two))
        assertEquals(emptyList<ItemDto>() to emptyList<ItemDto>(), splitLibraryFetch(emptyList()))
        // 0 是合法入参：全进"其余"，首批为空。
        assertEquals(emptyList<ItemDto>() to two, splitLibraryFetch(two, firstScreen = 0))
        // 越界按列表长度收口，不抛越界异常。
        assertEquals(two to emptyList<ItemDto>(), splitLibraryFetch(two, firstScreen = 99))
    }

    @Test
    fun mapLimitedKeepsInputOrderAndNeverExceedsTheCap() = runTest {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val items = (1..10).toList()

        val result = mapLimited(items, concurrency = 4) { value ->
            val now = active.incrementAndGet()
            peak.updateAndGet { previous -> maxOf(previous, now) }
            delay(10)
            active.decrementAndGet()
            value * 2
        }

        // 顺序契约：slots 按下标回填，12 个库的返回顺序与请求顺序一致（见 buildHomeRows 的行顺序）。
        assertEquals(items.map { it * 2 }, result)
        assertEquals(4, HOME_ROW_FETCH_CONCURRENCY)
        assertTrue("峰值并发不该超过 4，实际=" + peak.get(), peak.get() <= 4)
        // 真的并发了：串行实现的峰值只会是 1，那就等于没改。
        assertTrue("应当真的并发（峰值=" + peak.get() + "）", peak.get() > 1)
    }

    @Test
    fun mapLimitedDegeneratesCleanlyOnEmptyInput() = runTest {
        val calls = AtomicInteger(0)
        val result = mapLimited(emptyList<Int>()) { calls.incrementAndGet() }
        assertEquals(emptyList<Int>(), result)
        assertEquals(0, calls.get())
    }

    @Test
    fun dataTraceLineCarriesThreadAndConcurrencyEvidence() {
        // 这一行是"6860ms 到底跑在哪条线程"的唯一证据来源，字段顺序同样是契约。
        val line = homeDataTraceLine(
            thread = "DefaultDispatcher-worker-3→main",
            concurrency = 4,
            firstScreenMs = 820L,
            restMs = 1740L,
            libraries = 12,
            rows = 12,
        )
        assertEquals(
            "主页数据取证（线程=DefaultDispatcher-worker-3→main 并发=4 首屏行重建=820ms 其余行=1740ms 库=12 行=12）",
            line,
        )
    }

    @Test
    fun refreshTraceLineSaysWhetherTheStateWasRewritten() {
        // pop 命中缓存时"内容未变，不重写"就是零重组那一帧的直接证据。
        assertEquals(
            "主页数据取证（线程=DefaultDispatcher-worker-1→main 并发=4 行重建=560ms 写状态=0ms 库=12 行=12 内容未变，不重写）",
            homeRefreshTraceLine(
                thread = "DefaultDispatcher-worker-1→main",
                concurrency = 4,
                rebuildMs = 560L,
                writeMs = 0L,
                libraries = 12,
                rows = 12,
                rewritten = false,
            ),
        )
        assertTrue(
            homeRefreshTraceLine("t", 4, 1L, 0L, 1, 1, rewritten = true).endsWith(" 已重写）"),
        )
    }

    @Test
    fun traceLineKeepsTheFieldOrderForManualComparison() {
        // 手动对日志时字段顺序就是契约：条目 → 行 → 组合 → 数据 → 图片请求。
        val line = homeTraceLine(items = 1, rows = 2, composeMs = 3L, dataMs = 4L, images = 5)
        assertTrue(line.startsWith("主页重组取证："))
        assertTrue(line.indexOf("条目=") < line.indexOf("行="))
        assertTrue(line.indexOf("行=") < line.indexOf("组合"))
        assertTrue(line.indexOf("组合") < line.indexOf("数据"))
        assertTrue(line.indexOf("数据") < line.indexOf("图片请求"))
    }

    // ---- 首屏初始滚动：媒体库行卡顶落在屏高百分之几 ----

    /**
     * 1080p / 240dpi（屏高 720dp）：顶栏 72dp=108px、滚动视口 648dp=972px、顶部留白 18%=175px、
     * 库卡行行内上沿 22dp=33px。目标 14% 屏高 = 151px，所以初始滚动量 = 108+175+33-151 ≈ 165px。
     */
    @Test
    fun initialScrollPutsTheLibraryRowAtTheAgreedShareOfTheScreen() {
        val offset = homeInitialScrollPx(
            topBarPx = 108,
            viewportPx = 972,
            edgeInsetPx = 175,
            libraryRowTopInsetPx = 33,
        )
        assertEquals(165, offset)
        // 反过来验证：卡顶 = 顶栏 + 留白 + 行内上沿 - 滚动量 = 151px = 1080px 的 14%。
        assertEquals(
            14,
            homeLibraryTopPercent(
                offsetPx = offset,
                topBarPx = 108,
                viewportPx = 972,
                edgeInsetPx = 175,
                libraryRowTopInsetPx = 33,
            ),
        )
    }

    /**
     * 滚动量不许超过顶部留白，否则媒体库行会被推出视口上沿、被裁掉一截。
     *
     * 540dp 高的屏（1080p/320dpi）就是这种情况：顶栏 144px + 行内上沿 44px 已经逼近 14% 屏高
     * （151px），算出来的 205px 大于留白 168px，只能夹到 168px——落地在 17%，是这块屏幕的物理下限。
     */
    @Test
    fun initialScrollNeverEatsMoreThanTheTopSpacer() {
        val offset = homeInitialScrollPx(
            topBarPx = 144,
            viewportPx = 936,
            edgeInsetPx = 168,
            libraryRowTopInsetPx = 44,
        )
        assertEquals(168, offset)
        assertEquals(
            17,
            homeLibraryTopPercent(
                offsetPx = offset,
                topBarPx = 144,
                viewportPx = 936,
                edgeInsetPx = 168,
                libraryRowTopInsetPx = 44,
            ),
        )
    }

    /** 永远不会滚出内容：算出来是负数（这块屏幕放不到那么高）就落 0，等于"从顶部开始"。 */
    @Test
    fun initialScrollNeverGoesNegative() {
        assertEquals(
            0,
            homeInitialScrollPx(
                topBarPx = 0,
                viewportPx = 1000,
                edgeInsetPx = 10,
                libraryRowTopInsetPx = 0,
            ),
        )
    }

    /**
     * 首页快照取证行格式是契约：命中与否、行数、渲染来源（快照/骨架）必须能在日志里直接读出来，
     * 否则"冷启动到底是画了快照还是闪了骨架"这件事就无从确认。
     */
    @Test
    fun snapshotLineMatchesTheAgreedLogLine() {
        assertEquals(
            "首页快照：命中 行=7 渲染=快照 条目=52 读盘=12ms 体积=48321B",
            homeSnapshotLine(
                hit = true,
                rows = 7,
                renderedFromSnapshot = true,
                items = 52,
                diskMs = 12L,
                bytes = 48321,
            ),
        )
        assertEquals(
            "首页快照：未命中 行=0 渲染=骨架 条目=0 读盘=-1ms 体积=0B",
            homeSnapshotLine(
                hit = false,
                rows = 0,
                renderedFromSnapshot = false,
                items = 0,
                diskMs = -1L,
                bytes = 0,
            ),
        )
    }

    /** 取证行格式是契约：offset / 顶部留白 / 百分比三个数字都能直接从日志读出来。 */
    @Test
    fun initialScrollLineMatchesTheAgreedLogLine() {
        assertEquals(
            "首页初始滚动：offset=165px（顶部留白=175px，媒体库行顶≈14%屏高） 屏高=1080px 顶栏=108px 行内上沿=33px",
            homeInitialScrollLine(
                offsetPx = 165,
                topBarPx = 108,
                viewportPx = 972,
                edgeInsetPx = 175,
                libraryRowTopInsetPx = 33,
            ),
        )
    }
}
