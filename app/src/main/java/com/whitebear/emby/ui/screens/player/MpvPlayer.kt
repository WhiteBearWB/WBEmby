package com.whitebear.emby.ui.screens.player

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.whitebear.emby.BuildConfig
import com.whitebear.emby.core.net.PlaybackHttp
import com.whitebear.emby.core.net.WbLog
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import `is`.xyz.mpv.MPVLib

/** One external subtitle file Emby serves for the current item; mpv loads it with `sub-add`. */
internal data class MpvSubtitleFile(val url: String, val title: String, val lang: String)

/**
 * 唯一的原生执行线程。
 *
 * libmpv 的 `create` → 选项 → `attachSurface`（写 `wid`）→ `init` → `loadfile` → `destroy` 必须
 * **按这个顺序**跑，其中 `init`（mpv_initialize：建 GPU 上下文、开音频设备、探测解码器）和
 * `destroy`（mpv_terminate_destroy）各要几百毫秒到两秒 —— 这就是"点了播放、加载圈卡住几秒"的来源，
 * 因为它们以前都在主线程上跑。
 *
 * 现在整条原生调用链排进这一个线程：既是离线的（不占主线程），又天然保持顺序（单线程队列）。
 * 全进程共用一个线程，所以上一个播放器的 `destroy` 一定排在下一个播放器的 `create` 之前 ——
 * MPVLib 是单例绑定，这一点比以前"都在主线程上"更严格而不是更松。
 */
private object MpvNativeThread {
    val handler: Handler by lazy {
        val thread = HandlerThread("mpv-native")
        thread.start()
        Handler(thread.looper)
    }
}

/**
 * Owns the bundled libmpv instance (`is.xyz.mpv`, the mpv-android JNI bridge the reference client
 * ships).
 *
 * The binding is a singleton, so this class tracks the native handle with two flags instead of an
 * object reference: [created] (MPVLib.create returned) and [live] (MPVLib.init returned). The order
 * is fixed by libmpv itself:
 *  - `create` first;
 *  - the video-output options of the current [VoPlan] next — `mpv_set_option` is refused once the
 *    handle is initialised, so `vo`/`hwdec` can only be chosen here;
 *  - `attachSurface` next — it is a thin wrapper over `mpv_set_option("wid", …)`, and a
 *    Surface attached after `init()` never produces a picture (audio and the clock keep running,
 *    the screen stays black);
 *  - `init()` last, then every option becomes a *property* write (`vo` and
 *    `android-surface-size` are re-applied, exactly like the reference client does).
 *
 * Video output is *proved* instead of assumed. Instead of the old implicit three-step chain this class
 * walks the explicit [VO_PROBE_ORDER]: one plan per native handle, each plan sampling
 * `vo-configured`/`video-out-params`/`vid` every [SAMPLE_INTERVAL_MS] until two consecutive samples
 * show a picture ([REQUIRED_CONSECUTIVE_SAMPLES]) or its [PLAN_BUDGET_MS] budget runs out. The winner
 * is reported through [onPlanPinned] so the caller can pin it in prefs; when nothing wins,
 * [onVideoOutputFailed] hands playback to ExoPlayer.
 *
 * Observers fire on mpv's event thread, so the two hot properties (`time-pos`, `duration`) are
 * published as `@Volatile` numbers that the owner polls, and only the discrete ones (pause,
 * cache, end-of-file, file-loaded) are marshalled onto the main thread.
 *
 * Subtitles usually live outside the container in an Emby library, so the caller passes the server's
 * subtitle URLs and they are added with `sub-add` after the file is loaded, followed by an explicit
 * `sid` because `sid=auto` picks nothing for language-less files.
 */
internal class MpvPlayer(private val appContext: Context) {

    /** Fired on the main thread when mpv enters or leaves the buffering (cache-underflow) state. */
    var onPauseChanged: ((Boolean) -> Unit)? = null
    var onBufferingChanged: ((Boolean) -> Unit)? = null
    var onFileLoaded: (() -> Unit)? = null

    /**
     * The stream is demonstrably playing even though FILE_LOADED never arrived. Fires at most once per
     * load generation, from the same [handleFileLoaded] work as [onFileLoaded] so the owner sees one
     * "playable" event either way.
     */
    var onPictureReady: (() -> Unit)? = null
    var onEndFile: (() -> Unit)? = null

    /**
     * mpv 的字幕状态动了：`track-list/count` 变了（外挂轨 sub-add 进来、容器轨建好），或者 `sid` 变了
     * （自动选中的那一条、或者别人把它改掉了）。
     *
     * 这是"对齐"最需要的那个时机 —— 旧实现只在首帧那一次读了一遍轨道列表，之后 mpv 自己再动字幕就
     * 再也没有人回头对一次，于是"外挂轨 3 秒后才到"就永久停在 `sid=no`（屏幕上等于没有字幕）。
     * 主线程回调，同一代 load 内可以被调用多次（每次都是一次真实的 mpv 状态变化，不是轮询）。
     */
    var onSubtitleStateChanged: (() -> Unit)? = null

    /** No plan in the probe order produced a picture: the screen should use ExoPlayer. */
    var onVideoOutputFailed: (() -> Unit)? = null

    /** One plan proved a picture; the owner persists the id so the next playback starts there. */
    var onPlanPinned: ((String) -> Unit)? = null

    /**
     * 这一次阶梯里的**硬件档全部失败**（含 [MpvPlanFastFail] 的快失败）。参数是 mpv 版本串
     * （`mpv-version` 的读回值，读不到就是 null）：上层据此把"本机硬件档不可用"带着版本戳记下来
     * （[MpvHardwareMemory]），下次起播直接跳过硬件探测。
     *
     * 只报一次（每一代阶梯一次）：这条结论是"这台设备"的，不是"这一档"的。
     */
    var onHardwarePlansUnusable: ((String?) -> Unit)? = null

    /** 有硬件档出了画面：本机硬件档**可用**，上层把那条"不可用"的记忆清掉（自愈通道）。 */
    var onHardwarePlanUsable: ((String?) -> Unit)? = null

    @Volatile
    var positionSeconds: Double = 0.0
        private set

    @Volatile
    var durationSeconds: Double = 0.0
        private set

    /** Id of the VO plan the live handle was created with; only the logs and the overlay need it. */
    val planId: String
        get() = currentPlan.id

    @Volatile
    var paused: Boolean = false
        private set

    @Volatile
    var buffering: Boolean = false
        private set

    /**
     * 画面确实已经出来（vo-configured + video-out-params 非 0 + 视频轨被选中，与探测命中同一套判据）。
     *
     * 上层只用它守一条边界：音频先起、画面还没到时会把加载层收掉（见 [AudioFirstPolicy]），而
     * "画面已经在了"的时候这一层兜底就不该再插手。成功之后一直保持 true，直到下一次 loadfile /
     * 拆句柄。
     */
    @Volatile
    var pictureVisible: Boolean = false
        private set

    /**
     * Seconds of media sitting in the demuxer cache ahead of the playhead (`demuxer-cache-time`), -1
     * when the handle cannot report it. The progress bar's "已缓存" segment reads this: mpv never
     * exposes a `bufferedPosition`, so this is its only equivalent.
     */
    @Volatile
    var cacheSeconds: Double = -1.0
        private set

    /**
     * 当前选定的测速来源报出来的**累计字节**；-1 = 所有来源这一拍都读不到。
     *
     * mpv 没有"累计已下载字节"这个属性，所以这个字段是**换算**的结果，换算方式由 [byteSourceId]
     * 指向的来源决定（见 [SpeedSource]）：`cache-speed` 按轮询时钟积分、`demuxer-cache-time`
     * 乘码率、`file-size` 乘已播放比例。换源时这里保证**连续**（见 [speedOffset]），否则采样器
     * 会把"换了个量纲"当成一次巨大的瞬时增长。
     */
    @Volatile
    var bytesRead: Double = -1.0
        private set

    /**
     * 上面那个字节数来自哪个来源（`cache-speed` / `demuxer-cache-time` / … / `none`）。
     *
     * 它同时是 ViewModel 判断"这个引擎还读得到字节吗"的依据：一旦是 `none`，那边就切到码率估算，
     * 屏幕上的数字才不会掉回横杠。
     */
    @Volatile
    var byteSourceId: String = SpeedSource.NONE.id
        private set

    /** 媒体码率（bit/s），0 = 未知。由调用方在 load 之前写进来；只在换算字节时读。 */
    @Volatile
    private var bitrateBitsPerSecond: Long = 0L

    /** 多源选择（纯状态机，见 [SpeedSourceSelector]）；只在原生线程上碰。 */
    private val speedSources = SpeedSourceSelector()

    /** 下面这一组都是"把当前来源换算成累计字节"的中间量，只在原生线程上读写。 */
    private var speedPublished = -1.0
    private var speedOffset = 0.0
    private var speedIntegrated = 0.0
    private var speedIntegratedAt = 0L
    private var speedRebase = false
    private var lastKnownFileSize = 0.0

    private val main = Handler(Looper.getMainLooper())

    /** 所有原生调用的执行线程；见 [MpvNativeThread]。主线程只往里投任务、只读 @Volatile 结果。 */
    private val native: Handler
        get() = MpvNativeThread.handler

    /** `MPVLib.create` succeeded: the native handle exists but is not initialised yet. */
    @Volatile
    private var created = false

    /** `MPVLib.init` succeeded: commands and properties are usable. */
    @Volatile
    private var live = false

    @Volatile
    private var started = false

    @Volatile
    private var released = false

    /** The native library is missing for this ABI: stop calling into it instead of retrying forever. */
    @Volatile
    private var nativeBroken = false

    /** Short-lived suppression for properties unavailable during a load or unsupported by this mpv build. */
    private val failedPropertyReads = ConcurrentHashMap<String, Long>()

    @Volatile
    private var attachedSurface: Surface? = null

    /**
     * 当前 Surface 是 TextureView 来的（true）还是 SurfaceView 来的（false）。只用于
     * [MpvInitOrder] 那一行取证：两种出口在 mpv 眼里只差"帧进不进窗口合成"。
     */
    @Volatile
    private var surfaceIsTexture = false

    /**
     * 起播等 Surface 的状态机（只在主线程读写）。arm 的时机就是"要起播但还没有 wid"：句柄建好、
     * 或 loadfile 先挂起。到点仍然是 null 就**不 init**（见 [MpvInitOrder.mayInit]），走既有回退。
     */
    private var surfaceWaitArmed = false
    private var surfaceWaitStartedAt = 0L
    private val surfaceWaitTask = Runnable { onSurfaceWaitTimeout() }

    /**
     * 上一次 [onVideoOutputFailed] 的成因。上层据此决定"要不要把 mpvVideoSupported 记成 false"：
     * 全程没有 Surface 是我们没等到窗口，不是这台设备出不了画面。
     */
    @Volatile
    var videoOutputFailure: VideoOutputFailure = VideoOutputFailure.NONE
        private set

    // ---------------------------------------------------------------- A5 播放微调（init 前设置）
    /**
     * 解码方式偏好（AUTO / HW / SW）。只在 [applyOptions] 里换成 mpv 的 `hwdec`：init 之前写才是
     * "这个偏好"，init 之后再改只能重建内核。映射规则见 [DecodeMode.mpvHwdec]。
     */
    var decodeMode: String = "AUTO"

    /**
     * 4K/HDR 片源：探测阶梯只走硬件档（[voProbeOrder] 的 highLoad 分支），并且**不认**已固化的软件档。
     *
     * 由上层在 `start()` 之前写入（和 [decodeMode] 一样是 init 前选项）。理由是真机症状：
     * 4K HDR 交给 mpv 软件解码 = 有声音、画面一直卡；这台设备的硬件档里有本版新增的零拷贝档
     * （`hwdec=mediacodec`），硬件档全失败时应当回退 ExoPlayer（系统 MediaCodec 硬解），
     * 而不是退回软件解码把画面卡死。
     */
    var highLoadVideo: Boolean = false

    /**
     * 本机硬件档已判不可用（[MpvHardwareMemory] 带版本戳的结论）：探测阶梯里一张硬件档都不进。
     *
     * 与 [highLoadVideo] 一样是"start() 之前写进去"的纯数据：真正的顺序在 [prepareProbeOrder] 里由
     * [voProbeOrder] 算。它只影响"试哪些档"，不改任何缓存/解码参数 —— 用户实测那十几秒正是逐个硬件档
     * 试探的时间总和，结论已经量到就不该每场再交一次学费。
     */
    var skipHardwarePlans: Boolean = false

    /**
     * 这条片源**只能软件解码**（10-bit H.264 这类本机没有硬件解码器的片源，判定见 [VideoDecodeSupport]）。
     *
     * 两件事，缺一不可：
     *  - 探测阶梯只留 `hwdec=no` 的档（[VO_PROBE_ORDER_FORCED_SOFTWARE]）：**跳过**每档 2 秒的硬件档
     *    探测 —— 那几秒正是用户看到的"卡在加载界面但有声音"；
     *  - `hwdec` 强制写成 `no`（连用户的"硬解优先"偏好也不覆盖它）：明知道硬件档出不了画面，再试一次
     *    只是把同样的等待再交一遍。
     *
     * 与 [highLoadVideo] / [skipHardwarePlans] 一样，是 `start()` 之前写进去的纯数据。
     */
    var forceSoftwareDecode: Boolean = false

    /** 音频延迟补偿（ms），写进 mpv 的 `audio-delay`（单位秒，可为负）。 */
    var audioDelayMs: Int = 0

    /** 缩放模式（FIT / STRETCH / CROP），换成 keepaspect / video-unscaled / panscan 的组合。 */
    var scaleMode: String = "FIT"

    /**
     * Geometry reported by the *view*, in pixels: the TextureView/SurfaceView size and the buffer size
     * its producer was given. mpv needs the first (`android-surface-size` sizes its OSD and the video
     * rect); the second is what actually reaches the compositor. Both are 0 until the screen measures
     * itself, and the display metrics are only a stopgap — on a full-bleed player the window and the
     * display are the same rectangle, but never assume it.
     */
    private var viewWidth = 0
    private var viewHeight = 0
    private var bufferWidth = 0
    private var bufferHeight = 0

    /**
     * [viewWidth]/[viewHeight] 是**量出来的**窗口，还是调用方退回屏幕尺寸后的兜底值。
     *
     * 只影响日志里的"来源=view|fallback"：init 前那一行必须说实话，否则"来源"这一项就成了摆设。
     */
    private var sizeFromView = false

    /** Plans this handle still has to try; a pinned plan makes this a single entry. */
    private var probeOrder: List<VoPlan> = VO_PROBE_ORDER

    /** 主线程上的起播看门狗要读它决定"还有没有 plan 可换"，所以和句柄状态一样用 @Volatile。 */
    @Volatile
    private var planIndex = 0

    /** The plan the live handle was created with. Written on the native thread, read from main. */
    @Volatile
    private var currentPlan: VoPlan = VO_PROBE_ORDER.first()

    /**
     * 本代每个 VO 方案**为什么**失败（plan id → 原因）。
     *
     * 起播失败时只留一句 `mpvVideoSupported=false` 是结论，不是原因；这里按探测顺序攒着，交给
     * [MpvVoProbeReport.line] 拼成一行 `mpv VO 探测：plan=… 结果=失败(原因=…)`。只在内存里，不落盘。
     */
    private val planFailCauses = LinkedHashMap<String, String>()

    /**
     * **当前这一代**方案里 mpv 自己打的第一条 error 级日志（`前缀: 正文`）。
     *
     * 取"首条"而不是"最后一条"：VO 起不来时第一条错就是根因，后面的往往是它的连锁反应（例如先
     * `vo/gpu/android: Failed to create context`，再一串 `Could not initialize video chain`）。换方案时清空。
     */
    @Volatile
    private var planFirstErrorLine: String? = null

    /** 环境快照一行（[MpvVoProbeReport.envLine]）每场只打一次：它描述的是这一台设备，不是这一代句柄。 */
    private var envLogged = false

    /** Probe generation: every plan switch, teardown and success invalidates pending samples. */
    @Volatile
    private var probeToken = 0

    @Volatile
    private var probing = false
    private var probeSamples = 0
    private var probeHits = 0
    private var probeDeadline = 0L

    /** Wall clock the current probe started; only the per-plan duration line needs it. */
    private var probeStartedAt = 0L

    /** 探测起点时的播放位置：`time-pos` 相对它的前进量才是"时钟真的在走"的判据。 */
    private var probeStartPosition = 0.0

    /**
     * 连续"音频在走、但没有画面"的采样数，见 [AudioNoVideoPolicy]。画面一成立、音频一停、或换 plan
     * 都归零 —— 它只用来判定"这个 plan 没画面"，不参与"有没有画面"的通过判定。
     */
    private var audioNoVideoStreak = 0

    /** 本 plan 已经按 track-list 自动选过一次视频轨；再选一次还不行说明确实选不上，不能无限重试。 */
    private var vidAutoSelectedForPlan = false

    /**
     * True when the handle was created with a pinned plan. A pinned plan is already proved hardware,
     * so the first picture evidence *is* the verdict: the two-consecutive-sample debounce only exists
     * to stop one flapping sample from pinning a plan that was never proved, and applying it to an
     * already-proved plan costs a whole extra [SAMPLE_INTERVAL_MS] before the screen calls itself ready.
     */
    private var planPinned = false

    /**
     * 本代起播时用的第一个 plan（pinned 时就是那条 pinned 方案）。
     *
     * 降级走完之后拿它和出画面的 plan 比对：不一样就说明这一代确实换过方案，胜出的那条要经
     * `onPlanPinned` 写成新的 pinned 方案，日志里也要留一行 [VoPlanFallback.reselectLine]。
     * 写它的是原生线程（`prepareProbeOrder`），读它的是主线程（`failCurrentPlan`/`succeedPlan`）。
     */
    @Volatile
    private var startPlanId: String? = null

    /** 本代起播时用的方案是不是"已证明过"的 pinned plan（用来决定换方案之后要不要恢复连续采样确认）。 */
    @Volatile
    private var startedPinned = false

    /** Set once per load so the steady-state buffer profile is written once instead of on every tick. */
    @Volatile
    private var steadyStateApplied = false

    /**
     * 诊断行的节流状态：上一次打的时间与当时的 plan。只在原生线程上读写（[syncFromPlayer] 那一拍），
     * 所以不加锁；plan 一变立刻再打一条（比较 [playbackDiagPlan]），那一条就是"这场落在哪一档"的证据。
     */
    private var playbackDiagAt = 0L
    private var playbackDiagPlan: String? = null

    /** "长期缓存见底"计数器：连续两次诊断采样都踩线才写 `mpv 卡顿归因=网络/缓存`。 */
    private val stallTracker = MpvStallAttribution.Tracker()

    /**
     * 本场的卡顿归因（[MpvStallAttribution.verdict] 的单拍结论），诊断页显示同一句。
     * 空 = 还没采到。原生线程写、主线程读，所以是 `@Volatile`。
     */
    @Volatile
    var stallAttribution: String = ""
        private set

    /** Wall clock of the current loadfile, and of its first frame; drives the 起播耗时 line. */
    @Volatile
    private var loadStartedAt = 0L

    @Volatile
    private var firstFrameAt = 0L

    /** loadfile -> first frame of the last load, in ms; -1 until a picture arrived. */
    @Volatile
    var startupMillis: Long = -1L
        private set

    // ------------------------------------------------ 起播时间线 / 稳态卡顿取证（上层拼日志用）

    /** 本代 `loadfile` 的墙钟（elapsedRealtime）；0 = 还没投递。起播时间线的"引擎 start"就是它。 */
    @Volatile
    var loadStartedAtMs: Long = 0L
        private set

    /**
     * 音频真的开始走的那一刻（墙钟）。**近似值**：mpv 不单独暴露"第一帧音频"，这里取
     * `audio-pts`（老构建读不到时回退 `time-pos`）第一次 > 0 的那一拍，误差上限就是一个轮询周期。
     */
    @Volatile
    var audioFirstFrameAtMs: Long = 0L
        private set

    /** 视频解码器（`hwdec-current` 读回值）；"" = 这一拍读不到（不是"软解"）。 */
    @Volatile
    var decoderLabel: String = ""
        private set

    /** 输出分辨率（`video-out-params` 读回值）；0 = VO 还没配置，此时没有画面。 */
    @Volatile
    var pictureWidth: Int = 0
        private set

    @Volatile
    var pictureHeight: Int = 0
        private set

    /**
     * 稳态卡顿的一拍：丢帧计数、帧数推算、缓存深度与 mpv 自己的重缓冲进度。
     *
     * 由 [logPlaybackDiagnostics] 每 5 秒发布一次（那几个属性它本来就在读，不额外增加 JNI 调用）；
     * 上层按 5s / 30s 的节奏取用，日志里的"播放卡顿"那一行就来自这里。
     */
    @Volatile
    var stallStats: MpvStallStats? = null
        private set

    /**
     * Plan id the probe was already armed for. Two triggers race for the same plan — mpv's
     * FILE_LOADED and the unconditional 1.5s post-loadfile fallback — and only the first one may
     * start a probe; cleared whenever the handle or the plan changes.
     */
    @Volatile
    private var probeArmedForPlan: String? = null

    /** Load generation whose FILE_LOADED has already been processed (event *and* property channel). */
    @Volatile
    private var fileLoadedGeneration = -1

    /** Load generation: a reload watchdog only fires for the load it was armed for. */
    @Volatile
    private var loadGeneration = 0

    /**
     * 起播看门狗：`loadfile` 提交后 [StartupWatchdogLadder.budgetMs] 给出的预算内还没有首帧，就按
     * [StartupWatchdogLadder] 的阶梯降级（预算按当前 plan 的 hwdec 取：软解 8s、硬解 4s）。
     * 探测有采样预算，但那只在"采样 tick 跑得起来"时有效：
     * VO 没配置、Surface 尺寸还没到、解码器一帧没出——任何一种真卡住，tick 拿到的属性就永远不成立，
     * 它只会照着自己的预算再判一次同样的属性。这条看门狗不看属性，只看"到点了有没有首帧"。
     */
    @Volatile
    private var startupWatchdogGeneration = -1

    /** 本代已经触发过几次：0 = 还没降级，1 = 只重设过尺寸，2 = 已升 plan 或已回退。 */
    @Volatile
    private var startupWatchdogFired = 0

    /**
     * 硬件档的**快失败**计时器（[MpvPlanFastFail.BUDGET_MS]，2.0s）：与起播看门狗分开，因为它不看
     * "到点了有没有首帧"，而是看**这一档到底有没有用上硬解**（vo-configured / hwdec-current）。
     *
     * 看门狗的预算（硬解 4s + 重设尺寸 1.5s）在硬件档上是纯浪费：真机三个硬件档串起来十几秒，
     * 用户在加载圈上等的正是这段时间。
     */
    private val planFastFailTask = Runnable { onPlanFastFail() }

    /** 快失败计时器属于哪一代 loadfile（-1 = 没在计时）；换档、出画面、拆句柄都要让它失效。 */
    @Volatile
    private var planFastFailGeneration = -1

    /** 本档从什么时候开始等（loadfile 投递时刻，与 [loadStartedAt] 同源，读起来更直白）。 */
    @Volatile
    private var planFastFailStartedAt = 0L

    /** 本代阶梯里已经快失败过的硬件档 id（日志与"硬件档全灭"的判定用）。 */
    private val fastFailedHardwarePlans = LinkedHashSet<String>()

    /** "硬件档全灭"这条结论每一代只报一次。 */
    @Volatile
    private var hardwareVerdictReported = false

