package com.whitebear.emby.ui.screens.player

import android.content.Context
import android.os.SystemClock
import android.widget.FrameLayout
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import com.whitebear.emby.core.net.WbLog
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ExoPlayer 路径上的 ASS 交给 libass（ass-media/ass-kt 0.5.1），替掉 media3 的 SsaParser。
 *
 * 接线只在这一个类里，四处缺一不可（依据是库源码本身，不是试出来的）：
 *  1. AssRenderersFactory 往 ExoPlayer 的渲染器列表尾部加一个 AssRenderer —— 那是个空采样渲染器，
 *     唯一职责是每帧把播放位置交给 AssHandler.setVideoTime()，也就是 ASS 的帧时钟。没有它，字幕层
 *     永远收不到 requestRender（AssSubtitleView 的回调只在 setVideoTime 变化时触发）。
 *  2. AssSubtitleParserFactory 挂在 DefaultMediaSourceFactory.setSubtitleParserFactory() 上（1.11.1
 *     唯一会用到它的钩子：ExoPlayer.Builder 上没有这个方法）。已按 1.11.1 字节码核对过这条链路：
 *     parseSubtitlesDuringExtraction 默认 true，于是 createMediaSource() 对外挂字幕自建
 *     Format（无 containerMimeType）→ 问我们的 supportsFormat()/create() → SubtitleExtractor
 *     → ProgressiveMediaSource → 与正片 MergingMediaSource 合并。外挂 .ass/.ssa 在提取阶段
 *     就由库建 AssTrack，不再走 SsaParser。
 *  3. AssHandler.init(player) 必须在 player 建好之后立刻调用（库源码里它 addListener，并用 player 的
 *     looper 建 Handler）；onTracksChanged 靠它把 ASS 轨和渲染器绑起来。
 *  4. mkv 的**内嵌** ASS 走的是提取器这一侧（[extractorsFactory]）：库的 withAssMkvSupport 把
 *     MatroskaExtractor 换成 AssMatroskaExtractor，轨道样本在提取阶段就直接喂 AssHandler。这一步
 *     换不上时内嵌 ASS 才留在 SsaParser 上（[embeddedWired] 说了算）。
 *
 * 任何一步失败都只是“这一层没有”：调用方拿到的工厂退回 media3 默认实现，行为与改动前完全一致。
 */
