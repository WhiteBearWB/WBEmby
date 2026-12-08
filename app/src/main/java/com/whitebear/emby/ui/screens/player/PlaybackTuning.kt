package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.data.DECODE_MODE_AUTO
import com.whitebear.emby.core.data.DECODE_MODE_HW
import com.whitebear.emby.core.data.DECODE_MODE_SW
import com.whitebear.emby.core.data.DEFAULT_AUDIO_CODEC_PRIORITY
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.SCALE_MODE_CROP
import com.whitebear.emby.core.data.SCALE_MODE_FIT
import com.whitebear.emby.core.data.SCALE_MODE_STRETCH
import com.whitebear.emby.core.data.TRANSCODE_QUALITY_ORIGINAL
import com.whitebear.emby.core.model.MediaStreamDto

/**
 * A5：解码方式 → 引擎参数的映射。
 *
 * 两个引擎的能力差得远，所以这里只回答"偏好值翻译成什么"，不假装两边等价：
 *  - libmpv 有真的软/硬开关（`hwdec`），[mpvHwdec] 就是那一个字符串；
 *  - Media3 没有公开的"只许软解"开关，Exo 侧只能动"解码器降级策略"（[exoDecoderFallback]），
 *    硬解初始化失败时它先试下一个候选解码器再抛错。这条限制写在 [EXO_LIMITATION] 里，界面不撒谎。
 */
internal object DecodeMode {

    val VALUES = listOf(DECODE_MODE_AUTO, DECODE_MODE_HW, DECODE_MODE_SW)

    const val EXO_LIMITATION = "Exo 侧只有解码器降级策略，没有公开的软解专用开关"

    fun normalize(raw: String?): String = when (raw?.trim()?.uppercase()) {
        DECODE_MODE_HW -> DECODE_MODE_HW
        DECODE_MODE_SW -> DECODE_MODE_SW
        else -> DECODE_MODE_AUTO
    }

    fun label(mode: String?): String = when (normalize(mode)) {
        DECODE_MODE_HW -> "硬解优先"
        DECODE_MODE_SW -> "软解优先"
        else -> "自动"
    }

    /** plan 里代表"软解"的 hwdec 值（与 [MpvPlayer] 的 HWDEC_NONE 同一个串）。 */
    const val HWDEC_SOFTWARE = "no"

    /** 硬解优先时写进去的值：Android 上唯一稳定的硬解后端。 */
    const val HWDEC_HARDWARE = "mediacodec"

    fun isSoftware(hwdec: String?): Boolean =
        hwdec?.trim().equals(HWDEC_SOFTWARE, ignoreCase = true)

    /**
     * 覆盖 VO 方案自己带的 `hwdec`；**null = 不改**，让方案表（[VO_PLANS]）自己决定。
     *
     * 硬解优先也尊重方案表：方案已经是硬解（`mediacodec*`）就原样保留，只有方案是软解时才改成
     * `mediacodec` —— 把 `mediacodec_embed` 方案硬掰成 `mediacodec` 反而会让它在没有 GL 的
     * 输出上出不了画面。
     */
    fun mpvHwdec(mode: String?, planHwdec: String): String? = when (normalize(mode)) {
        DECODE_MODE_SW -> HWDEC_SOFTWARE
        DECODE_MODE_HW -> if (isSoftware(planHwdec)) HWDEC_HARDWARE else null
        else -> null
    }

    /** Media3 的解码器降级开关：软解优先时关掉它，让"这台设备解不了"尽快变成一次明确失败。 */
    fun exoDecoderFallback(mode: String?): Boolean = normalize(mode) != DECODE_MODE_SW

    /** 日志/诊断面板里的解码模式一行。 */
    fun diagnosticsLine(mode: String?, mediaCodecName: String? = null): String {
        val decoded = label(mode)
        val codec = mediaCodecName?.takeIf { it.isNotBlank() } ?: "-"
        return decoded + "(codec=" + codec + ")"
    }
}

/**
 * A5：缩放模式 → 两个引擎各自的参数。
 *
 * mpv 侧是三个选项的组合（`keepaspect` + `video-unscaled` + `panscan`）：拉伸关掉 keepaspect，
 * 裁剪把 panscan 拉满（这才是 mpv 里"填满并裁掉多余"的标准做法，而不是缩放窗口）。
 */
