package com.whitebear.emby.ui.screens.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import com.whitebear.emby.core.net.WbLog

/**
 * 开播前的音频能力判定（纯逻辑，可单测）：给定这条片源**全部**音轨的编码，回答两件事 ——
 *
 *  1. 本机 ExoPlayer 至少有一条能解吗？一条都解不了 → 整片交给 mpv（软解）而不是让 ExoPlayer
 *     报「音频格式设备不支持」再静音播下去；
 *  2. 部分能解 → ExoPlayer 照旧，但默认音轨要跳过解不了的那几条（AC3/DTS 在默认位 = 一开播就没声）。
 *
 * 判定本身不碰 Android API：能不能解由调用方注入的探针 [isDecodable] 回答，真实探针是
 * [DeviceAudioDecoders]（MediaCodecList）。这样纯函数这一层在 JVM 单测里可跑，Android 那一层只剩
 * 一次"把解码器清单读成 MIME 集合"的薄壳。
 *
 * 未知编码一律按**不可解**处理（需求）：认不出来的编码既不能保证有声音，也不能当成"应该切 mpv"的
 * 理由 —— 所以它在 [decide] 里算"解不了"，但只有**全部**都解不了时才升到 mpv。
 */
internal object AudioCapability {

    /** 一条音轨：编码名（Emby 的 `ac3` / `dca`… 或 media3 的 MIME）与它是不是片源的默认轨。 */
    data class Track(val codec: String?, val isDefault: Boolean = false)

    /**
     * 判定结果。
     *
     * @param useMpv 一条音轨都解不了 → 本片用 mpv 软解
     * @param defaultIndex 部分可解且当前默认轨解不了 → 该切到哪条（null = 不用动默认轨）
     * @param log 这次判定要打的那一行（null = 全可解，没有可说的）
     * @param usesFfmpeg 本片"能出声"要靠 FFmpeg 扩展软解（[DecodeStrategy] 的音频=FFmpeg软解）
     */
    data class Decision(
        val useMpv: Boolean,
        val defaultIndex: Int? = null,
        val log: String? = null,
        val usesFfmpeg: Boolean = false,
    ) {
        companion object {
            /** 与本次需求无关（没有音轨信息 / 清单读不到）：ExoPlayer 不动、不打日志。 */
            val NONE = Decision(useMpv = false)
        }
    }

    /** 归一化后的编码名。同一条轨在 Emby（`dca`）与 media3（`audio/vnd.dts.hd`）下叫法不同。 */
    val CANONICAL = listOf("ac3", "eac3", "dts", "truehd", "mlp", "flac", "aac", "opus", "vorbis", "alac", "mp3", "pcm")

    /**
     * 每个归一化编码对应的候选 MIME：MediaCodecList 报的是 MIME，Emby 报的是编码名，两边靠这张表对上。
     * 一个编码给多个候选是常态（DTS 有 core 与 HD 两个 MIME，AAC 有 mp4a-latm 与裸 aac）。
     */
    private val MIMES: Map<String, List<String>> = mapOf(
        "ac3" to listOf("audio/ac3"),
        "eac3" to listOf("audio/eac3", "audio/eac3-joc"),
        "dts" to listOf("audio/vnd.dts", "audio/vnd.dts.hd"),
        "truehd" to listOf("audio/true-hd", "audio/x-truehd"),
        // TrueHD 的帧就是 MLP 帧：有的机器只登记 audio/mlp，有的只登记 audio/true-hd。
        "mlp" to listOf("audio/mlp", "audio/x-mlp", "audio/true-hd"),
        "flac" to listOf("audio/flac", "audio/x-flac"),
        "aac" to listOf("audio/mp4a-latm", "audio/aac"),
        "opus" to listOf("audio/opus"),
        "vorbis" to listOf("audio/vorbis", "audio/x-vorbis"),
        "alac" to listOf("audio/alac", "audio/x-alac"),
        "mp3" to listOf("audio/mpeg", "audio/mpeg-l1", "audio/mpeg-l2", "audio/mp3"),
        // 裸 PCM 不走 MediaCodec：AudioTrack 直接吃，所以它恒可解（见 canDecode）。
        "pcm" to listOf("audio/raw"),
    )

