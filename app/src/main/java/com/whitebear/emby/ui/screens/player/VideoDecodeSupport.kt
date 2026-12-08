package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto

/**
 * 这条片源的视频轨"能不能硬件解码"的判定结果（纯逻辑，可单测）。
 *
 * 三态是刻意的：判不出来时**不能**假装硬件可用（Exo 会黑屏/极慢），也不能假装只能软解（会拒绝一条
 * 本来能硬解的 1080p）。[Unknown] 表示"不归这里判"，调用方按既有阶梯走。
 */
internal sealed class VideoDecodeVerdict {

    /** 硬件解码大概率可用（8-bit H.264，或认得出编码且位深 < 10）：按既有阶梯走，行为不变。 */
    object HardwareLikely : VideoDecodeVerdict()

    /**
     * 本机**没有**这类片源的硬件解码器：只能软件解码。引擎与 mpv 参数都要按软解走
     * （[EngineLadder] 直接选 mpv、[MpvPlayer.forceSoftwareDecode] 跳过硬件档探测）。
     */
    data class SoftwareRequired(
        val reason: String,
        val profile: String?,
        val bitDepth: Int?,
    ) : VideoDecodeVerdict() {

        /** 需求写死的整行：`解码策略：profile=High 10 bitDepth=10 → 软件解码（引擎=mpv，跳过硬件探测）`。 */
        val log: String get() = VideoDecodeSupport.line(profile, bitDepth)
    }

    /** 判不出来：字段全空，或者这条编码的判定不属于这里（HEVC 10-bit 交给既有 HEVC 逻辑）。 */
    object Unknown : VideoDecodeVerdict()
}

/**
 * H.264 High 10（10-bit）**没有 Android 硬件解码器**：高通 OMX/C2 的 AVC 解码器只到 High profile
 * 8-bit。所以"起播卡在加载界面、出画后仍持续丢帧"这类症状的成因不在缓冲参数，而在解码器：
 *
 *  - ExoPlayer 链路只有 FFmpeg **音频**扩展，没有视频软解 —— 面对 High 10 只能硬解，硬解建不起来
 *    （`DecoderInitializationException`）或出画极慢、丢帧；
 *  - mpv 有 FFmpeg 视频软解，1080p10 H.264 7Mbps 解得动，但必须先**明确**禁掉硬件解码（`hwdec=no`），
 *    否则 mpv 会先花几秒试硬件档再回退 —— 那几秒正是用户看到的"卡在加载界面但有声音"。
 *
 * 判据来源有两处（有的服务器只给其一，见 [MediaStreamDto]）：
 *  - `Profile` 字符串：`High 10` / `High10` / `High 4:2:2` / `High 4:4:4`；
 *  - `BitDepth`（或者 profile 串里的 "High 10"）：`>= 10` 就是 10-bit。
 *
 * 编码名要吞下 Emby/Jellyfin 的几种写法：`h264` / `avc1` / `AVC`（HEVC 同理，但那一路不在这里判）。
 */
internal object VideoDecodeSupport {

    /** 判成软件解码的原因（进日志与诊断）。 */
    const val REASON_H264_10BIT = "10-bit H.264 无硬件支持"

    /** 解码策略那一行的前缀（与 [DecodeStrategy.LOG_PREFIX] 同一个前缀，真机 grep 一次就全拿到）。 */
    const val LOG_PREFIX = "解码策略："

    /** 需求写死的尾段。 */
    const val LOG_TAIL = " → 软件解码（引擎=mpv，跳过硬件探测）"

    /**
     * mpv 也起不来时的明确提示（库缺失 / 初始化失败）：绝不静默黑屏。
     * 文案就是需求写死的那一句。
     */
    const val MPV_UNAVAILABLE_HINT = "该片源为 10-bit H.264，本机无硬件解码器且 mpv 不可用"

    /** 位深门槛：`>= 10` 一律软件解码。 */
    const val MIN_SOFTWARE_BIT_DEPTH = 10

    /** 判不出 profile 时的占位（与 [PlayerViewModel] 里 `codec=?` 同一套写法）。 */
    const val UNKNOWN_TEXT = "?"

    /** H.264 家族的编码名写法（Emby 给 `h264`，Jellyfin 有时给 `avc1`，别家给 `AVC`）。 */
    val H264_CODECS = setOf("h264", "avc", "avc1", "avc3", "h.264", "x264")

    /** HEVC 家族：这一路有硬件解码器，10-bit 的判定归既有 HEVC 逻辑（见 [verdict]）。 */
    val HEVC_CODECS = setOf("hevc", "h265", "h.265", "x265")

    /**
     * 只可能出现在 10-bit 档上的 profile 片段（大小写不敏感、允许有无空格两种写法）。
     *
     * `High 4:2:2` / `High 4:4:4` 挂在这里的理由：AVC 的 4:2:2/4:4:4 档规范上就是 10-bit 位深，
     * 而 Android 的 AVC 硬解同样只到 High 8-bit。
     */
    val SOFTWARE_PROFILE_TOKENS = listOf(
        "high 10",
        "high10",
        "high-10",
        "high 4:2:2",
        "high422",
        "high 4:4:4",
        "high444",
    )