    private val startupWatchdogTask = Runnable { onStartupWatchdog() }

    /** All of these are written and read on the native thread only (see [load] / [doLoad]). */
    private var pendingUrl: String? = null
    private var lastUrl: String? = null
    private var lastStartSeconds = 0.0
    private var lastSubtitles: List<MpvSubtitleFile> = emptyList()

    @Volatile
    private var pendingSeekSeconds = 0.0
    private var subtitlesWanted = true
    private var noVideoTrackLogged = false

    /**
     * 这个句柄当前生效的 mpv 代理（null = 直连，也就是新句柄的默认状态）。
     *
     * 只用来避免"这一次 loadfile 的判定与上一次相同"时重复写：mpv 的 http-proxy 是全局选项，写一次
     * 就一直有效。句柄重建后归零（见 [teardown]）。
     */
    private var appliedProxyUrl: String? = null

    /** Last forwarded `MpvNative` lines, newest last; the debug overlay reads this. */
    private val nativeLog = ArrayDeque<String>()
    private var lastNativeLine = ""
    private var lastNativeAt = 0L

    /**
     * 起播窗口（loadfile 投递 → 首帧/END_FILE）里 mpv 自己的网络/容器层日志。
     *
     * 这几行是"文件为什么没打开"的唯一来源：TLS 握手失败、CA 读不到、HTTP 4xx 只出现在
     * stream/tls/libavformat 的 warn/verbose 行里，而 [isForwardedPrefix] 那套过滤把这些全丢了，
     * 真机上因此只剩下"没有 track-list"这个结果。窗口内按 [MpvOpenLogPolicy.CAP_PER_OPEN] 上限
     * 转发，窗口外维持原来的视频输出前缀（一个长片不该把 logcat 刷成 mpv 日志）。
     *
     * 回调来自 mpv 自己的日志线程，所以状态全部在这把锁里读写。
     */
    private val openLogLock = Any()
    private var openLogWindow = false
    private var openLogUsed = 0
    private var openLogTruncationLogged = false

    /** 窗口内最后几条 err / warn / net 文本：end-file 那一行的 error= 从这里取。 */
    private val openErrors = ArrayDeque<String>()
    private val openWarnings = ArrayDeque<String>()
    private val openNetworkLines = ArrayDeque<String>()

    /** True between `loadfile` and FILE_LOADED, so a reload that never starts is still detected. */
    @Volatile
    private var awaitingFileLoaded = false

    /**
     * 这个句柄上**曾经**打开过文件没有。end-file 的 reason 靠它分辨两种情况：
     * 从没打开过 = 真的打不开（error）；开过又被换掉 = mpv 给旧文件的 STOP 事件。
     */
    @Volatile
    private var openedFileOnce = false

    /**
     * 本代到底把 `loadfile` 投进命令流没有。看门狗靠它把两件事分开：
     * **未投递** = 内部状态错误（内核起来了、地址没进去），绝不能写成"这台设备出不了画"；
     * **已投递但没画面** = 真正的视频输出结论，才允许持久化 mpvVideoSupported=false。
     */
    @Volatile
    private var loadfileSubmittedGeneration = -1

    /** 本代已经为"没投递"补投过一次：补投是修内部状态，不能变成无限重连。 */
    @Volatile
    private var loadRecoveryUsed = false

    /** 本代是否已经把 loadfile 交给 mpv（看门狗据此区分"未投递"与"投了没画面"）。 */
    val loadfileSubmitted: Boolean
        get() = loadfileSubmittedGeneration >= 0 && loadfileSubmittedGeneration == loadGeneration

    /**
     * `create` plus the pre-init option block of the first plan. Deliberately *not* `init` yet: the
     * Surface has to be attached first (`wid` is an option).
     *
     * **不阻塞**：整段（含 `System.loadLibrary` 的 dlopen）排进 [MpvNativeThread]，结果通过
     * [onResult] 回主线程。false = 这个 ABI 用不了 libmpv，调用方照旧回退 ExoPlayer。
     */
    fun start(pinnedPlanId: String? = null, onResult: ((Boolean) -> Unit)? = null) {
        if (started) {
            deliver(onResult, true)
            return
        }
        if (released) {
            deliver(onResult, false)
            return
        }
        // 探测顺序只决定"用哪套 vo 选项"，是纯数据，留在调用线程上算完再投递，原生句柄在
        // [MpvNativeThread] 上建（dlopen + 20 多次 setOption 都在那里）。
        prepareProbeOrder(pinnedPlanId)
        PlayerTrace.mark("mpv create 开始")
        native.post {
            if (released) {
                deliver(onResult, false)
                return@post
            }
            val ok = createHandle()
            if (!ok) {
                PlayerTrace.mark("mpv create 失败")
                deliver(onResult, false)
                return@post
            }
            started = true
            WbLog.warn(
                TAG,
                "libmpv 句柄已创建（plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                    " gpu-context=" + currentPlan.gpuContext + " gpu-api=" + currentPlan.gpuApi +
                    " hwdec=" + currentPlan.hwdec + "）线程=" + threadName() + "，等待 Surface 后初始化",
            )
            // 句柄已经能接 wid 了，但 Surface 还在路上：从这里开始计时，预算内等不到就绝不 init。
            armSurfaceWait("句柄已创建")
            PlayerTrace.mark("mpv create 结束")
            deliver(onResult, true)
        }
    }

    /** 回调统一回到主线程；[released] 之后投递的结果直接丢掉。 */
    private fun deliver(onResult: ((Boolean) -> Unit)?, ok: Boolean) {
        if (onResult == null) return
        main.post { if (!released) onResult(ok) }
    }

    /** [attachSurface] 的投递：三态结果，主线程据此区分"继续 / 等尺寸 / 回退"。 */
    private fun deliverAttach(onResult: ((SurfaceAttachResult) -> Unit)?, result: SurfaceAttachResult) {
        if (onResult == null) return
        main.post { if (!released) onResult(result) }
    }

    private fun threadName(): String = Thread.currentThread().name

    /**
     * A pinned plan goes first; the rest of [VO_PROBE_ORDER] follows it in full-sequence order as up to
     * [VoPlanFallback.MAX_EXTRA_PLANS] demotion attempts (enough to reach `embed-mc`). An empty/unknown
     * id re-arms the whole order.
     */
    private fun prepareProbeOrder(pinnedPlanId: String?) {
        // 本代阶梯的记账从零开始（快失败过的档、硬件档全灭的结论都只属于这一代）。
        fastFailedHardwarePlans.clear()
        hardwareVerdictReported = false
        planFailCauses.clear()
        planFirstErrorLine = null
        // 本片源只能软件解码（10-bit H.264）：只留 hwdec=no 的档，硬件档一张都不进 —— 每档 2s 的
        // 探测阶梯在这里被整段跳过，那 2 秒就是用户看到的"卡在加载界面"。
        // 4K/HDR → 只走硬件档；其余 → 完整阶梯（顺序见 [voProbeOrder]）。
        // 本机硬件档已判不可用（[skipHardwarePlans]）时一张硬件档都不进：那十几秒的学费不该每场都交。
        val order = if (forceSoftwareDecode) {
            VO_PROBE_ORDER_FORCED_SOFTWARE
        } else {
            voProbeOrder(highLoadVideo, skipHardwarePlans)
        }
        val pinned = pinnedPlanId?.trim().orEmpty()
        var plan = if (pinned.isEmpty()) null else voPlanById(pinned)
        // 只能软解的片源：已固化的方案是硬件档也不采用（它证明的是另一类片源的能力）。
        if (forceSoftwareDecode && plan != null && !plan.softwareDecode()) {
            WbLog.warn(
                TAG,
                "libmpv 本片源只能软件解码：不采用已固化的 " + plan.id + "（hwdec=" + plan.hwdec +
                    "），跳过硬件档探测，只走软件档",
            )
            plan = null
        }
        // 记忆说硬件档不可用：已固化的**硬件**档也不再采用（它就是那条"试过、失败了"的路）。
        if (skipHardwarePlans && plan != null && plan.hardwareDecode()) {
            WbLog.warn(
                TAG,
                "libmpv 硬件档已判不可用：不采用已固化的 " + plan.id + "（hwdec=" + plan.hwdec + "），本次只走软件档",
            )
            plan = null
        }
        // 4K/HDR 上**不采用**已固化的软件档：那条固化的含义是"上一次探测里硬件档全失败了"，但那张阶梯
        // 从来没有本版新增的零拷贝档（gpu-mc）。继续用它等于把零拷贝档又一次跳过去，软件解码再把画面卡死。
        if (highLoadVideo && plan != null && plan.softwareDecode()) {
            WbLog.warn(
                TAG,
                "libmpv 4K/HDR：已固化的方案 " + plan.id + "（hwdec=" + plan.hwdec + "）是软件档，" +
                    "本版零拷贝硬件档还没试过，本次不采用它，按硬件档顺序探测",
            )
            plan = null
        }
        when {
            plan != null -> {
                // pinned 方案不再是"唯一一条"：它打头（已证明过），后面挂上剩下可试的降级方案。
                // 只用一条的后果是真机上的直接机制——VO 起不来就"plan 用尽"，其它方案一次都没试过。
                probeOrder = VoPlanFallback.ladder(plan, order)
                planPinned = true
                val extras = VoPlanFallback.extras(plan, order)
                WbLog.warn(
                    TAG,
                    "libmpv 使用已固化的 VO 方案：" + plan.id + "（vo=" + plan.vo +
                        " gpu-context=" + plan.gpuContext + " gpu-api=" + plan.gpuApi + " hwdec=" + plan.hwdec + "）" +
                        "：本次不再做连续采样确认（首个画面证据即就绪），兜底 arm=" + PINNED_PROBE_FALLBACK_ARM_MS + "ms" +
                        "，VO 未出画面时按顺序再试：" +
                        (if (extras.isEmpty()) "无（用尽即回退 ExoPlayer）" else extras.joinToString(" -> ") { it.id }) +
                        "（最多 " + VoPlanFallback.MAX_EXTRA_PLANS + " 个；顺序即本代探测阶梯）" +
                        "；本代尝试序列：" + probeOrderIds() +
                        "（最多换 " + VoPlanFallback.MAX_PLAN_SWITCHES + " 次，含首次）",
                )
            }

            pinned.isNotEmpty() -> {
                // 走到这里 = 固化值不在方案表里，或者（4K/HDR）它是软件档、或者（硬件档已判不可用）
                // 它是一条硬件档 —— 三种情况上面都已经点过名，这里只报"这次按哪张表走"。
                planPinned = false
                probeOrder = order
                if (skipHardwarePlans) {
                    WbLog.warn(TAG, "libmpv 硬件档已判不可用：本次按软件档顺序探测：" + probeOrderIds())
                } else if (!highLoadVideo) {
                    WbLog.warn(TAG, "libmpv 已固化的 VO 方案 " + pinned + " 不在方案表里，重新按顺序探测：" + probeOrderIds())
                }
            }

            else -> {
                planPinned = false
                probeOrder = order
                WbLog.warn(
                    TAG,
                    "libmpv 未固化 VO 方案，按顺序探测：" + probeOrderIds() +
                        "（首轮 " + MpvHardwareProbe.FIRST_PASS_IDS.joinToString(" -> ") + " 各 " +
                        MpvHardwareProbe.PLAN_BUDGET_MS + "ms 快失败 = 共 " + MpvHardwareProbe.FIRST_PASS_BUDGET_MS +
                        "ms；" + MpvHardwareProbe.RETRY_IDS.joinToString(",") + " 只在前两档都没出画面时再试 " +
                        MpvHardwareProbe.RETRY_BUDGET_MS + "ms；软件档 " + PLAN_BUDGET_MS + "ms）",
                )
            }
        }
        planIndex = 0
        currentPlan = probeOrder.first()
        startPlanId = currentPlan.id
        startedPinned = planPinned
        logEnvironmentSnapshot()
        // 解码计划那一行：4K/HDR 时开头就是需求写死的 "mpv 解码计划：4K/HDR → 硬件优先（hwdec=mediacodec）"；
        // 只能软解的片源（10-bit H.264）是另一句 —— 这一场根本没有硬件档探测这一段。
        if (forceSoftwareDecode) {
            WbLog.warn(TAG, VoPlanDecodePlan.SOFTWARE_ONLY + " 顺序=" + probeOrderIds())
        } else {
            WbLog.warn(TAG, VoPlanDecodePlan.line(highLoadVideo, probeOrder))
        }
    }

    private fun probeOrderIds(): String = probeOrder.joinToString(" -> ") { it.id }

    /**
     * 设备能力快照：**每场一次**，回答"同一个 VO 方案为什么这台机器上就不行"。
     *
     * surface / vo / hwdec 是这一代的实际取值，屏幕（含刷新率）与设备型号是这一台机器的事实 ——
     * 缺了它们，"mpvVideoSupported=false" 这句结论在下一轮里仍然只能靠猜（TV 的 4K@60、HDMI
     * 协商出来的 59.94、以及 mediacodec 在 4K 上的能力上限，都会让同一份方案表有两种结果）。
     */
    private fun logEnvironmentSnapshot() {
        if (envLogged) return
        envLogged = true
        val (width, height) = screenSize()
        WbLog.warn(
            TAG,
            MpvVoProbeReport.envLine(
                surface = MpvInitOrder.surfaceText(
                    attachedSurface != null && viewWidth > 0 && viewHeight > 0,
                ),
                vo = currentPlan.vo,
                hwdec = currentPlan.hwdec,
                screen = MpvVoProbeReport.screenText(width, height, refreshRateHz()),
                device = MpvVoProbeReport.deviceText(android.os.Build.MODEL),
            ),
        )
    }

    /** 屏幕刷新率（读不到 → null，环境行里写 `@?`，不写 0）。 */
    private fun refreshRateHz(): Float? = runCatching {
        val manager = appContext.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
        @Suppress("DEPRECATION")
        manager?.defaultDisplay?.refreshRate
    }.getOrNull()

    /**
     * 起播失败那一行汇总：按**探测顺序**列出每个方案的结果与原因。
     *
     * 它存在的唯一理由：真机日志里过去只有"libmpv plan 失败：plan=…"一行一档，串起来才知道是"六档全灭"
     * 还是"卡在第一档就没往下走"。这一行把结论压成一句，下一份日志 grep `mpv VO 探测：` 即可。
     */
    private fun logVoProbeSummary() {
        val entries = probeOrder.map { plan ->
            val cause = planFailCauses[plan.id]
            if (cause == null) {
                MpvVoProbeReport.Entry(plan.id, MpvVoProbeReport.RESULT_NOT_TRIED)
            } else {
                MpvVoProbeReport.Entry(plan.id, MpvVoProbeReport.RESULT_FAILED, cause)
            }
        }
        WbLog.warn(TAG, MpvVoProbeReport.line(entries))
    }

    /**
     * Binds the SurfaceView window and initialises libmpv on top of it. [MPVLib.attachSurface] only
     * works before `init()`, so this is the moment the handle comes alive; a new Surface after
     * the window was destroyed needs a fresh handle (mpv never re-reads `wid` at runtime).
     */
    fun attachSurface(
        surface: Surface,
        texture: Boolean = false,
        onResult: ((SurfaceAttachResult) -> Unit)? = null,
    ) {
        PlayerTrace.mark("attachSurface 提交")
        native.post {
            val result = attachSurfaceNow(surface, texture)
            PlayerTrace.mark("attachSurface 完成")
            deliverAttach(onResult, result)
        }
    }

    private fun attachSurfaceNow(surface: Surface, texture: Boolean): SurfaceAttachResult {
        if (released || nativeBroken) return SurfaceAttachResult.FAILED
        // 每次调用一行：这一轮要判的就是"交给 mpv 的窗口到底多大"。原来只判 isValid，于是
        // 0x0 的 Surface 也会被当成"就绪"，建出来的 VO 有音频、没画面。
        WbLog.warn(TAG, "libmpv " + SurfaceWaitPolicy.attachLine(viewWidth, viewHeight, surface.isValid))
        if (!surface.isValid) {
            WbLog.warn(TAG, "libmpv 收到无效 Surface（isValid=false），等下一个回调")
            return SurfaceAttachResult.WAITING_SURFACE
        }
        if (!MpvInitOrder.mayAttach(surfacePresent = true, width = viewWidth, height = viewHeight)) {
            // 尺寸还是 0：**不 attach、不 init**。wid 是 init 之前的选项，一旦拿 0x0 建了 VO，
            // 后面再补 android-surface-size 只是尽力而为（这就是"声音出来了、画面十几秒后才到"
            // 的同一个成因）。进既有的等 surface 状态机：预算内等尺寸回调，超时就升 plan/回退。
            WbLog.warn(
                TAG,
                "libmpv " + SurfaceWaitPolicy.sizeWaitLine(viewWidth, viewHeight) +
                    "（不 attach、不 init：0 尺寸的 VO 只会出声、不会出画）",
            )
            armSurfaceWait("surface 尺寸为 0")
            return SurfaceAttachResult.WAITING_SIZE
        }
        // Surface 与尺寸都到了，"等 Surface"这件事就结束了：不取消的话超时那一刀会在 init 之后再补一次。
        cancelSurfaceWait()
        surfaceIsTexture = texture
        if (live) {
            if (attachedSurface === surface) {
                WbLog.warn(TAG, "libmpv 画面输出已绑定同一个 Surface，忽略重复回调")
                return SurfaceAttachResult.BOUND
            }
            // mpv 只在 init 时读一次 `wid`，所以 init 之后到手的新 Surface 只能靠重建内核接上
            // （teardown → create → attach → init → loadfile），位置一起带过去。
            val positionMs = Math.round(positionSeconds * 1000.0)
            WbLog.warn(
                TAG,
                "libmpv " + SurfaceWaitPolicy.lateSurfaceLine(positionMs) +
                    "（plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                    " mode=" + MpvInitOrder.modeText(texture) + "，init 之后不改 wid）",
            )
            val rebuilt = rebuild(surface, currentPlan, positionSeconds)
            return if (rebuilt) SurfaceAttachResult.BOUND else SurfaceAttachResult.FAILED
        }
        if (!createHandle()) return SurfaceAttachResult.FAILED
        val bound = callNative("attachSurface") { MPVLib.attachSurface(surface) }
        if (!bound) {
            WbLog.warn(TAG, "libmpv 绑定画面输出失败")
            return SurfaceAttachResult.FAILED
        }
        attachedSurface = surface
        WbLog.warn(
            TAG,
            "libmpv 已绑定画面输出（init 之前设置 wid）线程=" + threadName() +
                " mode=" + MpvInitOrder.modeText(texture),
        )
        return if (initialize()) SurfaceAttachResult.BOUND else SurfaceAttachResult.FAILED
    }

    // ---------------------------------------------------------------- 起播等待 Surface

    /**
     * 起播要 Surface，而它是异步来的（TextureView/SurfaceView 回调）。从这里开始计时：预算内到了就
     * 正常 init，没到就**不 init**、走既有回退 —— 否则用户停在加载圈，日志里却什么线索都没有。
     *
     * 只 arm 一次：句柄建好与 loadfile 挂起是两个入口，重复 arm 会把预算无限延长。
     */
    private fun armSurfaceWait(source: String) {
        if (released) return
        main.post {
            if (released || live || attachedSurface != null) return@post
            if (surfaceWaitArmed) {
                WbLog.warn(TAG, "libmpv 已在等待 Surface（来源：" + source + "），不重新计时")
                return@post
            }
            surfaceWaitArmed = true
            surfaceWaitStartedAt = SystemClock.elapsedRealtime()
            main.removeCallbacks(surfaceWaitTask)
            main.postDelayed(surfaceWaitTask, SurfaceWaitPolicy.TIMEOUT_MS)
            WbLog.warn(
                TAG,
                "libmpv 等 Surface：预算=" + SurfaceWaitPolicy.TIMEOUT_MS + "ms（来源：" + source +
                    "，超时就不 init、直接走回退）",
            )
        }
    }

    /** Surface 到达 / 拆句柄 / 释放都会走到这里：定时器只有一个，不取消就是一条打到别处的降级。 */
    private fun cancelSurfaceWait() {
        main.post {
            surfaceWaitArmed = false
            surfaceWaitStartedAt = 0L
            main.removeCallbacks(surfaceWaitTask)
        }
    }

    /**
     * 到点还没有 Surface：绝不 init 一个没有 wid 的内核（那正是"有声音没画面"），而是走既有通道 ——
     * [failCurrentPlan] 在没有 Surface 时把这一代判给 [onVideoOutputFailed]，上层据此静默换
     * ExoPlayer，位置不变。
     */
    private fun onSurfaceWaitTimeout() {
        if (released) return
        surfaceWaitArmed = false
        if (live || attachedSurface != null) return
        val elapsed = if (surfaceWaitStartedAt == 0L) {
            SurfaceWaitPolicy.TIMEOUT_MS
        } else {
            SystemClock.elapsedRealtime() - surfaceWaitStartedAt
        }
        surfaceWaitStartedAt = 0L
        // 判据从"有没有 Surface"改成"Surface 在、并且宽高都 > 0"：0 尺寸的窗口同样不能 init
        // （0x0 的 VO 只出声、不出画），所以它和"没 Surface"一样落到既有回退这一支。
        val surfaceReady = MpvInitOrder.mayAttach(attachedSurface != null, viewWidth, viewHeight)
        val plansLeft = planIndex + 1 < probeOrder.size
        val action = SurfaceWaitPolicy.action(plansLeft, surfaceReady)
        WbLog.warn(
            TAG,
            "libmpv " + SurfaceWaitPolicy.timeoutLine(elapsed, action) +
                "（plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                " size=" + MpvInitOrder.sizeText(viewWidth, viewHeight) + "，没有 wid 或尺寸为 0 就不 init）",
        )
        awaitingFileLoaded = false
        failCurrentPlan("等待 Surface 超时 " + elapsed + "ms（" + action + "）")
    }

    /** 解除画面绑定：同样排进原生线程，绝不在主线程上碰句柄。 */
    fun detachSurface() {
        native.post { detachSurfaceNow() }
    }

    private fun detachSurfaceNow() {
        attachedSurface = null
        if (!created) return
        // Same teardown order as the reference client: stop rendering into the window, tell mpv it
        // must not keep a window of its own, and only then hand the Surface back.
        if (live) {
            runCatching { MPVLib.setPropertyString("vo", "null") }
            runCatching { MPVLib.setPropertyString("force-window", "no") }
        }
        callNative("detachSurface") { MPVLib.detachSurface() }
        WbLog.warn(TAG, "libmpv 已解除画面输出")
    }

    /**
     * `loadfile` replaces whatever mpv was playing. [startSeconds] is the resume position; the
     * external subtitle URLs are added once mpv reports FILE_LOADED.
     */
    fun load(
        url: String,
        startSeconds: Double,
        subtitles: List<MpvSubtitleFile> = emptyList(),
        subtitlesEnabled: Boolean = true,
    ) {
        native.post {
            if (released) return@post
            lastUrl = url
            lastStartSeconds = if (startSeconds.isFinite() && startSeconds > 0.0) startSeconds else 0.0
            lastSubtitles = subtitles
            subtitlesWanted = subtitlesEnabled
            if (!live) {
                pendingUrl = url
                WbLog.warn(TAG, "libmpv 尚未初始化，播放地址先挂起：" + loggableUrl(url))
                armSurfaceWait("loadfile 挂起")
                return@post
            }
            doLoad(url, lastStartSeconds, 0.0)
        }
    }

