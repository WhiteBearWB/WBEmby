package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A7 / A4 的守卫逻辑。
 *
 * 这几条的全部价值在于"不该切的时候不切"：一次错误的切换在真机上就是十几秒黑屏，而日志里看不出
 * 是谁允许的。所以每个判据（排除 2003、连败 2 次、30 分钟窗口、原生崩溃、libass 连败）都在这里钉住。
 */
class PlaybackGuardsTest {

    // ---------------------------------------------------------------- A7 错误码

    @Test
    fun `the five switchable codes are exactly the ones the requirement lists`() {
        assertEquals(setOf(2000, 2001, 2002, 2004, 3003), EngineErrorPolicy.SWITCHABLE_CODES)
        EngineErrorPolicy.SWITCHABLE_CODES.forEach { code ->
            assertTrue(EngineErrorPolicy.shouldSwitchToMpv(code))
        }
    }

    @Test
    fun `2003 is excluded on purpose`() {
        // INVALID_HTTP_CONTENT_TYPE：服务器回的不是媒体（登录页/错误页），换解码器救不了。
        assertFalse(EngineErrorPolicy.shouldSwitchToMpv(2003))
        assertTrue(EngineErrorPolicy.EXCLUDED_CODES.contains(2003))
        // 不在名单里的其它码同样不切。
        assertFalse(EngineErrorPolicy.shouldSwitchToMpv(4001))
    }

    // ---------------------------------------------------------------- A7 熔断

