package com.whitebear.emby.core.play

import com.whitebear.emby.core.data.EVENT_TIME_UPDATE
import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.EmbyRepository
import com.whitebear.emby.core.net.WbLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Fire-and-forget playback reporting. Every failure is swallowed (and logged) so a flaky network can
 * never interrupt playback.
 *
 * The internal scope uses a [SupervisorJob], so one failed report cannot kill the others; a caller that
 * wants to manage lifetimes can inject its own scope instead.
 *
 * A3：三个入口的前五个参数是 1.x 的，后面全部带默认值 —— **既有调用点一行都不用改**。缺省时
 * 请求体与 1.x 逐字节一致（见 EmbyRepositoryImpl.progressBody），带上时才会多出
 * PlaybackRate / RunTimeTicks / NowPlayingQueue / EventName / PlayedToCompletion。
 */
class ProgressReporter(
    private val repository: EmbyRepository,
    externalScope: CoroutineScope? = null,
) {
    private val ownJob = SupervisorJob()
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(ownJob + Dispatchers.IO)

    /**
     * 非 null = 这一场的上报已被服务器拒掉（423 播放设备/并发受限、429 限流）。
     *
     * 使命中之后继续每 10s 再试一次只是给死会话续命、把限流窗口顶得更死，所以调用方（进度心跳
     * 循环）必须据此立刻停下；[start] 会在新一场开始时把它清掉。
     */
    @Volatile
    var blockedReason: String? = null
        private set

    /** 复位限流判据。正常的复位点是 [start]；单测可单独调。 */
    fun resetBlock() {
        blockedReason = null
    }

    /**
     * @param playbackRate 倍速（1.0 = 原速）
     * @param runTimeTicks 片长，0 = 未知（不上报）
     */
    fun start(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
    ): Job {
        // 上一场被判限流，不该把新一场也一起关掉。
        resetBlock()
        log(EVENT_START, positionTicks, playbackRate, playMethod, emptyList())
        return report("start") {
            repository.reportPlaying(
                itemId, playSessionId, positionTicks, playMethod, mediaSourceId, playbackRate, runTimeTicks,
            )
        }
    }

    /**
     * @param nextEpisodeIds 剧集才有的 NowPlayingQueue：下一集 id 列表（空 = 不是剧集，不上报）
     */
    fun progress(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        isPaused: Boolean,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
        nextEpisodeIds: List<String> = emptyList(),
    ): Job {
        log(EVENT_TIME_UPDATE, positionTicks, playbackRate, playMethod, nextEpisodeIds)
        return report("progress") {
            repository.reportProgress(
                itemId, playSessionId, positionTicks, isPaused, playMethod, mediaSourceId,
                playbackRate, runTimeTicks, nextEpisodeIds, EVENT_TIME_UPDATE,
            )
        }
    }

    /** Stop 带上 [positionTicks] 与 [playedToCompletion]（看到片尾 = true）。 */
    fun stop(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
        playedToCompletion: Boolean = false,
    ): Job {
        log(EVENT_STOP, positionTicks, playbackRate, playMethod, emptyList())
        return report("stop") {
            repository.reportStopped(
                itemId, playSessionId, positionTicks, playMethod, mediaSourceId,
                playbackRate, runTimeTicks, playedToCompletion,
            )
        }
    }

    /** Cancels the reports started by this instance; an injected scope is left alone. */
    fun cancel() {
        ownJob.cancel()
    }

    private fun log(
        event: String,
        positionTicks: Long,
        playbackRate: Double,
        playMethod: String,
        nextEpisodeIds: List<String>,
    ) = WbLog.warn(TAG, progressLogLine(event, positionTicks, playbackRate, playMethod, nextEpisodeIds))

    private fun report(stage: String, block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val blocked = reportBlockedReason((t as? EmbyException)?.statusCode ?: 0)
            if (blocked == null) {
                WbLog.warn(TAG, "播放进度上报失败（$stage），已忽略", t)
            } else {
                // 423/429 不是"抖动"，是服务器明确说"这台设备不许再有一条会话"：
                // 继续重试等于每 10s 把自己再封一次。
                blockedReason = blocked
                WbLog.warn(TAG, reportBlockedLogLine(blocked), t)
            }
        }
    }

    private companion object {
        const val TAG = "ProgressReporter"
        /** event 的取值与 Emby 的 EventName 对齐：Start / TimeUpdate（见 EVENT_TIME_UPDATE）/ Stop。 */
        const val EVENT_START = "Start"
        const val EVENT_STOP = "Stop"
    }
}

/**
 * 423/429 的服务端语义：播放设备数 / 并发额度已满。
 *
 * 这两个码与"网络抖动"不是一回事 —— 每 10s 再试一次只是给那条已死或被拒的会话续命，把限流
 * 窗口顶得更死，所以必须短路，而不是继续无条件重试。
 *
 * @return 可诊断的原因文本；不是限流类状态码时 null
 */
internal fun reportBlockedReason(statusCode: Int): String? = when (statusCode) {
    423 -> "423 设备/并发受限"
    429 -> "429 请求受限"
    else -> null
}

/** `进度上报：停止（原因=423 设备/并发受限）` */
internal fun reportBlockedLogLine(reason: String): String = "进度上报：停止（原因=" + reason + "）"

/** Emby 的位置单位是 tick：1 tick = 100ns，10_000_000 tick = 1s。 */
private const val TICKS_PER_SECOND = 10_000_000.0

/**
 * 一行可 grep 的上报日志：`进度上报：event=… pos=… rate=… method=… queue=…`。
 *
 * 单独拎出来是为了能在 JVM 单测里断言格式（[com.whitebear.emby.core.play.ProgressLogLineTest]）：
 * logcat 里的这一行和服务器收到的 body 必须能一一对上。
 */
internal fun progressLogLine(
    event: String,
    positionTicks: Long,
    playbackRate: Double,
    playMethod: String,
    nextEpisodeIds: List<String>,
): String {
    val queue = nextEpisodeIds.filter { it.isNotBlank() }.joinToString(",").ifBlank { "-" }
    return "进度上报：event=" + event +
        " pos=" + String.format(Locale.US, "%.1f", positionTicks / TICKS_PER_SECOND) + "s" +
        " rate=" + String.format(Locale.US, "%.2f", playbackRate) + "x" +
        " method=" + playMethod.ifBlank { "-" } +
        " queue=" + queue
}