    fun seekAbsolute(seconds: Double) {
        if (!live) return
        if (!seconds.isFinite() || seconds < 0.0) return
        positionSeconds = seconds
        native.post {
            if (!live) return@post
            callNative("seek") { MPVLib.command(arrayOf("seek", formatSeconds(seconds), "absolute")) }
        }
    }

    fun seekRelative(deltaSeconds: Int) {
        native.post {
            if (!live) return@post
            callNative("seek") { MPVLib.command(arrayOf("seek", deltaSeconds.toString(), "relative")) }
        }
    }

    fun setPaused(value: Boolean) {
        if (!live) return
        // The flag is what the owner polls, so it moves now; the native write is queued.
        paused = value
        native.post {
            if (!live) return@post
            callNative("pause") { MPVLib.setPropertyString("pause", if (value) "yes" else "no") }
        }
    }

    /**
     * B2：倍速。mpv 的 `speed` 是运行时属性（不需要重建内核），所以这条是"立刻生效"的；
     * 上层只在真正变化时才调用，避免每拍都写一次属性。
     */
    fun setSpeed(rate: Float) {
        if (!live) return
        if (!rate.isFinite() || rate <= 0f) return
        native.post {
            if (!live) return@post
            callNative("speed") { MPVLib.setPropertyString("speed", formatSeconds(rate.toDouble())) }
        }
    }

    /** A5：音频延迟的运行时改法（设置页下一次播放也会走 init 那条路，这里服务本场即时生效）。 */
    fun updateAudioDelayMs(ms: Int) {
        audioDelayMs = ms
        if (!live) return
        native.post {
            if (!live) return@post
            callNative("audio-delay") { MPVLib.setPropertyString("audio-delay", delayText(ms)) }
        }
    }

    /** A5：缩放模式的运行时改法（三个属性一起写，顺序与 init 那条一致）。 */
    fun updateScaleMode(mode: String) {
        scaleMode = mode
        if (!live) return
        native.post {
            if (!live) return@post
            callNative("keepaspect") { MPVLib.setPropertyString("keepaspect", ScaleMode.mpvKeepaspect(mode)) }
            callNative("video-unscaled") { MPVLib.setPropertyString("video-unscaled", ScaleMode.mpvVideoUnscaled(mode)) }
            callNative("panscan") { MPVLib.setPropertyString("panscan", ScaleMode.mpvPanscan(mode)) }
        }
    }

    /** 毫秒 → mpv 的秒字符串（`-0.150` / `0.150`），日志与 setOption 共用同一份格式。 */
    private fun delayText(ms: Int): String = formatSeconds(ms / 1000.0)

    /**
     * Samples cache and throughput properties from libmpv. Position, duration, pause, and buffering
     * are observer-backed, so reading them again on every poll would only add redundant JNI calls.
     *
     * 它自己跑在 [native] 线程上（[startNativePoll]），所以这一串 JNI 读不再占主线程：以前它由
     * 播放器 UI 的 300ms ticker 调用，等于每 300ms 在主线程上做 6 次 JNI 属性读。
     */
    private fun syncFromPlayer() {
        if (!live) return
        // 音频首帧（近似）：音频时钟第一次 > 0 就是"有声音"的那一刻。只在这一拍还没采到时多读一项
        // （`audio-pts` 读不到就用观察器维护的 time-pos），采到之后这项开销消失。
        if (audioFirstFrameAtMs == 0L) {
            val audioPts = readDouble("audio-pts") ?: positionSeconds
            if (audioPts.isFinite() && audioPts > 0.0) {
                audioFirstFrameAtMs = SystemClock.elapsedRealtime()
            }
        }
        // 缓存深度（进度条上那段"已缓存"）和测速来源的原始读数一起读。四个候选属性各一次 JNI 读：
        // 上一轮只读 cache-speed，读不到就整段没有数字；现在每一拍都按实际读得到的那一条换算。
        val cacheTime = readDouble("demuxer-cache-time")
        if (cacheTime != null && cacheTime.isFinite() && cacheTime >= 0.0) cacheSeconds = cacheTime
        updateSpeedSource(
            stamp = SystemClock.elapsedRealtime(),
            speedBytesPerSec = readInt("cache-speed")?.takeIf { it >= 0 }?.toDouble(),
            cacheBytes = readInt("cache-bytes")?.takeIf { it >= 0 }?.toDouble(),
            cacheTimeSeconds = cacheTime?.takeIf { it.isFinite() && it >= 0.0 },
            fileSize = readDouble("file-size")?.takeIf { it.isFinite() && it > 0.0 },
        )
        // 稳态诊断行挂在这一拍上（原生线程）：节流 5s、plan 变更立刻打，见 [logPlaybackDiagnostics]。
        logPlaybackDiagnostics()
    }

    // ---------------------------------------------------------------- 测速：多源选择

    /** 码率提示（bit/s）：`demuxer-cache-time` 与 `file-size` 两条来源要靠它换算成字节。 */
    fun setBitrateHint(bitsPerSecond: Long) {
        val sane = if (bitsPerSecond > 0L) bitsPerSecond else 0L
        if (sane == bitrateBitsPerSecond) return
        bitrateBitsPerSecond = sane
        WbLog.warn(TAG, "测速：码率提示=" + sane + "bit/s" + (if (sane > 0L) "（换算用）" else "（未知，改用 file-size/duration）"))
    }

    /**
     * 每拍的原生线程动作：按"这一拍哪些来源读得到"决定用哪一条，再把它的原始量换算成累计字节。
     *
     * 选源规则在 [SpeedSourceSelector]（可单测）；这里只负责三件与 mpv 强相关的事：读出来的量怎么
     * 变成字节、换源时怎么保持连续、换源时打哪一行日志。
     */
    private fun updateSpeedSource(
        stamp: Long,
        speedBytesPerSec: Double?,
        cacheBytes: Double?,
        cacheTimeSeconds: Double?,
        fileSize: Double?,
    ) {
        if (fileSize != null) lastKnownFileSize = fileSize
        val bytesPerSecond = mediaBytesPerSecond()
        val decision = speedSources.observe(
            linkedMapOf(
                SpeedSource.CACHE_SPEED to (speedBytesPerSec != null),
                SpeedSource.CACHE_BYTES to (cacheBytes != null),
                SpeedSource.DEMUXER_CACHE_TIME to (cacheTimeSeconds != null && bytesPerSecond > 0.0),
                SpeedSource.FILE_SIZE to (fileSize != null && durationSeconds > 0.0),
            ),
        )
        val switched = decision.switch
        if (switched != null) {
            WbLog.warn(
                TAG,
                "测速源切换：" + switched.from.id + " → " + switched.to.id + "（原因：" + switched.reason + "）",
            )
            byteSourceId = decision.source.id
            speedRebase = true
            speedIntegrated = 0.0
            speedIntegratedAt = 0L
        }
        val raw = when (decision.source) {
            SpeedSource.CACHE_SPEED -> integrateSpeed(speedBytesPerSec, stamp)
            SpeedSource.CACHE_BYTES -> cacheBytes
            SpeedSource.DEMUXER_CACHE_TIME -> cacheTimeSeconds?.let { it * bytesPerSecond }
            SpeedSource.FILE_SIZE -> fileSize?.let { size ->
                val duration = durationSeconds
                if (duration > 0.0) size * (positionSeconds / duration).coerceIn(0.0, 1.0) else null
            }

            SpeedSource.NONE -> null
        }
        if (raw == null) {
            // 一个来源都读不到：把字段清成 -1，ViewModel 据此切到码率估算，屏幕不会掉回横杠。
            // 只要还选着某条来源就别清——那一拍读不到不代表来源没了（选择器自己按 missLimit 判）。
            if (decision.source == SpeedSource.NONE) bytesRead = -1.0
            return
        }
        if (speedRebase) {
            // 换源连续性：把新来源的第一个原始值对到"已经发布过的那个数"上，采样器看到的序列就还是
            // 单调的（否则 cache-time 的 30s×码率 换成 cache-speed 积分出的 0 会被当成倒扣，
            // 反过来则会造出一个荒唐的瞬时速率）。
            speedOffset = (if (speedPublished >= 0.0) speedPublished else 0.0) - raw
            speedRebase = false
        }
        speedPublished = (speedOffset + raw).coerceAtLeast(0.0)
        bytesRead = speedPublished
    }

    /** `cache-speed` 是速率不是累计量：按轮询自己的时钟积分，得到单调的累计字节。 */
    private fun integrateSpeed(speedBytesPerSec: Double?, stamp: Long): Double {
        val rate = speedBytesPerSec ?: return speedIntegrated
        val previous = speedIntegratedAt
        if (previous > 0L && stamp > previous) speedIntegrated += rate * (stamp - previous) / 1000.0
        speedIntegratedAt = stamp
        return speedIntegrated
    }

    /**
     * 把 "秒" 和 "字节" 互通的码率（bytes/s）。优先用调用方给的 Emby 码率；没有就拿
     * `file-size / duration` 自己算（对 mp4/mkv 这种单文件流几乎一样准，对转码流算不出来，那就是 0）。
     */
    private fun mediaBytesPerSecond(): Double {
        val hinted = bitrateBitsPerSecond
        if (hinted > 0L) return hinted / 8.0
        val duration = durationSeconds
        val size = lastKnownFileSize
        return if (size > 0.0 && duration > 0.0) size / duration else 0.0
    }

    /** 换片时把测速状态整段清掉（选择器、积分、已发布值）。 */
    private fun resetSpeedSource() {
        speedSources.reset()
        byteSourceId = SpeedSource.NONE.id
        speedPublished = -1.0
        speedOffset = 0.0
        speedIntegrated = 0.0
        speedIntegratedAt = 0L
        speedRebase = false
        lastKnownFileSize = 0.0
        bytesRead = -1.0
    }

    /**
     * Label of the subtitle track mpv is showing right now (`sid` resolved back through
     * `track-list/N/{title,lang}`), or null when subtitles are off. The play-info panel needs the
     * *actual* track, not the one the file was opened with: mpv may pick another one, or the user may
     * have switched it in the tracks sheet.
     */
    fun subtitleTrackLabel(): String? {
        if (!live || nativeBroken) return null
        val sid = readString("sid")?.trim().orEmpty()
        if (sid.isEmpty() || sid.equals("no", ignoreCase = true)) return null
        val count = readInt("track-list/count") ?: return "#" + sid
        for (index in 0 until count) {
            if (!readString("track-list/" + index + "/type").equals("sub", ignoreCase = true)) continue
            if (readInt("track-list/" + index + "/id")?.toString() != sid) continue
            val title = readString("track-list/" + index + "/title")?.takeIf { it.isNotBlank() }
            val lang = readString("track-list/" + index + "/lang")?.takeIf { it.isNotBlank() }
            return title ?: lang ?: ("#" + sid)
        }
        return "#" + sid
    }

    /** mpv exposes tracks as `track-list/N/{id,type,title,lang}`; no JSON parsing needed. */
    fun trackIdForType(type: String, position: Int): Int? {
        if (!live) return null
        if (position < 0) return null
        val count = readInt("track-list/count") ?: return null
        if (count <= 0) return null
        var seen = 0
        for (index in 0 until count) {
            val kind = readString("track-list/" + index + "/type")
            if (!kind.equals(type, ignoreCase = true)) continue
            if (seen == position) return readInt("track-list/" + index + "/id")
            seen++
        }
        return null
    }

    /**
     * 切换音轨/字幕轨。返回值表示"这一轨确实存在、切换已提交"：属性写排进原生线程，
     * 所以这里不再同步等 mpv 的结果（主线程绝不进 JNI）。
     */
    fun selectTrack(property: String, id: Int): Boolean {
        if (!live) return false
        if (property == "sid") subtitlesWanted = true
        native.post {
            if (!live) return@post
            if (property == "sid") {
                // 字幕轨：写 + 读回 + 重试全在 [selectSubtitleSid] 里，结果自己打一行。
                selectSubtitleSid(id, 1)
                return@post
            }
            val ok = callNative("set " + property) { MPVLib.setPropertyString(property, id.toString()) }
            if (ok) WbLog.warn(TAG, "libmpv 切换 " + property + "=" + id)
            else WbLog.warn(TAG, "libmpv 切换 " + property + " 失败")
        }
        return true
    }

    fun disableSubtitles() {
        subtitlesWanted = false
        if (!live) return
        native.post {
            if (!live) return@post
            callNative("sid=no") { MPVLib.setPropertyString("sid", "no") }
            WbLog.warn(TAG, "libmpv 关闭字幕：sid=no")
        }
    }

    // ---------------------------------------------------------------- diagnostics surface

    /** Newest last; the debug overlay shows the newest line and logcat gets the whole ring. */
    fun recentNativeLog(): List<String> = synchronized(nativeLog) { nativeLog.toList() }

    /**
     * One snapshot for the on-screen overlay: `plan`, `vo`, `vo-configured`,
     * `video-out-params`, `hwdec-current`, `vid`/`sid` plus the newest forwarded
     * `MpvNative` line. A screencap cannot capture the video layer, so this text is the only
     * in-the-screen evidence of what the live handle actually reports.
     */
    fun debugLines(): List<String> {
        val plan = currentPlan
        val readable = live && !nativeBroken
        val configured = if (readable) readBoolean("vo-configured") else null
        val outWidth = if (readable) readInt("video-out-params/w") ?: 0 else 0
        val outHeight = if (readable) readInt("video-out-params/h") ?: 0 else 0
        val state = when {
            released -> "released"
            !live -> "未初始化"
            probing -> "探测中"
            else -> "已确认"
        }
        val lines = arrayListOf(
            "plan=" + plan.id + " (" + state + ")",
            "vo=" + text("vo") + " gpu-context=" + plan.gpuContext,
            "vo-configured=" + configured + " video-out-params=" + outWidth + "x" + outHeight,
            "hwdec=" + plan.hwdec + " hwdec-current=" + text("hwdec-current"),
            "vid=" + text("vid") + " sid=" + text("sid"),
        )
        val newest = synchronized(nativeLog) { nativeLog.lastOrNull() }
        lines.add(newest ?: "MpvNative: (还没有日志)")
        return lines
    }

    private fun text(name: String): String {
        if (!live || nativeBroken) return "-"
        val value = readString(name)
        return if (value.isNullOrBlank()) "-" else value
    }

    /** 取证行专用格式：读不到就是 `null`，字段本身不省略。 */
    private fun valueText(value: Any?): String {
        val text = value?.toString()
        return if (text.isNullOrBlank()) "null" else text
    }

    /**
     * 拆句柄。`mpv_terminate_destroy` 是几百毫秒级的调用，所以整段排进原生线程；`released` 立刻置位，
     * 之后主线程上任何读/写入口都会自己早退，不会有人再摸这个句柄。
     */
    fun release() {
        if (released) return
        released = true
        started = false
        cancelStartupWatchdog()
        cancelSurfaceWait()
        stopNativePoll()
        native.post { teardown() }
    }

    // ---------------------------------------------------------------- native property poll

    /** 属性轮询是否已在原生线程上排好（主线程只读它做去重）。 */
    @Volatile
    private var pollArmed = false

    private val pollTask = object : Runnable {
        override fun run() {
            if (!pollArmed) return
            syncFromPlayer()
            native.postDelayed(this, pollIntervalMs())
        }
    }

    /**
     * 起播阶段（还没有首帧）读得密一点，速度采样才跟得上 200ms 的采样周期；出画面之后回到
     * [NATIVE_POLL_MS]，只要够刷新屏幕上的时钟。
     */
    private fun pollIntervalMs(): Long = if (startupMillis < 0L) NATIVE_POLL_STARTUP_MS else NATIVE_POLL_MS

    private fun startNativePoll() {
        if (pollArmed) return
        pollArmed = true
        native.removeCallbacks(pollTask)
        native.postDelayed(pollTask, NATIVE_POLL_STARTUP_MS)
    }

    private fun stopNativePoll() {
        pollArmed = false
        native.removeCallbacks(pollTask)
    }

    // ---------------------------------------------------------------- native call guards

    /**
     * A missing `libplayer.so` for the current ABI surfaces as a [LinkageError] on the very first call
     * (or as an `ExceptionInInitializerError` from [MPVLib]'s `loadLibrary`); both are recorded once so the
     * caller can fall back instead of paying for the same failure on every frame.
     */
    private fun callNative(what: String, block: () -> Unit): Boolean {
        if (nativeBroken) return false
        return try {
            block()
            true
        } catch (e: LinkageError) {
            markNativeBroken(what, e)
            false
        } catch (t: Throwable) {
            WbLog.warn(TAG, "libmpv 原生调用失败：" + what, t)
            false
        }
    }

    private fun <T> readProperty(type: String, name: String, block: () -> T?): T? {
        if (nativeBroken) return null
        val key = type + ':' + name
        val now = SystemClock.elapsedRealtime()
        val blockedUntil = failedPropertyReads[key]
        if (blockedUntil != null) {
            if (blockedUntil > now) return null
            failedPropertyReads.remove(key, blockedUntil)
        }
        return try {
            val value = block()
            if (value == null) {
                failedPropertyReads[key] = SystemClock.elapsedRealtime() + FAILED_PROPERTY_CACHE_MS
            } else {
                failedPropertyReads.remove(key)
            }
            value
        } catch (e: LinkageError) {
            markNativeBroken("get " + name, e)
            null
        } catch (t: Throwable) {
            failedPropertyReads[key] = SystemClock.elapsedRealtime() + FAILED_PROPERTY_CACHE_MS
            null
        }
    }

    private fun clearFailedPropertyReads() {
        failedPropertyReads.clear()
    }

    private fun markNativeBroken(what: String, error: Throwable) {
        if (nativeBroken) return
        nativeBroken = true
        WbLog.warn(
            TAG,
            "libmpv 原生库不可用（" + what + "）：is.xyz.mpv 需要的 libplayer.so/libmpv.so 没有打进这个 ABI",
            error,
        )
    }

    // ---------------------------------------------------------------- handle lifecycle

    /** Screen size in pixels, with a 1080p guess when the display metrics are unavailable. */
    private fun screenSize(): Pair<Int, Int> {
        val metrics = appContext.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        return if (width > 0 && height > 0) width to height else FALLBACK_WIDTH to FALLBACK_HEIGHT
    }

    /**
     * The window geometry mpv has to be told about. The measured view wins over the display metrics:
     * the display is the *upper bound* of what a full-bleed player can use, and a stale/rotated metric
     * makes mpv scale the picture for a window that is not the one it draws into — which is exactly how
     * bars appear at the sides of a 16:9 stream.
     */
    private fun surfaceSizeText(): String {
        val (width, height) = if (viewWidth > 0 && viewHeight > 0) {
            viewWidth to viewHeight
        } else {
            screenSize()
        }
        return width.toString() + "x" + height
    }

    /**
     * The screen measured its video view. Called before the Surface is attached (so the pre-init
     * `android-surface-size` option is already right) and again on every later size change, where it
     * re-applies the property — mpv never re-reads the geometry on its own, so a resize otherwise keeps
     * scaling for the old rectangle and leaves bars on screen.
     */
    fun updateSurfaceSize(
        width: Int,
        height: Int,
        surfaceBufferWidth: Int = width,
        surfaceBufferHeight: Int = height,
        fromView: Boolean = true,
    ) {
        if (released) return
        val saneWidth = width.coerceAtLeast(0)
        val saneHeight = height.coerceAtLeast(0)
        if (saneWidth == 0 || saneHeight == 0) return
        val oldWidth = viewWidth
        val oldHeight = viewHeight
        viewWidth = saneWidth
        viewHeight = saneHeight
        sizeFromView = fromView
        bufferWidth = surfaceBufferWidth.coerceAtLeast(0)
        bufferHeight = surfaceBufferHeight.coerceAtLeast(0)
        // 只在真的变了的时候打：这个回调在起播阶段会被反复调用，每次都打就成了刷屏，反而看不出
        // "第一次拿到的是 0x0、第二次才 1080x1920"这条关键序列。
        if (oldWidth != viewWidth || oldHeight != viewHeight) {
            WbLog.warn(
                TAG,
                "libmpv " + SurfaceWaitPolicy.sizeChangeLine(
                    oldWidth,
                    oldHeight,
                    viewWidth,
                    viewHeight,
                    MpvInitOrder.sizeSourceText(fromView),
                ) + "（buffer=" + bufferWidth + "x" + bufferHeight +
                    (if (live) "" else "，init 前：MPV 只读一次 android-surface-size") + "）",
            )
        }
        if (!live) {
            return
        }
        // 属性写与尺寸核对都排进原生线程；主线程只更新上面这几个字段。
        val size = surfaceSizeText()
        native.post {
            if (!live) return@post
            // 写入结果的读回值不在这里打：`ASS 渲染取证` 已经同时给出 android-surface-size 的读回值
            // 与它的写入值（量纲错 = libass 的 1 ASS 像素换算错，那一行就是判据）。
            callNative("set android-surface-size") { MPVLib.setPropertyString("android-surface-size", size) }
            if (!probing) logSizeAudit("surface-size-changed")
        }
    }

    /**
     * One line that answers "where do the bars come from?": the buffer the producer was given, the view
     * mpv was told about, the decoded video size, and the two properties that decide whether anything is
     * cropped or letterboxed. `buffer != view` is a producer bug, `view != video aspect` is a letterbox
     * (correct but visible), and a nonzero `panscan` would crop instead.
     */
    fun logSizeAudit(stage: String) {
        if (!live || nativeBroken) return
        val videoWidth = readInt("video-params/w") ?: 0
        val videoHeight = readInt("video-params/h") ?: 0
        val outWidth = readInt("video-out-params/w") ?: 0
        val outHeight = readInt("video-out-params/h") ?: 0
        val aspect = readDouble("video-out-params/aspect")
        WbLog.warn(
            TAG,
            "libmpv 画面尺寸核对：buffer=" + bufferWidth + "x" + bufferHeight +
                " view=" + viewWidth + "x" + viewHeight +
                " video=" + videoWidth + "x" + videoHeight +
                " aspect=" + aspect + " keepaspect=" + readString("keepaspect") +
                " panscan=" + readString("panscan") + " video-unscaled=" + readString("video-unscaled") +
                " video-out-params=" + outWidth + "x" + outHeight +
                " vo=" + currentPlan.vo + " stage=" + stage,
        )
    }

    /** create -> options of [currentPlan]. No `init()` yet: the Surface is attached to the bare handle. */
    private fun createHandle(): Boolean {
        if (created) return true
        // A live handle is the precondition for every later native call; without this check a
        // dead handle keeps `created` true and playback degrades to audio-only silently.
        val handleCreated = runCatching { MPVLib.create(appContext) }.getOrDefault(false)
        if (!handleCreated) {
            WbLog.warn(TAG, "libmpv 创建失败（句柄为空）：这个 ABI 可能没有可用的 libplayer.so/libmpv.so")
            return false
        }
        created = true
        openedFileOnce = false
        runCatching { MPVLib.addObserver(observer) }
        runCatching { MPVLib.addLogObserver(logObserver) }
        applyOptions(currentPlan)
        return true
    }

