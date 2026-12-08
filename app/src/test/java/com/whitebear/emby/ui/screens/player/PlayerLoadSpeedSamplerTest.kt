package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 速度三态的逻辑回归：这三条就是用户抱怨的那三种"没有数值"，逐条钉死。
 *
 * 采样器是纯 Kotlin（不碰 Android / Compose），所以这里直接按"时刻 + 字节计数"喂它，
 * 不需要跑起播、也不需要真机。
 */
class PlayerLoadSpeedSamplerTest {

    /** 1 个区间（= 2 个采样点）就必须出速率；不再要求 3 个样本。 */
    @Test
    fun one_interval_is_enough_for_a_rate() {
        val sampler = LoadSpeedSampler()
        sampler.reset(1_000)

        val first = sampler.sample(1_200, 0.0)
        assertEquals(LoadSpeedPhase.CONNECTING, first.phase)
        assertNull(first.bytesPerSec)
        assertEquals(1, first.samples)

        // 200ms 里进来 50 MiB -> 262144000 B/s。
        val second = sampler.sample(1_400, 52_428_800.0)
        assertEquals(LoadSpeedPhase.MEASURED, second.phase)
        assertEquals(2, second.samples)
        assertEquals(262_144_000.0, second.bytesPerSec!!, 1.0)
    }

    /** 字节停增：先沿用最近一次非零速率（≤5s），超过 5s 才承认没有速率（—）。 */
    @Test
    fun stalled_counter_holds_the_last_rate_for_five_seconds() {
        val sampler = LoadSpeedSampler()
        sampler.reset(10_000)
        sampler.sample(10_200, 0.0)
        // 200ms 里进来 1 MiB。
        val measured = sampler.sample(10_400, 1_048_576.0)
        assertEquals(LoadSpeedPhase.MEASURED, measured.phase)
        assertEquals(5_242_880.0, measured.bytesPerSec!!, 1.0)

        // 计数器原地不动：窗口被稀释，但速率一直是有值的。
        sampler.sample(10_600, 1_048_576.0)
        sampler.sample(10_800, 1_048_576.0)
        val held = sampler.sample(11_000, 1_048_576.0)
        assertEquals(LoadSpeedPhase.MEASURED, held.phase)
        assertTrue("沿用的速率必须是正数", held.bytesPerSec!! > 0.0)

        // 最后一次非零在 10800：5s 内还撑着，过了就落回 —。
        assertEquals(LoadSpeedPhase.MEASURED, sampler.sample(15_700, 1_048_576.0).phase)
        val expired = sampler.sample(15_801, 1_048_576.0)
        assertEquals(LoadSpeedPhase.UNAVAILABLE, expired.phase)
        assertNull(expired.bytesPerSec)
    }

    /** 某一拍引擎报不出计数不能清窗口；只有 reset()（= 换片）才清。 */
    @Test
    fun missing_counter_keeps_the_window_and_only_reset_clears_it() {
        val sampler = LoadSpeedSampler()
        sampler.reset(1_000)
        sampler.sample(1_200, 0.0)
        val measured = sampler.sample(1_400, 1_048_576.0)
        assertEquals(2, measured.samples)

        val nullCounter = sampler.sample(1_600, null)
        assertEquals("null 采样点不该清窗口", 2, nullCounter.samples)
        assertEquals(LoadSpeedPhase.MEASURED, nullCounter.phase)
        assertEquals(measured.bytesPerSec!!, nullCounter.bytesPerSec!!, 1.0)

        val afterReset = sampler.reset(1_800)
        assertEquals(0, afterReset.samples)
        assertEquals(LoadSpeedPhase.CONNECTING, afterReset.phase)
        assertNull(afterReset.bytesPerSec)
    }

    /** 引擎根本报不出计数器：先"连接中…"，过了 1.5s 的连接超时才认没有速率。 */
    @Test
    fun engine_without_a_counter_ends_on_dash_after_the_connect_timeout() {
        // 1.5s 是用户可见的语义：这个文案只在"真的刚连上"那一小段里出现。
        assertEquals(1_500L, LOAD_SPEED_CONNECT_TIMEOUT_MS)
        val sampler = LoadSpeedSampler()
        sampler.reset(5_000)
        assertEquals(LoadSpeedPhase.CONNECTING, sampler.sample(5_200, null).phase)
        assertEquals(LoadSpeedPhase.CONNECTING, sampler.sample(6_400, null).phase)
        val expired = sampler.sample(6_501, null)
        assertEquals(LoadSpeedPhase.UNAVAILABLE, expired.phase)
        assertNull(expired.bytesPerSec)
    }

    /** 速率只用样本自己的时间戳差，与 ticker 的快慢 / 某个周期常量无关。 */
    @Test
    fun rate_uses_the_real_elapsed_time_not_a_ticker_constant() {
        val fast = LoadSpeedSampler()
        fast.reset(1_000)
        fast.sample(1_000, 0.0)
        assertEquals(3_495_253.3, fast.sample(1_300, 1_048_576.0).bytesPerSec!!, 1.0)

        val slow = LoadSpeedSampler()
        slow.reset(1_000)
        slow.sample(1_000, 0.0)
        assertEquals(1_747_626.6, slow.sample(1_600, 1_048_576.0).bytesPerSec!!, 1.0)
    }
}