    /** 编码名归一：去空白、转小写，`avc1.640032` 这类带点号的写法也算 H.264。 */
    fun codecKey(codec: String?): String? {
        val value = codec?.trim()?.lowercase() ?: return null
        if (value.isEmpty()) return null
        return value
    }

    fun isH264(codec: String?): Boolean {
        val value = codecKey(codec) ?: return false
        if (value in H264_CODECS) return true
        return value.startsWith("avc1") || value.startsWith("avc3")
    }

    fun isHevc(codec: String?): Boolean = codecKey(codec)?.let { it in HEVC_CODECS } ?: false

    /** profile 串里有没有"只可能是 10-bit"的档位。 */
    fun softwareProfile(profile: String?): Boolean {
        val value = profile?.trim()?.lowercase() ?: return false
        if (value.isEmpty()) return false
        return SOFTWARE_PROFILE_TOKENS.any { value.contains(it) }
    }

    /** 从 profile 串里读出位深（`High 10` → 10）；读不出来返回 null。 */
    fun bitDepthFromProfile(profile: String?): Int? {
        val value = profile?.trim()?.lowercase() ?: return null
        if (value.isEmpty()) return null
        if (value.contains("high 10") || value.contains("high10") || value.contains("high-10")) {
            return MIN_SOFTWARE_BIT_DEPTH
        }
        if (value.contains("high 4:2:2") || value.contains("high422") ||
            value.contains("high 4:4:4") || value.contains("high444")
        ) {
            return MIN_SOFTWARE_BIT_DEPTH
        }
        return null
    }

    /**
     * 两处来源合成一个位深：**显式 BitDepth 优先**（服务器直接给了就不用猜），否则从 profile 串解析。
     * 都读不出来 = null（真的不知道，不是"8-bit"）。
     */
    fun effectiveBitDepth(profile: String?, bitDepth: Int?): Int? {
        if (bitDepth != null && bitDepth > 0) return bitDepth
        return bitDepthFromProfile(profile)
    }

    /** 日志里 profile 那一栏：原样（去掉首尾空白），读不到写 [UNKNOWN_TEXT]。 */
    fun profileText(profile: String?): String =
        profile?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN_TEXT

    /**
     * 判定本体。
     *
     * 规则（顺序即需求）：
     *  1. HEVC → [VideoDecodeVerdict.Unknown]：这台设备的 4K HEVC 是硬解，10-bit HEVC 的判定归既有
     *     HEVC 逻辑（[VideoCapability]/[EngineLadder]），这里抢过来会把能硬解的片源按软解处理；
     *  2. H.264 + profile 是 10-bit 档 或 位深 >= 10 → [VideoDecodeVerdict.SoftwareRequired]；
     *  3. H.264 且位深/profile 至少读到一个（说明是 8-bit 档）→ [VideoDecodeVerdict.HardwareLikely]；
     *  4. 其余（认不出的编码、字段全空）→ [VideoDecodeVerdict.Unknown]，由运行时兜底。
     */
    fun verdict(codec: String?, profile: String?, bitDepth: Int?): VideoDecodeVerdict {
        if (isHevc(codec)) return VideoDecodeVerdict.Unknown
        val bits = effectiveBitDepth(profile, bitDepth)
        val softwareProfile = softwareProfile(profile)
        if (!isH264(codec)) return VideoDecodeVerdict.Unknown
        if (softwareProfile || (bits != null && bits >= MIN_SOFTWARE_BIT_DEPTH)) {
            return VideoDecodeVerdict.SoftwareRequired(
                reason = REASON_H264_10BIT,
                profile = profileText(profile),
                bitDepth = bits ?: MIN_SOFTWARE_BIT_DEPTH,
            )
        }
        if (profile.isNullOrBlank() && bits == null) return VideoDecodeVerdict.Unknown
        return VideoDecodeVerdict.HardwareLikely
    }

    /** [MediaStreamDto] → 判定输入（视频轨那一条）。 */
    fun verdictOf(stream: MediaStreamDto?): VideoDecodeVerdict =
        verdict(stream?.codec, stream?.profile, stream?.bitDepth)

    /** 需求写死的整行：`解码策略：profile=High 10 bitDepth=10 → 软件解码（引擎=mpv，跳过硬件探测）`。 */
    fun line(profile: String?, bitDepth: Int?): String =
        LOG_PREFIX + "profile=" + profileText(profile) +
            " bitDepth=" + (bitDepth ?: MIN_SOFTWARE_BIT_DEPTH) +
            LOG_TAIL
}