    /** Runs between create and init; every value is best effort. */
    private fun applyOptions(plan: VoPlan) {
        val applied = LinkedHashMap<String, Int>()
        // Bare driver name only: mpv >= 0.23 rejects `vo=name:sub-option` outright.
        applied["vo"] = option("vo", plan.vo)
        if (plan.gpuContext != null) applied["gpu-context"] = option("gpu-context", plan.gpuContext)
        if (plan.gpuApi != null) applied["gpu-api"] = option("gpu-api", plan.gpuApi)
        // 只能软解的片源（10-bit H.264）优先级最高：连"硬解优先"的偏好也不覆盖它 —— 明知道硬件档
        // 出不了画面，再试一次只是把同样的等待再交一遍（见 [forceSoftwareDecode]）。
        // A5：解码方式偏好优先于方案表自带的 hwdec（[DecodeMode.mpvHwdec] 返回 null = 不动方案）。
        val hwdecOverride = if (forceSoftwareDecode) {
            DecodeMode.HWDEC_SOFTWARE
        } else {
            DecodeMode.mpvHwdec(decodeMode, plan.hwdec)
        }
        applied["hwdec"] = option("hwdec", hwdecOverride ?: plan.hwdec)
        if (hwdecOverride != null) {
            WbLog.warn(TAG, "libmpv hwdec 按解码偏好覆盖：plan=" + plan.hwdec + " → " + hwdecOverride + "（偏好=" + decodeMode + "）")
        }
        // A5：音频延迟。偏好是毫秒，mpv 的 audio-delay 是秒。
        applied["audio-delay"] = option("audio-delay", delayText(audioDelayMs))
        applied["android-surface-size"] = option("android-surface-size", surfaceSizeText())
        // Geometry, explicitly: the picture must fill the whole surface, and nothing may be cropped.
        // `keepaspect` is mpv's default, but stating it makes the audit line readable; `panscan=0`
        // (not 1) is deliberate — bars at the sides of a stream whose aspect differs from the window
        // are correct, and cropping the image to hide them would be the wrong fix. Removing real bars
        // is the job of the size sync above.
        // A5：缩放模式 → 三个选项的组合（见 [ScaleMode]；"裁剪"是 panscan 拉满，不是缩窗口）。
        applied["keepaspect"] = option("keepaspect", ScaleMode.mpvKeepaspect(scaleMode))
        applied["keepaspect-window"] = option("keepaspect-window", "yes")
        applied["video-unscaled"] = option("video-unscaled", ScaleMode.mpvVideoUnscaled(scaleMode))
        applied["panscan"] = option("panscan", ScaleMode.mpvPanscan(scaleMode))
        // Fallback chain instead of a single driver: if audiotrack cannot open its stream, mpv tries
        // opensles in the same init step instead of failing the whole audio track.
        applied["ao"] = option("ao", "audiotrack,opensles")
        applied["keep-open"] = option("keep-open", "no")
        applied["force-window"] = option("force-window", "no")
        applied["sub-auto"] = option("sub-auto", "fuzzy")
        // 字幕的样式/几何/字体在 [applySubtitleStyleOptions] 里逐项写并逐项打返回码。
        applySubtitleStyleOptions(applied)
        applied["osd-level"] = option("osd-level", "0")
        // Verbose native log: the only way to see why a VO or a decoder refused the stream.
        applied["msg-level"] = option("msg-level", "all=v")
        applied["terminal"] = option("terminal", "yes")
        // https 能不能打开取决于 CA：Android 的系统 CA 是散装 PEM **目录**，而 ffmpeg 的 ca_file
        // （mpv 的 tls-ca-file）只接受单文件 PEM。目录直接写进去，OpenSSL 的
        // SSL_CTX_load_verify_locations(file, NULL) 必然失败 —— 握手失败、demuxer 永远打不开文件，
        // 表现出来就是"只有 track-list 缺失"。所以先合并成一个 bundle 再交给 mpv。
        applied[MpvTlsPolicy.OPT_CA_FILE] = applyTlsCaOption()
        applyTlsVerifyOption(applied)
        val summary = applied.entries.joinToString(" ") { entry -> entry.key + "=" + entry.value }
        WbLog.warn(TAG, "libmpv 选项返回码（0=接受）：" + summary)
        WbLog.warn(
            TAG,
            "libmpv 本轮视频输出方案：plan=" + plan.id + " vo=" + plan.vo + " gpu-context=" + plan.gpuContext +
                " gpu-api=" + plan.gpuApi + " hwdec=" + plan.hwdec,
        )
        applyStartupOptions(plan)
    }

    /**
     * 把系统 CA 交给 mpv。返回值就是选项返回码（0=接受），后面 [logOpenDiagnostics] 还会读回一次 ——
     * 返回码只说明"这个构建认这个选项名"，读回值才说明"值真的进去了"。
     *
     * 顺序：先看有没有现成的单文件 PEM（少数 ROM 有），没有再合并散装目录。两者都没有时**不写**这个
     * 选项（写一个不存在的路径等于把 mpv 的默认 CA 查找也一起关掉），并把结论打进日志。
     */
    private fun applyTlsCaOption(): Int {
        val sources = MpvTlsPolicy.describeSources()
        val direct = MpvTlsPolicy.pickBundleFile(sources)
        val directories = MpvTlsPolicy.pickCertificateDirectories(sources)
        val bundle = if (direct == null && directories.isNotEmpty()) {
            val out = File(appContext.filesDir, MpvCaBundle.FILE_NAME)
            runCatching { MpvCaBundle.build(directories.map { File(it) }, out) }.getOrNull()
        } else {
            null
        }
        val merged = bundle?.takeIf { it.certCount > 0 }
        val path = direct ?: merged?.path
        if (path == null) {
            WbLog.warn(
                TAG,
                "libmpv 没有可用的 CA 单文件（候选：" + MpvTlsPolicy.describe(sources) +
                    (if (bundle == null) "" else "，合并结果：" + bundle.detail) +
                    "），tls-ca-file 不写，https 只能靠 mpv 自己的默认查找",
            )
            return -1
        }
        val code = option(MpvTlsPolicy.OPT_CA_FILE, path)
        WbLog.warn(
            TAG,
            MpvTlsPolicy.caLine(sources, path, bundle?.certCount ?: 0, bundle?.reused ?: false, code),
        )
        return code
    }

    /**
     * `tls-verify=no` 的**唯一**入口：应用私有目录里的开关文件 + debug 构建（[MpvTlsDebugSwitch]）。
     *
     * 默认永远是打开校验：关掉校验意味着任何中间人都能替换视频内容或把播放地址重定向到任意主机，
     * 所以这里不是"修复"，是排障。开关生效时那行日志会写明安全性影响；release 构建里即使文件存在
     * 也拒绝执行，并把拒绝本身打进日志（不然"我明明放了开关"会变成一个查不出原因的谜）。
     */
    private fun applyTlsVerifyOption(applied: MutableMap<String, Int>) {
        val directory = appContext.filesDir
        if (MpvTlsDebugSwitch.enabled(directory, BuildConfig.DEBUG)) {
            applied[MpvTlsPolicy.OPT_VERIFY] = option(MpvTlsPolicy.OPT_VERIFY, "no")
            WbLog.warn(TAG, MpvTlsPolicy.verifyOffLine())
            return
        }
        val switchFile = MpvTlsDebugSwitch.switchFile(directory)
        if (switchFile != null && runCatching { switchFile.isFile }.getOrDefault(false)) {
            WbLog.warn(TAG, MpvTlsPolicy.verifyOffRefusedLine())
        }
    }

    // ---------------------------------------------------------------- ASS 渲染几何与字体

    /**
     * 本机 /system/fonts 里真实存在的字体文件名。读目录失败（或目录不存在）= 空集合，这不是错误：
     * 那种设备上只剩 [AssRenderOptions.FALLBACK_FAMILY] 一个家族名，行为与不设置 `sub-font` 一样。
     */
    private fun systemFontFiles(): Set<String> =
        runCatching { File(AssRenderOptions.FONTS_DIR).list()?.toSet().orEmpty() }.getOrDefault(emptySet())

    /**
     * 字幕倍数：1080p = 1.0（原样），4K = 2.0 —— 字幕是画进画面的内容，跟画幅走，所以取
     * [PlayerScale.overlayRatio]（全站倍率），不吃播放页控件那个 [PlayerScale.MaxRatio] 封顶：
     * 封到 1.5 会让 4K 的字幕反而比 1080p 小 25%。
     *
     * 取当前配置的稳定宽度（宽高里的大值）：libass 渲染的是纯文本，跟窗口走就够了，不需要
     * 主题那条"峰值不回退"的会话记忆。
     */
    private fun subtitleScale(): Float {
        val config = appContext.resources.configuration
        return PlayerScale.overlayRatio(config.screenWidthDp, config.screenHeightDp)
    }

    /** 交给 mpv 的字幕选项（顺序固定，取值与理由见 [AssRenderOptions.styleOptions]）。 */
    private fun subtitleStyleOptions(): List<Pair<String, String>> =
        AssRenderOptions.styleOptions(AssRenderOptions.FONTS_DIR, assFontFamilies(), subtitleScale())

    private fun assFontFamilies(): String = AssRenderOptions.fontFamilies(systemFontFiles())

    /**
     * init **之前**的字幕选项。mpv 只在这一步接受 `mpv_set_option`，返回码逐个打进一行：
     * 0=接受，非 0=这个构建不认（此时 mpv 用自己的默认值，播放不受影响）。
     */
    private fun applySubtitleStyleOptions(applied: MutableMap<String, Int>) {
        val detail = StringBuilder()
        for ((key, value) in subtitleStyleOptions()) {
            val code = option(key, value)
            applied[key] = code
            if (detail.isNotEmpty()) detail.append(' ')
            detail.append(key).append('=').append(value).append("(code=").append(code).append(')')
        }
        val matched = AssRenderOptions.matchedFontFiles(systemFontFiles())
        WbLog.warn(
            TAG,
            "libmpv 字幕样式选项（init 前，code=0 表示接受）：" + detail,
        )
        WbLog.warn(
            TAG,
            "libmpv 字幕字体：" + AssRenderOptions.FONTS_DIR + " 里命中的中文字体=" +
                (if (matched.isEmpty()) "无（只用 " + AssRenderOptions.FALLBACK_FAMILY + " 兜底）" else matched.joinToString(",")) +
                " 解析出的家族列表=" + assFontFamilies(),
        )
    }

    /**
     * init **之后**再写一遍同样的值：一部分构建把选项"接受了但不生效"，property 写才是生效的那
     * 一次，所以两处都写。读回值（尤其是 `sub-ass-override`）就是下一轮排查的直接证据。
     */
    private fun applySubtitleRuntimeProperties() {
        val parts = StringBuilder()
        for ((key, value) in subtitleStyleOptions()) {
            val ok = callNative("set " + key) { MPVLib.setPropertyString(key, value) }
            val readBack = if (ok) readString(key) else null
            if (parts.isNotEmpty()) parts.append(' ')
            parts.append(key).append('=').append(value)
            parts.append(if (ok) "(读回=" + valueText(readBack) + ")" else "(原生调用失败)")
        }
        WbLog.warn(TAG, "libmpv 字幕样式属性（init 后写回）：" + parts)
        // 读回 null/空 = 这个构建的 libass 没有"字体目录"概念，字体只能靠 sub-font 的家族列表决定。
        if (readString("sub-fonts-dir").isNullOrBlank()) {
            WbLog.warn(
                TAG,
                "libmpv sub-fonts-dir 未生效（读回为空），字幕字体改由 sub-font=" + assFontFamilies() + " 决定",
            )
        }
    }

    /**
     * 一行 ASS 渲染取证：每次 file-loaded 之后一次（全仓唯一的调用点），不刷屏。
     *
     * 每一栏都是"mpv 当前真实读回值"，读不到的写 `null`（绝不省略字段）。下一轮排查只需要看这一行：
     *  - `android-surface-size` 与后面的 `（写入=…）` 不一致 = 属性写没生效；
     *  - `osd-dimensions` 与 `android-surface-size` 不一致 = libass 的 1 ASS 像素换算比例是错的
     *    （量纲错 = 位置偏、字号偏大/偏小、跑出画面）；
     *  - `sub-ass-override` 不是 `no`，或 `sub-scale` 不是 1 = 样式被 mpv 覆盖/二次缩放；
     *  - `sub-fonts-dir`/`sub-font` 为 `null` = 字体来源没生效（中文回退成西文字体、行高错）。
     */
    private fun logAssRenderEvidence(stage: String) {
        if (!live || nativeBroken) return
        val osdWidth = readInt("osd-dimensions/w")
        val osdHeight = readInt("osd-dimensions/h")
        val outWidth = readInt("video-out-params/w")
        val outHeight = readInt("video-out-params/h")
        val aspect = readDouble("video-out-params/aspect")
        WbLog.warn(
            TAG,
            "ASS 渲染取证[" + stage + "]：android-surface-size=" + valueText(readString("android-surface-size")) +
                "（写入=" + surfaceSizeText() + " view=" + viewWidth + "x" + viewHeight +
                " buffer=" + bufferWidth + "x" + bufferHeight + "）" +
                " osd-dimensions=(" + valueText(osdWidth) + "," + valueText(osdHeight) + ")" +
                " video-out-params=(" + valueText(outWidth) + "," + valueText(outHeight) + "," + valueText(aspect) + ")" +
                " sub-scale=" + valueText(readString("sub-scale")) +
                " sub-ass-override=" + valueText(readString("sub-ass-override")) +
                " sub-visibility=" + valueText(readString("sub-visibility")) +
                " sub-fonts-dir=" + valueText(readString("sub-fonts-dir")) +
                " sub-font=" + valueText(readString("sub-font")) +
                " sub-ass-vsfilter-aspect-compat=" + valueText(readString("sub-ass-vsfilter-aspect-compat")) +
                " sub-use-margins=" + valueText(readString("sub-use-margins")) +
                " sub-scale-with-window=" + valueText(readString("sub-scale-with-window")) +
                " sid=" + valueText(readString("sid")),
        )
    }

    /**
     * The options that decide how *fast* the first frame arrives and how the stream is fed afterwards.
     * Every value is best effort: the return code lands on the shared 选项返回码-style line, a refused
     * option keeps the mpv default, and nothing here can fail a load.
     *
     * The parameter choices follow a reference client whose mpv call sequence was read for its *choices*
     * (option names and values re-expressed here, no code copied):
     *  - `ao=audiotrack,opensles`: a driver list, so one audio backend failing costs a retry, not a track.
     *  - `hwdec-codecs`: hardware decode is only attempted for codecs Android actually has a decoder for;
     *    otherwise mpv spends start-up time probing hwdec for every exotic codec in the container and
     *    then falls back to software anyway.
     *  - `vd-lavc-film-grain=cpu`: grain synthesis on the CPU instead of a GLSL shader, which removes a
     *    shader compile from the first frames on GPUs that only partly support it.
     *  - `demuxer-max-bytes` / `demuxer-max-back-bytes`: the forward window absorbs a network stall, the
     *    back window is what makes a small rewind instant; both stated explicitly instead of inheriting
     *    whatever the bundled build defaults to.
     *
     * The start-up / steady split is deliberate: the cache is opened wide for the first frame (a long
     * time-based read-ahead plus a big forward window means the demuxer thread is already pulling the
     * next segments while the decoder and the VO warm up, which removes the "first frame, then it hangs
     * for a second" pattern), and [applySteadyStateBuffers] closes it again once the picture is up so a
     * two-hour high-bitrate remux does not hold that window for its whole run.
     *
     * 例外是 `cache-pause`：它不让"窗口大"帮上忙，而是让 mpv 干等窗口填满才出画面
     * ([STARTUP_CACHE_PAUSE])，所以起播窗口把它连同 [STARTUP_CACHE_PAUSE_WAIT] 一起关掉，首帧后再
     * 随缓冲窗口一起恢复默认值。
     */
    private fun applyStartupOptions(plan: VoPlan) {
        val applied = LinkedHashMap<String, Int>()
        applied["cache"] = option("cache", "yes")
        applied["cache-secs"] = option("cache-secs", STARTUP_CACHE_SECS)
        // `cache-pause` 默认开启：mpv 会先把缓存填到 cache-secs 才放第一帧，这段空等正是"点了
        // 播放要愣好几秒"的来源。起播窗口关掉它（wait 同时归零，不留一个自己已经不需要的门槛），
        // 首帧后由 [applySteadyStateBuffers] 恢复默认的 yes —— 长片还得靠它扛住网络抖动。
        applied["cache-pause"] = option("cache-pause", STARTUP_CACHE_PAUSE)
        applied["cache-pause-wait"] = option("cache-pause-wait", STARTUP_CACHE_PAUSE_WAIT)
        applied["demuxer-readahead-secs"] = option("demuxer-readahead-secs", STARTUP_READAHEAD_SECS)
        applied["demuxer-max-bytes"] = option("demuxer-max-bytes", STARTUP_DEMUXER_MAX_BYTES)
        applied["demuxer-max-back-bytes"] = option("demuxer-max-back-bytes", STARTUP_DEMUXER_MAX_BACK_BYTES)
        // Stop sniffing the container sooner. `probesize` is bytes, so its meaning cannot drift between
        // mpv versions; the analyseduration knob was deliberately left alone (its unit changed between
        // releases, and a wrong unit silently breaks stream detection instead of being rejected).
        applied["demuxer-lavf-probesize"] = option("demuxer-lavf-probesize", LAVF_PROBE_BYTES)
        // Transfer-block sizes for the two layers under the demuxer. A reference client tunes the same
        // two numbers on its HTTP stack (read chunk, download-size threshold) for the same reason: a
        // high-bitrate stream pulled in 32KiB bites wakes the demuxer thread far more often than it
        // needs to, and every wakeup that finds too little data is a stutter candidate. 256KiB is what
        // lavf is asked for, 1MiB is the low-level read over http(s) - both are noise next to the
        // demuxer window above, and both are refused harmlessly on a build that dropped them.
        applied["demuxer-lavf-buffersize"] = option("demuxer-lavf-buffersize", DEMUXER_LAVF_BUFFER_BYTES)
        applied["stream-buffer-size"] = option("stream-buffer-size", STREAM_BUFFER_BYTES)
        applied["hwdec-codecs"] = option("hwdec-codecs", HWDEC_CODECS)
        // 弱机调优组：framedrop=vo / video-sync=audio（画音优先保音）+ vd-lavc-threads=0（线程数交回
        // lavc）+ deband/interpolation 显式关掉；软件档再补 bilinear 缩放与 clip 色调映射。
        // 全部只影响"起来之后"的策略，不动起播窗口（见 [MpvTuning] 的边界说明）。
        applySmoothnessOptions(plan, applied)
        // 代理：init 之前把 `http-proxy` 定下来（这一步被拒的概率远低于 init 之后的重写）。地址还
        // 没来也不要紧，[doLoad] 在 loadfile 前会按真正的地址再判一次。
        applyNetworkProxy(pendingUrl ?: lastUrl)
        // With mediacodec-copy the frames are already copied into system memory, so lavc direct
        // rendering has no fast path left here; `no` skips a failed attempt on every format change.
        applied["vd-lavc-dr"] = option("vd-lavc-dr", "no")
        applied["vd-lavc-film-grain"] = option("vd-lavc-film-grain", "cpu")
        // Every URL this app plays is http(s) from the Emby server: a dropped connection then resumes
        // inside the same demuxer session instead of ending playback. Ignored for non-http inputs.
        applied["stream-lavf-o"] = option("stream-lavf-o", STREAM_LAVF_RECONNECT)
        // 软解档的 vd-lavc-fast / vd-lavc-skiploopfilter 与线程数都在 [applySmoothnessOptions] 里、
        // 从 [MpvTuning.softwareOptions] 统一写（一个写入点，一组返回码）。
        val summary = applied.entries.joinToString(" ") { entry -> entry.key + "=" + entry.value }
        WbLog.warn(TAG, "libmpv 起播参数返回码（0=接受）：" + summary)
        // 软解方案的调优一行汇总：日志里直接能读到"这次起播到底调了哪几个数"。
        if (plan.hwdec == HWDEC_NONE) {
            WbLog.warn(
                TAG,
                SoftDecodeTuning.line(
                    cacheSecs = STARTUP_CACHE_SECS,
                    readaheadSecs = STARTUP_READAHEAD_SECS,
                    probeBytes = LAVF_PROBE_BYTES,
                ),
            )
        }
    }

    /**
     * 弱机调优选项的唯一写入点：值来自 [MpvTuning]，这里只负责写 + 收返回码 + 打一行。
     *
     * 一行里逐项带返回码，是为了让"这个构建认不认这一项"能直接在 logcat 上读出来：非 0 的那一项 mpv
     * 用的是自己的默认值，播放不受影响，但也不能当成"已经优化了"。
     */
    private fun applySmoothnessOptions(plan: VoPlan, applied: MutableMap<String, Int>) {
        val written = ArrayList<MpvTuning.Written>()
        // 软件解码档把线程数钉成 CPU 核数：`vd-lavc-threads=0`（自动）在部分 mpv 构建上会退化成单线程，
        // 而 10-bit H.264 1080p 软解正是最吃线程的那一类。硬件档保持 0（那里线程数没有意义）。
        val software = plan.softwareDecode()
        val threads = if (software) {
            MpvTuning.threadsFor(Runtime.getRuntime().availableProcessors())
        } else {
            MpvTuning.VD_LAVC_THREADS
        }
        if (software) {
            WbLog.warn(
                TAG,
                "libmpv 软件解码线程数：" + threads + "（CPU 核数=" + Runtime.getRuntime().availableProcessors() +
                    "，hwdec=no，vd-lavc-fast=" + MpvTuning.VD_LAVC_FAST + "）",
            )
        }
        // 网络组（network-timeout）与弱机组同一个写入点、同一行日志：两者都是"可被 mpv 拒绝"的选项，
        // 拒绝的证据必须是同一种 `key=value(code)` 形式。
        for ((key, value) in MpvTuning.options(software, threads) + MpvTuning.networkOptions()) {
            val code = option(key, value)
            applied[key] = code
            written.add(MpvTuning.Written(key, value, code))
        }
        WbLog.warn(TAG, MpvTuning.logLine(written))
    }

    /**
     * mpv 侧的代理：一个判定（[MpvTuning.proxyDecision]）+ 一个写入点 + 两行日志。
     *
     * 两个调用点，理由不同：
     *  - [applyStartupOptions]（`init()` 之前）：这是 libmpv 保证接受选项的时机，句柄起来时就已经带着
     *    正确的 `http-proxy`；
     *  - [doLoad]（`loadfile` 之前）：地址会变（换服务器、换线路），init 之后能不能再改由返回码说出来 ——
     *    被拒时 mpv 保留 init 时那个值，日志里是明白的证据，不会静默变成"直连"。
     *
     * 判定与上一次相同就一个字都不写（mpv 的 http-proxy 是全局选项，写一次持续有效）。认证两项的值
     * 由 [MpvTuning.redactForLog] 脱掉，返回码照旧可核对。
     */
    private fun applyNetworkProxy(url: String?) {
        val decision = MpvTuning.proxyDecision(PlaybackHttp.proxyConfig(), url)
        if (decision.proxyUrl == appliedProxyUrl) return
        val written = ArrayList<MpvTuning.Written>(decision.options.size)
        for ((key, value) in decision.options) {
            // 凭据那一项连"设置失败"日志都不许带值：quiet 让下面那行脱敏后的返回码说话。
            val code = option(key, value, quiet = MpvTuning.isCredentialOption(key))
            written.add(MpvTuning.Written(key, value, code))
        }
        appliedProxyUrl = decision.proxyUrl
        WbLog.warn(TAG, decision.logLine)
        WbLog.warn(TAG, MpvTuning.logLine(MpvTuning.redactForLog(written), MpvTuning.PROXY_LABEL))
    }

    /**
     * First frame is up: close the start-up cache window back to a steady one. The start-up values exist
     * to feed the decoder and the VO as fast as possible; keeping them for a whole film only costs
     * memory on a high-bitrate remux. Written as properties (this runs after init), read back, and logged
     * with the value that actually stuck.
     */
    private fun applySteadyStateBuffers() {
        if (steadyStateApplied) return
        steadyStateApplied = true
        native.post { applySteadyStateBuffersNow() }
    }

