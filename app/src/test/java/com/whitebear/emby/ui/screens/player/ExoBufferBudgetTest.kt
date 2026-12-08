package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 缓冲字节上限的两档取值。
 *
 * 这两个数字是内存红线本身（不是"大概多少"）：改错的症状是 OOM 崩溃或高码率片源疯狂重缓冲，
 * 两者都不会在编译期暴露，所以钉在单测里，调参时必须显式改这里。
 */
class ExoBufferBudgetTest {

    private val mb = 1024 * 1024

    @Test
    fun low_ram_device_gets_64mb() {
        assertEquals(64 * mb, ExoBufferBudget.bufferBytesFor(lowRam = true))
    }

    @Test
    fun other_devices_get_128mb() {
        assertEquals(128 * mb, ExoBufferBudget.bufferBytesFor(lowRam = false))
    }

    @Test
    fun both_limits_stay_below_media3_defaults() {
        // media3 1.11.1 的默认字节上限是 muxed 144MB / video 131MB —— 我们的两档都必须更小，
        // 否则这次改动就是空操作。
        assertTrue(ExoBufferBudget.bufferBytesFor(lowRam = true) < 131 * mb)
        assertTrue(ExoBufferBudget.bufferBytesFor(lowRam = false) < 131 * mb)
    }

    @Test
    fun log_suffix_is_the_tail_of_the_buffer_line() {
        assertEquals("字节上限=128MB 低内存=否", ExoBufferBudget.logSuffix(128 * mb, lowRam = false))
        assertEquals("字节上限=64MB 低内存=是", ExoBufferBudget.logSuffix(64 * mb, lowRam = true))
        assertEquals(128, ExoBufferBudget.mbOf(ExoBufferBudget.bufferBytesFor(lowRam = false)))
        assertEquals(64, ExoBufferBudget.mbOf(ExoBufferBudget.bufferBytesFor(lowRam = true)))
    }
}
