package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * "mpv 打不开 https 流"这条链路的取证与修复判据回归。
 *
 * 真机证据只到"没有 track-list"这一步就断了，因为 mpv 的网络/容器层日志被前缀过滤丢掉、CA 又不
 * 可能是目录。这里钉住四件事：日志窗口真的会转发 stream/tls/libavformat、配额确实是 30 行、
 * CA 候选只有单文件 PEM 才直接可用、散装 PEM 能被合并成 bundle。
 */
class MpvOpenDiagnosticsTest {

    @get:Rule
    val temporary = TemporaryFolder()

    // ------------------------------------------------------------ A.1 日志窗口

    @Test
    fun `network prefixes are the ones that explain a failed open`() {
        assertTrue(MpvOpenLogPolicy.isNetworkPrefix("stream"))
        // mpv 的子模块前缀：ffmpeg/libavformat 只看第一段。
        assertTrue(MpvOpenLogPolicy.isNetworkPrefix("ffmpeg/libavformat"))
        assertTrue(MpvOpenLogPolicy.isNetworkPrefix("tls"))
        // vo/vd 说明的是解码/输出，回答不了"文件为什么没打开"。
        assertFalse(MpvOpenLogPolicy.isNetworkPrefix("vo/gpu"))
        assertFalse(MpvOpenLogPolicy.isNetworkPrefix("vd"))
    }

    @Test
    fun `errors and warnings are forwarded even from unrelated prefixes`() {
        assertEquals(MpvOpenLogPolicy.LABEL_ERROR, MpvOpenLogPolicy.label("vd", MpvOpenLogPolicy.LEVEL_ERROR, 0))
        assertEquals(MpvOpenLogPolicy.LABEL_WARN, MpvOpenLogPolicy.label("ao", MpvOpenLogPolicy.LEVEL_WARN, 0))
    }

    @Test
    fun `verbose network lines are forwarded because the TLS verdict only exists there`() {
        assertEquals(MpvOpenLogPolicy.LABEL_NET, MpvOpenLogPolicy.label("tls", 10, 0))
        // 非网络前缀的 verbose 行不进 logcat（这也是原来的行为）。
        assertNull(MpvOpenLogPolicy.label("vo/gpu", 10, 0))
    }

    @Test
    fun `the per-open cap silences everything including errors`() {
        val cap = MpvOpenLogPolicy.CAP_PER_OPEN
        assertEquals(MpvOpenLogPolicy.LABEL_ERROR, MpvOpenLogPolicy.label("tls", 40, cap - 1))
        assertNull(MpvOpenLogPolicy.label("tls", 40, cap))
    }

    @Test
    fun `the cap is large enough to survive a whole gpu init sequence`() {
        // 真机证据：30 行刚好停在 "EGL_VERSION=1.5" 后面，把最关键的一段截掉了。
        assertEquals(200, MpvOpenLogPolicy.CAP_PER_OPEN)
        assertTrue(MpvOpenLogPolicy.CAP_PER_OPEN > 30)
    }

    @Test
    fun `the last slots of the quota are kept for egl and gpu evidence`() {
        val near = MpvOpenLogPolicy.CAP_PER_OPEN - 1
        // 配额快满：普通进度行让位（它是 warn 级，配额宽裕时本来会转发）。
        assertEquals(
            MpvOpenLogPolicy.LABEL_WARN,
            MpvOpenLogPolicy.label("cplayer", MpvOpenLogPolicy.LEVEL_WARN, 0, "AV: 00:00:12 / 00:22:10"),
        )
        assertNull(
            MpvOpenLogPolicy.label(
                "cplayer",
                MpvOpenLogPolicy.LEVEL_WARN,
                near,
                "AV: 00:00:12 / 00:22:10",
            ),
        )
        // … 关键行照样进：EGL/GPU/VO/hwdec/mediacodec 都是"卡在哪一层"的判据。
        assertEquals(
            MpvOpenLogPolicy.LABEL_WARN,
            MpvOpenLogPolicy.label("vo/gpu/opengl", MpvOpenLogPolicy.LEVEL_WARN, near, "Initializing GPU context 'android'"),
        )
        assertEquals(
            MpvOpenLogPolicy.LABEL_WARN,
            MpvOpenLogPolicy.label("vo/gpu/opengl", MpvOpenLogPolicy.LEVEL_WARN, near, "EGL_VERSION=1.5 Android META-EGL"),
        )
        assertEquals(
            MpvOpenLogPolicy.LABEL_WARN,
            MpvOpenLogPolicy.label("vd", MpvOpenLogPolicy.LEVEL_WARN, near, "hwdec current is mediacodec"),
        )
        // 错误级永远算关键行。
        assertEquals(MpvOpenLogPolicy.LABEL_ERROR, MpvOpenLogPolicy.label("lavf", 40, near, "Could not open stream"))
    }

