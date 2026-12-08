package com.whitebear.emby.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.whitebear.emby.core.net.WbLog

/**
 * ExoPlayer 的缓冲档位：**按码率选一套时间窗口**，字节红线不变。
 *
 * 为什么高码率要单独一档：media3 默认"满 1 秒就开始放"在 40Mbps 上只等于 5MB —— 4K HEVC 硬解的
 * 启动抖动一过，这 5MB 立刻见底，于是"出画 -> 缓冲 -> 再出画"，也就是用户说的"后续画面出现后仍有卡顿"。
 * 所以 >= 20Mbps 时把两个**起播门槛**各抬高（起播 2s / 重缓冲后 3s，需求给的 1500~2500ms 区间取中值），
 * 并把 maxBufferMs 一起放大，让加载线程能把窗口拉长到足以跨过一次网络抖动。
 *
 * 两条边界刻意保留：
 *  - 字节上限还是 [ExoBufferBudget] 的那两档（64MB / 128MB），并且
 *    prioritizeTimeOverSizeThresholds=false —— 时间窗口放大之后，真正兜住 32 位进程内存的是字节红线；
 *  - 低码率片源一个数都不动：把 1s 抬成 2s 只会让 1080p 的起播白白多等一秒（旧注释里那条结论依然成立）。
 */
internal object ExoLoadTuning {

    /** 高码率门槛：>= 20Mbps 走"高码率档"（需求写的 20Mbps）。 */
    const val HIGH_BITRATE_BPS = 20_000_000L

    /** 标准档：起播 1s / 重缓冲后 2s（media3 默认值，也是本仓库改动前的值）。 */
    const val BASE_BUFFER_FOR_PLAYBACK_MS = 1_000
    const val BASE_BUFFER_FOR_REBUFFER_MS = 2_000

    /** 高码率档：起播 2s（需求区间 1500~2500 的中值）/ 重缓冲后 3s（需求写死）。 */
    const val HIGH_BUFFER_FOR_PLAYBACK_MS = 2_000
    const val HIGH_BUFFER_FOR_REBUFFER_MS = 3_000

    /** 前向窗口：15s..60s（标准）/ 15s..90s（高码率，靠字节红线截断）。 */
    const val MIN_BUFFER_MS = 15_000
    const val BASE_MAX_BUFFER_MS = 60_000
    const val HIGH_MAX_BUFFER_MS = 90_000

    /** 低内存设备的同一组数：起点更低、上限也更低（64MB 字节红线之下 90s 没意义）。 */
    const val LOW_RAM_MIN_BUFFER_MS = 10_000
    const val LOW_RAM_MAX_BUFFER_MS = 40_000
    const val LOW_RAM_HIGH_MAX_BUFFER_MS = 60_000

    /** 回退缓冲：15s（低内存 8s），与码率无关。 */
    const val BACK_BUFFER_MS = 15_000
    const val LOW_RAM_BACK_BUFFER_MS = 8_000

    fun isHighBitrate(bitrateBitsPerSecond: Long?): Boolean =
        bitrateBitsPerSecond != null && bitrateBitsPerSecond >= HIGH_BITRATE_BPS

    fun backBufferMs(lowRam: Boolean): Int = if (lowRam) LOW_RAM_BACK_BUFFER_MS else BACK_BUFFER_MS

    /** 这一场该用的那一套（纯算术，单测直接钉住这几个数）。 */
    fun params(
        lowRam: Boolean,
        bitrateBitsPerSecond: Long?,
        bufferBytes: Int,
    ): ExoLoadParams {
        val high = isHighBitrate(bitrateBitsPerSecond)
        val minBufferMs = if (lowRam) LOW_RAM_MIN_BUFFER_MS else MIN_BUFFER_MS
        val maxBufferMs = when {
            high && lowRam -> LOW_RAM_HIGH_MAX_BUFFER_MS
            high -> HIGH_MAX_BUFFER_MS
            lowRam -> LOW_RAM_MAX_BUFFER_MS
            else -> BASE_MAX_BUFFER_MS
        }
        return ExoLoadParams(
            minBufferMs = minBufferMs,
            maxBufferMs = maxBufferMs,
            bufferForPlaybackMs = if (high) HIGH_BUFFER_FOR_PLAYBACK_MS else BASE_BUFFER_FOR_PLAYBACK_MS,
            bufferForRebufferMs = if (high) HIGH_BUFFER_FOR_REBUFFER_MS else BASE_BUFFER_FOR_REBUFFER_MS,
            backBufferMs = backBufferMs(lowRam),
            bufferBytes = bufferBytes,
            highBitrate = high,
        )
    }