    /**
     * 首帧之后回落缓冲窗口：纯属性写 + 读回，排在原生线程上做。
     *
     * 码率已知（[setBitrateHint] 在 loadfile 之前就已经调过）且 >= 20Mbps 时改用
     * [MpvHighBitrate] 那一套更大的窗口 —— 稳态才是"播放中卡顿"真正发生的地方；低码率片源照旧。
     */
    private fun applySteadyStateBuffersNow() {
        if (!live) return
        val highBitrate = MpvHighBitrate.applies(bitrateBitsPerSecond)
        val writes = ArrayList<Pair<String, String>>(8)
        if (highBitrate) {
            writes.addAll(MpvHighBitrate.steadyOptions())
        } else {
            writes.add("demuxer-max-bytes" to STEADY_DEMUXER_MAX_BYTES)
            writes.add("demuxer-max-back-bytes" to STEADY_DEMUXER_MAX_BACK_BYTES)
            writes.add("demuxer-readahead-secs" to STEADY_READAHEAD_SECS)
            writes.add("cache-secs" to STEADY_CACHE_SECS)
        }
        // 首帧之后把 mpv 的缓存停顿恢复成默认：起播窗口靠"不等缓存"换出画面速度，长片却需要
        // 它——没有这道闸门，一次网络抖动就是无声掉帧，而 mpv 默认是停下来等缓存回来。
        writes.add("cache-pause" to STEADY_CACHE_PAUSE)
        writes.add("cache-pause-wait" to STEADY_CACHE_PAUSE_WAIT)
        // 高码率 + 软解档：再省一层解码算力（硬解档不写这两项，见 [MpvHighBitrate]）。
        if (highBitrate && currentPlan.softwareDecode()) {
            writes.addAll(MpvHighBitrate.softwareOptions())
        }
        val parts = StringBuilder()
        for ((key, value) in writes) {
            val ok = callNative("set " + key) { MPVLib.setPropertyString(key, value) }
            val readBack = if (ok) readString(key) else null
            if (parts.isNotEmpty()) parts.append(' ')
            parts.append(key).append('=').append(value)
            parts.append(if (ok) "(读回=" + (readBack ?: "?") + ")" else "(原生调用失败)")
        }
        // MPVLib.setPropertyString swallows mpv's own error code, so the read-back is the proof: a value
        // that still reads as the start-up number means this build refuses the change at runtime and mpv
        // keeps the (larger) start-up window. Harmless for playback, visible in the line above.
        WbLog.warn(
            TAG,
            "libmpv 起播缓冲已回落（首帧后，" + MpvHighBitrate.tierText(highBitrate) +
                " 码率=" + bitrateBitsPerSecond + "bit/s）：" + parts,
        )
    }

    private fun option(key: String, value: String, quiet: Boolean = false): Int {
        if (nativeBroken) return -1
        return try {
            val code = MPVLib.setOptionString(key, value)
            if (code != 0 && !quiet) {
                WbLog.warn(TAG, "libmpv 不接受选项 " + key + "=" + value + "（code=" + code + "），改用默认值")
            }
            code
        } catch (e: LinkageError) {
            markNativeBroken("setOptionString(" + key + ")", e)
            -1
        } catch (t: Throwable) {
            if (!quiet) WbLog.warn(TAG, "libmpv 设置选项 " + key + " 失败，改用默认值", t)
            -1
        }
    }

    private fun initialize(): Boolean {
        PlayerTrace.mark("mpv init 开始")
        val surface = attachedSurface
        val surfaceReady = surface != null && surface.isValid
        // 尺寸来源：view = 量到了窗口，fallback = 退回屏幕尺寸（view 还没量出来的那次）。这一项决定了
        // android-surface-size 写进去的到底是哪个数，所以和尺寸一起打在同一行。
        val sizeMeasuredFromView = sizeFromView && viewWidth > 0 && viewHeight > 0
        // 每次 init 前一行"顺序取证"：init 的那一刻画面出口在不在、窗口多大（含来源）、是哪一种 Surface。
        WbLog.warn(
            TAG,
            "libmpv " + MpvInitOrder.line(
                surfaceReady = surfaceReady,
                width = viewWidth,
                height = viewHeight,
                texture = surfaceIsTexture,
                keepaspect = readString("keepaspect"),
                vo = currentPlan.vo,
                sizeFromView = sizeMeasuredFromView,
            ) + "（plan=" + currentPlan.id + "，init 前最后一项检查）",
        )
        if (!MpvInitOrder.mayInit(surfaceReady, viewWidth, viewHeight)) {
            // 这就是"有声音、没画面"的唯一入口：没有 wid 的 init 照样会打开音频设备，VO 却永远等不到
            // 输出窗口（vo-configured=false / video-out-params=0x0 / vid=no）。宁可不 init、让上层走
            // 回退，也不做一个"能出声的坏句柄"。
            WbLog.warn(
                TAG,
                "libmpv surface 未就绪或尺寸为 0，拒绝 init（没有 wid / 0 尺寸的内核只会出声、不会出画）：" +
                    SurfaceWaitPolicy.sizeWaitLine(viewWidth, viewHeight) + "，等 Surface/尺寸回调后重试绑定",
            )
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        if (!callNative("init") { MPVLib.init() }) {
            PlayerTrace.mark("mpv init 失败")
            WbLog.warn(TAG, "libmpv 初始化失败 线程=" + threadName())
            destroyHandle(initialized = false)
            return false
        }
        live = true
        observeProperties()
        WbLog.warn(
            TAG,
            "libmpv 初始化完成（plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                "，init 耗时=" + (SystemClock.elapsedRealtime() - startedAt) + "ms 线程=" + threadName() + "）",
        )
        // mpv-android re-applies the video output and the surface geometry as *properties* after init;
        // the same value passed as a pre-init option is accepted but ignored, which is exactly the
        // "audio plays, picture stays black" case this whole probe has to avoid.
        applyRuntimeProperties()
        startNativePoll()
        val parked = pendingUrl
        if (parked != null) {
            pendingUrl = null
            doLoad(parked, lastStartSeconds, positionSeconds)
        } else {
            // 内核已经 init，但播放地址还没到手（上层那条投递入口还没跑）。给"地址到没到"一个预算：
            // 到点命令流里仍然没有 loadfile，看门狗会把它判成内部状态错误（不消耗 VO 方案、不写
            // mpvVideoSupported），而不是让探测循环空等 track-list 到 plan 用尽、把偶发变成永久禁用。
            armStartupWatchdog()
        }
        PlayerTrace.mark("mpv init 结束")
        return true
    }

    /** Post-init property writes; this is the only moment they are worth anything. */
    private fun applyRuntimeProperties() {
        val vo = currentPlan.vo
        callNative("set vo") { MPVLib.setPropertyString("vo", vo) }
        val size = surfaceSizeText()
        callNative("set android-surface-size") { MPVLib.setPropertyString("android-surface-size", size) }
        // The pre-init option is accepted but ignored for panscan/keepaspect on some builds; the
        // property write is the one that takes effect, so both are stated here.
        callNative("set panscan") { MPVLib.setPropertyString("panscan", "0.0") }
        callNative("set keepaspect") { MPVLib.setPropertyString("keepaspect", "yes") }
        callNative("set video-unscaled") { MPVLib.setPropertyString("video-unscaled", "no") }
        WbLog.warn(
            TAG,
            "libmpv 运行时属性：vo=" + vo + " android-surface-size=" + size +
                "（view=" + viewWidth + "x" + viewHeight + "） panscan=0 keepaspect=yes video-unscaled=no",
        )
        // 字幕的样式/字体属性同样只在这时生效：init 前写的那些有一部分构建会忽略。
        applySubtitleRuntimeProperties()
    }

    /** Full restart on a new window / on the next probe plan: options only apply to a fresh handle. */
    private fun rebuild(surface: Surface, plan: VoPlan, resumeSeconds: Double): Boolean {
        val url = lastUrl
        if (url == null) {
            WbLog.warn(TAG, "libmpv 重建内核时还没有播放地址")
            return false
        }
        val resume = if (resumeSeconds.isFinite() && resumeSeconds > 0.0) resumeSeconds else 0.0
        teardown()
        currentPlan = plan
        if (!createHandle()) return false
        if (!callNative("attachSurface") { MPVLib.attachSurface(surface) }) {
            WbLog.warn(TAG, "libmpv 重建后绑定 Surface 失败")
            destroyHandle(initialized = false)
            return false
        }
        attachedSurface = surface
        pendingUrl = url
        lastStartSeconds = resume
        positionSeconds = resume
        return initialize()
    }

    private fun teardown() {
        // 拆句柄之后这一代的起播窗口就没有意义了：留着它只会把下一个内核的日志算进上一代。
        closeOpenLogWindow()
        cancelStartupWatchdog()
        cancelPlanFastFail()
        cancelSurfaceWait()
        audioNoVideoStreak = 0
        pictureVisible = false
        probeStartPosition = 0.0
        vidAutoSelectedForPlan = false
        probeToken++
        probing = false
        probeStartedAt = 0L
        probeArmedForPlan = null
        fileLoadedGeneration = -1
        loadfileSubmittedGeneration = -1
        loadRecoveryUsed = false
        appliedProxyUrl = null
        attachedSurface = null
        // 环境快照"每场一次"：换一场就重新允许打一行（它描述的是这一台设备在这一场里的取值）。
        envLogged = false
        destroyHandle(initialized = live)
    }

    /**
     * The JNI wrapper rejects every call on a handle that was never initialised, so an abandoned
     * created handle is initialised first and only then destroyed; otherwise the native context leaks.
     */
    private fun destroyHandle(initialized: Boolean) {
        if (!created && !live) return
        // 先把闸门放下：主线程上的每个读/写入口都以 live 为前置条件，句柄正在拆的时候没人能进来。
        val wasLive = live
        live = false
        stopNativePoll()
        runCatching { MPVLib.removeObserver(observer) }
        runCatching { MPVLib.removeLogObserver(logObserver) }
        if (wasLive) {
            // Reference teardown order: drop the video output, forbid mpv from owning a window, then
            // release the surface. Doing this before destroy() keeps a destroyed handle from touching
            // a Surface the view has already torn down.
            runCatching { MPVLib.setPropertyString("vo", "null") }
            runCatching { MPVLib.setPropertyString("force-window", "no") }
        }
        if (initialized || attachedSurface != null) {
            callNative("detachSurface") { MPVLib.detachSurface() }
        }
        if (!wasLive) {
            callNative("init") { MPVLib.init() }
                .let { ok -> if (!ok) WbLog.warn(TAG, "libmpv 未初始化的句柄 init 失败") }
        }
        val destroyStartedAt = SystemClock.elapsedRealtime()
        if (callNative("destroy") { MPVLib.destroy() }) {
            WbLog.warn(
                TAG,
                "libmpv 已销毁（耗时=" + (SystemClock.elapsedRealtime() - destroyStartedAt) +
                    "ms 线程=" + threadName() + "）",
            )
        }
        created = false
    }

    // ---------------------------------------------------------------- playback

    private fun doLoad(url: String, startSeconds: Double, seekSeconds: Double) {
        awaitingFileLoaded = true
        clearFailedPropertyReads()
        pictureVisible = false
        loadGeneration++
        positionSeconds = startSeconds
        durationSeconds = 0.0
        paused = false
        buffering = true
        pendingSeekSeconds = seekSeconds
        noVideoTrackLogged = false
        loadStartedAt = SystemClock.elapsedRealtime()
        // 起播时间线 / 卡顿取证的新一代：音频首帧与上一场的统计绝不带到这一场。
        loadStartedAtMs = loadStartedAt
        audioFirstFrameAtMs = 0L
        stallStats = null
        firstFrameAt = 0L
        startupMillis = -1L
        steadyStateApplied = false
        // 换片：诊断行的节流与归因计数器一起归零，这一场的第一条 `mpv 播放诊断` 立刻出。
        resetPlaybackDiagnostics()
        // 换片：测速来源、积分与已发布字节一起清零。
        resetSpeedSource()
        PlayerTrace.mark("loadfile 提交")
        // 起播位置在 *载入之前* 写进 `start` 属性，mpv 打开文件时就直接定位：省掉"从 0 解码到首帧、
        // 再把整条管线冲掉 seek 回断点"的那一轮。参考客户端的做法是把起始时间放进 media 选项里
        // 再开播放器，而不是开播之后再 seek —— 同一件事，这里用 mpv 的等价属性表达。
        // 每次都写（含 start=0）是刻意的：上一条目的断点不会漏到下一条目上。
        applyLoadStart(startSeconds)
        // 地址变了（换服务器/换线路）就按这一条地址重判代理：远端走代理，局域网/回环仍直连。
        applyNetworkProxy(url)
        val issuedAt = SystemClock.elapsedRealtime()
        if (callNative("loadfile") { MPVLib.command(arrayOf("loadfile", url)) }) {
            WbLog.warn(
                TAG,
                "libmpv loadfile：" + loggableUrl(url) + "（命令耗时=" +
                    (SystemClock.elapsedRealtime() - issuedAt) + "ms 线程=" + threadName() + "）",
            )
            // 这一代从此刻起"确实投过 loadfile"：看门狗的结论因此从"内部状态错误"变成"真的没画面"。
            loadfileSubmittedGeneration = loadGeneration
            PlayerTrace.mark("loadfile")
            // 打开失败的证据（TLS/CA/HTTP/lavf）全在从这里开始的窗口里，所以窗口和诊断行都紧跟在
            // loadfile 之后 —— 晚一步就会漏掉 demuxer 打开文件那几行。
            openOpenLogWindow()
            logOpenDiagnostics()
            armProbeFallback(loadGeneration)
            armStartupWatchdog()
            // 硬件档只给 2s 的独立预算（软件档不 arm）：这一档到底有没有用上硬解，两秒内就有铁证。
            armPlanFastFail()
        } else {
            WbLog.warn(TAG, "libmpv 打开播放地址失败")
        }
    }

    /**
     * 起播位置写成载入时参数。返回码走 `起播位置参数` 那一行：mpv 的 setPropertyString 吞掉自己的
     * 错误码，所以判据是读回值 —— 读回等于写入值才算生效。这一版 mpv 若把 `start` 当成只读/未知
     * 属性，读回就是空，日志里写明"退回载入后 seek"，起播路径完全不变。
     */
    private fun applyLoadStart(startSeconds: Double) {
        val wanted = startSeconds.isFinite() && startSeconds >= LOAD_START_MIN_SECONDS
        val text = if (wanted) formatSeconds(startSeconds) else "0"
        val wrote = callNative("set start") { MPVLib.setPropertyString("start", text) }
        val readBack = if (wrote) readString("start") else null
        // A build that parses `start` down to ms reports e.g. "120.000000"; compare numerically.
        val effective = readBack != null && (
            readBack == text ||
                (readBack.toDoubleOrNull()?.let { kotlin.math.abs(it - text.toDouble()) < 0.01 } == true)
            )
        WbLog.warn(
            TAG,
            "libmpv 起播位置参数（0=接受）：start=" + text + " 读回=" + (readBack ?: "-") +
                (if (effective) "（载入时定位，省掉载入后的那次 seek）" else "（未生效，沿用载入后 seek 回到断点）"),
        )
    }

    /**
     * One line per load that answers "how long did the first frame take", in the format a logcat diff
     * can be built on: `起播耗时：loadfile→首帧=Xms（plan=…，engine=mpv，来源=…）`. Fires once per load
     * generation from whichever readiness channel won the race, so the number is comparable across
     * runs even when the winning channel changes.
     */
    private fun logStartupLatency(source: String) {
        if (firstFrameAt != 0L || loadStartedAt == 0L) return
        // 首帧到了：这一档不是失败，快失败计时器到此为止。
        cancelPlanFastFail()
        val now = SystemClock.elapsedRealtime()
        firstFrameAt = now
        val elapsed = (now - loadStartedAt).coerceAtLeast(0L)
        startupMillis = elapsed
        WbLog.warn(
            TAG,
            "起播耗时：loadfile→首帧=" + elapsed + "ms（plan=" + currentPlan.id +
                "，engine=mpv，来源=" + source + "）",
        )
        // 首帧 = 起播窗口结束：停主线程探针并打出本次窗口里最坏的一次阻塞。
        PlayerTrace.firstFrame()
    }

    /**
     * Double insurance for the probe start. The probe used to be armed *only* from FILE_LOADED, and on
     * this device that event never arrived: playback ran on (audio, no picture, no verdict) until the
     * old 15s load watchdog killed libmpv. So after a successful loadfile the probe is armed
     * unconditionally; [armPlanProbe] makes a later FILE_LOADED a no-op for the same plan.
     *
     * The wait is a *cost*, not a safety margin: it is paid on every load where FILE_LOADED never
     * arrives, and the picture is already there for part of it. A pinned plan therefore waits only
     * [PINNED_PROBE_FALLBACK_ARM_MS] - long enough that mpv's own event still wins if this build
     * delivers it, short enough to be invisible - while an unpinned plan keeps the longer wait so the
     * first-play probe is not re-armed in the middle of the demuxer opening the file.
     */
    private fun armProbeFallback(generation: Int) {
        val delay = if (planPinned) PINNED_PROBE_FALLBACK_ARM_MS else PROBE_FALLBACK_ARM_MS
        main.postDelayed({
            if (released || !live || generation != loadGeneration) return@postDelayed
            armPlanProbe("loadfile 后 " + delay + "ms 兜底（没等到 FILE_LOADED）")
        }, delay)
    }

    /**
     * FILE_LOADED arrives on two channels that are observed independently - the MPV_EVENT_FILE_LOADED
     * event and the "file-loaded" property - and either one may be the only one a given mpv build
     * delivers. Both funnel here; the load generation keeps the work (and the probe arm) single-shot.
     */
    private fun onFileLoadedSignal(source: String) {
        if (released || !live) return
        if (fileLoadedGeneration == loadGeneration) {
            WbLog.warn(TAG, "libmpv " + source + " 重复通知（本代已处理），忽略：plan=" + currentPlan.id)
            return
        }
        fileLoadedGeneration = loadGeneration
        WbLog.warn(TAG, "libmpv FILE_LOADED 通知：channel=" + source + " plan=" + currentPlan.id)
        handleFileLoaded()
    }

    /**
     * The single "the stream is open" worker. mpv's FILE_LOADED and the picture evidence below are two
     * independent proofs that the stream opened and should receive identical track/subtitle work.
     * Neither event alone confirms that a video frame reached the output.
     */
    private fun handleFileLoaded(fromPicture: Boolean = false) {
        if (released) return
        openedFileOnce = true
        awaitingFileLoaded = false
        // 首帧（任一就绪通道）到了：起播看门狗的整条阶梯不再需要，起播日志窗口也一起收掉。
        closeOpenLogWindow()
        cancelStartupWatchdog()
        if (!live) return
        // 与上层的"mpv loadfile 投递"配对：这一行回答"地址进去之后，mpv 什么时候真的打开了文件、
        // 打开了几个轨"。耗时从 loadfile 投递算起，和 起播耗时 的基线同一个。
        val loadMs = if (loadStartedAt == 0L) {
            0L
        } else {
            (SystemClock.elapsedRealtime() - loadStartedAt).coerceAtLeast(0L)
        }
        WbLog.warn(
            TAG,
            "mpv loadfile 已打开（耗时=" + loadMs + "ms）",
        )
        val seek = pendingSeekSeconds
        pendingSeekSeconds = 0.0
        val stage = if (fromPicture) "picture" else "file-loaded"
        native.post {
            if (!live) return@post
            if (seek > 0.5) {
                callNative("seek") { MPVLib.command(arrayOf("seek", formatSeconds(seek), "absolute")) }
                WbLog.warn(TAG, "libmpv 重建后回到 " + formatSeconds(seek) + "s")
            }
            addExternalSubtitles()
            applySubtitleSelection()
            scheduleSubtitleRetry(SUBTITLE_RETRY_ATTEMPTS)
            logVideoOutput(stage)
            // sub-visibility 防御（只在它真被改成 no 时写回并留一行）先跑，取证行看到的才是修好之后的值。
            ensureSubVisibility()
            logAssRenderEvidence(stage)
        }
        armPlanProbe(if (fromPicture) "出画面" else "FILE_LOADED")
        logStartupLatency(if (fromPicture) "出画面" else "FILE_LOADED")
        applySteadyStateBuffers()
        if (fromPicture) onPictureReady?.invoke() else onFileLoaded?.invoke()
    }

    /**
     * Picture-based readiness. This mpv build delivers neither FILE_LOADED channel (no MPV_EVENT and no
     * "file-loaded" property), so a video-output probe is also required to clear the owner's loading
     * state. Only repeated samples with a selected video track, configured VO, and non-zero output size
     * qualify as picture evidence.
     *
     * [fileLoadedGeneration] is the idempotency flag: it moves with every `loadfile`, so a reload
     * notifies again and nothing notifies twice. [awaitingFileLoaded] excludes callbacks from before
     * the current load.
     */
    private fun onPictureReady(source: String) {
        if (released || !live) return
        if (!awaitingFileLoaded) return
        if (fileLoadedGeneration == loadGeneration) return
        fileLoadedGeneration = loadGeneration
        WbLog.warn(TAG, "libmpv 已出画面（" + source + "）：plan=" + currentPlan.id + "，按已载入处理")
        handleFileLoaded(fromPicture = true)
    }

    private fun addExternalSubtitles() {
        if (lastSubtitles.isEmpty()) {
            WbLog.warn(TAG, "该片源没有外挂字幕文件")
            return
        }
        // 投递顺序就是外挂轨在 mpv 里的顺序（[mapSubtitleTrack] 依赖这一点）。
        for (subtitle in lastSubtitles) addExternalSubtitle(subtitle, 1)
    }

    /**
     * 一条外挂字幕的投递。`sub-add` 没有任何返回值可看（MPVLib.command 是 void，mpv 自己的 error
     * code 不会回到 Kotlin），判据只有**投递前后 `track-list/count` 是否增长**：没长就是这一条没进去，
     * 按 [SUB_ADD_RETRY_DELAY_MS] 重投，共 [SUB_ADD_ATTEMPTS] 次，全失败才留一行汇总。
     */
    private fun addExternalSubtitle(subtitle: MpvSubtitleFile, attempt: Int) {
        if (released || !live) return
        val before = readInt("track-list/count") ?: -1
        callNative("sub-add") {
            MPVLib.command(arrayOf("sub-add", subtitle.url, "auto", subtitle.title, subtitle.lang))
        }
        val after = readInt("track-list/count") ?: -1
        if (before in 0 until after) return
        if (attempt >= SUB_ADD_ATTEMPTS) {
            WbLog.warn(
                TAG,
                "sub-add 失败：url=" + loggableUrl(subtitle.url) + " 重试 " + SUB_ADD_ATTEMPTS +
                    " 次后 track-count 未增长",
            )
            return
        }
        val generation = loadGeneration
        native.postDelayed({
            if (released || !live || generation != loadGeneration) return@postDelayed
            addExternalSubtitle(subtitle, attempt + 1)
        }, SUB_ADD_RETRY_DELAY_MS)
    }

    /**
     * `sid=auto` leaves a language-less file without any subtitle, so the first real subtitle track is
     * selected by hand; a disabled preference wins over any track.
     */
    private fun applySubtitleSelection() {
        if (!subtitlesWanted) {
            callNative("sid=no") { MPVLib.setPropertyString("sid", "no") }
            WbLog.warn(TAG, "libmpv 字幕已按偏好关闭：sid=no")
            return
        }
        val current = readString("sid")
        if (!current.isNullOrBlank() && !current.equals("no", ignoreCase = true)) {
            // 没有实际变化：这一条不算 sid 变化，取证行留给随后的 file-loaded 那一次。
            WbLog.warn(TAG, "libmpv 自动选中字幕 sid=" + current)
            return
        }
        val first = trackIdForType(MPV_SUB, 0)
        if (first == null) {
            WbLog.warn(TAG, "该片源没有字幕轨（sid 保持 no）")
            return
        }
        selectSubtitleSid(first, 1)
        if (!currentPlan.rendersOverlay()) {
            WbLog.warn(TAG, "当前 VO=" + currentPlan.vo + " 不渲染字幕：sid=" + first + " 已选中，但 mediacodec_embed 不画 libass/OSD")
        }
    }

    /**
     * `sub-add` returns before the subtitle file is downloaded, so the new track is often *not* in
     * `track-list` yet at FILE_LOADED. A few delayed retries pick it up as soon as it appears instead
     * of leaving `sid=no` (which is exactly what a video without subtitles looks like).
     */
    private fun scheduleSubtitleRetry(attempt: Int) {
        if (!subtitlesWanted || attempt <= 0) return
        val generation = loadGeneration
        val used = SUBTITLE_RETRY_ATTEMPTS - attempt + 1
        native.postDelayed({
            if (released || !live || !subtitlesWanted) return@postDelayed
            if (generation != loadGeneration) return@postDelayed
            val current = readString("sid")
            if (!current.isNullOrBlank() && !current.equals("no", ignoreCase = true)) return@postDelayed
            val first = trackIdForType(MPV_SUB, 0)
            if (first == null) {
                if (attempt > 1) scheduleSubtitleRetry(attempt - 1) else {
                    WbLog.warn(TAG, "该片源没有字幕轨（重试 " + used + " 次后仍为空，sid 保持 no）")
                }
                return@postDelayed
            }
            selectSubtitleSid(first, used)
        }, SUBTITLE_RETRY_DELAY_MS)
    }

    /**
     * `sid` 写入 + 读回。属性写本身没有任何返回值证据（MPVLib.setPropertyString 返回 void，mpv 自己的
     * error code 不会回到 Kotlin），所以"这一轨到底生效没有"只能读回同一属性来判断：读回等于目标值才算
     * 生效，读回 `no` 说明目标轨此刻还不存在（外挂轨刚 sub-add、mpv 还没建好它就是这一瞬），
     * 按 [SID_RETRY_DELAY_MS] 重试，共 [SID_RETRY_ATTEMPTS] 次。
     */
    private fun selectSubtitleSid(target: Int, attempt: Int) {
        if (!live) return
        val before = readString("sid")?.trim()
        if (before == target.toString()) {
            logSidResult(target, before, effective = true, attempts = attempt)
            return
        }
        callNative("sid") { MPVLib.setPropertyString("sid", target.toString()) }
        val readBack = readString("sid")?.trim()
        if (readBack == target.toString()) {
            logSidResult(target, readBack, effective = true, attempts = attempt)
            ensureSubVisibility()
            return
        }
        if (attempt >= SID_RETRY_ATTEMPTS || !subtitlesWanted) {
            logSidResult(target, readBack, effective = false, attempts = attempt)
            return
        }
        val generation = loadGeneration
        native.postDelayed({
            if (released || !live || generation != loadGeneration) return@postDelayed
            selectSubtitleSid(target, attempt + 1)
        }, SID_RETRY_DELAY_MS)
    }

    /** 一次 sid 写入的最终结果：目标、读回值、是否生效、一共试了几次（一行，不按 attempt 刷屏）。 */
    private fun logSidResult(target: Int, readBack: String?, effective: Boolean, attempts: Int) {
        WbLog.warn(
            TAG,
            "sid 结果：目标=" + target + " 读回=" + (readBack?.takeIf { it.isNotEmpty() } ?: "?") +
                " 生效=" + effective + " 尝试次数=" + attempts,
        )
    }

    /**
     * `sub-visibility` 防御：全仓没有第二处把它写成 no 的代码（只有 applyOptions/AssRenderOptions 里的
     * =yes），所以"读回 no"是唯一能解释"选了轨却什么都不显示"的状态 —— 补一次写回，并且只在真发生时留
     * 一行（正常情况一个字都不打，也不多做那次读回）。
     */
    private fun ensureSubVisibility() {
        if (!live || nativeBroken) return
        if (!subtitlesWanted) return
        if (readString("sub-visibility")?.equals("yes", ignoreCase = true) == true) return
        callNative("sub-visibility") { MPVLib.setPropertyString("sub-visibility", "yes") }
        WbLog.warn(TAG, "sub-visibility 被改成 no，已重新写回")
    }

    /**
     * mpv 侧字幕轨的快照，只读映射用得上的四个字段（外加 external）。
     *
     * 返回 `null` 表示 **mpv 还没有 track-list**（file-loaded 之前），不是"没有字幕轨"：调用方据此决定
     * "等 ready 再解析"，而不是拿面板下标去猜。
     */
    private fun subtitleTrackSnapshot(): List<MpvSubtitleTrack>? {
        if (!live || nativeBroken) return null
        val count = readInt("track-list/count") ?: return null
        if (count <= 0) return null
        val tracks = ArrayList<MpvSubtitleTrack>(count)
        for (index in 0 until count) {
            val prefix = "track-list/" + index + "/"
            if (!readString(prefix + "type").equals(MPV_SUB, ignoreCase = true)) continue
            val id = readInt(prefix + "id") ?: continue
            tracks.add(
                MpvSubtitleTrack(
                    id = id,
                    codec = readString(prefix + "codec"),
                    lang = readString(prefix + "lang"),
                    title = readString(prefix + "title"),
                    external = readBoolean(prefix + "external") ?: false,
                ),
            )
        }
        return tracks
    }

    /** mpv 是否已经有 track-list（file-loaded 之后才有）；`false` 时不许拿下标猜轨。 */
    fun hasSubtitleTrackList(): Boolean = subtitleTrackSnapshot() != null

    /**
     * 只读的 mpv 字幕轨快照（不写日志）。
     *
     * 与 [resolveSubtitleTrack] 共用同一份 [mapSubtitleTrack] 规则，区别只在用途：那一个是"投递选择"
     * （所以每次都留一行映射证据），这一批是"反查实际"（每拍都会读，不能刷屏）。
     */
    fun subtitleTracks(): List<MpvSubtitleTrack>? = subtitleTrackSnapshot()

    /** mpv 当前 `sid`；`no` / 读不到 = null（"没有字幕被选中"，不是"关掉了"）。 */
    fun currentSubtitleTrackId(): Int? {
        val raw = readString("sid")?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("no", ignoreCase = true)) return null
        return raw.toIntOrNull()
    }

