package com.whitebear.emby.ui.screens.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.PLAYER_ENGINE_EXOPLAYER
import com.whitebear.emby.core.data.PLAYER_ENGINE_MPV
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.chosenPlayerEngine
import com.whitebear.emby.core.data.isPlayable
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.core.model.PlaybackInfoResponse
import com.whitebear.emby.core.model.millisToTicks
import com.whitebear.emby.core.model.ticksToMillis
import com.whitebear.emby.core.net.PlaybackAuth
import com.whitebear.emby.core.net.PlaybackHttp
import com.whitebear.emby.core.net.PlaybackLoadErrorPolicy
import com.whitebear.emby.core.net.WbLog
import com.whitebear.emby.core.play.PlaybackResolver
import com.whitebear.emby.core.play.ProgressReporter
import com.whitebear.emby.core.play.ResolvedPlayback
import io.github.peerless2012.ass.media.AssHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 加载圈下面那行字的三态。它和 [PlayerUi.loadSpeedBytesPerSec] 一起决定文案：
 *  - [CONNECTING]：还在等第 2 个采样点（通常 <1s），显示"连接中…"；
 *  - [MEASURED]：已经有速率，显示"2.4 MB/s"；
 *  - [UNAVAILABLE]：采样器这一拍算不出速率（字节不再增长 / 媒体还没往前走）。
 *    没有字节源时 ViewModel 会用码率估算顶上一个数（带 ≈，见 [PlayerUi.loadSpeedEstimated]），
 *    只有在**连码率都不知道**（或播放器没在拉数据）时才真的显示"—"。
 *
 * 没有"加载中…"这一态：那是上一轮的占位文案，用户明确要求换成真实速度。
 */
enum class LoadSpeedPhase { CONNECTING, MEASURED, UNAVAILABLE }

/**
 * Everything the player chrome renders. Positions always come from the active engine (libmpv or
 * ExoPlayer); there is no synthetic clock anywhere in this screen.
 */
data class PlayerUi(
    val title: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    /**
     * 引擎正在等数据：libmpv 的 `paused-for-cache`，ExoPlayer 的 `STATE_BUFFERING`。
     *
     * 和 [buffering] 分开，是因为 [buffering] 承担的是"缓冲中…"角标，而这个字段的唯一用途是
     * 把加载圈叫出来——拖动进度条之后的重新缓冲同样是 stalled，所以 [loading] 之外还要看它。
     */
    val stalled: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val loading: Boolean = true,
    val notice: String? = null,
    /**
     * B4：跳过片头/片尾那一行提示（左上角，3 秒后消失）。
     *
     * 和 [notice] 分开是因为位置不同：notice 是顶部居中的通用提示（音轨不支持之类），
     * 而"已跳过片头"必须贴在画面左上角、不能挡住中间那块正在播放的画面。
     */
    val skipHint: String? = null,
    val error: String? = null,
    val ended: Boolean = false,
    val nextUpTitle: String? = null,
    val countdown: Int = 0,
    /**
     * Bytes per second the engine is pulling, over the newest [LOAD_SPEED_WINDOW_POINTS] positive counter
     * growth (see [LoadSpeedSampler]; one interval is enough). It stays set for [LOAD_SPEED_HOLD_MS]
     * after the counter stops growing (a fully buffered stream, a local file), and is null once that
     * grace runs out or when this engine cannot answer at all — [loadSpeedPhase] says which of the two,
     * so a rate is never invented as 0 B/s.
     */
    val loadSpeedBytesPerSec: Double? = null,
    /** 上面那个速率处于三态中的哪一态；见 [LoadSpeedPhase]。 */
    val loadSpeedPhase: LoadSpeedPhase = LoadSpeedPhase.CONNECTING,
    /**
     * 上面那个速率是**推算**出来的（所有字节源都读不到，用码率估算），不是引擎实测。
     *
     * UI 用它在数字前加一个 ≈：同样是"2.4 MB/s"，实测和推算必须一眼区分开，否则这个兜底就成了撒谎。
     */
    val loadSpeedEstimated: Boolean = false,
    /** Episode neighbours of the current item; both false for movies and while the list loads. */
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    /**
     * True while the bundled libmpv engine owns playback. The screen then renders a plain
     * [android.view.SurfaceView] instead of a Media3 PlayerView and no ExoPlayer is ever built.
     */
    val mpvActive: Boolean = false,
    /**
     * 音频已经在走、画面还没到：**加载层收掉**（黑底/背景图），让用户看到"正在播放、画面还没到"，
     * 而不是一个转十几秒的"加载中"。判据见 [AudioFirstPolicy]。
     *
     * 它不改 [loading] 本身 —— 就绪判据仍然是画面，失败（[error] / [stalled]）也照旧能显示加载圈。
     */
    val audioOnly: Boolean = false,
    /**
     * 加载层中间那行字后面补的一句状态（本单新增）：10-bit 软解路径显示 `软件解码中…`，
     * 让"首帧慢"看起来是"它在算"而不是"死机了"。非软解路径是 null，加载层与改动前完全一样。
     *
     * 取值与门槛都在 [SlowStartHint] 里；它只影响文案，不参与任何判定。
     */
    val loadingHint: String? = null,
    /**
     * 起播最少缓冲秒数（[StartupBufferTarget]）：按本场码率算出来的门槛，0 = 还没算出来（还没拿到码率）。
     *
     * 它只用于加载文案（"缓冲 x.x s / N s"），不改任何引擎参数 —— 参数在 [ExoLoadTuning] 与 mpv 那一侧。
     */
    val startupBufferTargetSeconds: Int = 0,
    /**
     * 前方还有多少秒缓冲（两个引擎统一换算成"播头之前还有多久"）：ExoPlayer 是
     * buffered - position，mpv 是 demuxer-cache-time - time-pos。null = 这一拍读不到。
     */
    val bufferAheadSeconds: Double? = null,
)

/**
 * Owns the playback engine plus the whole playback state machine: loading metadata, resolving the
 * stream, direct -> transcode fallback, progress reporting and next-episode auto play.
 *
 * Two engines share this state machine, and the ladder lives in [decideEngine]
 * (ASS 路由 > 用户强制引擎 > 默认 ExoPlayer > mpv 能力兜底):
 *  - the bundled [MpvPlayer] (libmpv) renders into a SurfaceView **always** when the item's subtitle is
 *    ASS/SSA with `assPreferMpv` on and libmpv is usable, and whenever the user explicitly picked MPV.
 *    The ASS route outranks the engine pref: libass is the only renderer here that restores ASS
 *    positioning/effects, so forcing `EXOPLAYER` in the settings must not silently turn an ASS item into
 *    plain text;
 *  - Media3 ExoPlayer is the **default** engine (measured: prepare→首帧 2848ms/5244ms against libmpv's
 *    loadfile→首帧 4707ms on this device, where mediacodec-copy cannot present a picture and mpv is stuck
 *    in software decode — see [EngineLadder.REASON_DEFAULT_EXO]).
 *
 * Both directions are one-shot per playback ([mpvFallbackUsed], [mpvRetryFromExoUsed]) and silent: a
 * libmpv that fails hands over to ExoPlayer at the same position, and an ExoPlayer that cannot fetch
 * or decode the stream hands back to libmpv the same way — never a black surface, never a loop.
 *
 * The ASS route carries a third, independent one-shot ([assRetryUsed]): after a fallback the item may
 * still go back to libmpv once *because the subtitle is ASS*, so a transient failure (a Surface that
 * arrived late) cannot cost the whole playback its libass layout. Three hops at most, and the last
 * hop only ever exists for ASS.
 *
 * Created from [PlayerScreen] via `remember`; [release] must be called when the screen goes away.
 */
