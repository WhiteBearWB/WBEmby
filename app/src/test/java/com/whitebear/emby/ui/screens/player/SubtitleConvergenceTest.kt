package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 字幕"期望 vs 实际"对齐的收敛状态机 —— 复现那三句用户原话的时序：「有时播放不显示字幕，退出来
 * 再播放又有字幕了」。
 *
 * 这一块的失败在真机上是**静默**的：没有报错、没有提示，屏幕上就是没字幕。所以三类时序各钉一遍：
 *  - (a) 选择时机太早：投递那一刻轨道列表还空 / 目标轨还没建出来，投递被丢掉且之后无人重试；
 *  - (b) 被引擎覆盖：投上去之后 mpv 在文件加载完成时改了 sid，或 Exo 的轨道参数被后续 prepare 覆盖；
 *  - (c) 渲染层未就绪：轨道选对了，但 libass overlay / VO 还画不出字幕。
 *
 * 另外三条是需求点名的硬约束：幂等（已一致 → 动作=无）、用户 Off 永不被自动打开、重试上限生效
 * （第 6 次不再尝试并打放弃日志）。
 */
class SubtitleConvergenceTest {

    private val positionOne = DesiredSubtitle.Position(1)
    private val positionZero = DesiredSubtitle.Position(0)
    private val appliedOne = AppliedSubtitle.Position(1)
    private val appliedZero = AppliedSubtitle.Position(0)

    private fun signal(
        desired: DesiredSubtitle = positionOne,
        applied: AppliedSubtitle = AppliedSubtitle.None,
        trackCount: Int = 2,
        renderReady: Boolean = true,
        reason: String = "tracks",
        engine: SubtitleEngine = SubtitleEngine.EXO,
    ) = SubtitleSignal(engine, desired, applied, trackCount, renderReady, reason)

    private fun machine(maxAttempts: Int = SubtitleConvergence.MAX_ATTEMPTS) =
        SubtitleConvergence(maxAttempts = maxAttempts, windowMs = SubtitleConvergence.WINDOW_MS)

    // ---------------------------------------------------------------- (a) 轨道迟到

    @Test
    fun `a late track list waits first and only then applies the desired track`() {
        val machine = machine()
        // 第 1 拍：引擎此刻一条字幕轨都没有。绝不能拿下标去猜 mpv 的 track id。
        val first = machine.onSignal(0L, signal(trackCount = 0))
        assertEquals(SubtitleAction.WAIT, first.action)
        assertEquals(1, first.attempts)

        // 第 2 拍：轨道到了，但引擎还没选中我们要的那条 → 投递。
        val second = machine.onSignal(200L, signal(applied = AppliedSubtitle.None, trackCount = 3))
        assertEquals(SubtitleAction.APPLY, second.action)
        assertEquals(2, second.attempts)

        // 第 3 拍：读回来的实际就是期望 → 收敛，什么都不做。
        val third = machine.onSignal(400L, signal(applied = appliedOne, trackCount = 3))
        assertEquals(SubtitleAction.NONE, third.action)
        assertTrue(third.line!!.contains("已应用=是"))
    }

    @Test
    fun `a track list that never appears ends in the give-up log with tracks=0`() {
        val machine = machine()
        var last = machine.onSignal(0L, signal(trackCount = 0))
        for (step in 1 until SubtitleConvergence.MAX_ATTEMPTS) {
            last = machine.onSignal(step * 100L, signal(trackCount = 0))
            assertEquals(SubtitleAction.WAIT, last.action)
        }
        // 第 6 次（MAX+1）：轨道始终没出现 → 放弃，并且打出需求点名的那一行。
        val giveUp = machine.onSignal(900L, signal(trackCount = 0))
        assertEquals(SubtitleAction.GIVE_UP, giveUp.action)
        assertEquals("字幕对齐：放弃（原因=轨道始终未就绪 期望=位置1 tracks=0）", giveUp.giveUp)
        assertTrue(machine.isGivenUp)
    }

    // ---------------------------------------------------------------- (b) 应用后被引擎清空

    @Test
    fun `b a selection the engine drops is applied again on the next signal`() {
        val machine = machine()
        // 已经一致过一次（这一场本来是好的）。
        assertEquals(SubtitleAction.NONE, machine.onSignal(0L, signal(applied = appliedOne)).action)

        // mpv 在文件加载完成时把 sid 改成了别的轨：实际变成"无" —— 期望没变，必须再投一次。
        val dropped = machine.onSignal(500L, signal(applied = AppliedSubtitle.None))
        assertEquals(SubtitleAction.APPLY, dropped.action)
        assertEquals(1, dropped.attempts)
        assertTrue(dropped.line!!.contains("已应用=否"))

        // 投递之后读回来对上 → 收敛。
        assertEquals(SubtitleAction.NONE, machine.onSignal(700L, signal(applied = appliedOne)).action)
    }

    @Test
    fun `b an engine that lands on the wrong track is re-aligned instead of accepted`() {
        val machine = machine()
        val outcome = machine.onSignal(0L, signal(applied = appliedZero, trackCount = 3))
        assertEquals(SubtitleAction.APPLY, outcome.action)
        assertTrue(outcome.line!!.contains("期望=位置1"))
        assertTrue(outcome.line!!.contains("实际=位置0"))
    }