    /** 调用方要求这一场有字幕（loadfile 时传进来的那一位，[disableSubtitles] 会把它翻成 false）。 */
    fun subtitlesRequested(): Boolean = subtitlesWanted

    /**
     * 当前 VO 会把 libass/OSD 画进画面吗 —— "轨道选对了却没画出来"（(c) 类）唯一可读的机器判据就是
     * 这一位：`mediacodec_embed` 直接送解码器缓冲区，`sub-visibility=yes` 也不会有字幕。
     */
    fun rendersSubtitles(): Boolean = currentPlan.rendersOverlay()

    /**
     * 面板第 N 条字幕 → mpv 的 track id，规则在 [mapSubtitleTrack]（纯函数，可单测）。
     *
     * `null` = 还没有 track-list，或者 mpv 侧确实没有能对上的轨；两种情况都由调用方决定怎么处理。
     */
    fun resolveSubtitleTrack(pick: SubtitlePick): SubtitleMapping? {
        val tracks = subtitleTrackSnapshot() ?: return null
        val mapping = mapSubtitleTrack(pick, tracks) ?: return null
        val hit = tracks.firstOrNull { it.id == mapping.mpvId }
        if (mapping.basis == SUBTITLE_BASIS_EMBEDDED) {
            WbLog.warn(TAG, "字幕映射回退：position=" + pick.position + " → mpv id=" + mapping.mpvId + "（按内嵌序号）")
        } else {
            WbLog.warn(
                TAG,
                "字幕映射：position=" + pick.position + " → mpv id=" + mapping.mpvId +
                    " 依据=" + mapping.basis +
                    " codec=" + (hit?.codec?.takeIf { it.isNotBlank() } ?: "?") +
                    " lang=" + (hit?.lang?.takeIf { it.isNotBlank() } ?: "?"),
            )
        }
        return mapping
    }

    // ---------------------------------------------------------------- plan probe

    /**
     * Single entry point that starts the probe for [currentPlan]. Callers race (FILE_LOADED via event
     * or property, and the unconditional post-loadfile fallback), so the first one arms and the rest
     * are logged and dropped; [teardown] clears the marker for the next handle/plan.
     */
    private fun armPlanProbe(source: String) {
        if (released || !live) return
        val plan = currentPlan
        if (probeArmedForPlan == plan.id) {
            WbLog.warn(TAG, "libmpv 探测已为 plan=" + plan.id + " arm 过（来源：" + source + "），忽略重复 arm")
            return
        }
        probeArmedForPlan = plan.id
        WbLog.warn(TAG, "libmpv " + source + "：arm 探测 plan=" + plan.id)
        beginPlanProbe()
    }

    private fun beginPlanProbe() {
        if (!live) return
        probeToken++
        probing = true
        probeSamples = 0
        probeHits = 0
        // 时钟前进的基线：探测刚开始时的播放位置。读不到就退回载入位置，绝不当成"已经在走"。
        probeStartPosition = readDouble("time-pos") ?: positionSeconds
        audioNoVideoStreak = 0
        vidAutoSelectedForPlan = false
        probeStartedAt = SystemClock.elapsedRealtime()
        probeDeadline = probeStartedAt + PLAN_BUDGET_MS
        val token = probeToken
        WbLog.warn(
            TAG,
            "libmpv 开始探测画面：plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                " hwdec=" + currentPlan.hwdec + "（首采样 +" + firstSampleDelayMs() + "ms，之后每 " +
                sampleStepMs() + "ms 采样，最多 " + maxSamples() + " 次，需连续 " + requiredHits() +
                " 次成立，预算 " + PLAN_BUDGET_MS + "ms）",
        )
        main.postDelayed({ sampleVideoOutput(token) }, firstSampleDelayMs())
    }

    /**
     * A pinned plan is already proved, so the probe only has to *observe* the picture that is about to
     * appear: the first tick lands right after `loadfile` instead of one full [SAMPLE_INTERVAL_MS]
     * later, and the cadence stays tight until the picture shows up.
     */
    private fun firstSampleDelayMs(): Long = if (planPinned) PINNED_FIRST_SAMPLE_MS else SAMPLE_INTERVAL_MS

    private fun sampleStepMs(): Long = if (planPinned) PINNED_SAMPLE_INTERVAL_MS else SAMPLE_INTERVAL_MS

    /**
     * Consecutive hits a plan needs before it counts as proved. The debounce guards a *decision*
     * (pinning a plan that was never proved); a plan that is already pinned has no decision left to
     * make, so one hit is the whole verdict and saves one [SAMPLE_INTERVAL_MS] of loading UI.
     *
     * 硬件档同理：探测期间画面一出来就锁定这一档（[MpvHardwareProbe.requiredHits]），不再等第二拍 ——
     * 用户那一侧的差别就是"画面出来之后还要不要再干等一个采样间隔"。
     */
    private fun requiredHits(): Int =
        if (planPinned) {
            PINNED_REQUIRED_CONSECUTIVE_SAMPLES
        } else {
            MpvHardwareProbe.requiredHits(hardware = currentPlan.hardwareDecode(), debounce = REQUIRED_CONSECUTIVE_SAMPLES)
        }

    /** Sample cap: the wall-clock budget stays the real limit, this only keeps the tick count finite. */
    private fun maxSamples(): Int =
        if (planPinned) (PLAN_BUDGET_MS / PINNED_SAMPLE_INTERVAL_MS).toInt() else MAX_SAMPLES

    /**
     * 采样行里的 VO 初始化状态（读回值，见 [VoProbeState]）：EGL/GPU 初始化之后到底有没有建出 GL
     * context、有没有真的输出，只能靠这几项回答。纯读属性，属性读是线程安全的。
     */
    /**
     * 硬解有没有在跑、跟不跟得上：mpv 的现成属性（`estimated-vf-fps` / 丢帧计数）排成一行片段。
     *
     * 起播日志里已经有 `hwdec-current`（硬解用上没）与 `vo-configured`（VO 建出来没），缺的正是
     * "硬解在用但撑不住"这一种：4K 片源上 `fps=8.5 丢帧(dec/vo)=120/340` 与 `fps=23.98 丢帧=0/0`
     * 是两条完全不同的结论。读不到（老构建没这个属性）时写 [DecodeObservability.UNREAD]，不猜。
     */
    private fun decodeStats(): String = DecodeObservability.line(
        fps = readDouble("estimated-vf-fps"),
        decoderDrops = readInt("decoder-frame-drop-count"),
        voDrops = readInt("frame-drop-count"),
    )

    /**
     * 稳态诊断行 + 卡顿归因：每 [MpvPlaybackDiagnostics.INTERVAL_MS] 一次，plan 变更与每次 loadfile 的
     * 第一条立刻打。
     *
     * 读的都是 mpv 的读回值（`hwdec-current`/`video-out-params`/丢帧计数/缓存时长），一次六个属性读，
     * 5s 才一次，相对 400ms 的既有轮询是噪声。打点位置就在 [syncFromPlayer] 那一拍（原生线程），
     * 不额外增加主线程上的 JNI 调用。
     */
    private fun logPlaybackDiagnostics() {
        if (!live || nativeBroken) return
        // 还没 loadfile 的那几拍不打：这一行说的是"正在播的这一场的 plan"，没有片子时它只会写出
        // hwdec-current=读回失败，把真正有信息量的第一条压掉。
        if (loadStartedAt == 0L) return
        val now = SystemClock.elapsedRealtime()
        val planId = currentPlan.id
        val planChanged = playbackDiagPlan != planId
        if (!MpvPlaybackDiagnostics.due(playbackDiagAt, now, planChanged)) return
        playbackDiagAt = now
        playbackDiagPlan = planId
        // demuxer-cache-time 就是 demuxer-cache-state 里的 cache duration（同一件事的一次读）；
        // cache-buffering-state 是 mpv 自己的"重缓冲进度"，100 = 满。
        val cacheSeconds = readDouble("demuxer-cache-time")
        val bufferingState = readInt("cache-buffering-state")
        // 稳态卡顿那一行的原料就在这一拍里：顺手发布，主线程只读 @Volatile 快照，不再做 JNI。
        // estimated-frame-number 是 mpv 唯一能当"已经放了多少帧"用的量（它没有解码帧计数器）；
        // 老构建读不到这一项时按"位置 x 输出帧率"推算一个 —— 那条分母只用于算丢帧率，且在日志里
        // 与真实计数器同样是"已解码"那一格，所以推算不出来（fps 也读不到）时保持 null（= 未知）。
        val vfFps = readDouble("estimated-vf-fps")
        val frameNumber = readInt("estimated-frame-number") ?: vfFps?.let { fps ->
            if (!fps.isFinite() || fps <= 0.0) {
                null
            } else {
                (positionSeconds.coerceAtLeast(0.0) * fps).toInt().takeIf { it > 0 }
            }
        }
        stallStats = MpvStallStats(
            voDrops = readInt("frame-drop-count"),
            decoderDrops = readInt("decoder-frame-drop-count"),
            decodedFrames = frameNumber,
            cacheSeconds = cacheSeconds,
            bufferingState = bufferingState,
        )
        readString("hwdec-current")?.trim()?.takeIf { it.isNotEmpty() }?.let { decoderLabel = it }
        val outW = readInt("video-out-params/w") ?: 0
        val outH = readInt("video-out-params/h") ?: 0
        if (outW > 0 && outH > 0) {
            pictureWidth = outW
            pictureHeight = outH
        }
        val verdict = MpvStallAttribution.verdict(cacheSeconds, bufferingState)
        stallAttribution = verdict
        WbLog.warn(
            TAG,
            MpvPlaybackDiagnostics.line(
                plan = planId,
                hwdecCurrent = readString("hwdec-current"),
                voConfigured = readBoolean("vo-configured"),
                outWidth = readInt("video-out-params/w") ?: 0,
                outHeight = readInt("video-out-params/h") ?: 0,
                fps = readDouble("estimated-vf-fps"),
                decoderDrops = readInt("decoder-frame-drop-count"),
                voDrops = readInt("frame-drop-count"),
                cacheSeconds = cacheSeconds,
                bufferingState = bufferingState,
            ),
        )
        if (stallTracker.observe(cacheSeconds, bufferingState)) {
            WbLog.warn(
                TAG,
                MpvStallAttribution.line(verdict) +
                    MpvStallAttribution.evidence(cacheSeconds, bufferingState, stallTracker.streak) +
                    "；缓存参数不改（无数据支持），只做归因",
            )
        }
    }

    /** 每次 loadfile 重新计时：新片源的第一条诊断行立刻出，不等 5s；归因也从零开始算"长期"。 */
    private fun resetPlaybackDiagnostics() {
        playbackDiagAt = 0L
        playbackDiagPlan = null
        stallTracker.reset()
        stallAttribution = ""
    }

    private fun voProbeState(): String = VoProbeState.fields(
        voConfigured = readBoolean("vo-configured"),
        vo = readString("vo"),
        gpuContext = readString("gpu-context"),
        gpuApi = readString("gpu-api"),
        hwdec = readString("hwdec"),
        hwdecCurrent = readString("hwdec-current"),
        outWidth = readInt("video-out-params/w") ?: 0,
        outHeight = readInt("video-out-params/h") ?: 0,
        vid = readString("vid"),
    )

    /**
     * One probe tick. A picture counts only when `vo-configured` is true, `video-out-params` has a real
     * size *and* a video track is selected — the three properties that separate "audio plays" from
     * "frames reach the Surface".
     *
     * `vid=no` gets exactly one repair attempt (mpv cannot select a track by itself here), and if the
     * selection still does not stick the plan is called pictureless instead of restarting the budget
     * forever — an unbounded repair loop is itself a "stuck on the loading spinner" bug.
     *
     * The two "audio is running but nothing shows" verdicts live in [AudioNoVideoPolicy]: audio really
     * flowing (output params / `ao` present **and** `time-pos` moved more than a second) with no
     * picture for [AudioNoVideoPolicy.REQUIRED_SAMPLES] ticks, or `vid=no` while the file provably has
     * a video track. Both are only *verdicts*; the recovery is the existing [failCurrentPlan].
     */
    private fun sampleVideoOutput(token: Int) {
        if (released || token != probeToken || !probing || !live) return
        val now = SystemClock.elapsedRealtime()
        val trackCount = readInt("track-list/count") ?: 0
        val videoTrackId = trackIdForType(MPV_VIDEO, 0)
        if (videoTrackId == null) {
            if (trackCount <= 0) {
                // No track list at all yet: the demuxer has not opened the stream. Not a verdict -
                // keep sampling inside the plan budget so the plan still reports one final line.
                probeSamples++
                // 降噪：[MpvLoadDispatch.probeLogDue] 只放第 1、5 次与之后每 10 次 —— 250ms 一行会在
                // 12s 的窗口里刷出几十行，把同一次起播里真正有用的证据（plan/VO/解码器）全压掉。
                if (MpvLoadDispatch.probeLogDue(probeSamples)) {
                    WbLog.warn(
                        TAG,
                        "libmpv 采样#" + probeSamples + " 还没有 track-list（文件尚未打开）：plan=" + currentPlan.id +
                            " " + voProbeState() + "，继续等",
                    )
                }
                if (probeSamples >= maxSamples() || SystemClock.elapsedRealtime() >= probeDeadline) {
                    failCurrentPlan("track-list 在整个窗口里都是空的")
                    return
                }
                main.postDelayed({ sampleVideoOutput(token) }, sampleStepMs())
                return
            }
            if (!noVideoTrackLogged) {
                noVideoTrackLogged = true
                probing = false
                WbLog.warn(TAG, "libmpv 该片源没有视频轨（纯音频），不做视频输出判定")
            }
            return
        }
        val vid = readString("vid")
        val vidSelected = !vid.isNullOrBlank() && !vid.equals("no", ignoreCase = true)
        if (!vidSelected) {
            if (!vidAutoSelectedForPlan) {
                vidAutoSelectedForPlan = true
                callNative("vid") { MPVLib.setPropertyString("vid", videoTrackId.toString()) }
                WbLog.warn(TAG, "libmpv vid=no，按 track-list 选中第一条视频轨 vid=" + videoTrackId + "，重新计时")
                probeSamples = 0
                probeHits = 0
                probeDeadline = now + PLAN_BUDGET_MS
                main.postDelayed({ sampleVideoOutput(token) }, sampleStepMs())
                return
            }
            // 文件确实有视频轨（[videoTrackId] 非空），手选过一次却仍然是 vid=no：这个句柄选不上
            // 视频轨，也就永远不会有画面 —— 判给下一个 plan，而不是把预算无限重置下去。
            failAudioNoVideo(
                cause = "vid=no 但 track-list 里有视频轨（已自动选轨一次仍无效）",
                timePosSeconds = readDouble("time-pos"),
                configured = readBoolean("vo-configured"),
                vid = vid,
            )
            return
        }
        probeSamples++
        val configured = readBoolean("vo-configured")
        val outWidth = readInt("video-out-params/w") ?: 0
        val outHeight = readInt("video-out-params/h") ?: 0
        if (AudioNoVideoPolicy.picturePresent(configured == true, outWidth, outHeight, vidSelected)) {
            probeHits++
            audioNoVideoStreak = 0
            // 画面确实成立：上层"音频先起就先收加载层"的兜底到此为止。
            pictureVisible = true
            // 起播时间线要的"解码器 / 分辨率"就在这一拍的读回值里：顺手发布，之后主线程不再读 JNI。
            decoderLabel = readString("hwdec-current")?.trim().orEmpty()
            pictureWidth = outWidth
            pictureHeight = outHeight
            WbLog.warn(
                TAG,
                "libmpv 采样#" + probeSamples + " 命中（" + probeHits + "/" + requiredHits() +
                    "）：plan=" + currentPlan.id + " vo-configured=true video-out-params=" + outWidth + "x" + outHeight +
                    " vid=" + vid + " hwdec-current=" + readString("hwdec-current") + " " + decodeStats(),
            )
            if (probeHits >= requiredHits()) {
                succeedPlan()
                return
            }
        } else {
            probeHits = 0
            val timePos = readDouble("time-pos")
            val progress = AudioNoVideoPolicy.progressSeconds(timePos, probeStartPosition)
            val samplerate = readInt("audio-out-params/samplerate") ?: 0
            val ao = readString("ao")
            val aoActive = !ao.isNullOrBlank() && !ao.equals("null", ignoreCase = true) &&
                !ao.equals("no", ignoreCase = true)
            val audioFlowing = AudioNoVideoPolicy.audioFlowing(samplerate > 0, aoActive, progress)
            audioNoVideoStreak = AudioNoVideoPolicy.streakAfter(audioNoVideoStreak, audioFlowing, false)
            if (MpvLoadDispatch.probeLogDue(probeSamples)) {
                // 降噪口径与"还没有 track-list"那一支相同（第 1、5 次与之后每 10 次）：250ms/800ms 一行会
                // 把 12s 窗口刷成几十行，反而把 EGL 之后那几行关键证据压掉。
                WbLog.warn(
                    TAG,
                    "libmpv 采样#" + probeSamples + " 未成立：plan=" + currentPlan.id + " " + voProbeState() +
                        " 音频在走=" + audioFlowing + "（time-pos 前进 " + (Math.round(progress * 10) / 10.0) +
                        "s）无画面连续=" + audioNoVideoStreak + " 采样",
                )
            }
            if (AudioNoVideoPolicy.verdict(audioNoVideoStreak)) {
                failAudioNoVideo(
                    cause = "音频在走（time-pos 前进 " + (Math.round(progress * 10) / 10.0) + "s）但 VO 没配置，" +
                        "连续 " + audioNoVideoStreak + " 个采样",
                    timePosSeconds = timePos,
                    configured = configured,
                    vid = vid,
                )
                return
            }
        }
        if (probeSamples >= maxSamples() || SystemClock.elapsedRealtime() >= probeDeadline) {
            failCurrentPlan(null)
            return
        }
        main.postDelayed({ sampleVideoOutput(token) }, sampleStepMs())
    }