internal class AssSubtitlePipeline private constructor(
    val handler: AssHandler,
    /**
     * 库的解析工厂。同一个实例同时喂两处：外挂轨的解析入口（[subtitleParserFactory]）和 mkv 提取器
     * 里的内嵌轨（[extractorsFactory]）—— 库自己的 buildWithAssSupport() 也是这么接的。
     */
    private val assParserFactory: AssSubtitleParserFactory,
) {

    /** false = 已判定不可用，两个工厂都退回 media3 默认，不再试探。 */
    private var enabled = true

    /** false = mkv 提取器换不上去（库侧反射/类初始化失败），内嵌 ASS 退回 SsaParser。 */
    private var mkvWired = true

    val isEnabled: Boolean get() = enabled

    /** 内嵌 ASS（mkv）此刻是不是真的由 libass 接管。日志与路由判据都读它，不各说一套。 */
    val embeddedWired: Boolean get() = enabled && mkvWired

    fun renderersFactory(base: RenderersFactory): RenderersFactory {
        if (!enabled) return base
        return try {
            AssRenderersFactory(handler, base)
        } catch (t: Throwable) {
            // 包装失败要连解析器一起退回：只剩 libass 解析器而没有帧时钟，等于把 ASS 字幕整段吞掉。
            disable("renderersFactory：" + AssSubtitlePolicy.reasonOf(t), t)
            base
        }
    }

    /**
     * 字幕解析工厂。外挂 ASS 交 libass；内嵌在 mkv 里的 ASS 在提取器换成功之后也归 libass
     * （判据见 [AssSubtitlePolicy.embeddedLibass]），换不上才退回 media3 的 SsaParser。
     *
     * [subtitleUrl] 只为取证日志服务：media3 的 Format 没有 uri 字段，外挂字幕的 url 只有建
     * SubtitleConfiguration 的那一侧知道（按 id 回查，已去 token）。url 只是日志参数，不参与路由。
     */
    fun subtitleParserFactory(subtitleUrl: (String?) -> String? = { null }): SubtitleParser.Factory =
        if (enabled) {
            RoutingParserFactory(
                assFactory = assParserFactory,
                defaultFactory = DefaultSubtitleParserFactory(),
                subtitleUrl = subtitleUrl,
                embeddedWired = { embeddedWired },
            )
        } else {
            DefaultSubtitleParserFactory()
        }

    /**
     * mkv 内嵌 ASS 的接入点。
     *
     * 依据（库源码 ass-media 0.5.1，kt/AssPlayer.kt 的 withAssMkvSupport）：在 ExtractorsFactory 上
     * 遍历 createExtractors() 的结果，把每个 MatroskaExtractor 换成 ass-media 的 AssMatroskaExtractor
     * （extractor/AssMatroskaExtractor.kt）。换上的那一个在 startMasterElement(ID_EBML) 里把自己的
     * ExtractorOutput 包成 AssSubtitleExtractorOutput，于是字幕轨的 TrackOutput 变成 AssTrackOutput：
     *  - format() 认 text/x-ssa，sampleMetadata() 把每条对话直接交给 AssHandler.readTrackDialogue()
     *    —— 这就是内嵌 ASS 进 libass 的那一步，不经过 SsaParser；
     *  - 同时把 MKV 附件里的字体交给 AssHandler.addFont()，视频尺寸交给 setVideoSize()。
     *
     * 失败（库按反射读 media3 的 MatroskaExtractor 私有字段，media3 一改字段名就会在这里炸）必须
     * 静默：catch 到就当没接过，原工厂照跑，内嵌 ASS 回到 SsaParser。
     */
    fun extractorsFactory(base: ExtractorsFactory): ExtractorsFactory =
        if (enabled) {
            MkvExtractorsFactory(base, assParserFactory, handler, ::onMkvFailure)
        } else {
            base
        }

    private fun onMkvFailure(t: Throwable) {
        if (!mkvWired) return
        mkvWired = false
        WbLog.warn(TAG, AssSubtitlePolicy.embeddedExtractorFailLog(AssSubtitlePolicy.reasonOf(t)), t)
    }

    fun attach(player: ExoPlayer) {
        if (!enabled) return
        try {
            handler.init(player)
        } catch (t: Throwable) {
            disable("init：" + AssSubtitlePolicy.reasonOf(t), t)
        }
    }

    /**
     * 与 player 成对的三步收尾。ass-media 0.5.1 的 AssHandler 没有 release()（库源码里只有
     * init/setRenderCallback/setVideoTimeCallback），等价动作是：摘掉两个回调（ASS 层不再被驱动），
     * 再释放 native Ass（Ass.release() 本身幂等，并带 finalize 兜底）。
     */
    fun release() {
        enabled = false
        runCatching { handler.videoTimeCallback = null }
        runCatching { handler.renderCallback = null }
        runCatching { handler.ass.release() }
    }

    private fun disable(reason: String, t: Throwable?) {
        enabled = false
        WbLog.warn(TAG, AssSubtitlePolicy.fallbackLog(reason), t)
    }

    /**
     * 三路分流：
     *  - 外挂 ASS → libass（库的 AssSubtitleParserFactory）；
     *  - mkv 内嵌 ASS 且提取器已换 → 仍走库（库在这个组合下返回 AssNoOpSubtitleParser：cue 一个都不产，
     *    画面由 AssTrackOutput 那一侧画）—— 两个入口都归库，就不会出现双层字幕；
     *  - 其余（SRT/VTT/TTML/PGS、接不上提取器的内嵌 ASS）→ DefaultSubtitleParserFactory。
     *
     * 这个 create() 就是外挂 .ass 的入口，已经在 media3 1.11.1 上按字节码核对过：
     * DefaultMediaSourceFactory.createMediaSource() 在 parseSubtitlesDuringExtraction（默认 true）
     * 下，对外挂字幕先建 Format（只设 sampleMimeType/language/selectionFlags/roleFlags/label/id，
     * **不设 containerMimeType**），再用它问 subtitleParserFactory.supportsFormat()/create()，
     * 拿到的 parser 塞进 SubtitleExtractor → ProgressiveMediaSource → 与正片 MergingMediaSource 合并。
     * 所以外挂 ASS 在这里的 Format 一定是"text/x-ssa + container=null"。
     *
     * 取证：同一个 Format 只打一行，track 建好只打一行——create() 由 SubtitleExtractor 在加载阶段调用，
     * 不设限会被重复调用刷屏。
     */
    private class RoutingParserFactory(
        private val assFactory: AssSubtitleParserFactory,
        private val defaultFactory: DefaultSubtitleParserFactory,
        private val subtitleUrl: (String?) -> String?,
        private val embeddedWired: () -> Boolean,
    ) : SubtitleParser.Factory {

        private val logged = HashSet<String>()

        override fun supportsFormat(format: Format): Boolean =
            defaultFactory.supportsFormat(format) || assFactory.supportsFormat(format)

        override fun getCueReplacementBehavior(format: Format): Int =
            if (defaultFactory.supportsFormat(format)) {
                defaultFactory.getCueReplacementBehavior(format)
            } else {
                assFactory.getCueReplacementBehavior(format)
            }

        override fun create(format: Format): SubtitleParser {
            val route = AssSubtitlePolicy.route(format.sampleMimeType, format.containerMimeType, format.codecs)
            logFormatOnce(format)
            if (route.libass) {
                // 库的 AssSubtitleParserFactory.create() 里就是建 AssTrack 的那一步（AssHandler.createTrack），
                // 拿到返回说明这条外挂 ASS 已经交给 libass，而不是 media3 的 SsaParser。
                val parser = assFactory.create(format)
                logTrackOnce(format, external = true)
                return parser
            }
            // 内嵌 mkv ASS + 提取器已换：库期望的走法。AssSubtitleParserFactory.create() 在
            // container=video/x-matroska 且 renderType≠CUES 时返回 AssNoOpSubtitleParser（一个 cue 都不产），
            // 画面由 AssTrackOutput 那一侧直接交给 libass —— 两边都走库，就不会出现"libass 画一遍、
            // media3 的 TextRenderer 再用 SsaParser 画一遍"的双层字幕。
            if (AssSubtitlePolicy.embeddedLibass(route, format.containerMimeType, embeddedWired())) {
                val parser = assFactory.create(format)
                logTrackOnce(format, external = false)
                return parser
            }
            if (!defaultFactory.supportsFormat(format)) {
                // 我们答了 supportsFormat=true（库认得）而 media3 默认实现不认：只有库这一条路。
                // 这不是 ASS，所以不打"libass 轨道已建"。
                return assFactory.create(format)
            }
            // 这一行只在提取器真没换上的时候出现（换上了的话内嵌 ASS 根本走不到这里）。
            if (route.ass) WbLog.warn(TAG, AssSubtitlePolicy.embeddedLog(trackOf(format)))
            return defaultFactory.create(format)
        }

        /** 内嵌走库时顺带交代一句：这条轨已经是 libass 的了（与 [embeddedLog] 互斥）。 */
        private fun logTrackOnce(format: Format, external: Boolean) {
            if (!logged.add("track:" + keyOf(format))) return
            WbLog.warn(
                TAG,
                AssSubtitlePolicy.trackCreatedLog(
                    id = format.id,
                    external = external,
                    containerMimeType = format.containerMimeType,
                ),
            )
            if (!external) WbLog.warn(TAG, AssSubtitlePolicy.embeddedLibassLog(trackOf(format)))
        }

        private fun logFormatOnce(format: Format) {
            if (!logged.add("format:" + keyOf(format))) return
            WbLog.warn(
                TAG,
                AssSubtitlePolicy.formatLog(
                    id = format.id,
                    sampleMimeType = format.sampleMimeType,
                    containerMimeType = format.containerMimeType,
                    codecs = format.codecs,
                    language = format.language,
                    label = format.label,
                    url = subtitleUrl(format.id),
                ),
            )
        }

        private fun keyOf(format: Format): String =
            format.id + "|" + format.sampleMimeType + "|" + format.containerMimeType + "|" + format.codecs

        private fun trackOf(format: Format): String =
            (format.id ?: "-") + "/" + (format.language ?: "-")
    }

    /**
     * 库的 [withAssMkvSupport] 外面再包一层 catch：库那一层是惰性的（失败发生在 media3 调
     * createExtractors() 的时候，也就是 prepare 阶段），不在这里接就是一次播放崩溃。
     *
     * 一旦失败就永久退回 base：同一个播放器上的下一次 prepare 不该再试一遍。
     */
    private class MkvExtractorsFactory(
        private val base: ExtractorsFactory,
        private val assFactory: AssSubtitleParserFactory,
        private val handler: AssHandler,
        private val onFailure: (Throwable) -> Unit,
    ) : ExtractorsFactory {

        private var delegate: ExtractorsFactory? = null

        /** 库侧已经坏过一次：后续一律走原工厂。 */
        private var failed = false

        override fun createExtractors(): Array<Extractor> {
            if (failed) return base.createExtractors()
            return try {
                val wired = delegate ?: base.withAssMkvSupport(assFactory, handler).also { delegate = it }
                wired.createExtractors()
            } catch (t: Throwable) {
                // AssMatroskaExtractor 的静态块按反射读 MatroskaExtractor 的 extractorOutput /
                // subtitleSample，media3 改字段名就会在这里抛 ExceptionInInitializerError。
                failed = true
                delegate = null
                onFailure(t)
                base.createExtractors()
            }
        }
    }

    companion object {

        private const val TAG = "Player"

        /** 库里 AssHandlerConfig 的默认值（glyphSize / cacheSize / maxRenderPixels）。 */
        private const val GLYPH_SIZE = 10000
        private const val CACHE_SIZE = 128
        private const val MAX_RENDER_PIXELS = 0

        /**
         * native 探测的上限：**只是"等多久"，不是"多久算坏"**。
         *
         * `AssHandler.ass` 是 lazy 的，第一次访问才会 System.loadLibrary("asskt") + nativeAssInit()，
         * 一次 createRender() 才能证明整条通路可用。放到工作线程上等，是为了让"驱动 hang 住"不变成
         * 主线程 ANR；而等满这个预算仍然没回来的一趟（首播冷启动就是），结论是**未知**而不是"没有
         * libass"—— 见 [NativeProbe] 与 [AssSubtitlePolicy.pendingLog]。
         */
        private const val NATIVE_PROBE_TIMEOUT_MS = 2000L

        /**
         * 一次探针的结论 —— **三态，不是两态**。
         *
         * 旧实现只有"可用 / 起一句原因"两态，于是"预算内没跑完"被迫读成"这台设备没有 libass"，
         * 首播整场退成 SsaParser（纯文本）。现在超时是 [initialized] = false 且 [failure] = null（未知），
         * 调用方据此继续按 libass 走，只有确定的异常才退回 SsaParser。
         */
        internal data class NativeProbe(
            /** true = 预算内真的建出过 render 并放掉了。 */
            val initialized: Boolean,
            /** 非空 = 确定失败（so 载不进来 / ass_init 抛异常），这一场必须退回 SsaParser。 */
            val failure: String?,
            /** 这一次探针的毫秒数；超时时为 null（读不到就写"未知"，不写 0）。 */
            val elapsedMs: Long?,
        )

        /**
         * 最近一次探针的结论，给"字幕渲染器"那一行取证用。写在探针线程上，所以是 @Volatile。
         */
        @Volatile
        internal var lastProbe: NativeProbe? = null
            private set

        /** 预热一个进程只做一次（装 so + 建一次字体缓存）。 */
        private val prewarmStarted = AtomicBoolean(false)

        /**
         * libass 预热：**播放页一进入就调**，不阻塞、不产出结论。
         *
         * 冷启动那一趟的真实代价是 `System.loadLibrary("asskt")`（连带 libass.so / libc++_shared.so）
         * 加上 ass 初始化与 /system/fonts 的第一次字体扫描；它发生在 [AssHandler.ass] 这个 lazy 的第一次
         * 访问上。把它挪到一个后台线程上先做掉，起播那一刻的探测（[createOrNull]）就只剩"已经载好"的快路径。
         *
         * 用的是**另一份** AssHandler/Ass：与真正播放那一份毫无共享状态，所以预热与播放并发也不会打架。
         * 失败只留一行日志 —— 结论仍然由 [createOrNull] 那一次探针给出。
         */
        fun prewarm() {
            if (!prewarmStarted.compareAndSet(false, true)) return
            val thread = Thread({
                val startedAt = SystemClock.elapsedRealtime()
                try {
                    val warm = AssHandler(AssRenderType.OVERLAY_CANVAS, config())
                    try {
                        warm.ass.createRender().release()
                    } finally {
                        runCatching { warm.ass.release() }
                    }
                    WbLog.warn(
                        TAG,
                        "libass 预热完成（耗时=" + (SystemClock.elapsedRealtime() - startedAt) + "ms，一个进程一次）",
                    )
                } catch (t: Throwable) {
                    WbLog.warn(TAG, "libass 预热失败（不影响本轮路由）：" + AssSubtitlePolicy.reasonOf(t), t)
                }
            }, "wb-ass-prewarm")
            thread.isDaemon = true
            thread.start()
        }

        /** null = 这台设备用不了（类缺失 / 确定失败），调用方静默退回 SsaParser。 */
        fun createOrNull(): AssSubtitlePipeline? {
            val handler: AssHandler
            val parserFactory: AssSubtitleParserFactory
            try {
                handler = AssHandler(AssRenderType.OVERLAY_CANVAS, config())
                // 库的解析工厂只是个壳（只持 handler），构造成功即证明这个类在包里。
                parserFactory = AssSubtitleParserFactory(handler)
            } catch (t: Throwable) {
                WbLog.warn(TAG, AssSubtitlePolicy.fallbackLog("AssHandler 构造：" + AssSubtitlePolicy.reasonOf(t)), t)
                return null
            }
            val probe = probeNative(handler)
            lastProbe = probe
            if (probe.failure != null) {
                // 确定失败才是"这台设备没有 libass"：so 载不进来、ass_init 抛异常。
                WbLog.warn(TAG, AssSubtitlePolicy.fallbackLog(probe.failure))
                return null
            }
            // 预算内没跑完 = **未知**，不再等于不可用：照旧把 ASS 交给 libass。
            if (!probe.initialized) WbLog.warn(TAG, AssSubtitlePolicy.pendingLog(NATIVE_PROBE_TIMEOUT_MS))
            return AssSubtitlePipeline(handler, parserFactory)
                .also { WbLog.warn(TAG, AssSubtitlePolicy.startedLog()) }
        }

        /**
         * 探针：`handler.ass`（lazy → loadLibrary + ass_init）再加一次 `createRender().release()`。
         * 前两步合起来就是"首次加载"的全部成本。
         *
         * 超时后这个线程**不会被丢弃**：它继续把 createRender/release 跑完（几百毫秒），而这与播放侧
         * 后来建的那一个 render 是两个独立对象（`Ass.createRender()` 每次返回新对象），共享的只有
         * `Ass` 的 lazy 初始化 —— 那是同步的，两边不会同时初始化 native。
         */
        private fun probeNative(handler: AssHandler): NativeProbe {
            var failure: Throwable? = null
            val startedAt = SystemClock.elapsedRealtime()
            val probe = Thread({
                try {
                    // 只为证明 native 可用：建一个 render 立刻放掉，AssHandler 之后会自己建真正的那一个。
                    handler.ass.createRender().release()
                } catch (t: Throwable) {
                    failure = t
                }
            }, "wb-ass-native-probe")
            probe.isDaemon = true
            probe.start()
            probe.join(NATIVE_PROBE_TIMEOUT_MS)
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val error = failure
            return when {
                probe.isAlive -> NativeProbe(initialized = false, failure = null, elapsedMs = null)
                error != null ->
                    NativeProbe(initialized = false, failure = AssSubtitlePolicy.reasonOf(error), elapsedMs = elapsed)
                else -> NativeProbe(initialized = true, failure = null, elapsedMs = elapsed)
            }
        }

        /** 库里 [AssHandlerConfig] 的唯一构造点：预热与真播放必须用同一组值。 */
        private fun config(): AssHandlerConfig = AssHandlerConfig(GLYPH_SIZE, CACHE_SIZE, MAX_RENDER_PIXELS)
    }
}

