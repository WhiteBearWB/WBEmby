package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 起播缓冲门槛：**码率决定最少要攒多少秒**。
 *
 * 需求给的两档是 >= 20Mbps 取 3s、>= 40Mbps 取 5s；这里把 10/20/40/80Mbps 四个点全钉住 —— 门槛
 * 只有单调才有意义（80Mbps 不能和 40Mbps 共用一个数），改错一次的症状是"高码率片源起播更卡"。
 */
class StartupBufferTargetTest {

    private val mbps = 1_000_000L

    @Test
    fun `ten megabits is the base tier`() {
        assertEquals(2, StartupBufferTarget.minSeconds(10 * mbps))
    }

    @Test
    fun `twenty megabits needs three seconds`() {
        assertEquals(3, StartupBufferTarget.minSeconds(20 * mbps))
        // 刚好差 1bps 也还是下一档：判定是 >=，不是 >。
        assertEquals(2, StartupBufferTarget.minSeconds(20 * mbps - 1))
    }

    @Test
    fun `forty megabits needs five seconds`() {
        assertEquals(5, StartupBufferTarget.minSeconds(40 * mbps))
        assertEquals(3, StartupBufferTarget.minSeconds(40 * mbps - 1))
    }

    @Test
    fun `eighty megabits gets its own tier`() {
        assertEquals(8, StartupBufferTarget.minSeconds(80 * mbps))
        assertEquals(5, StartupBufferTarget.minSeconds(80 * mbps - 1))
    }

    @Test
    fun `an unknown bitrate falls back to the base tier`() {
        // 码率未知时不能要一个高门槛：那会让"服务器没报码率"的片源凭空多等几秒。
        assertEquals(2, StartupBufferTarget.minSeconds(null))
        assertEquals(2, StartupBufferTarget.minSeconds(0L))
    }

    @Test
    fun `the threshold table never decreases`() {
        val samples = listOf(1L, 5L, 10L, 19L, 20L, 30L, 40L, 79L, 80L, 120L).map { it * mbps }
        val seconds = samples.map { StartupBufferTarget.minSeconds(it) }
        assertEquals(seconds.sorted(), seconds)
    }

    @Test
    fun `the loading line only speaks while the buffer is short`() {
        assertEquals("缓冲 1.2 s / 3 s", StartupBufferTarget.text(1.2, 3))
        // 够了就不显示：它只在用户正在等的时候有意义。
        assertNull(StartupBufferTarget.text(3.0, 3))
        assertNull(StartupBufferTarget.text(9.0, 3))
        // 没有门槛 / 读不到缓冲：一句都不加，绝不写 0。
        assertNull(StartupBufferTarget.text(1.2, 0))
        assertNull(StartupBufferTarget.text(null, 3))
        // 0.0 秒是真实的"缓冲见底"，必须能读出来。
        assertEquals("缓冲 0.0 s / 5 s", StartupBufferTarget.text(0.0, 5))
    }
}
