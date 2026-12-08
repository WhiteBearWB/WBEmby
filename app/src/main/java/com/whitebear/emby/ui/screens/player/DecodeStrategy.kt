package com.whitebear.emby.ui.screens.player

/**
 * 4K/HDR 判据：**软件解码必然跑不动的那些片源**。
 *
 * 需求给的判据是"宽度 ≥ 3000 或高度 ≥ 1600，或 HDR（videoRange=HDR/HLG/DV）"。三个输入都从这里进，
 * 但调用方手上真正有的只有**高度**（Emby 的 `MediaStreams[].Height`）：Droid 的 DTO
 * （core/model/EmbyModels.kt 的 MediaStreamDto）没有反序列化 `Width` 与 `VideoRange`，
 * 而这两个字段不在本次改动的白名单里（ui/screens/player 下）。所以宽度/HDR 传 null：
 *  - 4K 片源（高度 ≥ 1600，如 3840x1604，高度 1604）照样命中 —— 这正是本单的片源；
 *  - 纯 HDR 的 1080p（高度 < 1600）判不出来，仍然按常规阶梯走（先硬件档，见 [voProbeOrder]）。
 *
 * 判据本身写全，是为了 DTO 一补上 `Width`/`VideoRange` 就只改调用点那一行。
 */
internal object HighLoadVideo {

    /** 宽度判据：≥ 3000 就是 4K 级（3840 / 4096 都算）。 */
    const val MIN_WIDTH = 3000

    /** 高度判据：≥ 1600 覆盖 3840x1604、3840x1600、2160 这些 4K 幅面。 */
    const val MIN_HEIGHT = 1600

    /** videoRange 里代表 HDR 的那些取值（大小写不敏感，含 Dolby Vision）。 */
    val HDR_VALUES = listOf("hdr", "hdr10", "hdr10+", "hlg", "dv", "dovi", "dolbyvision", "dolby vision")

    fun isHdr(videoRange: String?): Boolean {
        val value = videoRange?.trim()?.lowercase() ?: return false
        if (value.isEmpty()) return false
        // 只按"包含"判：Emby 有 `HDR`、`HDR10`、`DOVI`、`DolbyVision` 几种写法，还有 `HDR/HLG` 这种复合值。
        return HDR_VALUES.any { value.contains(it) }
    }

    fun isHighLoad(width: Int?, height: Int?, videoRange: String?): Boolean {
        if (width != null && width >= MIN_WIDTH) return true
        if (height != null && height >= MIN_HEIGHT) return true
        return isHdr(videoRange)
    }
}

/**
 * 解码策略（纯函数，可单测）：**这一类片源**该用哪个引擎、要不要静音、界面说什么。
 *
 * 起因是真机症状：4K HDR 片源 + 单条 EAC3 音轨（本机没有 EAC3 解码器）→ 老规则"一条音轨都解不了
 * 就整片交给 mpv"把这台设备推进 mpv **软件视频解码**，4K 软解根本跑不动，用户看到"有声音、画面一直
 * 卡"。而 ExoPlayer 本来能用硬件解 4K HEVC。所以这里的取舍只有一条：
 *
 *  **音轨解不了时，优先保证视频走硬件**。
 *  - mpv 还有可用的硬件档（[VoPlans.hardwareVerdict] != false）→ mpv（硬件视频 + 软件音频）；
 *  - mpv 硬件档在这台机器上确实失败过，且这是 4K/HDR → ExoPlayer（硬件视频）+ **静音**，并且必须
 *    在界面上说出来（[MUTED_HINT]）。绝不退回 4K 软件解码 —— 那等于把画面卡死。
 *  - 非 4K/HDR 且 mpv 硬件档失败：维持老行为（mpv 软解），1080p 软解是来得及的，且能出声。
 *
 * 默认引擎仍然是 ExoPlayer：音轨可解时这里回的就是 EXO，一个字节的行为都没变。
 *
 * 音轨"可解"的口径由 [AudioCapability] 给：本机 MediaCodec **或** Media3 FFmpeg 音频扩展
 * （[FfmpegAudioExtension]）能解就算可解。所以 F1 这种"4K + 单条 E-AC3、本机无 EAC3 硬解"的片源，
 * 只要扩展的 .so 加载成功，结论就是"引擎=EXO 音频=FFmpeg软解" —— 既不静音，也不进 mpv 硬件阶梯；
 * 扩展加载失败（[FfmpegAudioExtension.Status.available] == false）且音轨确实解不了，才回到下面的阶梯。
 */
internal object DecodeStrategy {

    /** 日志前缀：`解码策略：4K/HDR=… 音轨可解=… mpv硬件档=… → 引擎=… 音频=…`。 */
    const val LOG_PREFIX = "解码策略："

    const val AUDIO_HARDWARE = "硬解"
    const val AUDIO_SOFTWARE = "软解"
    const val AUDIO_MUTED = "静音"

    /**
     * 音轨这一场由 **Media3 FFmpeg 音频扩展**软解（本机没有这族的 MediaCodec 解码器）。
     *
     * 与 [AUDIO_SOFTWARE] 分开写：那一个是"整片交给 mpv 的软解"（视频也软），这一个只是音频软解，
     * 视频仍然是 ExoPlayer 的硬件解码 —— 这两件事在用户看到的症状上正好相反（一个卡、一个有画有声）。
     */
    const val AUDIO_FFMPEG = "FFmpeg软解"

    /**
     * 静音那一场的界面提示：一句可操作的话（用户至少知道"没声音"不是坏掉了）。
     * 与运行期那条 `AUDIO_UNSUPPORTED_HINT` 分开：那句劝人去设置里开转码，这句说明这一场已经按
     * "硬件视频优先"处理了。
     */
    const val MUTED_HINT = "此片音轨本机不支持，已用硬件解视频（无声）"