internal object ScaleMode {

    val VALUES = listOf(SCALE_MODE_FIT, SCALE_MODE_STRETCH, SCALE_MODE_CROP)

    fun normalize(raw: String?): String = when (raw?.trim()?.uppercase()) {
        SCALE_MODE_STRETCH -> SCALE_MODE_STRETCH
        SCALE_MODE_CROP -> SCALE_MODE_CROP
        else -> SCALE_MODE_FIT
    }

    fun label(mode: String?): String = when (normalize(mode)) {
        SCALE_MODE_STRETCH -> "拉伸"
        SCALE_MODE_CROP -> "裁剪"
        else -> "适应"
    }

    fun mpvKeepaspect(mode: String?): String = if (normalize(mode) == SCALE_MODE_STRETCH) "no" else "yes"

    /** 三种模式都按窗口铺满，只是要不要保持比例不同：`video-unscaled` 始终关闭。 */
    fun mpvVideoUnscaled(@Suppress("UNUSED_PARAMETER") mode: String?): String = "no"

    fun mpvPanscan(mode: String?): String = if (normalize(mode) == SCALE_MODE_CROP) "1.0" else "0.0"

    /**
     * Media3 的 resize 模式名。这里只回名字、不回 `AspectRatioFrameLayout` 的常量：那是一个 AAR 里的
     * 类，纯 JVM 单测里引用它只能换来 NoClassDefFoundError，映射留给 [PlayerScreen] 那一层。
     */
    fun exoResizeKind(mode: String?): String = when (normalize(mode)) {
        SCALE_MODE_STRETCH -> "FILL"
        SCALE_MODE_CROP -> "ZOOM"
        else -> "FIT"
    }

    /** 左右键：适应 → 拉伸 → 裁剪 逐档走，到头停住（不循环，避免误触从裁剪跳回适应）。 */
    fun stepBy(mode: String?, delta: Int): String {
        val index = VALUES.indexOf(normalize(mode)).coerceAtLeast(0)
        return VALUES[(index + delta).coerceIn(0, VALUES.lastIndex)]
    }

    /** OK：循环到下一档（三档一圈）。 */
    fun next(mode: String?): String {
        val index = VALUES.indexOf(normalize(mode)).coerceAtLeast(0)
        return VALUES[(index + 1) % VALUES.size]
    }
}

/**
 * 播放微调：音频延迟（±500ms，10ms 一格）。
 *
 * 值域与步长只写这一处：面板的方向键步进、OK 加一格、以及显示文案都从这里取，
 * 界面上出现的永远是会真正落盘的那个值（与设置页 OptionStepper 的 stepperAlign 同一条规则）。
 *
 * 只有 libmpv 有对应参数（`audio-delay`）；ExoPlayer 这一路只落偏好，面板那行小字说的就是这件事。
 */
internal object AudioDelayTune {

    const val MIN_MS = -500
    const val MAX_MS = 500
    const val STEP_MS = 10

    /** 历史值不一定落在梯子上（旧版本写的 / 手改的偏好）：显示与步进都先对齐一次。 */
    fun align(ms: Int): Int {
        val clamped = ms.coerceIn(MIN_MS, MAX_MS)
        return MIN_MS + ((clamped - MIN_MS + STEP_MS / 2) / STEP_MS) * STEP_MS
    }

    /** 左右键一格：到头停住，不循环（连按不会从 +500ms 跳回 -500ms）。 */
    fun stepBy(ms: Int, delta: Int): Int = align(align(ms) + delta * STEP_MS)

    fun label(ms: Int): String {
        val value = align(ms)
        return if (value > 0) "+" + value + " ms" else value.toString() + " ms"
    }
}

/**
 * A2：音轨编码优先级（默认音轨的唯一依据）。
 *
 * 顺序来自持久化的偏好串（默认 [DEFAULT_AUDIO_CODEC_PRIORITY]）；**界面上不再有编辑入口**——
 * 面板不再列音轨，"音轨编码优先级"也不再展示（见 [DefaultAudioTrack]）。可选项仍固定在这一张表里：
 * 表外的编码名只是"认不出来"，认不出来的轨排在所有已知编码之后，而不是被丢掉 ——
 * 丢掉一条轨会让某些片源只剩下一条无声轨。
 */