@OptIn(UnstableApi::class)
class PlayerViewModel(
    context: Context,
    initialItemId: String,
    initialResumeTicks: Long,
) {
    private val repository = ServiceLocator.repository
    private val sessionStore = ServiceLocator.sessionStore
    private val prefsStore = ServiceLocator.prefsStore
    private val reporter = ProgressReporter(repository)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * 最近一次开播时的会话 token。它只当 [sessionTokenNow] 的兜底：广播/请求真正用的是**当前会话
     * token**，否则静默重登换了 token 之后，头与 URL 会一起停在旧值上（见 [PlaybackAuth]）。
     */
    @Volatile
    private var requestToken: String = ""

    /** 播放链路上唯一的 token 读法：当前会话 → 兜底上一次开播时的那一份。 */
    private fun sessionTokenNow(): String =
        sessionStore.session.value?.token?.takeIf { it.isNotBlank() } ?: requestToken

    private val httpDataSourceFactory = PlaybackHttp.dataSourceFactory { sessionTokenNow() }

    private val appContext: Context = context

    private var playerInstance: ExoPlayer? = null

    /**
     * Built lazily and only for the ExoPlayer engine. The MPV engine decodes in libmpv, and building
     * an ExoPlayer there would keep a second decoder pipeline alive (battery, audio focus, extra HLS
     * requests) with nothing to show for it.
     */
    val player: ExoPlayer
        get() = playerInstance ?: buildExoPlayer()

    /**
     * ASS 渲染层（libass）。null = 这台设备用不了，字幕退回 media3 的 SsaParser —— 与改动前一致。
     *
     * 状态对象而不是普通字段：PlayerScreen 要在 Compose 里读它决定这一层合不合成，写死在
     * 构造期会让"player 建好之前那次重组"永远看不到它。
     */
    private var assPipeline by mutableStateOf<AssSubtitlePipeline?>(null)

    /** 建过就不再建：一场播放只探一次 native，失败后不再重试（重复失败只会拖慢起播）。 */
    private var assPipelineTried: Boolean = false

    /**
     * PlayerScreen 用它在这一层之上叠 [AssSubtitleOverlay]；null = 不合成 ASS 层。
     *
     * 已判定不可用（[AssSubtitlePipeline.isEnabled] 为 false，例如 AssRenderersFactory 包装失败）时也返回
     * null：那时 ASS 既没有帧时钟也没有解析器，叠上去只是一层永远不画东西的空 View。
     */
    val assHandler: AssHandler?
        get() = assPipeline?.takeIf { it.isEnabled }?.handler

    private fun buildExoPlayer(): ExoPlayer {
        val ass = assPipelineOrNull()
        // 外挂 .ass/.ssa 的解析入口：解析工厂挂在 media source 工厂上（media3 1.11.1 的
        // parseSubtitlesDuringExtraction 默认 true，提取阶段就会用它），而不是 ExoPlayer.Builder ——
        // 后者在这个版本上没有 setSubtitleParserFactory。
        val parserFactory = ass?.subtitleParserFactory { id -> id?.let { subtitleUrlById[it] } }
            ?: DefaultSubtitleParserFactory()
        // 内嵌 ASS（mkv）的入口在**提取器**上：库的 withAssMkvSupport 把 DefaultExtractorsFactory
        // 造出来的 MatroskaExtractor 换成 AssMatroskaExtractor。1.11.1 的 DefaultMediaSourceFactory
        // 只有构造器收 ExtractorsFactory（没有 setExtractorsFactory），所以从这里进。
        // 换不上时 [AssSubtitlePipeline.extractorsFactory] 自己退回 base，外面拿到的就是原工厂。
        val extractors = DefaultExtractorsFactory()
        // setSubtitleParserFactory 是接口的默认方法，只有 DefaultExtractorsFactory 会真的记住它；
        // 上面一包，DefaultMediaSourceFactory 里的那次转发（DelegateFactoryLoader → 默认方法）就落空了。
        // 这里显式设一次，mkv 里的 SRT/WebVTT、其它容器的文本字幕仍按同一套路由解析。
        extractors.setSubtitleParserFactory(parserFactory)
        // 顺序是有讲究的，两层都不能少：
        //  - ASS 先包：MkvExtractorsFactory 靠反射把 MatroskaExtractor 换成自己的子类，前提是它
        //    直接拿到 media3 造出来的原 extractor；先被别的转发层包住就换不上了。
        //  - DV 再套最外层：它的 TrackOutput 必须比 ASS 的 ExtractorOutput 更早看到 format()，
        //    改完 mime/codecs 之后才轮到 SampleQueue / 轨道选择器。
        val assExtractors = ass?.extractorsFactory(extractors) ?: extractors
        val dvExtractors = DvHevcExtractors.wrap(assExtractors)
        // 一行证据：ASS 那一层到底换上了没有、DV 那一层是开是关。真机上"内嵌字幕没了"和
        // "DV 没降到 HEVC"只能靠这一行区分。
        WbLog.warn(
            TAG,
            DvHevcFallback.factoryChainLog(assWired = assExtractors !== extractors),
        )
        val sources = DefaultMediaSourceFactory(httpDataSourceFactory, dvExtractors)
        sources.setSubtitleParserFactory(parserFactory)
        // 装载错误策略：只把 IO 族（2000/2001/2002）的重试从默认 3 次/0-2s 放宽到 5 次/1-16s，
        // 4xx 与解析错误照旧走 media3 默认（见 PlaybackLoadErrorPolicy 的注释）。
        sources.setLoadErrorHandlingPolicy(loadErrorPolicy)
        return ExoPlayer.Builder(appContext)
            .setRenderersFactory(exoRenderersFactory(ass))
            .setMediaSourceFactory(sources)
            .setLoadControl(loadControl())
            .build()
            .also { built ->
                playerInstance = built
                built.addListener(playerListener)
                // 起播时间线与稳态卡顿的取证口（丢帧 / 已处理帧 / 音频欠载 / 首帧）。
                built.addAnalyticsListener(exoAnalyticsListener)
                // 库源码里 init() 只做两件事：addListener + 用 player 的 looper 建 Handler。
                // 必须在 player 建好之后、起播之前调用，否则 onTracksChanged/onVideoSizeChanged 全收不到。
                ass?.attach(built)
            }
    }

    /**
     * 第一次建 ExoPlayer 时探一次 libass，之后复用结论。
     *
     * [AssSubtitlePipeline.createOrNull] 自己会吞掉 native 异常并打回落日志；外面这层 runCatching 是给
     * "类本身都缺"那种 NoClassDefFoundError 兜底的（类校验可能发生在方法体内 try 之前，必须在这里接）。
     */
    private fun assPipelineOrNull(): AssSubtitlePipeline? {
        assPipeline?.let { return it }
        if (assPipelineTried) return null
        assPipelineTried = true
        val created = runCatching { AssSubtitlePipeline.createOrNull() }.getOrElse { t ->
            WbLog.warn(TAG, AssSubtitlePolicy.fallbackLog("加载 ass-media：" + AssSubtitlePolicy.reasonOf(t)), t)
            null
        }
        assPipeline = created
        return created
    }

    /**
     * Media3 buffers for a different purpose than it starts playback for, and the two must not be mixed:
     * `bufferForPlaybackMs` is what the user waits for before the first frame, `minBufferMs` is what has
     * to be on disk before a stall turns into a rebuffer. So only the buffer window moves:
     *  - playback start / after rebuffer: 标准档保持 Media3 默认（1s / 2s），**高码率档**（>= 20Mbps）
     *    抬到 2s / 3s —— 40Mbps 上默认的 1s 只有 5MB，一过启动抖动就见底（[ExoLoadTuning]）；
     *  - forward window 15s..60s instead of 50s..50s: 15s rides out a Wi-Fi hiccup without a rebuffer, and
     *    60s at ~8Mbps 1080p is ~60MB, which a low-RAM device should not hold - hence the halved pair
     *    below. The byte target stays the hard cap (`prioritizeTimeOverSizeThresholds = false`, written
     *    out explicitly because a library default is not a promise), so a high-bitrate stream is cut off
     *    by memory before it is cut off by OOM - and the byte target itself is no longer Media3's
     *    144MB/131MB default, see [ExoBufferBudget];
     *  - a 15s back buffer (keyframe aligned) makes a small rewind free instead of a fresh request.
     *
     * Reference-client experience behind these numbers: it keeps the two playback thresholds at the
     * Media3 defaults and only scales the window, and it shrinks the window on `isLowRamDevice()`.
     */
    private fun loadControl(): LoadControl {
        val lowRam = (appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.isLowRamDevice == true
        val bufferBytes = ExoBufferBudget.bufferBytesFor(lowRam)
        // 档位不在这里定：ExoPlayer 在播放页第一帧组合里就被建出来了，那时 PlaybackInfo 还没回来、
        // 码率还是未知。真正的定档发生在 prepare（[TieredLoadControl.onPrepared]），参数与取值理由
        // 见 [ExoLoadTuning]。
        return TieredLoadControl(
            lowRam = lowRam,
            bufferBytes = bufferBytes,
            bitrateBitsPerSecond = { mediaBitrate() },
        )
    }

    /**
     * AC3/E-AC3/DTS/TrueHD 这类 MediaCodec 解不了的音轨，只能交给 Media3 的 ffmpeg 音频扩展
     * （[FfmpegAudioExtension.RENDERER]）。扩展没打进包时 Media3 自己吞掉 ClassNotFoundException、
     * 静默回退 MediaCodec，所以"扩展到底在不在包内、版本是多少"只能靠下面这行日志区分。
     */
    private fun exoRenderersFactory(ass: AssSubtitlePipeline?): RenderersFactory {
        // 默认 ON：系统解码器优先，系统没有这一族解码器时才交给扩展（本单要的正是这个语义）。
        // PREFER 只在用户显式打开"强制 FFmpeg 音频"时用 —— 那样连 AAC 也走软解，白费性能。
        val extensionMode = if (prefs.forceFfmpegAudio) {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        } else {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        }
        val modeText = if (extensionMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER) {
            "PREFER"
        } else {
            "ON"
        }
        WbLog.warn(
            TAG,
            FfmpegAudioExtension.logLine(ffmpegStatus, modeText) +
                " 解码器降级=" + DecodeStrategy.yesNo(DecodeMode.exoDecoderFallback(prefs.decodeMode)),
        )
        val base = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(extensionMode)
            // 硬解初始化失败时 Media3 默认把 4000/4003 直接抛给我们，那一步的代价是整场换 mpv
            // （本机 loadfile→首帧 ≈ 4.7s）。打开降级后它先试下一个候选解码器再决定失败。
            // 参考客户端同样开着这个开关（ChaiChaiEmby 反编译 zs2.java:270 setEnableDecoderFallback(true)）。
            // A5：软解优先时关掉降级，让"这台设备解不了"尽快变成一次明确的失败，而不是在候选解码器之间来回试。
            .setEnableDecoderFallback(DecodeMode.exoDecoderFallback(prefs.decodeMode))
        // AssRenderersFactory 只在默认列表尾部追加一个"空采样"AssRenderer，它每帧把播放位置交给
        // AssHandler.setVideoTime() —— ASS 帧时钟就是它。其余渲染器原样来自 base。
        return ass?.renderersFactory(base) ?: base
    }

    var ui by mutableStateOf(PlayerUi())
        private set

    private var itemId: String = initialItemId
    private var currentItem: ItemDto? = null
    private var prefs = PlaybackPrefs()
    private var playbackInfo: PlaybackInfoResponse? = null
    private var resolved: ResolvedPlayback? = null
    private var pendingResumeTicks: Long = initialResumeTicks
    private var resumeApplied: Boolean = initialResumeTicks <= 0L
    /**
     * 上报生命周期（Start/Stop 守恒 + 切场收尾）。判定全在 [ReportLifecycle] 里，因为它有单测；
     * 这两个回调才是真的发包。
     */
    private val reports = ReportLifecycle(
        emitStart = ::reportStartedNow,
        emitStop = ::reportStoppedNow,
    )
    private var transcodeFallbackUsed = false
    private var directFallbackUsed = false
    /**
     * 403 的一次性自愈（判定在 [Playback403Recovery] 里，它有单测）：每次播放最多重建一次播放源，
     * 第二次 403 就停手并给出可读错误。换场（[load]）才复位，换引擎/换片源不重新给机会。
     */
    private val recovery403 = Playback403Recovery()

    /**
     * 断流后的一次性重连（判定在 [PlaybackIoRecovery] 里，它有单测）：**播了 > 60s 之后**的 IO 错误才
     * 触发，每场最多一次。它不换引擎，只是把 403 自愈那条"清快照 → 重取 PlaybackInfo → 按当前位置
     * prepare"的路径再走一遍 —— 中转/反代掐掉长连接之后，需要的正是重新握一条连接。
     */
    private val recoveryIo = PlaybackIoRecovery()

    /**
     * 媒体装载的重试策略（IO 族 5 次指数退避 1/2/4/8/16s，见 [PlaybackLoadErrorPolicy]）。它同时是
     * "播放IO错误"取证行里**已读字节/请求Range** 的唯一来源 —— 播放器状态里没有这两个量。
     */
    private val loadErrorPolicy = PlaybackLoadErrorPolicy()

    /** 这一场换过引擎的原因（诊断面板「引擎来源：… 切换原因=…」的唯一来源）；null = 没换过。 */
    private var engineSwitchReason: String? = null

    /** 起播那一刻的 mpv 硬件档结论（[DecodeStrategy] 的输入，诊断面板重建那一行时复用）。 */
    private var decodeStrategyHardwareUsable: Boolean? = null

    /** 这一场已经弹过的换引擎提示（同一条只弹一次）。 */
    private val engineSwitchNotices = HashSet<String>()
    private var released = false
    private var loadJob: Job? = null
    /** 4xx 响应体的诊断探测只用一次，避免每次失败都多打一个请求。 */
    private var mediaRejectionProbed = false
    private var progressJob: Job? = null
    private var tickerJob: Job? = null
    private var countdownJob: Job? = null
    private var pendingNextUp: ItemDto? = null

    // ---------------------------------------------------------------- A7 / A4 / B1 / B2 / B4 / A6 / A2 状态

    /** A7：Exo→mpv 的熔断器，跨播放有效（同一 item 连败 2 次或 30 分钟内失败过就不再切）。 */
    private val circuitBreaker = EngineCircuitBreaker(clock = { SystemClock.elapsedRealtime() })

    /** A4：libass 连续失败计数（按 mediaId + 字幕标签，本进程内）。 */
    private val assFailureGuard = AssFailureGuard()

    /** A7：上次原生崩溃发生在播放中 → 本次启动默认不启用 mpv。 */
    private var mpvBlockedByCrash = false

    /** B1 / E3：应用是否在前台。切后台不迁移下一集、不自动恢复。 */
    private var foreground = true

    /** E3：进后台那一刻是否在播（回前台只恢复"用户原来在播"的这一种）。 */
    private var wasPlayingInForeground = false

    /** A6：最近一次失败的诊断快照，错误层上的「诊断」按钮读的就是它。 */
    private var lastDiagnostics: PlaybackDiagnostics? = null

    /** A2：当前条目的轨道记忆键（电影按条目、剧集按整部剧）。 */
    private var trackMemoryKey = ""

    /** 本场实际开播的片源 id（[pickMediaSource] 选出来的那一条）；换版本后轨道记忆要按它重新对齐。 */
    private var playedSourceId: String? = null

    /** A2：详情页带过来的显式选择优先级最高 —— 有它就不再套用记忆/编码优先级。 */
    private var prePlayChoiceApplied = false

    /** A2：本场是否已经套用过"记忆/编码优先级"（引擎就绪后一次）。 */
    private var trackPicksApplied = false

    /**
     * A：本场音频能力判定的结论之一 —— 片源里**一条**本机能解的音轨都没有（[AudioCapability]）。
     * 命中就由 [EngineLadder.decide] 把这一场交给 mpv 软解；默认引擎仍然是 ExoPlayer。
     */
    private var audioCapabilityUnplayable = false

    /** A：部分可解时默认音轨要挪到的那一条（null = 默认轨本来就能解，不切轨）。 */
    private var audioCapabilityShift: Int? = null

    /**
     * A：本场"能出声"要**靠 FFmpeg 扩展软解**（本机没有这族 MediaCodec 解码器，见 [FfmpegAudioExtension]）。
     * 是则 [DecodeStrategy] 的音频一栏写 FFmpeg软解，并且不再弹"音频格式设备不支持"那条提示。
     */
    private var audioCapabilityUsesFfmpeg = false

    /**
     * FFmpeg 音频扩展在本机的状态（`.so` 加载成功与否 + 版本号）。只读一次：`isAvailable()` 会触发
     * `System.loadLibrary`，不该在每次建播放器、每次判能力时各试一遍。
     */
    private val ffmpegStatus: FfmpegAudioExtension.Status by lazy { FfmpegAudioExtension.status() }

    /**
     * 本场是不是 4K/HDR（判据在 [HighLoadVideo]）。这类片源**软件视频解码必然跑不动**，所以：
     *  - mpv 的探测阶梯只走硬件档（[voProbeOrder]），已固化的软件档这次不采用；
     *  - 音轨也解不了时的取舍由 [DecodeStrategy] 决定（宁可无声的硬件视频，不要卡死的软解）。
     */
    private var highLoadVideo = false

    /** 本场的解码策略（[DecodeStrategy.decide] 一次判定的结果；日志、界面提示、诊断页共用这一份）。 */
    private var decodeStrategy: DecodeStrategy.Decision? = null

    /**
     * 本场的视频轨**只能软件解码**（[VideoDecodeSupport]：H.264 High 10 / 位深 >= 10 这类本机没有硬件
     * 解码器的片源）。判定在 [resolveDecodeStrategy] 里做一次，之后引擎选择与 mpv 参数都读它：
     *  - 引擎：[EngineLadder] 直接选 mpv（Exo 链路没有视频软解，硬解建不起来就是黑屏/极慢）；
     *  - mpv：`hwdec=no` + 跳过硬件档探测 + 软解档参数（[MpvPlayer.forceSoftwareDecode]）。
     */
    private var videoSoftwareRequired = false

    /** 本场视频轨的 profile / 位深（日志用；判定本体在 [VideoDecodeSupport]）。 */
    private var videoProfile: String? = null
    private var videoBitDepth: Int? = null

    /**
     * 运行期兜底那一支（[HardwareDecodeFallback]）：Exo 明明解不了却已经在这条路上时，切 mpv **必须**
     * 用软件解码 —— 换到 mpv 再试一次硬件只会把同样的等待再交一遍。
     */
    private var forceMpvSoftwareDecode = false

    /**
     * 本场 ExoPlayer 要不要禁用音轨：只有 [DecodeStrategy] 判成"静音"时才为 true。
     *
     * 不做成"静音偏好"：它只出现在"音轨本机解不了 + 4K/HDR + mpv 硬件档已失败"这一种片源上，
     * 目的是让 ExoPlayer 别为了解不了的音轨报 4003 再触发一次换引擎，画面（硬件视频）照常出。
     */
    private var exoAudioMuted = false

    /**
     * 本次进程里 mpv 真的报出来的版本串（`mpv-version` 的读回值），来自 [MpvPlayer] 的两条回调。
     *
     * 它只服务"硬件档不可用"那条记忆的版本戳（[MpvHardwareMemory]）：还没起过 mpv 时是 null，那一项
     * 就不参与判定，免得"这一轮还没读到版本"被当成"版本变了"把记忆每场作废一次。
     */
    private var mpvVersionSeen: String? = null

    /** 这一场是否已经为"硬件档记忆的戳不匹配"打过一行（一场一次，不按调用次数刷屏）。 */
    private var hardwareMemoryStaleLogged = false

    /** 这一场是否已经为"旧戳迁移之后结论沿用"打过一行（同上，一场一次）。 */
    private var hardwareMemoryReuseLogged = false

    /** 这一场是否已经为"mpv 支持结论的戳不匹配"打过一行（一场一次；那个判据一场会被问好几次）。 */
    private var mpvSupportStaleLogged = false

    /** 这一场是否已经为"mpv 支持结论的旧戳迁移"打过一行（同上，一场一次）。 */
    private var mpvSupportReuseLogged = false

    /**
     * B：ExoPlayer 最近一次报出来的、**被选中**的那条音轨的 sampleMimeType。
     *
     * 4003 回退的音频判定只读这一位（需求：不要用 message 字符串猜）；没有选中音轨时保持上一次的值，
     * 因为"音频不可解"往往在选中音轨之后马上就报错。
     */
    private var selectedAudioMime: String? = null

    /** B4：本场的两颗打点（本场有效，见 SkipMarkers）。 */
    private var skipMarkers = SkipMarkers()
    private var skipProgress = IntroOutroSkip.Progress()

    /** B2：长按确认键的临时倍速是否生效中。 */
    private var temporarySpeed = false

    /**
     * Episodes of the current item's series, ordered by season/episode number, loaded in the
     * background right after the stream resolves. The 上一集 / 下一集 buttons read it; an empty list
     * (movie, no seriesId, request failed) simply leaves both buttons disabled.
     */
    private var episodes: List<ItemDto> = emptyList()

    /**
     * 三态速度表（见 [LoadSpeedSampler]）：窗口、hold 与「连接中…」的计时都在这里面，所以相位推进
     * 不再依赖 ticker 的 delay，也不需要在这里维护一串并行字段。
     */
    private val loadSpeedSampler = LoadSpeedSampler()

    /** 上一条 `测速：` 日志的时刻：这个 tag 每秒最多一行（ticker 是 200/300ms 一拍）。 */
    private var loadSpeedLoggedAt = 0L

    /**
     * 所有字节源都读不到时的兜底计数器：按码率推算的平均速率（见 [BitrateProgressCounter]）。
     * 换片时 [resetLoadSpeed] 把它清零。
     */
    private val bitrateCounter = BitrateProgressCounter()

    /** 换源连续性：上一拍喂给采样器的值、偏移和来源名，见 [feedCounter]。 */
    private var counterPublished = Double.NaN
    private var counterOffset = 0.0
    private var counterSource = ""

    /**
     * Startup timing, in `elapsedRealtime` milliseconds: when the load was requested (the "click"), and
     * when the engine was handed the media (prepare / loadfile). Both feed the `起播耗时` log lines so a
     * before/after comparison can be read out of logcat instead of felt.
     */
    private var playRequestedAt = 0L
    private var prepareRequestedAt = 0L

    // ------------------------------------------------- 起播时间线 / 稳态卡顿 / 卡顿自愈（本单新增）

    /** 这一场"点击"的时刻：与 [playRequestedAt] 同步写入，但不随后者的清零而消失（时间线晚一拍才拼）。 */
    private var timelineClickAt = 0L

    /** PlaybackInfo 第一次返回的时刻；0 = 还没返回。 */
    private var playbackInfoAt = 0L

    /** 引擎被真正叫起来（prepare 提交 / loadfile 投递）的时刻；两个引擎都往这里写。 */
    private var engineStartAt = 0L

    /** 引擎报"就绪"的时刻（ExoPlayer 的 STATE_READY / libmpv 的 onMpvReady）—— 画面存在的时刻。 */
    private var engineReadyAt = 0L

    /** ExoPlayer 真的渲染出第一帧的时刻（AnalyticsListener.onRenderedFirstFrame），0 = 还没到。 */
    @Volatile
    private var exoRenderedFirstAt = 0L

    /** ExoPlayer 音频时钟开始走的时刻（onAudioPositionAdvancing）。 */
    @Volatile
    private var exoAudioFirstAt = 0L

    /** ExoPlayer 的视频解码器名（onVideoDecoderInitialized）。 */
    @Volatile
    private var exoDecoderName: String? = null

    /** ExoPlayer 的累计丢帧数 / 已处理帧数 / 音频欠载次数（AnalyticsListener，都是累计值）。 */
    @Volatile
    private var exoDroppedFrames: Int? = null

    @Volatile
    private var exoDecodedFrames: Int? = null

    @Volatile
    private var exoAudioUnderruns: Int? = null

    /** 起播时间线本场是否已经打过（一次播放一行）。 */
    private var startupTimelineLogged = false

    /** 稳态卡顿：起播（就绪）时刻与上一行的时刻；0 = 这一场还没进入稳态。 */
    private var stallStartedAt = 0L
    private var stallLoggedAt = 0L

    /** 上一次打出来的归因：只在结论变化时补一行（否则每 5 秒重复同一句）。 */
    private var lastStallVerdict: StallVerdict.Kind? = null

    /** 卡顿自愈闸门：每场一次 + 失败熔断（判定与熔断都在 [StallSelfHeal] 里）。 */
    private val stallSelfHeal = StallSelfHeal()

    // ---------------------------------------------------------------- libmpv state

    private var mpv: MpvPlayer? = null
    private var mpvSurfaceAttached = false
    private var mpvMode = false

    /** mpv → ExoPlayer 这一步，本场播放已经用掉（看门狗/绑定/VO 探测任一条给的手）。 */
    private var mpvFallbackUsed = false

    /**
     * ExoPlayer → mpv 这一步，本场播放已经用掉。两个方向各一次就是防抖环：mpv 失败过后不再回 mpv，
     * ExoPlayer 失败过后不再回 ExoPlayer，任何一条流最多两跳就停在"能放的那一个引擎"上。
     */
    private var mpvRetryFromExoUsed = false

    /**
     * ASS 目标轨**自己**的一次重试闸门，与上面两个方向闸门分开计数。
     *
     * 本场已经从 mpv 回退过一次之后（[mpvFallbackUsed]，典型是一次 Surface 晚到的瞬态失败），ASS 目标轨
     * 仍然可以再要一次 libmpv：libass 是这里唯一能还原 ASS 排版/特效的渲染器，一次瞬态失败不该把整场
     * 降级成 SsaParser 的基础样式。这一次用掉就没有第二次，再失败才算真的降级。
     */
    private var assRetryUsed = false
    private var mpvFileLoaded = false
    private var mpvEndedHandled = false
    /** END_FILE can arrive before the file-loaded property on the native callback thread. */
    private var mpvEndFileGraceJob: Job? = null
    private var mpvPendingUrl: String? = null
    private var mpvResumeSeconds = 0.0

    /**
     * 本场 mpv 起播的"代"：每次 [startMpvPlayback] 换一代。同一次起播只投递一次 loadfile 的幂等标记
     * [loadSubmittedForGeneration] 就挂在它身上——漏投会让 mpv 起来一个"文件尚未打开"的空内核，
     * 重投会把正在打开的流冲掉，两种都是 5 秒后误判"这台设备出不了画"。
     */
    private var mpvLoadGeneration = 0

    /** 已投递过 loadfile 的代；-1 = 本代还没投。见 [maybeIssueMpvLoad]。 */
    private var loadSubmittedForGeneration = -1

    /**
     * 这次 loadfile 的起始位置：time-pos 相对它前进多少秒，才是"音频确实在播"的判据
     * （见 [AudioFirstPolicy]）。
     */
    private var mpvLoadStartSeconds = 0.0

    /**
     * TextureView 侧已经合成过一帧（见 [onMpvTextureFrame]）。
     *
     * 这是与 mpv 自己那条 `vo-configured` 证据**互相独立**的第二条"画面真的在出"的证据：前者来自
     * `onSurfaceTextureUpdated`（帧已经进了窗口合成），后者来自 mpv 的属性读回。真机上两条都会打日志，
     * 但它们走的不是同一条通道 —— 只有后者能触发 `onMpvReady`，所以加载层的收敛也读这一条。
     */
    private var mpvFrameSeen = false

    /**
     * 画面成立之后**第一个**采样点的播放时钟；位置前进的证据基线（见 [LoadingConvergence]）。
     * null = 本次还没有基线（画面还没成立，或者刚换过一代）。
     */
    private var loadingConvergeBaseSeconds: Double? = null

    /**
     * 因为宽高还是 0 而**没有 attach** 的那个 Surface。
     *
     * 尺寸回调（SurfaceView 的 surfaceChanged / TextureView 的 onSurfaceTextureSizeChanged）一来就用
     * 同一个 Surface 重试绑定 —— 0 尺寸的 VO 只会出声、不会出画，所以那一次必须先放弃。
     */
    private var deferredSurface: Surface? = null
    private var deferredTexture = false

    /**
     * Internal route state: this playback was handed to libmpv because the subtitle that would be
     * shown is ASS/SSA and `prefs.assPreferMpv` is on. Nothing reads it for display - the engine swap
     * is silent by design, and the only trace of the decision is the log line.
     */
    private var assRoutedToMpv = false

    /**
     * The subtitle track the viewer actually picked, as an index into [ResolvedPlayback.subtitleStreams].
     *
     * 用 snapshot state 而不是普通字段：面板「字幕：<当前选择>」那一行读的就是它（经
     * [currentSubtitlePosition]），普通字段的写入不会让那一行重组 —— 选完回到面板还显示旧轨。
     */
    private var subtitlePick: Int? by mutableStateOf(null)

    /**
     * The audio track the viewer actually picked, as an index into [ResolvedPlayback.audioStreams].
     *
     * null = 没手动选过，这一场由 [DefaultAudioTrack] 按「优先可直通 + 编码优先级」决定；非空 = 用户的
     * 选择盖过自动判定（也写进 [TrackPick.audio]，下一场直接照记忆套用）。
     */
    private var audioPick: Int? by mutableStateOf(null)

    /**
     * An explicit "subtitles off" outranks both [subtitlePick] and Emby's default track flag.
     * snapshot state 同上：面板那一行要跟着它从"简体中文"变回"关闭字幕"。
     */
    private var subtitlesDisabled by mutableStateOf(false)

    /**
     * 两行字幕取证（路由 / 渲染器）一场只打一次。
     *
     * 它们回答的是"首播为什么是普通字幕"：路由行说明这条轨被**怎么**认出来的（证据来自 PlaybackInfo，
     * 不依赖运行时轨道），渲染器行说明 libass 那一刻在不在。两张一起看，一次就能分清是"判成文本"还是
     * "判成 ASS 但渲染器没就绪"。
     */
    private var subtitleEvidenceLogged = false

    /**
     * 字幕对齐的状态机：**期望**（[desiredSubtitle]）与**实际**（[appliedSubtitle]）由它一处裁定，
     * 什么时候投递、什么时候什么都不做、什么时候放弃都在 [SubtitleConvergence] 里（纯逻辑、可单测）。
     *
     * 它替换掉的是上一版那个 `pendingMpvSubtitle`：那个字段只能表达"还有一次待投递的选择"，既记不住
     * "引擎现在到底在哪条上"，也没有"已经放弃"这一状态 —— 投丢一次就永久没有字幕，正是"第一次开播
     * 没字幕、重播又有"的复现路径。
     */
    private val subtitleConvergence = SubtitleConvergence()

    /** Server root of the current session, needed to turn Emby's relative subtitle URLs into absolute ones. */
    private var apiBase = ""
    /** External subtitle files of the current item; handed to libmpv and to Media3 alike. */
    private var mpvSubtitles: List<MpvSubtitleFile> = emptyList()

    /** 上一次打了"字幕命中"日志的那条轨；onTracksChanged 会反复来，日志只留一次。 */
    private var loggedAssTrackKey: String? = null

    /**
     * "外挂 ASS 优先"这一条规则每个片源只执行一次：之后再改轨道选择就是用户动作（[selectSubtitle]），
     * 不能被它改回去。换片时复位。
     */
    private var externalAssPreferenceApplied = false

    /**
     * 外挂字幕 id → 去 token 的 url。只给取证日志用：media3 的 Format 没有 uri 字段，解析工厂
     * 那侧只能按 id 回查；建 SubtitleConfiguration 的那一侧才知道 url。
     */
    private val subtitleUrlById = HashMap<String, String>()

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            // ExoPlayer 的 stalled 就是 STATE_BUFFERING：拖动进度条后重新填缓冲时它会再次亮起来。
            when (playbackState) {
                Player.STATE_BUFFERING -> ui = ui.copy(buffering = true, stalled = true)
                Player.STATE_READY -> {
                    ui = ui.copy(stalled = false)
                    onReady()
                }
                Player.STATE_ENDED -> {
                    ui = ui.copy(buffering = false, stalled = false, playing = false)
                    handleEnded()
                }
                Player.STATE_IDLE -> ui = ui.copy(buffering = false, stalled = false)
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ui = ui.copy(playing = isPlaying)
            if (!isPlaying) reportPausedNow()
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlaybackError(error)
        }

        override fun onTracksChanged(tracks: Tracks) {
            onExoTracksChanged(tracks)
        }
    }

    /**
     * 起播时间线 + 稳态卡顿的 ExoPlayer 侧取证口。
     *
     * 这几个回调都在**播放线程**上（不是主线程），所以它们只写 @Volatile 字段，日志由主线程的 ticker
     * 统一打 —— 在播放线程里碰 Compose 状态是这一层最容易埋进去的崩溃。
     *
     * 数据来源是需求指定的两个回调：onDroppedVideoFrames（累计丢帧）与 onVideoFrameProcessingOffset
     * （累计已处理帧数），加上 onAudioUnderrun（音频欠载次数）。丢帧率 = 丢帧 / (丢帧 + 已处理)，
     * 与 mpv 那一侧同一个公式（见 [StallTelemetry]）。
     */
    private val exoAnalyticsListener = object : AnalyticsListener {
        override fun onAudioPositionAdvancing(
            eventTime: AnalyticsListener.EventTime,
            playoutStartSystemTimeMs: Long,
        ) {
            if (exoAudioFirstAt == 0L) exoAudioFirstAt = SystemClock.elapsedRealtime()
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            if (exoRenderedFirstAt == 0L) exoRenderedFirstAt = SystemClock.elapsedRealtime()
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            exoDecoderName = decoderName
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            exoDroppedFrames = droppedFrames
        }

        override fun onVideoFrameProcessingOffset(
            eventTime: AnalyticsListener.EventTime,
            totalProcessingOffsetUs: Long,
            frameCount: Int,
        ) {
            exoDecodedFrames = frameCount
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            exoAudioUnderruns = (exoAudioUnderruns ?: 0) + 1
        }
    }

    init {
        // libass 预热：播放页一进入（任何 prepare 之前）就把 libass 的 so 与字体缓存那一趟丢到后台线程。
        // 冷启动那一趟是首播丢样式的真因（见 [AssSubtitlePipeline.prewarm]），预热之后探测只剩快路径。
        AssSubtitlePipeline.prewarm()
        // 崩溃守卫必须先读一次盘：它要判断"上次原生崩溃时 mpv 是不是正在播"。
        prefs = prefsStore.prefs.value
        mpvBlockedByCrash = detectNativeCrashWhilePlaying()
        startTicker()
        startLoad(initialItemId, initialResumeTicks)
    }

    /**
     * A7 崩溃守卫的 Android 侧：读最近一次进程退出原因，判定交给 [MpvCrashGuard]。
     *
     * `getHistoricalProcessExitReasons` 只在 API 30+ 存在；更低版本直接返回 false（没有证据就不禁用引擎，
     * 不能因为读不到就把 libass 关掉）。判定命中时立刻把标记清回 false，避免下一次真正的崩溃被这条旧标记误导。
     */
    private fun detectNativeCrashWhilePlaying(): Boolean {
        val wasPlaying = prefs.mpvPlayingMark
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (wasPlaying) markMpvPlaying(false)
            return false
        }
        val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val last = runCatching {
            manager.getHistoricalProcessExitReasons(appContext.packageName, 0, 3)
        }.getOrNull()?.firstOrNull()
        val reason = last?.reason
        val blocked = MpvCrashGuard.shouldDisableMpv(reason, wasPlaying)
        if (blocked) {
            WbLog.warn(TAG, MpvCrashGuard.disableLogLine(reason))
        } else if (wasPlaying) {
            WbLog.warn(TAG, "上次退出原因=" + MpvCrashGuard.reasonName(reason) + "（当时 libmpv 在播）：不是原生崩溃，本轮不启用崩溃守卫")
        }
        if (wasPlaying) markMpvPlaying(false)
        return blocked
    }

    /** A7：把"mpv 正在播"这件事记进偏好，好让下一次启动的崩溃守卫有据可依。 */
    private fun markMpvPlaying(value: Boolean) {
        if (prefs.mpvPlayingMark == value) return
        prefs = prefs.copy(mpvPlayingMark = value)
        scope.launch { runCatching { prefsStore.update { it.copy(mpvPlayingMark = value) } } }
    }

    // ---------------------------------------------------------------- loading

    /**
     * 串行化入口：同一时刻只允许一次装载。
     *
     * 旧实现把 `loadJob?.cancel()` 打在一个永远为 null 的 Job 上（[loadJob] 从没被赋值），
     * 于是两次 load() 可以并行跑完，各自 POST 一次 PlaybackInfo 拿到两个不同的 PlaySessionId；
     * 后完成的那次会覆盖 [playbackInfo] / [resolved]，变成「流地址来自 A、上报会话来自 B」。
     * 现在取消发生在这里：新装载先杀掉旧装载，旧的 CancellationException 由 load() 原样抛出。
     */
    private fun startLoad(id: String, seekTicks: Long, reason: SessionSwitchReason = SessionSwitchReason.EPISODE) {
        loadJob?.cancel()
        // 切场收尾必须在**新一场开始之前**、在主线程上同步完成：一旦 load() 跑起来，
        // itemId/resolved 就被新一场覆盖，旧的 PlaySessionId 再也发不出 Stop（那就是服务器上的僵尸会话）。
        closePreviousSession(reason)
        loadJob = scope.launch { load(id, seekTicks) }
    }

    private suspend fun load(id: String, seekTicks: Long) {
        playRequestedAt = SystemClock.elapsedRealtime()
        timelineClickAt = playRequestedAt
        PlayerTrace.begin("load() 入口")
        countdownJob?.cancel()
        pendingNextUp = null
        resetLoadSpeed()
        resetStartupForensics()
        mediaRejectionProbed = false
        resetLoadingConvergence()
        // 每一次 loading=true 都必须有收敛路径，这一处的三条是：
        //  1. [onReady] / [onMpvReady] —— 首帧/就绪事件；
        //  2. [convergeLoadingLayer] —— ticker 里的幂等收敛（画面成立 + 位置前进 + 非暂停）；
        //  3. 各失败路径 —— 收加载层并显示 error。
        logLoadingShown(LoadingLayerTrace.WHY_START)
        ui = ui.copy(
            loading = true,
            audioOnly = false,
            buffering = false,
            stalled = false,
            error = null,
            ended = false,
            nextUpTitle = null,
            countdown = 0,
            notice = null,
            skipHint = null,
            // 速率的清空与复位只发生在上一行 resetLoadSpeed()（唯一调用点），这里不写第二遍。
            hasPrevious = false,
            hasNext = false,
            // 门槛按新一场的码率重算（见下面 playbackInfo 赋值处）；旧片源的门槛不许留到这一场。
            startupBufferTargetSeconds = 0,
            bufferAheadSeconds = null,
        )
        try {
            val session = sessionStore.session.value
                ?: throw EmbyException("登录信息已失效，请重新登录")
            requestToken = session.token
            apiBase = session.apiBase
            prefs = prefsStore.prefs.value
            if (id.isBlank()) {
                WbLog.warn(TAG, "播放前置校验失败：itemId 为空，已取消本次播放")
                throw EmbyException("缺少条目 ID，无法播放")
            }
            // item 与 PlaybackInfo 互不依赖（后者只要 itemId），所以一起发出：起播链路上少一个往返。
            // 仓库层自己就是异步的（EmbyTransport.execute 用 OkHttp 的 enqueue，没有 runBlocking），
            // 但网络返回之后回到调用方线程的那一段（JSON 解析、响应缓存读写）仍然会让主线程等，所以
            // 两段各自 withContext(IO)：主线程只接收解析好的对象。
            // 校验顺序没有放松：item 先回来就先判正片 —— 容器条目的 PlaybackInfo 是 4xx，先 await 它
            // 会把「不是可播放条目」换成「服务器返回错误（HTTP 400）」。
            val (item, firstInfo) = coroutineScope {
                val itemRequest = async(Dispatchers.IO) { repository.item(id) }
                val infoRequest = async(Dispatchers.IO) { awaitPlaybackInfo(id, seekTicks) }
                val fetchedItem = itemRequest.await()
                PlayerTrace.mark("item 返回")
                // 容器条目（Series / Season / BoxSet…）自己没有媒体源：真实 4.8 的 PlaybackInfo 直接 4xx，
                // 与其让用户看到「服务器返回错误（HTTP 400）」，不如在这里拦下来并说清楚。
                if (!fetchedItem.isPlayable()) {
                    WbLog.warn(
                        TAG,
                        "拒绝播放非正片条目：itemId=" + id + " type=" + fetchedItem.type + " name=" + fetchedItem.name,
                    )
                    throw EmbyException("「" + fetchedItem.name + "」不是可播放条目，请选择具体一集播放")
                }
                fetchedItem to infoRequest.await()
            }
            // 时间线的第二段基线：PlaybackInfo 真正回来的那一刻（第二次请求的耗时另算在
            // "PlaybackInfo到引擎start"里，那一段本来就是"选源 + 拼地址 + 建引擎"）。
            playbackInfoAt = SystemClock.elapsedRealtime()
            // resumeTicks 来自详情页按钮 / 续播行，历史脏数据可能是负数或超过片长；
            // 两种都不会让服务器更聪明，只会让起播位置变成垃圾值，所以先归一化再往下走。
            // 归一化要 item 的片长，因此它落在 PlaybackInfo 之后：上面那行播放信息日志里的
            // resumeTicks= 是**请求值**，被修正时下面这行会单独点名。
            val resumeTicks = saneResumeTicks(seekTicks, item.runTimeTicks)
            if (resumeTicks != seekTicks) {
                WbLog.warn(TAG, "resumeTicks 越界已修正：请求=" + seekTicks + " 采用=" + resumeTicks + " 片长=" + item.runTimeTicks)
            }
            // 版本（片源）选择：详情页这一次的选择 > 记忆（剧集 = **同一季**，电影 = 条目）里的
            // id → 画质+分辨率 → 分辨率 → 画质 → 标签 > 第一项。读在拼地址之前 —— PlaybackResolver 只认
            // mediaSources 的第一项，选中的那条必须先进第一位，否则地址、音频字幕列表、码率与 4K 判据
            // 全都还是服务器排第一的那一版（这就是原来"选了 4K 还是播 1080p"的成因）。
            //
            // **跨集**靠的是后四位：每一集是独立的 media source、id 全不一样，只按 id 找的话第二集必然
            // "记忆里的 id 不在本次 sources 里" → 回落到第一项（用户实测的"第一集选 B、第二集自动切回 A"）。
            // 这条路径与详情页共用同一个纯函数 [pickMediaSource]，自动连播
            // （handleEnded → startCountdown → playNextNow → startEpisode → startLoad → load）走的就是
            // 这里，不存在"只在详情页生效"的第二套规则。
            val prePlayChoice = runCatching { com.whitebear.emby.ui.screens.detail.PlaybackChoice.consume() }
                .getOrNull()
                ?.takeIf { it.itemId == id }
            val memoryKeys = TrackMemoryKey.keysOf(
                itemId = id,
                seriesId = item.seriesId,
                seasonId = item.seasonId,
                parentId = item.parentId,
                parentIndexNumber = item.parentIndexNumber,
                type = item.type,
            )
            val memoryKey = memoryKeys.current
            // 新键（seriesId|seasonId）优先，读不到回落旧键（series:<seriesId> / item:<itemId>）并迁移一次。
            val memoryLookup = TrackMemoryLookup.read(prefs.trackMemory, memoryKeys)
            if (memoryLookup.needsMigration) {
                val migrated = memoryLookup.migrated.orEmpty()
                WbLog.warn(TAG, trackMemoryMigratedLog(memoryLookup.migratedFrom.orEmpty(), memoryKey))
                // 先更新本次快照（本次会话后续几处 TrackMemoryCodec.get 读的是它），再落盘。
                prefs = prefs.copy(trackMemory = migrated)
                scope.launch { runCatching { prefsStore.update { it.copy(trackMemory = migrated) } } }
            }
            val rememberedSource = sourcePreferenceOf(
                explicitId = prePlayChoice?.sourceId,
                memory = memoryLookup.pick?.sourceMemory,
            )
            // 上一步只知道"服务器返回了哪些版本"，选哪一版要等记忆/详情页选择到齐，所以先粗算一次，
            // 只为回答"选中的是不是列表第一项"——不是的话服务器很可能还按默认版本生成了地址
            // （转码 / 直连重封装把版本号编进了地址），于是带上 MediaSourceId 再问一次。
            val firstPick = pickMediaSource(rememberedSource, firstInfo.mediaSources)
            val info = secondPlaybackInfoIfNeeded(id, firstInfo, firstPick, !rememberedSource.isEmpty)
            // 第二次响应可能把选中的那版排到了第一位（也可能整体不同），选择要按**最终**这份重算。
            val sourcePick = pickMediaSource(rememberedSource, info.mediaSources)
            playedSourceId = sourcePick.source?.id?.takeIf { it.isNotBlank() }
            WbLog.warn(TAG, sourcePickLog(id, sourcePick))
            WbLog.warn(TAG, sourceReadyLog(id, sourcePick, info.mediaSources))
            // C2：某一季**第一次播放**时，把这一场实际用的那一版写成本季记忆（之后不再自动覆盖）。
            // 「同集临时改」带过来的版本不算：用户当时的意图是"只看这一次"（判定在 [SeasonSourceMemory]）。
            rememberFirstPlaybackSource(
                key = memoryKey,
                sources = info.mediaSources,
                pick = sourcePick,
                existing = memoryLookup.pick,
                sessionPick = prePlayChoice?.sourceId?.isNotBlank() == true,
            )
            val pickedInfo = info.withPickedSourceFirst(sourcePick)
            // A1：码率三档 / 转码质量档折算成解析器认识的 kbps 上限与"要不要转码"，其余偏好原样带过去。
            val resolvePrefs = BitrateTier.resolvePrefs(prefs)
            val resolvedPlayback =
                PlaybackResolver.resolve(session.apiBase, session.token, id, pickedInfo, resolvePrefs)
            // A1：直连地址的 baseUrl 前缀重写 —— 服务器带子路径时不要把缺前缀的绝对地址直接交给播放器。
            val playback = if (resolvedPlayback.playMethod == PlaybackResolver.METHOD_DIRECT) {
                val rewritten = PlaybackUrlRewrite.rewrite(resolvedPlayback.url, session.apiBase)
                if (rewritten != resolvedPlayback.url) {
                    WbLog.warn(
                        TAG,
                        "直连地址缺 baseUrl 前缀，已补回：" + redactedUrl(rewritten) +
                            "（apiBase=" + session.apiBase + "）",
                    )
                    resolvedPlayback.copy(url = rewritten)
                } else {
                    resolvedPlayback
                }
            } else {
                resolvedPlayback
            }
            PlayerTrace.mark("resolve 完成")
            // 这一场是新的：403 自愈与断流重连的机会都复位，装载取证清空，引擎切换的原因/提示也归零，
            // 取证行的两个坐标登记给 HTTP 栈。
            recovery403.reset()
            recoveryIo.reset()
            loadErrorPolicy.reset()
            engineSwitchReason = null
            engineSwitchNotices.clear()
            PlaybackHttp.beginPlayback(
                playSessionId = resolvedPlayback.playSessionId,
                mediaSourceId = resolvedPlayback.mediaSourceId,
                apiBase = session.apiBase,
            )
            // 拼流地址之后、交给引擎之前：mediaSourceId / playSessionId 任一为空就绝不 prepare()，
            // 否则引擎会拿一个服务器必然拒绝的地址去请求（这正是 400 的常见来源）。
            requireCompletePlayback(id, playback, info)

            itemId = id
            currentItem = item
            // 字幕候选的**单一来源**（[subtitleCandidateSetOf]）：播放器侧解析出来的那份在前，
            // 选中片源自带的接在后面（按 Emby Index 去重），两侧都为空时才用 item 侧兜底一次。
            // 详情页抽屉调的是同一个函数、只是 playbackStreams 传空 —— 同一影片同一片源必得同一份列表。
            val candidateSet = subtitleCandidateSetOf(
                sources = pickedInfo.mediaSources,
                selectedSourceId = playedSourceId,
                playbackStreams = playback.subtitleStreams,
                itemStreams = item.mediaSources.flatMap { source -> source.mediaStreams },
            )
            WbLog.warn(TAG, subtitleCandidatesLog(SUBTITLE_SOURCE_PLAYBACK, candidateSet))
            subtitleItemFallbackLog(candidateSet)?.let { line -> WbLog.warn(TAG, line) }
            if (candidateSet.streams.isEmpty()) WbLog.warn(TAG, subtitleNoCandidatesLog(SUBTITLE_SOURCE_PLAYBACK))
            val playbackWithCandidates = playback.copy(subtitleStreams = candidateSet.streams)
            // 存**换序之后**的那一份：流地址、码率、4K 判据读的都是第一项，必须与实际开播的一致。
            playbackInfo = pickedInfo
            // 起播缓冲门槛按**这一场**的码率算（>=20Mbps -> 3s，>=40Mbps -> 5s，>=80Mbps -> 8s）：
            // 加载层在缓冲不足时才会多写一句"缓冲 x.x s / N s"。
            ui = ui.copy(
                startupBufferTargetSeconds = StartupBufferTarget.minSeconds(mediaBitrate().takeIf { it > 0L }),
            )
            resolved = playbackWithCandidates
            mpvSubtitles = mpvSubtitleFiles(playbackWithCandidates)
            refreshEpisodeNeighbours(item, id)
            // 详情页那份一次性选择已经在选版本时消费过了（[prePlayChoice]，见上面"版本选择"）。
            // 它的轨道那半仍然要在这里拆开用：详情页选中的 ASS 轨正是这一场必须走 libmpv 的理由，
            // 而那个判定不能等 ExoPlayer 已经把流拿走之后再下。真正切轨仍等引擎就绪（要活的播放器）。
            // 详情页带来的字幕期望：只有详情页**真的定了字幕**（[PlaybackChoice.Choice.subtitleKnown]）
            // 时才作数。旧实现只看"两个下标都是 null"就当成"用户要关闭字幕"，而"详情页没有这条记忆"
            // 同样产出两个 null —— 于是没选过字幕的影片一进来就被 disableSubtitles()（用户反馈 ①②）。
            val detailChoice = prePlayChoice
            val choiceSubtitleKnown = detailChoice != null && detailChoice.subtitleKnown
            // 轨道记忆读一次，字幕与音轨两半都从这一份取（避免两处各自读一遍又各判一套）。
            val rememberedTracks = TrackMemoryCodec.get(prefs.trackMemory, memoryKey)
            // 字幕初始期望的**唯一入口**：详情页显示的选择 > 轨道记忆 > 自动判定（[DefaultSubtitle]）。
            val subtitleExpectation = initialSubtitleExpectationOf(
                detailChoiceKnown = choiceSubtitleKnown,
                detailChoiceOff = detailChoice != null && detailChoice.subtitlesOff,
                detailChoicePosition = detailChoice?.subtitlePosition,
                memory = rememberedTracks,
            )
            subtitlesDisabled = subtitleExpectation.off
            subtitlePick = subtitleExpectation.pick
            WbLog.warn(
                TAG,
                subtitleInitialExpectationLog(
                    detailKnown = choiceSubtitleKnown,
                    detailPosition = detailChoice?.subtitlePosition,
                    detailStreamIndex = detailChoice?.subtitleStreamIndex,
                    expectation = subtitleExpectation,
                ),
            )
            // 音轨记忆只在这条分支下面读；详情页带来了显式选择时它由那条路（selectAudio）写进来。
            audioPick = null
            // 一条规则一场一次：上一场的外挂优先不带到这一场（新片源的轨道组完全不同）。
            externalAssPreferenceApplied = false
            // A2：没有详情页带来的显式选择时，用这条条目（剧集 = 整部剧）上一次的选择。
            trackMemoryKey = memoryKey
            // 版本记忆**不在这一步写**：它只在"这一季第一次播放"写一次（[rememberFirstPlaybackSource]，
            // 在选源那一刻就已经判定完了）。自动选源本身不写 —— 否则"第 2 集按标签命中第 2 项"会把记忆里的
            // id 改成第 2 集的 id，下一次换集就得靠 ordinal 猜。
            if (rememberedTracks != null) {
                // 音轨那一位只在详情页没给音轨期望时由记忆决定（字幕已在上面由唯一入口算完）。
                if (detailChoice?.audioPosition == null && detailChoice?.audioStreamIndex == null) {
                    audioPick = rememberedTracks.audio.takeIf { it >= 0 }
                }
                WbLog.warn(
                    TAG,
                    "轨道记忆命中：" + memoryKey + " subtitle=" + rememberedTracks.subtitle +
                        " 关字幕=" + rememberedTracks.subtitlesOff + " audio=" + rememberedTracks.audio,
                )
            }
            // 这一份详情页选择对"轨道"有没有话说：没有任何一位时仍要走轨道记忆/默认判定
            // （[applyTrackPreferencesOnce] 据此决定要不要跳过）。
            prePlayChoiceApplied = prePlayChoice?.hasTrackChoice == true
            prePlayChoice
                ?.let { choice ->
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        runCatching {
                            choice.audioPosition?.let { selectAudio(it) }
                            if (choice.subtitlesOff) {
                                disableSubtitles()
                            } else if (choice.subtitleKnown) {
                                choice.subtitlePosition?.let { selectSubtitle(it) }
                            }
                            WbLog.warn(
                                TAG,
                                "应用详情页播放选择：audio=" + choice.audioPosition +
                                    " subtitle=" + choice.subtitlePosition +
                                    " 详情页已定=" + (if (choice.subtitleKnown) 1 else 0) +
                                    (if (choice.subtitlesOff) "（关闭字幕）" else ""),
                            )
                        }
                    }, 1_500L)
                }
            pendingResumeTicks = resumeTicks
            resumeApplied = resumeTicks <= 0L
            directFallbackUsed = false
            transcodeFallbackUsed = false
            // The "libmpv already gave up" pin belongs to one playback, not to this screen session:
            // carried across loads it would silence the ASS route for every later item as well.
            // Same for the opposite direction: each load gets one mpv retry of its own.
            mpvFallbackUsed = false
            mpvRetryFromExoUsed = false
            // ASS 专用重试也是"一场一次"：上一场用掉的机会不带到这一场。
            assRetryUsed = false
            assRoutedToMpv = false
            // 新一场 = 新的"实际"，预算与放弃标记归位（下一拍一定留下一行收敛日志）。
            // ASS 待重应用也一起归位：上一场补投过的那一次不带进这一场。
            subtitleConvergence.reset()
            // 取证两行也是"一场一次"：换场之后重新打，才能对比首播与后续。
            subtitleEvidenceLogged = false
            // 上报状态**不**在这里复位：上一场的收尾发生在 [startLoad] 入口（进新一场之前那一拍），
            // 这里再写一遍"未开始/未报告"只会把"上一场其实没关"这个事实掩盖掉。
            // B2/A2/B4：一场一次的状态在这里归位（上一场的倍速临时态、轨道套用、打点都不带过来）。
            temporarySpeed = false
            trackPicksApplied = false
            // A/B：音频能力判定的两个结论与"ExoPlayer 当前选中的音轨 MIME"都是本场的，不带去下一场。
            audioCapabilityUnplayable = false
            audioCapabilityShift = null
            audioCapabilityUsesFfmpeg = false
            selectedAudioMime = null
            // 解码策略（4K/HDR + 音频能力）同样是"一场一次"，上一场的结论不带过来。
            highLoadVideo = false
            decodeStrategy = null
            exoAudioMuted = false
            // 硬件档记忆的"旧结论作废"/"结论沿用"两行同样是一场一次。
            hardwareMemoryStaleLogged = false
            hardwareMemoryReuseLogged = false
            // mpv 支持结论（mpvVideoSupported / 固化的 VO 方案）的同两行，同样一场一次。
            mpvSupportStaleLogged = false
            mpvSupportReuseLogged = false
            skipMarkers = SkipMarkers()
            skipProgress = IntroOutroSkip.Progress()
            val metaDuration = item.runTimeTicks?.let { if (it > 0L) it.ticksToMillis() else 0L } ?: 0L
            ui = ui.copy(
                title = titleOf(item),
                positionMs = resumeTicks.ticksToMillis().coerceAtLeast(0L),
                bufferedMs = 0L,
                durationMs = metaDuration,
                loading = true,
                audioOnly = false,
                // 上一场可能留下的"软件解码中…"不能带进这一场（判定在 resolveDecodeStrategy 里重算）。
                loadingHint = null,
            )
            // loading=true 的收敛路径与上面 [load] 入口那一处同一套（首帧 / ticker 收敛 / 失败）。
            WbLog.warn(
                TAG,
                "开始播放：playMethod=" + playback.playMethod + " isHls=" + playback.isHls +
                    " itemId=" + id + " mediaSourceId=" + playback.mediaSourceId +
                    " playSessionId=" + playback.playSessionId +
                    " resumeTicks=" + resumeTicks + " url=" + redactedUrl(playback.url),
            )
            // A：开播前的音频能力判定（[AudioCapability] 纯函数 + [DeviceAudioDecoders] 本机解码器清单）。
            // 它只决定两件事：一条音轨都解不了 → 本片交给 mpv 软解（默认引擎仍然是 ExoPlayer）；
            // 部分可解 → 默认音轨避开解不了的编码。清单读不到时这一轮不判，维持默认而不是误切。
            resolveAudioCapability(playback)
            // A：解码策略（纯函数 [DecodeStrategy]）—— 把"4K/HDR + 音轨解不了 + mpv 硬件档"三件事合成
            // 一个结论：引擎、要不要静音、界面说什么。默认引擎仍然是 ExoPlayer（音轨可解时结论就是 EXO）。
            resolveDecodeStrategy()
            // 这条提示在"已经交给 mpv、这次能出声"的那一场是噪音：只有"静音播下去"才需要解释。
            // 判据（三条抑制：已开强制转码 / 已开强制 FFmpeg 解码 / 扩展可用，以及"开了软解却没用上"
            // 该换成哪句话）全在纯函数 [AudioUnsupportedHint] 里，这里只执行它的结论并把理由打进 logcat。
            // ExoPlayer 与 libmpv 两条路径共用这一段（它在 [decideEngine] 之前），所以同一个片源不会
            // 因为引擎不同而得到两套说法。
            val audioHint = AudioUnsupportedHint.evaluate(
                forceTranscode = prefs.forceTranscode,
                forceFfmpegAudio = prefs.forceFfmpegAudio,
                ffmpegAvailable = ffmpegStatus.available,
                audioUnsupported = hasUnsupportedAudio(playback.audioStreams),
                audioPlayable = !audioCapabilityUnplayable,
            )
            audioHint.suppressionLog?.let { line -> WbLog.warn(TAG, line) }
            audioHint.missingLog?.let { line -> WbLog.warn(TAG, line) }
            when {
                // 开了强制 FFmpeg 解码但扩展没加载、这一场又确实静音：说清"为什么软解没帮上忙"。
                audioHint.showMissingFfmpeg -> showAudioHint(AudioUnsupportedHint.AUDIO_FFMPEG_MISSING_HINT)
                audioHint.show -> showAudioHint(AUDIO_UNSUPPORTED_HINT)
            }
            // 静音那一场：一句话说清"没声音"不是坏掉了（需求：必须让用户从界面知道原因）。
            decodeStrategy?.hint?.let { hint -> showNotice(hint, AUDIO_HINT_MS) }
            // MPV engine: hand the stream to the bundled libmpv. Its surface arrives from the screen
            // a moment later; until then the loadfile is parked in [mpvPendingUrl].
            // 判定一次、记一行，两条分支都只是执行这个决定。
            val decision = decideEngine(playback)
            logEngineDecision(decision.first, decision.second, playback)
            val mpvWanted = decision.first == ENGINE_MPV
            if (mpvWanted && playback.url.isNotBlank() && startMpvPlayback(playback, resumeTicks)) {
                logSubtitleRoute("mpv", playback, decision.second)
                return
            }
            if (mpvWanted) {
                WbLog.warn(TAG, "libmpv 起播没有开始（url 为空或起播调用失败），本次改用 ExoPlayer")
                // 只能软解的片源 + mpv 起不来 = 没有任何一条能出画面的路：明确报错，绝不静默黑屏。
                notifyMpvUnavailableForSoftwareVideo()
            }
            logSubtitleRoute(
                "exoplayer",
                playback,
                if (mpvWanted) "mpv起播未开始" else decision.second,
            )
            // 起播位置作为**初始位置**交给 Media3，与回退路径（fallbackToExoPlayer 的
            // `setMediaItem(item, resumeMs)`）用同一套：MediaItem + startPositionMs 让播放器直接在断点上
            // prepare。旧写法先从头解到首帧、再由 onReady 补一次 seek，等于把整条预读流水线走两遍。
            val resumeMs = resumeTicks.ticksToMillis().coerceAtLeast(0L)
            resumeApplied = true
            // 首次访问 player 才 new ExoPlayer：这段构建时间会落在"点击→prepare"里，必须单独可见。
            val engineBuildAt = SystemClock.elapsedRealtime()
            player.setMediaItem(mediaItemFor(playback), resumeMs)
            applySubtitlePreference()
            // 解码策略判成"静音"时在 prepare 之前就关掉音轨：等到 4003 再关，那一次回退已经把整场
            // 送回 mpv 了（而这一场选 ExoPlayer 的唯一理由就是硬件视频）。
            applyExoAudioMute()
            prepareRequestedAt = SystemClock.elapsedRealtime()
            engineStartAt = prepareRequestedAt
            exoStartPositionMs = resumeMs
            PlayerTrace.mark(
                "prepare 提交 引擎构建=" + (prepareRequestedAt - engineBuildAt) +
                    "ms 起播位置=" + resumeMs + "ms",
            )
            player.prepare()
            player.playWhenReady = true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(loading = false, error = describeLoadFailure(t))
        }
    }

    // ---------------------------------------------------------------- 播放就绪门

    /**
     * 等播放信息，最多 [PLAYBACK_INFO_TIMEOUT_MS]。
     *
     * 这是「就绪后才拼地址」的那道门：拿不到 PlaybackInfo 就抛一句可读错误，
     * 调用方不会再往下拼流地址 —— 半成品请求（空 MediaSourceId / 空 PlaySessionId）比超时更糟，
     * 因为服务器只会回 400 而用户看不到理由。
     *
     * 请求本身由仓库打日志（同样 tag=Player，含 userId / serverId / 完整 URL 去 token），
     * 这里补上「这次播放要什么、拿到了什么」。
     */
    private suspend fun awaitPlaybackInfo(id: String, resumeTicks: Long): PlaybackInfoResponse {
        val session = sessionStore.session.value
        WbLog.warn(
            TAG,
            "播放信息请求：itemId=" + id + " userId=" + session?.userId.orEmpty() +
                " resumeTicks=" + resumeTicks +
                " playSessionId=(等待服务器分配)" +
                " url=" + session?.apiBase.orEmpty() + "/Items/" + id + "/PlaybackInfo?UserId=" + session?.userId.orEmpty(),
        )
        val started = SystemClock.elapsedRealtime()
        val info = try {
            withTimeout(PLAYBACK_INFO_TIMEOUT_MS) { repository.playbackInfo(id) }
        } catch (timeout: TimeoutCancellationException) {
            WbLog.warn(TAG, "播放信息获取超时：itemId=" + id + " 超过 " + PLAYBACK_INFO_TIMEOUT_MS + "ms")
            throw EmbyException("播放信息获取超时，请稍后重试")
        }
        PlayerTrace.mark("playbackInfo 返回")
        // 这里只报"服务器返回了什么"：用哪一条版本要等记忆/详情页选择到齐（[pickMediaSource]），
        // 所以 mediaSourceId 与「第 k 个」留给选完之后的 [sourceReadyLog] 那一行，避免出现
        // "就绪=第一条、实际播第三条"这种自相矛盾的日志。
        WbLog.warn(
            TAG,
            "播放信息返回：itemId=" + id +
                " playSessionId=" + info.playSessionId.orEmpty() +
                " sources=" + info.mediaSources.size +
                " 耗时=" + (SystemClock.elapsedRealtime() - started) + "ms",
        )
        return info
    }

    /**
     * PlaybackInfo 的二次请求：带上选中的 MediaSourceId 再问一次，用这次的响应开播。
     *
     * 为什么需要：第一次请求没带版本，服务器按**默认版本**生成流地址（转码 / 直连重封装尤其明显）。
     * 选中版本不是列表第一项时（或记忆里明确选过某一版），问第二遍才拿得到那一版的地址与参数。
     *
     * 三条边界，都是"不打乱现有流程"：
     *  1. 不必问（选中的就是第一项且没有记忆）→ 照旧用第一次的响应，日志 原因=无需；
     *  2. 问失败 / 超时 [SECOND_PLAYBACK_INFO_TIMEOUT_MS] → 回落第一次的响应，日志 原因=失败回落；
     *  3. 问到了 → 用第二次的响应，日志 原因=版本非默认（命中= 表示服务器真的按那一版回答了）。
     */
    private suspend fun secondPlaybackInfoIfNeeded(
        id: String,
        first: PlaybackInfoResponse,
        firstPick: SourcePick,
        hasMemory: Boolean,
    ): PlaybackInfoResponse {
        val mediaSourceId = firstPick.source?.id?.takeIf { it.isNotBlank() }
        val plan = decideSecondPlaybackInfo(firstPick.index, hasMemory, secondSucceeded = false)
        if (!plan.wanted) {
            WbLog.warn(TAG, secondInfoLog(mediaSourceId, hit = false, elapsedMs = 0L, reason = plan.reason))
            return first
        }
        if (mediaSourceId == null) {
            // 服务器没给这一版的 id：无从指定，按"无需"记一行，流程与改前一致。
            WbLog.warn(
                TAG,
                secondInfoLog(null, hit = false, elapsedMs = 0L, reason = SECOND_INFO_REASON_NO_NEED),
            )
            return first
        }
        val started = SystemClock.elapsedRealtime()
        val second = try {
            // 与第一次同样的迁就：网络本身是异步的，但回到调用方的那一段（JSON 解析、响应缓存）仍会让
            // 主线程等，所以解析同样放在 IO 上。
            withTimeoutOrNull(SECOND_PLAYBACK_INFO_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { repository.playbackInfo(id, mediaSourceId) }
            }
        } catch (cancel: CancellationException) {
            // 这次装载被新的一次杀掉（换片/返回）：照旧向上抛，不能当成"二次失败"吞掉。
            throw cancel
        } catch (t: Throwable) {
            WbLog.warn(TAG, "PlaybackInfo 二次请求失败：mediaSourceId=" + mediaSourceId + " msg=" + t.message)
            null
        }
        val elapsedMs = SystemClock.elapsedRealtime() - started
        val decision = decideSecondPlaybackInfo(firstPick.index, hasMemory, secondSucceeded = second != null)
        WbLog.warn(
            TAG,
            secondInfoLog(
                mediaSourceId = mediaSourceId,
                hit = second != null && secondInfoHit(mediaSourceId, second.mediaSources),
                elapsedMs = elapsedMs,
                reason = decision.reason,
            ),
        )
        return if (decision.attempt == PlaybackInfoAttempt.SECOND && second != null) second else first
    }

    /**
     * 拼地址后的断言：itemId / mediaSourceId / playSessionId 任一为空就不发起播放。
     *
     * 空字段在服务器那一侧只有一个结局 —— 400 —— 而且不会说明是哪个参数坏的。
     * 所以这里先自己拒绝，日志里点名缺的是哪一项，UI 上给一句能读的话。
     */
    private fun requireCompletePlayback(
        id: String,
        playback: ResolvedPlayback,
        info: PlaybackInfoResponse,
    ) {
        val missing = ArrayList<String>(3)
        if (id.isBlank()) missing += "itemId"
        if (playback.mediaSourceId.isNullOrBlank()) missing += "mediaSourceId"
        if (playback.playSessionId.isBlank()) missing += "playSessionId"
        if (playback.url.isBlank()) missing += "url"
        if (missing.isEmpty()) return
        WbLog.warn(
            TAG,
            "播放前置校验失败，已取消本次播放：缺少=" + missing.joinToString(",") +
                " itemId=" + id + " mediaSourceId=" + playback.mediaSourceId +
                " playSessionId=" + playback.playSessionId +
                " sources=" + info.mediaSources.size,
        )
        throw EmbyException("播放信息不完整（缺 " + missing.joinToString(" / ") + "），已取消本次播放")
    }

    /** 起播位置归一化：负数当 0，超过片长当 0（从头播，而不是让服务器/引擎算一个不存在的 tick）。 */
    private fun saneResumeTicks(seekTicks: Long, runTimeTicks: Long?): Long {
        if (seekTicks <= 0L) return 0L
        val duration = runTimeTicks ?: 0L
        if (duration > 0L && seekTicks >= duration) return 0L
        return seekTicks
    }
    private fun onReady() {
        if (released) return
        // 起播时间线/稳态卡顿的两条基线：画面存在的时刻 = 本次就绪；稳态统计从这一刻开始计时。
        if (engineReadyAt == 0L) {
            engineReadyAt = SystemClock.elapsedRealtime()
            startStallClock()
        }
        PlayerTrace.firstFrame()
        if (!resumeApplied) {
            resumeApplied = true
            val seekMs = pendingResumeTicks.ticksToMillis()
            if (seekMs > 0L) player.seekTo(seekMs)
        }
        logLoadingCleared(LoadingLayerTrace.WHY_FIRST_FRAME)
        ui = ui.copy(
            buffering = false,
            loading = false,
            loadingHint = null,
            durationMs = effectiveDurationMs(),
            bufferedMs = player.bufferedPosition.coerceAtLeast(0L),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            error = null,
            // The unsupported-audio hint does not survive the first frame: by then the viewer has already
            // heard the silence (or not), and the setting it points at stays in the drawer.
            notice = null,
        )
        logExoStartupLatency()
        // B2 / A2：引擎就绪才谈得上"应用倍速"和"套用记忆的轨道"。
        applyPlaybackSpeed()
        applyTrackPreferencesOnce()
        // 首帧渲染后一次对齐：上面那两个"一场一次"的动作可能刚把轨道改过一遍，也可能什么都没改 ——
        // 两种情况下都读一次实际值，让收敛日志把这一场到底有没有字幕说清楚。
        alignSubtitle(SUB_REASON_FIRST_FRAME)
        startReportingIfNeeded()
    }

    /**
     * `起播耗时` for the Media3 path, in the same shape as MpvPlayer's line so one grep compares both
     * engines: the engine-local number (`prepare` -> first frame) and the wall clock from the request.
     * Only the first STATE_READY of a load logs; the timestamps are cleared so a later rebuffer-ready
     * cycle does not print a second, meaningless number.
     */
    private fun logExoStartupLatency() {
        val now = SystemClock.elapsedRealtime()
        if (prepareRequestedAt > 0L) {
            // 两段分开读：点击→prepare 是"接口 / 解析 / 引擎构建"，prepare→首帧 是引擎自己的开工时间。
            // 下次真机对比时看这两段各自变了多少，就知道优化落在线路的哪一半。
            WbLog.warn(
                TAG,
                "起播耗时：点击→prepare=" +
                    (if (playRequestedAt > 0L) (prepareRequestedAt - playRequestedAt).toString() else "-") +
                    "ms prepare→首帧=" + (now - prepareRequestedAt) +
                    "ms（plan=-，engine=ExoPlayer，来源=STATE_READY）",
            )
        }
        if (playRequestedAt > 0L) {
            // 只打日志：诊断面板不显示起播耗时（用户要求），数字留在 logcat 里排查用。
            WbLog.warn(TAG, "起播总耗时：点击→首帧=" + (now - playRequestedAt) + "ms（engine=ExoPlayer）")
        }
        prepareRequestedAt = 0L
        playRequestedAt = 0L
    }

    // ---------------------------------------------------------------- libmpv engine

    /**
     * `<阶梯版本>:<mpv 版本>:<设备型号>`（[MpvSupportStamp]）—— 记录下来的
     * [PlaybackPrefs.mpvVideoSupported] 与固化的 `mpvVoPlan` 只在这个戳对得上时才可信，所以一次旧 APK 量出
     * 来的结论（或者对着这张方案表根本不会再试的 VO）会自动变回"未知"，下一场允许重探一次。
     *
     * **versionCode 不在戳里**（与 [MpvHardwareMemory] 同一把刀）：内置 libmpv 随 APK 升级，把构建号写进
     * 戳等于每装一次新包就把"这台设备 mpv 出得了画面 / pinned 的是哪套 VO"整条作废 —— pinned 快路径丢掉，
     * 升级后的第一场播放要把整条阶梯重试一遍（起播变慢）。应用升级不改变画面能力，所以新版去掉它。
     */
    private fun mpvSupportStamp(): String = MpvSupportStamp.stamp(
        ladderVersion = VO_PLAN_TABLE_VERSION,
        mpvVersion = mpvVersionSeen,
        deviceModel = deviceModelNow(),
    )

    /**
     * 这条结论这一次算不算数（[MpvSupportStamp.judge]）：null = 不沿用（本轮重探）。
     *
     * 旧戳（`versionCode:mpvVoPlan:阶梯版本`）在这里做**一次性迁移**：采纳它的结论 → 立刻重写成新戳 →
     * 日志打 [MpvSupportStamp.reuseLine]。既不因为一次升级丢掉结论（那正是这次要修的病），也不每场都重探。
     */
    private fun mpvSupportTrusted(): Boolean? {
        val judgment = MpvSupportStamp.judge(
            recorded = prefs.mpvSupportStamp,
            ladderVersion = VO_PLAN_TABLE_VERSION,
            observedVersion = mpvVersionSeen,
            deviceModel = deviceModelNow(),
        )
        val rewritten = judgment.rewrite
        if (rewritten != null) {
            prefs = prefs.copy(mpvSupportStamp = rewritten)
            scope.launch { runCatching { prefsStore.update { it.copy(mpvSupportStamp = rewritten) } } }
            if (!mpvSupportReuseLogged) {
                mpvSupportReuseLogged = true
                WbLog.warn(TAG, MpvSupportStamp.reuseLine(rewritten, judgment.recordedStamp))
            }
        } else if (judgment.adopt == null && judgment.recordedStamp != null && !mpvSupportStaleLogged) {
            mpvSupportStaleLogged = true
            WbLog.warn(TAG, MpvSupportStamp.staleLine(judgment.recordedStamp, mpvSupportStamp()))
        }
        return judgment.adopt
    }

    /**
     * 这台设备的"mpv 硬件档不可用"记忆（[MpvHardwareMemory]）：null = 没有可信记忆（本轮重探）。
     *
     * 版本戳由"阶梯版本 + mpv 版本 + 设备型号"构成 —— 换方案表、换 mpv 版本、换设备都会让它作废。
     * **版本码不在戳里**：装新包（内置 libmpv 跟着一起升级）不改变硬件解码可用性，却会让升级后的第一场
     * 播放把硬件档重探一遍（3 档 × 2s），用户看到的就是"起播又卡"。
     *
     * 旧戳（含 versionCode）在这里做**一次性迁移**：采纳它的结论 → 立刻重写成新戳 → 日志打
     * [MpvHardwareMemory.reuseLine]。既不因为一次升级丢掉结论，也不会每场都重探。
     */
    private fun hardwareMemoryVerdict(): Boolean? {
        // 显式选择 MPV 时重新验证硬件档。历史的“硬件不可用”记录可能来自旧的 Surface
        // 生命周期或旧版 VO 阶梯，直接跳过硬件档会让本来可用的设备先走数秒软件探测。
        // 当前播放若确实所有硬件档都失败，MpvPlayer 会在本场回调新的结论并继续软件档。
        if (forcedEngine() == ENGINE_MPV && !mpvMode && !mpvFallbackUsed) return null
        val judgment = MpvHardwareMemory.judge(
            raw = MpvHardwarePrefs.read(appContext),
            ladderVersion = VO_PLAN_TABLE_VERSION,
            observedVersion = mpvVersionSeen,
            deviceModel = deviceModelNow(),
        )
        val rewritten = judgment.rewrite
        if (rewritten != null) {
            MpvHardwarePrefs.write(
                appContext,
                MpvHardwareMemory.encode(
                    MpvHardwareMemory.Record(rewritten, hardwareUnusable = judgment.usable == false),
                ),
            )
            if (!hardwareMemoryReuseLogged) {
                hardwareMemoryReuseLogged = true
                WbLog.warn(TAG, MpvHardwareMemory.reuseLine(rewritten, judgment.recordedStamp))
            }
        } else if (judgment.usable == null && judgment.recordedStamp != null && !hardwareMemoryStaleLogged) {
            // 有记录但戳不匹配（换阶梯 / 换 mpv 版本 / 换设备）：这一轮就是那一次重新探测，日志要说清楚，
            // 否则"记忆怎么突然失效了"只能靠猜。一场只打一次（这个函数每场会被问好几次）。
            hardwareMemoryStaleLogged = true
            WbLog.warn(
                TAG,
                MpvHardwareMemory.staleLine(
                    recordStamp = judgment.recordedStamp,
                    ladderVersion = VO_PLAN_TABLE_VERSION,
                    mpvVersion = mpvVersionSeen,
                    deviceModel = deviceModelNow(),
                ),
            )
        }
        return judgment.usable
    }

    /** 记忆条目的版本戳（写的时候用的那一个；日志里要打出来，真机上才能确认"是不是同一个戳"）。 */
    private fun hardwareMemoryStamp(): String = MpvHardwareMemory.stamp(
        ladderVersion = VO_PLAN_TABLE_VERSION,
        mpvVersion = mpvVersionSeen,
        deviceModel = deviceModelNow(),
    )

    /** 这台设备的型号（`Build.MODEL`）：硬件档结论属于"这一台设备"，换机不能沿用。 */
    private fun deviceModelNow(): String = Build.MODEL

    /**
     * 记住"本机 mpv 硬件档不可用"（[MpvPlayer.onHardwarePlansUnusable] 的回调）。
     *
     * 三个硬件档全部快失败之后才走到这里：结论带版本戳落盘，下次起播直接跳过硬件探测
     * （需求第 2 条）。日志那一行是真机上确认"记住生效"的唯一证据。
     */
    private fun rememberHardwareUnusable(mpvVersion: String?) {
        if (mpvVersion?.isNotBlank() == true) mpvVersionSeen = mpvVersion
        val stamp = hardwareMemoryStamp()
        MpvHardwarePrefs.write(appContext, MpvHardwareMemory.encode(MpvHardwareMemory.Record(stamp, true)))
        WbLog.warn(TAG, MpvHardwareMemory.recordLine(stamp))
    }

    /**
     * 硬件档真的出过画面 → 清掉"不可用"那条记忆（自愈通道）。
     *
     * 出现这种矛盾一定是记忆过期了（换了片源/换了驱动，或者上次测量的结论本身不稳），此时以现场证据
     * 为准：留着旧结论只会让这台设备永久停在软件档。
     */
    private fun forgetHardwareUnusable(mpvVersion: String?) {
        if (mpvVersion?.isNotBlank() == true) mpvVersionSeen = mpvVersion
        if (MpvHardwarePrefs.read(appContext).isNullOrBlank()) return
        MpvHardwarePrefs.clear(appContext)
        WbLog.warn(TAG, MpvHardwareMemory.clearedLine("硬件档本次出过画面"))
    }

    /**
     * 硬件档全灭（[MpvPlayer.onHardwarePlansUnusable] 的结论）。两件事：
     *
     *  1. 记住这台设备的硬件档不可用（带版本戳，下次起播直接跳过硬件探测）；
     *  2. **本场只换解码方式、不换引擎**：把 [forceMpvSoftwareDecode] 置起来，下一次建句柄/重载时走
     *     VO_PROBE_ORDER_FORCED_SOFTWARE + hwdec=no（跳过每档 2 秒的硬件探测）。引擎仍然是用户选的那个。
     *
     * 这正是"引擎粘性"（[EngineStickiness]）：用户选了 MPV 就是 MPV。硬件档失败只说明这台机器的
     * mediacodec 这条路出不了画面，不说明 mpv 不能用 —— 面板上那句「mpv硬件档=曾失败 → 引擎=EXO」的
     * 自相矛盾也就不会再有。只有**完全出不了画面**才许兜底（[fallbackToExoPlayer] 的各个调用点）。
     */
    private fun onMpvHardwareUnusable(mpvVersion: String?) {
        rememberHardwareUnusable(mpvVersion)
        if (mpvFallbackUsed || mpvBlockedByCrash) return
        val cause = when {
            assRoutedToMpv -> "ASS 路由"
            forcedEngine() == ENGINE_MPV -> "用户选择 mpv"
            else -> "能力兜底"
        }
        // 判决写在 [EngineStickiness] 里：硬件档失败 = STAY_SOFTWARE（不换引擎），这里只执行它的结论。
        when (EngineStickiness.resolve(EngineStickiness.Cause.HARDWARE_PROBE)) {
            EngineStickiness.Action.STAY_SOFTWARE -> {
                forceMpvSoftwareDecode = true
                WbLog.warn(TAG, EngineStickiness.keepSoftwareLine(cause))
                // 引擎没变 → 不弹提示（加载层已经在说"软件解码中…"，见 [SlowStartHint]）。
            }

            EngineStickiness.Action.FALLBACK_EXO -> {
                val resumeMs = maxOf(ui.positionMs, secondsToMillis(mpvResumeSeconds)).coerceAtLeast(0L)
                fallbackToExoPlayer("mpv 硬件档不可用", resumeMs)
            }

            else -> Unit
        }
    }

    /** 面板上显示"本机硬件档已判不可用"用的读值（与 [hardwareMemoryVerdict] 同一份判据）。 */
    fun mpvHardwareUnavailable(): Boolean = hardwareMemoryVerdict() == false

    /** 「重新探测」的手动入口：清掉本机结论，下一次播放重新走硬件探测（需求第 2 条的第三条）。 */
    fun reprobeMpvHardwareNow() {
        MpvHardwarePrefs.clear(appContext)
        WbLog.warn(TAG, MpvHardwareMemory.clearedLine("用户手动触发重新探测"))
    }

    /**
     * 本版本可信的**已固化方案**：版本戳不匹配时返回 null（与 [mpvVideoSupportedNow] 同一条规则）。
     *
     * 只有它在，`mpvVoPlan` 才代表"这套方案表量出来的结论"。硬件档判据
     * （[VoPlans.hardwareVerdict]）读的就是这个值，不能读裸偏好。
     */
    private fun mpvPinnedPlanNow(): String? {
        // 用户显式选择 MPV 时，首场播放必须重新验证旧方案。旧版曾把 gpu-soft
        // 固化为 pinned，导致后续播放永远跳过硬件档，即使当前设备已经能正常使用硬解。
        // 本场若已经发生过 MPV 回退，则保留既有回退状态，避免在同一场播放重复探测。
        if (forcedEngine() == ENGINE_MPV && !mpvFallbackUsed) return null
        return if (mpvSupportTrusted() == true) prefs.mpvVoPlan else null
    }

    /**
     * The libmpv picture verdict as it applies to **this** build: a stamp mismatch degrades the stored
     * answer to `null` (= never probed), which is what allows exactly one fresh attempt instead of a
     * permanent ban. [mpvFallbackUsed] stays a per-playback gate and is handled by the callers.
     */
    private fun mpvVideoSupportedNow(): Boolean? {
        // 用户显式选择 MPV 时，旧的失败结论不能在真正启动前把引擎拦截掉。
        // 这类结论来自历史 VO 探测，可能对应旧 APK、旧 Surface 生命周期或一次瞬态失败。
        // 让本场先实际启动并重新探测，只有当前这次启动失败后才由回退路径决定是否切换。
        if (forcedEngine() == ENGINE_MPV && !mpvMode && !mpvFallbackUsed) return null
        return if (mpvSupportTrusted() == true) prefs.mpvVideoSupported else null
    }

    /**
     * 引擎判定阶梯，返回 `engine to 原因`，一次 load 只判一次。顺序本身就是需求（[EngineLadder] 里钉住）：
     *  1 ASS 字幕路由 —— `assPreferMpv` 且将要显示的轨是 ASS/SSA 且 ASS 闸门（[assGate]）给得出理由：
     *    media3 的 SsaParser 只留文字和基础样式，libass 才还原排版/特效。**这一级排在用户强制引擎之前**：
     *    用户选的是"用哪个引擎"，不是"接受 ASS 字幕掉排版"，所以强制 `EXOPLAYER` 也不能把这条改回去；
     *    闸门为 ASS 多留一手：本场回退过一次之后仍允许一次 ASS 专用重试（[assRetryUsed]）；
     *  2 用户强制引擎 —— 第 1 级没命中且**用户显式选过**引擎（[PlaybackPrefs.playerEngineChosen] 为
     *    true），就按用户的选择走（`MPV` / `EXOPLAYER`）。只认标记，不认存储串：旧版本把默认值 `MPV`
     *    当用户选择落过盘，那时根本没有控件让人选过东西；
     *    选 mpv 时 4 级的能力兜底照旧生效；
     *    另有一道夹在 1 级与 2 级之间的音频兜底：**一条音轨都解不了**的片源（[AudioCapability]）交给
     *    mpv 软解 —— ExoPlayer 在这种片源上只会静音播下去。它与运行期那条 tracks 回退同源
     *    （[onExoTracksChanged] 从来不看 enginePref），默认引擎本身没有变；
     *  3 默认 ExoPlayer —— 设置里没选过引擎（[PlaybackPrefs.playerEngineChosen] 为 false，判据只在
     *    [chosenPlayerEngine] 里）就走 ExoPlayer：
     *    真机实测 prepare→首帧 2848ms / 5244ms，比内置 mpv 软解快约 2s（本机 mediacodec-copy 出不了
     *    画面，mpv 只能软解，loadfile→首帧 4707ms）。理由写死在 [EngineLadder.REASON_DEFAULT_EXO] 的注释里；
     *  4 mpv 能力不足 → ExoPlayer —— 只在 2 级选了 mpv 时才可能命中：这场已经回退过
     *    （[mpvFallbackUsed]），或本版本版本戳下已量到 `mpvVideoSupported=false`。版本戳不匹配时旧结论
     *    不作数（[mpvVideoSupportedNow] 返回 null），本轮就是那一次重探，否则一个坏探测会永久关掉 libass。
     *
     * 默认走 ExoPlayer 不等于 mpv 退场：ASS（libass）、AC3/DTS 这类解不了的音轨、以及 ExoPlayer 在
     * 3xx/4xx / 解码失败时报出来的那一次保位置重建（[retryOnMpv]），仍然只由 mpv 承载。
     */
    private fun decideEngine(playback: ResolvedPlayback): Pair<String, String> {
        // A7 崩溃守卫排在最前：上一轮是原生崩溃把进程带走的，这一轮不给任何 mpv 入口（ASS 也不行）。
        if (mpvBlockedByCrash) return ENGINE_EXO to EngineLadder.REASON_CRASH_GUARD
        // 1 级先跑 ASS 路由：闸门本身就是"这一场 ASS 还能不能交给 libmpv"的全部条件，判定与日志同源。
        val assTarget = assTargetStream(playback)
        val gate = assTarget?.let { assGate(it) }
        if (assTarget != null && gate?.route != null) {
            // 重试额度在这一刻就算花掉：之后无论成败都不再给第二次。
            if (gate.route == EngineLadder.ASS_REASON_RETRY) assRetryUsed = true
            assRoutedToMpv = true
            logAssRoute(gate.route, assTarget)
        } else if (assTarget != null) {
            logAssDowngrade(gate?.deny.orEmpty(), assTarget)
        }
        // 硬件档这条判据只喂给阶梯一次（记忆 + 固化方案 + 画面结论，见 [mpvHardwareUsable]）。
        val hardware = mpvHardwareUsable()
        val exoVideo = exoVideoDecodable()
        val decision = EngineLadder.decide(
            assRouted = gate?.route != null,
            // A：这一场是否有"一条音轨都解不了"的结论（[resolveAudioCapability] 在起播前算好）。
            audioUnplayable = audioCapabilityUnplayable,
            // 这一场音轨解不了时的取舍（4K/HDR 保硬件视频，必要时静音）：[DecodeStrategy] 已经判过的
            // 那一份结论，阶梯不再自己算第二遍。
            audioStrategy = decodeStrategy,
            forcedEngine = forcedEngine(),
            mpvFallbackUsed = mpvFallbackUsed,
            mpvSupportedNow = mpvVideoSupportedNow(),
            supportStamp = mpvSupportStamp(),
            // 第 3/4 条需求的判据：用户选了 mpv，但本机硬件档不可用时，这一片到底交给谁。
            mpvHardwareUsable = hardware,
            highLoadVideo = highLoadVideo,
            exoVideoDecodable = exoVideo,
            // 只能软解的片源（10-bit H.264）：Exo 链路没有视频软解，硬解建不起来 —— 直接 mpv 软解。
            softwareRequiredVideo = videoSoftwareRequired,
        )
        // 阶梯给出的三种"引擎方面有话要说"的情形，都在这里落地（顺序固定，见 [EngineStickiness]）：
        when {
            // ① 硬件档不可用但引擎仍是 mpv：只把解码方式换成软件，并留一行"引擎没换"的证据。
            decision.second == EngineStickiness.STAY_SOFTWARE_REASON -> {
                forceMpvSoftwareDecode = true
                WbLog.warn(TAG, EngineStickiness.keepSoftwareLine("用户选择 mpv"))
            }
            // ② 用户要 mpv，但本版本已量到 mpv 出不了画面：这是**完全无法播放**，才允许兜底 —— 必须留
            //    一行 引擎兜底： 日志 + 界面上一次提示（用户强调过：只写在诊断面板里等于没写）。
            forcedEngine() == ENGINE_MPV && decision.first == ENGINE_EXO -> {
                WbLog.warn(TAG, EngineStickiness.mpvFallbackLine(decision.second))
                notifyEngineSwitch(EngineStickiness.MPV_FALLBACK_NOTICE, decision.second)
            }
            else -> Unit
        }
        return decision
    }

    /**
     * 设置里**用户显式选过**的引擎；没选过（[PlaybackPrefs.playerEngineChosen] 为 false）就是 null，
     * 走默认 ExoPlayer（[decideEngine] 3 级）。语义全部在 [chosenPlayerEngine] 里，设置页显示也用同一
     * 个函数 —— 播放器与界面不会各说一套：旧版本把默认值 MPV 当用户选择落过盘，只有那个标记能分辨。
     */
    private fun forcedEngine(): String? = prefs.chosenPlayerEngine()

    /**
     * The subtitle that would actually be shown when it is ASS/SSA — the viewer's pick when there is
     * one, Emby's default track otherwise. That track is the only thing whose *look* the engine changes,
     * so it is also the only input the ASS gate needs. `assPreferMpv` is part of the gate, not of this
     * lookup: with the preference off the reason has to be logged, so the stream still has to be known.
     */
    private fun assTargetStream(playback: ResolvedPlayback): MediaStreamDto? {
        val stream = selectedSubtitle(playback.subtitleStreams) ?: return null
        return if (subtitleFormatOf(stream) == SubtitleFormat.ASS) stream else null
    }

    /**
     * ASS 目标轨这一场能不能交给 libmpv：偏好开关 + [EngineLadder.assGate]（本版本画面结论 + 两个闸门）。
     *
     * 判定本身写在 [EngineLadder] 里，和阶梯同一份逻辑、同一批测试：ASS 的优先级是需求，不是巧合。
     */
    private fun assGate(stream: MediaStreamDto): EngineLadder.AssGate {
        if (!prefs.assPreferMpv) return EngineLadder.AssGate(null, "assPreferMpv=false")
        // A4：这条目的这条字幕已经连续 2 次把 libass 用崩/用黑 —— 本场直接回退 SsaParser，日志点名。
        val healKey = assFailureGuard.key(itemId, subtitleTitle(stream))
        if (assFailureGuard.disabled(healKey)) {
            WbLog.warn(
                TAG,
                "ASS 自愈：libass 连续失败达上限（" + healKey + "），本条改用 SsaParser（" +
                    AssFailureGuard.LIMITATION + "）",
            )
            return EngineLadder.AssGate(null, "libass连败" + AssFailureGuard.LIMIT + "次")
        }
        if (mpvVideoSupportedNow() == null) {
            // 没有本版本可信结论时不允许静默放弃：本轮就是那一次重探。
            WbLog.warn(
                TAG,
                "ASS 字幕命中：本版本还没有可信的 MPV 画面结论（版本戳=" + mpvSupportStamp() +
                    "，已记录=" + prefs.mpvVideoSupported + "），本轮允许一次探测",
            )
        }
        return EngineLadder.assGate(
            mpvSupportedNow = mpvVideoSupportedNow(),
            fallbackUsed = mpvFallbackUsed,
            assRetryUsed = assRetryUsed,
            supportStamp = mpvSupportStamp(),
        )
    }

    /**
     * ASS 拿到 libass 的那一行。原因是 [EngineLadder.assGate] 给的取值（`ASS优先`/`ASS重试`），
     * 闸门快照跟着写在同一行：下一轮排查一眼看出"这一次是不是靠 ASS 重试才拿回排版"。
     */
    private fun logAssRoute(reason: String, stream: MediaStreamDto) {
        WbLog.warn(
            TAG,
            "ASS 路由：engine=mpv 原因=" + reason +
                " 闸门(fallbackUsed=" + mpvFallbackUsed + " assRetry=" + assRetryUsed + ")" +
                " 字幕=" + subtitleTitle(stream),
        )
    }

    /**
     * ASS 目标轨被挡回 ExoPlayer 的那一行，[reason] 来自 [EngineLadder.AssGate.deny]。
     * 静默：只有日志，界面上不出现引擎名字。
     */
    private fun logAssDowngrade(reason: String, stream: MediaStreamDto) {
        WbLog.warn(
            TAG,
            "ASS 降级到 ExoPlayer/SsaParser：原因=" + reason +
                " 闸门(fallbackUsed=" + mpvFallbackUsed + " assRetry=" + assRetryUsed + ")" +
                " 字幕=" + subtitleTitle(stream),
        )
    }

    /**
     * The subtitle that would be shown if playback started now. [DefaultSubtitle] decides it (memory >
     * the Chinese-first language table > the first track), and that answer is what
     * [subtitleConfiguration] turns into `SELECTION_FLAG_DEFAULT`. Emby's `IsDefault` is deliberately
     * not consulted: it records what the release chose, not what the viewer wants. Subtitles switched
     * off globally mean nothing is selected, so nothing is worth an engine switch.
     */
    private fun selectedSubtitle(streams: List<MediaStreamDto>): MediaStreamDto? {
        if (!prefs.subtitlesEnabled || subtitlesDisabled || streams.isEmpty()) return null
        // An explicit pick outranks the guess: the viewer's own selection is what the engine has to
        // render, and it is the only way the ASS route can see a track that is not Emby's default.
        val pick = subtitlePick
        if (pick != null) streams.getOrNull(pick)?.let { return it }
        // C：没有显式选择时不再"第一条/默认轨"了，改走 [DefaultSubtitle] 那条唯一判定
        //（记忆 > 语言优先级 > 档内 forced/原始顺序）。引擎路由与加载时的选中读到的都是同一个
        // 答案。判定返回 null 只有"这一场没有字幕 / 字幕被关掉"两种 —— 那就不该再凭 IsDefault 猜一条出来。
        return defaultSubtitlePosition(streams)?.let { position -> streams.getOrNull(position) }
    }

    /**
     * C：没有显式选择时"默认该选哪条字幕"，判定本身在 [DefaultSubtitle]（纯函数，单测钉住）。
     *
     * 优先级：用户手动选过并记忆下来的选择（含"关闭字幕"）> 语言优先级（简中 > 简中双语 > 中文 >
     * 中文双语 > 繁体 > 繁体双语 > 英/日/韩 > 其它，同档内 forced 优先、再按原始顺序）；
     * 只有"设置里关掉了字幕默认开启"或"片源没有字幕轨"才真的关闭。记忆在这里再读一次（而不是只靠
     * [applyTrackPreferencesOnce]）是因为本函数同时服务于"装载时选中哪条"和面板那一行的回显 ——
     * 两处必须是同一个答案，否则会出现"面板写着简体中文、画面上却是关闭"。
     *
     * 返回 null 只表示"这一场没有字幕"，"关闭"在判定里是 [DefaultSubtitle.OFF]。
     */
    private fun defaultSubtitlePosition(streams: List<MediaStreamDto>): Int? {
        if (streams.isEmpty() || subtitlesDisabled) return null
        return DefaultSubtitle.pick(
            candidates = subtitleChoices(streams),
            subtitlesEnabled = prefs.subtitlesEnabled,
            remembered = rememberedSubtitle(),
        ).takeIf { position -> position != DefaultSubtitle.OFF }
    }

    /**
     * 记忆里的那个选择 —— 会话内的手动选择（[subtitlePick]）优先于跨场次的轨道记忆（[trackMemoryKey]）。
     * 两种形态都交给 [DefaultSubtitle]：某条轨，或者用户自己关掉的「关闭字幕」。
     */
    private fun rememberedSubtitle(): SubtitleMemory? =
        subtitlePick?.takeIf { it >= 0 }?.let { position -> SubtitleMemory.Track(position) }
            ?: TrackMemoryCodec.get(prefs.trackMemory, trackMemoryKey)?.let { pick ->
                if (pick.subtitlesOff) {
                    SubtitleMemory.Off
                } else {
                    pick.subtitle.takeIf { it >= 0 }?.let { position -> SubtitleMemory.Track(position) }
                }
            }

    private fun subtitleTitle(stream: MediaStreamDto): String {
        val title = stream.displayTitle?.takeIf { it.isNotBlank() }
        val lang = stream.language?.takeIf { it.isNotBlank() }
        val codec = stream.codec?.takeIf { it.isNotBlank() }
        return title ?: (lang?.let { "lang=" + it } ?: codec ?: ("index=" + stream.index))
    }

    /**
     * Brings libmpv up and parks the resolved URL.
     *
     * 返回 true 表示"这一场交给 mpv"，调用方（[load]）随即返回、不再建 ExoPlayer。libmpv 在这台设备上
     * 到底能不能用是**异步**才知道的（句柄创建在原生线程上），用不了时 [createMpv] 的回调会调用
     * [fallbackToExoPlayer] —— 和"Surface 绑不上"走的是同一条回退路径，用户看到的仍然是那句提示
     * 加一个继续播放的 ExoPlayer，而不是黑屏。
     */
    private fun startMpvPlayback(playback: ResolvedPlayback, seekTicks: Long): Boolean {
        mpvMode = true
        // A7：崩溃守卫的"当时 mpv 正在播"就靠这个标记跨进程传下去。
        markMpvPlaying(true)
        mpvFileLoaded = false
        mpvEndedHandled = false
        mpvEndFileGraceJob?.cancel()
        mpvEndFileGraceJob = null
        mpvResumeSeconds = seekTicks.ticksToMillis().coerceAtLeast(0L) / 1000.0
        val resumeMs = seekTicks.ticksToMillis().coerceAtLeast(0L)
        resetLoadingConvergence()
        // 收敛路径：libmpv 的首帧事件（[onMpvReady]）+ ticker 里的幂等收敛（[convergeLoadingLayer]）
        // + 回退/失败（[fallbackToExoPlayer]、[onMpvVideoOutputFailed]）。任何一条成立加载层就会收。
        logLoadingShown(LoadingLayerTrace.WHY_START)
        ui = ui.copy(
            mpvActive = true,
            loading = true,
            audioOnly = false,
            buffering = true,
            playing = false,
            positionMs = resumeMs,
            bufferedMs = 0L,
            error = null,
            // 10-bit 软解路径：加载层显示"软件解码中…"，让"首帧慢"看起来是它在算，不是死机。
            loadingHint = SlowStartHint.hintText(videoSoftwareRequired || forceMpvSoftwareDecode),
        )
        mpvPendingUrl = playback.url
        // 换代：幂等标记归位，这一代才有资格投一次 loadfile（见 [maybeIssueMpvLoad]）。
        mpvLoadGeneration++
        loadSubmittedForGeneration = -1
        // 换引擎 = 换了一套"实际"读数：预算与放弃标记归位，首个信号一定打一行收敛日志。
        // 目标轨不再存在字段里 —— 期望由 [desiredSubtitle] 从当前状态现算，mpv 那侧靠
        // track-list/sid 的变化（[MpvPlayer.onSubtitleStateChanged]）把对齐推到收敛。
        subtitleConvergence.reset()
        prepareRequestedAt = SystemClock.elapsedRealtime()
        engineStartAt = prepareRequestedAt
        WbLog.warn(
            TAG,
            "使用内置 libmpv 播放：url=" + redactedUrl(playback.url) +
                (if (assRoutedToMpv) "（ASS 路由）" else ""),
        )
        // No load watchdog here: libmpv itself owns failure detection now. A plan that never shows a
        // picture is failed by its 12s sample window, and a rebuilt handle that never reports
        // FILE_LOADED by MpvPlayer's reload watchdog - the old "15s and give up" timer hid both.
        //
        // 句柄创建与初始化都不在主线程上：createHandle（dlopen + 20 多个 setOption）和
        // MPVLib.init（建 GPU 上下文、开音频设备、探测解码器）排在 MpvPlayer 的 mpv-native 线程上，
        // 这里立刻返回，加载圈的动画照常跑。创建失败走 fallbackToExoPlayer，和以前同一条路径。
        if (mpv == null) createMpv()
        val deferred = deferredSurface
        if (deferred != null && !mpvSurfaceAttached) {
            // Surface 回调比播放地址先到：那一刻 [mpv] 还不存在，Surface 只记在 [deferredSurface] 里。
            // 地址一就绪就补绑，否则这一代永远到不了 init，更不会有 loadfile。
            WbLog.warn(TAG, "libmpv 播放地址已就绪，补绑先到的 Surface（回调早于播放器创建）")
            attachMpvSurface(deferred, deferredTexture)
        } else if (mpvSurfaceAttached) {
            // 已绑定：唯一入口在这里投递（内部还有本代幂等标记，重复调用是空操作）。
            maybeIssueMpvLoad()
        } else {
            PlayerTrace.mark("mpv 等待 Surface")
        }
        applyPlaybackSpeed()
        return true
    }

    /**
     * 建 [MpvPlayer] 并让它在原生线程上准备句柄。**不阻塞**：`start()` 立刻返回，创建失败通过回调
     * 走 [fallbackToExoPlayer]，和"绑不上 Surface"用的是同一条回退路径。
     */
    private fun createMpv(): MpvPlayer {
        val backend = MpvPlayer(appContext)
        backend.onPauseChanged = { paused ->
            if (!released && mpvMode) {
                ui = ui.copy(playing = !paused)
                if (paused) reportPausedNow()
            }
        }
        backend.onBufferingChanged = { buffering ->
            if (!released && mpvMode) ui = ui.copy(buffering = buffering)
        }
        // Opening a container is not proof that video reached the display. Keep FILE_LOADED for
        // end-file accounting while the loading state waits for confirmed output below.
        backend.onFileLoaded = {
            if (!released && mpvMode) mpvFileLoaded = true
        }
        backend.onPictureReady = { onMpvReady(fromPicture = true) }
        backend.onEndFile = { onMpvEndFile() }
        // mpv 的 track-list/sid 动了就对齐一次：外挂轨 sub-add 进来、mpv 自己把 sid 改成别的值，都会
        // 落在这里。旧实现只在首帧读一遍轨道列表，之后 mpv 再动字幕就没有人回头对过。
        backend.onSubtitleStateChanged = { alignSubtitle(SUB_REASON_MPV_TRACKS) }
        backend.onVideoOutputFailed = { onMpvVideoOutputFailed() }
        backend.onPlanPinned = { planId -> onMpvPlanPinned(planId) }
        // 第 2 条需求的两条结论通道：硬件档全灭 → 记下来（并按第 3/4 条当场改判）；硬件档出画面 →
        // 把旧结论清掉（自愈）。
        backend.onHardwarePlansUnusable = { version -> onMpvHardwareUnusable(version) }
        backend.onHardwarePlanUsable = { version -> forgetHardwareUnusable(version) }
        // A pinned plan is used alone; an empty one makes libmpv probe the whole VO plan table.
        mpv = backend
        // A5：解码方式 / 音频延迟 / 缩放模式都是 init 前选项，必须在 start() 之前写进去。
        backend.decodeMode = prefs.decodeMode
        backend.audioDelayMs = prefs.audioDelayMs
        backend.scaleMode = prefs.scaleMode
        // 4K/HDR：mpv 的探测阶梯只走硬件档（零拷贝 hwdec=mediacodec 打头），不认已固化的软件档。
        backend.highLoadVideo = highLoadVideo
        // 本机硬件档已判不可用（带版本戳的记忆）：本次一张硬件档都不试，直接软件档 —— 用户实测那
        // 十几秒正是逐个硬件档试探的时间总和，量到结论的设备不该每场再交一次学费。
        val skipHardware = hardwareMemoryVerdict() == false
        backend.skipHardwarePlans = skipHardware
        if (skipHardware) WbLog.warn(TAG, MpvHardwareMemory.skipLine(hardwareMemoryStamp()))
        // 本片源只能软件解码（10-bit H.264）：mpv 侧 `hwdec=no` + 跳过硬件档探测。运行期兜底送过来的
        // 那一次同样要求软解 —— 换到 mpv 再试一次硬件只是把同样的等待再交一遍。
        backend.forceSoftwareDecode = videoSoftwareRequired || forceMpvSoftwareDecode
        if (backend.forceSoftwareDecode) {
            WbLog.warn(
                TAG,
                "libmpv 强制软件解码：hwdec=no，跳过硬件档探测（profile=" +
                    VideoDecodeSupport.profileText(videoProfile) + " bitDepth=" + (videoBitDepth ?: "?") +
                    "，来源=" + (if (videoSoftwareRequired) "字段判定" else "运行期兜底") + "）",
            )
        }
        WbLog.warn(
            TAG,
            "libmpv 播放微调：decode=" + DecodeMode.label(prefs.decodeMode) +
                " audio-delay=" + prefs.audioDelayMs + "ms 缩放=" + ScaleMode.label(prefs.scaleMode),
        )
        backend.start(mpvPinnedPlanNow()) { ok ->
            if (ok || released || !mpvMode) return@start
            mpvFallbackUsed = true
            WbLog.warn(TAG, "libmpv 不可用，已回退内置 ExoPlayer")
            // 只能软解的片源：Exo 的硬解一定建不起来，所以这一场已经没有任何能出画面的引擎。
            // 明确报出来（需求写死的那一句），而不是让用户看一块黑屏。
            notifyMpvUnavailableForSoftwareVideo()
            fallbackToExoPlayer("libmpv create 失败")
        }
        return backend
    }

    /**
     * The screen hands us the SurfaceView's surface here. libmpv only accepts `wid` before it is
     * initialised, so the binding result decides whether this device can render through libmpv at all
     * or the screen switches to ExoPlayer. **The binding is asynchronous** (it runs on MpvPlayer's
     * native thread together with `init()`), so the answer arrives through the callback.
     */
    fun onMpvSurfaceCreated(
        surface: Surface,
        width: Int = 0,
        height: Int = 0,
        texture: Boolean = false,
        fromView: Boolean = true,
    ) {
        if (released || !mpvMode) return
        // 先记住这个 Surface：播放器可能还不存在（地址回调晚于 Surface 时 [mpv] 为空），
        // 那一路由 [startMpvPlayback] 在建好播放器后补绑 —— 少了这一步，这一代永远不 init。
        deferredSurface = surface
        deferredTexture = texture
        val backend = mpv ?: return
        // Before attachSurface: `android-surface-size` is a pre-init option, and a window geometry
        // smaller than the real one is what leaves bars at the sides of a full-bleed picture.
        // [fromView] 只服务 init 前那行日志的"来源"：退回屏幕尺寸的那次必须报 fallback，否则这一项
        // 就成了摆设（下一轮要靠它分辨"这个尺寸是量出来的还是一屏兜底"）。
        if (width > 0 && height > 0) backend.updateSurfaceSize(width, height, fromView = fromView)
        if (width <= 0 || height <= 0) {
            // 尺寸还是 0：这次不 attach（0 尺寸的 VO 只会出声、不会出画）。Surface 记在
            // [deferredSurface] 里，尺寸回调一到就用同一个 Surface 重试 —— 这才是"第一次就出画面"。
            WbLog.warn(
                TAG,
                "libmpv " + SurfaceWaitPolicy.sizeWaitLine(width, height) +
                    "（本次不 attach、不 init，等尺寸回调后用同一个 Surface 重试）",
            )
        }
        attachMpvSurface(surface, texture)
    }

    /**
     * 绑定 + init 都在 mpv-native 线程上做（init 是这条链路上最贵的一步）。结果回到主线程再决定
     * 是"继续起播"、"等尺寸回调"还是"回退 ExoPlayer"，主线程在这期间一直能画加载圈。
     *
     * [texture] 只服务 MpvPlayer 的"初始化顺序"取证行（frame 进不进窗口合成），不改变绑定本身。
     */
    private fun attachMpvSurface(surface: Surface, texture: Boolean) {
        val backend = mpv ?: return
        backend.attachSurface(surface, texture) { result ->
            if (released || !mpvMode) return@attachSurface
            when (result) {
                SurfaceAttachResult.BOUND -> {
                    mpvSurfaceAttached = true
                    deferredSurface = null
                    // 首次绑定、0 尺寸延迟后的重试绑定、按新 plan 重建内核 —— 三条路都汇到这里，
                    // 而投递 loadfile 只有这一个入口（幂等标记挡住重建那条路自己已投过的那次）。
                    maybeIssueMpvLoad()
                }

                SurfaceAttachResult.WAITING_SIZE -> {
                    // 窗口还没量出来：不是绑定失败，**绝不能**回退 ExoPlayer（那会把一次正常的
                    // "尺寸回调晚到几十毫秒"变成换引擎）。继续等尺寸回调。
                    mpvSurfaceAttached = false
                    WbLog.warn(
                        TAG,
                        "libmpv surface 尺寸未到，暂不绑定（仍是 mpv，不回退）：等尺寸回调后重试",
                    )
                }

                SurfaceAttachResult.WAITING_SURFACE -> {
                    mpvSurfaceAttached = false
                    WbLog.warn(TAG, "libmpv Surface 暂不可用，保留实例并等待下一次窗口回调")
                }

                SurfaceAttachResult.FAILED -> {
                    mpvSurfaceAttached = false
                    deferredSurface = null
                    WbLog.warn(TAG, "libmpv 无法绑定画面输出，回退内置 ExoPlayer")
                    fallbackToExoPlayer("Surface 绑定失败")
                }
            }
        }
    }

    fun onMpvSurfaceDestroyed() {
        mpvSurfaceAttached = false
        deferredSurface = null
        mpv?.detachSurface()
    }

    /**
     * The video view was re-measured while mpv is already drawing (rotation, an inset change, a resize).
     * The buffer was resized by the view; mpv has to be told or it keeps scaling for the old rectangle.
     *
     * 起播阶段它还有第二个用途：之前因为 0 尺寸没能绑定的那个 Surface，尺寸一到就用同一个 Surface
     * 重试一次（SurfaceView 走 surfaceChanged，TextureView 走这里）。
     */
    fun onMpvSurfaceSizeChanged(width: Int, height: Int) {
        if (released) return
        val backend = mpv ?: return
        backend.updateSurfaceSize(width, height)
        val surface = deferredSurface
        if (surface != null && width > 0 && height > 0 && !mpvSurfaceAttached) {
            deferredSurface = null
            WbLog.warn(
                TAG,
                "libmpv surface 尺寸已到 " + width + "x" + height + "，用同一个 Surface 重试绑定",
            )
            attachMpvSurface(surface, deferredTexture)
        }
    }

    /**
     * 投递 loadfile 的**唯一入口**：内核已 init（画面已绑定）、播放地址已就绪、本代还没投过，三个条件
     * 都在这里一起判（[MpvLoadDispatch.shouldIssue]）。
     *
     * 为什么必须收敛成一处：能走到"init 完成"的路径有三条 —— 首次 BOUND、0 尺寸延迟后的重试 BOUND、
     * 按新 plan 重建内核之后 —— 任何一条漏调，mpv 就是一个"文件尚未打开"的空内核：探测循环在等
     * track-list、看门狗在等首帧，而 `loadfile` 从来没进过命令流，最后被误判成"这台设备出不了画面"。
     * [loadSubmittedForGeneration] 保证同一代只投一次（重建内核那条路在 MpvPlayer 内部已经自己投过）。
     */
    private fun maybeIssueMpvLoad() {
        val backend = mpv ?: return
        if (!MpvLoadDispatch.shouldIssue(
                released = released,
                mpvMode = mpvMode,
                hasBackend = true,
                surfaceAttached = mpvSurfaceAttached,
                hasUrl = mpvPendingUrl != null,
                generation = mpvLoadGeneration,
                submittedGeneration = loadSubmittedForGeneration,
            )
        ) {
            return
        }
        val pending = mpvPendingUrl ?: return
        // libmpv **不认** X-Emby-Token 头：它只靠 URL 上的 api_key。所以交给它的地址必须当场用当前
        // token 刷一次（换 token 之后缓存里那份就是过期凭据，只会在 mpv 侧变成 HTTP 403）。
        // 同源才动 api_key：跨源地址（CDN/签名）一个字节都不许改，那会把签名换成会话 token。
        val sameOrigin = PlaybackAuth.sameOrigin(pending, apiBase)
        val refresh = if (sameOrigin) PlaybackAuth.ensureUrlToken(pending, sessionTokenNow()) else PlaybackAuth.Refresh(pending)
        if (!sameOrigin) {
            PlaybackHttp.noteCrossOrigin(PlaybackAuth.hostOf(pending), PlaybackAuth.urlToken(pending) != null)
        }
        if (refresh.changed) {
            WbLog.warn(
                TAG,
                PlaybackAuth.rotationLine(
                    PlaybackAuth.tail4(refresh.oldToken),
                    PlaybackAuth.tail4(sessionTokenNow()),
                ),
            )
        }
        val url = refresh.url
        val startSeconds = mpvResumeSeconds
        loadSubmittedForGeneration = mpvLoadGeneration
        mpvPendingUrl = null
        // 这一代 loadfile 的时钟基线：音频是不是"真的在播"按它算（见 [AudioFirstPolicy]）。
        mpvLoadStartSeconds = if (startSeconds.isFinite() && startSeconds > 0.0) startSeconds else 0.0
        WbLog.warn(
            TAG,
            "mpv loadfile 投递：generation=" + mpvLoadGeneration + " url(去token)=" + redactedUrl(url) +
                " 带api_key=" + (if (PlaybackAuth.urlToken(url) != null) "是" else "否") +
                " resume=" + seconds(mpvLoadStartSeconds) + "s",
        )
        PlayerTrace.mark("loadfile 提交")
        // 码率提示先给 mpv：demuxer-cache-time / file-size 两条测速源要靠它把"秒/比例"换算成字节。
        backend.setBitrateHint(mediaBitrate())
        // 字幕开关交给 mpv 的是"这一场实际该不该显示"，不是"全局偏好"：详情页选了「关闭字幕」时
        // [subtitlesDisabled] 才是真的，否则 mpv 会先自动选中一条，1.5s 后才被 disableSubtitles 关掉。
        val subtitlesOn = prefs.subtitlesEnabled && !subtitlesDisabled
        if (!subtitlesOn) {
            WbLog.warn(
                TAG,
                "字幕关闭状态随 loadfile 交给 libmpv：全局开关=" + prefs.subtitlesEnabled +
                    " 用户关闭=" + subtitlesDisabled + " → subtitlesEnabled=false",
            )
        }
        backend.load(url, startSeconds, mpvSubtitles, subtitlesOn)
        startReportingIfNeeded()
    }

    /**
     * 全部 VO 方案都没出画面：探测预算用尽，或者 [MpvPlayer] 的起播看门狗把整条降级阶梯走完了
     * （两条路走的都是这一个回调，没有第二条通道）。记下结论让下次播放不再试 mpv，然后静默切回
     * ExoPlayer。
     *
     * **静默**：用户要的是画面，不是"哪个技术原因"，所以这里一个字都不往 UI 上写
     * （[fallbackToExoPlayer] 只让加载圈继续转着换引擎），只留一行 WbLog.warn。位置取"界面上的位置"
     * 和"这次起播请求的断点"里更靠后的那个：mpv 还没出过帧时 positionMs 可能已被轮询刷成 0，
     * 断点不能就这么丢掉。
     */
    private fun onMpvVideoOutputFailed() {
        if (released || !mpvMode) return
        val resumeMs = maxOf(ui.positionMs, secondsToMillis(mpvResumeSeconds)).coerceAtLeast(0L)
        // 成因决定"要不要记 mpvVideoSupported=false"：全程没等到 Surface 是我们没拿到窗口（起播超时），
        // 不是这台设备出不了画面，把它记成画面能力结论会让下一次播放直接放弃 mpv。
        if (mpv?.videoOutputFailure == VideoOutputFailure.NO_SURFACE) {
            WbLog.warn(
                TAG,
                "libmpv 起播在 " + SurfaceWaitPolicy.TIMEOUT_MS + "ms 内没拿到 Surface，不记 mpvVideoSupported（不是画面能力结论），" +
                    "本次静默回退内置 ExoPlayer：位置=" + seconds(resumeMs / 1000.0) + "s",
            )
            fallbackToExoPlayer("等待 Surface 超时", resumeMs)
            return
        }
        WbLog.warn(
            TAG,
            "libmpv 全部 VO 方案都没有出画面，记下 mpvVideoSupported=false（版本戳=" + mpvSupportStamp() +
                "）并静默回退内置 ExoPlayer：位置=" + seconds(resumeMs / 1000.0) + "s",
        )
        persistMpvSupport(false, "")
        fallbackToExoPlayer("全部 VO 方案都没出画面", resumeMs)
    }

    /** A plan proved a picture: pin it (and the device's support) for the next playback. */
    private fun onMpvPlanPinned(planId: String) {
        if (released) return
        WbLog.warn(TAG, "libmpv VO 方案已固化：mpvVoPlan=" + planId + " mpvVideoSupported=true")
        persistMpvSupport(true, planId)
    }

    /**
     * Writes the probe verdict into prefs. The in-memory [prefs] copy is updated too: prefs is only
     * re-read on the next `load()`, so without this a reload in the same session would re-probe.
     */
    private fun persistMpvSupport(supported: Boolean, planId: String) {
        prefs = prefs.copy(
            mpvVideoSupported = supported,
            mpvVoPlan = if (planId.isBlank()) prefs.mpvVoPlan else planId,
        )
        // The verdict is only valid for the build + plan it was measured on; the stamp is written in
        // the same edit so the two can never drift apart.
        val stamp = mpvSupportStamp()
        prefs = prefs.copy(mpvSupportStamp = stamp)
        WbLog.warn(
            TAG,
            "记录 MPV 画面结论：mpvVideoSupported=" + supported + " 版本戳=" + stamp,
        )
        scope.launch {
            prefsStore.update { current ->
                current.copy(
                    mpvVideoSupported = supported,
                    mpvVoPlan = if (planId.isBlank()) current.mpvVoPlan else planId,
                    mpvSupportStamp = stamp,
                )
            }
        }
    }

    /**
     * libmpv has confirmed playable output. This callback is driven by the video-output probe, not by
     * FILE_LOADED, which only marks the container as opened for end-file accounting.
     */
    private fun onMpvReady(fromPicture: Boolean) {
        if (released || !mpvMode) return
        if (engineReadyAt == 0L) {
            engineReadyAt = SystemClock.elapsedRealtime()
            startStallClock()
        }
        mpvFileLoaded = true
        val backend = mpv ?: return
        val resume = mpvResumeSeconds
        if (resume > 0.5) backend.seekAbsolute(resume)
        mpvResumeSeconds = 0.0
        val durationMs = secondsToMillis(backend.durationSeconds)
        logLoadingCleared(LoadingLayerTrace.WHY_FIRST_FRAME)
        loadingConvergeBaseSeconds = null
        ui = ui.copy(
            loading = false,
            loadingHint = null,
            // 画面到了：起播阶段那次"先收加载层"的兜底随之结束。
            audioOnly = false,
            buffering = false,
            playing = !backend.paused,
            durationMs = if (durationMs > 0L) durationMs else ui.durationMs,
        )
        if (fromPicture) {
            WbLog.warn(
                TAG,
                "libmpv 已就绪（探测成功触发）：duration=" + seconds(backend.durationSeconds) +
                    " position=" + seconds(backend.positionSeconds) + " 起始位置=" + seconds(resume),
            )
        } else {
            WbLog.warn(TAG, "libmpv 已载入：duration=" + seconds(backend.durationSeconds) + " 起始位置=" + seconds(resume))
        }
        logMpvStartupLatency(backend)
        // 首帧渲染后一次对齐：mpv 自己 (`sid=auto`) 选中的多半是容器里第一条，而期望可能不是那条。
        // 同一拍还会读一次"实际"，所以"选了却没画"（VO 不画 overlay）在这一行就分得出来。
        alignSubtitle(SUB_REASON_FIRST_FRAME)
        // A7 / A4：mpv 真的出画面了 —— 熔断账清零，libass 的连败计数也清零（一次瞬态失败不会永久降级）。
        circuitBreaker.recordSuccess(itemId)
        assFailureGuard.recordSuccess(assFailureKey())
        applyPlaybackSpeed()
        applyTrackPreferencesOnce()
        startReportingIfNeeded()
    }

    /**
     * The wall-clock half of `起播耗时`: MpvPlayer measures `loadfile` -> first frame itself, this adds the
     * request -> first frame span so both engines can be compared with one grep. The two numbers differ by
     * the resolver round trips (playbackInfo + item), which is exactly what a slow server start shows up as.
     */
    private fun logMpvStartupLatency(backend: MpvPlayer) {
        val loadfileMs = backend.startupMillis
        val totalMs = if (playRequestedAt > 0L) SystemClock.elapsedRealtime() - playRequestedAt else -1L
        WbLog.warn(
            TAG,
            "起播总耗时：点击→首帧=" + totalMs + "ms（engine=mpv，plan=" + backend.planId +
                "，loadfile→首帧=" + loadfileMs + "ms）",
        )
        playRequestedAt = 0L
        prepareRequestedAt = 0L
    }

    private fun onMpvEndFile() {
        if (released || !mpvMode || mpvEndedHandled) return
        if (!mpvFileLoaded) {
            // Native event delivery is asynchronous. Give the file-loaded property a short window
            // to arrive before treating an otherwise valid stream as an MPV startup failure.
            if (mpvEndFileGraceJob?.isActive != true) {
                val generation = mpvLoadGeneration
                mpvEndFileGraceJob = scope.launch {
                    delay(350L)
                    if (released || !mpvMode || mpvEndedHandled || generation != mpvLoadGeneration) return@launch
                    if (!mpvFileLoaded) fallbackToExoPlayer("END_FILE 之前没有 FILE_LOADED") else onMpvEndFile()
                }
            }
            return
        }
        mpvEndFileGraceJob = null
        mpvEndedHandled = true
        ui = ui.copy(buffering = false, playing = false)
        handleEnded()
    }

    /**
     * libmpv accepted neither the handle nor the stream. Switch to ExoPlayer in place, keeping the
     * Emby play session (and the position) so the user sees the picture instead of a black screen.
     *
     * Silent by design: the swap is meant to be invisible, and the engine names mean nothing to a
     * viewer, so nothing is announced — [reason] goes to the log only.
     *
     * [reason] is the logged proof of *which* path gave up: the probe (all VO plans exhausted), the
     * start-up watchdog in [MpvPlayer] (no first frame inside its budget), or a stream that never opened.
     * [resumeMsOverride] is the position the caller already proved is the furthest one reached — a
     * watchdog fallback happens before mpv reported anything, so `ui.positionMs` alone can be 0.
     */
    private fun fallbackToExoPlayer(reason: String, resumeMsOverride: Long? = null) {
        if (released || !mpvMode) return
        // 引擎兜底：需求点名的一行 + 界面上一次提示（2~3 秒）。只有"mpv 完全出不了画面"才走到这里。
        WbLog.warn(TAG, EngineStickiness.mpvFallbackLine(reason))
        notifyEngineSwitch(EngineStickiness.MPV_FALLBACK_NOTICE, reason)
        WbLog.warn(
            TAG,
            "libmpv 回退内置 ExoPlayer：原因=" + reason +
                (if (assRoutedToMpv) "（本条由 ASS 路由选中，回退后由 ExoPlayer 的 TEXT_SSA 渲染）" else ""),
        )
        mpvEndedHandled = true
        mpvPendingUrl = null
        mpvMode = false
        mpvFallbackUsed = true
        // A7：mpv 这条路刚刚失败过 —— 记进熔断器，30 分钟内不再为同一 item 切回去。
        circuitBreaker.recordFailure(itemId)
        markMpvPlaying(false)
        // A4：ASS 路由选中的这一场失败了，那就是 libass 的一次失败记录。
        if (assRoutedToMpv) noteAssFailure("mpv回退：" + reason)
        assRoutedToMpv = false
        subtitleConvergence.reset()
        releaseMpv()
        // 起播看门狗那条路会显式把断点带进来：mpv 还没出帧时 ui.positionMs 可能已被轮询刷成 0。
        val resumeMs = (resumeMsOverride ?: ui.positionMs).coerceAtLeast(0L)
        resetLoadingConvergence()
        // 换引擎同样要能再收一次：新引擎的首帧（[onReady]）或 ticker 收敛（[convergeLoadingLayer]）
        // 都会把它收掉，所以"置回 true"不是一条单向路。
        logLoadingShown(LoadingLayerTrace.WHY_ENGINE_SWITCH)
        ui = ui.copy(
            mpvActive = false,
            loading = true,
            // 换引擎 = 重新起播：加载层必须回到"看得见"的状态（上一个引擎可能已经把它收掉过）。
            audioOnly = false,
            buffering = false,
            stalled = false,
            error = null,
            // ExoPlayer 没有软件视频解码这条路：换过来就不能再写"软件解码中"。
            loadingHint = null,
        )
        val current = resolved
        if (current == null) {
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(loading = false, error = "无法加载这个视频，请稍后重试")
            return
        }
        // 4K/HDR + 音轨解不了：mpv（硬件档）也没成时，按解码策略"宁可无声也要有画"那一支走 ——
        // 否则 ExoPlayer 会为解不了的音轨报 4003，那一次回退又会把整场送回刚失败的 mpv。
        applyMutedFallbackIfNeeded()
        pendingResumeTicks = millisToTicks(resumeMs)
        // 起播位置作为**初始位置**交给 Media3：MediaItem + startPositionMs 让播放器直接在断点上
        // prepare，而不是先从头解到首帧、再由 onReady 里补一次 seek。真机上"回退之后 5s 才出首帧"
        // 有一部分正是那次多出来的 seek 与重新预读。
        resumeApplied = true
        val item = mediaItemFor(current)
        // "复用"不能靠自我陈述：拿真正交给播放器的地址和已解析的地址比一次，结论才可信。
        val reusedUrl = item.localConfiguration?.uri.toString() == current.url
        player.setMediaItem(item, resumeMs)
        applySubtitlePreference()
        applyExoAudioMute()
        prepareRequestedAt = SystemClock.elapsedRealtime()
        exoStartPositionMs = resumeMs
        player.prepare()
        player.playWhenReady = true
        WbLog.warn(
            TAG,
            "回退 ExoPlayer：复用 playSession=" + current.playSessionId +
                " 复用URL=" + reusedUrl +
                " 距点击=" + (if (playRequestedAt > 0L) SystemClock.elapsedRealtime() - playRequestedAt else -1L) + "ms" +
                "（原因=" + reason + "，起播位置=" + resumeMs + "ms，不重新请求 PlaybackInfo）",
        )
    }

    /**
     * mpv 回退之后再看一眼解码策略：4K/HDR + "一条音轨都解不了"的片源，进 ExoPlayer 只能是
     * **硬件视频 + 静音**（[DecodeStrategy.MUTED_HINT] 会进界面提示与诊断页）。
     *
     * 其它片源原样不动：非 4K/HDR 的软解来得及，音轨解不了时老路径（提示 + 无声）也没变过。
     */
    private fun applyMutedFallbackIfNeeded() {
        if (!highLoadVideo || !audioCapabilityUnplayable || exoAudioMuted) return
        val muted = DecodeStrategy.decide(
            highLoadVideo = highLoadVideo,
            audioPlayable = false,
            mpvHardwareUsable = false,
        )
        decodeStrategy = muted
        exoAudioMuted = muted.muted
        WbLog.warn(TAG, muted.log + "（mpv 起播后失败 → 改走静音硬件视频）")
        muted.hint?.let { hint -> showNotice(hint, AUDIO_HINT_MS) }
    }

    /**
     * 只能软解的片源（10-bit H.264）而 mpv 起不来（库缺失 / 初始化失败）时的那一句：需求写死的文案，
     * 进界面提示 + logcat 各一次。非软解片源什么也不做（Exo 那条路照旧）。
     */
    private fun notifyMpvUnavailableForSoftwareVideo() {
        if (!(videoSoftwareRequired || forceMpvSoftwareDecode)) return
        WbLog.warn(TAG, VideoDecodeSupport.MPV_UNAVAILABLE_HINT + "（profile=" +
            VideoDecodeSupport.profileText(videoProfile) + " bitDepth=" + (videoBitDepth ?: "?") +
            " mpvVideoSupported=" + mpvSupportLabel() + "）")
        showNotice(VideoDecodeSupport.MPV_UNAVAILABLE_HINT, AUDIO_HINT_MS)
    }

    private fun releaseMpv() {
        mpvSurfaceAttached = false
        mpv?.release()
        mpv = null
    }

    /**
     * [fallbackToExoPlayer] 的反方向：ExoPlayer → libmpv，**同一套保位置重建**（停 ExoPlayer、交
     * [startMpvPlayback]，位置由后者作为起播断点带走），不新造第二条通道。
     *
     * 防抖环由两个方向各一次的闸门组成：[mpvRetryFromExoUsed]（本方向）与 [mpvFallbackUsed]（反向），
     * 再叠加"本机已确认 mpv 出不了画面"这一条一票否决。
     *
     * 静默：用户要的是画面，不是引擎名字，所以这里只写日志。
     */
    private fun retryOnMpv(reason: String, codec: String?, positionMs: Long): Boolean {
        val current = resolved ?: return false
        if (released || mpvMode || current.url.isBlank()) return false
        if (!mpvRetakeAllowed()) {
            WbLog.warn(
                TAG,
                "不做 mpv 重试：原因=" + reason +
                    "（fallbackUsed=" + mpvFallbackUsed + " retryUsed=" + mpvRetryFromExoUsed +
                    " mpvSupport=" + mpvSupportLabel() + " enginePref=" + enginePrefLabel() + "）",
            )
            return false
        }
        mpvRetryFromExoUsed = true
        val resumeMs = positionMs.coerceAtLeast(0L)
        // 旧引擎静默停下：两个引擎同时解码会把两条音轨、两个位置叠在一起。
        player.playWhenReady = false
        player.stop()
        if (!startMpvPlayback(current, millisToTicks(resumeMs))) {
            WbLog.warn(TAG, "mpv 重试未开始（起播调用失败）：原因=" + reason + " 位置=" + resumeMs + "ms")
            return false
        }
        if (codec != null) {
            WbLog.warn(TAG, "音轨不可解，切 mpv：codec=" + codec + " position=" + resumeMs + "ms")
        } else {
            WbLog.warn(TAG, "ExoPlayer 侧改用 mpv 重试：原因=" + reason + " 位置=" + resumeMs + "ms")
        }
        return true
    }

    /**
     * ExoPlayer → mpv 这一次回退的闸门（每场播放每方向一次）。
     *
     * 这里**没有**"enginePref=EXOPLAYER 就不许重试"那一条：默认引擎就是 ExoPlayer（见
     * [EngineLadder.REASON_DEFAULT_EXO]），设置里存的串与默认值同串，代码侧分不出"用户显式选了
     * ExoPlayer"和"从没改过设置"。留着它等于把默认安装的 AC3/DTS 音轨与 3xx/4xx 唯一那条回退全禁掉。
     * mpv 只在真失败时被叫一次、整场只有一次（[mpvRetryFromExoUsed]），所以这不是绕过用户的选择。
     */
    private fun mpvRetakeAllowed(): Boolean =
        !released && !mpvMode && !mpvRetryFromExoUsed && !mpvFallbackUsed && mpvVideoSupportedNow() != false

    /** The furthest position either side of the engine swap is sure about, in milliseconds. */
    private fun currentExoPositionMs(): Long =
        maxOf(runCatching { player.currentPosition }.getOrDefault(0L), ui.positionMs).coerceAtLeast(0L)

    /**
     * C 方案（用户已定）：ExoPlayer 报告的音频轨是 AC3/EAC3/DTS/TrueHD/MLP —— 这台设备没有这些解码器 ——
     * 就静默"保位置重建到 mpv"，不弹任何提示，只留一行 `音轨不可解，切 mpv：codec=… position=…ms`。
     */
    private fun onExoTracksChanged(tracks: Tracks) {
        if (released || mpvMode) return
        logAssSubtitleRoute(tracks)
        preferExternalAss(tracks)
        // 外挂字幕是**后到**的那一组：onTracksChanged 会来好几次，每一次都问一遍"期望落上去了吗"。
        // 幂等：已一致就一个调用都不发，所以不会把 preferExternalAss / 用户的选择弹回去。
        alignSubtitle(SUB_REASON_TRACKS)
        // B：先把**被选中**那条音轨的 sampleMimeType 记下来 —— 4003 的音频判定只读这一位
        // （需求：不要拿 message 字符串猜）。没有选中音轨时保留上一次的值。
        selectedAudioMime = selectedAudioMimeOf(tracks) ?: selectedAudioMime
        val codec = unsupportedAudioCodecIn(tracks) ?: return
        retryOnMpv("tracks：audio/" + codec, codec, currentExoPositionMs())
    }

    /**
     * 同一片源内嵌 + 外挂 ASS 并存时，默认选中外挂那一条。
     *
     * 为什么要显式 override：外挂 ASS 的 SELECTION_FLAG_DEFAULT 由 [subtitleConfiguration] 强制，
     * 而内嵌那条的 DEFAULT 位来自 mkv 容器自己的 flag 位（SubtitleConfiguration 根本碰不到它，那是
     * MatroskaExtractor 从 TrackEntry 里读出来的）；两组都带 DEFAULT 之后，DefaultTrackSelector 在
     * 同语言同码率的它们之间没有可依赖的次序。所以按选中的 Format 读 Tracks，一次性 override 到外挂
     * 那组 —— 内嵌那条就此让位。
     *
     * 三个前提下不介入：字幕开关是关的、用户已经"关闭字幕"、或者详情页带过来一个显式选择
     * （[subtitlePick] 非空）。执行也只有一次（[externalAssPreferenceApplied]），播放中用户选轨走
     * [applyTrackOverride]，不会被这条规则覆盖回去。
     */
    private fun preferExternalAss(tracks: Tracks) {
        if (externalAssPreferenceApplied) return
        if (released || mpvMode || !prefs.subtitlesEnabled || subtitlesDisabled) return
        if (subtitlePick != null) return
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        if (textGroups.isEmpty()) return
        val described = textGroups.mapNotNull { group ->
            runCatching { group.getTrackFormat(0) }.getOrNull()?.let { format -> group to format }
        }
        val external = described.filter { (_, format) -> assRouteOf(format).libass }
        if (external.isEmpty()) return
        val embedded = described.firstOrNull { (_, format) -> assRouteOf(format).let { it.ass && !it.external } }
        // Emby 的 default 标记落在 SubtitleConfiguration 的 id 上（= Emby stream index）：有就优先它。
        val target = external.firstOrNull { (group, _) ->
            resolved?.subtitleStreams
                ?.firstOrNull { it.index.toString() == group.mediaTrackGroup.id }?.isDefault == true
        } ?: external.first()
        externalAssPreferenceApplied = true
        val (group, format) = target
        if (!group.isSelected) {
            val override = TrackSelectionOverride(group.mediaTrackGroup, 0)
            // 投递到主线程再改参数：这里本身就在 onTracksChanged 回调里，直接改会重入轨道选择。
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!released && !mpvMode) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(override)
                        .build()
                }
            }
        }
        if (embedded != null) {
            WbLog.warn(
                TAG,
                AssSubtitlePolicy.externalAssPreferredLog(
                    pickedId = format.id,
                    pickedLabel = format.label,
                    embeddedId = embedded.second.id,
                ),
            )
        }
    }

    /** 一条轨道格式的 ASS 路由结论。日志与选轨共用这一个入口，不各判一套。 */
    private fun assRouteOf(format: Format): AssSubtitlePolicy.Route =
        AssSubtitlePolicy.route(
            format.sampleMimeType,
            format.containerMimeType,
            format.codecs,
            MimeTypes.VIDEO_MATROSKA,
            MimeTypes.VIDEO_WEBM,
        )

    /**
     * "字幕命中"那一行：这条字幕到底走 libass 还是 SsaParser、外挂还是内嵌、哪条轨。
     *
     * 判据必须和 [AssSubtitlePipeline.RoutingParserFactory] 用的是同一份（[AssSubtitlePolicy.route]
     * 一个函数同时给出 ass/external 两个位），否则日志会和实际渲染路径各说一套 —— 那种日志比没有更糟。
     *
     * 这里读的是 **onTracksChanged 报出来的 Format**，它和解析工厂拿到的 Format 不是同一个：
     * 外挂字幕解析完之后 media3 会把 sampleMimeType 换成 application/x-media3-cues，把原 MIME
     * 挪进 codecs（DefaultMediaSourceFactory 1.11.1 的 createMediaSource）。旧实现只比对
     * sampleMimeType，于是"已经在 libass 上"的轨被打印成 SsaParser。现在 codecs 也参与判定，
     * 并且把 Format 原样取证打印一次，下一台机器上就能直接看到是哪一位在起作用。
     *
     * 每条选中的文本轨只打一次：onTracksChanged 是高频回调。
     */
    private fun logAssSubtitleRoute(tracks: Tracks) {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT || !group.isSelected) continue
            if (group.length <= 0) return
            val format = runCatching { group.getTrackFormat(0) }.getOrNull() ?: return
            val track = (format.id ?: "-") + "/" + (format.language ?: "-")
            val key = track + "|" + format.sampleMimeType + "|" + format.containerMimeType + "|" + format.codecs
            if (key == loggedAssTrackKey) return
            loggedAssTrackKey = key
            val route = assRouteOf(format)
            // 选中点这一侧同样取一次证：同一个 Format 有两个观察点（解析工厂 / 轨道表），
            // 两行对不上时能立刻判断是"路由判错"还是"选错了轨"。
            WbLog.warn(
                TAG,
                AssSubtitlePolicy.formatLog(
                    id = format.id,
                    sampleMimeType = format.sampleMimeType,
                    containerMimeType = format.containerMimeType,
                    codecs = format.codecs,
                    language = format.language,
                    label = format.label,
                    url = format.id?.let { subtitleUrlById[it] },
                ),
            )
            // 内嵌 ASS 的 libass 与否由"提取器换上了没有"决定，不是路由判据：同一个内嵌轨在
            // AssMatroskaExtractor 上台后由库直接喂 AssHandler，画面就是 libass 的排版。
            val embeddedWired = assPipeline?.embeddedWired == true
            val embeddedToLibass = AssSubtitlePolicy.embeddedLibass(route, format.containerMimeType, embeddedWired)
            val libass = assPipeline?.isEnabled == true && (route.libass || embeddedToLibass)
            WbLog.warn(TAG, AssSubtitlePolicy.hitLog(route, libass = libass, track = track))
            if (route.ass && !route.external) {
                // 只在这两种情况下各说一句：接上了（libass）或真接不上（SsaParser），不留含糊。
                WbLog.warn(
                    TAG,
                    if (embeddedToLibass) AssSubtitlePolicy.embeddedLibassLog(track)
                    else AssSubtitlePolicy.embeddedLog(track),
                )
            }
            return
        }
    }

    /**
     * ExoPlayer 此刻报出来的音频轨里，这台设备解不了的那个 codec（没有就是 null）。
     *
     * 先只看**被选中**的音频组：部分可解时默认音轨已经被 [AudioCapability] 挪到能解的那一条，这时候拿
     * 旁边没被选中的 AC3 去判会立刻把这一场踢回 mpv —— 那样 A3（部分可解仍用 ExoPlayer）就白做了。
     * 一条选中音轨都没有时退回全部音频组：这还是原来那条兜底（选中还没落地的瞬间也算数）。
     */
    private fun unsupportedAudioCodecIn(tracks: Tracks): String? {
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val selected = audio.filter { it.isSelected && it.length > 0 }
        for (group in selected.ifEmpty { audio }) {
            for (index in 0 until group.length) {
                val format = runCatching { group.getTrackFormat(index) }.getOrNull() ?: continue
                unsupportedAudioCodec(format.sampleMimeType.orEmpty())?.let { return it }
            }
        }
        return null
    }

    /**
     * 被选中那条音频轨的 sampleMimeType（null = 这一刻还没有选中的音频轨）。4003 那条回退的音频判据。
     *
     * 只认 [Tracks.Group.isSelected]：没被选中的轨本来就不会出声，拿它的编码去判断"这次失败是不是音频"
     * 只会把视频解码失败也算成音频。
     */
    private fun selectedAudioMimeOf(tracks: Tracks): String? {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected || group.length <= 0) continue
            val format = runCatching { group.getTrackFormat(0) }.getOrNull() ?: continue
            format.sampleMimeType?.let { mime -> if (mime.isNotBlank()) return mime }
        }
        return null
    }

    /**
     * Emby 的 codec 名或 media3 的 MIME（`audio/ac3`、`audio/vnd.dts.hd`…）→ **本机真的解不了**的
     * codec 名（null = 有解码路径）。
     *
     * "解不了"的口径必须包含 FFmpeg 音频扩展：这个函数的三个调用点都是"要不要把这一场送去 mpv"
     * （tracks 一到就回退、界面提示、日志标签）。扩展能软解却仍在这里报"设备不解"，F1 的 E-AC3 会在
     * [onExoTracksChanged] 里被立刻踢回 mpv —— 那正是本单要消除的那条路径。
     */
    private fun unsupportedAudioCodec(raw: String): String? {
        val value = raw.substringAfterLast('/').trim().lowercase()
        val codec = when {
            value.startsWith("ac3") -> "ac3"
            value.startsWith("eac3") -> "eac3"
            value.startsWith("vnd.dts") || value.startsWith("dts") || value == "dca" -> "dts"
            value == "truehd" -> "truehd"
            value == "mlp" || value.startsWith("mlp.") -> "mlp"
            else -> null
        } ?: return null
        return if (FfmpegAudioExtension.supports(codec, ffmpegStatus.available)) null else codec
    }

    /** 当前片源默认音轨的 codec，且只有它属于"设备解不了"那一族时才返回。 */
    private fun unsupportedAudioCodecOfCurrentItem(): String? {
        val streams = resolved?.audioStreams.orEmpty()
        val stream = streams.firstOrNull { it.isDefault } ?: streams.firstOrNull() ?: return null
        return unsupportedAudioCodec(stream.codec.orEmpty())
    }

    private fun effectiveDurationMs(): Long {
        if (mpvMode) {
            val fromMpv = secondsToMillis(mpv?.durationSeconds ?: 0.0)
            if (fromMpv > 0L) return fromMpv
        }
        val fromPlayer = playerInstance?.duration ?: C.TIME_UNSET
        if (fromPlayer != C.TIME_UNSET && fromPlayer > 0L) return fromPlayer
        val fromItem = currentItem?.runTimeTicks ?: 0L
        return if (fromItem > 0L) fromItem.ticksToMillis() else 0L
    }

    // ---------------------------------------------------------------- errors

    private fun handlePlaybackError(error: PlaybackException) {
        if (released) return
        val current = resolved
        val httpCode = httpResponseCodeOf(error)
        WbLog.warn(
            TAG,
            "播放出错：" + error.errorCodeName + " http=" + (httpCode?.toString() ?: "-") +
                " itemId=" + itemId + " mediaSourceId=" + current?.mediaSourceId +
                " playSessionId=" + current?.playSessionId +
                " url=" + redactedUrl(current?.url.orEmpty()),
            error,
        )
        // 4xx 的响应体 ExoPlayer / libmpv 都不给：再问一次（3s 上限、只取前 200 字符），
        // 把 Emby 的拒绝原因打进 logcat。每次装载只探一次。
        if (httpCode != null && httpCode in 400..499) {
            probeMediaRejection(current?.url.orEmpty(), httpCode)
        }
        // A6：三处同源的诊断（面板 / 剪贴板 / 这一行 logcat）。
        val diagnostics = buildDiagnostics(error, httpCode)
        lastDiagnostics = diagnostics
        WbLog.warn(TAG, PlayerDiagnostics.logLine(diagnostics))
        // A4：libass 参与的这一场失败了一次 —— 记一次连败。
        noteAssFailure("error=" + error.errorCodeName)
        // 403 先走自愈（重建播放源，一次），不走"换引擎/换片源"那几条：被服务器拒绝的不是解码器，
        // 也不是片源版本，而是这一份**过期的凭据/地址**。取证行由播放 HTTP 栈的拦截器打（那才是
        // 真正发出请求的地方），这里只负责决定"还能不能再试一次"。
        when (recovery403.onFailure(httpCode)) {
            Playback403Recovery.Action.HEAL -> {
                WbLog.warn(TAG, Playback403Recovery.healLog(current?.mediaSourceId, current?.playSessionId))
                ui = ui.copy(buffering = false)
                scope.launch { healAfter403() }
                return
            }

            Playback403Recovery.Action.GIVE_UP -> {
                WbLog.warn(TAG, Playback403Recovery.GIVE_UP_LOG)
                logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
                ui = ui.copy(
                    buffering = false,
                    loading = false,
                    playing = false,
                    error = Playback403Recovery.GIVE_UP_TEXT,
                )
                return
            }

            Playback403Recovery.Action.NONE -> Unit
        }
        // 断流这条路：IO 族错误（2000/2001/2002）先取证一行，再决定要不要"按当前位置重连一次"。
        // 它排在 403 之后（403 有自己的自愈，且不是 IO 码）、引擎兜底之前（换引擎救不了被掐掉的连接，
        // 用户也定了引擎粘性）。< 60s 的 IO 错误在这里是 NONE：那属于起播问题，交给下面既有的兜底。
        val playedMs = playedSinceFirstFrameMs()
        if (PlaybackIoRecovery.isIoErrorCode(error.errorCode)) logIoFailure(error)
        when (recoveryIo.onFailure(error.errorCode, playedMs)) {
            PlaybackIoRecovery.Action.RECONNECT -> {
                WbLog.warn(TAG, PlaybackIoRecovery.reconnectLog(playedMs, ui.positionMs, engineLabel()))
                ui = ui.copy(buffering = false)
                scope.launch { rebuildAfterIoBreak() }
                return
            }

            PlaybackIoRecovery.Action.GIVE_UP -> {
                WbLog.warn(TAG, PlaybackIoRecovery.giveUpLog())
                logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
                ui = ui.copy(
                    buffering = false,
                    loading = false,
                    playing = false,
                    error = PlaybackIoRecovery.GIVE_UP_TEXT,
                )
                return
            }

            PlaybackIoRecovery.Action.NONE -> Unit
        }
        // 先问 mpv（反方向回退）：拿不到流（3xx/4xx）和解不出来（DECODING_*，含音频 codec 不可解）
        // 这两类错误在 libmpv 上还有救。换不换得成由 [retryOnMpv] 的闸门决定，没换成就照旧往下走
        // 直连/转码那条既有回退，所以这里只是一次机会，不是一条新路。
        if (maybeRetryOnMpv(error)) return
        val source = playbackInfo?.mediaSources?.firstOrNull()
        val transcodeUrl = source?.transcodingUrl
        val directUrl = source?.directStreamUrl
        // A server may hand out an HLS manifest it then refuses to serve segments for (Emby policies
        // can forbid transcoding). Falling back to the direct stream keeps playback alive.
        val canDirectFallback = current != null &&
            current.playMethod == PlaybackResolver.METHOD_TRANSCODE &&
            !directFallbackUsed &&
            !directUrl.isNullOrBlank()
        if (canDirectFallback) {
            directFallbackUsed = true
            ui = ui.copy(buffering = false)
            scope.launch { switchToDirect() }
            return
        }
        val canFallback = current != null &&
            current.playMethod == PlaybackResolver.METHOD_DIRECT &&
            !transcodeFallbackUsed &&
            !transcodeUrl.isNullOrBlank()
        if (canFallback) {
            transcodeFallbackUsed = true
            ui = ui.copy(buffering = false)
            scope.launch { switchToTranscode() }
        } else {
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(
                buffering = false,
                loading = false,
                playing = false,
                error = describePlaybackFailure(error),
            )
        }
    }

    /**
     * ExoPlayer 报的错误里有两类"在 mpv 上还有救"，命中就尝试一次保位置重建（[retryOnMpv]）：
     *  - [PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS]：3xx/4xx，ExoPlayer 的 OkHttp 栈按自己的
     *    规则放弃了（重定向跨协议、鉴权 403 之类），ffmpeg 那边未必同样处理不了；
     *  - `ERROR_CODE_DECODING_*`：解不出来。音频族（AC3/EAC3/DTS/TrueHD/MLP）用片源的 codec 记日志，
     *    这也是"音轨不可解自动切 mpv"在 ExoPlayer 报错口上的触发点。
     *
     * 音频解码失败（4003）的判定走 [AudioFallback]：音频与否只读 Tracks 里**被选中**那条音轨的
     * sampleMimeType（[selectedAudioMime]），不看 message 字符串；切过去之前先过"每场一次 / 已是 mpv
     * 就不重试"这两道闸门，再打一行 `音频回退：4003 → mpv 位置=… 编码=…`。
     */
    private fun maybeRetryOnMpv(error: PlaybackException): Boolean {
        val code = error.errorCode
        val decoding = code in DECODING_ERROR_CODES
        // A7：解码类（原有行为）+ 需求列的 5 个 IO/容器错误码才值得换 mpv；2003 明确排除（换解码器救不了）。
        if (!decoding && !EngineErrorPolicy.shouldSwitchToMpv(code)) {
            if (code in EngineErrorPolicy.EXCLUDED_CODES) {
                WbLog.warn(TAG, "不切 mpv：error=" + error.errorCodeName + "（内容类型错误，换解码器救不了）")
            }
            return false
        }
        if (mpvBlockedByCrash) {
            WbLog.warn(TAG, "不切 mpv：崩溃守卫生效中（上次原生崩溃发生在播放中）")
            return false
        }
        // A7 熔断：同一 item 连败 2 次或 30 分钟内失败过 → 不再切，直接把错误交给界面。
        if (!circuitBreaker.allowSwitch(itemId)) {
            WbLog.warn(
                TAG,
                "不切 mpv：熔断中（error=" + error.errorCodeName + " " + circuitBreaker.line(itemId) + "）",
            )
            return false
        }
        // B：音频解码失败（4003）单独判一次 —— 音频与否只读 Tracks 里被选中音轨的 sampleMimeType，
        // 不看 message 字符串。已经是 mpv、或本场已经自动重试过一次，就**不再重试**，交给下面的诊断提示。
        val audio = AudioFallback.plan(
            errorCode = code,
            selectedAudioMime = selectedAudioMime,
            mpvMode = mpvMode,
            retryUsed = mpvRetryFromExoUsed,
        )
        if (audio != null && !audio.retry) {
            WbLog.warn(
                TAG,
                "音频回退：不重试（" + audio.skipReason + "）error=" + code + " 编码=" + audio.codec +
                    "，走现有诊断提示",
            )
            return false
        }
        val positionMs = currentExoPositionMs()
        val codec = audio?.codec ?: if (decoding) unsupportedAudioCodecOfCurrentItem() else null
        // 解码兜底（[HardwareDecodeFallback]）：`DecoderInitializationException` 是"本机根本没有这个
        // 解码器"的最直接证据 —— 10-bit H.264 正是这一类（AVC 硬解只到 High 8-bit）。
        // 闸门复用既有的一次性闸门（[StallSelfHeal]：每场一次 + 失败熔断），不新造第二套。
        val hardwareFallback = HardwareDecodeFallback.reason(
            decoderInitFailed = code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            firstFrameElapsedMs = null,
        )
        if (hardwareFallback != null) {
            if (!stallSelfHeal.shouldAttemptImmediately()) {
                WbLog.warn(
                    TAG,
                    HardwareDecodeFallback.PREFIX + "不再尝试（" + stallSelfHeal.statusText() + "）：" + hardwareFallback,
                )
                return false
            }
            // 换到 mpv 必须用软件解码：再试一次硬件只是把同样的等待再交一遍。
            forceMpvSoftwareDecode = true
            WbLog.warn(TAG, HardwareDecodeFallback.line(hardwareFallback))
        }
        val switched = retryOnMpv(
            "error=" + error.errorCodeName + "（http=" + (httpResponseCodeOf(error)?.toString() ?: "-") + "）",
            codec,
            positionMs,
        )
        if (hardwareFallback != null) {
            if (switched) stallSelfHeal.onSwitchSucceeded() else stallSelfHeal.onSwitchFailed()
        }
        // 切过去才算一次尝试：成不成由后面 mpv 的 ready / fallback 分别记账（成功清零、失败累加）。
        if (switched) {
            circuitBreaker.recordFailure(itemId)
            // B：需求点名的这一行，只在真的切过去之后打 —— 没切成就只留上面那条"不重试"或闸门日志。
            if (audio != null) WbLog.warn(TAG, AudioFallback.logLine(code, positionMs, audio.codec))
            // 反方向的兜底：解码失败（含音轨解不了）→ mpv。同样是"换引擎"，同样要一句界面提示。
            if (decoding) {
                WbLog.warn(TAG, EngineStickiness.exoFallbackLine("error=" + error.errorCodeName))
                notifyEngineSwitch(EngineStickiness.EXO_FALLBACK_NOTICE, "ExoPlayer 无法解码（error=" + error.errorCodeName + "）")
            }
        }
        return switched
    }

    /**
     * "播放IO错误"那一行（需求逐字给的结构，tag=Player）。只在 IO 族错误（2000/2001/2002）时打。
     *
     * 为什么要有它：ERROR_CODE_IO_UNSPECIFIED 本身不说明任何事 —— read timeout、连接被 reset、流被
     * 截断、TLS 握手中断全都报成同一个码。要把它和"服务器拒绝""格式不对"分开，必须同时看到**最内层
     * 异常类名 + message**（socket/SSL 层真正的那句话）和**这次请求读了几个字节**（读到几 MB 才断 =
     * 链路中途被掐；一个字节都没有 = 根本没连上/Range 被拒）。已读字节与 Range 来自装载错误策略
     * （[loadErrorPolicy]），读不到就写"未知"，绝不填 0。
     */
    private fun logIoFailure(error: PlaybackException) {
        val evidence = loadErrorPolicy.lastEvidence
        WbLog.warn(
            TAG,
            PlaybackIoRecovery.ioErrorLog(
                cause = PlaybackIoRecovery.rootCauseName(error),
                message = PlaybackIoRecovery.rootCauseMessage(error),
                positionMs = ui.positionMs,
                bufferedAheadMs = bufferedAheadMsOrNull(),
                bytesRead = evidence?.bytesRead,
                range = evidence?.range,
                engine = engineLabel(),
            ),
        )
    }

    /** 诊断行里的引擎短写：与 [EngineStickiness.engineLabel] 同一套口径（exo / mpv）。 */
    private fun engineLabel(): String = EngineStickiness.engineLabel(mpvMode)

    /**
     * 这一场**真正播了多久**（毫秒）：首帧之后的墙钟时间，不是播放位置。
     *
     * 用墙钟而不是位置，是因为接着上次进度看时位置可能一上来就是 1800s，而实际只播了 3 秒 ——
     * 断流门槛（[PlaybackIoRecovery.MIN_PLAYED_MS]）问的是"是不是播了一会儿才断"。0 = 还没出过首帧。
     */
    private fun playedSinceFirstFrameMs(): Long {
        if (engineReadyAt <= 0L) return 0L
        return (SystemClock.elapsedRealtime() - engineReadyAt).coerceAtLeast(0L)
    }

    /** 前方缓冲（buffered - position）；null = 这一拍读不到（mpv 没有 bufferedPosition）。 */
    private fun bufferedAheadMsOrNull(): Long? {
        if (mpvMode) return null
        val buffered = runCatching { playerInstance?.bufferedPosition ?: C.TIME_UNSET }.getOrDefault(C.TIME_UNSET)
        if (buffered == C.TIME_UNSET || buffered <= 0L) return null
        return (buffered - ui.positionMs).coerceAtLeast(0L)
    }

    /** Media3 把 HTTP 状态码藏在 cause 链里的 [HttpDataSource.HttpDataSourceException] 上。 */
    private fun httpResponseCodeOf(error: PlaybackException): Int? {
        var cause: Throwable? = error
        while (cause != null) {
            val link = cause
            if (link is HttpDataSource.InvalidResponseCodeException) {
                if (link.responseCode > 0) return link.responseCode
            }
            cause = link.cause
        }
        return null
    }

    /** 失败路径的一次性诊断：把 4xx 的响应体前 200 字符打进 logcat。绝不参与播放。 */
    private fun probeMediaRejection(url: String, httpCode: Int) {
        if (mediaRejectionProbed || url.isBlank()) return
        mediaRejectionProbed = true
        scope.launch(Dispatchers.IO) {
            val detail = MediaErrorProbe.describe(url)
            WbLog.warn(
                TAG,
                "媒体请求被拒绝：http=" + httpCode + " url=" + redactedUrl(url) + " " + detail,
            )
        }
    }

    /**
     * 403 的一次性自愈（判定在 [Playback403Recovery]）：把这一场的 PlaybackInfo / 拼好的地址**作废**，
     * 用当前会话 token 重新要一次 PlaybackInfo（带 mediaSourceId），再从**当前播放位置**重新 prepare。
     *
     * 为什么这样就够了：播放地址是 load 时按当时的 token 拼好并缓存的，静默重登换 token 之后它就是
     * 过期凭据 —— 重取一次 + 重拼一次，地址里的 api_key 与请求头的 token 就都回到当前 token（两者
     * 的互斥由 [PlaybackHttp] 的拦截器保证）。这不是权限问题的解法，权限问题会在第二次 403 时停下。
     *
     * 落地实现在 [rebuildPlaybackSource]（断流重连走的是同一条，只是日志与文案不同）：403 的语义
     * 一个字都没变，只有"这个理由对应的日志/文案"被提成参数。
     */
    private suspend fun healAfter403() = rebuildPlaybackSource(
        healedLine = Playback403Recovery::healedLog,
        failLogHead = "播放403：自愈未能完成（",
        failText = Playback403Recovery.GIVE_UP_TEXT,
    )

    /** 断流之后的重连：同一套重建路径，日志与用户文案换成 IO 那一套。 */
    private suspend fun rebuildAfterIoBreak() = rebuildPlaybackSource(
        healedLine = PlaybackIoRecovery::reconnectedLog,
        failLogHead = PlaybackIoRecovery.FAIL_LOG_HEAD,
        failText = PlaybackIoRecovery.GIVE_UP_TEXT,
    )

    /**
     * 「清掉这一场的快照 → 用当前 token 重取 PlaybackInfo → 重建播放源 → 按当前位置 prepare」的
     * **唯一实现**：403 自愈与断流重连只是理由不同，需要做的事一模一样，所以不许有第二套。
     *
     * @param healedLine 重连成功那一行（mediaSourceId + 位置）
     * @param failLogHead 重连没做成时的日志前缀（后面接异常 message 与右括号）
     * @param failText 重连没做成时给用户的那句话
     */
    private suspend fun rebuildPlaybackSource(
        healedLine: (String?, Long) -> String,
        failLogHead: String,
        failText: String,
    ) {
        try {
            val session = sessionStore.session.value
                ?: throw EmbyException("登录信息已失效，请重新登录")
            // 单凭据：这一场之后取 token 都从当前会话读，不沿用 load 时那份快照。
            requestToken = session.token
            apiBase = session.apiBase
            val playing = resolved
            val wantedSourceId = playing?.mediaSourceId?.takeIf { it.isNotBlank() }
            val resumeFromTicks = millisToTicks(ui.positionMs.coerceAtLeast(0L))
            // ① 清掉这一场的两份快照（PlaybackInfo 响应 + 由它拼出来的 URL）。仓库层的 PlaybackInfo 从不
            //    进 ResponseCache，并发闸门也只在"同键请求正在飞"时复用，所以丢掉播放器这两份就是干净重取。
            playbackInfo = null
            // ② 重新要一次播放信息（带 mediaSourceId：转码/直连重封装的地址是服务器按版本生成的）。
            val info = withTimeoutOrNull(PLAYBACK_INFO_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { repository.playbackInfo(itemId, wantedSourceId) }
            } ?: throw EmbyException("播放信息获取超时，请稍后重试")
            // ③ 重建播放源：选回**正在播的那一版**（换回默认版本等于换了个片源，不是自愈）。
            val pickedInfo = info.withPickedSourceFirst(pickMediaSource(wantedSourceId, info.mediaSources))
            val playback = PlaybackResolver.resolve(
                session.apiBase,
                session.token,
                itemId,
                pickedInfo,
                BitrateTier.resolvePrefs(prefs),
            )
            // ④ 同一场、同一位置重试一次：旧 PlaySessionId 先关，服务器上不留僵尸会话。
            closePreviousSession(SessionSwitchReason.SOURCE)
            playbackInfo = pickedInfo
            resolved = playback
            PlaybackHttp.beginPlayback(
                playSessionId = playback.playSessionId,
                mediaSourceId = playback.mediaSourceId,
                apiBase = session.apiBase,
            )
            mediaRejectionProbed = false
            pendingResumeTicks = resumeFromTicks
            resumeApplied = resumeFromTicks <= 0L
            WbLog.warn(TAG, healedLine(playback.mediaSourceId, resumeFromTicks.ticksToMillis()))
            if (mpvMode) {
                startMpvPlayback(playback, resumeFromTicks)
                return
            }
            player.setMediaItem(mediaItemFor(playback), resumeFromTicks.ticksToMillis().coerceAtLeast(0L))
            applySubtitlePreference()
            prepareRequestedAt = SystemClock.elapsedRealtime()
            player.prepare()
            player.playWhenReady = true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // 重建本身没做成（网络/超时）：这已经用掉了本场唯一的一次机会，如实说出来。
            WbLog.warn(TAG, failLogHead + (t.message ?: t.javaClass.simpleName) + "）")
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(
                buffering = false,
                loading = false,
                playing = false,
                error = failText,
            )
        }
    }

    private suspend fun switchToTranscode() {
        try {
            val session = sessionStore.session.value
                ?: throw EmbyException("登录信息已失效，请重新登录")
            val info = playbackInfo ?: throw EmbyException("播放信息缺失")
            val resumeFromTicks = millisToTicks(ui.positionMs.coerceAtLeast(0L))
            val playback = PlaybackResolver.resolve(
                session.apiBase,
                session.token,
                itemId,
                info,
                BitrateTier.resolvePrefs(prefs).copy(forceTranscode = true),
            )
            if (playback.playMethod != PlaybackResolver.METHOD_TRANSCODE) {
                throw EmbyException("服务器没有提供转码地址")
            }
            // 换片源 = 另一场：旧的 PlaySessionId 必须先关，否则服务器上又多一条。
            closePreviousSession(SessionSwitchReason.SOURCE)
            resolved = playback
            pendingResumeTicks = resumeFromTicks
            resumeApplied = resumeFromTicks <= 0L
            WbLog.warn(TAG, "切换转码重试：url=" + redactedUrl(playback.url))
            player.setMediaItem(mediaItemFor(playback))
            applySubtitlePreference()
            prepareRequestedAt = SystemClock.elapsedRealtime()
            player.prepare()
            player.playWhenReady = true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            WbLog.warn(TAG, "切换转码失败", t)
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(
                buffering = false,
                loading = false,
                playing = false,
                notice = null,
                error = "转码播放也没能成功，请稍后重试",
            )
        }
    }

    private suspend fun switchToDirect() {
        try {
            val session = sessionStore.session.value
                ?: throw EmbyException("登录信息已失效，请重新登录")
            val info = playbackInfo ?: throw EmbyException("播放信息缺失")
            val resumeFromTicks = millisToTicks(ui.positionMs.coerceAtLeast(0L))
            val playback = PlaybackResolver.resolve(
                session.apiBase,
                session.token,
                itemId,
                info,
                BitrateTier.resolvePrefs(prefs).copy(forceTranscode = false, maxBitrateKbps = 0),
            )
            if (playback.playMethod != PlaybackResolver.METHOD_DIRECT && playback.isHls) {
                throw EmbyException("服务器没有提供可直连的地址")
            }
            closePreviousSession(SessionSwitchReason.SOURCE)
            resolved = playback
            pendingResumeTicks = resumeFromTicks
            resumeApplied = resumeFromTicks <= 0L
            WbLog.warn(TAG, "回退直连播放：url=" + redactedUrl(playback.url))
            player.setMediaItem(mediaItemFor(playback))
            applySubtitlePreference()
            prepareRequestedAt = SystemClock.elapsedRealtime()
            player.prepare()
            player.playWhenReady = true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            WbLog.warn(TAG, "回退直连失败", t)
            logLoadingCleared(LoadingLayerTrace.WHY_FAILURE)
            ui = ui.copy(
                buffering = false,
                loading = false,
                playing = false,
                notice = null,
                error = "服务器不允许转码，直连也失败了，请稍后重试",
            )
        }
    }

    // ---------------------------------------------------------------- reporting

    private fun positionTicksNow(): Long =
        if (mpvMode) {
            millisToTicks(secondsToMillis(mpv?.positionSeconds ?: 0.0))
        } else {
            millisToTicks(playerInstance?.currentPosition?.coerceAtLeast(0L) ?: 0L)
        }

    private fun isPausedNow(): Boolean =
        if (mpvMode) (mpv?.paused ?: true) else playerInstance?.isPlaying != true

    /**
     * A3：三个上报入口共用的四个新字段 —— 全部取"当下真的在跑"的值，不缓存。
     *
     * 倍速看长按的临时态，片长看当前 item，队列看剧集邻居，PlayedToCompletion 看是否已到片尾。
     * 换算规则全在 [PlaybackReport] 里（那里有单测，见 PlayerReportParamsTest）。
     */
    private fun reportParams(positionTicks: Long, ended: Boolean = ui.ended): ReportParams = PlaybackReport.params(
        temporarySpeed = temporarySpeed,
        rememberedPermille = prefs.playbackSpeedPermille,
        itemType = currentItem?.type,
        itemTicks = currentItem?.runTimeTicks,
        nextEpisodeId = nextEpisodeId(),
        positionTicks = positionTicks,
        ended = ended,
    )

    /**
     * 剧集下一集 id：优先剧集列表里的邻居（顶部「下一集」按钮用的是同一个函数），
     * 剧集列表还没回来 / 请求失败时退回 ended 时 nextUp 解析出的那一集；电影两者都是 null。
     */
    private fun nextEpisodeId(): String? = episodeNeighbour(1)?.id ?: pendingNextUp?.id

    private fun startReportingIfNeeded() {
        val current = resolved ?: return
        // 快照必须在字段被下一场覆盖之前取：Stop 靠它，心跳也靠它。
        val target = ReportTarget(
            itemId = itemId,
            playSessionId = current.playSessionId,
            playMethod = current.playMethod,
            mediaSourceId = current.mediaSourceId,
        )
        if (!reports.start(target)) return
        progressJob?.cancel()
        progressJob = scope.launch { progressHeartbeat(target) }
    }

    /** 真正的 Start 发包（[ReportLifecycle] 的回调）。 */
    private fun reportStartedNow(target: ReportTarget) {
        val ticks = positionTicksNow()
        val params = reportParams(ticks)
        reporter.start(
            target.itemId,
            target.playSessionId,
            ticks,
            target.playMethod,
            target.mediaSourceId,
            params.playbackRate,
            params.runTimeTicks,
        )
    }

    /** 真正的 Stop 发包（[ReportLifecycle] 的回调）：用快照，不用"此刻的" itemId/resolved。 */
    private fun reportStoppedNow(target: ReportTarget, playedToCompletion: Boolean) {
        progressJob?.cancel()
        val ticks = positionTicksNow()
        val params = reportParams(ticks, playedToCompletion)
        reporter.stop(
            target.itemId,
            target.playSessionId,
            ticks,
            target.playMethod,
            target.mediaSourceId,
            params.playbackRate,
            params.runTimeTicks,
            playedToCompletion,
        )
    }

    /**
     * 切场收尾：进新一场之前先把**上一场**关掉（旧 itemId + 旧 PlaySessionId 快照）。
     *
     * 没有这一步，切集 / 自动连播 / 换片源 / 重试四条路都会在服务器上留下一条没关的会话：
     * 追一季 = N 条僵尸会话，用户下一次播放就被判"播放设备太多"（423）。
     *
     * Stop 走的是"发出去就不管"的上报通道，失败不影响新一场；同一场只发一次（[ReportLifecycle] 守卫）。
     */
    private fun closePreviousSession(reason: SessionSwitchReason) {
        val closed = reports.switchTo(reason, playedToCompletion = ui.ended) ?: return
        WbLog.warn(TAG, sessionTeardownLog(reason, closed))
    }

    /**
     * 进度心跳：终态（已结束 / 已出错）与 423/429 都直接退出，暂停只降频。
     *
     * 判据在 [ProgressHeartbeat]（有单测）。旧实现少了 error/ended 两条，一条死会话会被 10s 一条
     * TimeUpdate 永远续命 —— 服务器永远不会判它超时。
     */
    private suspend fun progressHeartbeat(target: ReportTarget) {
        while (!released && reports.started && !reports.stopReported) {
            val beat = ProgressHeartbeat.decide(ended = ui.ended, error = ui.error, paused = isPausedNow())
            if (beat is Heartbeat.Stopped) {
                WbLog.warn(TAG, ProgressHeartbeat.stopLog(beat.reason))
                break
            }
            delay((beat as Heartbeat.Tick).intervalMs)
            if (released || reports.stopReported) break
            // 这一拍睡下去之后才变成终态的，也别再发一条。
            val afterSleep = ProgressHeartbeat.decide(ended = ui.ended, error = ui.error, paused = isPausedNow())
            if (afterSleep is Heartbeat.Stopped) {
                WbLog.warn(TAG, ProgressHeartbeat.stopLog(afterSleep.reason))
                break
            }
            val ticks = positionTicksNow()
            val params = reportParams(ticks)
            val paused = isPausedNow()
            reporter.progress(
                target.itemId,
                target.playSessionId,
                ticks,
                paused,
                target.playMethod,
                target.mediaSourceId,
                params.playbackRate,
                params.runTimeTicks,
                params.nextEpisodeIds,
            )
            WbLog.warn(TAG, "进度上报：位置=" + seconds(ticks.ticksToMillis() / 1000.0) + " 暂停=" + paused)
            // 423/429：服务器已经明确说"这台设备不许再有一条会话"，继续每 10s 重试等于把自己再封一次。
            val blocked = reporter.blockedReason
            if (blocked != null) {
                WbLog.warn(TAG, ProgressHeartbeat.stopLog(ProgressHeartbeat.REASON_BLOCKED))
                break
            }
        }
    }

    private fun reportPausedNow() {
        val target = reports.target ?: return
        if (!reports.started || reports.stopReported) return
        val ticks = positionTicksNow()
        val params = reportParams(ticks)
        reporter.progress(
            target.itemId,
            target.playSessionId,
            ticks,
            true,
            target.playMethod,
            target.mediaSourceId,
            params.playbackRate,
            params.runTimeTicks,
            params.nextEpisodeIds,
        )
    }

    /** 收尾当下这一场（退出 / 切后台 / 释放）。与 [reports] 的 Start 一一对应，重复调用不再发。 */
    private fun reportStopNow() {
        // ui.ended = 看到片尾：Stop 的 PlayedToCompletion 要如实上报。
        reports.stop(playedToCompletion = ui.ended)
    }

    private fun startTicker() {
        tickerJob = scope.launch {
            while (!released) {
                // 无条件采样：顶栏那个速度徽标要"一直有值"，所以正常播放时也照常读引擎计数器——
                // 播放中计数器照样在涨（mpv 预读、ExoPlayer 填缓冲），只是涨得比首播慢。
                sampleLoadSpeed()
                if (mpvMode) {
                    val backend = mpv
                    if (backend != null && !ui.ended) {
                        // 原生属性由 MpvPlayer 自己在 mpv-native 线程上轮询（每次 6 次 JNI 读），
                        // 这里只读它发布的 @Volatile 快照——主线程上不再有任何 JNI。
                        val position = secondsToMillis(backend.positionSeconds)
                        val fromBackend = secondsToMillis(backend.durationSeconds)
                        val duration = if (fromBackend > 0L) fromBackend else ui.durationMs
                        val playing = !backend.paused
                        // mpv 没有 `bufferedPosition`：`demuxer-cache-time` 就是"缓存末尾的**绝对**媒体时间"，
                        // 也就是 bufferedPosition 的等价物 —— **不要再加 position**。
                        // 旧写法 position + cacheMs 把绝对时间当成了"前方还差多久"，进度条上的已缓存段
                        // 因此比真实缓冲长出一大截（越往后播越离谱）。
                        val cacheMs = secondsToMillis(backend.cacheSeconds)
                        val buffered = if (cacheMs > 0L) {
                            val end = if (duration > 0L) cacheMs.coerceAtMost(duration) else cacheMs
                            end.coerceAtLeast(position)
                        } else {
                            ui.bufferedMs
                        }
                        if (position != ui.positionMs || duration != ui.durationMs ||
                            playing != ui.playing || backend.buffering != ui.buffering ||
                            buffered != ui.bufferedMs || backend.buffering != ui.stalled
                        ) {
                            ui = ui.copy(
                                positionMs = position,
                                durationMs = duration,
                                playing = playing,
                                buffering = backend.buffering && !ui.loading,
                                // mpv 的 buffering 字段本身镜像的就是 paused-for-cache 属性
                                // （MpvPlayer 同时在 syncFromPlayer 和属性回调里维护它）。
                                stalled = backend.buffering,
                                bufferedMs = buffered,
                            )
                        }
                        logBufferedProgress("mpv", position, buffered, duration)
                        // 加载层的幂等收敛：与"首帧一次"的事件解耦，画面成立 + 位置前进 + 非暂停
                        // 就一定收（[LoadingConvergence] 里有为什么需要第二条路径的完整说明）。
                        convergeLoadingLayer(
                            pictureVisible = backend.pictureVisible || mpvFrameSeen,
                            positionSeconds = backend.positionSeconds,
                            paused = backend.paused,
                        )
                        hideLoadingOnAudioFirst(backend)
                        // B4：片头/片尾跳过（打点与章节兜底同一套判定，见 IntroOutroSkip）。
                        evaluateSkip(position)
                    }
                } else {
                    val active = playerInstance
                    if (active != null && active.playbackState != Player.STATE_IDLE && !ui.ended) {
                        val position = active.currentPosition.coerceAtLeast(0L)
                        val duration = effectiveDurationMs()
                        val buffered = active.bufferedPosition.coerceAtLeast(0L)
                        if (position != ui.positionMs || duration != ui.durationMs || buffered != ui.bufferedMs) {
                            ui = ui.copy(positionMs = position, durationMs = duration, bufferedMs = buffered)
                        }
                        logBufferedProgress("exo", position, buffered, duration)
                        // ExoPlayer 这一侧同样的第二条收敛：READY + 位置前进 + 正在播就收加载层。
                        // onReady（STATE_READY 那一次回调）之外，缓冲后的复位也走这一条。
                        convergeLoadingLayer(
                            pictureVisible = active.playbackState == Player.STATE_READY,
                            positionSeconds = position / 1000.0,
                            paused = !active.isPlaying,
                        )
                        // 机制 B 的 ExoPlayer 侧：与 mpv 那条同一套判据（[AudioFirstPolicy]）。
                        hideLoadingOnExoAudioFirst(active)
                        // 运行期兜底：首帧超时 / 丢帧率高而缓冲充足 → 换一次 mpv 软件解码（[HardwareDecodeFallback]）。
                        evaluateExoHardwareFallback(active)
                        evaluateSkip(position)
                    }
                }
                // 本单的三条取证都挂在这一拍上（都是纯状态机调用，最坏情况一次属性读都没有）：
                //  - 加载层那句"缓冲 x.x s / N s"（只在起播期间更新）；
                //  - 起播时间线（一次播放一行）；
                //  - 稳态卡顿（前 60 秒 5s / 之后 30s 一行）与它的归因、自愈闸门。
                updateBufferAhead()
                maybeLogStartupTimeline()
                sampleStallTelemetry()
                // 起播阶段把 tick 加密到 200ms：速度采样周期跟着一起加密，第一份"x.x MB/s"才来得及
                // 在起播的这几百毫秒里出现；稳定后回到 300ms 的时钟刷新。
                delay(if (startupSampling()) LOAD_SPEED_SAMPLE_STARTUP_MS else TICK_MS)
            }
        }
    }


    // ------------------------------------------------ 起播时间线 / 稳态卡顿 / 卡顿自愈（本单新增）

    /** 新的一场播放：时间线、稳态统计与自愈闸门全部归零（引擎/片源都换了，旧证据没有意义）。 */
    private fun resetStartupForensics() {
        playbackInfoAt = 0L
        engineStartAt = 0L
        engineReadyAt = 0L
        exoRenderedFirstAt = 0L
        exoAudioFirstAt = 0L
        exoDecoderName = null
        exoDroppedFrames = null
        exoDecodedFrames = null
        exoAudioUnderruns = null
        exoStartPositionMs = 0L
        startupTimelineLogged = false
        stallStartedAt = 0L
        stallLoggedAt = 0L
        lastStallVerdict = null
        stallSelfHeal.reset()
        // 本单的解码判定与运行期兜底标记：新的一场播放从零开始（片源换了，旧的 profile/位深不作数）。
        videoSoftwareRequired = false
        videoProfile = null
        videoBitDepth = null
        forceMpvSoftwareDecode = false
    }

    /** 就绪那一刻开始计时：第一行卡顿日志立刻落地（前 60 秒每 5 秒一行，从起播算起）。 */
    private fun startStallClock() {
        stallStartedAt = SystemClock.elapsedRealtime()
        stallLoggedAt = 0L
        lastStallVerdict = null
    }

    /**
     * 前方还有多少秒缓冲：两个引擎统一换算成播头之前还有多久。
     *
     * ExoPlayer 有 bufferedPosition（前方缓存末尾），mpv 的 demuxer-cache-time 就是同一件事的绝对
     * 时间，所以两边都减一次 position。读不到（引擎还没就绪 / 缓冲为 0）就是 null —— 0 秒与没采到
     * 是两条不同的结论，日志里不能混。
     */
    private fun bufferAheadSeconds(): Double? {
        if (mpvMode) {
            val backend = mpv ?: return null
            val cache = backend.cacheSeconds
            if (!cache.isFinite() || cache < 0.0) return null
            return (cache - backend.positionSeconds).coerceAtLeast(0.0)
        }
        val active = playerInstance ?: return null
        val buffered = active.bufferedPosition
        if (buffered <= 0L) return null
        return (buffered - active.currentPosition).coerceAtLeast(0L) / 1000.0
    }

    /** 加载层那句缓冲秒数只在起播期间更新：播起来之后这一行已经不显示了。 */
    private fun updateBufferAhead() {
        if (!ui.loading) return
        val ahead = bufferAheadSeconds()
        if (ahead == ui.bufferAheadSeconds) return
        ui = ui.copy(bufferAheadSeconds = ahead)
    }

    /** 音频开始走的时刻；0 = 还没采到。 */
    private fun audioFirstAt(): Long =
        if (mpvMode) mpv?.audioFirstFrameAtMs ?: 0L else exoAudioFirstAt

    /**
     * 画面存在的时刻：ExoPlayer 优先用 onRenderedFirstFrame（真的渲染出一帧），拿不到就退到
     * STATE_READY（与既有的起播总耗时同一时刻）；mpv 用 onMpvReady（画面证据成立）。
     */
    private fun pictureFirstAt(): Long {
        if (!mpvMode && exoRenderedFirstAt > 0L) return exoRenderedFirstAt
        return engineReadyAt
    }

    /**
     * 起播时间线：一次播放一行。
     *
     * 触发点是 ticker（主线程）：画面存在的证据一到就先等 [timelineAudioGraceMs] 给音频首帧一个机会
     * （ExoPlayer 的 onAudioPositionAdvancing 常在 STATE_READY 之后几毫秒才来），等不到就把那一格写成
     * 未知 —— 绝不补 0。引擎切换后不再打第二行：这一行说的是这次点击到出画面。
     */
    private fun maybeLogStartupTimeline() {
        if (startupTimelineLogged || released) return
        val pictureAt = pictureFirstAt()
        if (pictureAt <= 0L) return
        val audioAt = audioFirstAt()
        val now = SystemClock.elapsedRealtime()
        if (audioAt <= 0L && now - pictureAt < timelineAudioGraceMs) return
        startupTimelineLogged = true
        val backend = mpv
        val marks = StartupTimeline.Marks(
            engine = if (mpvMode) StartupTimeline.ENGINE_MPV else StartupTimeline.ENGINE_EXO,
            itemId = itemId,
            clickToPlaybackInfoMs = StartupTimeline.deltaMs(timelineClickAt, playbackInfoAt),
            playbackInfoToEngineStartMs = StartupTimeline.deltaMs(playbackInfoAt, engineStartAt),
            startToAudioFirstFrameMs = StartupTimeline.deltaMs(engineStartAt, audioAt),
            startToPictureFirstFrameMs = StartupTimeline.deltaMs(engineStartAt, pictureAt),
            decoder = if (mpvMode) backend?.decoderLabel else exoDecoderName,
            resolution = if (mpvMode) {
                StartupTimeline.resolution(backend?.pictureWidth ?: 0, backend?.pictureHeight ?: 0)
            } else {
                // 读已建好的实例，不走 player 那个惰性 getter：mpv 这一路绝不能顺手建一个 ExoPlayer。
                val size = playerInstance?.videoSize
                StartupTimeline.resolution(size?.width ?: 0, size?.height ?: 0)
            },
            bitrateBitsPerSecond = mediaBitrate().takeIf { it > 0L },
            audioTrack = audioTrackText(),
        )
        WbLog.warn(TAG, StartupTimeline.line(marks))
    }

    /** 本场在播的那条音轨（默认轨优先）；服务器没给音频流时回 null（落成未知）。 */
    private fun audioTrackText(): String? {
        val streams = resolved?.audioStreams ?: return null
        val stream = streams.firstOrNull { it.isDefault } ?: streams.firstOrNull() ?: return null
        return StartupTimeline.audioTrack(stream.codec, stream.channels, stream.language)
    }

    /** 这一拍卡顿样本的原料：两个引擎各自的计数器 + 界面那份加载速度 + 统一的前方缓冲秒数。 */
    private fun stallSample(engine: String): StallTelemetry.Sample {
        val speed = ui.loadSpeedBytesPerSec
        val ahead = bufferAheadSeconds()
        if (mpvMode) {
            val stats = mpv?.stallStats
            return StallTelemetry.Sample(
                engine = engine,
                droppedFrames = stats?.droppedTotal(),
                decodedFrames = stats?.decodedFrames,
                loadSpeedBytesPerSec = speed,
                bufferSeconds = ahead,
                // mpv 没有音频欠载计数器、两个引擎都没有渲染队列深度：写未知，不填 0。
                audioUnderruns = null,
                videoQueue = null,
            )
        }
        return StallTelemetry.Sample(
            engine = engine,
            droppedFrames = exoDroppedFrames,
            decodedFrames = exoDecodedFrames,
            loadSpeedBytesPerSec = speed,
            bufferSeconds = ahead,
            audioUnderruns = exoAudioUnderruns,
            videoQueue = null,
        )
    }

    /**
     * 稳态卡顿：前 60 秒每 5 秒一行、之后每 30 秒一行（节奏在 [StallTelemetry]），一行之后跟一条归因
     * （[StallVerdict]：A 带宽 / B 解码 / C 两者），归因变了才再补一行。
     */
    private fun sampleStallTelemetry() {
        if (released || ui.loading || ui.ended || ui.error != null) return
        val now = SystemClock.elapsedRealtime()
        if (!StallTelemetry.due(now, stallStartedAt, stallLoggedAt)) return
        stallLoggedAt = now
        val engine = if (mpvMode) StartupTimeline.ENGINE_MPV else StartupTimeline.ENGINE_EXO
        val sample = stallSample(engine)
        WbLog.warn(TAG, StallTelemetry.line(sample))
        val bitrate = mediaBitrate().takeIf { it > 0L }
        val verdict = StallVerdict.classify(
            loadSpeedBytesPerSec = sample.loadSpeedBytesPerSec,
            bitrateBitsPerSecond = bitrate,
            bufferSeconds = sample.bufferSeconds,
            dropRatePercent = sample.dropRatePercent,
            audioUnderruns = sample.audioUnderruns,
        )
        if (lastStallVerdict != verdict) {
            lastStallVerdict = verdict
            WbLog.warn(
                TAG,
                StallVerdict.line(
                    kind = verdict,
                    loadSpeedBytesPerSec = sample.loadSpeedBytesPerSec,
                    bitrateBitsPerSecond = bitrate,
                    bufferSeconds = sample.bufferSeconds,
                    dropRatePercent = sample.dropRatePercent,
                ),
            )
        }
    }

    /** 卡顿换引擎已按参考项目口径移除：只在解码失败/首帧超时时兜底切一次（见上方 HardwareDecodeFallback 路径）。 */

    /** 时间线在画面已到之后还等音频首帧多久（见 [maybeLogStartupTimeline]）。 */
    private val timelineAudioGraceMs = 1_500L

    /**
     * 这一代 ExoPlayer 的**起播位置**（毫秒）：音频先起那条判据要从它算起，否则续播一场的
     * currentPosition 一上来就是几千秒，加载层会被立刻收掉。
     */
    private var exoStartPositionMs = 0L

    /**
     * 机制 B：音频已经在走、画面还没到 —— 先把加载层收掉。
     *
     * 用户看到的是"卡在加载界面十几秒"，而播放其实早已开始：加载层挡住的正是那块还没出画面的黑底。
     * 判据是播放时钟（[AudioFirstPolicy.MIN_PROGRESS_SECONDS]），**只隐藏加载层、不改 loading**：
     * 就绪判据仍然是画面，失败路径（error / stalled）照旧显示加载圈。
     */
    private fun hideLoadingOnAudioFirst(backend: MpvPlayer) {
        if (!ui.loading || ui.audioOnly) return
        val progress = AudioFirstPolicy.progressSeconds(backend.positionSeconds, mpvLoadStartSeconds)
        val failureVisible = ui.error != null || ui.stalled || backend.buffering
        if (!AudioFirstPolicy.hideLoading(progress, backend.pictureVisible, failureVisible)) return
        ui = ui.copy(audioOnly = true)
        WbLog.warn(TAG, "libmpv " + AudioFirstPolicy.line(backend.positionSeconds))
    }

    /**
     * 运行期兜底（[HardwareDecodeFallback]）：字段缺失、判不出 10-bit 时，只能从 Exo 的实际表现反推
     * "硬件解不了"。三条判据里这一侧能看两条：
     *  - **首帧超时**（门槛 [SlowStartHint.timeoutMs]：常规 3s，10-bit 软解路径 8s）；
     *  - **丢帧率 > 20% 且缓冲充足**（缓冲不足时的丢帧是网络问题，换引擎只会把可用缓冲清零）。
     *
     * 真发生时切一次 mpv **软件解码**（`hwdec=no` + 跳过硬件档探测），闸门复用 [StallSelfHeal]
     * （每场一次 + 失败熔断），切换通道复用既有的 [retryOnMpv]。
     */
    private fun evaluateExoHardwareFallback(active: ExoPlayer) {
        if (mpvMode || released || ui.error != null) return
        val startedAt = prepareRequestedAt
        if (startedAt <= 0L) return
        val now = SystemClock.elapsedRealtime()
        val sinceStart = now - startedAt
        val firstFrame = if (exoRenderedFirstAt > 0L) exoRenderedFirstAt - startedAt else null
        val notReady = active.playbackState != Player.STATE_READY
        val dropRate = StallTelemetry.dropRatePercent(exoDroppedFrames, exoDecodedFrames)
        val bufferSeconds = (ui.bufferedMs - ui.positionMs).coerceAtLeast(0L) / 1000.0
        val reason = HardwareDecodeFallback.reason(
            decoderInitFailed = false,
            firstFrameElapsedMs = if (firstFrame == null && notReady) sinceStart else null,
            firstFrameTimeoutMs = SlowStartHint.timeoutMs(videoSoftwareRequired),
            dropRatePercent = dropRate,
            bufferSeconds = bufferSeconds,
        ) ?: return
        if (!stallSelfHeal.shouldAttemptImmediately()) return
        forceMpvSoftwareDecode = true
        WbLog.warn(TAG, HardwareDecodeFallback.line(reason))
        val switched = retryOnMpv(HardwareDecodeFallback.PREFIX + reason, videoCodecName(), ui.positionMs)
        if (switched) {
            stallSelfHeal.onSwitchSucceeded()
            startStallClock()
        } else {
            stallSelfHeal.onSwitchFailed()
            WbLog.warn(
                TAG,
                stallSelfHeal.failureLine(
                    ENGINE_EXO,
                    "libmpv 重试通道拒绝（本机未确认可出画面 / 本方向已用过）",
                ),
            )
        }
    }

    /**
     * 机制 B 的 ExoPlayer 侧：**音频已经在走、画面还没到**时先把加载层收掉（与 mpv 那条同一套判据）。
     *
     * 判据完全复用 [AudioFirstPolicy]：播放时钟相对这一代起播位置前进超过 0.8s，且画面还没成立
     * （playbackState 还不是 STATE_READY）。两条边界照旧：画面已经成立时不需要这层兜底；失败提示
     * （error / stalled）优先，任何情况下都不能被它吞掉 —— 正在重缓冲意味着音频也没在走。
     */
    private fun hideLoadingOnExoAudioFirst(active: ExoPlayer) {
        if (!ui.loading || ui.audioOnly) return
        val positionSeconds = active.currentPosition.coerceAtLeast(0L) / 1000.0
        val progress = AudioFirstPolicy.progressSeconds(positionSeconds, exoStartPositionMs / 1000.0)
        val failureVisible = ui.error != null || ui.stalled
        val picturePresent = active.playbackState == Player.STATE_READY
        if (!AudioFirstPolicy.hideLoading(progress, picturePresent, failureVisible)) return
        ui = ui.copy(audioOnly = true)
        WbLog.warn(TAG, "ExoPlayer " + AudioFirstPolicy.line(positionSeconds))
    }

    /**
     * **幂等收敛**：画面真的在放时，加载层一定要收 —— 与"首帧只通知一次"的事件完全解耦。
     *
     * 为什么必须有这一条（真机证据：43 轨片源，`loadfile` 耗时 3775ms，`vo-configured` 与 TextureView
     * 首帧的日志都打了，加载层却一直挂着）：mpv 这一路清 `loading` 的地方**只有** [onMpvReady]，而它
     * 在 MpvPlayer 那一侧是一代一次的消耗品（`awaitingFileLoaded` + `fileLoadedGeneration`），
     * 在 ViewModel 这一侧还有 `released`/`!mpvMode`/`mpv == null` 三道早退。任何一次"没赶上"都等于
     * 加载层永远收不掉，而之后 seek/缓冲/underrun 也没有第二条路能把它清掉。
     *
     * 判据只看当下的引擎状态，不看任何标记：画面成立（`vo-configured` 或 TextureView 已出帧）
     * + 播放位置在前进 + 不是暂停。每次调用最多写一次状态（`loading` 已是 false 就直接返回），
     * 所以可以在 200ms 的 ticker 里无条件重复调用。
     */
    /** 已缓存比例的最近一次日志值：只在变化超过 5% 时打一行，避免每帧刷屏。 */
    private var lastBufferedLogFraction: Float = -1f

    /**
     * 缓冲进度取证：一行同时给出引擎、位置、已缓存、总时长与比例。
     *
     * 只服务"进度条上的已缓存段和实际缓冲对不上"这类问题 —— mpv 的 `demuxer-cache-time`
     * 曾经被当成"前方还差多久"又加了一次 position（见上方 buffered 计算处的注释），
     * 那条日志是唯一能在真机上一眼看出到底是引擎给错还是显示算错的东西。
     */
    private fun logBufferedProgress(engine: String, positionMs: Long, bufferedMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        val fraction = (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        if (kotlin.math.abs(fraction - lastBufferedLogFraction) < 0.05f) return
        lastBufferedLogFraction = fraction
        WbLog.warn(
            TAG,
            "缓冲进度：engine=" + engine + " position=" + positionMs / 1000f + "s buffered=" +
                bufferedMs / 1000f + "s duration=" + durationMs / 1000f + "s 已缓存=" +
                (fraction * 100f).toInt() + "%",
        )
    }

    private fun convergeLoadingLayer(pictureVisible: Boolean, positionSeconds: Double, paused: Boolean) {
        if (!ui.loading) {
            loadingConvergeBaseSeconds = null
            return
        }
        if (!pictureVisible) {
            // 画面证据还没成立（或刚换过一代）：没有基线可谈，下一拍重新取。
            loadingConvergeBaseSeconds = null
            return
        }
        val baseline = loadingConvergeBaseSeconds ?: positionSeconds.also { loadingConvergeBaseSeconds = it }
        if (!LoadingConvergence.shouldClear(
                loading = ui.loading,
                pictureVisible = pictureVisible,
                paused = paused,
                failureVisible = ui.error != null,
                positionSeconds = positionSeconds,
                baselineSeconds = baseline,
            )
        ) {
            return
        }
        WbLog.warn(TAG, LoadingLayerTrace.hideLine(LoadingConvergence.progressEvidence(baseline, positionSeconds)))
        loadingConvergeBaseSeconds = null
        ui = ui.copy(loading = false, audioOnly = false, buffering = false, stalled = false)
    }

    /** 新的一代（起播 / 换引擎 / 收尾）：画面证据与位置基线都从头开始算。 */
    private fun resetLoadingConvergence() {
        mpvFrameSeen = false
        loadingConvergeBaseSeconds = null
    }

    /** 加载层每一次翻转都留一行（只在真的翻转时打，重复置位不刷屏）。 */
    private fun logLoadingShown(reason: String) {
        if (ui.loading) return
        WbLog.warn(TAG, LoadingLayerTrace.showLine(reason))
    }

    private fun logLoadingCleared(evidence: String) {
        if (!ui.loading) return
        WbLog.warn(TAG, LoadingLayerTrace.hideLine(evidence))
    }

    /**
     * TextureView 侧的一次"帧已合成"（[PlayerScreen] 的 `onSurfaceTextureUpdated` 回调进来）。
     *
     * 与 mpv 自己那条 `vo-configured` 证据互相独立：真机上两条都打过，但只有后者能触发首次就绪，
     * 所以画面证据要在这里也记一份，[convergeLoadingLayer] 才有第二条依据可用。
     */
    fun onMpvTextureFrame() {
        if (released || !mpvMode || mpvFrameSeen) return
        mpvFrameSeen = true
        WbLog.warn(TAG, "libmpv 画面证据：TextureView 侧已合成首帧（加载层收敛的第二条依据）")
    }

    /**
     * 按键可以落到哪里：屏幕（seek / 打开面板）与 ViewModel（提交 seek / 切轨）问同一个对象，
     * 判据本身在 [PlayerKeyGuards]（纯函数，单测钉住"未就绪时不抛异常"）。
     */
    internal fun readiness(): PlayerReadiness = PlayerKeyGuards.readiness(
        released = released,
        mpvMode = mpvMode,
        mpvHandlePresent = mpv != null,
        exoPresent = playerInstance != null,
        mediaResolved = resolved != null,
        loading = ui.loading,
    )

    /** 正在起播（还没有画面 / 引擎在等数据）：ticker（= 采样）加密到 200ms。 */
    private fun startupSampling(): Boolean = ui.loading || ui.stalled

    // ---------------------------------------------------------------- commands

    fun togglePlayPause() {
        if (released) return
        if (!readiness().canSeek) {
            WbLog.warn(TAG, "按键播放/暂停已忽略：还没有可用的引擎（loading=" + ui.loading + "）")
            return
        }
        if (mpvMode) {
            val backend = mpv ?: return
            if (ui.ended) {
                replay()
                return
            }
            val nowPaused = !backend.paused
            backend.setPaused(nowPaused)
            ui = ui.copy(playing = !nowPaused)
            return
        }
        // 只碰已经存在的实例：按键回调里绝不能顺手 new 一个 ExoPlayer（[player] 这个访问器会建）。
        val active = playerInstance ?: return
        if (active.playbackState == Player.STATE_ENDED) {
            replay()
            return
        }
        if (active.isPlaying) active.pause() else active.playWhenReady = true
    }

    /**
     * 绝对定位提交——左右键唯一的落地点。屏幕侧（[PlayerScreen]）在按住期间只累加本地预览
     * `seekPreviewMs`（进度条与时间文本立刻跟着走），最后一次按键之后 220ms 才调到这里一次。
     *
     * 目标值 clamp 到 [0, duration]；`ui.positionMs` 在同一个调用里就前进到目标值，所以预览可以
     * 立刻清空，进度条不会先被回读的播放器位置拽回去一格。
     */
    fun commitSeek(targetMs: Long) {
        if (released || ui.ended) return
        // 未就绪（还没有 mpv 句柄 / 还没建过 ExoPlayer）时按键必须安全早退：先问 [PlayerKeyGuards]，
        // 绝不在这里顺手 new 一个 ExoPlayer —— 从按键回调里构建播放器是"卡住时按键就崩"最脏的一种成因。
        if (!readiness().canSeek) {
            WbLog.warn(
                TAG,
                "按键 seek 已忽略：还没有可用的引擎（loading=" + ui.loading +
                    " mpvActive=" + ui.mpvActive + " 目标=" + targetMs + "ms）",
            )
            return
        }
        val target = PlayerKeyGuards.seekTarget(targetMs, effectiveDurationMs())
        ui = ui.copy(positionMs = target, ended = false, nextUpTitle = null, countdown = 0)
        if (mpvMode) {
            val backend = mpv ?: return
            mpvEndedHandled = false
            backend.seekAbsolute(target / 1000.0)
            return
        }
        playerInstance?.seekTo(target)
    }

    fun replay() {
        if (released) return
        if (!readiness().canSeek) {
            WbLog.warn(TAG, "按键重播已忽略：还没有可用的引擎（loading=" + ui.loading + "）")
            return
        }
        countdownJob?.cancel()
        mpvEndFileGraceJob?.cancel()
        mpvEndFileGraceJob = null
        pendingNextUp = null
        ui = ui.copy(ended = false, nextUpTitle = null, countdown = 0, positionMs = 0L)
        if (mpvMode) {
            mpvEndedHandled = false
            val backend = mpv ?: return
            backend.seekAbsolute(0.0)
            backend.setPaused(false)
            ui = ui.copy(playing = true)
            return
        }
        player.seekTo(0L)
        player.playWhenReady = true
    }

    /**
     * 下一集. Prefers the next episode of the series (the top-bar button, and the same neighbour the
     * ended-handler would count down to) and falls back to whatever `nextUp` already resolved, so the
     * countdown's "立即播放" keeps working when the episode list is not available.
     */
    fun playNextNow() {
        val next = episodeNeighbour(1) ?: pendingNextUp ?: return
        startEpisode(next.id)
    }

    /**
     * 上一集. Same source of truth as [playNextNow] — [episodes] ordered by season/episode — so the two
     * buttons can never disagree about what "the neighbour" is. A movie, a missing series or the first
     * episode of a season simply has nothing to do.
     */
    fun playPreviousNow() {
        val previous = episodeNeighbour(-1) ?: return
        startEpisode(previous.id)
    }

    fun cancelNextUp() {
        countdownJob?.cancel()
        pendingNextUp = null
        ui = ui.copy(ended = true, nextUpTitle = null, countdown = 0)
    }

    fun retry() {
        if (released) return
        countdownJob?.cancel()
        pendingNextUp = null
        transcodeFallbackUsed = false
        val restartTicks = millisToTicks(ui.positionMs.coerceAtLeast(0L))
        ui = ui.copy(error = null)
        // 重试 = 换一条新会话：旧的那条（可能已经漏在服务器上）在这里收尾。
        startLoad(itemId, restartTicks, SessionSwitchReason.RETRY)
    }

    /**
     * Called from ON_STOP: 切后台。
     *
     * E3：自动暂停（两个引擎各一条），并记下"进后台时确实在播"——回前台只恢复这一种，
     * 用户自己按了暂停之后回前台不应该突然又开始放。
     * B1：`foreground=false` 同时关掉自动下一集迁移（见 [handleEnded] / [startCountdown]）。
     */
    fun onHostStop() {
        if (released) return
        foreground = false
        wasPlayingInForeground = ui.playing && !ui.ended && !isPausedNow()
        if (mpvMode) {
            mpv?.setPaused(true)
            ui = ui.copy(playing = false)
        } else {
            playerInstance?.pause()
        }
        reportStopNow()
    }

    /** Called from ON_START: 回前台。原来在播才恢复播放，并重新拉起进度上报。 */
    fun onHostStart() {
        if (released) return
        foreground = true
        // 后台那一次 Stop 已经关掉了服务器会话，回前台必须真的重新 Start + 起心跳。
        // 旧实现只把 stopReported 清掉、reportingStarted 还是 true，startReportingIfNeeded 直接早退：
        // 页面在播、服务器上却没有会话，而退出时又补一次 Stop —— 一次前后台 = 两条 Stop / 一条 Start。
        if (reports.resume()) {
            resumeApplied = true
            startReportingIfNeeded()
        }
        if (!ForegroundResume.shouldResume(wasPlayingBefore = wasPlayingInForeground, ended = ui.ended)) return
        wasPlayingInForeground = false
        if (mpvMode) {
            mpv?.setPaused(false)
            ui = ui.copy(playing = true)
        } else {
            playerInstance?.playWhenReady = true
        }
        // 恢复播放之后倍速要重新落一次：引擎在后台可能已被系统重建过。
        applyPlaybackSpeed()
        WbLog.warn(TAG, "回前台恢复播放（用户切后台时在播）")
    }

    /** Flushes the final progress line before the caller navigates away. */
    fun exit() {
        if (released) return
        reportStopNow()
    }

    // ---------------------------------------------------------------- A5 / A6 / A2 / B2 / B4 对外入口

    /** A5：当前缩放模式（[SCALE_MODE_FIT] 等），播放画面按它设 resize。 */
    fun scaleMode(): String = ScaleMode.normalize(prefs.scaleMode)

    /** B2：记住的倍速（千分比）。 */
    fun playbackSpeedPermille(): Int = PlaybackSpeed.normalizePermille(prefs.playbackSpeedPermille)

    /** B2：设倍速（记忆 + 立刻生效）。 */
    fun setPlaybackSpeedPermille(permille: Int) {
        if (released) return
        val normalized = PlaybackSpeed.normalizePermille(permille)
        temporarySpeed = false
        if (normalized != prefs.playbackSpeedPermille) {
            prefs = prefs.copy(playbackSpeedPermille = normalized)
            scope.launch { runCatching { prefsStore.update { it.copy(playbackSpeedPermille = normalized) } } }
        }
        applyPlaybackSpeed()
        WbLog.warn(TAG, "倍速：" + PlaybackSpeed.label(normalized))
    }

    /** B2：长按确认键 —— 按下时进临时倍速。 */
    fun beginTemporarySpeed() {
        if (released || temporarySpeed) return
        temporarySpeed = true
        applyPlaybackSpeed()
        WbLog.warn(TAG, "长按临时倍速：" + PlaybackSpeed.label(PlaybackSpeed.TEMPORARY_PERMILLE))
    }

    /** B2：松手 —— 恢复到记住的倍速。 */
    fun endTemporarySpeed() {
        if (!temporarySpeed) return
        temporarySpeed = false
        applyPlaybackSpeed()
    }

    /** B2：左右键的步长（毫秒），来自偏好（5..60s，默认 10s）。 */
    fun seekStepMillis(): Long = SeekStep.millis(prefs.seekStepSeconds)

    fun seekStepSeconds(): Int = SeekStep.normalize(prefs.seekStepSeconds)

    /** B2：面板里设步长（5..60s，5s 一格）；档位的循环/步进算法在 [SeekStep]。返回落盘后的值。 */
    fun setSeekStepSeconds(seconds: Int): Int {
        val next = SeekStep.normalize(seconds)
        if (released) return seekStepSeconds()
        if (next != prefs.seekStepSeconds) {
            prefs = prefs.copy(seekStepSeconds = next)
            scope.launch { runCatching { prefsStore.update { it.copy(seekStepSeconds = next) } } }
        }
        return next
    }

    /** A5：当前音频延迟（ms，仅 MPV 有对应参数）。 */
    fun audioDelayMs(): Int = AudioDelayTune.align(prefs.audioDelayMs)

    /**
     * A5：改音频延迟（记忆 + 立刻生效）。
     *
     * libmpv 的 `audio-delay` 是运行时属性，所以推给 mpv 就当场生效；ExoPlayer 这一路没有对应参数，
     * 只落偏好（面板那行小字写的就是这件事），下一次起播也不会因此改变 Exo 的声音。
     */
    fun setAudioDelayMs(ms: Int) {
        if (released) return
        val next = AudioDelayTune.align(ms)
        if (next != prefs.audioDelayMs) {
            prefs = prefs.copy(audioDelayMs = next)
            scope.launch { runCatching { prefsStore.update { it.copy(audioDelayMs = next) } } }
        }
        if (mpvMode) mpv?.updateAudioDelayMs(next)
        WbLog.warn(TAG, "音频延迟：" + AudioDelayTune.label(next) + (if (mpvMode) "" else "（ExoPlayer 不生效）"))
    }

    /** A5：改缩放（记忆 + 立刻生效）：mpv 写三个属性，ExoPlayer 由渲染视图的 resize 模式跟着重组走。 */
    fun setScaleMode(mode: String) {
        if (released) return
        val next = ScaleMode.normalize(mode)
        if (next != prefs.scaleMode) {
            prefs = prefs.copy(scaleMode = next)
            scope.launch { runCatching { prefsStore.update { it.copy(scaleMode = next) } } }
        }
        if (mpvMode) mpv?.updateScaleMode(next)
        WbLog.warn(TAG, "画面缩放：" + ScaleMode.label(next))
    }

    /** A6：把最近一次失败的诊断拼成可复制的文本（没有失败时为 null）。 */
    fun diagnosticsReport(): String? = lastDiagnostics?.let { PlayerDiagnostics.report(it) }

    /** A4：ASS 增强渲染开关的当前值（面板/设置读同一处）。 */
    fun assEnhancedRender(): Boolean = prefs.assPreferMpv

    fun toggleAssEnhancedRender(): Boolean {
        val next = !prefs.assPreferMpv
        prefs = prefs.copy(assPreferMpv = next)
        scope.launch { runCatching { prefsStore.update { it.copy(assPreferMpv = next) } } }
        return next
    }

    /**
     * DV P7 → HEVC 基底层改写开关的当前值，默认开。
     *
     * 不落盘（设置存储在 core/data，不在本次改动范围内）：进程内有效，面板里能当场关掉对比，
     * 重启回到默认开。取舍见 [DvHevcFallback.enabled]。
     */
    fun dvHevcFallbackEnabled(): Boolean = DvHevcFallback.enabled

    fun toggleDvHevcFallback(): Boolean {
        DvHevcFallback.enabled = !DvHevcFallback.enabled
        WbLog.warn(TAG, DvHevcFallback.toggleLog(DvHevcFallback.enabled))
        return DvHevcFallback.enabled
    }

    /** B4：两颗打点的当前值。 */
    internal fun skipMarkersNow(): SkipMarkers = skipMarkers

    fun skipIntroEnabled(): Boolean = prefs.skipIntro

    fun skipOutroEnabled(): Boolean = prefs.skipOutro

    fun toggleSkipIntro(): Boolean {
        val next = !prefs.skipIntro
        prefs = prefs.copy(skipIntro = next)
        scope.launch { runCatching { prefsStore.update { it.copy(skipIntro = next) } } }
        return next
    }

    fun toggleSkipOutro(): Boolean {
        val next = !prefs.skipOutro
        prefs = prefs.copy(skipOutro = next)
        scope.launch { runCatching { prefsStore.update { it.copy(skipOutro = next) } } }
        return next
    }

    /** B4：把当前位置记成"片头结束点"。返回 null = 成功，非 null = 拒绝原因（直接给面板显示）。 */
    fun markIntroHere(): String? {
        if (released) return "播放器已关闭"
        val position = ui.positionMs.coerceAtLeast(0L)
        val duration = effectiveDurationMs()
        IntroOutroSkip.validateOne(position, duration, isIntro = true)?.let { return it }
        skipMarkers = skipMarkers.copy(introEndMs = position)
        skipProgress = skipProgress.copy(introSkipped = false)
        WbLog.warn(TAG, "打点：片头结束=" + PlayerDiagnostics.clock(position) + "ms=" + position)
        return null
    }

    /** B4：把当前位置记成"片尾开始点"。 */
    fun markOutroHere(): String? {
        if (released) return "播放器已关闭"
        val position = ui.positionMs.coerceAtLeast(0L)
        val duration = effectiveDurationMs()
        IntroOutroSkip.validateOne(position, duration, isIntro = false)?.let { return it }
        skipMarkers = skipMarkers.copy(outroStartMs = position)
        skipProgress = skipProgress.copy(outroReached = false)
        WbLog.warn(TAG, "打点：片尾开始=" + PlayerDiagnostics.clock(position) + "ms=" + position)
        return null
    }

    /** 打点面板里那一行摘要。 */
    fun skipMarkerSummary(): String {
        val markers = skipMarkers
        if (markers.isEmpty) return "未打点"
        val intro = if (markers.hasIntro) PlayerDiagnostics.clock(markers.introEndMs) else "-"
        val outro = if (markers.hasOutro) PlayerDiagnostics.clock(markers.outroStartMs) else "-"
        return "片头 " + intro + " · 片尾 " + outro
    }

    // ---------------------------------------------------------------- A2 / A4 / A6 / B2 / B4 内部实现

    private fun applyPlaybackSpeed() {
        // 档位只有一个来源（[PlaybackReport.permille]）：上报侧的倍速和这里推给引擎的必须是同一个值。
        val rate = PlaybackSpeed.rate(PlaybackReport.permille(temporarySpeed, prefs.playbackSpeedPermille))
        if (mpvMode) {
            mpv?.setSpeed(rate)
        } else {
            playerInstance?.let { active -> runCatching { active.setPlaybackSpeed(rate) } }
        }
    }

    private fun assFailureKey(): String =
        assFailureGuard.key(itemId, selectedSubtitle(resolved?.subtitleStreams.orEmpty())?.let { subtitleTitle(it) })

    private fun noteAssFailure(reason: String) {
        if (!assRoutedToMpv) return
        val key = assFailureKey()
        val count = assFailureGuard.recordFailure(key)
        WbLog.warn(TAG, assFailureGuard.failureLogLine(key, count) + "（成因=" + reason + "）")
    }

    private fun buildDiagnostics(error: PlaybackException?, httpCode: Int?): PlaybackDiagnostics {
        val current = resolved
        val videoCodec = playbackInfo?.mediaSources?.firstOrNull()?.mediaStreams
            ?.firstOrNull { stream -> stream.type?.equals("Video", ignoreCase = true) == true }
            ?.codec
        val engine = if (mpvMode) {
            "libmpv" + (mpv?.planId?.takeIf { it.isNotBlank() }?.let { plan -> "(" + plan + ")" } ?: "")
        } else {
            "ExoPlayer"
        }
        // 解码策略那一行里的 引擎= 也必须是**真的**那个：策略是起播前算的，运行期可能已经兜底/换向，
        // 面板上出现「引擎=EXO」而实际在放 mpv 正是用户这次报的问题。
        val strategy = decodeStrategy?.let { decided ->
            DecodeStrategy.summary(
                highLoadVideo = highLoadVideo,
                audioPlayable = !audioCapabilityUnplayable,
                mpvHardwareUsable = decodeStrategyHardwareUsable,
                engine = if (mpvMode) ENGINE_MPV else ENGINE_EXO,
                audio = decided.audio,
            )
        }.orEmpty()
        return PlaybackDiagnostics(
            engine = engine,
            engineSource = EngineStickiness.sourceLine(forcedEngine(), mpvMode, engineSwitchReason),
            errorCode = error?.let { it.errorCodeName + "(" + it.errorCode + ")" } ?: "-",
            httpCode = httpCode,
            url = current?.url.orEmpty(),
            decodeMode = DecodeMode.diagnosticsLine(prefs.decodeMode, videoCodec),
            strategy = strategy,
            // 同一句归因：logcat 的 `mpv 播放诊断 … 归因=` 与这里取自同一个读回结论（[MpvPlayer.stallAttribution]）。
            stall = mpv?.stallAttribution.orEmpty(),
            positionMs = ui.positionMs,
            durationMs = effectiveDurationMs(),
            circuit = circuitBreaker.line(itemId),
        )
    }

    /**
     * A2：引擎就绪后套用一次 —— 详情页显式选择 > 轨道记忆 > 默认判定。
     *
     * 两条轨的优先级一样：用户手动选过的（面板里的字幕/音轨列表）盖过自动判定；没选过时字幕走 Emby
     * 默认轨，音轨走 [DefaultAudioTrack.pick]（「优先可直通 + 编码优先级」，这一条没有因为面板恢复
     * 音轨列表而改过）。
     */
    private fun applyTrackPreferencesOnce() {
        if (trackPicksApplied || prePlayChoiceApplied || released) return
        trackPicksApplied = true
        val remembered = TrackMemoryCodec.get(prefs.trackMemory, trackMemoryKey)
        // 先把音轨那一位摆回 [audioPick] 再动引擎：关字幕那条分支会写一次记忆（rememberTrack），
        // 记忆里的音轨位得在那之前就已经在这个字段上，否则会被一次"只带字幕位"的写入抹掉。
        val rememberedAudio = remembered?.audio?.takeIf { it >= 0 }
        audioPick = rememberedAudio
        // 换了版本之后音轨/字幕的下标可能对不上那个片源的排布：记忆里的这两位是**该片源过滤后的
        // 顺序号**，所以这里按本次实际开播的那一版重新对齐（越界由 PlayerKeyGuards 兜住，回默认轨）。
        val rememberedSource = remembered?.source?.takeIf { it.isNotBlank() }
        val currentSource = playedSourceId
        if (remembered != null && rememberedSource != null && currentSource != null &&
            rememberedSource != currentSource
        ) {
            WbLog.warn(
                TAG,
                "轨道记忆来自另一版片源，按本次片源重新对齐：记忆=" + rememberedSource +
                    " 本次=" + currentSource + " subtitle=" + remembered.subtitle +
                    " audio=" + remembered.audio + "（本片源字幕=" + subtitleStreams().size +
                    " 音轨=" + audioStreams().size + "）",
            )
        }
        if (remembered != null) {
            if (remembered.subtitlesOff) {
                disableSubtitles()
            } else if (remembered.subtitle >= 0) {
                selectSubtitle(remembered.subtitle)
            }
            WbLog.warn(
                TAG,
                "轨道记忆已套用：" + trackMemoryKey + " subtitle=" + remembered.subtitle +
                    " 关字幕=" + remembered.subtitlesOff + " audio=" + remembered.audio,
            )
        }
        if (rememberedAudio != null && applyAudioTrack(rememberedAudio)) {
            WbLog.warn(TAG, "音轨记忆已套用（盖过编码优先级）：" + trackMemoryKey + " audio=" + rememberedAudio)
        } else {
            applyCodecPriorityAudio()
        }
    }

    /**
     * A2：默认音轨按编码优先级挑；判定本身在 [DefaultAudioTrack.pick]（纯函数，单测钉住）。
     *
     * 这一条与面板移除选轨之前**是同一段逻辑**：开关、单轨、以及"算出来的就是 Emby 默认轨"三种情况
     * 都不切轨，其余情况切到算出来的那一条。
     */
    private fun applyCodecPriorityAudio() {
        val streams = resolved?.audioStreams.orEmpty()
        // A：能力判定已经算出"默认轨那条本机解不了、该挪到哪一条"（[AudioCapability] 的 partial 分支）。
        // 它排在编码优先级之前：能出声比"优先级表里更靠前"更重要，两条都只在这一场生效、都不写记忆。
        audioCapabilityShift?.let { shift ->
            val target = streams.getOrNull(shift) ?: return@let
            if (applyAudioTrack(shift)) {
                WbLog.warn(
                    TAG,
                    "音轨按音频能力选择（避开不可解编码）：" + AudioCapability.label(target.codec) +
                        "（index=" + shift + "）",
                )
                return
            }
        }
        val index = DefaultAudioTrack.pick(streams, prefs.preferPassthroughAudio, prefs.audioCodecPriority)
            ?: return
        val target = streams.getOrNull(index) ?: return
        // 走 applyAudioTrack 而不是 selectAudio：自动判定不是"用户的选择"，不该写进记忆，
        // 否则以后再改编码优先级时会被上一场的自动结果钉住。
        if (applyAudioTrack(index)) {
            WbLog.warn(
                TAG,
                "音轨按编码优先级选择：" + AudioCodecPriority.label(target.codec) + "（index=" + index +
                    " 顺序=" + AudioCodecPriority.order(prefs.audioCodecPriority).joinToString(",") + "）",
            )
        }
    }

    /**
     * C2：某一季**第一次播放**时，把这一场实际用的那一版写成本季记忆（判定全在 [SeasonSourceMemory]）。
     *
     * 写在选源之后、拼地址之前：这一刻"实际会开播的那一版"已经确定（[SourcePick.index] 是**未换序**的
     * PlaybackInfo 里的下标，与 [sourceMemoryOf] 同一个坐标系），而"本季有没有记忆"也是这一场读到的那一份。
     * 本季已经有记忆 / 这一场是"同集临时改"时 [SeasonSourceMemory.firstPlaybackWrite] 直接返回 null。
     */
    private fun rememberFirstPlaybackSource(
        key: String,
        sources: List<MediaSourceDto>,
        pick: SourcePick,
        existing: TrackPick?,
        sessionPick: Boolean,
    ) {
        val write = SeasonSourceMemory.firstPlaybackWrite(
            raw = prefs.trackMemory,
            key = key,
            existing = existing,
            sources = sources,
            pickedIndex = pick.index,
            sessionPick = sessionPick,
        ) ?: return
        prefs = prefs.copy(trackMemory = write.trackMemory)
        scope.launch { runCatching { prefsStore.update { it.copy(trackMemory = write.trackMemory) } } }
        WbLog.warn(TAG, SeasonSourceMemory.line(key, write.memory))
    }

    /**
     * A2：把用户这一次的字幕/音轨选择写回偏好（电影按条目、剧集按整部剧）。
     *
     * 版本那一位用 copy 保留：换音轨不该把"上次选的 4K 版本"抹掉（三个选择共用一条记忆）。
     */
    private fun rememberTrack() {
        if (trackMemoryKey.isBlank() || released) return
        val previous = TrackMemoryCodec.get(prefs.trackMemory, trackMemoryKey) ?: TrackPick()
        val pick = previous.copy(
            subtitle = subtitlePick ?: -1,
            audio = audioPick ?: -1,
            subtitlesOff = subtitlesDisabled,
        )
        val next = TrackMemoryCodec.put(prefs.trackMemory, trackMemoryKey, pick)
        if (next == prefs.trackMemory) return
        prefs = prefs.copy(trackMemory = next)
        scope.launch { runCatching { prefsStore.update { it.copy(trackMemory = next) } } }
    }

    /** B4：每一拍问一次跳过判定；命中就跳/结束，并给 3 秒提示。 */
    private fun evaluateSkip(positionMs: Long) {
        if (released || ui.ended) return
        if (!prefs.skipIntro && !prefs.skipOutro) return
        when (val action = IntroOutroSkip.decide(
            positionMs = positionMs,
            durationMs = effectiveDurationMs(),
            markers = skipMarkers,
            skipIntro = prefs.skipIntro,
            skipOutro = prefs.skipOutro,
            progress = skipProgress,
        )) {
            is IntroOutroSkip.Action.SeekTo -> {
                skipProgress = skipProgress.copy(introSkipped = true)
                WbLog.warn(TAG, "跳过片头：" + PlayerDiagnostics.clock(positionMs) + " → " + PlayerDiagnostics.clock(action.positionMs))
                commitSeek(action.positionMs)
                showSkipHint(action.hint)
            }

            is IntroOutroSkip.Action.Finish -> {
                skipProgress = skipProgress.copy(outroReached = true)
                WbLog.warn(TAG, "跳过片尾：位置=" + PlayerDiagnostics.clock(positionMs))
                showSkipHint(action.hint)
                val duration = effectiveDurationMs()
                if (duration > 0L) commitSeek(duration) else handleEnded()
            }

            IntroOutroSkip.Action.None -> Unit
        }
    }

    /**
     * 音频那两句提示（[AUDIO_UNSUPPORTED_HINT] /
     * [com.whitebear.emby.ui.screens.player.AudioUnsupportedHint.AUDIO_FFMPEG_MISSING_HINT]）的显示与自动清除。
     *
     * 比通用 [showNotice] 多一条 `!released` 判断：这一场已经退出去时，延迟任务不该再去改 ui。
     * 清除条件写成"还是这一句"（而不是无条件置空），这样后到的提示不会被前一句的定时任务抹掉。
     */
    private fun showAudioHint(text: String) {
        ui = ui.copy(notice = text)
        scope.launch {
            delay(AUDIO_HINT_MS)
            if (!released && ui.notice == text) ui = ui.copy(notice = null)
        }
    }

    /**
     * 切音轨之后，指向上一条音轨的那句音频提示立刻作废：它还在屏幕上等于告诉用户一件已经不成立的事。
     *
     * 不改成"切音轨就重判一遍"：判据的输入（片源音轨清单、扩展状态、设置）这一场根本没变，重判只会
     * 得出同一个结论；真正变了的是"用户现在盯着哪条音轨"，而那句话说的是整场片源。
     */
    private fun clearAudioHint() {
        val text = ui.notice ?: return
        if (text != AUDIO_UNSUPPORTED_HINT && text != AudioUnsupportedHint.AUDIO_FFMPEG_MISSING_HINT) return
        WbLog.warn(TAG, "音频提示：切音轨后清除（原提示=" + text + "）")
        ui = ui.copy(notice = null)
    }

    /**
     * 换引擎的一次性提示（需求：不能只写在诊断面板里）。
     *
     * 同一场里同一条提示只弹一次：来回抖动的引擎（mpv→exo→mpv）不应该把屏幕顶端刷成跑马灯。
     * [reason] 同时记进 [engineSwitchReason]，诊断面板的「引擎来源：… 切换原因=…」读的就是它。
     */
    private fun notifyEngineSwitch(text: String, reason: String) {
        engineSwitchReason = reason
        if (!engineSwitchNotices.add(text)) return
        showNotice(text)
    }

    /** 通用提示（顶部居中）。[holdMs] 默认 3 秒；指向设置的提示用 [AUDIO_HINT_MS]（6 秒）才读得完。 */
    private fun showNotice(text: String, holdMs: Long = NOTICE_HOLD_MS) {
        ui = ui.copy(notice = text)
        scope.launch {
            delay(holdMs)
            if (ui.notice == text) ui = ui.copy(notice = null)
        }
    }

    /** B4：跳过片头/片尾的提示 —— 左上角一行，3 秒后自己消失。 */
    private fun showSkipHint(text: String) {
        ui = ui.copy(skipHint = text)
        scope.launch {
            delay(NOTICE_HOLD_MS)
            if (ui.skipHint == text) ui = ui.copy(skipHint = null)
        }
    }

    // ---------------------------------------------------------------- tracks

    fun subtitleStreams(): List<MediaStreamDto> = resolved?.subtitleStreams.orEmpty()

    /** 面板「音轨」段的数据源；下标就是 [selectAudio] 的 position。 */
    fun audioStreams(): List<MediaStreamDto> = resolved?.audioStreams.orEmpty()

    /**
     * 面板「字幕」那一行回显的下标（-1 = 关闭）。
     *
     * 用户选过的优先，其次 C 的默认判定 —— 与装载时选中哪一条是**同一个答案**，所以面板上写的那条
     * 就是画面上那条（不是"面板写了简体中文、画面却是关闭"）。
     */
    fun currentSubtitlePosition(): Int =
        subtitlePick ?: defaultSubtitlePosition(subtitleStreams()) ?: DefaultSubtitle.OFF

    /** 面板「音轨」那一行回显的下标（-1 = 没有音轨）。判定与 [applyCodecPriorityAudio] 同一份。 */
    fun currentAudioPosition(): Int {
        val streams = audioStreams()
        if (streams.isEmpty()) return -1
        audioPick?.takeIf { it in streams.indices }?.let { return it }
        DefaultAudioTrack.pick(streams, prefs.preferPassthroughAudio, prefs.audioCodecPriority)
            ?.let { position -> return position }
        return streams.indexOfFirst { it.isDefault }.takeIf { it >= 0 } ?: 0
    }

    /**
     * 一次性路由决策，一次播放只打一行：引擎、原因、目标轨、以及决定它的四个输入。下一轮排查先看这一
     * 条，就知道该去 ExoPlayer 那边还是 libmpv 那边找问题。
     */
    private fun logSubtitleRoute(engine: String, playback: ResolvedPlayback, reason: String) {
        val streams = playback.subtitleStreams
        val chosen = selectedSubtitle(streams)
        val position = chosen?.let { streams.indexOf(it) } ?: -1
        WbLog.warn(
            TAG,
            "字幕路由决策：engine=" + engine +
                " 原因=" + reason +
                " 目标轨=" + (
                    if (position >= 0) "idx" + position + "(codec=" + (chosen?.codec ?: "?") + ")" else "无"
                    ) +
                " mpvVideoSupported=" + prefs.mpvVideoSupported +
                " 本版本判定=" + (mpvVideoSupportedNow()?.toString() ?: "未知(允许重探)") +
                " 版本戳=" + mpvSupportStamp() +
                " enginePref=" + enginePrefLabel() +
                " fallbackUsed=" + mpvFallbackUsed +
                " assPreferMpv=" + prefs.assPreferMpv,
        )
    }

    /**
     * 每次 load 一行的引擎判定汇总：`引擎决策：engine=… 原因=… mpvSupport=… 版本戳=… 音轨=… 字幕=…`。
     * 下一轮排查先看这一行，就知道这一次是谁被选中的、为什么、以及决定它的输入。
     *
     * `原因=` 的取值集合由 [EngineLadder] 给出，按阶梯顺序就是优先级顺序：
     *  - `ASS+assPreferMpv（优先于强制引擎）` —— 1 级命中：ASS/SSA 目标轨抢在强制引擎前面把这一场
     *    交给 libmpv（libass 渲染排版/特效）；
     *  - `enginePref=EXOPLAYER（用户显式选择）` / `enginePref=MPV（用户显式选择）` —— 2 级命中：没有
     *    ASS 路由，按用户明确选的那个引擎走（判据是 [PlaybackPrefs.playerEngineChosen]）；
     *  - `默认ExoPlayer（未选择过引擎）` —— 3 级：用户没选过引擎，默认就是 ExoPlayer（实测首帧比 mpv
     *    软解快约 2s）。真机上看到这一行、而设置页显示 MPV，说明那串 MPV 是旧默认值，不是用户的选择；
     *  - `fallbackUsed=true` / `mpvVideoSupported=false（版本戳=…）` —— 4 级：只在 2 级选了 mpv 时命中，
     *    mpv 出不了画面就兜底 ExoPlayer。
     */
    private fun logEngineDecision(engine: String, reason: String, playback: ResolvedPlayback) {
        val subtitle = selectedSubtitle(playback.subtitleStreams)
        WbLog.warn(
            TAG,
            "引擎决策：engine=" + engine +
                " 原因=" + reason +
                " mpvSupport=" + mpvSupportLabel() +
                " 版本戳=" + mpvSupportStamp() +
                " 音轨=" + audioCodecLabel(playback) +
                " 字幕=" + (
                    if (subtitle == null) {
                        "无"
                    } else {
                        (subtitle.codec ?: "?") + "/" + subtitleFormatOf(subtitle) + "/idx" +
                            playback.subtitleStreams.indexOf(subtitle)
                    }
                    ),
        )
    }

    /**
     * 供日志用：用户**显式选过**的引擎，没选过就写"未选择"。
     *
     * 不能直接打 [PlaybackPrefs.playerEngine]：旧版本把默认值 MPV 落过盘，那样日志里会出现
     * `enginePref=MPV` 而实际走的是默认 ExoPlayer（真机 v15 就是被这一行带偏的）。
     */
    private fun enginePrefLabel(): String = prefs.chosenPlayerEngine() ?: "未选择"

    /** 供日志用：本版本可信的 mpv 画面结论；版本戳不匹配时说明旧结论不作数。 */
    private fun mpvSupportLabel(): String {
        mpvVideoSupportedNow()?.let { return it.toString() }
        val recorded = prefs.mpvVideoSupported
        return if (recorded == null) "未知(从未探测)" else "未知(旧记录=" + recorded + "版本戳不匹配，本轮重探)"
    }

    /** 供日志用：这一场默认音轨的 codec，设备解不了的加标记（引擎选择要考虑它）。 */
    private fun audioCodecLabel(playback: ResolvedPlayback): String {
        val stream = playback.audioStreams.firstOrNull { it.isDefault } ?: playback.audioStreams.firstOrNull()
        val codec = stream?.codec?.takeIf { it.isNotBlank() } ?: return "无"
        return if (unsupportedAudioCodec(codec) != null) codec + "(设备不解)" else codec
    }

    /** True when the item carries an ASS/SSA subtitle, i.e. when the engine choice changes the look. */
    fun hasAssSubtitle(): Boolean = resolved?.subtitleStreams.orEmpty().any { stream ->
        subtitleFormatOf(stream) == SubtitleFormat.ASS
    }

    /**
     * 用户手动选一条音轨：切引擎 + 写记忆（这是"手动覆盖自动判定"的唯一入口）。
     *
     * 面板「音轨」段、以及详情页的显式选择都走这里；自动选轨走 [applyAudioTrack]，不写记忆。
     */
    fun selectAudio(position: Int): Boolean {
        if (released) return false
        // 下标来自面板/详情页的一次性选择，越过当前轨道列表就是越界：早退并留一行可查的日志。
        val streams = audioStreams()
        val index = PlayerKeyGuards.trackPosition(position, streams.size)
        if (index == null) {
            WbLog.warn(
                TAG,
                "切音轨已忽略：position=" + position + " 不在轨道范围内（列表=" + streams.size +
                    " 条，loading=" + ui.loading + "）",
            )
            return false
        }
        if (!applyAudioTrack(index)) return false
        // 换到一条能出声的音轨之后，"设备不支持 / 扩展没加载"那句话可能已经不成立了：不等到 6 秒。
        clearAudioHint()
        audioPick = index
        rememberTrack()
        return true
    }

    /**
     * 只管把引擎切到这条音轨，不动 [audioPick] 也不写记忆。
     *
     * 分成两层的理由：默认音轨的自动判定（[applyCodecPriorityAudio]）和记忆回放都会调到这里，但它们
     * 都不是"用户选过这条"——把这些结果写进记忆，等于让自动判定把自己钉成用户偏好。
     */
    private fun applyAudioTrack(position: Int): Boolean {
        if (!mpvMode && exoAudioMuted) {
            // 静音那一场（音轨本机解不了）：切音轨会重新打开 TRACK_TYPE_AUDIO，把这一场又推回 4003。
            WbLog.warn(
                TAG,
                "切音轨已忽略：本场静音（音轨本机不支持，保硬件视频）position=" + position,
            )
            return false
        }
        if (mpvMode) {
            val backend = mpv ?: return false
            val trackId = backend.trackIdForType(MPV_TRACK_AUDIO, position) ?: return false
            return backend.selectTrack("aid", trackId)
        }
        return applyTrackOverride(C.TRACK_TYPE_AUDIO, position)
    }

    fun selectSubtitle(position: Int): Boolean {
        if (released) return false
        // 同上：字幕列表还没就绪（或记忆里的下标偏大）时不往下走，避免把下标直接索引进列表。
        if (PlayerKeyGuards.trackPosition(position, subtitleStreams().size) == null) {
            WbLog.warn(
                TAG,
                "切字幕已忽略：position=" + position + " 不在轨道范围内（列表=" + subtitleStreams().size +
                    " 条，loading=" + ui.loading + "）",
            )
            return false
        }
        if (mpvMode) {
            val backend = mpv ?: return false
            val trackId = resolveMpvSubtitleId(backend, position)
            if (trackId == null) {
                // 还没有 track-list（还没 file-loaded）：不猜，把位置记成**期望**，等 mpv 报出轨道
                // 列表/sid 变化时再按同一个映射函数对齐（不是"记一个待投递值然后指望有人来取"）。
                if (!backend.hasSubtitleTrackList()) {
                    subtitlePick = position
                    subtitlesDisabled = false
                    rememberTrack()
                    WbLog.warn(
                        TAG,
                        "libmpv 还没有 track-list（未 file-loaded）：position=" + position +
                            " 记为期望，track-list 变化后按同一映射函数对齐",
                    )
                    alignSubtitle(SUB_REASON_MANUAL)
                    return true
                }
                WbLog.warn(
                    TAG,
                    "字幕面板选择 position=" + position + " 在 libmpv 的 track-list 里没有对应字幕轨" +
                        "（面板轨数=" + subtitleStreams().size + "），本次不切换",
                )
                return false
            }
            val applied = backend.selectTrack("sid", trackId)
            if (applied) {
                subtitlePick = position
                subtitlesDisabled = false
                rememberTrack()
                // 手动改字幕 = 新期望：预算归位，并当场对齐一次（"立即生效"）。
                alignSubtitle(SUB_REASON_MANUAL)
            }
            return applied
        }
        val stream = resolved?.subtitleStreams?.getOrNull(position)
        // Mid-stream ASS: one silent engine rebuild, position kept. ExoPlayer's SsaParser only keeps
        // the text and its basic spans, so leaving the track there would render the very layout loss
        // this route exists to avoid. 闸门在这里再问一次：本场回退过一次之后还有一次 ASS 专用重试。
        // gate 只在"这条确实是 ASS"时才非空，所以它非空就等于"目标轨是 ASS"。
        val gate = if (stream != null && subtitleFormatOf(stream) == SubtitleFormat.ASS) assGate(stream) else null
        if (stream != null && gate?.route != null) {
            if (gate.route == EngineLadder.ASS_REASON_RETRY) assRetryUsed = true
            subtitlePick = position
            subtitlesDisabled = false
            if (rebuildOnMpvKeepingPosition(stream, position)) {
                logAssRoute(gate.route, stream)
                return true
            }
            // 重建没开始（地址空 / 已在 mpv / 起播调用失败）：落到下面那条 SsaParser 路径。
        }
        val applied = applyTrackOverride(C.TRACK_TYPE_TEXT, position, stream)
        if (applied) {
            subtitlePick = position
            subtitlesDisabled = false
            rememberTrack()
        }
        if (applied && stream != null && gate != null) {
            // media3's SsaParser is not libass: the basic spans survive, the layout does not. Logged
            // only — nothing is announced, the engine names would mean nothing to a viewer.
            logAssDowngrade(gate.deny ?: "mpv重建未开始", stream)
        }
        return applied
    }

    /**
     * Hand a running ExoPlayer playback over to libmpv without losing the position.
     *
     * Only the engine changes: the Emby play session, [resolved] and the position stay, [startMpvPlayback]
     * resumes at the current millisecond, and a libmpv that then fails walks [fallbackToExoPlayer] back to
     * ExoPlayer at the same spot. Silent by design - no notice, no toast, nothing on screen.
     *
     * Returns false when the rebuild could not be started at all, so the caller keeps the ExoPlayer track
     * override instead of ending up with no subtitles.
     */
    private fun rebuildOnMpvKeepingPosition(stream: MediaStreamDto, position: Int): Boolean {
        val current = resolved
        if (current == null || current.url.isBlank()) {
            WbLog.warn(TAG, "ASS 播放中重建未执行：当前流地址为空，保持 ExoPlayer + TEXT_SSA")
            return false
        }
        if (mpvMode) {
            WbLog.warn(TAG, "ASS 播放中重建未执行：已经在 libmpv 上")
            return false
        }
        val positionMs = maxOf(player.currentPosition, ui.positionMs).coerceAtLeast(0L)
        WbLog.warn(
            TAG,
            "ASS 字幕命中：改用 MPV（libass）播放 subtitle=" + subtitleTitle(stream) +
                "（播放中重建播放器，位置保持=" + positionMs + "ms）",
        )
        // 期望已经是 [subtitlePick] = position（selectSubtitle 在上面写好了）：重建之后由
        // track-list / sid 的变化把 mpv 推到那条轨上，不需要另存一个待投递值。
        subtitleConvergence.reset()
        assRoutedToMpv = true
        // The old engine stops quietly: two players decoding the same stream would put two soundtracks
        // and two positions on screen, and ExoPlayer has nothing left to show in the mpv branch.
        player.playWhenReady = false
        player.stop()
        if (!startMpvPlayback(current, millisToTicks(positionMs))) {
            WbLog.warn(TAG, "ASS 播放中重建失败：libmpv 起播调用未成功，保持 ExoPlayer + TEXT_SSA")
            subtitleConvergence.reset()
            assRoutedToMpv = false
            return false
        }
        return true
    }

    /**
     * 面板位置 → mpv 字幕轨 id。**唯一**的映射入口：[selectSubtitle]（面板当场点）与
     * [applyDesiredSubtitle]（对齐时补做）都走它，两处不会各猜一套。
     */
    private fun resolveMpvSubtitleId(backend: MpvPlayer, position: Int): Int? {
        val pick = subtitlePickOf(resolved?.subtitleStreams.orEmpty(), position) ?: return null
        return backend.resolveSubtitleTrack(pick)?.mpvId
    }

    // ---------------------------------------------------------------- subtitle convergence

    /**
     * 这一场字幕的**期望** —— 唯一入口。
     *
     * 三个输入各自代表一件事：设置里的全局开关、用户"关掉了这一场"（[subtitlesDisabled]）、以及
     * 面板/详情页/记忆给出的显式选择（[subtitlePick]）。没有显式选择时用 [DefaultSubtitle] 算出来的
     * 自动答案（语言优先级那一套）。规则本身在 [desiredSubtitleOf]（纯函数，单测钉住"用户关掉永不
     * 被自动打开"）。
     */
    private fun desiredSubtitle(): DesiredSubtitle = desiredSubtitleOf(
        subtitlesEnabled = prefs.subtitlesEnabled,
        userClosed = subtitlesDisabled,
        explicit = subtitlePick,
        autoPosition = defaultSubtitlePosition(subtitleStreams()),
    )

    /**
     * 引擎**实际**停在哪条字幕上 —— 只从引擎读回来。
     *
     * 两条引擎各有一套读法，反查面板位置的规则都落在纯函数里（[matchMpvSubtitlePosition] /
     * [matchExoSubtitlePosition]），所以"实际"与"投递"用的是同一套坐标，不会各说一套。
     *
     * 注意这里**不碰** [player]（那个 getter 会顺手建一个 ExoPlayer）：只读已经建好的 [playerInstance]。
     */
    private fun appliedSubtitle(): AppliedSubtitle {
        // 面板上一条字幕轨都没有（片源就是没字幕）：引擎"什么都没选"与期望的"关闭"是同一件事，
        // 不把它读成 None —— 否则状态机会为了一场本来就没有字幕的片子白投一次"关字幕"。
        if (subtitleStreams().isEmpty()) return AppliedSubtitle.Off
        if (mpvMode) {
            val backend = mpv ?: return AppliedSubtitle.None
            val tracks = backend.subtitleTracks() ?: return AppliedSubtitle.None
            val id = backend.currentSubtitleTrackId()
                ?: return if (backend.subtitlesRequested()) AppliedSubtitle.None else AppliedSubtitle.Off
            return matchMpvSubtitlePosition(subtitleStreams(), tracks, id)
                ?.let { AppliedSubtitle.Position(it) }
                ?: AppliedSubtitle.None
        }
        val exo = playerInstance ?: return AppliedSubtitle.None
        val groups = exo.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_TEXT }
            .map { group ->
                ExoTextGroup(
                    id = group.mediaTrackGroup.id,
                    selected = group.isSelected,
                    supported = group.isSupported,
                )
            }
        return matchExoSubtitlePosition(subtitleStreams(), groups)
            ?.let { AppliedSubtitle.Position(it) }
            ?: AppliedSubtitle.None
    }

    /** 引擎此刻报告的字幕轨条数；0 = 轨道列表还没就绪（与"没有字幕轨"不是一回事）。 */
    private fun engineSubtitleTrackCount(): Int {
        if (mpvMode) return mpv?.subtitleTracks()?.size ?: 0
        val exo = playerInstance ?: return 0
        return exo.currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT }
    }

    /**
     * 画字幕的那一层就绪没有。
     *
     * mpv：已出画面且当前 VO 真的画 overlay（`mediacodec_embed` 不画）—— "选了却没画"这一类的唯一
     * 机器判据。ExoPlayer：文本渲染器已经拿到轨道组（那就意味着它能画）。
     */
    private fun subtitleRenderReady(): Boolean {
        if (mpvMode) {
            val backend = mpv ?: return false
            return mpvFileLoaded && backend.rendersSubtitles()
        }
        return engineSubtitleTrackCount() > 0
    }

    private fun subtitleSignal(reason: String): SubtitleSignal = SubtitleSignal(
        engine = if (mpvMode) SubtitleEngine.MPV else SubtitleEngine.EXO,
        desired = desiredSubtitle(),
        applied = appliedSubtitle(),
        trackCount = engineSubtitleTrackCount(),
        renderReady = subtitleRenderReady(),
        reason = reason,
        assRenderReady = assRenderReady(),
    )

    /**
     * 判定是 ASS 的那条目标轨，libass 那一层就绪了没有 —— **只对 ExoPlayer 这一支回答**。
     *
     * 为什么只在这一支：libmpv 的 ASS 由内建 libass 画，它的就绪时刻已经由 [subtitleRenderReady] 的
     * `mpvFileLoaded && rendersSubtitles()` 表达，这里再回答一次就是第二条判据。ExoPlayer 侧不一样：
     * 位置选对了也可能落在 media3 的 SsaParser 上（纯文本），那正是"首播 ASS 变普通字幕"。
     *
     * null = 这一场没有 ASS 目标轨（或字幕本身关着）：状态机据此整条 ASS 补投规则都不参与。
     */
    private fun assRenderReady(): Boolean? {
        if (mpvMode) return null
        val stream = selectedSubtitle(resolved?.subtitleStreams.orEmpty()) ?: return null
        if (routeDecisionOf(stream).kind != SubtitleKind.ASS) return null
        return assPipeline?.isEnabled == true
    }

    /**
     * 一条 Emby 字幕轨的 ASS 判定。证据全部来自 PlaybackInfo（**不读运行时轨道**）：首播那一刻 media3
     * 的 Format 可能还没有，而扩展名 / codec / displayTitle 一直都在。
     *
     * `mime` 与 `内容首行` 故意留空：前者是 media3 侧的运行时信息（外挂轨在提取阶段被换成
     * application/x-media3-cues，原 MIME 只剩在 codecs 上），后者要先把字幕文件下载下来才算得出来 ——
     * 判定不能为了它去等一次下载，那会把"首播慢半拍"换成另一种首播问题。
     */
    private fun routeDecisionOf(stream: MediaStreamDto): SubtitleRouteDecision =
        SubtitleRouteEvidence.decide(
            mime = null,
            deliveryUrl = stream.deliveryUrl,
            codec = stream.codec,
            displayTitle = stream.displayTitle,
            firstContentLine = null,
        )

    /**
     * 一次对齐尝试。**幂等**：期望与实一致时一个引擎调用都不发（用户手动选过的那条不会被弹回去）。
     *
     * 四个时机各调一次（都是离散事件，不是每帧）：onTracksChanged / mpv 的 track-list 与 sid 变化、
     * 首帧渲染后、以及用户手动改字幕时。次数上限与时间窗口在 [SubtitleConvergence] 里，
     * 用尽时打一行 `字幕对齐：放弃（…）` 并锁住，同一个期望不再重试。
     *
     * 线程：四个调用点都在主线程上（Media3 的监听器、[MpvPlayer] 的回调都已经 post 到主线程、
     * 面板动作本身就是主线程），所以状态机不需要加锁 —— 也不要从原生线程直接调它。
     *
     * @param reason 触发时机，进收敛日志的 `原因=`。
     */
    private fun alignSubtitle(reason: String) {
        if (released) return
        // 字幕"就绪"的那一刻：一场一次的两行取证放在这里（不刷屏、且两行说的是同一件事的两半）。
        logSubtitleEvidence()
        val signal = subtitleSignal(reason)
        val outcome = subtitleConvergence.onSignal(SystemClock.elapsedRealtime(), signal)
        outcome.line?.let { line -> WbLog.warn(TAG, line) }
        outcome.giveUp?.let { line -> WbLog.warn(TAG, line) }
        if (outcome.action != SubtitleAction.APPLY) return
        applyDesiredSubtitle(signal.desired)
    }

    /**
     * 一场一次的两行取证（tag=Player）：
     *  - `字幕路由：来源=… 判定=… 依据=… 轨道=… 引擎=…`
     *  - `字幕渲染器：libass=… 字体数=… 首次加载耗时=…ms`
     *
     * 为什么放在"字幕就绪"这一拍：这时引擎与目标轨都已经定了，两行说的是同一个现场。首播丢样式时这两
     * 行一读就分得清是哪一类 —— `判定=文本`（判错了）还是 `判定=ASS + libass=未初始化`（渲染器迟到）。
     */
    private fun logSubtitleEvidence() {
        if (subtitleEvidenceLogged) return
        val playback = resolved ?: return
        subtitleEvidenceLogged = true
        val streams = playback.subtitleStreams
        val stream = selectedSubtitle(streams)
        val engine = if (mpvMode) SubtitleEngine.MPV.logName else SubtitleEngine.EXO.logName
        if (stream == null) {
            // 这一场没有要显示的字幕：判定与来源都如实写"未知"，不假称"文本"。
            WbLog.warn(
                TAG,
                SubtitleRouteEvidence.routeLine(
                    source = SubtitleRouteEvidence.UNREAD,
                    decision = SubtitleRouteDecision(SubtitleKind.UNKNOWN, SubtitleRouteBasis.UNKNOWN),
                    track = null,
                    engine = engine,
                ),
            )
        } else {
            val position = streams.indexOf(stream)
            WbLog.warn(
                TAG,
                SubtitleRouteEvidence.routeLine(
                    source = SubtitleRouteEvidence.sourceOf(stream.deliveryUrl),
                    decision = routeDecisionOf(stream),
                    track = (if (position >= 0) "idx" + position else "?") + "(" + (stream.codec ?: "?") + ")",
                    engine = engine,
                ),
            )
        }
        WbLog.warn(TAG, SubtitleRouteEvidence.rendererLine(assRendererStateNow()))
    }

    /**
     * 渲染器那一行的取值，三条来源各说各的实话：
     *  - libmpv：libass 内建，能走到"字幕就绪"就说明它在；单一实例的首次加载无法单独计时 → 耗时写未知；
     *  - ExoPlayer：读 [AssSubtitlePipeline.lastProbe]（三态 + 首次加载耗时），这是唯一有真实计时的来源；
     *  - 还没探过（这一场的 ExoPlayer 还没建）：未初始化，耗时未知。
     *
     * 字体数取 /system/fonts 的条目数（libass 在 Android 上扫的就是这里），读不到写"未知"而不是 0。
     */
    private fun assRendererStateNow(): AssRendererState {
        val fonts = systemFontCount()
        if (mpvMode) {
            return AssRendererState(AssRendererStatus.INITIALIZED, fontCount = fonts, firstLoadMs = null)
        }
        val probe = AssSubtitlePipeline.lastProbe
        val pipeline = assPipeline
        return when {
            pipeline != null -> AssRendererState(
                status = if (probe?.initialized == true) {
                    AssRendererStatus.INITIALIZED
                } else {
                    AssRendererStatus.NOT_INITIALIZED
                },
                fontCount = fonts,
                firstLoadMs = probe?.elapsedMs,
            )
            probe?.failure != null -> AssRendererState(
                status = AssRendererStatus.FAILED,
                reason = probe.failure,
                fontCount = fonts,
                firstLoadMs = probe.elapsedMs,
            )
            else -> AssRendererState(AssRendererStatus.NOT_INITIALIZED, fontCount = fonts, firstLoadMs = null)
        }
    }

    /** /system/fonts 的条目数；读不到（目录缺失/无权限）给 null，日志写"未知"。 */
    private fun systemFontCount(): Int? =
        runCatching { java.io.File(AssRenderOptions.FONTS_DIR).list()?.size }.getOrNull()

    /** 把期望投给引擎。投递本身**不判断成败**：实际值在下一拍读回来，由状态机决定要不要再投。 */
    private fun applyDesiredSubtitle(desired: DesiredSubtitle) {
        when (desired) {
            is DesiredSubtitle.Position -> {
                if (mpvMode) {
                    val backend = mpv ?: return
                    // null = 这一轨还不在 mpv 的 track-list 里：不猜下标，等下一次信号。
                    val trackId = resolveMpvSubtitleId(backend, desired.position) ?: return
                    backend.selectTrack("sid", trackId)
                    return
                }
                if (playerInstance == null) return
                val stream = resolved?.subtitleStreams?.getOrNull(desired.position)
                applyTrackOverride(C.TRACK_TYPE_TEXT, desired.position, stream)
            }

            DesiredSubtitle.Off -> closeEngineSubtitles()
        }
    }

    /**
     * 不写记忆地关掉引擎侧字幕。
     *
     * 与 [disableSubtitles]（用户动作，会写 [rememberTrack]）分开：[desiredSubtitle] 判出 Off 还有
     * "设置里关掉了""片源没有字幕轨"两种情形，那些都不该顺手往记忆里写一条"用户关过字幕"。
     */
    private fun closeEngineSubtitles() {
        if (mpvMode) {
            mpv?.disableSubtitles()
            return
        }
        val exo = playerInstance ?: return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    /** Debug overlay switch; a screencap cannot capture libmpv's video layer, so this draws on top. */
    fun mpvDebugOverlay(): Boolean = prefs.mpvDebugOverlay

    /**
     * Experimental mpv surface mode for this session. Resolution order: the adb-settable
     * [MPV_SURFACE_MODE_SETTING] override, then the compile-time [MPV_SURFACE_MODE]; once
     * `PlaybackPrefs.mpvSurfaceMode` exists this becomes `normalizeMpvSurfaceMode(prefs.mpvSurfaceMode)`
     * and nothing else changes. Paired with a `key(surfaceMode)` in the screen, so a change rebuilds the
     * view — a Z order or a TextureView/SurfaceView swap cannot be applied to a live window.
     */
    fun mpvSurfaceMode(): String {
        // Pref wins (texture by default: SurfaceView's punch hole is painted over by the app background,
        // so a TextureView is the only mode that composites correctly under Compose).
        val override = readSurfaceModeSetting()
        val mode = normalizeMpvSurfaceMode(override ?: prefs.mpvSurfaceMode)
        val source = if (override != null) "secure(" + MPV_SURFACE_MODE_SETTING + ")" else "prefs(" + prefs.mpvSurfaceMode + ")"
        WbLog.warn(TAG, "libmpv surface mode=" + mode + " source=" + source)
        return mode
    }

    /** adb-settable override, so the four modes need one install instead of four rebuilds. */
    private fun readSurfaceModeSetting(): String? = runCatching {
        Settings.Secure.getString(appContext.contentResolver, MPV_SURFACE_MODE_SETTING)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** Live `plan/vo/vo-configured/video-out-params/hwdec-current/vid/sid` snapshot plus the newest native line. */
    fun mpvDebugLines(): List<String> = mpv?.debugLines().orEmpty()

    fun disableSubtitles() {
        if (released) return
        // An explicit "off" also clears the route inputs: nothing is left to render, so nothing is
        // worth an engine switch on a later load either.
        subtitlesDisabled = true
        subtitlePick = null
        // 新期望（关闭）= 新预算：自动对齐从这一刻起只会维持"关闭"，绝不会把它打开。
        subtitleConvergence.reset()
        rememberTrack()
        if (mpvMode) {
            mpv?.disableSubtitles()
            alignSubtitle(SUB_REASON_MANUAL)
            return
        }
        closeEngineSubtitles()
        WbLog.warn(TAG, "ExoPlayer 关闭字幕：TRACK_TYPE_TEXT disabled")
        alignSubtitle(SUB_REASON_MANUAL)
    }

    /**
     * External subtitles become Media3 text tracks whose group id is the Emby stream index, so the id
     * is matched first; the positional index is only the fallback for demuxer-provided tracks.
     */
    private fun applyTrackOverride(trackType: Int, position: Int, stream: MediaStreamDto? = null): Boolean {
        if (released) return false
        val groups = player.currentTracks.groups.filter { it.type == trackType }
        if (groups.isEmpty()) {
            WbLog.warn(TAG, "轨道切换失败：当前没有 type=" + trackType + " 的轨道组")
            return false
        }
        val byId = stream?.let { candidate ->
            groups.firstOrNull { it.mediaTrackGroup.id == candidate.index.toString() }
        }
        val group = byId ?: groups.getOrNull(position)
        if (group == null) {
            WbLog.warn(TAG, "轨道切换失败：position=" + position + " 超出轨道组数量 " + groups.size)
            return false
        }
        if (!group.isSupported) {
            WbLog.warn(TAG, "轨道切换失败：设备不支持轨道组 " + group.mediaTrackGroup.id)
            return false
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            .build()
        WbLog.warn(
            TAG,
            "轨道切换：type=" + trackType + " group=" + group.mediaTrackGroup.id +
                " by=" + (if (byId != null) "id" else "position") + " index=0",
        )
        return true
    }

    // ---------------------------------------------------------------- loading speed

    /**
     * 加载速度：ticker 每拍都无条件采样一次（播放中也采），把**一个连续序列**喂给 [LoadSpeedSampler]，
     * 相位与速率都从那里来。顶栏那个徽标整段播放里都要有值，不只是装载期间。
     *
     * 序列的取值按优先级两级：
     *  1. 引擎**真读到**的字节累计（mpv：多源自动选出来的那一条，见 [MpvPlayer.byteSourceId]；
     *     ExoPlayer：`bufferedPosition` × 码率）；
     *  2. 一个字节源都读不到时，用"已解码时长 × 码率"推算的平均速率（[BitrateProgressCounter]）。
     *
     * 第 2 条就是"起播只有一条横杠"的兜底：真机上 mpv 的字节属性**可能一个都读不到**，但只要片子
     * 还在往前走，屏幕上就必须有一个合理的滚动数字。它和真源之间的接缝由 [feedCounter] 抹平。
     */
    private fun sampleLoadSpeed() {
        val now = SystemClock.elapsedRealtime()
        val measured = engineBytes()
        val raw = measured ?: estimateBytes(now) ?: 0.0
        val source = if (measured != null) measuredSourceId() else ESTIMATE_SOURCE
        val counter = feedCounter(raw, source)
        val reading = loadSpeedSampler.sample(now, counter)
        // 这一拍的数字是不是"算出来的"：真源读不到就是推算，UI 上要带 ≈。
        val estimated = measured == null
        val rate = reading.bytesPerSec ?: if (estimated) nominalBytesPerSec() else null
        updateLoadSpeed(rate, reading.phase, estimated && rate != null)
        logLoadSpeed(now, counter, reading, estimated, rate)
    }

    /**
     * 换源连续性：采样器比的是相邻两拍的差值，所以每次换源（真源 ↔ 估算、mpv 内部换源）都必须把新序列
     * 的第一个值对到上一拍已经发布出去的那个数上，否则中间的落差会被当成一次荒唐的瞬时增长/倒扣。
     */
    private fun feedCounter(raw: Double, source: String): Double {
        if (counterSource != source || counterPublished.isNaN()) {
            counterOffset = if (counterPublished.isNaN()) -raw else counterPublished - raw
            counterSource = source
        }
        val value = counterOffset + raw
        counterPublished = value
        return value
    }

    /**
     * 诊断行：`测速：phase=MEASURED bytes=127926272 rate=2617245(2.5 MB/s) samples=3 engine=mpv src=cache-speed`。
     *
     * 三种坏法各有自己的读法：`src=none/estimate`（没有可用的真字节源）、bytes 有值而 rate=null
     * （窗口里没有正增长，正在 hold 或这一拍确实没有速率）、samples 一直停在 1（窗口刚被清空）。
     * 走了码率估算时 phase 后面会多一段说明：
     * `测速：phase=UNAVAILABLE（所有字节源不可用，使用码率估算）`。
     */
    private fun logLoadSpeed(
        now: Long,
        counter: Double?,
        reading: LoadSpeedSampler.Reading,
        estimated: Boolean,
        rate: Double?,
    ) {
        if (now - loadSpeedLoggedAt < LOAD_SPEED_LOG_INTERVAL_MS) return
        loadSpeedLoggedAt = now
        val rateText = if (rate == null || !rate.isFinite() || rate <= 0.0) {
            "null"
        } else {
            rate.toLong().toString() + "(" + formatLoadSpeed(rate, estimated) + ")"
        }
        WbLog.warn(
            TAG,
            "测速：phase=" + reading.phase +
                (if (estimated) ESTIMATE_NOTE else "") +
                " bytes=" + (counter?.toLong()?.toString() ?: "null") +
                " rate=" + rateText +
                " samples=" + reading.samples +
                " engine=" + (if (mpvMode) "mpv" else "exo") +
                " src=" + counterSource,
        )
    }

    /** 三态 + 速率 + "这个数字是不是估算"的唯一写入口，值没变就不碰 Compose 状态。 */
    private fun updateLoadSpeed(rate: Double?, phase: LoadSpeedPhase, estimated: Boolean) {
        val shown = rate?.takeIf { it.isFinite() && it > 0.0 }
        if (ui.loadSpeedBytesPerSec == shown && ui.loadSpeedPhase == phase && ui.loadSpeedEstimated == estimated) return
        ui = ui.copy(loadSpeedBytesPerSec = shown, loadSpeedPhase = phase, loadSpeedEstimated = estimated)
    }

    /**
     * 清窗口 + 重新给「连接中…」计时。**唯一调用点是 [load]**（换片）；别处一律不清——窗口一清，
     * 速率至少要再攒一个区间才回得来，这就是"速度又不显示"的另一种坏法。
     */
    private fun resetLoadSpeed() {
        loadSpeedLoggedAt = 0L
        bitrateCounter.reset()
        counterPublished = Double.NaN
        counterOffset = 0.0
        counterSource = ""
        val reading = loadSpeedSampler.reset(SystemClock.elapsedRealtime())
        updateLoadSpeed(reading.bytesPerSec, reading.phase, estimated = false)
    }

    /** 这条流的目标码率（bit/s）；0 = 服务器没报（个别转码会话会缺）。 */
    private fun mediaBitrate(): Long = playbackInfo?.mediaSources?.firstOrNull()?.bitrate ?: 0L

    /**
     * 引擎侧**真读到**的字节累计，null = 一个字节来源都读不到。
     *
     * mpv 那边由 [MpvPlayer] 在多个候选属性之间自己选源并换算成累计字节（`bytesRead` = -1 表示这一拍
     * 全读不到）；ExoPlayer 只有 `bufferedPosition`（毫秒），乘码率换成字节。两个引擎给出的量在播放中
     * 都会往下掉，所以窗口只累加正增长，见 [LoadSpeedSampler]。
     */
    private fun engineBytes(): Double? {
        if (mpvMode) {
            val read = mpv?.bytesRead ?: -1.0
            return if (read >= 0.0) read else null
        }
        val active = playerInstance ?: return null
        val bytesPerSecond = mediaBitrate() / 8.0
        if (bytesPerSecond <= 0.0) return null
        return active.bufferedPosition.coerceAtLeast(0L) / 1000.0 * bytesPerSecond
    }

    /** 真源的名字（日志与换源连续性用）：mpv 具体是哪一条属性，exo 恒为 buffered。 */
    private fun measuredSourceId(): String =
        if (mpvMode) "mpv:" + (mpv?.byteSourceId ?: SpeedSource.NONE.id) else "exo:buffered"

    /**
     * 码率估算的计数器：`已解码时长 × 码率`，但每拍只按**真实经过的时间**前进（见 [BitrateProgressCounter]），
     * 所以用户快进 10 分钟不会被算成一次 10 分钟的下载。码率未知时返回 null。
     */
    private fun estimateBytes(now: Long): Double? {
        val bytesPerSecond = mediaBitrate() / 8.0
        if (bytesPerSecond <= 0.0) return null
        val decodedSeconds = if (mpvMode) {
            mpv?.positionSeconds ?: 0.0
        } else {
            (playerInstance?.currentPosition ?: 0L) / 1000.0
        }
        if (!decodedSeconds.isFinite()) return bitrateCounter.sample(now, 0.0, bytesPerSecond)
        return bitrateCounter.sample(now, decodedSeconds, bytesPerSecond)
    }

    /**
     * 采样器连一个速率都算不出来时（媒体还停在 0 秒：起播刚开始、缓冲中），用一个"合理的数"顶上：
     * 按码率换算的实时速率。**只在播放器确实在拉数据时**给出——暂停 / 播完 / 失败时宁可保留 —
     * 也不凭空报一个没有发生的速率。
     */
    private fun nominalBytesPerSec(): Double? {
        if (ui.ended) return null
        if (!ui.loading && !ui.stalled && !ui.playing) return null
        val bytesPerSecond = mediaBitrate() / 8.0
        return if (bytesPerSecond > 0.0) bytesPerSecond else null
    }

    // ---------------------------------------------------------------- episode neighbours

    /**
     * Loads the series' episode list so 上一集 / 下一集 know whether a neighbour exists. Never blocks the
     * load: both buttons stay disabled until the list arrives, and a failed request leaves them
     * disabled instead of guessing a neighbour out of `indexNumber`.
     */
    private fun refreshEpisodeNeighbours(item: ItemDto, id: String) {
        val seriesId = item.seriesId?.takeIf { it.isNotBlank() }
        episodes = emptyList()
        if (item.type != "Episode" || seriesId == null) return
        scope.launch {
            val list = try {
                repository.episodes(seriesId)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                WbLog.warn(TAG, "获取剧集列表失败，上一集/下一集保持禁用", t)
                emptyList()
            }
            if (released || itemId != id) return@launch
            episodes = list.sortedWith(
                compareBy({ it.parentIndexNumber ?: 0 }, { it.indexNumber ?: 0 }),
            )
            val index = episodes.indexOfFirst { it.id == id }
            ui = ui.copy(
                hasPrevious = index > 0,
                hasNext = index >= 0 && index < episodes.lastIndex,
            )
        }
    }

    /** Neighbour of the playing episode inside [episodes]; null for movies and at either end. */
    private fun episodeNeighbour(offset: Int): ItemDto? {
        val current = currentItem ?: return null
        if (current.type != "Episode") return null
        val index = episodes.indexOfFirst { it.id == current.id }
        if (index < 0) return null
        return episodes.getOrNull(index + offset)
    }

    private fun startEpisode(id: String) {
        countdownJob?.cancel()
        pendingNextUp = null
        // 收尾要在下面清掉 ui.ended 之前：自动连播这条路是"上一集看到片尾"，Stop 的
        // PlayedToCompletion 必须如实为 true。[startLoad] 里还会再调一次，但那时已经没有
        // 可收尾的会话（stopReported 守卫），不会重复发 Stop。
        closePreviousSession(SessionSwitchReason.EPISODE)
        ui = ui.copy(
            ended = false,
            nextUpTitle = null,
            countdown = 0,
            positionMs = 0L,
            bufferedMs = 0L,
            playing = false,
            hasPrevious = false,
            hasNext = false,
        )
        startLoad(id, 0L, SessionSwitchReason.EPISODE)
    }

    // ---------------------------------------------------------------- backdrop

    /**
     * Backdrop of the current item — the series' artwork for episodes — else its own poster.
     *
     * 起播那一层只要 480px 宽的缩略图（[BACKDROP_STARTUP_WIDTH]）：它铺满 1080p 全屏之后要被 55%
     * 的暗层盖住、还要模糊，谁也看不出差别，但解码量和上传给 GPU 的纹理小了将近 10 倍 ——
     * 起播那几百毫秒里，全屏大图解码本身就是一次可感知的停顿。
     */
    fun backdropUrl(): String? {
        val item = currentItem ?: return null
        val backdrop = runCatching {
            repository.imageUrlFor(item, "Backdrop", BACKDROP_STARTUP_WIDTH, null)
        }.getOrNull()
        if (!backdrop.isNullOrBlank()) return backdrop
        return runCatching { repository.imageUrlFor(item, "Primary", BACKDROP_STARTUP_WIDTH, null) }
            .getOrNull()
    }

    // ---------------------------------------------------------------- next up

    private fun handleEnded() {
        val item = currentItem
        val seriesId = item?.seriesId
        // B1：应用不在前台就不迁移下一集 —— 免得用户切回来时已经在播第三集了。只给一行提示。
        if (!foreground) {
            ui = ui.copy(ended = true, nextUpTitle = null, countdown = 0)
            WbLog.warn(TAG, "到片尾但应用不在前台：不自动播放下一集（当前 itemId=" + itemId + "）")
            showNotice("已到片尾（应用不在前台，未自动播放下一集）")
            return
        }
        val wantsNext = item != null && item.type == "Episode" && prefs.autoPlayNext && !seriesId.isNullOrBlank()
        if (!wantsNext) {
            ui = ui.copy(ended = true, nextUpTitle = null, countdown = 0)
            return
        }
        ui = ui.copy(ended = true, nextUpTitle = null, countdown = COUNTDOWN_SECONDS)
        scope.launch {
            val next = try {
                // The server may hand back the episode we just finished; never auto-play it again.
                repository.nextUp(seriesId!!, 2).firstOrNull { it.id != itemId }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                WbLog.warn(TAG, "获取下一集失败", t)
                null
            }
            if (released) return@launch
            if (next == null) {
                ui = ui.copy(ended = true, nextUpTitle = null, countdown = 0)
                return@launch
            }
            pendingNextUp = next
            ui = ui.copy(ended = true, nextUpTitle = next.name, countdown = COUNTDOWN_SECONDS)
            startCountdown()
        }
    }

    private fun startCountdown() {
        // B1：前台守卫与倒计时共用同一个判据，两条路都不会"偷偷换集"。
        if (!foreground) return
        countdownJob?.cancel()
        countdownJob = scope.launch {
            var remaining = COUNTDOWN_SECONDS
            while (remaining > 0 && !released) {
                ui = ui.copy(countdown = remaining)
                delay(1_000L)
                remaining--
            }
            if (!released && pendingNextUp != null) {
                ui = ui.copy(countdown = 0)
                playNextNow()
            }
        }
    }

    // ---------------------------------------------------------------- teardown

    fun release() {
        if (released) return
        reportStopNow()
        released = true
        loadJob?.cancel()
        progressJob?.cancel()
        tickerJob?.cancel()
        countdownJob?.cancel()
        releaseMpv()
        playerInstance?.let { active ->
            active.removeListener(playerListener)
            active.release()
        }
        playerInstance = null
        // 与 player 成对：player.release() 之后不会再有 AssRenderer 来喂 setVideoTime，
        // 这时才收 ASS 的 native 资源。顺序反过来会在释放后仍被帧时钟踩到。
        assPipeline?.release()
        assPipeline = null
        PlayerTrace.stop()
        scope.cancel()
    }

    // ---------------------------------------------------------------- helpers

    private fun titleOf(item: ItemDto): String {
        val series = item.seriesName
        if (item.type == "Episode" && !series.isNullOrBlank()) {
            val season = item.parentIndexNumber
            val episode = item.indexNumber
            val tag = if (season != null && episode != null) " S" + season + "E" + episode else ""
            return series + tag + " · " + item.name
        }
        return item.name
    }

    /**
     * A：音频能力的**一次**判定（每场播放一次；判定本体是纯函数 [AudioCapability.decide]）。
     *
     * 结论只落在两个字段上：[audioCapabilityUnplayable] 交给引擎阶梯（[EngineLadder.decide] 的
     * audioUnplayable，一条都解不了 → mpv），[audioCapabilityShift] 交给轨道套用（部分可解 → 默认音轨
     * 挪到能解的那一条）。两行日志由判定结果自带（`音频能力：…`），这里不另拼文案。
     *
     * 解码器清单读不到时整段跳过：**读不到清单不等于"都解不了"**，不能把整机判成静音。
     */
    private fun resolveAudioCapability(playback: ResolvedPlayback) {
        audioCapabilityUnplayable = false
        audioCapabilityShift = null
        audioCapabilityUsesFfmpeg = false
        // 扩展加载失败（.so 没进包 / ABI 不匹配）→ 退回只按 MediaCodecList 判定，并在日志里标明。
        val ffmpeg = ffmpegStatus.available
        if (!ffmpeg) WbLog.warn(TAG, FfmpegAudioExtension.unavailableLog())
        if (!DeviceAudioDecoders.available) return
        val tracks = playback.audioStreams.map { AudioCapability.Track(it.codec, it.isDefault) }
        val decision = AudioCapability.decide(
            tracks,
            // 可解 = 本机硬解 **或** FFmpeg 扩展软解。少了后半句，F1 的 E-AC3 又会被判成不可解 → mpv。
            isDecodable = { codec ->
                DeviceAudioDecoders.canDecode(codec) || FfmpegAudioExtension.supports(codec, ffmpeg)
            },
            // 只有扩展能解的那几条：日志与"音频=FFmpeg软解"读的就是它。
            isFfmpegOnly = { codec ->
                FfmpegAudioExtension.supports(codec, ffmpeg) && !DeviceAudioDecoders.canDecode(codec)
            },
        )
        audioCapabilityUnplayable = decision.useMpv
        audioCapabilityShift = decision.defaultIndex
        audioCapabilityUsesFfmpeg = decision.usesFfmpeg
        decision.log?.let { WbLog.warn(TAG, it) }
    }

    /**
     * A：解码策略的一次判定（每场播放一次；判定本体是纯函数 [DecodeStrategy.decide]）。
     *
     * 三个输入：这一场是不是 4K/HDR（[HighLoadVideo]）、音轨是否可解（[resolveAudioCapability] 的
     * [audioCapabilityUnplayable]）、mpv 的硬件档这台机器上行不行（[mpvHardwareUsable]）。结论落在：
     *  - [decodeStrategy]：引擎 / 音频 / 静音 / 界面提示，日志与诊断页共用；
     *  - [exoAudioMuted]：静音那一场要把 ExoPlayer 的音轨关掉（否则它会为解不了的音轨报 4003，
     *    把一次"已经能出画的硬件视频"再变成一次换引擎）。
     *
     * 日志一行，需求写死的字段全在：[DecodeStrategy.LOG_PREFIX] + summary。
     */
    private fun resolveDecodeStrategy() {
        highLoadVideo = HighLoadVideo.isHighLoad(width = null, height = videoHeight(), videoRange = null)
        // 本单的核心判据：这条片源到底能不能硬件解（H.264 High 10 / 位深 >= 10 → 只能软解）。
        // 一遍判定、两个落点：引擎阶梯（[EngineLadder]）与 mpv 参数（[MpvPlayer.forceSoftwareDecode]）。
        val stream = videoStream()
        val verdict = VideoDecodeSupport.verdictOf(stream)
        videoProfile = stream?.profile
        videoBitDepth = VideoDecodeSupport.effectiveBitDepth(stream?.profile, stream?.bitDepth)
        videoSoftwareRequired = verdict is VideoDecodeVerdict.SoftwareRequired
        when (val checked = verdict) {
            is VideoDecodeVerdict.SoftwareRequired -> WbLog.warn(TAG, checked.log)
            VideoDecodeVerdict.Unknown -> WbLog.warn(
                TAG,
                VideoDecodeSupport.LOG_PREFIX + "字段缺失（profile=" + VideoDecodeSupport.profileText(videoProfile) +
                    " bitDepth=" + (videoBitDepth ?: "?") + " codec=" + (stream?.codec ?: "?") +
                    "）→ 判定未知，按既有阶梯走，运行期兜底（首帧超时/解码失败 → mpv 软解）",
            )

            VideoDecodeVerdict.HardwareLikely -> WbLog.warn(
                TAG,
                VideoDecodeSupport.LOG_PREFIX + "profile=" + VideoDecodeSupport.profileText(videoProfile) +
                    " bitDepth=" + (videoBitDepth ?: "?") + " → 硬件解码可用（按既有阶梯）",
            )
        }
        val hardware = mpvHardwareUsable()
        // 诊断面板重建"解码策略"那一行时要复用的输入（引擎换成真实的那一个，其余不动）。
        decodeStrategyHardwareUsable = hardware
        // 需求第 2 条的那一行，每场播放一次（不论最后是否真的进了 mpv）：真机上一眼能看出"这次没再去
        // 试硬件档，是因为记忆里有结论"。memory 为 null（旧结论作废/没量过）时不打 —— 那正是重探那一轮。
        if (hardwareMemoryVerdict() == false) {
            WbLog.warn(TAG, MpvHardwareMemory.skipDecisionLine(hardwareMemoryStamp()))
        }
        val decision = DecodeStrategy.decide(
            highLoadVideo = highLoadVideo,
            audioPlayable = !audioCapabilityUnplayable,
            mpvHardwareUsable = hardware,
            // 可解但是靠 FFmpeg 扩展软解：引擎仍是 EXO、仍不静音，只是音频一栏换成 FFmpeg软解。
            ffmpegAudio = audioCapabilityUsesFfmpeg,
        )
        decodeStrategy = decision
        exoAudioMuted = decision.muted
        WbLog.warn(
            TAG,
            decision.log +
                "（视频=" + videoLabel() +
                " mpv 硬件档依据：pinned=" + (mpvPinnedPlanNow() ?: "无（版本戳不匹配或未固化）") +
                " mpvVideoSupported 本版本=" + (mpvVideoSupportedNow()?.toString() ?: "未知") +
                " 本场回退过=" + mpvFallbackUsed + "）",
        )
        // 4K/HDR + 服务器没有转码权限：这一场没有任何"降码率"的余地，起播日志必须写明 ——
        // 否则下一个人会继续在引擎参数里找原因（需求：直连 4K 时单独一行）。
        DirectPlayNotice.line(
            highLoadVideo = highLoadVideo,
            playMethod = resolved?.playMethod,
            supportsTranscoding = resolved?.supportsTranscoding == true,
        )?.let { line -> WbLog.warn(TAG, line) }
    }

    /**
     * mpv 硬件解码档这台机器上行不行：`true` 可用 / `false` 曾失败 / `null` 未探测（允许本轮重探）。
     *
     * 两份输入都是已有的持久化事实（固化方案 + 画面结论，且都按版本戳过滤过），不新增偏好：
     * 固化方案是**软件档**说明那次探测里硬件档全都失败了；`mpvVideoSupported=false` 则是整条阶梯都没出画面。
     */
    private fun mpvHardwareUsable(): Boolean? {
        // 本场已经从 mpv 退回来过：这一次别再送进去（与引擎阶梯的 fallbackUsed 闸门同源）。
        if (mpvFallbackUsed) return false
        // 本机量到的记忆优先：它比"固化方案是不是软件档"更直接，而且带版本戳（升级自动作废）。
        hardwareMemoryVerdict()?.let { return it }
        return VoPlans.hardwareVerdict(mpvPinnedPlanNow(), mpvVideoSupportedNow())
    }

    /**
     * ExoPlayer（系统 MediaCodec）能不能解这一片的视频轨（日志/判据用，见 [VideoCapability]）。
     * 判据保守：认不出的编码按解得了处理。
     */
    private fun exoVideoDecodable(): Boolean = DeviceVideoDecoders.canDecode(videoStream()?.codec)

    /** 本场视频轨的编码名（日志/改判文案用）。 */
    private fun videoCodecName(): String? = videoStream()?.codec

    /** 片源视频轨的高度：Emby 的 `MediaStreams[].Height`（4K 幅面判据，见 [HighLoadVideo]）。 */
    private fun videoHeight(): Int? = videoStream()?.height

    private fun videoStream(): MediaStreamDto? =
        playbackInfo?.mediaSources?.firstOrNull()?.mediaStreams
            ?.firstOrNull { stream -> stream.type?.equals("video", ignoreCase = true) == true }

    /** 日志用：这一场的视频轨概况（4K/HDR 判据读的就是它）。 */
    private fun videoLabel(): String {
        val stream = videoStream() ?: return "无视频轨"
        return "h=" + (stream.height ?: "?") + " codec=" + (stream.codec ?: "?")
    }

    /** AC3/EAC3/DTS/TrueHD/MLP：同一张识别表也用于"轨道报告了不可解音轨 → 切 mpv"那条回退。 */
    private fun hasUnsupportedAudio(streams: List<MediaStreamDto>): Boolean =
        streams.any { stream -> unsupportedAudioCodec(stream.codec.orEmpty()) != null }

    /**
     * Media3 source for one resolved stream plus every external subtitle Emby offers for it. The
     * subtitle MIME type decides which parser Media3 uses, so `.ass/.ssa` maps to `text/x-ssa`
     * (`SsaParser` from media3-extractor), `.srt` to subrip and `.vtt` to WebVTT.
     */
    private fun mediaItemFor(playback: ResolvedPlayback): MediaItem {
        val builder = MediaItem.Builder().setUri(playback.url)
        // C：media3 只在轨道带 DEFAULT 位（或命中首选语言）时才选中一条字幕，Emby 没标默认轨的片源
        // 于是默认"没有字幕"。所以默认选谁在这里先算一次（[DefaultSubtitle] 的语言优先级表：
        // 记忆 > 中文优先 > 英日韩 > 第一条），拿到的这一条才带 SELECTION_FLAG_DEFAULT。
        // 服务器的 IsDefault **不**在这一步参与判定 —— 它只是这一集压制时的选择，不是观众的偏好；
        // 上一轮"有标记就跳过判定、直接让服务器那条当默认"的做法已删。
        val autoDefault = defaultSubtitlePosition(playback.subtitleStreams)
        val subtitles = playback.subtitleStreams.mapIndexedNotNull { index, stream ->
            val autoFlag = if (index == autoDefault) C.SELECTION_FLAG_DEFAULT else 0
            subtitleConfiguration(stream, autoFlag)
        }
        if (subtitles.isNotEmpty()) builder.setSubtitleConfigurations(subtitles)
        return builder.build()
    }

    /** @param autoDefaultFlag 默认字幕那一格（见 [mediaItemFor]）；0 = 不是默认选中的那条。 */
    private fun subtitleConfiguration(
        stream: MediaStreamDto,
        autoDefaultFlag: Int = 0,
    ): MediaItem.SubtitleConfiguration? {
        val raw = stream.deliveryUrl?.takeIf { it.isNotBlank() } ?: return null
        val url = absoluteMediaUrl(raw)
        val mimeType = subtitleMimeType(stream, url)
        if (mimeType == null) {
            WbLog.warn(TAG, "跳过无法识别格式的外挂字幕：" + redactedUrl(url))
            return null
        }
        subtitleUrlById[stream.index.toString()] = redactedUrl(url)
        // 内嵌 + 外挂 ASS 并存时的默认选中：
        //  - 外挂 ASS 一律强制 SELECTION_FLAG_DEFAULT（字幕开关打开时）。它现在走的是 libass 那条
        //    通道，默认选中就该落在它身上；原来只在 stream.isDefault 时给，片源把 default 记在内嵌轨
        //    上（本片源 sid=1）时外挂这条根本没有机会被选中。
        //  - 服务器的 IsDefault 不再单独给这个位：默认选谁是 [DefaultSubtitle] 算出来的那一条
        //    （[autoDefaultFlag]），有判定的片源上就只认它，否则"英文默认轨 + 中文字幕"仍然会选中英文。
        //  - 内嵌轨的 DEFAULT 位来自 mkv 容器的 flag 位，SubtitleConfiguration 改不动它；"内嵌让位"
        //    由 [preferExternalAss] 用一次轨道 override 完成。
        val ass = AssSubtitlePolicy.isAssMime(mimeType, stream.codec)
        if (ass && prefs.subtitlesEnabled) {
            WbLog.warn(
                TAG,
                "外挂 ASS 强制默认：id=" + stream.index + " label=" + (stream.displayTitle ?: "-") +
                    " lang=" + (stream.language ?: "-") + " → SELECTION_FLAG_DEFAULT",
            )
        }
        val builder = MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setMimeType(mimeType)
            .setId(stream.index.toString())
            .setSelectionFlags(
                if (prefs.subtitlesEnabled && ass) C.SELECTION_FLAG_DEFAULT else autoDefaultFlag,
            )
        stream.language?.takeIf { it.isNotBlank() }?.let { language -> builder.setLanguage(language) }
        stream.displayTitle?.takeIf { it.isNotBlank() }?.let { title -> builder.setLabel(title) }
        WbLog.warn(
            TAG,
            "ExoPlayer 外挂字幕：" + mimeType + " lang=" + stream.language + " id=" + stream.index +
                " url=" + redactedUrl(url),
        )
        return builder.build()
    }

    /**
     * Media3's parsers decide what can be side-loaded: `SsaParser` for ASS/SSA, subrip, WebVTT, TTML
     * and `PgsParser` for a standalone `.sup`. DVD/VobSub needs an `.idx`+`.sub` pair and MicroDVD
     * has no parser at all, so those are skipped with a log instead of producing a dead track.
     */
    private fun subtitleMimeType(stream: MediaStreamDto, url: String): String? {
        when (url.substringBefore('?').substringAfterLast('.', "").lowercase()) {
            "ass", "ssa" -> return MimeTypes.TEXT_SSA
            "srt", "subrip" -> return MimeTypes.APPLICATION_SUBRIP
            "vtt", "webvtt" -> return MimeTypes.TEXT_VTT
            "ttml", "dfxp" -> return MimeTypes.APPLICATION_TTML
            "sup" -> return MimeTypes.APPLICATION_PGS
        }
        return when (stream.codec?.lowercase()) {
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "subrip", "srt" -> MimeTypes.APPLICATION_SUBRIP
            "webvtt", "vtt" -> MimeTypes.TEXT_VTT
            "ttml" -> MimeTypes.APPLICATION_TTML
            "pgs", "pgssub", "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS
            else -> null
        }
    }

    /**
     * The global subtitle switch, applied before the first track is picked. [subtitleConfiguration]
     * builds external tracks with `SELECTION_FLAG_DEFAULT`, so disabling the track type is what turns
     * "subtitles off" into actually no subtitles instead of the default track.
     */
    private fun applySubtitlePreference() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !prefs.subtitlesEnabled)
            .build()
    }

    /**
     * 静音那一场的音轨开关（[exoAudioMuted]）：把 ExoPlayer 的音频轨整类禁用。
     *
     * 为什么必须显式关掉而不是"让它自己失败"：音轨本机解不了，ExoPlayer 会先报 4003
     * （[AudioFallback.AUDIO_DECODE_ERROR_CODE]），那条回退会把整场再送去 mpv —— 而这一次选 ExoPlayer
     * 的全部理由就是"4K/HDR 只能用硬件视频"。关掉音轨之后视频照常硬解，界面上的提示说明为什么没声音。
     */
    private fun applyExoAudioMute() {
        val muted = exoAudioMuted
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
            .build()
        if (muted) {
            WbLog.warn(
                TAG,
                "ExoPlayer 音频轨已禁用（本机没有这条音轨的解码器，保硬件视频）：" + DecodeStrategy.MUTED_HINT +
                    "；解码策略=" + (decodeStrategy?.summary ?: "-"),
            )
        }
    }

    /**
     * External subtitles in the shape libmpv wants. Only streams Emby serves by URL qualify: an
     * embedded track has no `deliveryUrl` and already lives inside the container mpv is reading.
     */
    private fun mpvSubtitleFiles(playback: ResolvedPlayback): List<MpvSubtitleFile> =
        playback.subtitleStreams.mapNotNull { stream ->
            stream.deliveryUrl?.takeIf { it.isNotBlank() }?.let { raw ->
                MpvSubtitleFile(
                    url = absoluteMediaUrl(raw),
                    title = stream.displayTitle.orEmpty(),
                    lang = stream.language.orEmpty(),
                )
            }
        }

    /** Emby hands out relative delivery URLs; both engines need them absolute and authorised. */
    private fun absoluteMediaUrl(raw: String): String {
        val trimmed = raw.trim()
        val root = apiBase.trimEnd('/')
        val absolute = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed

            trimmed.startsWith("/") -> root + trimmed
            else -> "$root/$trimmed"
        }
        // 同源：服务器自带的 api_key 可能是上一份 token（静默重登之后），一律刷成当前会话 token，
        // 缺了就补上 —— 外挂字幕与封面走同一条路，两个引擎拿到的都是**当下**可用的地址。
        // 跨源：原样返回（签名地址不能动）。
        if (!PlaybackAuth.sameOrigin(absolute, apiBase)) return absolute
        return PlaybackAuth.ensureUrlToken(absolute, sessionTokenNow()).url
    }

    /**
     * 请求 URL 去掉令牌，但**保留** MediaSourceId / PlaySessionId 这类参数。
     *
     * 旧实现把整个 query 丢掉，正好把定位 400 需要的那两个字段一起丢了：
     * logcat 里只剩一个 /videos/xxx/original.mkv，看不出坏的是哪个参数。
     */
    private fun redactedUrl(url: String): String {
        if (url.isBlank()) return "(空)"
        // 打码规则只有一份（[PlaybackAuth.redact]），403 取证行、诊断面板与这里的 logcat 不会各说一套。
        return PlaybackAuth.redact(url)
    }

    /**
     * A failed `load()`: the server's own message is the useful one, anything else is generic.
     *
     * 4xx 的响应体由 EmbyTransport 记在 tag=EmbyTransport（同一行带 URL，可以和这里的 Player 行对上），
     * 这里补一条 Player 侧的结论：状态码 + 失败发生在哪一步。
     */
    private fun describeLoadFailure(t: Throwable): String {
        if (t is EmbyException) {
            WbLog.warn(TAG, "加载/播放信息失败：http=" + t.statusCode + " itemId=" + itemId + " msg=" + t.message, t)
            return t.message ?: "无法加载这个视频"
        }
        WbLog.warn(TAG, "加载失败（非 EmbyException）：itemId=" + itemId, t)
        return "无法加载这个视频，请稍后重试"
    }

    /** Maps Media3's error codes onto something the viewer can act on. */
    private fun describePlaybackFailure(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "连不上服务器，请检查网络后重试"

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "服务器拒绝了播放请求，请重试"

        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "视频格式不受支持"

        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED -> "这台设备无法解码这个视频格式"

        else -> "播放出错了，可以重试或返回"
    }

    private companion object {
        const val TAG = "Player"

        /**
         * PlaybackInfo 的等待上限：超过就报「播放信息获取超时」，绝不用空字段去拼流地址。
         * 3s 覆盖局域网/反代正常抖动，又比用户对「按了没反应」的忍耐短。
         */
        const val PLAYBACK_INFO_TIMEOUT_MS = 3_000L

        /**
         * 二次 PlaybackInfo（带 MediaSourceId）的等待上限。
         *
         * 比第一次短得多：它是"更好一点"的追加请求，不是起播的必要条件 —— 超过 2s 就当作没问，
         * 用第一次的响应照旧起播，用户最多损失一个版本准确性，绝不因此多等一轮超时。
         */
        const val SECOND_PLAYBACK_INFO_TIMEOUT_MS = 1_200L

        /**
         * How much playback has to be buffered before playback starts, and after a rebuffer. Both stay at
         * the Media3 defaults on purpose: these are the two numbers the viewer waits on, so raising them
         * to smooth playback would pay for smoothness with a later first frame.
         */
        const val EXO_BUFFER_FOR_PLAYBACK_MS = 1_000
        const val EXO_BUFFER_FOR_REBUFFER_MS = 2_000

        /** UI tick while playing. */
        const val TICK_MS = 300L

        // 旧的 1.5s "按键重复合并窗口"已经删掉：合并现在发生在屏幕侧（PlayerScreen.SEEK_COMMIT_DELAY_MS
        // 的 220ms 防抖），按住期间只有本地预览在走，键一停才 seekTo 一次。

        const val COUNTDOWN_SECONDS = 10

        /** The unsupported-audio hint outlives a plain notice: it points at a setting. */
        const val AUDIO_HINT_MS = 6_000L

        /** B4：跳过片头/片尾那一行提示的存活时间（需求：3 秒消失）。 */
        const val NOTICE_HOLD_MS = 3_000L

        /**
         * 起播阶段的 ticker（也就是采样）周期：200ms 一拍，第一份"x.x MB/s"才来得及在起播的
         * 几百毫秒里出现；稳定后回到 [TICK_MS]。
         *
         * 窗口容量、hold 与「连接中…」的超时都在 [LoadSpeedSampler] 里，这里一个都不放：
         * 采样节奏与判定规则必须来自同一处，否则又会回到"ticker 按 200ms 跑、判定按 600ms 卡"。
         */
        const val LOAD_SPEED_SAMPLE_STARTUP_MS = 200L

        /** `测速：` 诊断行每秒最多一行。 */
        const val LOAD_SPEED_LOG_INTERVAL_MS = 1_000L

        /** 码率估算这条兜底路的来源名：日志里和真源（mpv:xxx / exo:buffered）区分开。 */
        const val ESTIMATE_SOURCE = "estimate"

        /** 所有字节源都读不到时，打在 `测速：` 行 phase 后面那句说明。 */
        const val ESTIMATE_NOTE = "（所有字节源不可用，使用码率估算）"

        /** Backdrop width requested for the loading screen; the panel behind it is a crop anyway. */
            /** 起播背景图（加载圈那一层）：480 够铺满且被暗层+模糊盖住，解码量只有 1280 的七分之一。 */
        const val BACKDROP_STARTUP_WIDTH = 480

        const val AUDIO_UNSUPPORTED_HINT = "该片源音频格式设备不支持，可在设置里开启强制转码"

        /** [PlaybackPrefs.playerEngine] value that selects the bundled libmpv. */
        const val ENGINE_MPV = EngineLadder.ENGINE_MPV

        /**
         * [PlaybackPrefs.playerEngine] value that forces ExoPlayer for every item — except items whose
         * subtitle takes the ASS route, which outranks this pref (see [decideEngine]).
         */
        const val ENGINE_EXO = EngineLadder.ENGINE_EXO

        /**
         * ExoPlayer 的"解不出来"族：命中就值得用 mpv 重试一次（libmpv/ffmpeg 的解码器是另一套）。
         * 音频 codec 不可解（AC3/EAC3/DTS/TrueHD/MLP）走的就是其中一个。
         */
        val DECODING_ERROR_CODES = setOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            // 解码器建不起来（这台设备根本没有这个 codec 的解码器）：同一族的"解不出来"。
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )

        /** mpv `track-list/N/type` value of the audio tracks (字幕走 SubtitleTrackMapping 的特征映射). */
        const val MPV_TRACK_AUDIO = "audio"

        /** 字幕对齐的触发时机（进收敛日志的 `原因=`）：两处引擎事件、首帧、以及用户手动改。 */
        const val SUB_REASON_TRACKS = "tracks"
        const val SUB_REASON_MPV_TRACKS = "mpv track-list"
        const val SUB_REASON_FIRST_FRAME = "首帧"
        const val SUB_REASON_MANUAL = "手动"
    }
}

