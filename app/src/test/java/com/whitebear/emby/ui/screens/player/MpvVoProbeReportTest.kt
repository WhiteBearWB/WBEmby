package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MPV 那两行取证的**逐字**证据：字段顺序、方案顺序、原因取首条有效行并截 80 字。
 *
 * 真机现场只有 `mpvVideoSupported=false` 这一句结论，没有任何一行说清是哪个 VO 方案挂的、挂在哪一步。
 * 这一组用例把"下一份日志里能看到什么"钉死，免得下一轮又靠猜。
 */
class MpvVoProbeReportTest {

    @Test
    fun summaryLineIsByteExactAndKeepsProbeOrder() {
        val line = MpvVoProbeReport.line(
            listOf(
                MpvVoProbeReport.Entry("embed-mc", MpvVoProbeReport.RESULT_FAILED, "vo/mediacodec_embed: Could not create decoder"),
                MpvVoProbeReport.Entry("gpu-mc", MpvVoProbeReport.RESULT_FAILED, "vo/gpu/android: Failed to create OpenGL context"),
                MpvVoProbeReport.Entry("gpu-soft", MpvVoProbeReport.RESULT_FAILED, null),
                MpvVoProbeReport.Entry("embed-no", MpvVoProbeReport.RESULT_NOT_TRIED),
            ),
        )

        assertEquals(
            "mpv VO 探测：plan=embed-mc 结果=失败(原因=vo/mediacodec_embed: Could not create decoder)" +
                " plan=gpu-mc 结果=失败(原因=vo/gpu/android: Failed to create OpenGL context)" +
                " plan=gpu-soft 结果=失败(原因=无有效行)" +
                " plan=embed-no 结果=未试",
            line,
        )
    }

    @Test
    fun fieldOrderInsideOneSegmentIsFixed() {
        val segment = MpvVoProbeReport.segment(
            MpvVoProbeReport.Entry("gpu", MpvVoProbeReport.RESULT_FAILED, "vo/gpu: nope"),
        )
        assertEquals("plan=gpu 结果=失败(原因=vo/gpu: nope)", segment)
        // 顺序本身就是判据：plan → 结果 → 原因，读一行就能对上方案表。
        assertTrue(segment, segment.indexOf("plan=") < segment.indexOf(" 结果="))
        assertTrue(segment, segment.indexOf(" 结果=") < segment.indexOf("(原因="))
    }

    @Test
    fun causeTakesTheFirstValidLineAndCapsAt80Chars() {
        val raw = "\n   \n" +
            "vo/gpu/android: Failed to create OpenGL context for config 0x1\n" +
            "cplayer: Could not initialize video chain.\n"
        assertEquals(
            "vo/gpu/android: Failed to create OpenGL context for config 0x1",
            MpvVoProbeReport.cause(raw),
        )

        val long = "vo/gpu: " + "x".repeat(200)
        assertEquals(MpvVoProbeReport.CAUSE_CHARS, MpvVoProbeReport.cause(long).length)
        // 截断之后再拼进汇总行：整行仍然是"plan=… 结果=失败(原因=…)"，不会被换行打断。
        val line = MpvVoProbeReport.line(
            listOf(MpvVoProbeReport.Entry("gpu", MpvVoProbeReport.RESULT_FAILED, long)),
        )
        assertTrue(line, !line.contains('\n'))
        assertTrue(line, line.startsWith("mpv VO 探测：plan=gpu 结果=失败(原因=vo/gpu: "))
    }

    @Test
    fun causeIsHonestWhenThereIsNoUsableLine() {
        assertEquals(MpvVoProbeReport.NO_CAUSE, MpvVoProbeReport.cause(null))
        assertEquals(MpvVoProbeReport.NO_CAUSE, MpvVoProbeReport.cause(""))
        assertEquals(MpvVoProbeReport.NO_CAUSE, MpvVoProbeReport.cause("\n\n   \n...\n---"))
        assertEquals("重建失败", MpvVoProbeReport.cause("  重建失败  "))
    }

    @Test
    fun envLinePinsSurfaceVoHwdecScreenAndDeviceInOrder() {
        val line = MpvVoProbeReport.envLine(
            surface = MpvInitOrder.SURFACE_READY,
            vo = "gpu",
            hwdec = "mediacodec",
            screen = MpvVoProbeReport.screenText(3840, 2160, 59.94f),
            device = MpvVoProbeReport.deviceText("TCL MT5879 CN"),
        )

        assertEquals(
            "mpv 环境：surface=已就绪 vo=gpu hwdec=mediacodec 屏幕=3840x2160@59.9 设备=tcl_mt5879_cn",
            line,
        )
        var last = -1
        for (marker in FIELDS) {
            val at = line.indexOf(marker)
            assertTrue(marker + " 不在这一行里：" + line, at >= 0)
            assertTrue(marker + " 的顺序错了：" + line, at > last)
            last = at
        }
    }

    @Test
    fun screenAndDeviceDegradeToQuestionMarkInsteadOfZero() {
        assertEquals("1920x1080@60", MpvVoProbeReport.screenText(1920, 1080, 60f))
        assertEquals("1920x1080@?", MpvVoProbeReport.screenText(1920, 1080, null))
        assertEquals("1920x1080@?", MpvVoProbeReport.screenText(1920, 1080, 0f))
        assertEquals(MpvVoProbeReport.UNKNOWN_DEVICE, MpvVoProbeReport.deviceText(null))
        assertEquals(MpvVoProbeReport.UNKNOWN_DEVICE, MpvVoProbeReport.deviceText("   "))
        assertEquals("tcl_mt5879_cn", MpvVoProbeReport.deviceText(" tcl  mt5879-cn "))
    }

    private companion object {
        val FIELDS = listOf("mpv 环境：surface=", " vo=", " hwdec=", " 屏幕=", " 设备=")
    }
}