    // ---------------------------------------------------------------- (c) 渲染层未就绪

    @Test
    fun `c a ready track on a render layer that cannot paint is reported but never re-sent`() {
        val machine = machine()
        // 轨道选对了，但 mpv 还没出画面 / 当前 VO 不画 overlay：再投一次选择没有意义。
        val pending = machine.onSignal(0L, signal(applied = appliedOne, renderReady = false))
        assertEquals(SubtitleAction.NONE, pending.action)
        assertEquals(0, pending.attempts)
        assertTrue(pending.line!!.contains("已应用=否"))
        assertTrue(pending.line!!.contains("原因=渲染层未就绪"))

        // 渲染层就绪：同一份选择，日志翻成"已应用=是"，动作仍然是"无"。
        val painted = machine.onSignal(300L, signal(applied = appliedOne, renderReady = true))
        assertEquals(SubtitleAction.NONE, painted.action)
        assertEquals(0, painted.attempts)
        assertTrue(painted.line!!.contains("已应用=是"))
        assertTrue(painted.line!!.contains("原因=已一致"))
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    fun `desired equals applied means no engine call at all`() {
        val machine = machine()
        repeat(5) { step ->
            val outcome = machine.onSignal(step * 100L, signal(applied = appliedOne))
            assertEquals(SubtitleAction.NONE, outcome.action)
        }
        assertNull(machine.onSignal(999L, signal(applied = appliedOne)).giveUp)
    }

    @Test
    fun `the convergence line is emitted once per state change and never per tick`() {
        val machine = machine()
        val first = machine.onSignal(0L, signal(applied = appliedOne))
        assertTrue(first.line!!.startsWith("字幕就绪：engine=Exo 期望=位置1 实际=位置1"))
        // 同一份状态再来十拍：一行都不打（ticker / onTracksChanged 会反复来）。
        repeat(10) { step ->
            assertNull(machine.onSignal(step * 50L, signal(applied = appliedOne)).line)
        }
    }

    // ---------------------------------------------------------------- 用户 Off 永不被自动打开

    @Test
    fun `a user who turned subtitles off is never switched back on by the aligner`() {
        val machine = machine()
        val closed = signal(
            desired = DesiredSubtitle.Off,
            applied = AppliedSubtitle.Off,
            trackCount = 3,
            reason = "首帧",
        )
        repeat(6) { step ->
            val outcome = machine.onSignal(step * 100L, closed)
            assertEquals(SubtitleAction.NONE, outcome.action)
            assertEquals(0, outcome.attempts)
        }
    }

    @Test
    fun `an engine that ignores the off state is closed again, never opened`() {
        val machine = machine()
        // 期望关闭，引擎却停在第 1 条（例如 mpv 的 sid=auto 先选了一条）：动作是"投递关闭"。
        val outcome = machine.onSignal(0L, signal(desired = DesiredSubtitle.Off, applied = appliedOne))
        assertEquals(SubtitleAction.APPLY, outcome.action)
        assertTrue(outcome.line!!.contains("期望=关闭"))
    }

    // ---------------------------------------------------------------- 重试上限

    @Test
    fun `the sixth signal stops trying and logs the give-up line`() {
        val machine = machine()
        var attempts = 0
        repeat(SubtitleConvergence.MAX_ATTEMPTS) { step ->
            val outcome = machine.onSignal(step * 100L, signal(applied = AppliedSubtitle.None))
            assertEquals(SubtitleAction.APPLY, outcome.action)
            attempts = outcome.attempts
        }
        assertEquals(5, attempts)
        val sixth = machine.onSignal(600L, signal(applied = AppliedSubtitle.None))
        assertEquals(SubtitleAction.GIVE_UP, sixth.action)
        assertTrue(sixth.giveUp!!.startsWith("字幕对齐：放弃（原因=重试上限"))
        assertTrue(sixth.giveUp!!.contains("重试=5"))
        // 锁住之后不再尝试：同一个期望再来多少拍都是"无"，也不会再刷一行放弃。
        val after = machine.onSignal(700L, signal(applied = AppliedSubtitle.None))
        assertEquals(SubtitleAction.NONE, after.action)
        assertNull(after.giveUp)
    }

    @Test
    fun `the retry window closes the loop even when the attempt budget is not spent`() {
        val machine = machine()
        assertEquals(SubtitleAction.WAIT, machine.onSignal(0L, signal(trackCount = 0)).action)
        val expired = machine.onSignal(SubtitleConvergence.WINDOW_MS, signal(trackCount = 0))
        assertEquals(SubtitleAction.GIVE_UP, expired.action)
        assertTrue(expired.giveUp!!.contains("原因=轨道始终未就绪"))
    }

    @Test
    fun `reset re-arms the machine for the next desired track`() {
        val machine = machine()
        repeat(SubtitleConvergence.MAX_ATTEMPTS) { step ->
            machine.onSignal(step * 100L, signal(applied = AppliedSubtitle.None))
        }
        assertEquals(SubtitleAction.GIVE_UP, machine.onSignal(600L, signal(applied = AppliedSubtitle.None)).action)
        machine.reset()
        // 用户手动改字幕 = 新期望：新预算，重新可以投递。
        val fresh = machine.onSignal(700L, signal(desired = positionZero, applied = AppliedSubtitle.None))
        assertEquals(SubtitleAction.APPLY, fresh.action)
        assertEquals(1, fresh.attempts)
    }

    // ---------------------------------------------------------------- 日志形状

    @Test
    fun `the convergence line carries every field the dispatch asks for`() {
        val line = SubtitleConvergence.line(
            signal(
                desired = positionOne,
                applied = AppliedSubtitle.None,
                trackCount = 2,
                renderReady = false,
                reason = "tracks",
                engine = SubtitleEngine.MPV,
            ),
            SubtitleConvergence.REASON_NO_TRACKS,
            attempts = 1,
        )
        assertEquals(
            "字幕就绪：engine=MPV 期望=位置1 实际=无 tracks=2 已应用=否 重试=1 原因=轨道未就绪",
            line,
        )
    }

    @Test
    fun `an off expectation prints as closed rather than as a track`() {
        val line = SubtitleConvergence.line(
            signal(desired = DesiredSubtitle.Off, applied = AppliedSubtitle.Off, trackCount = 3),
            SubtitleConvergence.REASON_SETTLED,
            attempts = 0,
        )
        assertEquals("字幕就绪：engine=Exo 期望=关闭 实际=关闭 tracks=3 已应用=是 重试=0 原因=已一致", line)
    }

    // ---------------------------------------------------------------- 期望字幕的唯一算法

    @Test
    fun `the user's off wins over every automatic answer`() {
        assertEquals(
            DesiredSubtitle.Off,
            desiredSubtitleOf(subtitlesEnabled = true, userClosed = true, explicit = 2, autoPosition = 2),
        )
        assertEquals(
            DesiredSubtitle.Off,
            desiredSubtitleOf(subtitlesEnabled = false, userClosed = false, explicit = null, autoPosition = 0),
        )
    }

    @Test
    fun `an explicit pick outranks the automatic answer and a negative pick is ignored`() {
        assertEquals(
            DesiredSubtitle.Position(2),
            desiredSubtitleOf(subtitlesEnabled = true, userClosed = false, explicit = 2, autoPosition = 0),
        )
        assertEquals(
            DesiredSubtitle.Position(0),
            desiredSubtitleOf(subtitlesEnabled = true, userClosed = false, explicit = -1, autoPosition = 0),
        )
        assertEquals(
            DesiredSubtitle.Off,
            desiredSubtitleOf(subtitlesEnabled = true, userClosed = false, explicit = null, autoPosition = null),
        )
    }

    // ---------------------------------------------------------------- 实际值的反查（引擎 → 面板位置）

    private fun embedded(lang: String?, title: String? = null) = MediaStreamDto(
        type = "Subtitle",
        codec = "subrip",
        language = lang,
        displayTitle = title,
    )

    private fun external(lang: String?, index: Int, title: String? = null) = MediaStreamDto(
        type = "Subtitle",
        index = index,
        codec = "subrip",
        language = lang,
        displayTitle = title,
        deliveryUrl = "/Subtitles/" + index + "/0/Stream.srt",
    )

    @Test
    fun `mpv's current sid is read back as the panel position it maps to`() {
        val streams = listOf(embedded("eng"), external("chi", 3))
        val tracks = listOf(
            MpvSubtitleTrack(id = 1, codec = "subrip", lang = "eng", title = null, external = false),
            MpvSubtitleTrack(id = 2, codec = "subrip", lang = "chi", title = null, external = true),
        )
        assertEquals(0, matchMpvSubtitlePosition(streams, tracks, mpvId = 1))
        assertEquals(1, matchMpvSubtitlePosition(streams, tracks, mpvId = 2))
        // sid=no（null）与"sit 在一条面板对不上的轨上"都不是某个位置。
        assertNull(matchMpvSubtitlePosition(streams, tracks, mpvId = null))
        assertNull(matchMpvSubtitlePosition(streams, tracks, mpvId = 99))
        assertNull(matchMpvSubtitlePosition(streams, emptyList(), mpvId = 1))
    }

    @Test
    fun `exo's selected text group is read back as the panel position it maps to`() {
        val streams = listOf(embedded("eng"), external("chi", 3))
        val groups = listOf(
            ExoTextGroup(id = "0", selected = false, supported = true),
            ExoTextGroup(id = "3", selected = true, supported = true),
        )
        assertEquals(1, matchExoSubtitlePosition(streams, groups))
        // 一个都没选中（文本渲染器什么都没选）：实际是"无"，不是第 0 条。
        assertNull(matchExoSubtitlePosition(streams, groups.map { it.copy(selected = false) }))
        // 设备不支持的组不算"实际在播"。
        assertNull(
            matchExoSubtitlePosition(
                streams,
                listOf(ExoTextGroup(id = "3", selected = true, supported = false)),
            ),
        )
    }
}
