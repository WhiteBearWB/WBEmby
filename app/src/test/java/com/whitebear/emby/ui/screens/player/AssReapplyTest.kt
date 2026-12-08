package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首播丢样式的**状态机那一半**：判定=ASS，但 libass 那一层还没就绪。
 *
 * 这一格不属于原来那三类（轨道迟到 / 被引擎覆盖 / 渲染层画不出）：位置从头到尾都是对的，错的是**同一份
 * 选择落在了另一个渲染器上**。所以规则是"记待重应用 → 就绪后补投**一次**"，而且必须幂等
 * （多投一次就等于把用户手动选的轨弹回去的那种抖动搬到了样式上）。
 *
 * 复用 [SubtitleConvergence]：预算（5 次 / 2 秒）与放弃语义与常规重试是同一份，不另造状态机。
 */
class AssReapplyTest {

    private val positionOne = DesiredSubtitle.Position(1)
    private val appliedOne = AppliedSubtitle.Position(1)

    private fun signal(
        assRenderReady: Boolean?,
        applied: AppliedSubtitle = appliedOne,
        desired: DesiredSubtitle = positionOne,
    ) = SubtitleSignal(
        engine = SubtitleEngine.EXO,
        desired = desired,
        applied = applied,
        trackCount = 2,
        renderReady = true,
        reason = "tracks",
        assRenderReady = assRenderReady,
    )

    @Test
    fun `ass decided but libass not ready records a pending re-apply`() {
        val machine = SubtitleConvergence()
        val outcome = machine.onSignal(0L, signal(assRenderReady = false))
        assertEquals(SubtitleAction.APPLY, outcome.action)
        assertEquals(1, outcome.attempts)
        assertTrue(outcome.line!!.contains("原因=" + SubtitleConvergence.REASON_ASS_PENDING))
    }

    @Test
    fun `the pending re-apply happens once when libass becomes ready and never again`() {
        val machine = SubtitleConvergence()
        machine.onSignal(0L, signal(assRenderReady = false))

        // libass 就绪：补投那一次。
        val reapply = machine.onSignal(200L, signal(assRenderReady = true))
        assertEquals(SubtitleAction.APPLY, reapply.action)
        assertEquals(2, reapply.attempts)
        assertTrue(reapply.line!!.contains("原因=" + SubtitleConvergence.REASON_ASS_REAPPLY))

        // 之后的每一拍都不再投（补投只做一次，重复补投就是另一个方向的抖动）。
        var attemptsAfter = reapply.attempts
        repeat(5) { step ->
            val later = machine.onSignal(400L + step * 100L, signal(assRenderReady = true))
            assertEquals(SubtitleAction.NONE, later.action)
            attemptsAfter = later.attempts
        }
        assertEquals(2, attemptsAfter)
    }

    @Test
    fun `an ass track that was rendered by libass from the start is never re-applied`() {
        val machine = SubtitleConvergence()
        repeat(5) { step ->
            val outcome = machine.onSignal(step * 100L, signal(assRenderReady = true))
            assertEquals(SubtitleAction.NONE, outcome.action)
            assertEquals(0, outcome.attempts)
        }
        assertTrue(!machine.isGivenUp)
    }

    @Test
    fun `a play with no ass target never enters the re-apply branch`() {
        val machine = SubtitleConvergence()
        repeat(5) { step ->
            val outcome = machine.onSignal(step * 100L, signal(assRenderReady = null))
            assertEquals(SubtitleAction.NONE, outcome.action)
            assertEquals(0, outcome.attempts)
        }
    }

    @Test
    fun `the re-apply shares the ordinary attempt window and gives up instead of waiting forever`() {
        val machine = SubtitleConvergence(maxAttempts = SubtitleConvergence.MAX_ATTEMPTS, windowMs = 100L)
        assertEquals(SubtitleAction.APPLY, machine.onSignal(0L, signal(assRenderReady = false)).action)
        // libass 在时间窗口之外才就绪：补投不再发出去，走与常规重试同一句放弃日志。
        val giveUp = machine.onSignal(150L, signal(assRenderReady = true))
        assertEquals(SubtitleAction.GIVE_UP, giveUp.action)
        assertTrue(giveUp.giveUp!!.contains("原因=" + SubtitleConvergence.GIVEUP_LIMIT))
        assertTrue(machine.isGivenUp)
    }

    @Test
    fun `a new play arms the re-apply again after reset`() {
        val machine = SubtitleConvergence()
        machine.onSignal(0L, signal(assRenderReady = false))
        machine.onSignal(100L, signal(assRenderReady = true))
        assertEquals(SubtitleAction.NONE, machine.onSignal(200L, signal(assRenderReady = true)).action)

        machine.reset()
        // 换一场：新一轮首播同样"判定=ASS 但渲染器未就绪"，规则重新给一次待重应用 + 一次补投。
        assertEquals(SubtitleAction.APPLY, machine.onSignal(0L, signal(assRenderReady = false)).action)
        assertEquals(SubtitleAction.APPLY, machine.onSignal(100L, signal(assRenderReady = true)).action)
        assertNull(machine.onSignal(200L, signal(assRenderReady = true)).giveUp)
    }

    @Test
    fun `a wrong position still goes through the ordinary apply branch`() {
        val machine = SubtitleConvergence()
        val outcome = machine.onSignal(
            0L,
            signal(assRenderReady = false, applied = AppliedSubtitle.Position(0)),
        )
        assertEquals(SubtitleAction.APPLY, outcome.action)
        // 位置都不对时不该冒充"ASS 待重应用"：那是常规分支的活。
        assertTrue(!outcome.line!!.contains(SubtitleConvergence.REASON_ASS_PENDING))
    }
}
