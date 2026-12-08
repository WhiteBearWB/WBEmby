package com.whitebear.emby.ui.screens.player

/**
 * "该片源音频格式设备不支持，可在设置里开启强制转码"（[PlayerViewModel.AUDIO_UNSUPPORTED_HINT]）
 * 这一条提示**该不该出现** —— 纯函数，五个布尔进、一个结论出，单测能直接钉住。
 *
 * 起因是真机上的自相矛盾：用户已经把「强制转码」打开（片源本来就走服务器转码），界面上却还在劝他
 * "到设置里开启强制转码"。另一半同理 —— 本机的 FFmpeg 音频扩展（[FfmpegAudioExtension]）可用时，
 * AC3/E-AC3/DTS/TrueHD 这些"设备解不了"的音轨其实**能**软解出声，再说"设备不支持"就是错的。
 * 第三种同样是用户已经做过选择：设置里那个独立的「强制 FFmpeg 音频解码」
 * （[com.whitebear.emby.core.data.PlaybackPrefs.forceFfmpegAudio]，默认开）表示"音频一律走软解"，
 * 用户已经站在软解这条路上，再劝他去开另一个开关同样是在说他没做过的事。
 *
 * 所以抑制有三条，顺序即优先级（先说你自己的选择，再说机器能力）：
 *  1. `forceTranscode` —— 用户已经开了强制转码，这条提示对他的处境一字不差地反着说；
 *  2. `forceFfmpegAudio` —— 用户已经选了强制 FFmpeg 音频解码，指向设置的劝说对他不成立；
 *  3. `ffmpegAvailable` —— 扩展能在本机软解这一族音轨，不存在"设备不支持"。
 *
 * 但抑制不等于沉默：开了强制 FFmpeg 解码而扩展其实**没加载**（.so 没进包 / ABI 不匹配）的那一场，
 * 用户是"选了软解却没用上"，需要一句准确的话（[PlayerViewModel.AUDIO_FFMPEG_MISSING_HINT]），
 * 而且只在这一场确实不可解、确实会静音时给（[Verdict.showMissingFfmpeg]）—— 能出声的场次依旧是噪音。
 *
 * 抑制时同时给出**人话理由**（[Verdict.suppressionLog]），真机 logcat 上一眼能认出是哪一条在起作用。
 */
internal object AudioUnsupportedHint {

    /** [FfmpegAudioExtension.status] 的 `available` 为真。 */
    const val REASON_FFMPEG_AVAILABLE = "FFmpeg 扩展可用"

    /** [com.whitebear.emby.core.data.PlaybackPrefs.forceTranscode] 为真。 */
    const val REASON_FORCE_TRANSCODE = "已开强制转码"

    /**
     * [com.whitebear.emby.core.data.PlaybackPrefs.forceFfmpegAudio] 为真：用户已经选了软解路线。
     *
     * 优先级排在 [REASON_FORCE_TRANSCODE] 之后、[REASON_FFMPEG_AVAILABLE] 之前 —— 三个都成立时日志只
     * 写"用户最外侧的那次选择"（转码发生在服务器端，比本机软解更早决定这一场怎么播）。
     */
    const val REASON_FORCE_FFMPEG = "已开强制 FFmpeg 解码"

    const val LOG_PREFIX = "音频提示：抑制"

    /**
     * 开了「强制 FFmpeg 音频解码」而扩展其实没加载的那一场要说的话（[Verdict.showMissingFfmpeg]）。
     *
     * 它和 [PlayerViewModel.AUDIO_UNSUPPORTED_HINT] 是互斥的两句：那句劝人开转码，这句只指诊断 ——
     * 用户选的本来就是软解，缺的是扩展本身，再劝他开任何开关都是错的。放在这里（而不是 ViewModel 的
     * private companion）是因为"该说哪一句"由本对象的判定决定，单测也就能把文案一起钉住。
     */
    const val AUDIO_FFMPEG_MISSING_HINT = "FFmpeg 音频扩展未加载，音频可能无法解码"

    /** [Verdict.showMissingFfmpeg] 为真时那行日志。 */
    const val LOG_FFMPEG_MISSING = "音频提示：FFmpeg 未加载（扩展不可用）"

    /**
     * @param show 这一次要不要弹"音频格式设备不支持"那句话
     * @param suppressionReason 被抑制的理由（null = 没被抑制；也 null 时表示这一场本来就不该有这句提示）
     * @param showMissingFfmpeg 要不要改弹"FFmpeg 音频扩展未加载"那句（与 [show] 互斥）
     */
    data class Verdict(
        val show: Boolean,
        val suppressionReason: String?,
        val showMissingFfmpeg: Boolean = false,
    ) {
        /** `音频提示：抑制（原因=已开强制转码）`；没被抑制时为 null（调用方就不打日志）。 */
        val suppressionLog: String?
            get() = suppressionReason?.let { reason -> LOG_PREFIX + "（原因=" + reason + "）" }

        /** `音频提示：FFmpeg 未加载（扩展不可用）`；不需要这句话时为 null。 */
        val missingLog: String?
            get() = LOG_FFMPEG_MISSING.takeIf { showMissingFfmpeg }
    }

    /**
     * @param forceTranscode 设置里「强制转码」开着（片源本来就交给服务器转码）
     * @param forceFfmpegAudio 设置里「强制 FFmpeg 音频解码」开着（用户已选软解，默认就是开）
     * @param ffmpegAvailable 本机 [FfmpegAudioExtension.status] 可用（能软解 AC3/E-AC3/DTS/TrueHD…）
     * @param audioUnsupported 这一场片源里确实有设备不认识的音轨（否则这两句提示从头就没道理）
     * @param audioPlayable 这一场不是"一条音轨都解不了"（那种场次由 [DecodeStrategy.MUTED_HINT] 解释，
     *   两句话叠在一起等于什么都没说清）
     */
    fun evaluate(
        forceTranscode: Boolean,
        forceFfmpegAudio: Boolean,
        ffmpegAvailable: Boolean,
        audioUnsupported: Boolean,
        audioPlayable: Boolean,
    ): Verdict {
        val reason = when {
            forceTranscode -> REASON_FORCE_TRANSCODE
            forceFfmpegAudio -> REASON_FORCE_FFMPEG
            ffmpegAvailable -> REASON_FFMPEG_AVAILABLE
            else -> null
        }
        // 开了软解却没用上：这一场既不可解又会静音时，才换成一句说得出原因的话（否则仍是噪音）。
        val missing = forceFfmpegAudio && !ffmpegAvailable && audioUnsupported && !audioPlayable
        if (reason != null) {
            // 只在"本来会弹这句话"的场次打抑制日志，别的场次本来就没这句话。
            return Verdict(
                show = false,
                suppressionReason = reason.takeIf { audioUnsupported },
                showMissingFfmpeg = missing,
            )
        }
        return Verdict(
            show = audioUnsupported && audioPlayable,
            suppressionReason = null,
            showMissingFfmpeg = missing,
        )
    }
}
