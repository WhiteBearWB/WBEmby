package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.player.AudioUnsupportedHint.REASON_FFMPEG_AVAILABLE
import com.whitebear.emby.ui.screens.player.AudioUnsupportedHint.REASON_FORCE_FFMPEG
import com.whitebear.emby.ui.screens.player.AudioUnsupportedHint.REASON_FORCE_TRANSCODE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「音频格式不支持，请到设置里开启强制转码」这条提示的**显示判据**。
 *
 * 真机症状是它自相矛盾 —— 用户已经把「强制转码」打开了、或者已经把「强制 FFmpeg 音频解码」打开了，
 * 界面还在劝他去开另一个开关。判定被抽成纯函数 [AudioUnsupportedHint.evaluate]，这里把五个布尔的全
 * 组合（32 种）逐个钉死，再单独钉优先级、第二条提示与日志行。
 */
class AudioUnsupportedHintTest {

    private fun evaluate(
        forceTranscode: Boolean = false,
        forceFfmpegAudio: Boolean = false,
        ffmpegAvailable: Boolean = false,
        audioUnsupported: Boolean = true,
        audioPlayable: Boolean = true,
    ) = AudioUnsupportedHint.evaluate(
        forceTranscode,
        forceFfmpegAudio,
        ffmpegAvailable,
        audioUnsupported,
        audioPlayable,
    )

    // ------------------------------------------------------------------ 真值表：五个布尔的全组合