    @Test
    fun `priority keys match the whole line case-insensitively`() {
        assertTrue(MpvOpenLogPolicy.isPriority(10, "vo/gpu/opengl: eglInitialize failed"))
        assertTrue(MpvOpenLogPolicy.isPriority(10, "gpu/libmpv: provider"))
        assertTrue(MpvOpenLogPolicy.isPriority(10, "vd: Using hardware decoding (mediacodec-copy)"))
        assertTrue(MpvOpenLogPolicy.isPriority(10, "vo: Could not initialize video chain"))
        // 错误级不看关键字。
        assertTrue(MpvOpenLogPolicy.isPriority(MpvOpenLogPolicy.LEVEL_ERROR, "cplayer: whatever"))
        assertFalse(MpvOpenLogPolicy.isPriority(10, "cplayer: AV: 00:00:12 / 00:22:10"))
    }

    @Test
    fun `a truncated line still says where the boot was stuck`() {
        assertTrue(MpvOpenLogPolicy.truncatedLine().startsWith("mpv[err]="))
        assertEquals(
            "mpv[err]=（配额用尽 200 行，阶段=尚未出首帧(plan=gpu-mc-copy)" +
                " vo-configured=false hwdec-current=no）",
            MpvOpenLogPolicy.truncatedLine(
                cap = 200,
                stage = "尚未出首帧(plan=gpu-mc-copy)",
                voConfigured = false,
                hwdecCurrent = "no",
            ),
        )
        // 读不到读回值 / 读回为空 都不许留空：
        assertTrue(
            MpvOpenLogPolicy.truncatedLine(voConfigured = null, hwdecCurrent = null)
                .contains("vo-configured=null hwdec-current=读回失败"),
        )
        assertTrue(MpvOpenLogPolicy.truncatedLine().contains("阶段=尚未出首帧"))
    }

    @Test
    fun `a forwarded line is greppable with its level label`() {
        assertEquals(
            "mpv[err]=tls: Protocol not found",
            MpvOpenLogPolicy.line(MpvOpenLogPolicy.LABEL_ERROR, "tls", "Protocol not found"),
        )
    }

    // ------------------------------------------------------------ A.2 打开诊断行

    @Test
    fun `the open diagnostic line carries the read-back values and never a blank`() {
        assertEquals(
            "mpv 打开诊断：tls-ca-file=/data/x/mpv-ca-bundle.pem tls-verify=yes demuxer-lavf-o=空" +
                " http 状态=未产生（流从未打开） msg-level=all=v",
            MpvTlsPolicy.openDiagnosticLine(
                tlsCaFile = "/data/x/mpv-ca-bundle.pem",
                tlsVerify = "yes",
                demuxerLavfO = "",
                httpStatus = null,
                msgLevel = "all=v",
            ),
        )
        assertTrue(MpvTlsPolicy.openDiagnosticLine(null, null, null, null).contains("tls-ca-file=读回失败"))
    }

    // ------------------------------------------------------------ B CA 候选

    @Test
    fun `a plain pem file is usable as tls-ca-file and a directory is not`() {
        val file = MpvTlsPolicy.Source("/system/etc/security/cacerts.pem", isFile = true, isDirectory = false, readable = true)
        val dir = MpvTlsPolicy.Source("/system/etc/security/cacerts", isFile = false, isDirectory = true, readable = true)
        assertEquals("/system/etc/security/cacerts.pem", MpvTlsPolicy.pickBundleFile(listOf(dir, file)))
        assertEquals(listOf("/system/etc/security/cacerts"), MpvTlsPolicy.pickCertificateDirectories(listOf(dir, file)))
        // ffmpeg 的 ca_file 只吃单文件，目录必须走 bundle 合并这条路。
        assertNull(MpvTlsPolicy.pickBundleFile(listOf(dir)))
    }

    @Test
    fun `an unreadable candidate is reported instead of silently skipped`() {
        val source = MpvTlsPolicy.Source("/system/etc/security/cacerts", isFile = false, isDirectory = true, readable = false)
        assertEquals("不可读", source.kindText)
        assertFalse(source.usableAsDirectory)
        assertTrue(MpvTlsPolicy.describe(listOf(source)).contains("不可读"))
    }

    // ------------------------------------------------------------ B 散装 PEM 合并

    @Test
    fun `loose system certificates are merged into one pem bundle`() {
        val src = temporary.newFolder("cacerts")
        File(src, "11111111.0").writeText("-----BEGIN CERTIFICATE-----\nAAA\n-----END CERTIFICATE-----\n")
        File(src, "22222222.0").writeText("-----BEGIN CERTIFICATE-----\nBBB\n-----END CERTIFICATE-----\n")
        File(src, "not-a-cert").writeText("hello")
        val out = File(temporary.newFolder("files"), MpvCaBundle.FILE_NAME)

        val result = MpvCaBundle.build(listOf(src), out)!!

        assertEquals(2, result.certCount)
        assertFalse(result.reused)
        assertTrue(out.isFile)
        assertEquals(2, MpvCaBundle.countOccurrences(out.readText(), MpvCaBundle.BEGIN))
    }