    /** 固定格式：ExoPlayer 缓冲参数：min=… max=… 起播=… 重缓冲后=… 回退缓冲=… 码率档=… 字节上限=… */
    fun logLine(params: ExoLoadParams, lowRam: Boolean): String =
        "ExoPlayer 缓冲参数：min=" + params.minBufferMs + "ms max=" + params.maxBufferMs +
            "ms 起播=" + params.bufferForPlaybackMs + "ms 重缓冲后=" + params.bufferForRebufferMs +
            "ms 回退缓冲=" + params.backBufferMs + "ms 码率档=" +
            (if (params.highBitrate) "高码率(>=" + HIGH_BITRATE_BPS / 1_000_000 + "Mbps)" else "标准") +
            " " + ExoBufferBudget.logSuffix(params.bufferBytes, lowRam)
}

/** 一套算好的 ExoPlayer 缓冲参数（[ExoLoadTuning.params] 的返回值，单测的断言对象）。 */
internal data class ExoLoadParams(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForRebufferMs: Int,
    val backBufferMs: Int,
    val bufferBytes: Int,
    val highBitrate: Boolean,
)

/**
 * 把 [ExoLoadTuning] 的决定接进 ExoPlayer：**装载控制延迟到"码率已知"的那一刻才定档**。
 *
 * 为什么不能直接 DefaultLoadControl.Builder 建完交给播放器：ExoPlayer 在页面一打开就被建出来了
 * （播放界面第一帧组合里就有 vm.player），而码率要等 PlaybackInfo 回来才知道 —— 构造期定档等于永远
 * 按"码率未知"的标准档跑，需求里那条"高码率抬门槛"就成了死代码。
 *
 * 所以这一层只做三件事：
 *  1. 分配器（getAllocator）、回退缓冲（getBackBufferDurationUs）与"是否按关键帧保留回退缓冲"这三项
 *     **不依赖码率**，构造期就给出确定的答案（ExoPlayer 的构造器里就会读它们）；
 *  2. 依赖码率的那几项（起播门槛 / 时间窗口）在 onPrepared 时定档 —— 那是 prepare() 的入口，
 *     PlaybackInfo 早已回来，也是后续一切回调之前的第一个调用；
 *  3. 之后每个回调原样转给真正的 DefaultLoadControl。
 */
@OptIn(UnstableApi::class)
internal class TieredLoadControl(
    private val lowRam: Boolean,
    private val bufferBytes: Int,
    private val bitrateBitsPerSecond: () -> Long,
) : LoadControl {

    /** 与委托共享同一个分配器：ExoPlayer 在构造期就拿走了它，之后必须保持同一个实例。 */
    private val allocator: DefaultAllocator =
        DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)

    @Volatile
    private var delegate: DefaultLoadControl? = null

    /** 定档时那套参数（日志与诊断用）；null = 还没定档。 */
    @Volatile
    var applied: ExoLoadParams? = null
        private set

    private fun control(): LoadControl {
        delegate?.let { return it }
        synchronized(this) {
            delegate?.let { return it }
            val params = ExoLoadTuning.params(lowRam, bitrateBitsPerSecond(), bufferBytes)
            val created = DefaultLoadControl.Builder()
                .setAllocator(allocator)
                .setBufferDurationsMs(
                    params.minBufferMs,
                    params.maxBufferMs,
                    params.bufferForPlaybackMs,
                    params.bufferForRebufferMs,
                )
                .setBackBuffer(params.backBufferMs, true)
                // 字节红线（[ExoBufferBudget]）：时间窗口放大之后，兜住 32 位进程内存的仍是它。
                .setTargetBufferBytes(params.bufferBytes)
                // 显式写出来是为了防上游改默认：一旦变成"时间够了就继续读"，上面那条字节红线形同虚设。
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
            applied = params
            delegate = created
            WbLog.warn(TAG, ExoLoadTuning.logLine(params, lowRam) + "（prepare 时按码率定档：码率来自 PlaybackInfo）")
            return created
        }
    }

    override fun getAllocator(playerId: PlayerId): Allocator = allocator

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        ExoLoadTuning.backBufferMs(lowRam).toLong() * 1_000L

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = true

    override fun onPrepared(playerId: PlayerId) {
        control().onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        control().onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        delegate?.onStopped(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        delegate?.onReleased(playerId)
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        control().shouldContinueLoading(parameters)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        control().shouldStartPlayback(parameters)

    companion object {
        private const val TAG = "Player"
    }
}