    /**
     * 一次"有声无画"判定：先打那一行取证，再走既有 [failCurrentPlan]（plan 用尽就是既有的静默回退
     * ExoPlayer —— pinned plan 只有一条时就是这一步）。没有第二条降级通道，也没有第二套日志口径。
     */
    private fun failAudioNoVideo(cause: String, timePosSeconds: Double?, configured: Boolean?, vid: String?) {
        val outWidth = readInt("video-out-params/w") ?: 0
        val outHeight = readInt("video-out-params/h") ?: 0
        val nextPlan = probeOrder.getOrNull(planIndex + 1)?.id ?: AudioNoVideoPolicy.NEXT_PLAN_NONE
        WbLog.warn(
            TAG,
            "libmpv " + AudioNoVideoPolicy.line(timePosSeconds, configured, outWidth, outHeight, vid, nextPlan) +
                "（plan=" + currentPlan.id + " vo=" + currentPlan.vo + "，判定依据：" + cause + "）",
        )
        audioNoVideoStreak = 0
        awaitingFileLoaded = false
        failCurrentPlan("有声无画：" + cause)
    }

    private fun succeedPlan() {
        probing = false
        probeToken++
        cancelPlanFastFail()
        val plan = currentPlan
        WbLog.warn(
            TAG,
            "libmpv 画面输出已确认：plan=" + plan.id + " vo=" + plan.vo + " gpu-context=" + plan.gpuContext +
                " hwdec=" + plan.hwdec + " hwdec-current=" + readString("hwdec-current") +
                " video-out-params=" + (readInt("video-out-params/w") ?: 0) + "x" + (readInt("video-out-params/h") ?: 0) +
                " " + decodeStats() +
                "（采样 " + probeSamples + " 次，连续命中 " + probeHits + "/" + requiredHits() + " 次，" +
                "耗时 " + (SystemClock.elapsedRealtime() - probeStartedAt) + "ms）",
        )
        if (!plan.rendersOverlay()) {
            WbLog.warn(TAG, "当前 VO=embed 不渲染字幕：mediacodec_embed 直接送解码器缓冲区，libass/OSD 不生效")
        }
        // 降级之后才出画面的方案：这一代换过 plan，胜出者就是下次起播该直接用的那条。
        // 只写日志——真正的固化和上次一样走 onPlanPinned，不新增第二条写 prefs 的通道。
        val firstPlanId = startPlanId
        if (firstPlanId != null && firstPlanId != plan.id) {
            WbLog.warn(TAG, VoPlanFallback.reselectLine(plan, firstPlanId))
        }
        // The one line that explains any remaining bars, now that the picture is real.
        logSizeAudit("picture-confirmed")
        // First and strongest proof that the stream is open: run the FILE_LOADED work from here too.
        onPictureReady("采样命中 " + probeHits + "/" + requiredHits())
        onPlanPinned?.invoke(plan.id)
        // 硬件档真的出画面了：本机硬件档可用 —— 上层据此清掉"不可用"那条记忆（自愈通道）。
        if (plan.hardwareDecode()) onHardwarePlanUsable?.invoke(readString("mpv-version"))
    }

    /**
     * 换到 [index] 之后，这一代的方案是否就是起播时那条"已证明过"的 plan。
     *
     * 只有它是才保留 pinned 的"首个画面证据即就绪"：降级出来的方案从没证明过，必须走连续采样确认，
     * 否则一次抖动采样就会把它固化成下次直接用的 pinned plan。
     */
    private fun nextPlanIsPinnedPlan(index: Int): Boolean {
        val first = startPlanId ?: return false
        return startedPinned && probeOrder.getOrNull(index)?.id == first
    }

    /**
     * One line per failed plan with the three properties that explain it, then the next plan on a
     * fresh handle (options are read-only after `init()`). The last plan hands playback to
     * ExoPlayer through [onVideoOutputFailed].
     */
    private fun failCurrentPlan(reason: String?) {
        if (released) return
        probing = false
        probeToken++
        cancelPlanFastFail()
        val plan = currentPlan
        // 这一档的失败原因：mpv 自己打的第一条 error 级行优先（那才是根因），没有就用上层给的原因。
        // 记完就清空，下一档的"首条错"必须重新数。
        planFailCauses[plan.id] = planFirstErrorLine ?: reason ?: MpvVoProbeReport.NO_CAUSE
        planFirstErrorLine = null
        WbLog.warn(
            TAG,
            "libmpv plan 失败：plan=" + plan.id + " vo=" + plan.vo + " hwdec=" + plan.hwdec +
                " vo-configured=" + readBoolean("vo-configured") +
                " video-out-params=" + (readInt("video-out-params/w") ?: 0) + "x" + (readInt("video-out-params/h") ?: 0) +
                " hwdec-current=" + readString("hwdec-current") + " vid=" + readString("vid") +
                (if (reason != null) "（" + reason + "）" else ""),
        )
        val nextIndex = planIndex + 1
        // 这一档之后已经没有硬件档了（含"这一档就是最后一档"）：本机硬件档全灭的结论在这里定。
        noteHardwarePlansExhausted(plan, nextIndex)
        if (nextIndex >= probeOrder.size) {
            WbLog.warn(TAG, "libmpv 全部 " + probeOrder.size + " 个 VO 方案都没出画面，交给上层切 ExoPlayer")
            // 需求点名的汇总行：六档各为什么挂，一行说完（在"交给 ExoPlayer"之后、句柄拆掉之前）。
            logVoProbeSummary()
            // 成败结论只看"有没有等到过 Surface"：等到了却没画面，才是这台设备出不了画面的结论；
            // 一次都没等到就是起播超时，不能记成画面能力（整条降级顺序都试完时才走到这里）。
            videoOutputFailure = if (attachedSurface == null) {
                VideoOutputFailure.NO_SURFACE
            } else {
                VideoOutputFailure.NO_PICTURE
            }
            onVideoOutputFailed?.invoke()
            return
        }
        val surface = attachedSurface
        if (surface == null) {
            WbLog.warn(TAG, "libmpv 没有可用的 Surface，无法尝试下一个 VO 方案")
            // 同样是一次"mpv 起播失败"：把已经试过的档与它们的原因留在日志里再交出去。
            logVoProbeSummary()
            // 没等到窗口不是画面能力问题：上层只这一次换 ExoPlayer，不记 mpvVideoSupported=false。
            videoOutputFailure = VideoOutputFailure.NO_SURFACE
            onVideoOutputFailed?.invoke()
            return
        }
        planIndex = nextIndex
        // 换到别的方案之后，这一代"已证明过的方案"不再是当前这条：恢复连续采样确认，
        // 免得一个抖动采样把从没证明过的方案固化成 pinned plan。
        planPinned = nextPlanIsPinnedPlan(nextIndex)
        WbLog.warn(TAG, VoPlanFallback.switchLine(plan.id, probeOrder[nextIndex].id))
        val next = probeOrder[nextIndex]
        WbLog.warn(
            TAG,
            "libmpv 下一个 VO 方案：" + next.id + " vo=" + next.vo + " gpu-context=" + next.gpuContext +
                " gpu-api=" + next.gpuApi + " hwdec=" + next.hwdec + "，重建内核重试",
        )
        val resume = positionSeconds
        // 重建内核 = teardown + create + attach + init：几百毫秒到两秒，整段排进原生线程，
        // 主线程只等一个回调。失败再走下一个方案（planIndex 已经前进，递归会收敛）。
        native.post {
            if (released) return@post
            if (rebuild(surface, next, resume)) {
                main.post { armReloadWatchdog() }
            } else {
                main.post {
                    WbLog.warn(TAG, "libmpv 用 plan=" + next.id + " 重建内核失败，继续下一个")
                    failCurrentPlan("重建失败")
                }
            }
        }
    }

    /**
     * A rebuilt handle can also fail *before* FILE_LOADED, in which case no sample tick ever runs and
     * the probe would stall on a black surface. The generation guard keeps a stale watchdog from
     * firing into a newer load; FILE_LOADED clears [awaitingFileLoaded] on this same thread.
     */
    private fun armReloadWatchdog() {
        val generation = loadGeneration
        main.postDelayed({
            if (released || generation != loadGeneration || !awaitingFileLoaded || !live) return@postDelayed
            WbLog.warn(TAG, "libmpv 重建后 " + RELOAD_TIMEOUT_MS + "ms 内没有 FILE_LOADED，本方案判失败")
            awaitingFileLoaded = false
            failCurrentPlan("重建后没有 FILE_LOADED")
        }, RELOAD_TIMEOUT_MS)
    }

    // ---------------------------------------------------------------- 起播看门狗

    /**
     * 看门狗的两个启动点，各自盯一种"卡住"：`loadfile` 成功之后（投了地址却没画面），以及内核
     * init 完成时地址还没到手（[initialize] 的 else 分支）。每代一条，代号守卫让换片/重建留下的旧
     * 定时器在新一代里失效，而不是在新一代里误降级；两个启动点都调它，后到的那个重新计时。
     */
    private fun armStartupWatchdog() {
        startupWatchdogGeneration = loadGeneration
        startupWatchdogFired = 0
        main.removeCallbacks(startupWatchdogTask)
        // 预算按当前 plan 的 hwdec 取：软解首帧本来就要 4.7s，4s 的硬预算会在首帧前白触发一次。
        main.postDelayed(startupWatchdogTask, StartupWatchdogLadder.budgetMs(currentPlan.hwdec))
    }

    /**
     * 首帧到达、拆句柄、换片都会走到这里。定时器只有一个，不取消就是泄漏；[released] 之外再留一道
     * removeCallbacks，是因为拆句柄期间还会有一段"已经不属于任何一代"的时间。
     */
    private fun cancelStartupWatchdog() {
        startupWatchdogGeneration = -1
        startupWatchdogFired = 0
        main.removeCallbacks(startupWatchdogTask)
    }

    // ---------------------------------------------------------------- 硬件档快失败

    /**
     * 硬件档的短预算计时：**只对硬件档**生效（软件档保留既有起播预算，它本来就要慢慢准备）。
     *
     * 每次 loadfile / 换档都重新计时；software 档直接把计时器拆掉，等于维持改动前的行为。
     */
    private fun armPlanFastFail() {
        main.removeCallbacks(planFastFailTask)
        planFastFailGeneration = -1
        if (!currentPlan.hardwareDecode()) return
        if (skipHardwarePlans) return
        planFastFailStartedAt = SystemClock.elapsedRealtime()
        planFastFailGeneration = loadGeneration
        main.postDelayed(planFastFailTask, MpvPlanFastFail.BUDGET_MS)
    }

    /** 出画面 / 换档 / 拆句柄：这一代的快失败计时作废（[planFastFailGeneration] 让它连迟到的那一拍也认不出自己）。 */
    private fun cancelPlanFastFail() {
        planFastFailGeneration = -1
        main.removeCallbacks(planFastFailTask)
    }

    /**
     * 2.0s 到点：这一档到底有没有用上硬解。判据是 [MpvPlanFastFail.shouldFail]（vo-configured 仍未
     * false，或 hwdec-current 仍是 no/空，且文件真的已经打开），成立就**立刻**判这一档失败。
     *
     * 它与起播看门狗是两件事：看门狗只看"到点有没有首帧"（硬解预算 4s + 重设尺寸宽限 1.5s），
     * 这里看的是"硬解有没有被用上" —— 三个硬件档各等 2s 而不是各等 5.5s，正是把"十几秒才缓过来"
     * 压下去的那一刀。
     */
    private fun onPlanFastFail() {
        if (released || !live) return
        if (planFastFailGeneration != loadGeneration) return
        val plan = currentPlan
        if (!plan.hardwareDecode() || skipHardwarePlans) return
        // 画面已经成立（任一就绪通道到过）：这一档不是失败，什么都不做。
        if (pictureVisible || firstFrameAt != 0L) return
        // 地址还没进命令流是内部状态错误（看门狗那条通道负责），不能在这里消耗 VO 方案。
        if (!loadfileSubmitted) return
        val waited = (SystemClock.elapsedRealtime() - planFastFailStartedAt).coerceAtLeast(0L)
        val voConfigured = readBoolean("vo-configured")
        val hwdecCurrent = readString("hwdec-current")
        val trackCount = readInt("track-list/count") ?: 0
        if (!MpvPlanFastFail.shouldFail(true, waited, trackCount, voConfigured, hwdecCurrent)) return
        fastFailedHardwarePlans.add(plan.id)
        WbLog.warn(
            TAG,
            MpvPlanFastFail.line(plan.id, waited, voConfigured, hwdecCurrent) +
                "（vo=" + plan.vo + " hwdec=" + plan.hwdec + " track-list=" + trackCount +
                " → 判这一档失败，下一档）",
        )
        awaitingFileLoaded = false
        failCurrentPlan(
            MpvPlanFastFail.CAUSE + " " + MpvPlanFastFail.waitedText(waited) +
                "，vo-configured=" + (voConfigured?.toString() ?: "null") +
                " hwdec-current=" + VoProbeState.valueOrUnread(hwdecCurrent),
        )
    }

    /**
     * 本代阶梯里的硬件档是不是**全部**失败了。既然一张硬件档都没出画面，"这台设备的 mpv 硬件档
     * 不可用"就是本次测量已经给出的结论（[MpvHardwareMemory] 会带着版本戳记下来）。
     *
     * @param failed 刚刚失败的那一档
     * @param nextIndex 下一档的下标（= [probeOrder] 大小时说明已经没档可换）
     */
    private fun noteHardwarePlansExhausted(failed: VoPlan, nextIndex: Int) {
        if (hardwareVerdictReported) return
        if (!failed.hardwareDecode()) return
        val hardwareLeft = probeOrder.drop(nextIndex).any { it.hardwareDecode() }
        if (hardwareLeft) return
        hardwareVerdictReported = true
        val version = readString("mpv-version")
        WbLog.warn(
            TAG,
            "libmpv 硬件档全部失败：" + probeOrder.filter { it.hardwareDecode() }
                .joinToString(" -> ") { it.id } +
                "（快失败=" + (fastFailedHardwarePlans.joinToString(",").ifEmpty { "无" }) +
                "，mpv 版本=" + (version?.trim()?.takeIf { it.isNotEmpty() } ?: "读回失败") +
                "）→ 本机硬件档判不可用，交给上层记住",
        )
        onHardwarePlansUnusable?.invoke(version)
    }

    /**
     * "内核起来了、地址却没进命令流"的补投：在原生线程上重投一次（[pendingUrl]/[lastUrl] 都只在那条
     * 线程上读写），投成功就由 [doLoad] 重新计时 —— 一代只补一次，补不出来就把结论留给等地址/等
     * Surface 那两条通道，绝不在这里写 mpvVideoSupported。
     */
    private fun recoverMissingLoadfile() {
        native.post {
            if (released || !live) return@post
            if (loadfileSubmitted) return@post
            val url = pendingUrl ?: lastUrl
            if (url == null) {
                WbLog.warn(TAG, "看门狗：loadfile 未投递，且没有可补投的播放地址（等地址/等 Surface 的通道自己会收）")
                return@post
            }
            pendingUrl = null
            WbLog.warn(TAG, "看门狗：补投 loadfile：" + loggableUrl(url))
            doLoad(url, lastStartSeconds, positionSeconds)
        }
    }

    /**
     * 到点还没有首帧：按 [StartupWatchdogLadder] 的阶梯降一级。
     *
     * 三级都复用现成的通道——重设尺寸走属性写，升 plan 走 [failCurrentPlan]（探测顺序、重建内核都
     * 只在那处定义），回退 ExoPlayer 就是 [failCurrentPlan] 在 plan 用尽时的那条 [onVideoOutputFailed]。
     * 所以这里既没有第二条降级路径，也没有第二套日志口径。
     */
    private fun onStartupWatchdog() {
        if (released || !live) return
        if (startupWatchdogGeneration != loadGeneration) return
        // 先判"这一代到底投没投 loadfile"：没投递不是画面能力结论，是内部状态错误 ——
        // 不消耗 VO 方案（不走 failCurrentPlan）、不产生视频输出结论（上层不会写
        // mpvVideoSupported=false），只补投一次地址并重新计时。
        if (!loadfileSubmitted) {
            WbLog.warn(
                TAG,
                "看门狗：loadfile 未投递（内部状态错误）：generation=" + loadGeneration +
                    " plan=" + currentPlan.id + "，补投一次后重新计时（不消耗 VO 方案、不记 mpvVideoSupported）",
            )
            if (!loadRecoveryUsed) {
                loadRecoveryUsed = true
                recoverMissingLoadfile()
            }
            return
        }
        // 首帧已到，或这一代已被 FILE_LOADED/出画面收走：剩下的判定归探测（它有自己的预算），
        // 两条预算同时改 plan 会白跳一个方案。
        if (firstFrameAt != 0L || !awaitingFileLoaded) return
        val budgetMs = StartupWatchdogLadder.budgetMs(currentPlan.hwdec)
        val elapsed = if (loadStartedAt == 0L) {
            budgetMs
        } else {
            SystemClock.elapsedRealtime() - loadStartedAt
        }
        val plansLeft = planIndex + 1 < probeOrder.size
        val fired = startupWatchdogFired
        startupWatchdogFired = fired + 1
        val action = StartupWatchdogLadder.action(fired, plansLeft)
        WbLog.warn(
            TAG,
            StartupWatchdogLadder.logLine(elapsed, fired, plansLeft, budgetMs, currentPlan.hwdec) +
                "（plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                "，本代第 " + (fired + 1) + " 次）",
        )
        when (action) {
            StartupWatchdogLadder.ACTION_RESIZE -> {
                // Surface 尺寸可能晚到：起播时 view 量出来还是 0x0，mpv 就被写进了一个画不出东西的
                // 窗口；属性写是唯一能在 init 之后改这件事的入口，所以先补这一刀再给一次机会。
                val size = surfaceSizeText()
                native.post {
                    if (!live) return@post
                    callNative("set android-surface-size") { MPVLib.setPropertyString("android-surface-size", size) }
                }
                main.postDelayed(startupWatchdogTask, STARTUP_WATCHDOG_RESIZE_GRACE_MS)
            }
            else -> {
                // 升 plan 与回退 ExoPlayer 共用 failCurrentPlan：先放掉"等待 FILE_LOADED"这个闸门，
                // 免得重建后的新代被旧状态挡住。
                awaitingFileLoaded = false
                failCurrentPlan("起播看门狗超时 " + elapsed + "ms（" + action + "）")
            }
        }
    }

    // ---------------------------------------------------------------- video output evidence

    /**
     * The properties that explain a black-but-audible surface, logged as one line so a logcat dump
     * answers "did the VO configure, did the decoder produce frames, was a video track even
     * selected, and was the decoder hardware or software" without a second run.
     */
    private fun logVideoOutput(stage: String) {
        if (!live) return
        val configured = readBoolean("vo-configured")
        val paramsWidth = readInt("video-params/w") ?: 0
        val paramsHeight = readInt("video-params/h") ?: 0
        val outWidth = readInt("video-out-params/w") ?: 0
        val outHeight = readInt("video-out-params/h") ?: 0
        val aspect = readDouble("video-out-params/aspect")
        WbLog.warn(
            TAG,
            "libmpv[" + stage + "] plan=" + currentPlan.id + " vo=" + currentPlan.vo +
                " gpu-context=" + currentPlan.gpuContext + " gpu-api=" + currentPlan.gpuApi +
                " hwdec=" + currentPlan.hwdec + " vo-configured=" + configured +
                " video-params=" + paramsWidth + "x" + paramsHeight +
                " video-out-params=" + outWidth + "x" + outHeight + " aspect=" + aspect +
                " hwdec-current=" + readString("hwdec-current") +
                " video-format=" + readString("video-format"),
        )
        WbLog.warn(
            TAG,
            "libmpv[" + stage + "] vid=" + readString("vid") + " aid=" + readString("aid") +
                " sid=" + readString("sid") + " track-list " + describeTracks(),
        )
    }

    private fun describeTracks(): String {
        val count = readInt("track-list/count") ?: return "count=?"
        if (count <= 0) return "count=0"
        val text = StringBuilder("count=").append(count)
        for (index in 0 until count.coerceAtMost(MAX_LOGGED_TRACKS)) {
            val prefix = "track-list/" + index + "/"
            val type = readString(prefix + "type").orEmpty()
            val codec = readString(prefix + "codec").orEmpty()
            val lang = readString(prefix + "lang").orEmpty()
            val title = readString(prefix + "title").orEmpty()
            val selected = readBoolean(prefix + "selected")
            text.append(" [").append(index).append(':').append(type)
                .append(" id=").append(readInt(prefix + "id"))
            if (codec.isNotBlank()) text.append(" codec=").append(codec)
            if (lang.isNotBlank()) text.append(" lang=").append(lang)
            if (title.isNotBlank()) text.append(" title=").append(title)
            text.append(" selected=").append(selected).append(']')
        }
        return text.toString()
    }

    // ---------------------------------------------------------------- properties and events

