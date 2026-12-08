package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样行里 VO 初始化状态的格式回归。
 *
 * 真机证据停在 `vo/gpu/opengl: Initializing GPU context 'android'` + `EGL_VERSION=1.5`：EGL 之后到底
 * 有没有建出 GL context、有没有真的输出，日志里一个字都没有。这一行就是补那段证据的：全部字段都是
 * mpv 的**读回值**，"读回失败"和"空"必须分得开。
 */
class VoProbeStateTest {

    @Test
    fun `one line carries every vo init field`() {
        assertEquals(
            "vo-configured=false vo=gpu gpu-context=android gpu-api=opengl" +
                " hwdec=mediacodec-copy hwdec-current=no video-out-params=1920x1080 vid=1",
            VoProbeState.fields(
                voConfigured = false,
                vo = "gpu",
                gpuContext = "android",
                gpuApi = "opengl",
                hwdec = "mediacodec-copy",
                hwdecCurrent = "no",
                outWidth = 1920,
                outHeight = 1080,
                vid = "1",
            ),
        )
    }

    @Test
    fun `an unreadable read-back is not reported as an empty value`() {
        val line = VoProbeState.fields(null, null, null, null, null, null, 0, 0, null)
        assertTrue(line.contains("vo-configured=null"))
        assertTrue(line.contains("vo=读回失败"))
        assertTrue(line.contains("hwdec-current=读回失败"))
        assertTrue(line.contains("video-out-params=0x0"))
        assertTrue(line.contains("vid=null"))
    }

    @Test
    fun `a blank read-back is reported as empty rather than missing`() {
        assertTrue(VoProbeState.fields(true, "", "", "", "", "", 1280, 720, " ").contains("vo=空"))
        assertTrue(VoProbeState.valueOrUnread(null) == VoProbeState.UNREAD)
        assertTrue(VoProbeState.valueOrUnread(" ") == VoProbeState.EMPTY)
        assertTrue(VoProbeState.valueOrUnread("gpu") == "gpu")
    }
}