/** libmpv reports positions in seconds; everything on this side of the surface is milliseconds. */
private fun secondsToMillis(value: Double): Long =
    if (value.isFinite() && value > 0.0) (value * 1000.0).toLong() else 0L

/** One-decimal seconds for the logs, e.g. `1752.1s`; a non-finite or negative read is `?s`. */
private fun seconds(value: Double): String =
    if (value.isFinite() && value >= 0.0) String.format(java.util.Locale.US, "%.1fs", value) else "?s"

/**
 * 引擎判定阶梯的纯逻辑：**顺序即需求**，所以顺序只在这里写一遍：
 * **ASS 路由 > 用户强制引擎 > 默认 ExoPlayer > mpv 能力兜底**。
 *
 * 抽出来是为了可测：[PlayerViewModel] 那侧离不开真实的 Context/ServiceLocator/ExoPlayer，进不了单测，
 * 而这里两条顺序都被改回去过一次：
 *  - ASS 排在用户强制引擎之前（改回去的后果：用户手动选了 ExoPlayer，ASS 字幕就只剩文字、没有排版）；
 *  - 默认引擎是 ExoPlayer（见 [REASON_DEFAULT_EXO] 的注释，改回 mpv 的后果是起播慢约 2s）。
 * 原因文案也从这里取，判定与日志不会各说一套。
 */
