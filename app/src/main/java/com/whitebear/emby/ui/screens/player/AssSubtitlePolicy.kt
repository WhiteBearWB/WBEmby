package com.whitebear.emby.ui.screens.player

/**
 * libass 渲染 ExoPlayer 路径 ASS 的**纯决策与文案**：不碰 Android、不加载 native，所以能进单测。
 *
 * 为什么单独拆出来：真正接线的那侧（[AssSubtitlePipeline]、[PlayerViewModel]）离不开 Context、ExoPlayer
 * 与 libass native，单元测试跑不起来；而"这条 ASS 会不会被 libass 接住""不可用时日志长什么样""ASS 层该
 * 摆在哪块矩形里"这三件事都是纯判断，改错一次就是"字幕没了/字幕位置全错"，必须在单测里钉死。
 */
internal object AssSubtitlePolicy {

    // ---- MIME 字面量（默认值）。调用方一律把 androidx.media3.common.MimeTypes 的常量显式传进来，
    // 这样既不会与 media3 漂移，本文件也不会为了一个常量去加载 Android 类。

    const val SSA_MIME = "text/x-ssa"
    const val MATROSKA_MIME = "video/x-matroska"
    const val WEBM_MIME = "video/webm"

    /**
     * media3 把"提取阶段已经解析成 cue 的单轨字幕"报成这个 MIME：DefaultMediaSourceFactory
     * 1.11.1 的 createMediaSource() 给外挂字幕建 ProgressiveMediaSource 时，把 Format 的
     * sampleMimeType 换成 application/x-media3-cues、原 MIME 挪到 codecs 里
     * （字节码：setSampleMimeType("application/x-media3-cues") + setCodecs(format.sampleMimeType)）。
     * 也就是说：Tracks 里看到的外挂 ASS 轨，sampleMimeType 不再是 text/x-ssa。
     */
    const val CUES_MIME = "application/x-media3-cues"

    /** ASS/SSA 的 MIME 变体：判据不能只认 text/x-ssa 一个字面量。 */
    private val ASS_MIMES = setOf(SSA_MIME, "text/x-ass", "text/ass", "application/x-ass", "application/ssa")

    /** 取证用的版本串：库里换了版本而日志没改，这行就会说谎，所以只在这里写一次。 */
    const val LIBRARY = "ass-kt 0.5.1"

    /** 本工程只打包 armeabi-v7a（见 app/build.gradle.kts 的 abiFilters）。 */
    const val ABI = "v7a"

    /** AssRenderType.OVERLAY_CANVAS 的字符串形式（只用于日志）。 */
    const val RENDER_TYPE = "OVERLAY_CANVAS"

    /**
     * 一条字幕格式的去向：是不是 ASS、是不是外挂。**两个位都由同一个函数算**，所以调用方
     * （解析工厂、字幕选中点的日志）不可能各说一套。
     */
    data class Route(val ass: Boolean, val external: Boolean) {
        /**
         * 外挂 ASS：走 AssSubtitleParserFactory 这条解析通道（这条通道不依赖容器）。
         *
         * 内嵌 ASS 不算在这里：它的入口在提取器上，见 [embeddedLibass]。
         */
        val libass: Boolean get() = ass && external
    }

    /**
     * 一条字幕格式该怎么走。判据与依据：
     *  - 是不是 ASS：看 [isAssMime]（sampleMimeType 与 codecs 两个证据位）；
     *  - 是不是外挂：只在 Matroska/WebM 容器里才算内嵌（[isEmbedded]）。外挂字幕由 media3 以
     *    SubtitleConfiguration 交给我们，此时容器类型为空；MKV 内嵌轨则有
     *    containerMimeType=video/x-matroska|video/webm（MatroskaExtractor$Track.buildFormat 给每条轨都打上）。
     */
    fun route(
        sampleMimeType: String?,
        containerMimeType: String?,
        codecs: String? = null,
        matroskaMime: String = MATROSKA_MIME,
        webmMime: String = WEBM_MIME,
    ): Route = Route(
        ass = isAssMime(sampleMimeType, codecs),
        external = !isEmbedded(containerMimeType, matroskaMime, webmMime),
    )

    /** 启动成功那一行：一次性，不刷屏。 */
    fun startedLog(): String =
        "Exo ASS 渲染：libass=启用 render=" + RENDER_TYPE + "（" + LIBRARY + "，" + ABI + "）"

    /** 回落那一行：原因必须是能定位到动作的短语（见 [reasonOf] / [timeoutReason]）。 */
    fun fallbackLog(reason: String): String =
        "Exo ASS 渲染：libass 不可用，退回 SsaParser（原因=" + reason + "）"

