package com.whitebear.emby.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D1 的纯逻辑：线路端点、摘要、测速结论与日志格式。
 *
 * 这里不碰网络：`LinePing` 只负责"测多少毫秒"，"哪个最快 / 日志怎么写"必须能离线断言。
 */
class ServerLinesTest {

    private fun server(lines: List<ServerLine> = emptyList(), activeLine: Int = MAIN_LINE) = SavedServer(
        address = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        name = "WhiteBear Mock Emby",
        lines = lines,
        activeLine = activeLine,
    )

    private val lanLine = ServerLine(alias = "家里", host = "192.168.1.13", port = 8096, path = "emby")
    private val wanLine = ServerLine(alias = "公网", scheme = "https", host = "media.example.com", port = 443)

    @Test
    fun aServerWithoutLinesHasExactlyTheMainLine() {
        val targets = server().lineTargets()

        assertEquals(1, targets.size)
        assertEquals(MAIN_LINE, targets[0].index)
        assertEquals("主", targets[0].label)
        assertEquals("http://192.168.1.12:8096/emby", targets[0].apiBase)
        assertTrue("主线路的端点已经解析过，不该再猜前缀", targets[0].fallbacks.isEmpty())
        assertEquals("仅主线路", server().lineSummary())
    }

    @Test
    fun backupLinesFollowTheMainLineInOrder() {
        val saved = server(listOf(lanLine, wanLine))
        val targets = saved.lineTargets()

        assertEquals(listOf(MAIN_LINE, 0, 1), targets.map { it.index })
        assertEquals("http://192.168.1.13:8096/emby", targets[1].apiBase)
        assertEquals("https://media.example.com:443", targets[2].apiBase)
        assertEquals(
            "没写路径的线路要把经典 /emby 也试一遍",
            listOf("https://media.example.com:443/emby"),
            targets[2].fallbacks,
        )
        assertEquals("主线路 + 2 条备用", saved.lineSummary())
    }

    @Test
    fun aMeasuredEndpointWinsOverTheTypedOne() {
        val settled = lanLine.copy(settledApiBase = "http://192.168.1.13:8096/emby")
        assertEquals("http://192.168.1.13:8096/emby", settled.apiBase())
        // 测过之后不再是"没路径"，也就不会再猜 /emby
        assertTrue(server(listOf(settled)).lineTargets()[1].fallbacks.isEmpty())
    }

    @Test
    fun anEndpointIsBuiltFromThePartsTheUserTyped() {
        assertEquals("http://192.168.1.13:8096/emby", lanLine.endpoint())
        assertEquals("https://media.example.com:443", wanLine.endpoint())
        // 端口留空 = 不写端口（反代监听 443/80 时不该硬塞 8096）
        assertEquals("https://media.example.com", wanLine.copy(port = 0).endpoint())
        assertEquals("http://192.168.1.13:8096", lanLine.copy(path = "").endpoint())
        assertFalse(ServerLine(host = "  ").usable())
        assertTrue(lanLine.usable())
    }

    @Test
    fun aServerKnowsEveryEndpointItCanBeReachedOn() {
        val saved = server(listOf(lanLine, wanLine))

        assertTrue(saved.usesEndpoint("http://192.168.1.12:8096/emby"))
        assertTrue("备用线路上也算这台服务器在用", saved.usesEndpoint("http://192.168.1.13:8096/emby/"))
        assertFalse(saved.usesEndpoint("http://192.168.1.99:8096/emby"))
        assertFalse(saved.usesEndpoint(null))
        assertFalse(saved.usesEndpoint(""))

        assertEquals(
            listOf("http://192.168.1.12:8096/emby", "http://192.168.1.13:8096/emby", "https://media.example.com:443"),
            saved.endpoints(),
        )
    }

    @Test
    fun theFastestAnsweringLineWinsAndTiesKeepTheHigherLine() {
        val rtvs = listOf(
            LineRtt(MAIN_LINE, ok = true, rttMs = 40),
            LineRtt(0, ok = true, rttMs = 12),
            LineRtt(1, ok = false),
        )

        assertEquals(0, fastestLine(rtvs)?.index)
        // 同毫秒不抖动：先出现的那条赢
        assertEquals(MAIN_LINE, fastestLine(listOf(LineRtt(MAIN_LINE, true, 9), LineRtt(0, true, 9)))?.index)
        assertNull("全都不通时没有「最快线路」", fastestLine(listOf(LineRtt(MAIN_LINE, false), LineRtt(0, false))))
    }

    @Test
    fun theSpeedLogCarriesEveryLineAndTheWinner() {
        val rtvs = listOf(
            LineRtt(MAIN_LINE, ok = true, rttMs = 12),
            LineRtt(0, ok = true, rttMs = 45),
            LineRtt(1, ok = false),
        )

        assertEquals(
            "服务器测速：name=WhiteBear Mock Emby 主=12ms 备1=45ms 备2=超时 最优=主(12ms)",
            speedLog("WhiteBear Mock Emby", rtvs),
        )
        assertEquals("服务器测速：name=(未命名) 主=超时 最优=无", speedLog("", listOf(LineRtt(MAIN_LINE, false))))
    }

    @Test
    fun theSwitchLogSaysWhichLineWasUsed() {
        assertEquals("切换：切换到服务器 Mock 线路=主", lineSwitchLog("Mock", MAIN_LINE))
        assertEquals("切换：切换到服务器 Mock 线路=备用#1", lineSwitchLog("Mock", 0))
        assertEquals("切换：切换到服务器 Mock 线路=备用#2", lineSwitchLog("Mock", 1))
        assertEquals("主", lineLabel(MAIN_LINE))
        assertEquals("备用#3", lineLabel(2))
    }

    @Test
    fun onlyDirectOnlyLinesArePinnedAgainstTheProxy() {
        val one = server(listOf(lanLine.copy(directOnly = true), wanLine))
        assertEquals(listOf("http://192.168.1.13:8096/emby"), directEndpoints(listOf(one)))
        assertEquals(emptyList<String>(), directEndpoints(listOf(server(listOf(wanLine)))))
    }
}