internal object EngineLadder {

    /** [PlaybackPrefs.playerEngine] value that selects the bundled libmpv (one definition, in the data layer). */
    const val ENGINE_MPV = PLAYER_ENGINE_MPV

    /** [PlaybackPrefs.playerEngine] value that forces ExoPlayer — unless the ASS route outranks it. */
    const val ENGINE_EXO = PLAYER_ENGINE_EXOPLAYER

    /**
     * 1 级命中的原因：一眼看出这一次是 ASS 越过了强制引擎。
     * 文案里"优先于强制引擎"是刻意留的——它解释的是顺序，不是巧合。
     */
    const val REASON_ASS = "ASS+assPreferMpv（优先于强制引擎）"

    /**
     * 夹在 1 级与 2 级之间的一道兜底：音频能力兜底 —— 片源里**没有一条**能由本机解码器解开的音轨，
     * 交给 mpv 软解。文案与 [AudioCapability.mpvFallbackLog] 那行配套：一行说"为什么换引擎"，
     * 一行说"换的依据"。
     */
    const val REASON_AUDIO_MPV = "音频无可用编码（mpv 软解兜底）"

    /**
     * 音频兜底里"宁可无声也要有画"的那一支：音轨本机解不了 + 这是 4K/HDR + mpv 硬件档在这台机器上
     * **确实失败过**。此时走 mpv 只会得到"4K 软件解码 + 软件音频"= 有声音、画面卡死；改走 ExoPlayer
     * 的硬件视频并关掉音轨（[DecodeStrategy.MUTED_HINT] 会告诉用户为什么没声音）。
     */
    const val REASON_AUDIO_MUTED = "音频无可用编码（4K/HDR 保硬件视频，静音）"