internal object AudioCodecPriority {

    /** 这张表里的全部编码，按默认优先级排列。 */
    val CANONICAL = listOf("AAC", "AC3", "EAC3", "DTS", "TRUEHD", "FLAC")

    /** Emby 的 codec 串 → 表里的名字；认不出来就是 null。 */
    fun canonicalOf(codec: String?): String? = when (codec?.trim()?.lowercase()) {
        "aac", "aac_latm" -> "AAC"
        "ac3" -> "AC3"
        "eac3" -> "EAC3"
        "dts", "dca" -> "DTS"
        "truehd", "mlp" -> "TRUEHD"
        "flac" -> "FLAC"
        else -> null
    }

    /**
     * 归一化一段持久化的优先级串：认得出的按用户顺序保留，漏掉的按默认顺序补在**后面**。
     * 结果永远是 [CANONICAL] 的一个排列 —— 半个表（用户只拖了两个）也能用。
     */
    fun normalize(raw: String?): String {
        val seen = LinkedHashSet<String>()
        raw.orEmpty().split(',', ';', ' ').forEach { token ->
            val name = canonicalOf(token) ?: token.trim().uppercase().takeIf { it in CANONICAL }
            if (name != null && name in CANONICAL) seen.add(name)
        }
        CANONICAL.forEach { seen.add(it) }
        return seen.joinToString(",")
    }

    fun order(raw: String?): List<String> = normalize(raw).split(',')

    /** 越小越优先；认不出来的编码排到最后。 */
    fun rank(codec: String?, order: List<String>): Int {
        val name = canonicalOf(codec) ?: return order.size
        val index = order.indexOf(name)
        return if (index < 0) order.size else index
    }

    /**
     * 默认音轨的下标：优先级最高的那一条；同权重时让 Emby 的 default 标记说话，再不行取下标最小的。
     * 空列表回 null（调用方不该覆盖任何东西）。
     */
    fun pickDefault(streams: List<MediaStreamDto>, order: List<String>): Int? {
        if (streams.isEmpty()) return null
        var best = -1
        var bestRank = Int.MAX_VALUE
        streams.forEachIndexed { index, stream ->
            val rank = rank(stream.codec, order)
            if (rank < bestRank) {
                bestRank = rank
                best = index
            } else if (rank == bestRank && best >= 0) {
                // 同权重：default 标记优先，其次保持更小的下标（先到先得 = 稳定）。
                val bestIsDefault = streams[best].isDefault
                if (!bestIsDefault && stream.isDefault) best = index
            }
        }
        return best.takeIf { it >= 0 }
    }

    fun label(codec: String?): String = canonicalOf(codec) ?: (codec?.trim()?.uppercase() ?: "-")
}

/**
 * A2：默认音轨的**唯一**判定路径（用户没手动选过、记忆里也没有的时候才轮到它）。
 *
 * "这场放哪条音轨"有三级输入，优先级从高到低：详情页的显式选择（[PlayerViewModel.load] 里那条路，
 * 不经过这里）→ 轨道记忆里用户选过的那条（[TrackPick.audio]）→ 本函数。面板的音轨列表恢复之后
 * 只是多了"用户能手动覆盖"这一条，判定本身没变。返回 null 的三种情况都不写引擎，播放器停在
 * 服务器给的默认轨上：
 *  - 关掉「优先可直通音轨」= 一律用 Emby 标的默认轨；
 *  - 只有一条音轨 = 没什么可挑；
 *  - 编码优先级算出来的那条本来就是 Emby 的默认轨 = 不动（这一条保证"默认轨没变就不多一次切轨"）。
 *
 * 判定本身仍然全部交给 [AudioCodecPriority.pickDefault]：编码优先级的算法不参与任何 UI 取舍。
 */
internal object DefaultAudioTrack {

    fun pick(streams: List<MediaStreamDto>, preferPassthrough: Boolean, priority: String?): Int? {
        if (!preferPassthrough) return null
        if (streams.size < 2) return null
        val order = AudioCodecPriority.order(priority)
        val index = AudioCodecPriority.pickDefault(streams, order) ?: return null
        val target = streams.getOrNull(index) ?: return null
        if (target.isDefault) return null
        return index
    }
}