    @Test
    fun `a fresh item may switch`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        assertTrue(breaker.allowSwitch("item1", 1_000L))
        assertNull(breaker.snapshot("item1"))
    }

    @Test
    fun `two consecutive failures keep the breaker tripped past the window`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        breaker.recordFailure("item1", 1_000L)
        // 需求原文的另一半：30 分钟内失败过就已经熔断（单次失败也拦住，不让用户靠连点重试把设备
        // 反复送进十几秒的探测预算）。
        assertFalse(breaker.allowSwitch("item1", 1_001L))
        breaker.recordFailure("item1", 1_002L)
        assertFalse(breaker.allowSwitch("item1", 1_003L))
        // 连续 2 次是"永久"的那一半：窗口过了也不放行（只有一次成功才清零）。
        assertFalse(breaker.allowSwitch("item1", 1_002L + EngineCircuitBreaker.WINDOW_MS + 1L))
        // 其它条目不受影响：熔断是按 item 记的。
        assertTrue(breaker.allowSwitch("item2", 1_003L))
        // 成功一次之后这个 item 重新放行。
        breaker.recordSuccess("item1")
        assertTrue(breaker.allowSwitch("item1", 1_004L))
    }

    @Test
    fun `one failure inside the 30 minute window still trips the breaker`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        breaker.recordFailure("item1", 10_000L)
        // 单次失败本身在窗口内就不放行（需求：30 分钟内失败过则熔断）。
        assertFalse(breaker.allowSwitch("item1", 10_000L + 60_000L))
        // 窗口一过自动恢复，不需要重启。
        assertTrue(breaker.allowSwitch("item1", 10_000L + EngineCircuitBreaker.WINDOW_MS + 1L))
    }

    @Test
    fun `a success clears the failure record`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        breaker.recordFailure("item1", 1_000L)
        breaker.recordFailure("item1", 2_000L)
        assertFalse(breaker.allowSwitch("item1", 2_100L))
        breaker.recordSuccess("item1")
        assertTrue(breaker.allowSwitch("item1", 2_200L))
        assertNull(breaker.snapshot("item1"))
    }

    @Test
    fun `the pure decision matches the documented rule`() {
        val window = EngineCircuitBreaker.WINDOW_MS
        // 连败到上限：无论多久以前都不放行。
        assertFalse(EngineCircuitBreaker.allowed(consecutive = 2, lastFailureAtMs = 0L, nowMs = window * 10))
        // 一次失败但还在窗口内：不放行。
        assertFalse(EngineCircuitBreaker.allowed(consecutive = 1, lastFailureAtMs = 0L, nowMs = window))
        // 一次失败、窗口已过：放行。
        assertTrue(EngineCircuitBreaker.allowed(consecutive = 1, lastFailureAtMs = 0L, nowMs = window + 1))
    }

    @Test
    fun `the breaker log line explains itself`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        assertTrue(breaker.line("item1", 0L).contains("未记账"))
        breaker.recordFailure("item1", 0L)
        breaker.recordFailure("item1", 1_000L)
        val line = breaker.line("item1", 2_000L)
        assertTrue(line.contains("熔断=熔断"))
        assertTrue(line.contains("连续失败=2"))
    }

    // ---------------------------------------------------------------- A7 崩溃守卫

    @Test
    fun `only a native crash while mpv was playing disables mpv`() {
        assertTrue(MpvCrashGuard.shouldDisableMpv(MpvCrashGuard.REASON_CRASH_NATIVE, mpvWasPlaying = true))
        // 当时没在播 mpv：与 mpv 无关，不禁用。
        assertFalse(MpvCrashGuard.shouldDisableMpv(MpvCrashGuard.REASON_CRASH_NATIVE, mpvWasPlaying = false))
        // Java 崩溃不归 mpv 背。
        assertFalse(MpvCrashGuard.shouldDisableMpv(MpvCrashGuard.REASON_CRASH, mpvWasPlaying = true))
        // 读不到原因（旧系统）：没有证据就不禁用。
        assertFalse(MpvCrashGuard.shouldDisableMpv(null, mpvWasPlaying = true))
    }

    @Test
    fun `the crash guard line names the exit reason`() {
        val line = MpvCrashGuard.disableLogLine(MpvCrashGuard.REASON_CRASH_NATIVE)
        assertTrue(line.contains("原生崩溃"))
        assertTrue(line.contains("不启用 mpv"))
        assertEquals("被用户强杀", MpvCrashGuard.reasonName(1))
    }

    // ---------------------------------------------------------------- A4 libass 自愈

    @Test
    fun `the ass guard disables an entry after two consecutive failures`() {
        val guard = AssFailureGuard()
        val key = guard.key("media1", "chi · ASS")
        assertEquals(0, guard.count(key))
        assertFalse(guard.disabled(key))
        assertEquals(1, guard.recordFailure(key))
        assertFalse(guard.disabled(key))
        assertEquals(2, guard.recordFailure(key))
        assertTrue(guard.disabled(key))
        // 另一个条目/另一条字幕各自独立。
        assertFalse(guard.disabled(guard.key("media1", "eng · ASS")))
        assertFalse(guard.disabled(guard.key("media2", "chi · ASS")))
    }

    @Test
    fun `one success clears the ass failure streak`() {
        val guard = AssFailureGuard()
        val key = guard.key("media1", "chi")
        guard.recordFailure(key)
        guard.recordSuccess(key)
        assertEquals(0, guard.count(key))
        // 清零之后必须重新数满两次才停用 —— 一次瞬态失败不该永久降级一部剧。
        guard.recordFailure(key)
        assertFalse(guard.disabled(key))
    }

    @Test
    fun `missing ids still produce a usable key`() {
        val guard = AssFailureGuard()
        assertEquals("-|-", guard.key(null, ""))
        assertTrue(guard.failureLogLine("-|-", 2).contains("SsaParser"))
        assertTrue(AssFailureGuard.LIMITATION.isNotBlank())
    }

    // ---------------------------------------------------------------- A7 日志行格式（逐字）

    @Test
    fun `the breaker line has the exact shape the log is grepped for`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        // 没记过账也要能读：日志里不能因为"没有失败"就没有这一行。
        assertEquals("熔断=未记账", breaker.line("item1", 0L))
        breaker.recordFailure("item1", 0L)
        breaker.recordFailure("item1", 1_000L)
        assertEquals("熔断=熔断（连续失败=2 距今=1s 窗口=1800s 上限=2）", breaker.line("item1", 2_000L))
    }

    @Test
    fun `the breaker line switches to fang xing once the window has passed`() {
        val breaker = EngineCircuitBreaker(clock = { 0L })
        breaker.recordFailure("item1", 0L)
        // 单次失败、窗口已过：同一行自己改口成"放行"，否则日志解释不了"这次为什么又切了"。
        assertEquals(
            "熔断=放行（连续失败=1 距今=1800s 窗口=1800s 上限=2）",
            breaker.line("item1", EngineCircuitBreaker.WINDOW_MS + 1L),
        )
    }

    @Test
    fun `the crash guard line has the exact shape the log is grepped for`() {
        assertEquals(
            "上次退出原因=原生崩溃，且当时 libmpv 正在播放：本次启动默认不启用 mpv（本轮只走 ExoPlayer）",
            MpvCrashGuard.disableLogLine(MpvCrashGuard.REASON_CRASH_NATIVE),
        )
    }

    @Test
    fun `the ass failure line names the count and the limit`() {
        assertEquals(
            "libass 连续失败：m1|chi · ASS 第 2 次（上限=2，本条目改用 SsaParser）",
            AssFailureGuard().failureLogLine("m1|chi · ASS", 2),
        )
    }

    // ---------------------------------------------------------------- E3 前后台恢复

    @Test
    fun `only a foreground return that had really been playing resumes`() {
        assertTrue(ForegroundResume.shouldResume(wasPlayingBefore = true, ended = false))
        // 用户自己按了暂停 / 引擎本来就停着：回前台不许自己开始放。
        assertFalse(ForegroundResume.shouldResume(wasPlayingBefore = false, ended = false))
        // 已经播完（片尾 / 跳过片尾）：恢复播放没有意义。
        assertFalse(ForegroundResume.shouldResume(wasPlayingBefore = true, ended = true))
        assertFalse(ForegroundResume.shouldResume(wasPlayingBefore = false, ended = true))
    }
}
