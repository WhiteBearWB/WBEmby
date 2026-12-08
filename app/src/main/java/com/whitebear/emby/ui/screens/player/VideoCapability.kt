package com.whitebear.emby.ui.screens.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import com.whitebear.emby.core.net.WbLog

/**
 * ExoPlayer 能不能解这一片的**视频**轨（纯逻辑，可单测）。
 *
 * 判据必须保守（引擎粘性见 [EngineStickiness]：换引擎只发生在"完全出不了画面"那一类事故上，
 * 而"ExoPlayer 能不能解这片视频"是判断能不能换过去的前提之一）：
 * 只有**明确解不了**才算解不了 ——
 *  - 认不出的编码名（Emby 有 hevc/h265/h.265 几种写法，还有 av1/vp9/vc1 这些）→ 当成解得了；
 *  - 本机解码器清单读不到（厂商 ROM 的 MediaCodecList 偶尔抛 RuntimeException）→ 当成解得了；
 *  - 只有"认得出编码 + 清单里确实没有对应 MIME"时，才判 ExoPlayer 解不了。
 *
 * 反过来（把"不知道"当成解不了）会把用户按在一个已知会卡死的 mpv 软解里 —— 而这正是本次要修的
 * 症状。
 */
internal object VideoCapability {

    /** 归一化后的编码名 → 候选 MIME（MediaCodecList 报的是 MIME，Emby 报的是编码名）。 */
    val MIME_TABLE: Map<String, List<String>> = mapOf(
        "h264" to listOf("video/avc"),
        "avc" to listOf("video/avc"),
        "avc1" to listOf("video/avc"),
        "hevc" to listOf("video/hevc"),
        "h265" to listOf("video/hevc"),
        "h.265" to listOf("video/hevc"),
        "av1" to listOf("video/av01"),
        "av01" to listOf("video/av01"),
        "vp9" to listOf("video/x-vnd.on2.vp9"),
        "vp8" to listOf("video/x-vnd.on2.vp8"),
        "mpeg4" to listOf("video/mp4v-es"),
        "msmpeg4" to listOf("video/mp4v-es"),
        "mpeg2video" to listOf("video/mpeg2"),
        "mpeg2" to listOf("video/mpeg2"),
        "vc1" to listOf("video/wvc1"),
    )

    /** 编码名归一：去空白、转小写（"HEVC " / "h265" 都要落到同一格）。认不出返回 null。 */
    fun codecKey(codec: String?): String? {
        val value = codec?.trim()?.lowercase() ?: return null
        if (value.isEmpty()) return null
        return if (MIME_TABLE.containsKey(value)) value else null
    }

    /** 这个编码对应的候选 MIME 列表；认不出来的编码返回空表（= 判不了）。 */
    fun mimeCandidates(codec: String?): List<String> = codecKey(codec)?.let { MIME_TABLE[it] }.orEmpty()

    /** 这个编码真的是视频编码吗（只用于日志分栏，不参与判定）。 */
    fun known(codec: String?): Boolean = codecKey(codec) != null

    /**
     * ExoPlayer 能不能解：认不出编码 / 读不到清单 → true（保守，不把用户推进软解）；
     * 认得出编码但没有一个候选 MIME 在本机清单里 → false。
     *
     * @param supportedMimes 本机 MediaCodecList 里的视频 MIME 集合（video/ 前缀）；null = 读不到
     */
    fun exoCanDecode(codec: String?, supportedMimes: Set<String>?): Boolean {
        val candidates = mimeCandidates(codec)
        if (candidates.isEmpty()) return true
        val supported = supportedMimes ?: return true
        return candidates.any { it in supported }
    }
}

/**
 * 真实探针：本机有没有这个**视频**编码的解码器（MediaCodecList 里的 video/ MIME 集合）。
 *
 * 与 [DeviceAudioDecoders] 同一套做法：只枚举一次并缓存（PlaybackInfo 到 prepare 之间在主线程上），
 * 枚举失败时 [available] 为 false，调用方据此**放弃**判定而不是把整机判成解不了。
 */
internal object DeviceVideoDecoders {

    private var cached: Set<String>? = null
    private var failed = false

    /** false = 本机解码器清单读不到，能力判定这一轮不参与决策。 */
    val available: Boolean
        get() = mimes() != null

    /** 这个视频编码本机解得了吗（认不出的编码按解得了处理，见 [VideoCapability.exoCanDecode]）。 */
    fun canDecode(codec: String?): Boolean = VideoCapability.exoCanDecode(codec, mimes())

    private fun mimes(): Set<String>? {
        cached?.let { return it }
        if (failed) return null
        val queried = runCatching { query() }.getOrElse { throwable ->
            failed = true
            WbLog.warn(
                "Player",
                "视频能力：读不到本机解码器清单（" + throwable.javaClass.simpleName + "），本轮不做视频能力判定",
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
                if (type.startsWith("video/", ignoreCase = true)) supported.add(type.lowercase())
            }
        }
        return supported
    }
}