    /** Emby 的 codec 名或 media3 的 MIME（`audio/ac3`、`audio/vnd.dts.hd`…）→ 归一化编码名。 */
    fun codecOf(raw: String?): String? {
        val value = raw?.substringAfterLast('/')?.trim()?.lowercase() ?: return null
        return when {
            value.isEmpty() -> null
            value == "ac3" -> "ac3"
            // E-AC3 JOC（Atmos）在 media3 里是 audio/eac3-joc：解码器还是同一个 eac3，别把这一族漏成"未知"。
            value == "eac3" || value.replace('_', '-') == "eac3-joc" ||
                value.replace('_', '-') == "e-ac3-joc" -> "eac3"
            value.startsWith("vnd.dts") || value.startsWith("dts") || value == "dca" -> "dts"
            value == "truehd" || value == "true-hd" || value == "x-truehd" -> "truehd"
            value == "mlp" || value.startsWith("mlp.") || value == "x-mlp" -> "mlp"
            value == "flac" || value == "x-flac" -> "flac"
            value.startsWith("mp4a") || value == "aac" || value.startsWith("aac") -> "aac"
            value == "opus" -> "opus"
            value == "vorbis" || value == "x-vorbis" -> "vorbis"
            value == "alac" || value == "x-alac" -> "alac"
            value == "mpeg" || value == "mp3" || value.startsWith("mpeg-l") -> "mp3"
            value == "raw" || value == "pcm" || value.startsWith("pcm_") -> "pcm"
            else -> null
        }
    }

    /** 一个编码名的候选 MIME；认不出来就是空表（= 不可解，见需求）。 */
    fun mimeCandidates(codec: String?): List<String> = MIMES[codecOf(codec)].orEmpty()

    /** 日志里的名字：认得出用小写编码名，认不出保留原串（片源自己的拼法），空值写"未知"。 */
    fun label(codec: String?): String {
        val canonical = codecOf(codec)
        if (canonical != null) return canonical
        val raw = codec?.trim().orEmpty()
        return if (raw.isEmpty()) "未知" else raw.lowercase()
    }

    /**
     * 判定本体（纯函数）：输入全部音轨与"能不能解"的探针，输出本片走哪个引擎、默认轨切到哪。
     *
     * 四种结局：
     *  - 空列表 → [Decision.NONE]（没有音轨信息不等于"都不能解"，默认引擎不动）；
     *  - 全不可解 → mpv 兜底，日志点名全部编码；
     *  - 全可解且其中至少一条只能靠 FFmpeg 扩展软解 → ExoPlayer + 软解（[Decision.usesFfmpeg]），
     *    日志是需求点名的 `音频能力：eac3 本机无硬解 → FFmpeg 扩展软解可用（不走 mpv）`；
     *  - 部分可解 → ExoPlayer 不动，默认轨避开不可解编码（当前默认轨本来就可解就不切，只留日志）。
     *
     * @param isDecodable 这个编码**最终**解得了吗（本机硬解 **或** FFmpeg 扩展软解）
     * @param isFfmpegOnly 这个编码只有 FFmpeg 扩展能解（本机硬解没有它）—— 只影响日志与
     *   [Decision.usesFfmpeg]，不影响"可解"这个结论本身
     */
    fun decide(
        tracks: List<Track>,
        isDecodable: (String?) -> Boolean,
        isFfmpegOnly: (String?) -> Boolean = { false },
    ): Decision {
        if (tracks.isEmpty()) return Decision.NONE
        val decodable = tracks.map { isDecodable(it.codec) }
        val playable = tracks.filterIndexed { index, _ -> decodable[index] }
        if (playable.isEmpty()) {
            return Decision(useMpv = true, defaultIndex = null, log = mpvFallbackLog(tracks, playable))
        }
        val skipped = tracks.filterIndexed { index, _ -> !decodable[index] }
        if (skipped.isEmpty()) {
            // 全可解：只有"要靠扩展软解"这一件事值得说一句，否则一个字节的日志都没有。
            val soft = tracks.filter { isFfmpegOnly(it.codec) }
            if (soft.isEmpty()) return Decision(useMpv = false, defaultIndex = null, log = null)
            return Decision(
                useMpv = false,
                defaultIndex = null,
                log = softFallbackLog(soft),
                usesFfmpeg = true,
            )
        }
        // 默认轨的位置：Emby 标了 default 的那条，没标就是第一条（与媒体3 的默认选轨一致）。
        val current = tracks.indexOfFirst { it.isDefault }.takeIf { it >= 0 } ?: 0
        val chosen = if (decodable[current]) current else decodable.indexOfFirst { it }
        val target = tracks[chosen]
        return Decision(
            useMpv = false,
            // 当前默认轨本来就可解：不切轨（null），日志仍然说清楚"默认轨避开了哪些编码"。
            defaultIndex = chosen.takeIf { it != current },
            log = skipLog(skipped, chosen, target.codec),
            // 真正会出声的那一条仍是扩展软解：解码策略要说"音频=FFmpeg软解"。
            usesFfmpeg = isFfmpegOnly(target.codec),
        )
    }

