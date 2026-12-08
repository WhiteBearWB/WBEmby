package com.whitebear.emby.core.net

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException

/**
 * 媒体装载的重试档位：**只对"网络中断"这一族 IO 错误放宽**，其余错误原样交给 media3 的默认策略。
 *
 * 为什么需要它：中转/反代线路会在播了几分钟之后把长连接掐掉（用户现象就是"起播正常、几分钟后
 * ERROR_CODE_IO_UNSPECIFIED(2000)"）。media3 默认策略是渐进式 3 次、退避 0/1/2s —— 一条被切断的
 * TCP 连接在几百毫秒内不会自己活过来，退避太短的重试等于把同一份失败连问三遍，然后用户在 2 秒内
 * 看到错误框。这里改成 5 次、1/2/4/8/16s：第一次重试之前就留了 1 秒，足以让服务器侧的就绪状态 /
 * keep-alive 池换一条连接。
 *
 * 两条边界（刻意保留）：
 *  - **HTTP 状态码不是这里的事**：[HttpDataSource.InvalidResponseCodeException]（4xx/5xx）本身是
 *    IOException，但它的成因是服务器的答复、不是链路中断 —— 403 有自己的自愈（Playback403Recovery），
 *    4xx 有响应体探针；重试它只会把同一份拒绝多问 5 遍、白等 31 秒。
 *  - **解析错误也不是**：[ParserException]（容器/样本坏了，含 UnrecognizedInputFormatException）重试
 *    同一份字节得到的还是同一份坏字节。
 *  这两族继续走 [DefaultLoadErrorHandlingPolicy]（3 次、0/1/2s、4xx 直接不重试），与改动前逐值一致。
 */
internal object PlaybackLoadRetry {

    /** IO 族最多重试几次（不含第一次请求本身）。 */
    const val MAX_IO_RETRIES = 5

    /** 第一次重试的等待（指数退避的基数）。 */
    const val BASE_DELAY_MS = 1_000L

    /** 退避上限：再往后不再加长（1/2/4/8/16 之后一律 16s）。 */
    const val BACKOFF_CAP_MS = 16_000L

    /**
     * 第 [errorCount] 次失败之后该等多久再重试；超出 [MAX_IO_RETRIES] 返回 [C.TIME_UNSET]（= 不再重试）。
     *
     * media3 的约定：errorCount 从 1 开始（第一次失败就是 1），[C.TIME_UNSET] 表示"这次失败是致命的"。
     */
    fun ioDelayMs(errorCount: Int): Long {
        if (errorCount < 1 || errorCount > MAX_IO_RETRIES) return C.TIME_UNSET
        var delay = BASE_DELAY_MS
        var i = 1
        while (i < errorCount) {
            delay = minOf(delay * 2L, BACKOFF_CAP_MS)
            i++
        }
        return delay
    }

    /** 完整的退避序列（诊断/单测用）：1s/2s/4s/8s/16s。 */
    fun ioDelaysMs(): List<Long> = (1..MAX_IO_RETRIES).map { ioDelayMs(it) }

    /**
     * 这次装载失败算不算"链路被打断"（= 最终报成 ERROR_CODE_IO_UNSPECIFIED 的那一族）。
     *
     * 用排除法：media3 里所有能被当成 IO 错误的类型都有明确归属，只有"剩下的 IOException"才是网线/
     * 中转那一侧的问题 —— read timeout（SocketTimeoutException）、连接被 reset（SocketException）、
     * 流被截断（HttpDataSourceException: unexpected end of stream）、DNS 抖动（UnknownHostException）、
     * TLS 握手中断（SSLException）全落在这里。
     */
    fun isIoInterruption(error: IOException?): Boolean = when {
        error == null -> false
        error is HttpDataSource.InvalidResponseCodeException -> false
        error is ParserException -> false
        else -> true
    }

    /**
     * 退避判决本体（纯逻辑）：IO 族用本表，其余**原样**用默认策略给出的答案。
     *
     * @param fallbackDelay 默认策略的答案（只有非 IO 族才会被调用一次，见单测）
     */
    fun retryDelayMs(error: IOException?, errorCount: Int, fallbackDelay: () -> Long): Long =
        if (isIoInterruption(error)) ioDelayMs(errorCount) else fallbackDelay()

    /** 一次 IO 失败的取证（position/length 为 null = 这次装载没有 DataSpec，Range 就是"未知"）。 */
    fun evidenceOf(bytesLoaded: Long, position: Long?, length: Long?): PlaybackLoadEvidence =
        PlaybackLoadEvidence(
            bytesRead = bytesLoaded,
            range = if (position == null || length == null) null else rangeText(position, length),
        )

    /** 这次请求的 Range 头（与数据源真正发出去的那一份同源：DataSpec 的 position/length）。 */
    fun rangeText(position: Long, length: Long): String =
        if (length == C.LENGTH_UNSET.toLong()) {
            "bytes=" + position + "-"
        } else {
            "bytes=" + position + "-" + (position + length - 1L)
        }
}

/** 一次装载失败时机上能读到的事实（只有字节数与 Range 是播放器状态里拿不到的，所以只留这两项）。 */
internal data class PlaybackLoadEvidence(
    /** 这次请求已经读到的字节数（media3 的 StatsDataSource 口径）。 */
    val bytesRead: Long,
    /** 这次请求的 Range；null = 没有 DataSpec（例如清单/分段请求）。 */
    val range: String?,
)

/**
 * ExoPlayer 的装载错误策略：IO 族 5 次指数退避（见 [PlaybackLoadRetry]），其余委托默认策略。
 *
 * 除了决定重试，它还顺手记下最后一次 IO 失败时的字节数/Range —— 那正是"播放IO错误"取证行里
 * 播放器状态给不出来的两项（[lastEvidence]）。写入发生在装载线程、读取在主线程，所以是 @Volatile。
 */
@OptIn(UnstableApi::class)
internal class PlaybackLoadErrorPolicy(
    private val fallback: LoadErrorHandlingPolicy = DefaultLoadErrorHandlingPolicy(),
) : LoadErrorHandlingPolicy {

    @Volatile
    var lastEvidence: PlaybackLoadEvidence? = null
        private set

    /** 新的一场播放：上一次的取证不跨场。 */
    fun reset() {
        lastEvidence = null
    }

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val delay = PlaybackLoadRetry.retryDelayMs(info.exception, info.errorCount) {
            fallback.getRetryDelayMsFor(info)
        }
        if (PlaybackLoadRetry.isIoInterruption(info.exception)) {
            val spec = info.loadEventInfo.dataSpec
            lastEvidence = PlaybackLoadRetry.evidenceOf(info.loadEventInfo.bytesLoaded, spec.position, spec.length)
        }
        return delay
    }

    /**
     * 上限必须 >= [PlaybackLoadRetry.MAX_IO_RETRIES]，否则 Loader 会在第 5 次退避之前就把这次装载判死
     * （默认值 3）。非 IO 错误的次数仍由默认策略的 getRetryDelayMsFor 决定（超过 3 次它自己返回
     * TIME_UNSET），所以抬高这个数字不会改变非 IO 错误的行为。
     */
    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        maxOf(fallback.getMinimumLoadableRetryCount(dataType), PlaybackLoadRetry.MAX_IO_RETRIES)

    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo,
    ): LoadErrorHandlingPolicy.FallbackSelection? =
        fallback.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)

    override fun onLoadTaskConcluded(loadTaskId: Long) {
        fallback.onLoadTaskConcluded(loadTaskId)
    }
}