/**
 * libass 画出来的那一层：一个不可聚焦、不接点击的 FrameLayout，里面只放库的 AssSubtitleView
 * （OVERLAY_CANVAS 时它内部是 AssSubtitleCanvasView —— 普通 View，画在窗口的视图树里，所以 screencap
 * 截得到；不需要 TextureView 那条 EGL 线程）。
 *
 * 自己算子视图的矩形（[AssSubtitlePolicy.videoRect]）：libass 的 frameSize 必须等于画面矩形，
 * 铺满整屏会让 2.40:1 的片子把字幕纵向拉伸。视频尺寸变化时 requestLayout 重算。
 */
internal class AssSubtitleOverlay(context: Context, handler: AssHandler) : FrameLayout(context) {

    private val subtitle = AssSubtitleView(context, handler)
    private var bound: Player? = null

    private val videoSizeListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            requestLayout()
        }
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(true)
        addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun bind(player: Player?) {
        if (bound === player) return
        bound?.removeListener(videoSizeListener)
        bound = player
        player?.addListener(videoSizeListener)
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        bound?.removeListener(videoSizeListener)
        bound = null
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // 已 release 的 player 读 videoSize 会抛；这里只是摆位置，读不到就按整块铺。
        val video = runCatching { bound?.videoSize }.getOrNull()
        val rect = AssSubtitlePolicy.videoRect(right - left, bottom - top, video?.width ?: 0, video?.height ?: 0)
        subtitle.layout(rect[0], rect[1], rect[2], rect[3])
    }
}