    /** 2 级：设置里显式选了 ExoPlayer（标记见 [PlaybackPrefs.playerEngineChosen]）。 */
    const val REASON_FORCED_EXO = "enginePref=" + ENGINE_EXO + "（用户显式选择）"

    /** 2 级：设置里显式选了 mpv —— 只有那枚"用户选过"的标记才让存储值算数，见 [REASON_DEFAULT_EXO]。 */
    const val REASON_FORCED_MPV = "enginePref=" + ENGINE_MPV + "（用户显式选择）"

    /**
     * 3 级：设置里没选过引擎时的默认值 —— **ExoPlayer**，不是 mpv。
     *
     * 依据是同一台真机的实测（versionCode=14，同一条 deep link）：
     *  - ExoPlayer：prepare→首帧 2848ms / 5244ms（两次）；
     *  - 内置 mpv：起播总耗时 5525ms、loadfile→首帧 4707ms（v13 参数），调到 v14 更差的 7588ms / 6404ms。
     * mpv 慢的原因是硬解用不上：本机 mediacodec-copy 出不了画面，mpv 只能软解；ExoPlayer 走的是系统
     * MediaCodec。所以默认引擎必须是 ExoPlayer —— 别再把默认改回 mpv（那等于每场起播白扔两秒）。
     *
     * mpv 仍然是三件事的唯一承载者：ASS/SSA（libass 排版/特效）、AC3/DTS 这类设备解不了的音轨、
     * 以及 ExoPlayer 在 3xx/4xx 与解码失败时报出来的那一次保位置重建（PlayerViewModel.retryOnMpv）。
     */
    const val REASON_DEFAULT_EXO = "默认ExoPlayer（未选择过引擎）"

