package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话残留 / 423 封禁止血的纯判定单测。
 *
 * ViewModel 本身要 Android Context + Compose 快照状态，在 testDebugUnitTest 里构造不出来；
 * 所以"什么时候发 Stop、Stop 在 Start 之前还是之后、心跳什么时候停"全部被抽进
 * [ReportLifecycle] / [ProgressHeartbeat]，这里断言的就是 ViewModel 真正用的那一份逻辑。
 */
class SessionLifecycleTest {

    private val events = mutableListOf<String>()

    private fun lifecycle(): ReportLifecycle {
        events.clear()
        return ReportLifecycle(
            emitStart = { events += "start:" + it.itemId + "/" + it.playSessionId },
            emitStop = { target, done -> events += "stop:" + target.itemId + "/" + target.playSessionId + ":" + done },
        )
    }

    private fun target(item: String, session: String) = ReportTarget(item, session, "DirectPlay", "ms-" + item)

    /** 1) 切场收尾：Stop 只发一次，且一定在下一场的 Start 之前。 */
    @Test
    fun switchToStopsThePreviousSessionOnceBeforeTheNextStart() {
        val reports = lifecycle()
        reports.start(target("ep1", "ps1"))
        // 新一场（切集）：先收尾上一场，再开始这一场
        val closed = reports.switchTo(SessionSwitchReason.EPISODE, playedToCompletion = false)
        reports.start(target("ep2", "ps2"))

        assertEquals(listOf("start:ep1/ps1", "stop:ep1/ps1:false", "start:ep2/ps2"), events)
        assertEquals("上一场必须能被调用方拿到（用来打收尾日志）", target("ep1", "ps1"), closed)
        assertEquals(1, events.count { it.startsWith("stop:ep1/ps1") })
        assertEquals(
            "会话收尾：上一场 itemId=ep1 playSessionId=ps1 原因=切集",
            sessionTeardownLog(SessionSwitchReason.EPISODE, closed!!),
        )
    }

    /** 1b) 已经 Stop 过的一场不会被再 Stop 一次（stopReported 守卫）。 */
    @Test
    fun alreadyStoppedSessionIsNeverStoppedTwice() {
        val reports = lifecycle()
        reports.start(target("ep1", "ps1"))
        reports.stop(playedToCompletion = true)

        val closed = reports.switchTo(SessionSwitchReason.RETRY, playedToCompletion = false)
        reports.start(target("ep1", "ps1"))
        // 退出：这一场真的报过，所以正好一条 Stop
        reports.stop(playedToCompletion = false)
        // 重复退出再也不会多发
        reports.stop(playedToCompletion = false)

        assertEquals(
            listOf("start:ep1/ps1", "stop:ep1/ps1:true", "start:ep1/ps1", "stop:ep1/ps1:false"),
            events,
        )
        assertNull("已经停过的那一场不该再被收尾", closed)
        assertEquals(2, events.count { it.startsWith("stop:") })
        assertEquals("Starts 与 Stops 必须一一对应", events.count { it.startsWith("start:") }, events.count { it.startsWith("stop:") })
    }

    /** 1c) 没 Start 过的场（起播失败 / 引擎没就绪）不收尾：不发没有对应 Start 的 Stop。 */
    @Test
    fun switchingABeforeItsStartEmitsNoStop() {
        val reports = lifecycle()
        val closed = reports.switchTo(SessionSwitchReason.SOURCE, playedToCompletion = false)
        reports.start(target("ep9", "ps9"))

        assertNull(closed)
        assertEquals(listOf("start:ep9/ps9"), events)
    }

    /** 2) 心跳终态：报错 / 已结束都必须退出循环；暂停只降频到 60s。 */
    @Test
    fun heartbeatStopsOnEndedAndOnErrorButOnlySlowsDownWhenPaused() {
        assertEquals(Heartbeat.Stopped(ProgressHeartbeat.REASON_ERROR), ProgressHeartbeat.decide(ended = false, error = "播放出错了", paused = false))
        assertEquals(Heartbeat.Stopped(ProgressHeartbeat.REASON_ENDED), ProgressHeartbeat.decide(ended = true, error = null, paused = false))
        // 出错优先于 ended：报错那一拍 ui.ended 往往是上一场的残值
        assertEquals(Heartbeat.Stopped(ProgressHeartbeat.REASON_ERROR), ProgressHeartbeat.decide(ended = true, error = "x", paused = true))
        // 暂停 ≠ 结束：继续上报，只是 60s 一条
        assertEquals(Heartbeat.Tick(ProgressHeartbeat.PAUSED_INTERVAL_MS), ProgressHeartbeat.decide(ended = false, error = null, paused = true))
        assertEquals(Heartbeat.Tick(ProgressHeartbeat.ACTIVE_INTERVAL_MS), ProgressHeartbeat.decide(ended = false, error = null, paused = false))

        assertEquals(10_000L, ProgressHeartbeat.ACTIVE_INTERVAL_MS)
        assertEquals(60_000L, ProgressHeartbeat.PAUSED_INTERVAL_MS)
        assertEquals("进度心跳：停止（原因=已结束）", ProgressHeartbeat.stopLog(ProgressHeartbeat.REASON_ENDED))
        assertEquals("进度心跳：停止（原因=已出错）", ProgressHeartbeat.stopLog(ProgressHeartbeat.REASON_ERROR))
        assertEquals("进度心跳：停止（原因=上报受限）", ProgressHeartbeat.stopLog(ProgressHeartbeat.REASON_BLOCKED))
    }

    /** 3) 回前台：Stop 过的这一场必须能重新 Start，并且退出时只补一条 Stop（不再重复）。 */
    @Test
    fun resumeAfterBackgroundRestartsReportingAndExitStopsOnlyOnce() {
        val reports = lifecycle()
        reports.start(target("ep1", "ps1"))
        reports.stop(playedToCompletion = false) // 切后台 → onHostStop
        events.clear()

        // 回前台：旧实现这里因为 reportingStarted 仍是 true 而早退，一条 Start 都没发
        assertTrue("后台确实 Stop 过，回前台必须重建上报", reports.resume())
        val fresh = requireNotNull(reports.target) { "回前台要沿用上一场的 itemId/playSessionId" }
        assertTrue("resume() 之后必须能真的再 Start 一次", reports.start(fresh))

        // 退出：一条 Stop；重复调用不再发
        reports.stop(playedToCompletion = false)
        reports.stop(playedToCompletion = false)

        assertEquals(listOf("start:ep1/ps1", "stop:ep1/ps1:false"), events)
        assertFalse("没 Stop 过的场次调 resume() 不该重建", lifecycle().resume())
    }
}
