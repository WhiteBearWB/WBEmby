package com.whitebear.emby.ui.screens.player

/**
 * "这条字幕是不是 ASS"的**唯一**判定，以及两行取证日志（路由 / 渲染器）。
 *
 * 为什么必须在 PlaybackInfo 这一侧判，而不是读 media3 的运行时 Format：首播那一刻轨道列表可能还空着
 * （[onTracksChanged] 之前），而"这条字幕该不该按 ASS 渲染"是**引擎一进场就要下的决定**。Emby 的
 * PlaybackInfo 在起播前就已经给出 codec / 扩展名 / displayTitle，这三样在首播和第二次播放完全相同 ——
 * 判定因此不再依赖运行时轨道，也就不会因为"轨道还没到"而退化成文本。
 *
 * 判定是**三态**，未知不是文本：认不出来就是 [SubtitleKind.UNKNOWN]，调用方可以据此"不下结论"
 * （继续走原来的文本路径），而不是把未知读成"这是 SRT"。
 *
 * 纯 Kotlin：不碰 Android、不碰引擎，所以判定与日志格式都能在单测里逐字钉住。
 */
internal enum class SubtitleKind(val log: String) {
    ASS("ASS"),
    TEXT("文本"),

    /** 一个证据都对不上：**不是**"文本"，是"不知道"。日志里写"未知"。 */
    UNKNOWN("未知"),
}

/** 判定的依据。取值集合是需求钉死的四格加一个"未知"，字段顺序不可改。 */
internal enum class SubtitleRouteBasis(val log: String) {
    /** media3 的 MIME，或 Emby 的 `codec`（同一族格式串，见 [SubtitleRouteEvidence.decide]）。 */
    MIME("mime"),

    /** 交付地址的扩展名（`...Stream.ass`）。 */
    EXTENSION("扩展名"),

    /** 外挂字幕文件的正文首行（`[Script Info]`）。首播不读文件，所以这一格通常只在离线/预取时出现。 */
    FIRST_LINE("内容首行"),

    /** Emby 的 `DisplayTitle`（"简体 ASS" 这类）。 */
    DISPLAY_TITLE("displayTitle"),

    UNKNOWN("未知"),
}

/** 一条字幕的判定结论：是不是 ASS + 靠什么判出来的。两位一起进日志。 */
internal data class SubtitleRouteDecision(
    val kind: SubtitleKind,
    val basis: SubtitleRouteBasis,
)

/** libass 此刻的状态（渲染器那一行）。 */
internal enum class AssRendererStatus(val log: String) {
    /** native 已可用：这一场 ASS 能按自带样式渲染。 */
    INITIALIZED("已初始化"),

    /** 还没就绪（首次加载未完成 / 这一场根本没建 libass）。 */
    NOT_INITIALIZED("未初始化"),

    /** 确定失败：so 载不进来、ass_init 抛异常。必须带原因。 */
    FAILED("失败"),
}

/**
 * 渲染器那一行的全部输入。读不到的位一律用 null（日志写"未知"），**绝不用 0 冒充**——
 * "字体数=0"和"读不到字体数"是两条完全不同的结论。
 */
internal data class AssRendererState(
    val status: AssRendererStatus,
    val reason: String? = null,
    val fontCount: Int? = null,
    val firstLoadMs: Long? = null,
)

/**
 * 判定 + 两行日志。全部纯函数，所以"扩展名/编码/标题/首行/都不认识"这五条与"日志逐字"都在单测里。
 */
internal object SubtitleRouteEvidence {

    const val SOURCE_EXTERNAL = "外挂"
    const val SOURCE_EMBEDDED = "内嵌"

    /** 读不到的字段。日志里必须出现，**不许省略、不许补 0**。 */
    const val UNREAD = "未知"

    /** ASS/SSA 文件正文的第一行（ffmpeg 与 libass 都按这一行认容器）。 */
    const val SCRIPT_INFO = "[Script Info]"

    private const val WEBVTT_HEADER = "WEBVTT"

    /** ASS 的 MIME 变体。 */
    private val ASS_MIMES = setOf(
        "text/x-ssa",
        "text/x-ass",
        "text/ass",
        "application/x-ass",
        "application/ssa",
    )