    @Test
    fun `an existing bundle is reused instead of rebuilt`() {
        val src = temporary.newFolder("cacerts2")
        File(src, "11111111.0").writeText("-----BEGIN CERTIFICATE-----\nAAA\n-----END CERTIFICATE-----\n")
        val out = File(temporary.newFolder("files2"), MpvCaBundle.FILE_NAME)
        out.writeText("-----BEGIN CERTIFICATE-----\nOLD\n-----END CERTIFICATE-----\n")

        val result = MpvCaBundle.build(listOf(src), out)!!

        assertTrue(result.reused)
        assertTrue(out.readText().contains("OLD"))
    }

    @Test
    fun `a directory without certificates yields no bundle path`() {
        val src = temporary.newFolder("empty")
        File(src, "readme").writeText("no certs here")
        val out = File(temporary.newFolder("files3"), MpvCaBundle.FILE_NAME)

        assertNull(MpvCaBundle.build(emptyList(), out))
        val result = MpvCaBundle.build(listOf(src), out)!!
        assertEquals(0, result.certCount)
        assertFalse(out.exists())
    }

    // ------------------------------------------------------------ B.2 诊断开关

    @Test
    fun `the tls-verify switch needs both the file and a debug build`() {
        val dir = temporary.newFolder("files4")
        assertFalse(MpvTlsDebugSwitch.enabled(dir, debugBuild = true))
        MpvTlsDebugSwitch.switchFile(dir)!!.writeText("")
        assertTrue(MpvTlsDebugSwitch.enabled(dir, debugBuild = true))
        // release 构建永远不认这个文件。
        assertFalse(MpvTlsDebugSwitch.enabled(dir, debugBuild = false))
        assertFalse(MpvTlsDebugSwitch.enabled(null, debugBuild = true))
    }

    @Test
    fun `the verify-off line states the security impact`() {
        val line = MpvTlsPolicy.verifyOffLine()
        assertTrue(line.contains("TLS 校验已关闭（仅用于诊断）"))
        assertTrue(line.contains("中间人"))
    }

    // ------------------------------------------------------------ A.3 end-file

    @Test
    fun `an end-file without any track list is reported as a failed open`() {
        assertEquals(
            "error(推断)",
            MpvEndFileEvidence.reason(fileLoaded = false, trackCount = 0, eofReached = null, everFileLoaded = false),
        )
    }

    @Test
    fun `an end-file on a handle that played before is a stop, not an open failure`() {
        // 换片时 mpv 会给旧文件发 STOP：句柄开过文件，这一代还没 FILE_LOADED，不能写成 error。
        assertEquals(
            "stop(推断)",
            MpvEndFileEvidence.reason(fileLoaded = false, trackCount = 0, eofReached = null, everFileLoaded = true),
        )
    }

    @Test
    fun `an end-file after a real track list is reported as eof`() {
        assertEquals("eof", MpvEndFileEvidence.reason(fileLoaded = true, trackCount = 2, eofReached = true))
        assertEquals("eof(推断)", MpvEndFileEvidence.reason(fileLoaded = true, trackCount = 2, eofReached = null))
    }

    @Test
    fun `the end-file line carries the mpv error text and the track evidence`() {
        assertEquals(
            "mpv end-file：reason=error(推断) error=tls: Protocol not found" +
                "（track-list=0 file-loaded=false eof=null 耗时=5506ms）",
            MpvEndFileEvidence.line(
                reason = "error(推断)",
                error = "tls: Protocol not found",
                trackCount = 0,
                fileLoaded = false,
                eofReached = null,
                elapsedMs = 5506L,
            ),
        )
        assertTrue(MpvEndFileEvidence.line("eof", null, 2, true, true, 1000L).contains("error=无 mpv 错误行"))
    }

    @Test
    fun `the last error line wins over warnings and verbose network lines`() {
        assertEquals(
            "libavformat: Failed to open",
            MpvEndFileEvidence.pickError(
                errors = listOf("libavformat: Failed to open"),
                warnings = listOf("stream: retry"),
                network = listOf("tls: handshake"),
            ),
        )
        assertEquals("stream: retry", MpvEndFileEvidence.pickError(emptyList(), listOf("stream: retry"), listOf("x")))
        assertEquals("tls: handshake", MpvEndFileEvidence.pickError(emptyList(), emptyList(), listOf("tls: handshake")))
        assertNull(MpvEndFileEvidence.pickError(emptyList(), emptyList(), emptyList()))
        // 正常播完时 cplayer 的进度状态行也在网络桶里，不能变成 error=。
        assertNull(
            MpvEndFileEvidence.pickError(
                emptyList(),
                emptyList(),
                listOf("cplayer: AV: 00:12:33 / 00:22:10"),
                networkIsRelevant = false,
            ),
        )
    }
}
