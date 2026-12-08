package com.whitebear.emby.ui.screens.player

/**
 * Dolby Vision Profile 7 → HEVC 基底层改写的**纯判断**（不 import 任何 Android / media3 类）。
 *
 * 为什么只做 P7：P7 是"双层"DV —— 一条 HEVC 基底层（BL）加一条只带 RPU/EL 的增强层。硬件里没有
 * DV 解码器的设备，恰恰能直接解 BL；而 media3/解封装把这条轨标成 `video/dolby-vision`，于是
 * MediaCodec 找不到 "video/dolby-vision" 的解码器，整场播放失败。把 mime 与 codecs 改回 HEVC，
 * 就是让这条轨按它本来就兼容的那条基底层去解。
 *
 * 只认 P7 的理由：P5/P8 的"基底层"不是普通 HEVC（P5 是 IPTPQc2 色彩的单层，P8 是 BL 兼容但
 * 带 DV 元数据），把它们的 codecs 改掉只会更糟 —— 本机不支持 DV，但也不去动它们。
 *
 * profile 从 [Format.codecs][androidx.media3.common.Format.getCodecs] 的 DV codec 字符串里读
 * （`dvhe.07.06` = DV-in-HEVC、profile 7、level 6）。解析不出来就保守放过，绝不猜。
 */
internal object DvHevcFallback {

    /** `MimeTypes.VIDEO_DOLBY_VISION` 的字面值 —— 这里不引 media3 类，才能在纯 JVM 单测里钉住。 */
    const val DV_MIME = "video/dolby-vision"

    /** `MimeTypes.VIDEO_H265`（HEVC）—— 改写后的目标 mime。 */
    const val HEVC_MIME = "video/hevc"

    /** 唯一会改写的 DV profile。 */
    const val DV_PROFILE_HEVC_BASE = 7

    /**
     * P7 基底层要写回的 codecs：`hvc1.2.4.L153.B0` = HEVC Main10（profile_idc 2 / 兼容位 4）、
     * Main tier、level 5.1（4K60 以内都覆盖）、B0 = Main10 的 constraint flags（progressive + still）。
     *
     * 不把 DV 的 level 数字搬过来：DV 的 level（`dvhe.07.06` 里的 06）与 HEVC 的 level_idc 不是
     * 同一套编号，搬过来会得到一个没有任何依据的 level；P7 片源全部是 UHD，固定 5.1 足够覆盖，
     * 原始 codec 串仍然完整留在日志里（见 [hitLog]）。
     */
    const val HEVC_BASE_LAYER_CODECS = "hvc1.2.4.L153.B0"

    /**
     * 开关，默认开。**不落盘**（设置存储不在本次改动的白名单里）：进程内有效，面板里能当场关掉
     * 看回退行为，重启回到默认开。见 [toggleLog]。
     */
    @Volatile
    var enabled: Boolean = true

    /** HEVC 基 DV codec 串的规范形状：`dvhe.PP[.LL]` / `dvh1.PP[.LL]`（如 `dvhe.07.06`）。 */
    private val DV_TOKEN = Regex("^(dvh[0-9a-z])\\.(\\d{1,2})(?:\\.\\d{1,2})?$", RegexOption.IGNORE_CASE)

    /** 只有 HEVC 基的 DV codec 串（`dvhe`/`dvh1`）才谈得上"改回 HEVC"。 */
    private fun isHevcBased(prefix: String): Boolean =
        prefix.equals("dvhe", true) || prefix.equals("dvh1", true)

    /** codecs 里的那个 DV token；没有就 null（单轨通常是整串，muxed 时是逗号分隔）。 */
    private fun dvToken(codecs: String?): MatchResult? =
        codecs?.split(',')
            ?.asSequence()
            ?.map { it.trim() }
            ?.mapNotNull { DV_TOKEN.matchEntire(it) }
            ?.firstOrNull()

    /** DV profile 号；解析不出来 = null（不猜）。 */
    fun profileOf(codecs: String?): Int? {
        val match = dvToken(codecs) ?: return null
        if (!isHevcBased(match.groupValues[1])) return null
        return match.groupValues[2].toIntOrNull()
    }

    /**
     * 命中判定：返回要写回的 HEVC codecs，null = 这条轨原样放过。
     *
     * 三个条件缺一不可：mime 是 DV、codec 串是 HEVC 基的 DV、profile 正好 7。codecs 为 null 或
     * 根本不是 DV 串时同样返回 null —— "解析失败"绝不等于"就是 P7"。
     */
    fun rewrite(
        mime: String?,
        codecs: String?,
        enabledFlag: Boolean = enabled,
    ): String? {
        if (!enabledFlag) return null
        if (mime != DV_MIME) return null
        if (profileOf(codecs) != DV_PROFILE_HEVC_BASE) return null
        return HEVC_BASE_LAYER_CODECS
    }

    /** 命中日志：`DV 降级：profile=7 codec=dvhe.07.06 → video/hevc 基底层（hvc1… 生效=是）`。 */
    fun hitLog(codecs: String): String =
        "DV 降级：profile=" + DV_PROFILE_HEVC_BASE + " codec=" + codecs + " → " + HEVC_MIME +
            " 基底层（" + HEVC_BASE_LAYER_CODECS + " 生效=是）"

    /**
     * 未命中日志。只在"这条轨的 mime 是 DV"时才打（调用点负责），所以它是"看到了 DV 却没改"的
     * 那条证据；[reason] 用来区分"开关关着"和"profile 不是 7"这截然不同的两种未命中。
     */
    fun missLog(codecs: String?, reason: String? = null): String =
        "DV 降级：未命中（codec=" + (codecs ?: "无") + (if (reason != null) " " + reason else "") + "）"

    /** 开关翻转日志：改完当场看得见生效值，而不是等下一次起播。 */
    fun toggleLog(on: Boolean): String = "DV 降级开关：" + (if (on) "开" else "关")

    /**
     * 提取器工厂链的一行证据：DV 这一层是**包在** ASS 那一层外面的，日志里必须两层同时看得见，
     * 否则"ASS 内嵌字幕没了"和"DV 没生效"在真机上无法区分。
     */
    fun factoryChainLog(assWired: Boolean, dvEnabled: Boolean = enabled): String =
        "Exo 提取器链：" + "media3 默认 → ASS 内嵌=" + (if (assWired) "已换" else "未换") +
            " → DV 降级=" + (if (dvEnabled) "开" else "关")
}