    /** 明确是文本字幕的 MIME。认得出"是文本"也算一条结论（依据同样进日志）。 */
    private val TEXT_MIMES = setOf(
        "application/x-subrip",
        "application/subrip",
        "text/subrip",
        "text/srt",
        "text/vtt",
        "text/webvtt",
        "application/ttml+xml",
        "application/x-ttml",
        "text/ttml",
    )

    private val ASS_EXTENSIONS = setOf("ass", "ssa")

    private val TEXT_EXTENSIONS = setOf("srt", "subrip", "vtt", "webvtt", "ttml", "dfxp", "smi", "sami")

    /** Emby 的 `codec` 与 media3 的 MIME 是同一族格式串（不是文件扩展名），所以归到 [SubtitleRouteBasis.MIME]。 */
    private val ASS_CODECS = setOf("ass", "ssa", "text/x-ssa", "ssa/subtitle", "ass/subtitle")

    private val TEXT_CODECS = setOf("subrip", "srt", "webvtt", "vtt", "ttml", "mov_text", "text")

    /**
     * 顺序即证据强度，**先命中先算**：
     *  1. [mime]（media3 已解析出来的 MIME）；
     *  2. [deliveryUrl] 的扩展名（Emby 的交付地址带真实扩展名，解析器真正拿到的就是它）；
     *  3. [firstContentLine]（外挂文件正文首行；首播不下载文件，所以通常是 null）；
     *  4. [displayTitle]（"简体 ASS"这类；按独立词匹配，`CLASSIC` 不算 ASS）；
     *  5. [codec]（Emby 的 MediaStreams[].Codec，与 MIME 同族）。
     * 都对不上 → [SubtitleKind.UNKNOWN]，**不是** [SubtitleKind.TEXT]。
     */
    fun decide(
        mime: String? = null,
        deliveryUrl: String? = null,
        codec: String? = null,
        displayTitle: String? = null,
        firstContentLine: String? = null,
    ): SubtitleRouteDecision {
        val normalizedMime = normalize(mime)
        when {
            normalizedMime in ASS_MIMES -> return SubtitleRouteDecision(SubtitleKind.ASS, SubtitleRouteBasis.MIME)
            normalizedMime in TEXT_MIMES -> return SubtitleRouteDecision(SubtitleKind.TEXT, SubtitleRouteBasis.MIME)
        }

        when (extensionOf(deliveryUrl)) {
            in ASS_EXTENSIONS -> return SubtitleRouteDecision(SubtitleKind.ASS, SubtitleRouteBasis.EXTENSION)
            in TEXT_EXTENSIONS -> return SubtitleRouteDecision(SubtitleKind.TEXT, SubtitleRouteBasis.EXTENSION)
        }

        firstLineKind(firstContentLine)?.let { kind ->
            return SubtitleRouteDecision(kind, SubtitleRouteBasis.FIRST_LINE)
        }

        when (titleKind(displayTitle)) {
            SubtitleKind.ASS -> return SubtitleRouteDecision(SubtitleKind.ASS, SubtitleRouteBasis.DISPLAY_TITLE)
            SubtitleKind.TEXT -> return SubtitleRouteDecision(SubtitleKind.TEXT, SubtitleRouteBasis.DISPLAY_TITLE)
            SubtitleKind.UNKNOWN -> Unit
        }

        val normalizedCodec = normalize(codec)
        when {
            normalizedCodec in ASS_CODECS -> return SubtitleRouteDecision(SubtitleKind.ASS, SubtitleRouteBasis.MIME)
            normalizedCodec in TEXT_CODECS -> return SubtitleRouteDecision(SubtitleKind.TEXT, SubtitleRouteBasis.MIME)
        }

        return SubtitleRouteDecision(SubtitleKind.UNKNOWN, SubtitleRouteBasis.UNKNOWN)
    }