    /**
     * @param engine [EngineLadder.ENGINE_EXO] / [EngineLadder.ENGINE_MPV]
     * @param audio 硬解 / 软解 / 静音 —— 只描述**音频**这一路（视频由 mpv 硬件档或 Exo 硬解承担）
     * @param muted 是否需要把 ExoPlayer 的音轨关掉（静音那一支）
     * @param hint 界面上要显示的一句提示（只有静音时有）
     * @param summary `4K/HDR=… 音轨可解=… mpv硬件档=… → 引擎=… 音频=…`，诊断页与日志共用
     */
    data class Decision(
        val engine: String,
        val audio: String,
        val muted: Boolean,
        val hint: String?,
        val summary: String,
    ) {
        /** 进 logcat 的整行（前缀 + [summary]）。 */
        val log: String get() = LOG_PREFIX + summary
    }

    /**
     * @param ffmpegAudio 音轨"可解"靠的是 FFmpeg 扩展软解（[AudioCapability.Decision.usesFfmpeg]）——
     *   只改日志与 [Decision.audio]，不改引擎：视频依旧是 ExoPlayer 的硬件解码，也不静音。
     */
    fun decide(
        highLoadVideo: Boolean,
        audioPlayable: Boolean,
        mpvHardwareUsable: Boolean?,
        ffmpegAudio: Boolean = false,
    ): Decision {
        val engine: String
        val audio: String
        val muted: Boolean
        when {
            // 音轨可解：默认引擎 ExoPlayer，视频走系统 MediaCodec（这台设备 4K HEVC 是硬解）。
            // 本机没有这族解码器时，音频由 FFmpeg 扩展软解 —— 仍然是 ExoPlayer、仍然不静音。
            audioPlayable -> {
                engine = EngineLadder.ENGINE_EXO
                audio = if (ffmpegAudio) AUDIO_FFMPEG else AUDIO_HARDWARE
                muted = false
            }
            // 音轨解不了 + mpv 硬件档没被否掉（可用 / 未探测）：mpv 硬件视频 + 软件音频，声音画面都有。
            mpvHardwareUsable != false -> {
                engine = EngineLadder.ENGINE_MPV
                audio = AUDIO_SOFTWARE
                muted = false
            }
            // 4K/HDR + mpv 硬件档确实失败：宁可无声也要有画，而且必须是硬件视频。
            highLoadVideo -> {
                engine = EngineLadder.ENGINE_EXO
                audio = AUDIO_MUTED
                muted = true
            }
            // 非 4K/HDR：维持老行为（mpv 软解）。1080p 软解来得及，还能出声。
            else -> {
                engine = EngineLadder.ENGINE_MPV
                audio = AUDIO_SOFTWARE
                muted = false
            }
        }
        return Decision(
            engine = engine,
            audio = audio,
            muted = muted,
            hint = if (muted) MUTED_HINT else null,
            summary = summary(highLoadVideo, audioPlayable, mpvHardwareUsable, engine, audio),
        )
    }

    /** 需求写死的日志格式：`4K/HDR=是/否 音轨可解=是/否 mpv硬件档=可用/曾失败/未探测 → 引擎=EXO|MPV 音频=…`。 */
    fun summary(
        highLoadVideo: Boolean,
        audioPlayable: Boolean,
        mpvHardwareUsable: Boolean?,
        engine: String,
        audio: String,
    ): String = "4K/HDR=" + yesNo(highLoadVideo) +
        " 音轨可解=" + yesNo(audioPlayable) +
        " mpv硬件档=" + VoPlans.hardwareText(mpvHardwareUsable) +
        " → 引擎=" + engineName(engine) +
        " 音频=" + audio

    /** 日志里的引擎名短写（需求：`引擎=<EXO|MPV>`）。 */
    fun engineName(engine: String): String = if (engine == EngineLadder.ENGINE_MPV) "MPV" else "EXO"

    fun yesNo(value: Boolean): String = if (value) "是" else "否"
}

/**
 * 硬解到底有没有在用、跟不跟得上：mpv 的现成属性排成一行片段。
 *
 * 起播日志里已经有 `hwdec-current` 与 `vo-configured`（见 VoProbeState）；这一条补的是**跟不跟得上**
 * —— `estimated-vf-fps` 是解码器实际输出的帧率，`decoder-frame-drop-count` 是解码器丢掉的帧数。
 * 4K 硬解如果掉到个位数 fps、或者 decoder 丢帧一路涨，那就是"硬解在用但撑不住"，与"硬解没用上"
 * （`hwdec-current=no`）是两种完全不同的故障。
 */
internal object DecodeObservability {

    /** 读回失败与"读回 0"要分开：前者是这个构建没有这个属性，后者是真的没丢帧。 */
    const val UNREAD = "读回失败"

    /**
     * 固定格式：`fps=23.98 丢帧(dec/vo)=0/1`。
     *
     * @param fps mpv 的 `estimated-vf-fps`（读不到传 null）
     * @param decoderDrops 解码器丢帧数（`decoder-frame-drop-count`）
     * @param voDrops VO 丢帧数（`frame-drop-count`）
     */
    fun line(fps: Double?, decoderDrops: Int?, voDrops: Int?): String {
        val fpsText = if (fps != null && fps.isFinite() && fps > 0.0) {
            String.format(java.util.Locale.US, "%.2f", fps)
        } else {
            UNREAD
        }
        return "fps=" + fpsText +
            " 丢帧(dec/vo)=" + countText(decoderDrops) + "/" + countText(voDrops)
    }

    private fun countText(value: Int?): String = if (value == null) UNREAD else value.coerceAtLeast(0).toString()
}