    @Test
    fun `the truth table over all five booleans`() {
        listOf(false, true).forEach { forceTranscode ->
            listOf(false, true).forEach { forceFfmpegAudio ->
                listOf(false, true).forEach { ffmpegAvailable ->
                    listOf(false, true).forEach { audioUnsupported ->
                        listOf(false, true).forEach { audioPlayable ->
                            val label = "forceTranscode=" + forceTranscode +
                                " forceFfmpegAudio=" + forceFfmpegAudio +
                                " ffmpegAvailable=" + ffmpegAvailable +
                                " audioUnsupported=" + audioUnsupported +
                                " audioPlayable=" + audioPlayable
                            val verdict = evaluate(
                                forceTranscode = forceTranscode,
                                forceFfmpegAudio = forceFfmpegAudio,
                                ffmpegAvailable = ffmpegAvailable,
                                audioUnsupported = audioUnsupported,
                                audioPlayable = audioPlayable,
                            )
                            // 原句：没有任何一条抑制成立、片源确实有设备不认识的音轨、这一场又不是静音。
                            assertEquals(
                                label,
                                !forceTranscode && !forceFfmpegAudio && !ffmpegAvailable &&
                                    audioUnsupported && audioPlayable,
                                verdict.show,
                            )
                            // 第二条：开了强制 FFmpeg 解码但扩展没加载，且这一场确实不可解 + 会静音。
                            assertEquals(
                                label,
                                forceFfmpegAudio && !ffmpegAvailable && audioUnsupported && !audioPlayable,
                                verdict.showMissingFfmpeg,
                            )
                            // 抑制理由：只在"本来会弹原句"的场次才给，且按固定优先级取一条。
                            val expectedReason = when {
                                forceTranscode -> REASON_FORCE_TRANSCODE
                                forceFfmpegAudio -> REASON_FORCE_FFMPEG
                                ffmpegAvailable -> REASON_FFMPEG_AVAILABLE
                                else -> null
                            }
                            assertEquals(label, if (audioUnsupported) expectedReason else null, verdict.suppressionReason)
                            assertEquals(
                                label,
                                verdict.suppressionReason?.let { "音频提示：抑制（原因=" + it + "）" },
                                verdict.suppressionLog,
                            )
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 逐条：三条抑制理由

    @Test
    fun `force transcode suppresses the hint and says so`() {
        val verdict = evaluate(forceTranscode = true)
        assertFalse("已经开了强制转码就不许再劝他开", verdict.show)
        assertEquals(REASON_FORCE_TRANSCODE, verdict.suppressionReason)
        // 需求量名的那行日志。
        assertEquals("音频提示：抑制（原因=已开强制转码）", verdict.suppressionLog)
    }

    @Test
    fun `force ffmpeg audio suppresses the hint and says so`() {
        // 用户已经选了软解路线（默认就是开）：再劝他"去设置里开转码"是他没做过的事。
        val verdict = evaluate(forceFfmpegAudio = true)
        assertFalse(verdict.show)
        assertEquals(REASON_FORCE_FFMPEG, verdict.suppressionReason)
        assertEquals("音频提示：抑制（原因=已开强制 FFmpeg 解码）", verdict.suppressionLog)
    }

    @Test
    fun `an available ffmpeg extension suppresses the hint and says so`() {
        // 扩展可用 = 这一族音轨能软解出声，"设备不支持"是错的。
        val verdict = evaluate(ffmpegAvailable = true)
        assertFalse(verdict.show)
        assertEquals(REASON_FFMPEG_AVAILABLE, verdict.suppressionReason)
        assertEquals("音频提示：抑制（原因=FFmpeg 扩展可用）", verdict.suppressionLog)
    }

    // ------------------------------------------------------------------ 优先级：三条同时成立时只写一条

    @Test
    fun `the suppression reason has a fixed priority`() {
        // 三条全开：取最外侧的那次用户选择（转码发生在服务器端，比本机软解更早决定这一场怎么播）。
        assertEquals(
            REASON_FORCE_TRANSCODE,
            evaluate(
                forceTranscode = true,
                forceFfmpegAudio = true,
                ffmpegAvailable = true,
            ).suppressionReason,
        )
        // 软解开关与扩展可用：取"用户自己的选择"，不是机器能力。
        assertEquals(
            REASON_FORCE_FFMPEG,
            evaluate(forceFfmpegAudio = true, ffmpegAvailable = true).suppressionReason,
        )
        // 只有扩展可用时才轮到机器能力。
        assertEquals(REASON_FFMPEG_AVAILABLE, evaluate(ffmpegAvailable = true).suppressionReason)
    }

    // ------------------------------------------------------------------ 第二条：开了软解却没用上

    @Test
    fun `force ffmpeg audio with a missing extension shows the other sentence`() {
        // 真实场景：默认开着「强制 FFmpeg 音频解码」，而 .so 没进包 / ABI 不匹配，这一场音轨全解不了。
        val verdict = evaluate(forceFfmpegAudio = true, audioUnsupported = true, audioPlayable = false)
        assertFalse("原来那句已经不成立了（他开的是 FFmpeg，不是转码）", verdict.show)
        assertTrue(verdict.showMissingFfmpeg)
        // 这条文案自己也要钉住：它说的是"扩展没加载"，不再劝任何开关。
        assertEquals(
            "FFmpeg 音频扩展未加载，音频可能无法解码",
            AudioUnsupportedHint.AUDIO_FFMPEG_MISSING_HINT,
        )
        assertEquals("音频提示：FFmpeg 未加载（扩展不可用）", verdict.missingLog)
        // 抑制日志仍在（"已开强制 FFmpeg 解码"），真机上一眼能看出是这条在起作用。
        assertEquals("音频提示：抑制（原因=已开强制 FFmpeg 解码）", verdict.suppressionLog)
    }

    @Test
    fun `the missing extension sentence is not shown when this scene can still make sound`() {
        // 能出声的场次再多一句"可能无法解码"就是噪音。
        assertFalse(evaluate(forceFfmpegAudio = true, audioPlayable = true).showMissingFfmpeg)
        // 扩展其实在包里时也不该说"未加载"。
        assertFalse(evaluate(forceFfmpegAudio = true, ffmpegAvailable = true, audioPlayable = false).showMissingFfmpeg)
        // 没开软解开关的场次与这句话无关。
        assertFalse(evaluate(forceFfmpegAudio = false, audioPlayable = false).showMissingFfmpeg)
        assertNull(evaluate(forceFfmpegAudio = true, audioPlayable = true).missingLog)
    }

    // ------------------------------------------------------------------ 没被抑制的那一半

    @Test
    fun `a decodable track with nothing to suppress shows the hint`() {
        val verdict = evaluate()
        assertTrue("设备确实解不了、两个开关都没开、扩展也不可用 → 该劝他开", verdict.show)
        assertNull(verdict.suppressionReason)
        assertNull("没抑制就不打抑制日志", verdict.suppressionLog)
        assertFalse("不是那个场景就不该出现第二条", verdict.showMissingFfmpeg)
        assertNull(verdict.missingLog)
    }

    @Test
    fun `nothing is shown when the source has no undecodable track`() {
        listOf(false, true).forEach { forceTranscode ->
            listOf(false, true).forEach { forceFfmpegAudio ->
                listOf(false, true).forEach { ffmpegAvailable ->
                    assertFalse(
                        evaluate(
                            forceTranscode = forceTranscode,
                            forceFfmpegAudio = forceFfmpegAudio,
                            ffmpegAvailable = ffmpegAvailable,
                            audioUnsupported = false,
                        ).show,
                    )
                }
            }
        }
        // 抑制日志也只在"本来会弹这句"的场次才值得打。
        assertNull(evaluate(forceTranscode = true, audioUnsupported = false).suppressionLog)
        assertNull(evaluate(forceFfmpegAudio = true, audioUnsupported = false).suppressionLog)
    }

    @Test
    fun `an unplayable track is explained by the muted hint instead`() {
        // 一条音轨都解不了的那一场由 DecodeStrategy.MUTED_HINT 说明，两句话叠在一起等于没说清。
        assertFalse(evaluate(audioPlayable = false).show)
        // 这一场也不是"抑制"（没有理由行），只是这句话本来就不该出现。
        assertNull(evaluate(audioPlayable = false).suppressionLog)
        // 但要给的普通提示不能被吞掉：什么都没开、扩展也不可用、音频不可解，仍是那句原话。
        // （audioPlayable=false 这一场由 MUTED_HINT 负责，这里钉的是 audioPlayable=true 的那一半。）
        assertTrue(evaluate(audioUnsupported = true, audioPlayable = true, ffmpegAvailable = false).show)
    }
}