    /** 外挂还是内嵌：Emby 只给外挂轨 `deliveryUrl`（内嵌轨躺在容器里，由解复用器读出来）。 */
    fun sourceOf(deliveryUrl: String?): String =
        if (deliveryUrl.isNullOrBlank()) SOURCE_EMBEDDED else SOURCE_EXTERNAL

    /** 交付地址的扩展名，去查询串、小写；读不到给空串。 */
    fun extensionOf(deliveryUrl: String?): String =
        deliveryUrl.orEmpty().substringBefore('?').substringAfterLast('.', "").lowercase()

    /** 正文首行能认出的只有两种：ASS 的 `[Script Info]` 与 WebVTT 的 `WEBVTT`。 */
    private fun firstLineKind(firstLine: String?): SubtitleKind? {
        val line = firstLine?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            line.startsWith(SCRIPT_INFO, ignoreCase = true) -> SubtitleKind.ASS
            line.startsWith(WEBVTT_HEADER, ignoreCase = true) -> SubtitleKind.TEXT
            else -> null
        }
    }

    /**
     * displayTitle 里认 ASS/SSA：**按独立词匹配**（前后不能紧贴西文字母）。
     * 直接 `contains("ASS")` 会把 "CLASSIC"、"ASSERT" 判成 ASS —— 那是把一条普通字幕送去 libass。
     */
    private fun titleKind(displayTitle: String?): SubtitleKind {
        val title = displayTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return SubtitleKind.UNKNOWN
        if (ASS_TOKEN.containsMatchIn(title)) return SubtitleKind.ASS
        if (TEXT_TOKEN.containsMatchIn(title)) return SubtitleKind.TEXT
        return SubtitleKind.UNKNOWN
    }

    private val ASS_TOKEN = Regex("(?<![A-Za-z])(ASS|SSA)(?![A-Za-z])", RegexOption.IGNORE_CASE)

    private val TEXT_TOKEN = Regex("(?<![A-Za-z])(SRT|VTT)(?![A-Za-z])", RegexOption.IGNORE_CASE)

    private fun normalize(value: String?): String = value?.trim()?.lowercase().orEmpty()

    // ------------------------------------------------------------------ 取证日志

    /**
     * 路由那一行。字段顺序与取值都是需求钉死的，**改它等于改排查口径**：
     * `字幕路由：来源=<外挂|内嵌> 判定=<ASS|文本|未知> 依据=<mime|扩展名|内容首行|displayTitle|未知> 轨道=… 引擎=…`
     */
    fun routeLine(
        source: String,
        decision: SubtitleRouteDecision,
        track: String?,
        engine: String?,
    ): String = "字幕路由：来源=" + orUnknown(source) +
        " 判定=" + decision.kind.log +
        " 依据=" + decision.basis.log +
        " 轨道=" + orUnknown(track) +
        " 引擎=" + orUnknown(engine)

    /**
     * 渲染器那一行：
     * `字幕渲染器：libass=<已初始化|未初始化|失败(原因=…)> 字体数=… 首次加载耗时=…ms`
     *
     * 读不到的位写"未知"：`字体数=未知` 与 `字体数=0` 不是一回事。
     */
    fun rendererLine(state: AssRendererState): String {
        val status = when (state.status) {
            AssRendererStatus.INITIALIZED -> AssRendererStatus.INITIALIZED.log
            AssRendererStatus.NOT_INITIALIZED -> AssRendererStatus.NOT_INITIALIZED.log
            AssRendererStatus.FAILED ->
                AssRendererStatus.FAILED.log + "(原因=" + orUnknown(state.reason) + ")"
        }
        return "字幕渲染器：libass=" + status +
            " 字体数=" + countText(state.fontCount) +
            " 首次加载耗时=" + durationText(state.firstLoadMs)
    }

    private fun countText(count: Int?): String =
        if (count == null || count < 0) UNREAD else count.toString()

    /** 毫秒但读不到时必须是"未知"：0ms 会读成"libass 瞬间就绪"，与"没测到"相反。 */
    private fun durationText(millis: Long?): String =
        if (millis == null || millis < 0L) UNREAD else millis.toString() + "ms"

    private fun orUnknown(value: String?): String = value?.takeIf { it.isNotBlank() } ?: UNREAD
}
