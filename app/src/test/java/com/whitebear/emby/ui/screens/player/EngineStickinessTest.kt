package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.player.EngineStickiness.Action
import com.whitebear.emby.ui.screens.player.EngineStickiness.Cause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 引擎粘性：**硬件档失败不换引擎**，只有"这个引擎根本出不了画面"才许兜底。
 *
 * 起因是用户实测：设置里选的是 MPV，诊断面板却写着「mpv硬件档=曾失败 → 引擎=EXO」。这一组断言把新的
 * 规则钉在这里：硬件档那条**没有任何**换引擎的出口；真兜底时必须同时有日志 + 界面提示。
 */
class EngineStickinessTest {

    @Test
    fun hardwareProbeFailureNeverChangesTheEngine() {
        // 无论谁选的 mpv、无论 4K 与否，硬件档失败就只有一个出口：同一引擎内退回软件解码。
        assertEquals(Action.STAY_SOFTWARE, EngineStickiness.resolve(Cause.HARDWARE_PROBE))
        assertEquals(Action.STAY_SOFTWARE, EngineStickiness.resolve(Cause.HARDWARE_PROBE))
        assertNull("引擎没换就不许弹提示（软件解码已有加载层那句）", EngineStickiness.noticeOf(Action.STAY_SOFTWARE))
    }

    @Test
    fun onlyATotalFailureFallsBackToExoPlayer() {
        assertEquals(Action.FALLBACK_EXO, EngineStickiness.resolve(Cause.TOTAL_FAILURE))
        assertEquals(
            "引擎兜底：mpv 无法播放（原因=全部 VO 方案都没出画面）→ 切换到 ExoPlayer",
            EngineStickiness.mpvFallbackLine("全部 VO 方案都没出画面"),
        )
        assertEquals(
            "引擎兜底：mpv 无法播放（原因=未知）→ 切换到 ExoPlayer",
            EngineStickiness.mpvFallbackLine("   "),
        )
    }

    @Test
    fun anExoDecodeFailureSwitchesToMpv() {
        assertEquals(Action.SWITCH_TO_MPV, EngineStickiness.resolve(Cause.EXO_DECODE_FAILURE))
        assertEquals(
            "引擎兜底：ExoPlayer 无法解码（原因=ERROR_CODE_DECODING_FAILED）→ 切换到 MPV",
            EngineStickiness.exoFallbackLine("ERROR_CODE_DECODING_FAILED"),
        )
    }

    @Test
    fun everyEngineSwitchCarriesAOneShotNotice() {
        // 需求：换引擎不能只写在诊断面板里 —— 播放时用户看不到面板。
        assertEquals("MPV 无法播放该片源，已切换到 ExoPlayer", EngineStickiness.noticeOf(Action.FALLBACK_EXO))
        assertEquals("ExoPlayer 无法解码，已切换到 MPV", EngineStickiness.noticeOf(Action.SWITCH_TO_MPV))
        assertEquals("MPV 无法播放该片源，已切换到 ExoPlayer", EngineStickiness.MPV_FALLBACK_NOTICE)
        assertEquals("ExoPlayer 无法解码，已切换到 MPV", EngineStickiness.EXO_FALLBACK_NOTICE)
        assertNull(EngineStickiness.noticeOf(Action.NONE))
    }

    @Test
    fun stayingInMpvLogsThatTheEngineDidNotChange() {
        assertEquals(
            "引擎保持：mpv 硬件档不可用（原因=用户选择 mpv）→ 同一引擎内退回软件解码（hwdec=no，跳过硬件探测）",
            EngineStickiness.keepSoftwareLine("用户选择 mpv"),
        )
        assertEquals(
            "mpv硬件档不可用→mpv 软解（同一引擎内退回软件解码）",
            EngineStickiness.STAY_SOFTWARE_REASON,
        )
    }

    @Test
    fun theSourceLineSaysWhoWantedWhichEngineAndWhyItMoved() {
        // 面板新增那一行：用户选择 / 实际 / 切换原因（没换过就写"未切换"）。
        assertEquals(
            "引擎来源：用户选择=mpv 实际=mpv 切换原因=未切换",
            EngineStickiness.sourceLine(EngineLadder.ENGINE_MPV, actualMpv = true, switchReason = null),
        )
        assertEquals(
            "引擎来源：用户选择=mpv 实际=exo 切换原因=mpv 无法播放（原因=全部 VO 方案都没出画面）",
            EngineStickiness.sourceLine(
                EngineLadder.ENGINE_MPV,
                actualMpv = false,
                switchReason = "mpv 无法播放（原因=全部 VO 方案都没出画面）",
            ),
        )
        assertEquals(
            "引擎来源：用户选择=exo 实际=mpv 切换原因=ExoPlayer 无法解码（error=ERROR_CODE_DECODING_FAILED）",
            EngineStickiness.sourceLine(
                EngineLadder.ENGINE_EXO,
                actualMpv = true,
                switchReason = "ExoPlayer 无法解码（error=ERROR_CODE_DECODING_FAILED）",
            ),
        )
        // 没选过引擎（默认 ExoPlayer）也要能读。
        assertEquals(
            "引擎来源：用户选择=未选择 实际=exo 切换原因=未切换",
            EngineStickiness.sourceLine(null, actualMpv = false, switchReason = "  "),
        )
    }
}
