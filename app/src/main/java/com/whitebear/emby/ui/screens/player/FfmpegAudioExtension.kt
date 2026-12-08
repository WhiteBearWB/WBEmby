package com.whitebear.emby.ui.screens.player

/**
 * Media3 的 FFmpeg 音频扩展（`androidx.media3.decoder.ffmpeg`）在**这一台机器上**到底可不可用、
 * 能软解哪几族编码。
 *
 * 起因：本机 `media_codecs.xml` 里没有 ac3/eac3/dts/truehd 解码器，服务器又没有转码权限，于是
 * 单条 E-AC3 的 4K 片源被 [AudioCapability] 判成"一条音轨都解不了"→ 整片交给 mpv 软解 → 4K 软视频
 * 卡死。扩展的 `.so` 已经打进包（`libffmpegJNI.so`，静态链接），这一层就是让能力判定"看见"它。
 *
 * 两个决定：
 *  - **可用性只在 Android 侧读**（[status]），纯映射 [supports] 不碰 Android，所以 JVM 单测能直接跑；
 *  - 可用性用反射读，不直接 import 该模块的类：media3 的 `FfmpegLibrary` 标了 `@UnstableApi`，
 *    而且 `.so` 没进包时 `Class.forName` 会抛 `ClassNotFoundException`/`UnsatisfiedLinkError` ——
 *    与 [PlayerViewModel] 里"扩展在不在包内"的既有判法保持一致（只靠类名，不靠编译期依赖）。
 */
internal object FfmpegAudioExtension {

    /** 扩展的音频渲染器类名：只有 FFmpeg AAR/JNI 进了包，这个类才存在。 */
    const val RENDERER = "androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer"

    /** 负责加载 `ffmpegJNI` 的库类（版本号也从它读）。 */
    private const val LIBRARY = "androidx.media3.decoder.ffmpeg.FfmpegLibrary"

    /**
     * 扩展能软解的归一化编码（[AudioCapability.CANONICAL] 的值域）。
     *
     * 与 `FfmpegLibrary.getCodecName` 的 mime → decoder 表一一对应：aac / mp3(mpeg) / ac3 /
     * eac3(E-AC3 与 E-AC3 JOC) / truehd / dts(含 DTS-HD/Express，解码器名 dca) / vorbis / opus /
     * amr / flac / alac / pcm_mulaw(alaw)。两点补充：
     *  - `mlp`：TrueHD 的帧就是 MLP 帧，FFmpeg 用同一个 truehd 解码器吃，媒体3 侧没有单独 MIME；
     *  - `pcm`：裸 PCM 由 AudioTrack 直接吃（见 [DeviceAudioDecoders.canDecode]），扩展只是"不反对"。
     * 反过来 AMR 不在这里：它不是 [AudioCapability.CANONICAL] 里的一族，判定层根本认不出来。
     */
    val CODECS: Set<String> = setOf(
        "ac3", "eac3", "dts", "truehd", "mlp", "flac", "aac", "opus", "vorbis", "alac", "mp3", "pcm",
    )

    /**
     * @param available `.so` 加载成功（[status] 的结论）
     * @param version `FfmpegLibrary.getVersion()`（不可用时为 null）
     */
    data class Status(val available: Boolean, val version: String?) {
        companion object {
            /** 扩展不在包内 / `.so` 加载失败：能力判定退回只按 MediaCodecList。 */
            val UNAVAILABLE = Status(available = false, version = null)
        }
    }

    /** 这个编码能不能交给扩展软解。未知编码一律 false（与 [AudioCapability] 同一条要求）。 */
    fun supports(codec: String?, available: Boolean): Boolean =
        available && AudioCapability.codecOf(codec)?.let { it in CODECS } == true

    /**
     * 读一次扩展状态。反射 + runCatching 包住每一步：`.so` 缺失（armeabi-v7a 之外的 ABI、装了别的
     * 版本 APK）时 `LibraryLoader` 会吞掉 `UnsatisfiedLinkError`，这里只需要一个"能不能用"的布尔。
     */
    fun status(): Status {
        val renderer = runCatching { Class.forName(RENDERER) }.isSuccess
        val library = runCatching { Class.forName(LIBRARY) }.getOrNull()
        if (!renderer || library == null) return Status.UNAVAILABLE
        val available = runCatching {
            library.getMethod("isAvailable").invoke(null) as? Boolean
        }.getOrNull() == true
        if (!available) return Status.UNAVAILABLE
        val version = runCatching {
            library.getMethod("getVersion").invoke(null) as? String
        }.getOrNull()
        return Status(available = true, version = version)
    }

    /** `音频扩展：FFmpeg 可用=是 版本=… 模式=ON` —— 需求点名的建播放器日志。 */
    fun logLine(status: Status, mode: String): String =
        "音频扩展：FFmpeg 可用=" + (if (status.available) "是" else "否") +
            " 版本=" + (status.version?.takeIf { it.isNotBlank() } ?: "无") +
            " 模式=" + mode

    /** `.so` 没加载成功时能力判定的那句说明（需求：退回只按 MediaCodecList 判定时必须标明）。 */
    fun unavailableLog(): String = "音频能力：FFmpeg 扩展不可用（libffmpegJNI 未加载）→ 仅按 MediaCodecList 判定"
}