    /**
     * 字幕命中那一行：libass 还是 SsaParser、外挂还是内嵌、哪条轨。
     * 三条信息缺一不可——只写 libass 时，内嵌 ASS 也会被读成 libass，排查会反向走。
     * "外挂"与"路径"都由同一个 [Route] 得出，不会出现"路径=libass 但外挂=false"这种自相矛盾。
     */
    fun hitLog(libass: Boolean, external: Boolean, track: String): String =
        "字幕命中：ASS 渲染路径=" + (if (libass) "libass" else "SsaParser") +
            " 外挂=" + external + " 轨道=" + track

    /** 同 [hitLog]，入参直接是路由结论 + 已判定的 libass 可用性。 */
    fun hitLog(route: Route, libass: Boolean, track: String): String =
        hitLog(libass = libass, external = route.external, track = track)

    /**
     * 内嵌 ASS 的显式交代：**只在提取器真换不上时**出现（见 [embeddedLibass]）。此时这条轨只能在
     * media3 的 SsaParser 上，画面是"居中白字"。没有这一行，"路径=SsaParser"会被读成路由判错。
     */
    fun embeddedLog(track: String): String =
        "内嵌 ASS 暂走 SsaParser（需 AssMatroskaExtractor）：轨道=" + track

    /** 反向的一行：内嵌 ASS 已经由 AssMatroskaExtractor 交给 libass。 */
    fun embeddedLibassLog(track: String): String =
        "内嵌 ASS 已接 libass：轨道=" + track + "（mkv）"

    /** 内嵌接线失败那一行：原因要能定位到动作（[reasonOf]），并且明确回到 SsaParser。 */
    fun embeddedExtractorFailLog(reason: String): String =
        "内嵌 ASS 接入失败，退回 SsaParser（原因=" + reason + "）"

    /**
     * 同一片源内嵌 + 外挂 ASS 并存时，默认选中落在外挂那一条。
     *
     * [embeddedId] 为 null 表示片源里没有内嵌 ASS 与之竞争：那时只剩一行"谁被选中"，不必说"让位"。
     */
    fun externalAssPreferredLog(
        pickedId: String?,
        pickedLabel: String?,
        embeddedId: String?,
    ): String =
        "外挂 ASS 优先：选中 id=" + orDash(pickedId) +
            " label=" + orDash(pickedLabel) +
            (if (embeddedId == null) "" else "（内嵌 id=" + embeddedId + " 让位）")

    /**
     * 取证：media3 交给我们的 Format 原样打出来。外挂/内嵌判错时，第一眼看的就是这一行。
     * url 由调用方去 token 后传进来（Format 本身没有 uri 字段）。
     */
    fun formatLog(
        id: String?,
        sampleMimeType: String?,
        containerMimeType: String?,
        codecs: String?,
        language: String?,
        label: String?,
        url: String?,
    ): String =
        "字幕 Format：id=" + orDash(id) +
            " sampleMimeType=" + orDash(sampleMimeType) +
            " containerMimeType=" + orDash(containerMimeType) +
            " codecs=" + orDash(codecs) +
            " language=" + orDash(language) +
            " label=" + orDash(label) +
            " url=" + orDash(url)

    /** libass 侧真的建出轨之后的一行（外挂=true 才有）。 */
    fun trackCreatedLog(id: String?, external: Boolean, containerMimeType: String? = null): String =
        "libass 轨道已建：id=" + orDash(id) +
            " 外挂=" + external +
            " containerMimeType=" + orDash(containerMimeType)

    /** native 初始化超时的那一行原因文案。 */
    fun timeoutReason(timeoutMs: Long): String = "native 初始化超时（>" + timeoutMs + "ms 未返回）"

    /**
     * 冷启动超时的那一行：**不退回** SsaParser。
     *
     * 这一行存在的理由就是"首播样式全丢"：libass 第一次进进程要把 libasskt/libass 载进来、再从
     * /system/fonts 建一次字体缓存，弱机上超过探测预算完全正常；把它读成"这台设备没有 libass"，
     * 代价是整场 ASS 退成 media3 的 SsaParser（纯文本、定位/特效/字体全丢），而 libass 那边几百毫秒
     * 之后就绪了 —— 也正是"第二次播放就正常"的由来。
     */
    fun pendingLog(timeoutMs: Long): String =
        "Exo ASS 渲染：libass 首次加载未在 " + timeoutMs + "ms 内完成，本轮按 libass 继续（不退回 SsaParser）"

    /**
     * 异常 -> 一句能贴进日志的原因。首条命中即返回，所以 UnsatisfiedLinkError 这类具体类型必须排在
     * LinkageError 之前：否则"so 没打进包"会被写成泛泛的 LinkageError，排查方向就丢了。
     */
    fun reasonOf(t: Throwable): String = when (t) {
        is UnsatisfiedLinkError ->
            "UnsatisfiedLinkError（libass.so/libasskt.so 未加载：" + brief(t.message) + "）"
        is NoClassDefFoundError -> "NoClassDefFoundError（类缺失：" + brief(t.message) + "）"
        is ExceptionInInitializerError -> "ExceptionInInitializerError（静态初始化失败：" + brief(t.message) + "）"
        is LinkageError -> t.javaClass.simpleName + "（" + brief(t.message) + "）"
        else -> t.javaClass.simpleName + (t.message?.let { "：" + it.take(80) } ?: "")
    }