    private fun observeProperties() {
        observe("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        observe("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        // Earliest possible picture signal: the VO is configured for the loaded file. Not a verdict on
        // its own (the probe still has to prove frames), but enough to stop calling the stream "loading".
        observe("vo-configured", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        observe("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        observe("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        observe("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        observe("file-loaded", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        // 字幕对齐的两个时机（见 [onSubtitleStateChanged]）：轨道条数与当前 sid。
        observe("track-list/count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        observe("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
    }

    private fun observe(name: String, format: Int) {
        if (!callNative("observe " + name) { MPVLib.observeProperty(name, format) }) {
            WbLog.warn(TAG, "libmpv 监听属性 " + name + " 失败")
        }
    }

    private val observer = object : MPVLib.EventObserver {

        override fun eventProperty(property: String) {
            // Value-less notification (e.g. time-pos became unavailable): the last value stands.
        }

        override fun eventProperty(property: String, value: Long) {
            if (property == "track-list/count") {
                main.post { onSubtitleStateChanged?.invoke() }
                return
            }
            onNumeric(property, value.toDouble())
        }

        override fun eventProperty(property: String, value: Double) {
            onNumeric(property, value)
        }

        override fun eventProperty(property: String, value: Boolean) {
            when (property) {
                "pause" -> {
                    paused = value
                    main.post { onPauseChanged?.invoke(value) }
                }

                "paused-for-cache" -> {
                    buffering = value
                    main.post { onBufferingChanged?.invoke(value) }
                }

                "eof-reached" -> if (value) main.post { onEndFile?.invoke() } else Unit

                // Second FILE_LOADED channel: the property, in case the event never reaches us.
                "file-loaded" -> if (value) main.post { onFileLoadedSignal("property") } else Unit

                // VO setup can complete before the first decoded frame. Probe samples confirm output.
                "vo-configured" -> Unit
                else -> Unit
            }
        }

        override fun eventProperty(property: String, value: String) {
            if (property == "sid") main.post { onSubtitleStateChanged?.invoke() }
        }

        override fun event(eventId: Int) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> main.post { onFileLoadedSignal("event") }
                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                    // 先留证据再通知：这一行回答"是 error 还是 eof"，调用方的回退日志跟在它后面。
                    logEndFileDiagnostics()
                    main.post { onEndFile?.invoke() }
                }
                else -> Unit
            }
        }
    }

    /**
     * mpv's own diagnostics are the only way to see why a VO, a decoder or a subtitle track failed.
     * The video-output and playback-core prefixes are forwarded to a dedicated `MpvNative` tag
     * (identical content is dropped for [NATIVE_LOG_DEDUPE_MS], and the newest [NATIVE_LOG_KEEP] lines
     * stay in memory for the on-screen overlay, because a screencap cannot capture the video layer).
     */
    private val logObserver = object : MPVLib.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            if (nativeBroken) return
            // 先收起播窗口：它比 [isForwardedPrefix] 宽，且决定 end-file 那一行的 error= 是什么。
            captureOpenWindow(prefix, level, text)
            // VO 探测汇总要的"这一代方案的第一条错"：不论前缀是否转发，error 级一律留第一条。
            if (level >= MpvOpenLogPolicy.LEVEL_ERROR && planFirstErrorLine == null) {
                val candidate = prefix + ": " + text.trim()
                if (candidate.any { it.isLetterOrDigit() }) planFirstErrorLine = candidate
            }
            if (!isForwardedPrefix(prefix)) return
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            val line = prefix + ": " + trimmed
            val now = SystemClock.elapsedRealtime()
            if (line == lastNativeLine && now - lastNativeAt < NATIVE_LOG_DEDUPE_MS) return
            lastNativeLine = line
            lastNativeAt = now
            WbLog.warn(NATIVE_TAG, line)
            synchronized(nativeLog) {
                nativeLog.addLast(line)
                while (nativeLog.size > NATIVE_LOG_KEEP) nativeLog.removeFirst()
            }
        }
    }

    private fun isForwardedPrefix(prefix: String): Boolean {
        val head = prefix.substringBefore('/')
        return FORWARDED_PREFIXES.any { it == head }
    }

    /**
     * 一代起播开始：开窗口，清掉上一代留下的捕获。
     *
     * 只由 [doLoad] 在 loadfile 投递成功后调用 —— 没投出去的地址不会有任何 mpv 网络日志，
     * 提前开窗口只会把上一代的旧行混进来。
     */
    private fun openOpenLogWindow() {
        synchronized(openLogLock) {
            openLogWindow = true
            openLogUsed = 0
            openLogTruncationLogged = false
            openErrors.clear()
            openWarnings.clear()
            openNetworkLines.clear()
        }
    }

    /** 首帧、END_FILE、拆句柄都会走到这里：窗口关掉之后只剩 [isForwardedPrefix] 那套过滤。 */
    private fun closeOpenLogWindow() {
        synchronized(openLogLock) { openLogWindow = false }
    }

    /** 配额用尽那一行里的"阶段"：回答"截断的那一刻起播走到哪一步、在试哪个 plan"。 */
    private fun openWindowStage(): String =
        (if (firstFrameAt != 0L) MpvOpenLogPolicy.STAGE_AFTER_FIRST_FRAME else MpvOpenLogPolicy.STAGE_PRE_FIRST_FRAME) +
            "(plan=" + currentPlan.id + ")"

    /**
     * 窗口内的转发：错误/警告必转，网络/容器前缀连 verbose 也转，每代最多
     * [MpvOpenLogPolicy.CAP_PER_OPEN] 行（配额用尽单独打一行，否则"后面还有更严重的错误"就看不见）。
     *
     * 同时按级别留下最后几条文本：end-file 那一行必须说出"具体的错误是什么"，而 mpv 的
     * end-file 事件在这个构建里不带 reason/error（见 [MpvEndFileEvidence]），只能靠这些行反推。
     */
    private fun captureOpenWindow(prefix: String, level: Int, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val line = prefix + ": " + trimmed
        var label: String? = null
        var truncatedNow = false
        synchronized(openLogLock) {
            when {
                level >= MpvOpenLogPolicy.LEVEL_ERROR -> pushOpenLine(openErrors, line)
                level >= MpvOpenLogPolicy.LEVEL_WARN -> pushOpenLine(openWarnings, line)
                MpvOpenLogPolicy.isNetworkPrefix(prefix) -> pushOpenLine(openNetworkLines, line)
                else -> Unit
            }
            if (openLogWindow) {
                label = MpvOpenLogPolicy.label(prefix, level, openLogUsed, trimmed)
                if (label != null) {
                    openLogUsed++
                    if (openLogUsed >= MpvOpenLogPolicy.CAP_PER_OPEN && !openLogTruncationLogged) {
                        openLogTruncationLogged = true
                        truncatedNow = true
                    }
                }
            }
        }
        val chosen = label
        if (chosen != null) WbLog.warn(TAG, MpvOpenLogPolicy.line(chosen, prefix, trimmed))
        if (truncatedNow) {
            // 截断这一行必须能独立读出"截断时走到哪一步"：阶段 + 两项最有判别力的读回值。
            WbLog.warn(
                TAG,
                MpvOpenLogPolicy.truncatedLine(
                    stage = openWindowStage(),
                    voConfigured = readBoolean("vo-configured"),
                    hwdecCurrent = readString("hwdec-current"),
                ),
            )
        }
    }

    private fun pushOpenLine(queue: ArrayDeque<String>, line: String) {
        queue.addLast(line)
        while (queue.size > OPEN_LOG_HISTORY) queue.removeFirst()
    }

    /**
     * 固定格式：`mpv 打开诊断：tls-ca-file=… tls-verify=… demuxer-lavf-o=… http 状态=…`。
     *
     * 每一项都是 mpv 的**读回值**：读回失败 = 这个构建没有这个属性，读回为空 = 设了但没生效。
     * 两者都不能靠"我们写进去了什么"来推断，所以这一行必须紧跟在 loadfile 之后打。
     */
    private fun logOpenDiagnostics() {
        val tlsCa = readString(MpvTlsPolicy.OPT_CA_FILE)
        val verify = readString(MpvTlsPolicy.OPT_VERIFY)
        val lavfO = readString(MpvTlsPolicy.OPT_DEMUXER_LAVF_O)
        val msgLevel = readString(MpvTlsPolicy.OPT_MSG_LEVEL)
        val http = synchronized(openLogLock) {
            openNetworkLines.lastOrNull { line -> line.contains("HTTP", ignoreCase = true) }
        }
        WbLog.warn(TAG, MpvTlsPolicy.openDiagnosticLine(tlsCa, verify, lavfO, http, msgLevel))
    }

    /**
     * `MPV_EVENT_END_FILE` 的取证行：`mpv end-file：reason=… error=…（track-list=… 耗时=…）`。
     *
     * 这个构建的 JNI 绑定只交事件号上来（`MPVLib$EventObserver` 里没有 end-file 回调，已用 javap
     * 核过 dev.jdtech.mpv:libmpv:1.0.0），reason/error 字段拿不到，所以 reason 用"这一代到底有没有
     * 打开过文件"反推（[MpvEndFileEvidence]），error 取窗口里最后一条 mpv 失败行。结论里明确写着
     * "推断"，不让下一轮把推断当事实。
     *
     * 直接在事件线程上读属性（mpv 的属性读是线程安全的）：这样这一行一定排在调用方的回退日志
     * 之前，日志顺序就是因果顺序。
     */
    private fun logEndFileDiagnostics() {
        if (released || nativeBroken) return
        val trackCount = readInt("track-list/count") ?: 0
        val eofReached = readBoolean("eof-reached")
        val fileLoaded = fileLoadedGeneration == loadGeneration
        val elapsed = if (loadStartedAt == 0L) 0L else (SystemClock.elapsedRealtime() - loadStartedAt).coerceAtLeast(0L)
        val reason = MpvEndFileEvidence.reason(fileLoaded, trackCount, eofReached, openedFileOnce)
        // 网络层那一桶只在"判成打不开文件"时才算证据：正常播完时 cplayer 的进度状态行也在里面。
        val networkIsRelevant = reason.startsWith(MpvEndFileEvidence.REASON_ERROR)
        val error = synchronized(openLogLock) {
            MpvEndFileEvidence.pickError(
                openErrors.toList(),
                openWarnings.toList(),
                openNetworkLines.toList(),
                networkIsRelevant,
            )
        }
        WbLog.warn(TAG, MpvEndFileEvidence.line(reason, error, trackCount, fileLoaded, eofReached, elapsed))
        closeOpenLogWindow()
    }

    private fun onNumeric(name: String, value: Double) {
        if (!value.isFinite()) return
        when (name) {
            "time-pos" -> {
                positionSeconds = value
                // Playback clock movement can come from audio-only media and is not frame evidence.
            }

            "duration" -> durationSeconds = value
        }
    }

    private fun readInt(name: String): Int? = readProperty("int", name) { MPVLib.getPropertyInt(name) }

    private fun readDouble(name: String): Double? = readProperty("double", name) { MPVLib.getPropertyDouble(name) }

    private fun readBoolean(name: String): Boolean? = readProperty("boolean", name) { MPVLib.getPropertyBoolean(name) }

    private fun readString(name: String): String? = readProperty("string", name) { MPVLib.getPropertyString(name) }

    private fun formatSeconds(seconds: Double): String = String.format(java.util.Locale.US, "%.3f", seconds)

    /** Streaming URL without its query string, so logs never carry the access token. */
    private fun loggableUrl(url: String): String {
        val queryStart = url.indexOf('?')
        return if (queryStart >= 0) url.substring(0, queryStart) else url
    }

    internal companion object {
        const val TAG = "Player"

        /** Dedicated tag for forwarded libmpv output. */
        const val NATIVE_TAG = "MpvNative"

        /** 原生属性轮询：起播阶段密（喂 200ms 的速度采样），出画面之后稀（只要够刷时钟）。 */
        const val NATIVE_POLL_STARTUP_MS = 150L
        const val NATIVE_POLL_MS = 400L
        /** Avoid retrying an unavailable property on every diagnostics poll. */
        const val FAILED_PROPERTY_CACHE_MS = 750L
        const val MPV_SUB = "sub"
        const val MPV_VIDEO = "video"

        /** Sampling cadence, sample cap and consecutive hits a plan has to prove. */
        const val SAMPLE_INTERVAL_MS = 800L
        const val MAX_SAMPLES = 15
        const val REQUIRED_CONSECUTIVE_SAMPLES = 2

        /** Wall-clock budget of one plan; a `vid=no` repair restarts it. */
        const val PLAN_BUDGET_MS = 12_000L

        /**
         * How long a loadfile gets before the probe is armed without waiting for FILE_LOADED. Short
         * enough to still sample inside the first plan, long enough that mpv's own event is first.
         */
        const val PROBE_FALLBACK_ARM_MS = 1_500L

        /**
         * The same wait when the plan is already pinned: no probe decision is being made, so the wait
         * only steals time from the loading UI. 500ms still leaves mpv's own FILE_LOADED a head start.
         */
        const val PINNED_PROBE_FALLBACK_ARM_MS = 500L

        /** First sample of a pinned plan: just after loadfile, so the picture is caught as it appears. */
        const val PINNED_FIRST_SAMPLE_MS = 150L

        /** Cadence of the pinned probe: cheap (a few property reads) and 3x tighter than the probe. */
        const val PINNED_SAMPLE_INTERVAL_MS = 250L

        /** One sample proves a plan that is already proved; the debounce is only for a fresh decision. */
        const val PINNED_REQUIRED_CONSECUTIVE_SAMPLES = 1

        /** Plan hwdec value that means "software decode", which is where the fast-decode knobs apply. */
        const val HWDEC_NONE = "no"

        // ---- 起播参数 (see applyStartupOptions / applySteadyStateBuffers)
        /**
         * 起播窗口的缓存上限（秒）：v13 的 5s，不是"越小越快"。
         *
         * 真机同一条 deep link、同一台机器的两次对照（起播总耗时 / loadfile→首帧）：
         *  - v13：cache-secs=5 readahead=8 probesize=1.5M，且不覆盖 vd-lavc-threads → 5525ms / 4707ms
         *  - v14：cache-secs=2 readahead=2 probesize=512K vd-lavc-threads=4 → 7588ms / 6404ms
         * 也就是说这三个数往小改**更慢**：窗口太小，demuxer 一直追不上解码器与 VO 的启动，第一帧反而
         * 更晚。回退到 v13 的取值（首帧之后由 [STEADY_CACHE_SECS] 接回 15s）。
         */
        const val STARTUP_CACHE_SECS = "5"
        /**
         * 起播窗口不等缓存：mpv 默认 `cache-pause=yes`，会把第一帧压到缓存填满 cache-secs 之后才放。
         * 首帧之后再回到默认值（见 [STEADY_CACHE_PAUSE]），长片的缓冲保护不受影响。
         */
        const val STARTUP_CACHE_PAUSE = "no"
        /** 配合上一项：等待阈值归零，免得"不等"还要先跨过一个 3s 的门槛。 */
        const val STARTUP_CACHE_PAUSE_WAIT = "0"
        /** mpv 默认值：首帧后恢复，缓存见底时停下来等，而不是无声掉帧。 */
        const val STEADY_CACHE_PAUSE = "yes"
        const val STEADY_CACHE_PAUSE_WAIT = "3"
        /**
         * 起播窗口里 demuxer 线程要预读多久的媒体（秒）：8s，回到 v13 的取值。
         *
         * 缩到 2s 的那一版（v14）同一路径首帧从 4707ms 变成 6404ms：预读窗口小，demuxer 每次唤醒只够
         * 喂一小口，首帧要多等好几轮。起播窗口本来就短，宁可让它多抢一点。
         */
        const val STARTUP_READAHEAD_SECS = "8"
        /** Forward cache window while starting: 96MiB. */
        const val STARTUP_DEMUXER_MAX_BYTES = "100663296"
        /** Back window while starting: 32MiB, so a small rewind is already in memory. */
        const val STARTUP_DEMUXER_MAX_BACK_BYTES = "33554432"
        /** The same window after the first frame: 48MiB forward, 16MiB back, 4s read-ahead, 15s cap. */
        const val STEADY_DEMUXER_MAX_BYTES = "50331648"
        const val STEADY_DEMUXER_MAX_BACK_BYTES = "16777216"
        const val STEADY_READAHEAD_SECS = "4"
        const val STEADY_CACHE_SECS = "15"
        /**
         * 容器嗅探预算（字节）：1.5MB（1572864），回到 v13 的取值。
         *
         * 缩到 512KiB 的那一版（v14）首帧反而慢了约 1.7s：嗅探预算不够时 lavf 要重试更多次才敢认容器，
         * 省下的读量远小于重试的代价。被拒只记返回码，不影响起播。
         */
        const val LAVF_PROBE_BYTES = "1572864"
        /** Codecs with a usable hardware decoder on Android; everything else decodes in software. */
        const val HWDEC_CODECS = "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1"
        /** Resume an interrupted http(s) stream inside the same demuxer session. */
        const val STREAM_LAVF_RECONNECT = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=4"
        /** Read block lavf asks the stream for: 256KiB instead of the 32KiB default. */
        const val DEMUXER_LAVF_BUFFER_BYTES = "262144"
        /** Low-level buffer size of the http(s) stream itself: 1MiB instead of the 128KiB default. */
        const val STREAM_BUFFER_BYTES = "1048576"
        /** Below this a resume position is "the beginning", and no load-time start is written. */
        const val LOAD_START_MIN_SECONDS = 0.5

        /** mpv prefixes worth forwarding: video output, video decoder, playback core. */
        val FORWARDED_PREFIXES = listOf("vo", "vd", "vout", "cplayer")

        /** 起播窗口里保留的 mpv 失败行数：只用于 end-file 那一行的 error=。 */
        const val OPEN_LOG_HISTORY = 8

        /** Identical native lines inside this window are dropped instead of flooding logcat. */
        const val NATIVE_LOG_DEDUPE_MS = 200L
        const val NATIVE_LOG_KEEP = 60

        const val MAX_LOGGED_TRACKS = 12

        /** How often a late-appearing `sub-add` track is looked for, and how often in total. */
        const val SUBTITLE_RETRY_DELAY_MS = 2_000L
        const val SUBTITLE_RETRY_ATTEMPTS = 4

        /** `sub-add` 投递尝试次数与间隔：拒绝时没有别的证据，只能重投 + 读回 track-list 是否增长。 */
        const val SUB_ADD_ATTEMPTS = 3
        const val SUB_ADD_RETRY_DELAY_MS = 400L

        /** `sid` 写回后的读回重试：目标轨可能还没被 mpv 建出来。 */
        const val SID_RETRY_ATTEMPTS = 3
        const val SID_RETRY_DELAY_MS = 400L

        /** How long a rebuilt handle gets to report FILE_LOADED before the plan is called dead. */
        const val RELOAD_TIMEOUT_MS = 12_000L

        /**
         * 重设尺寸之后额外给的时间。这一刀只是一次属性写，生效要么立刻要么永远不会；再等一个完整的
         * 预算等于把硬预算翻倍，所以只留够 mpv 重新配置一次 VO 的时间。
         *
         * 起播看门狗的**预算**不在这里：它随 plan 的 hwdec 变（软解 8s / 硬解 4s），常量与判定都
         * 集中在 [StartupWatchdogLadder.budgetMs] 一处，好单测。
         */
        const val STARTUP_WATCHDOG_RESIZE_GRACE_MS = 1_500L

        /** Used only when the display metrics are unavailable. */
        const val FALLBACK_WIDTH = 1920
        const val FALLBACK_HEIGHT = 1080
    }
}

/**
 * 软解方案（`hwdec=no`）的起播调优：那一行汇总日志。
 *
 * 抽成纯逻辑是因为它只有一个用途——logcat 上对照"这次起播到底调了哪三个数"。三个值本身在
 * [MpvPlayer] 的常量里（[MpvPlayer.STARTUP_CACHE_SECS] 等），这里只负责把**实际写进去的值**原样
 * 排成一行，日志和 mpv 收到的东西不会各说一套。解码线程数不再出现在这一行：它由 [MpvTuning] 显式写成
 * `0`（自动），一行日志里不会出现两个来源。
 */
internal object SoftDecodeTuning {

    /** 固定格式：起播参数（软解调优）：cache-secs=5 readahead=8 probesize=1.5M。 */
    fun line(cacheSecs: String, readaheadSecs: String, probeBytes: String): String =
        "起播参数（软解调优）：cache-secs=" + cacheSecs + " readahead=" + readaheadSecs +
            " probesize=" + probeSizeText(probeBytes)

    /** 字节数换成日志里的 `1.5M` / `512K`：与写进 mpv 的 option 值同源，不另写一份人读的常量。 */
    private fun probeSizeText(bytes: String): String {
        val value = bytes.toLongOrNull() ?: return bytes
        if (value >= MEBIBYTE) return trimDecimal(value.toDouble() / MEBIBYTE) + "M"
        return (value / 1024L).toString() + "K"
    }

    private const val MEBIBYTE = 1048576.0

    /** 1.5 -> "1.5"，2.0 -> "2"：整数不带多余的 `.0`。 */
    private fun trimDecimal(value: Double): String {
        val whole = value.toLong()
        if (value == whole.toDouble()) return whole.toString()
        return String.format(java.util.Locale.US, "%.1f", value)
    }
}

/**
 * 起播看门狗的降级阶梯：**一级一级**往下走，不跳级，也不回头。
 *
 * 抽成纯逻辑是为了可测：[MpvPlayer] 那边整条链路都挂在真实 mpv 句柄和 Handler 上，进不了单测，
 * 而"卡住之后先做什么、最后交给谁"恰恰是这段代码里最容易被改错的一处（也是唯一会决定用户看到
 * 加载圈还是看到画面的地方）。日志文案同样从这里取，动作和日志不会各说一套。
 *
 * @param fired 本代已经触发过几次（0 = 第一次触发）
 * @param plansLeft 当前 plan 之后是否还有方案可换；false 表示这一级之后只能回退 ExoPlayer
 */
internal object StartupWatchdogLadder {

    /**
     * 预算表：软解方案（`hwdec=no`）给 8s，硬解方案（`mediacodec*`）给 4s。
     *
     * 真机数据（versionCode=13，gpu-soft）：loadfile→首帧 4707ms，起播总耗时 5525ms。原来的 4s 硬
     * 预算因此在首帧前 700ms 就触发（白触发一次重设尺寸），而硬解方案正常起播远快于 4s。所以预算
     * 不再是一个常数，而是跟着 plan 的解码方式走：软解的解码器启动本来就慢，等着是应该的；
     * 硬解还慢就说明真卡住了。
     */
    const val BUDGET_SOFTWARE_MS = 8_000L

    /** 硬解方案的预算：正常情况下硬解起播在一秒内，4s 还在等就是卡住。 */
    const val BUDGET_HARDWARE_MS = 4_000L

    /** plan 里代表"软解"的 hwdec 值（与 [MpvPlayer] 的 `HWDEC_NONE` 同一个值）。 */
    const val HWDEC_SOFTWARE = "no"

    /** 这个 hwdec 值是否软解。空值/未知值按硬解算（保持改动前的 4s 行为）。 */
    fun isSoftware(hwdec: String): Boolean = hwdec.trim().equals(HWDEC_SOFTWARE, ignoreCase = true)

    /** 起播看门狗的预算（毫秒），由当前 plan 的 hwdec 决定。 */
    fun budgetMs(hwdec: String): Long = if (isSoftware(hwdec)) BUDGET_SOFTWARE_MS else BUDGET_HARDWARE_MS

    /** 第 1 步：重新写 `android-surface-size`（Surface 尺寸可能晚到）。 */
    const val ACTION_RESIZE = "重设尺寸"

    /** 第 2 步：按现有探测顺序换下一个 VO 方案。 */
    const val ACTION_NEXT_PLAN = "升plan"

    /** 第 3 步：plan 用尽，静默回退 ExoPlayer（保位置）。 */
    const val ACTION_FALLBACK = "回退Exo"

    fun action(fired: Int, plansLeft: Boolean): String = when {
        fired <= 0 -> ACTION_RESIZE
        plansLeft -> ACTION_NEXT_PLAN
        else -> ACTION_FALLBACK
    }

    /** 同一级动作对应的"阶段"：日志里回答"超时的时候已经试到哪一步了"。 */
    fun stage(fired: Int, plansLeft: Boolean): String = when {
        fired <= 0 -> "装载中无首帧"
        plansLeft -> "重设尺寸后仍无首帧"
        else -> "重设尺寸后仍无首帧，plan 用尽"
    }

    /**
     * 固定格式，logcat 上一条 grep 就能把整套降级顺序读出来。
     *
     * `预算`/`hwdec` 紧跟在超时之后：只有这一对能回答"这次超时到底是真卡住，还是软解的预算给少了"。
     */
    fun logLine(elapsedMs: Long, fired: Int, plansLeft: Boolean, budgetMs: Long, hwdec: String): String =
        "起播看门狗：超时=" + elapsedMs + "ms 预算=" + budgetMs + "ms（hwdec=" + hwdec + "） 阶段=" +
            stage(fired, plansLeft) + " 动作=" + action(fired, plansLeft)
}