/**
 * B2：倍速与快进步长。范围写在一处：界面的滑杆档位、长按临时倍速、以及恢复到哪个值都从这里取。
 */
internal object PlaybackSpeed {

    const val MIN_PERMILLE = 500
    const val MAX_PERMILLE = 3000
    const val DEFAULT_PERMILLE = 1000

    /** 长按确认键时的临时倍速：2.0x 是"听清台词已经没意义、只想快点过"的常用档。 */
    const val TEMPORARY_PERMILLE = 2000

    val PRESETS = listOf(500, 750, 1000, 1250, 1500, 2000, 2500, 3000)

    fun normalizePermille(raw: Int): Int = raw.coerceIn(MIN_PERMILLE, MAX_PERMILLE)

    fun rate(permille: Int): Float = normalizePermille(permille) / 1000f

    fun permilleOf(rate: Float): Int =
        if (!rate.isFinite() || rate <= 0f) DEFAULT_PERMILLE else normalizePermille(Math.round(rate * 1000f))

    /** 左右键：预设表里走一格，到头停住（不循环）。当前值不在表里时从 1.0x 那一档算起。 */
    fun stepBy(permille: Int, delta: Int): Int {
        val current = PRESETS.indexOf(normalizePermille(permille)).takeIf { it >= 0 } ?: PRESETS.indexOf(DEFAULT_PERMILLE)
        return PRESETS[(current + delta).coerceIn(0, PRESETS.lastIndex)]
    }

    /** OK：循环到下一档（预设表走到头回到 0.5x）。 */
    fun next(permille: Int): Int {
        val index = PRESETS.indexOf(normalizePermille(permille))
        return PRESETS[if (index < 0) 0 else (index + 1) % PRESETS.size]
    }

    /** "1.25x" / "1.0x" —— 一位或两位小数，不出现 "1.0x"→"1x" 那种跳变。 */
    fun label(permille: Int): String {
        val value = normalizePermille(permille) / 1000.0
        val text = if (value == Math.floor(value) && value < 10.0) {
            String.format(java.util.Locale.US, "%.1f", value)
        } else {
            String.format(java.util.Locale.US, "%.2f", value)
        }
        return text + "x"
    }
}

/** B2：快进步长（左右键）。下限 5s，上限 60s，固定 5s 一格。 */
internal object SeekStep {

    const val MIN_SECONDS = 5
    const val MAX_SECONDS = 60
    const val STEP_SECONDS = 5
    const val DEFAULT_SECONDS = 10

    fun normalize(seconds: Int): Int =
        ((seconds.coerceIn(MIN_SECONDS, MAX_SECONDS) + STEP_SECONDS / 2) / STEP_SECONDS) * STEP_SECONDS

    fun millis(seconds: Int): Long = normalize(seconds) * 1_000L

    fun label(seconds: Int): String = normalize(seconds).toString() + " s"

    /** 左右键：5s 一格，到头停住。 */
    fun stepBy(seconds: Int, delta: Int): Int = normalize(normalize(seconds) + delta * STEP_SECONDS)

    /** OK：满 60s 之后回到 5s（一圈 12 格）。 */
    fun next(seconds: Int): Int {
        val current = normalize(seconds)
        return if (current >= MAX_SECONDS) MIN_SECONDS else current + STEP_SECONDS
    }
}

/**
 * A1：码率上限三档 + 转码质量档。
 *
 * [PlaybackPrefs.maxBitrateKbps] 是 [PlaybackResolver] 唯一认识的容量参数（它会把上限写成
 * `MaxStreamingBitrate`，并在源码率超限时要求转码），所以"码率档"在这里翻译成 kbps 再交给解析器；
 * 转码质量档同时决定"要不要主动转码"和"转码目标码率"。
 */
internal object BitrateTier {

    val TIERS_MBPS = listOf(40, 20, 8)

    const val DEFAULT_MBPS = 40

    const val QUALITY_HIGH = "HIGH"
    const val QUALITY_MEDIUM = "MEDIUM"
    const val QUALITY_LOW = "LOW"

    val QUALITIES = listOf(TRANSCODE_QUALITY_ORIGINAL, QUALITY_HIGH, QUALITY_MEDIUM, QUALITY_LOW)

