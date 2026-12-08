package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 起播时间线：**一次播放一行**，字段顺序固定，回答"这段时间花在哪一段"。
 *
 * 用户报的"卡在加载界面、背景有声音、后来画面出来了还在卡"在这一行里能被拆成四段：
 *  - 点击到PlaybackInfo：接口 + 选源 + 二次请求（服务器慢、版本选择各占多少）；
 *  - PlaybackInfo到引擎start：拼地址、建引擎（ExoPlayer 构建 / libmpv 句柄）；
 *  - start到音频首帧：起播后多久"有声音"；
 *  - start到画面首帧：起播后多久"有画面"—— 两者之差就是用户说的"有声无画"。
 *
 * 读不到的项一律写 [UNKNOWN]，**绝不补 0**：0ms 是一个真实测量值（"立即就绪"），而"这一场没读到"
 * 是另一件事，两者混在一起时任何一次对照都会得到相反结论。所以缺证据就是 null，日志里落成"未知"。
 *
 * 纯函数（不碰 Handler / 播放器）：真机那条链挂在两个引擎的回调上，进不了单测；能进单测的恰恰是
 * "字段顺序"与"未知兜底"这两条，改错一次就再也对不上前后两版日志。
 */
internal object StartupTimeline {

    /** 日志前缀（tag 仍是 Player）。 */
    const val PREFIX = "起播时间线："

    /** 没有证据时的取值。不能用 0 / "-" / "null"：那三个都会读成一个数。 */
    const val UNKNOWN = "未知"

    const val ENGINE_EXO = "exo"
    const val ENGINE_MPV = "mpv"

    /**
     * 一行的全部输入。除 [engine] 外每一段都可能是 null（这一场没采到），
     * 由 [line] 统一翻译成 [UNKNOWN]。
     */
    data class Marks(
        val engine: String,
        val itemId: String? = null,
        val clickToPlaybackInfoMs: Long? = null,
        val playbackInfoToEngineStartMs: Long? = null,
        val startToAudioFirstFrameMs: Long? = null,
        val startToPictureFirstFrameMs: Long? = null,
        /** 视频解码器：ExoPlayer 的 MediaCodec 名，或 mpv 的 hwdec-current 读回值。 */
        val decoder: String? = null,
        /** 输出分辨率 3840x1604（引擎读回值，不是片源声明值）。 */
        val resolution: String? = null,
        /** 服务器给的码率（bit/s）。 */
        val bitrateBitsPerSecond: Long? = null,
        /** 本场在播的音轨：E-AC3 5.1(eng)。 */
        val audioTrack: String? = null,
    )

    /**
     * 固定格式（字段顺序即需求顺序，单测钉住）：
     * 起播时间线：engine=exo itemId=… 点击到PlaybackInfo=…ms PlaybackInfo到引擎start=…ms
     *  start到音频首帧=…ms start到画面首帧=…ms 解码器=… 分辨率=… 码率=… 音频轨=…
     */
    fun line(marks: Marks): String = PREFIX +
        "engine=" + engineText(marks.engine) +
        " itemId=" + field(marks.itemId) +
        " 点击到PlaybackInfo=" + msText(marks.clickToPlaybackInfoMs) +
        " PlaybackInfo到引擎start=" + msText(marks.playbackInfoToEngineStartMs) +
        " start到音频首帧=" + msText(marks.startToAudioFirstFrameMs) +
        " start到画面首帧=" + msText(marks.startToPictureFirstFrameMs) +
        " 解码器=" + field(marks.decoder) +
        " 分辨率=" + field(marks.resolution) +
        " 码率=" + bitrateText(marks.bitrateBitsPerSecond) +
        " 音频轨=" + field(marks.audioTrack)

    /** 812ms；null / 负数 → [UNKNOWN]（负数是"基线在起点之后"的坏数据，不当成 0）。 */
    fun msText(value: Long?): String =
        if (value == null || value < 0L) UNKNOWN else value.toString() + "ms"

    /** 两拍之间的毫秒差；任一端没有有效时刻（<=0）就是 null，而不是把 0 当成"点击时刻"。 */
    fun deltaMs(start: Long, end: Long): Long? =
        if (start <= 0L || end <= 0L || end < start) null else end - start

    /** 23.5Mbps；0 / 负数 / null（服务器没报码率）→ [UNKNOWN]。 */
    fun bitrateText(bitsPerSecond: Long?): String {
        if (bitsPerSecond == null || bitsPerSecond <= 0L) return UNKNOWN
        return String.format(Locale.US, "%.1fMbps", bitsPerSecond / 1_000_000.0)
    }

    /** 引擎短写：只认两个值，别的一律 [UNKNOWN]（写错一个字母，grep 就再也找不全）。 */
    fun engineText(engine: String?): String = when (engine?.trim()?.lowercase(Locale.US)) {
        ENGINE_EXO -> ENGINE_EXO
        ENGINE_MPV -> ENGINE_MPV
        else -> UNKNOWN
    }

    /** 输出分辨率；宽或高为 0（VO 还没配置）就是 null。 */
    fun resolution(width: Int, height: Int): String? =
        if (width > 0 && height > 0) width.toString() + "x" + height else null

    /** 音轨一栏：E-AC3 5.1(eng)；编码名都没有时回 null（整格写"未知"）。 */
    fun audioTrack(codec: String?, channels: Int?, language: String?): String? {
        val name = codec?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val channel = channelText(channels)
        val lang = language?.trim()?.takeIf { it.isNotEmpty() }
        val suffix = if (lang != null) "(" + lang + ")" else ""
        return name.uppercase(Locale.US) + (if (channel == null) "" else " " + channel) + suffix
    }

    /** 声道数 → 5.1 / 7.1 / 2.0；认不出来（0 / null）就是 null。 */
    fun channelText(channels: Int?): String? = when (channels) {
        null, 0 -> null
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> channels.toString() + "ch"
    }

    /** 空串 / 空白 / null 都是"没读到"。 */
    private fun field(value: String?): String {
        val trimmed = value?.trim()
        return if (trimmed.isNullOrEmpty()) UNKNOWN else trimmed
    }
}
