package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 测速选源这一套的回归。
 *
 * 两块纯逻辑各自钉死：
 *  - 多源选择（换源必须稳，且换源日志要说明原因）；
 *  - "所有字节源都读不到"时的码率估算计数器（不能被快进带飞）。
 */
class PlayerSpeedProbeTest {

    // ------------------------------------------------------------ 多源选择

    private fun readable(
        speed: Boolean = false,
        bytes: Boolean = false,
        cacheTime: Boolean = false,
        fileSize: Boolean = false,
    ): Map<SpeedSource, Boolean> = mapOf(
        SpeedSource.CACHE_SPEED to speed,
        SpeedSource.CACHE_BYTES to bytes,
        SpeedSource.DEMUXER_CACHE_TIME to cacheTime,
        SpeedSource.FILE_SIZE to fileSize,
    )

    @Test
    fun first_readable_source_wins_by_priority() {
        val selector = SpeedSourceSelector()
        assertEquals(SpeedSource.NONE, selector.observe(readable()).source)

        // 三条同时可读 -> 优先级最高的 cache-speed。
        val first = selector.observe(readable(speed = true, bytes = true, cacheTime = true))
        assertEquals(SpeedSource.CACHE_SPEED, first.source)
        val firstSwitch = first.switch!!
        assertEquals(SpeedSource.NONE, firstSwitch.from)
        assertEquals("首个可读来源", firstSwitch.reason)

        // 全新选择器：只有 demuxer-cache-time 可读。
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, SpeedSourceSelector().observe(readable(cacheTime = true)).source)
    }

    /** 当前来源读得到就一直用它：更高优先级的来源闪现一拍不能把量纲换掉。 */
    @Test
    fun current_source_is_not_replaced_by_a_single_flapping_reading() {
        val selector = SpeedSourceSelector()
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, selector.observe(readable(cacheTime = true)).source)
        val flapped = selector.observe(readable(speed = true, cacheTime = true))
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, flapped.source)
        assertNull("闪一拍不换源，也就不该打换源日志", flapped.switch)
    }

    /** 更高优先级的来源连续 missLimit 拍都可读，才升级过去（后面会一直用它）。 */
    @Test
    fun a_better_source_is_promoted_to_after_the_miss_limit() {
        val selector = SpeedSourceSelector(missLimit = 3)
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, selector.observe(readable(cacheTime = true)).source)
        assertNull(selector.observe(readable(speed = true, cacheTime = true)).switch)
        assertNull(selector.observe(readable(speed = true, cacheTime = true)).switch)
        val promoted = selector.observe(readable(speed = true, cacheTime = true))
        assertEquals(SpeedSource.CACHE_SPEED, promoted.source)
        val promotedSwitch = promoted.switch!!
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, promotedSwitch.from)
        assertEquals("cache-speed 优先级更高", promotedSwitch.reason)
    }

    /** 当前来源连续 3 拍读不到才换，换源日志要写明原因（这就是用户要的那行）。 */
    @Test
    fun a_lost_source_is_dropped_after_the_miss_limit_with_the_reason() {
        val selector = SpeedSourceSelector(missLimit = 3)
        assertEquals(SpeedSource.CACHE_SPEED, selector.observe(readable(speed = true, cacheTime = true)).source)
        assertNull(selector.observe(readable(cacheTime = true)).switch)
        assertNull(selector.observe(readable(cacheTime = true)).switch)
        val switched = selector.observe(readable(cacheTime = true))
        assertEquals(SpeedSource.DEMUXER_CACHE_TIME, switched.source)
        val lostSwitch = switched.switch!!
        assertEquals(SpeedSource.CACHE_SPEED, lostSwitch.from)
        assertEquals("cache-speed 读不到", lostSwitch.reason)
    }

    @Test
    fun every_source_gone_lands_on_none_with_the_reason() {
        val selector = SpeedSourceSelector(missLimit = 3)
        assertEquals(SpeedSource.CACHE_SPEED, selector.observe(readable(speed = true)).source)
        selector.observe(readable())
        selector.observe(readable())
        val gone = selector.observe(readable())
        assertEquals(SpeedSource.NONE, gone.source)
        assertEquals("所有来源都读不到", gone.switch!!.reason)
        // 之后再来一个可读的来源，从 none 重新起步。
        val back = selector.observe(readable(fileSize = true))
        assertEquals(SpeedSource.FILE_SIZE, back.source)
        assertEquals(SpeedSource.NONE, back.switch!!.from) // 唯一一处 !!：这里没有别的用法需要再取一次
    }

    // ------------------------------------------------------------ 码率估算

    /** 正常 1× 播放：每拍按真实经过的时间 × 码率前进，所以速率≈码率。 */
    @Test
    fun estimate_counter_advances_at_the_bitrate_while_media_plays() {
        val counter = BitrateProgressCounter()
        val rate = 2.0 * 1024 * 1024
        assertEquals(0.0, counter.sample(1_000, 0.0, rate), 0.001)
        assertEquals(rate * 0.2, counter.sample(1_200, 0.2, rate), 1.0)
        assertEquals(rate * 0.4, counter.sample(1_400, 0.4, rate), 1.0)
    }

    /** 用户快进 10 分钟：每拍最多按"墙上走过的时间 × 码率"前进，不会被算成一次 10 分钟的下载。 */
    @Test
    fun estimate_counter_clamps_a_seek_jump() {
        val counter = BitrateProgressCounter()
        val rate = 2.0 * 1024 * 1024
        counter.sample(1_000, 0.0, rate)
        counter.sample(1_200, 0.2, rate)
        val afterSeek = counter.sample(1_400, 600.2, rate)
        assertEquals(rate * 0.4, afterSeek, 1.0)
    }

    /** 暂停 / 缓冲中：媒体不前进，计数器原地不动（速率靠采样器的 hold 规则先撑着，再落回没有速率）。 */
    @Test
    fun estimate_counter_stays_flat_while_media_does_not_advance() {
        val counter = BitrateProgressCounter()
        val rate = 1_000_000.0
        counter.sample(1_000, 12.0, rate)
        val flat = counter.sample(2_000, 12.0, rate)
        assertEquals(0.0, flat, 0.001)
        // 后退（往回拖）同样不倒退。
        assertEquals(0.0, counter.sample(3_000, 2.0, rate), 0.001)
    }

    @Test
    fun estimate_counter_resets_to_zero_for_a_new_item() {
        val counter = BitrateProgressCounter()
        counter.sample(1_000, 0.0, 1_000_000.0)
        counter.sample(2_000, 1.0, 1_000_000.0)
        counter.reset()
        assertEquals(0.0, counter.sample(3_000, 5.0, 1_000_000.0), 0.001)
    }
}