    /**
     * `音频能力：eac3 本机无硬解 → FFmpeg 扩展软解可用（不走 mpv）` —— 需求点名的那一行。
     *
     * 这一行就是"不要再把整片踢去 mpv"的取证位：本机没有这族硬件解码器，但扩展能软解，所以引擎
     * 保持 ExoPlayer（硬件视频），音频交给 FFmpeg。
     */
    fun softFallbackLog(soft: List<Track>): String =
        "音频能力：" + soft.map { label(it.codec) }.distinct().joinToString(",") +
            " 本机无硬解 → FFmpeg 扩展软解可用（不走 mpv）"

    /**
     * `音频能力：mpv 兜底（无可用音轨编码=… 本机可解=…）` —— 需求点名的 A2 日志。
     *
     * 从 [decide] 的"全不可解"那一支调用时 [playable] 必为空，所以真机上是"本机可解=无"；
     * 参数留着是因为这一行在排查时也要能回答"设备到底登记了这族里的哪一条"。
     */
    fun mpvFallbackLog(tracks: List<Track>, playable: List<Track>): String {
        val undecodable = tracks.map { label(it.codec) }.distinct().joinToString(",")
        val available = playable.map { label(it.codec) }.distinct().joinToString(",")
        return "音频能力：mpv 兜底（无可用音轨编码=" + undecodable +
            " 本机可解=" + available.ifEmpty { "无" } + "）"
    }

    /** `音频能力：默认音轨避开不可解编码=…（改用=index… ）` —— 需求点名的 A3 日志。 */
    fun skipLog(skipped: List<Track>, index: Int, codec: String?): String =
        "音频能力：默认音轨避开不可解编码=" + skipped.map { label(it.codec) }.distinct().joinToString(",") +
            "（改用=index" + index + "/" + label(codec) + "）"
}

/**
 * 真实探针：本机有没有这个编码的解码器（MediaCodecList 里的音频 MIME 集合）。
 *
 * 只做一次枚举并缓存：PlaybackInfo 到 prepare 之间是主线程，重复枚举会被用户感知成起播慢。
 * 枚举本身失败（厂商 ROM 的 MediaCodecList 偶尔抛 RuntimeException）时 [available] 为 false，
 * 调用方据此**放弃**能力判定 —— 读不到清单就当成"不知道"，不能把整机判成解不了音频。
 */
internal object DeviceAudioDecoders {

    private var cached: Set<String>? = null
    private var failed = false

    /** false = 本机解码器清单读不到，能力判定这一轮不参与决策。 */
    val available: Boolean
        get() = mimes() != null