    /** 4 级：这一场已经从 mpv 回退过一次，别再进去。 */
    const val REASON_FALLBACK_USED = "fallbackUsed=true"

    /** A7 崩溃守卫：上次原生崩溃发生在 libmpv 播放中，这一轮不给 mpv 任何入口。 */
    const val REASON_CRASH_GUARD = "崩溃守卫：上次原生崩溃发生在播放中（本轮不启用 mpv）"

    /**
     * 1.5 级：**本片源只能软件解码**（H.264 High 10 / 位深 >= 10，本机没有硬件解码器，判定见
     * [VideoDecodeSupport]）。
     *
     * 排在 ASS 路由之后、其余每一级之前，因为它不是"选哪个更好"，而是"Exo 这条链路根本出不了画面"：
     * Exo 只有 FFmpeg **音频**扩展，视频只能走系统 MediaCodec，而 AVC 硬解只到 High 8-bit。
     * mpv 上一次就要用软件解码（`hwdec=no` + 跳过硬件档探测），那 2 秒的硬件档探测正是用户看到的
     * "卡在加载界面"。
     */
    const val REASON_SOFTWARE_VIDEO = "视频只能软解（10-bit H.264 无硬件解码器）→ mpv 软件解码（跳过硬件探测）"

    /** ASS 闸门给出的第一个理由：这一场没回退过，直接按 ASS 优先交给 libmpv。 */
    const val ASS_REASON_FIRST = "ASS优先"

