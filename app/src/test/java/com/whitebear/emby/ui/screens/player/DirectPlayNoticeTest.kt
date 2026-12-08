package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "直连 4K、服务器无转码权限"那一行：**只在真的没有退路时出现**。
 *
 * 它存在的唯一理由是让下一个人别再去引擎参数里找原因；写成"凡是 4K 就报"会让真正需要看它的那一场
 * 淹没在噪声里。
 */
class DirectPlayNoticeTest {

    @Test
    fun `a 4k direct play on a server without transcoding says so`() {
        assertEquals(
            "起播限制：直连 4K，服务器无转码权限，无法降低码率",
            DirectPlayNotice.line(
                highLoadVideo = true,
                playMethod = "DirectPlay",
                supportsTranscoding = false,
            ),
        )
    }

    @Test
    fun `direct stream is the same situation`() {
        assertEquals(
            "起播限制：直连 4K，服务器无转码权限，无法降低码率",
            DirectPlayNotice.line(highLoadVideo = true, playMethod = "DirectStream", supportsTranscoding = false),
        )
    }

    @Test
    fun `a server that can transcode has a way out so nothing is printed`() {
        assertNull(DirectPlayNotice.line(highLoadVideo = true, playMethod = "DirectPlay", supportsTranscoding = true))
    }

    @Test
    fun `an already transcoded stream needs no notice`() {
        assertNull(DirectPlayNotice.line(highLoadVideo = true, playMethod = "Transcode", supportsTranscoding = false))
    }

    @Test
    fun `a non 4k source needs no notice`() {
        assertNull(DirectPlayNotice.line(highLoadVideo = false, playMethod = "DirectPlay", supportsTranscoding = false))
        assertNull(DirectPlayNotice.line(highLoadVideo = false, playMethod = null, supportsTranscoding = false))
    }
}
