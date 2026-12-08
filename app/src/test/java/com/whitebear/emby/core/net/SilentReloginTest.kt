package com.whitebear.emby.core.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * D2 的策略本身：一次重登、并发合流、30s 冷却。时钟是注入的，所以这里不需要真的等半分钟。
 */
class SilentReloginTest {

    @Test
    fun aSuccessfulReLoginAsksForExactlyOneReplay() = runTest {
        var calls = 0
        val policy = SilentRelogin(perform = { calls++; true }, log = {})

        assertEquals(ReloginOutcome.RETRY, policy.attempt())
        assertEquals(1, calls)
    }

    @Test
    fun aFailedReLoginWithinTheCooldownPerformsNothingAndGivesUp() = runTest {
        var calls = 0
        var giveUps = 0
        val policy = SilentRelogin(perform = { calls++; false }, log = {}, onGiveUp = { giveUps++ })

        assertEquals(ReloginOutcome.FAILED, policy.attempt())
        assertEquals(ReloginOutcome.FAILED, policy.attempt())

        assertEquals("30s 内只尝试一次", 1, calls)
        assertEquals("每一次都是最终失败，都要交给上层登出", 2, giveUps)
    }

    @Test
    fun theCooldownLiftsAfter30Seconds() = runTest {
        var now = 1_000L
        var calls = 0
        val policy = SilentRelogin(perform = { calls++; false }, clock = { now }, log = {})

        assertEquals(ReloginOutcome.FAILED, policy.attempt())
        now += RELOGIN_COOLDOWN_MS - 1
        assertEquals(ReloginOutcome.FAILED, policy.attempt())
        assertEquals("冷却内不许再试", 1, calls)

        now += 1
        assertEquals("满 30s 可以再试一次", ReloginOutcome.FAILED, policy.attempt())
        assertEquals(2, calls)
    }

    @Test
    fun aThrowingPerformCountsAsAFailure() = runTest {
        var giveUps = 0
        val policy = SilentRelogin(
            perform = { error("网络断了") },
            log = {},
            onGiveUp = { giveUps++ },
        )

        assertEquals(ReloginOutcome.FAILED, policy.attempt())
        assertEquals(1, giveUps)
    }

    @Test
    fun concurrentAttemptsShareOneReLogin() = runTest {
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val policy = SilentRelogin(perform = { calls++; gate.await(); true }, log = {})

        val first = async { policy.attempt() }
        // 第一个已经进锁并停在 perform 里
        while (calls == 0) yield()
        // 第二个 401 在排队，它记下的 generation 还是 0
        val second = async { policy.attempt() }
        yield()

        gate.complete(Unit)

        assertEquals(ReloginOutcome.RETRY, first.await())
        assertEquals("排队的那一个复用同一次重登", ReloginOutcome.RETRY, second.await())
        assertEquals(1, calls)
    }
}