    /** 本场已经回退过一次，用的还是 ASS 自己那一次重试额度（[AssGate]，与两个方向闸门分开计数）。 */
    const val ASS_REASON_RETRY = "ASS重试"

    /**
     * ASS 闸门的结论：`route` 非空表示这一场交给 libmpv（值就是日志里的原因，见 [ASS_REASON_FIRST] /
     * [ASS_REASON_RETRY]），否则 `deny` 说明为什么只能降级到 ExoPlayer + SsaParser。两者恰好一个非空。
     */
    data class AssGate(val route: String?, val deny: String?)

    /**
     * ASS 目标轨交给 libmpv 的闸门。放在这里和阶梯同一份逻辑：ASS 的优先级是需求，不是巧合。
     *
     *  - 本版本已量到 `mpvVideoSupported=false`：这台设备真的出不了画面，ASS 也只能降级；
     *  - 这一场没回退过：给 [ASS_REASON_FIRST]；
     *  - 回退过一次但 ASS 重试还没用掉：给 [ASS_REASON_RETRY] —— 一次瞬态的 Surface 超时不该把整场
     *    ASS 降级成基础样式，libass 的排版值这一次重试；
     *  - 重试也用掉了：降级。两个方向各一次 + ASS 自己一次，任何一条流最多三跳就停在能放的那一个引擎上。
     */
    fun assGate(
        mpvSupportedNow: Boolean?,
        fallbackUsed: Boolean,
        assRetryUsed: Boolean,
        supportStamp: String,
    ): AssGate {
        if (mpvSupportedNow == false) {
            return AssGate(null, "mpvVideoSupported=false（版本戳=" + supportStamp + "，内置 MPV 出不了画面）")
        }
        if (!fallbackUsed) return AssGate(ASS_REASON_FIRST, null)
        if (!assRetryUsed) return AssGate(ASS_REASON_RETRY, null)
        return AssGate(null, "本场已回退过且 ASS 重试已用掉")
    }