    fun normalizeMbps(raw: Int): Int = if (raw in TIERS_MBPS) raw else DEFAULT_MBPS

    fun normalizeQuality(raw: String?): String = when (raw?.trim()?.uppercase()) {
        QUALITY_HIGH -> QUALITY_HIGH
        QUALITY_MEDIUM -> QUALITY_MEDIUM
        QUALITY_LOW -> QUALITY_LOW
        else -> TRANSCODE_QUALITY_ORIGINAL
    }

    fun labelQuality(raw: String?): String = when (normalizeQuality(raw)) {
        QUALITY_HIGH -> "高"
        QUALITY_MEDIUM -> "中"
        QUALITY_LOW -> "低"
        else -> "原画"
    }

    fun kbpsOfMbps(mbps: Int): Int = normalizeMbps(mbps) * 1_000

    /** 转码目标码率（kbps）；原画 = 0，表示不加额外上限。 */
    fun kbpsOfQuality(quality: String?): Int = when (normalizeQuality(quality)) {
        QUALITY_HIGH -> 6_000
        QUALITY_MEDIUM -> 3_000
        QUALITY_LOW -> 1_500
        else -> 0
    }

    /**
     * 交给 [PlaybackResolver] 的偏好：只改这两个字段，其余设置原样带过去。
     *
     * 非原画质量一定走转码（原画可能仍然直连），转码目标码率与设备码率上限取**更小的那个**：
     * 用户同时选了"低"和"40Mbps"时，低才是他的意思。
     */
    fun resolvePrefs(prefs: PlaybackPrefs): PlaybackPrefs {
        val qualityKbps = kbpsOfQuality(prefs.transcodeQuality)
        val capKbps = if (qualityKbps > 0) qualityKbps else kbpsOfMbps(prefs.maxVideoBitrateMbps)
        return prefs.copy(
            maxBitrateKbps = capKbps,
            forceTranscode = prefs.forceTranscode || qualityKbps > 0,
        )
    }
}

/**
 * A1：直连地址的 baseUrl 前缀重写。
 *
 * 服务器挂在子路径下时（`https://host/emby`），Emby 仍可能回一个 **不带** 那段前缀的绝对地址
 * （反向代理/端口映射的历史配置都会造成这种结果）。把那种地址直接交给播放器，请求会落到站点根，
 * 表现是 404 或"服务器没有返回可播放地址"。这里只做一件事：补回前缀，其余字符一个都不动。
 */
internal object PlaybackUrlRewrite {

    private data class Absolute(val scheme: String, val authority: String, val path: String, val rest: String)

    private fun split(raw: String): Absolute? {
        val trimmed = raw.trim()
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd)
        if (!scheme.equals("http", true) && !scheme.equals("https", true)) return null
        val afterScheme = trimmed.substring(schemeEnd + 3)
        val slash = afterScheme.indexOf('/')
        val authority = if (slash < 0) afterScheme else afterScheme.substring(0, slash)
        if (authority.isEmpty()) return null
        val tail = if (slash < 0) "" else afterScheme.substring(slash)
        val query = tail.indexOf('?')
        val hash = tail.indexOf('#')
        val cut = listOf(query, hash).filter { it >= 0 }.minOrNull() ?: -1
        val path = if (cut < 0) tail else tail.substring(0, cut)
        val rest = if (cut < 0) "" else tail.substring(cut)
        return Absolute(scheme, authority, path, rest)
    }

    fun rewrite(url: String, apiBase: String): String {
        if (url.isBlank() || apiBase.isBlank()) return url
        val target = split(url) ?: return url
        val base = split(apiBase) ?: return url
        val prefix = "/" + base.path.trim('/')
        if (prefix == "/") return url
        if (target.path == prefix || target.path.startsWith(prefix + "/")) return url
        // 同一个 host 才敢换 scheme/authority（代理把 http 换 https 是常见的）；跨 host 只补前缀。
        val sameAuthority = target.authority.equals(base.authority, ignoreCase = true)
        val origin = if (sameAuthority) base.scheme + "://" + base.authority else target.scheme + "://" + target.authority
        val rewritten = origin + prefix + target.path + target.rest
        return rewritten
    }
}