    /** 这个编码本机解得了吗。未知编码 / 认不出来的 MIME 一律 false（需求：按不可解处理）。 */
    fun canDecode(codec: String?): Boolean {
        val canonical = AudioCapability.codecOf(codec) ?: return false
        // 裸 PCM 由 AudioTrack 直接吃，不需要 MediaCodec 解码器登记。
        if (canonical == "pcm") return true
        val supported = mimes() ?: return false
        return AudioCapability.mimeCandidates(canonical).any { it in supported }
    }

    private fun mimes(): Set<String>? {
        cached?.let { return it }
        if (failed) return null
        val queried = runCatching { query() }.getOrElse { throwable ->
            failed = true
            WbLog.warn(
                "Player",
                "音频能力：读不到本机解码器清单（" + throwable.javaClass.simpleName + "），本轮不做能力判定",
            )
            null
        }
        cached = queried
        return queried
    }

    private fun query(): Set<String> {
        val supported = HashSet<String>()
        val infos: Array<MediaCodecInfo> = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        for (info in infos) {
            if (info.isEncoder || info.isAlias) continue
            for (type in info.supportedTypes) {
                if (type.startsWith("audio/", ignoreCase = true)) supported.add(type.lowercase())
            }
        }
        return supported
    }
}

/**
 * 运行期兜底：ExoPlayer 报**音频解码失败**（4003）时切 mpv 的判定（纯函数，可单测）。
 *
 * "这次失败是不是音频"只从 Tracks 里**被选中**那条音轨的 sampleMimeType 读（"不要用 message 字符串
 * 猜"）—— PlayerViewModel 每次 onTracksChanged 把那个 MIME 记下来，这里只做判定。
 *
 * 只自动重试一次；已经是 mpv 就不再重试（mpv 也解不了时"切 mpv"等于自己切自己），错误交给现有诊断。
 */
internal object AudioFallback {

    /**
     * Media3 的 `ERROR_CODE_DECODING_FAILED`（媒体3 1.11.1 里就是 4003）：**解不出来**。
     * 音频轨没有可用解码器时 ExoPlayer 报的就是这一族，用户看到的那句"该片源音频格式设备不支持"
     * （[PlayerViewModel.AUDIO_UNSUPPORTED_HINT]）跟着一起出现。
     */
    const val AUDIO_DECODE_ERROR_CODE = 4003

    /**
     * @param codec 归一化后的音频编码名（[AudioCapability.label] 的值域）
     * @param retry 这一下要不要去 mpv
     * @param skipReason retry=false 时的原因（进日志）
     */
    data class Plan(val codec: String, val retry: Boolean, val skipReason: String? = null)

    /**
     * 音频解码失败的回退结论；null = 不是这条路径（错误码不是 4003，或选中音轨不是音频 MIME）。
     * 返回 null 不等于"不切 mpv"：非音频的解码失败仍走原有的 DECODING_* 那一族。
     */
    fun plan(
        errorCode: Int,
        selectedAudioMime: String?,
        mpvMode: Boolean,
        retryUsed: Boolean,
    ): Plan? {
        if (errorCode != AUDIO_DECODE_ERROR_CODE) return null
        val canonical = AudioCapability.codecOf(selectedAudioMime) ?: return null
        val codec = AudioCapability.label(canonical)
        if (mpvMode) return Plan(codec, retry = false, skipReason = "已是 mpv 引擎")
        if (retryUsed) return Plan(codec, retry = false, skipReason = "本场已自动重试过一次")
        return Plan(codec, retry = true)
    }

    /** `音频回退：4003 → mpv 位置=… 编码=…` —— 需求点名的 B2 日志。 */
    fun logLine(errorCode: Int, positionMs: Long, codec: String?): String =
        "音频回退：" + errorCode + " → mpv 位置=" + positionMs.coerceAtLeast(0L) + "ms 编码=" + (codec ?: "未知")
}