    /**
     * @param assRouted 1 级：目标轨是 ASS/SSA，且 [assGate] 给得出理由（`assPreferMpv` 开着、本版本没量到
     *   出不了画面，回退过也还有 ASS 自己那一次重试）。调用方已经问过设备与设置，这里只管顺序。
     * @param audioUnplayable 音频能力判定：片源里**一条**本机能解的音轨都没有（[AudioCapability]）。
     *   命中且 mpv 还能用时整片交给 mpv 软解 —— 这是"音频解不了自动切 mpv"，默认引擎仍然是 ExoPlayer。
     * @param audioStrategy 这一场音轨解不了时的取舍（[DecodeStrategy] 已经判过的那一份）。只有它的
     *   `muted` 会改变阶梯：4K/HDR + mpv 硬件档已失败时不再进 mpv，而是 ExoPlayer 硬件视频 + 静音。
     *   null = 没有策略输入（等价于旧行为）。
     * @param forcedEngine 设置里显式选定的引擎（[ENGINE_MPV]/[ENGINE_EXO]，没选是 null）
     * @param mpvFallbackUsed 这一场已经从 mpv 回退过一次
     * @param mpvSupportedNow 本版本可信的"mpv 能不能出画面"结论：true/false，null = 未知（允许本轮重探）
     * @param supportStamp 版本戳，只进日志
     * @param softwareRequiredVideo 本片源只能软件解码（[VideoDecodeSupport] 判成 SoftwareRequired）：
     *   直接 mpv 软件解码，见 [REASON_SOFTWARE_VIDEO]
     */
    fun decide(
        assRouted: Boolean,
        audioUnplayable: Boolean = false,
        forcedEngine: String?,
        mpvFallbackUsed: Boolean,
        mpvSupportedNow: Boolean?,
        supportStamp: String,
        audioStrategy: DecodeStrategy.Decision? = null,
        mpvHardwareUsable: Boolean? = null,
        highLoadVideo: Boolean = false,
        exoVideoDecodable: Boolean = true,
        softwareRequiredVideo: Boolean = false,
    ): Pair<String, String> {
        // 1 级 ASS 路由：libass 是这里唯一能还原 ASS 排版/特效的渲染器，比"用户选了哪个引擎"更靠前，
        // 也比"本场回退过"更靠前 —— 回退过一次的 ASS 还有自己那一次重试（见 [assGate]）。
        if (assRouted) return ENGINE_MPV to REASON_ASS
        // 1.5 级：视频只能软解（10-bit H.264）。Exo 链路没有视频软解，硬解建不起来 = 黑屏/极慢，
        // 所以这一条压过"用户强制 EXOPLAYER"与音频兜底：两个引擎都出不了画面的选择不叫选择。
        if (softwareRequiredVideo) return ENGINE_MPV to REASON_SOFTWARE_VIDEO
        // 夹在 1 级与 2 级之间的音频兜底：**一条音轨都解不了**时 ExoPlayer 只会静音播下去（真机症状就是
        // "提示音频格式设备不支持、没声音"），这里把它交给 mpv 软解。放在强制引擎之前与运行期那条 tracks
        // 回退同源（PlayerViewModel.onExoTracksChanged 从来不看 enginePref），默认引擎本身仍然是 ExoPlayer。
        // 两种前提不抢：这一场已经从 mpv 退回来过（别再送进去）、本版本已量到 mpv 出不了画面（宁可无声
        // 也要有画，提示留给界面）。
        if (audioUnplayable && !mpvFallbackUsed && mpvSupportedNow != false) {
            // 4K/HDR 且 mpv 硬件档确实失败过：不进 mpv（那是 4K 软件解码 = 画面卡死），改走 ExoPlayer
            // 的硬件视频并把音轨关掉。用户显式选了 mpv 时仍按他的选择走（下面那条分支）。
            if (audioStrategy?.muted == true && forcedEngine != ENGINE_MPV) {
                return ENGINE_EXO to REASON_AUDIO_MUTED
            }
            if (forcedEngine == ENGINE_MPV) {
                // 引擎粘性（需求）：用户要 mpv，硬件档不可用也**不换引擎**，只在同一引擎内退回软件解码。
                // 4K 软解会卡，但那是用户明确选择 mpv 的代价；把引擎偷偷换掉比卡更糟（面板显示的不是他选的）。
                if (mpvHardwareUsable == false) return ENGINE_MPV to EngineStickiness.STAY_SOFTWARE_REASON
                // 引擎一样时保留"用户的选择"这条原因：日志不该把这一次说成能力兜底。
                return ENGINE_MPV to REASON_FORCED_MPV
            }
            return ENGINE_MPV to REASON_AUDIO_MPV
        }
        // 2 级用户强制引擎：ASS 那一级已经在上面问过了，这里按用户明确的选择走。
        if (forcedEngine == ENGINE_EXO) return ENGINE_EXO to REASON_FORCED_EXO
        if (forcedEngine == ENGINE_MPV) {
            // 用户要的就是 mpv，但"出不了画面"和"本场已经退回 ExoPlayer 一次"仍然有效：别把人送进
            // 一个已知会黑的引擎。
            if (mpvFallbackUsed) return ENGINE_EXO to REASON_FALLBACK_USED
            if (mpvSupportedNow == false) {
                return ENGINE_EXO to "mpvVideoSupported=false（版本戳=" + supportStamp + "，内置 MPV 出不了画面）"
            }
            // 引擎粘性（需求）：用户选了 mpv → 硬件档不可用只改变解码方式，不改变引擎。
            if (mpvHardwareUsable == false) return ENGINE_MPV to EngineStickiness.STAY_SOFTWARE_REASON
            return ENGINE_MPV to REASON_FORCED_MPV
        }
        // 3 级默认 ExoPlayer：没选过引擎就走 ExoPlayer（实测首帧比 mpv 软解快约 2s，见 [REASON_DEFAULT_EXO]）。
        // 走到这里不需要再问 mpv 能力：根本没打算进 mpv。
        return ENGINE_EXO to REASON_DEFAULT_EXO
    }
}