/**
 * 运行期兜底：字段缺失时看不到 profile/位深，只能从 **ExoPlayer 的实际表现**反推"硬件解不了"。
 *
 * 三条判据（任一成立就值得换一次 mpv 软件解码）：
 *  - ExoPlayer 报 `DecoderInitializationException`（`ERROR_CODE_DECODER_INIT_FAILED`）；
 *  - 首帧超过 [FIRST_FRAME_TIMEOUT_MS]（软解路径由 [SlowStartHint] 放宽，见那一侧）；
 *  - 丢帧率 > [HIGH_DROP_RATE_PERCENT] 且缓冲充足（[MIN_BUFFER_SECONDS] 秒）—— 缓冲不足时的丢帧是
 *    网络问题，换引擎只会把可用缓冲清零。
 *
 * "每场只试一次 + 熔断"复用既有的 [StallSelfHeal]（不新造第二套 breaker）：本对象只出判据与日志行。
 */
internal object HardwareDecodeFallback {

    /** 需求写死的整行前缀。 */
    const val PREFIX = "解码兜底："

    /** 尾段（两个成因共用同一句）。 */
    const val TAIL = " → mpv 软件解码"

    /** 首帧超时：超过它还没有画面就算硬件解不了。 */
    const val FIRST_FRAME_TIMEOUT_MS = 3_000L

    /** 丢帧率门槛（%）：比卡顿自愈的 15% 更严 —— 这条路只在"缓冲充足"时才成立。 */
    const val HIGH_DROP_RATE_PERCENT = 20.0

    /** "缓冲充足"的门槛（秒）：低于它时丢帧也可能来自网络。 */
    const val MIN_BUFFER_SECONDS = 3.0

    /** 成因 1：解码器建不起来（`DecoderInitializationException`）。 */
    const val REASON_DECODER_INIT = "DecoderInitializationException"

    /** 成因 2：首帧超时（文案里带上这一次的门槛，软解路径是 8s）。 */
    const val REASON_FIRST_FRAME = "首帧超时"

    /** 成因 3：丢帧率高而缓冲充足。 */
    const val REASON_DROPS = "丢帧率>" + 20 + "%且缓冲充足"

    /**
     * @param decoderInitFailed ExoPlayer 报的是不是解码器初始化失败
     * @param firstFrameElapsedMs 从 prepare 到现在的耗时；首帧已到就传 null（那条路不再成立）
     * @param firstFrameTimeoutMs 这一次的门槛（[SlowStartHint.timeoutMs]）
     * @param dropRatePercent 累计丢帧率（%）
     * @param bufferSeconds 前方缓冲秒数
     * @return 成因；null = 这次不该兜底
     */
    fun reason(
        decoderInitFailed: Boolean,
        firstFrameElapsedMs: Long?,
        firstFrameTimeoutMs: Long = FIRST_FRAME_TIMEOUT_MS,
        dropRatePercent: Double? = null,
        bufferSeconds: Double? = null,
    ): String? {
        if (decoderInitFailed) return REASON_DECODER_INIT
        if (firstFrameElapsedMs != null && firstFrameElapsedMs >= firstFrameTimeoutMs) {
            return REASON_FIRST_FRAME + "(>" + firstFrameTimeoutMs + "ms)"
        }
        val dropHigh = dropRatePercent != null && dropRatePercent.isFinite() &&
            dropRatePercent > HIGH_DROP_RATE_PERCENT
        val bufferOk = bufferSeconds != null && bufferSeconds.isFinite() &&
            bufferSeconds >= MIN_BUFFER_SECONDS
        if (dropHigh && bufferOk) return REASON_DROPS
        return null
    }

    /** 需求写死的整行：`解码兜底：Exo 首帧超时/解码失败 → mpv 软件解码（原因=…）`。 */
    fun line(reason: String): String = PREFIX + "Exo 首帧超时/解码失败" + TAIL + "（原因=" + reason + "）"
}

/**
 * 起播体感：**软件解码的首帧本来就慢**，所以两条文案要分开：
 *  - 加载层显示 [SOFTWARE_TEXT]（`软件解码中…`），让人知道它在算，不是死了；
 *  - "首帧超时"的门槛在软解路径从 [DEFAULT_TIMEOUT_MS] 放宽到 [SOFTWARE_TIMEOUT_MS]。
 *
 * 非软解路径一个字都没变（3s / 无文案）。
 */
internal object SlowStartHint {

    /** 软解路径加载层那句文案（需求写死）。 */
    const val SOFTWARE_TEXT = "软件解码中…"

    /** 常规路径的首帧超时门槛。 */
    const val DEFAULT_TIMEOUT_MS = HardwareDecodeFallback.FIRST_FRAME_TIMEOUT_MS

    /** 软件解码路径的首帧超时门槛（软解首帧本来就慢，3s 会在首帧前白触发一次）。 */
    const val SOFTWARE_TIMEOUT_MS = 8_000L

    fun timeoutMs(softwareDecode: Boolean): Long =
        if (softwareDecode) SOFTWARE_TIMEOUT_MS else DEFAULT_TIMEOUT_MS

    /** 加载层要显示的那句提示；null = 什么也不加（非软解路径）。 */
    fun hintText(softwareDecode: Boolean): String? =
        if (softwareDecode) SOFTWARE_TEXT else null

    /** 这一拍该不该按"首帧超时"处理。 */
    fun timedOut(waitedMs: Long, softwareDecode: Boolean): Boolean =
        waitedMs >= timeoutMs(softwareDecode)
}