    private fun brief(message: String?): String = message?.take(80) ?: "-"

    /**
     * 一条字幕格式是否交给 libass：ASS 且不在 Matroska/WebM 容器里。
     *
     * codecs 这一位是必须的：提取阶段解析完的外挂轨，media3 会把 sampleMimeType 改成
     * [CUES_MIME]（见该常量），ASS 身份只剩在 codecs 上。只看 sampleMimeType 时，一条**已经交给
     * libass** 的轨会被日志读成 SsaParser——日志本身就成了误导。
     */
    fun usesLibAss(
        sampleMimeType: String?,
        containerMimeType: String?,
        matroskaMime: String = MATROSKA_MIME,
        webmMime: String = WEBM_MIME,
        codecs: String? = null,
    ): Boolean = route(sampleMimeType, containerMimeType, codecs, matroskaMime, webmMime).libass

    /**
     * 是不是 ASS。两个证据位任一命中即算：
     *  - sampleMimeType ∈ [ASS_MIMES]：外挂 SubtitleConfiguration 在提取阶段就是这个 MIME；
     *  - codecs ∈ [ASS_MIMES]：解析完之后 media3 用 [CUES_MIME] 顶掉 sampleMimeType，原值挪到 codecs。
     */
    fun isAssMime(sampleMimeType: String?, codecs: String? = null): Boolean =
        normalize(sampleMimeType) in ASS_MIMES || normalize(codecs) in ASS_MIMES

    /** 容器里带着它 = 这条轨是从片源里读出来的，不是外挂文件。 */
    fun isEmbedded(
        containerMimeType: String?,
        matroskaMime: String = MATROSKA_MIME,
        webmMime: String = WEBM_MIME,
    ): Boolean = isMatroska(containerMimeType, matroskaMime) || containerMimeType == webmMime

    /** Matroska 容器。库只对 mkv 走 AssNoOpSubtitleParser 那条内嵌通道（见 [embeddedLibass]）。 */
    fun isMatroska(containerMimeType: String?, matroskaMime: String = MATROSKA_MIME): Boolean =
        containerMimeType == matroskaMime

    /**
     * 内嵌 ASS 到底有没有进 libass —— 两个条件缺一不可：
     *  1. 这条轨是**内嵌**（容器里读出来的）ASS；
     *  2. mkv 提取器已经换成 AssMatroskaExtractor（[mkvExtractorWired]，接线结论由
     *     AssSubtitlePipeline 给出：换不上就是 false，画面继续走 media3 的 SsaParser）。
     * webm 不算：库的 AssSubtitleParserFactory.create() 只认 containerMimeType==video/x-matroska
     * 那个分支才返回"不产 cue、由 libass 画"的解析器。
     */
    fun embeddedLibass(
        route: Route,
        containerMimeType: String?,
        mkvExtractorWired: Boolean,
        matroskaMime: String = MATROSKA_MIME,
    ): Boolean = route.ass && !route.external && mkvExtractorWired && isMatroska(containerMimeType, matroskaMime)

    private fun normalize(mime: String?): String = mime?.trim()?.lowercase().orEmpty()

    private fun orDash(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "-"

    /**
     * ASS 层（libass 的 frameSize 坐标系）该占屏幕的那块矩形，返回 [left, top, right, bottom]。
     *
     * 为什么不能直接铺满：PlayerView 的 AspectRatioFrameLayout 按 RESIZE_MODE_FIT 把画面缩到视频宽高比、
     * 居中留黑边（1080p 屏放 1920x800 的片子是最常见的一档）。libass 的 frameSize 就是这块矩形：铺满整屏时
     * 1920x800 的排版会被纵向拉伸 1.35 倍、整体下移，位置也就全错。尺寸还没到时返回整块
     * （此时 ASS 还没有帧，铺满没有副作用）。
     */
    fun videoRect(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int): IntArray {
        val full = intArrayOf(0, 0, viewWidth.coerceAtLeast(0), viewHeight.coerceAtLeast(0))
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return full
        val viewAspect = viewWidth.toDouble() / viewHeight
        val videoAspect = videoWidth.toDouble() / videoHeight
        return if (videoAspect > viewAspect) {
            // 视频更宽：上下留黑边。
            val height = (viewWidth * videoHeight.toDouble() / videoWidth).toInt().coerceIn(1, viewHeight)
            val top = (viewHeight - height) / 2
            intArrayOf(0, top, viewWidth, top + height)
        } else {
            // 视频更高或同比：左右留黑边。
            val width = (viewHeight * videoWidth.toDouble() / videoHeight).toInt().coerceIn(1, viewWidth)
            val left = (viewWidth - width) / 2
            intArrayOf(left, 0, left + width, viewHeight)
        }
    }
}
