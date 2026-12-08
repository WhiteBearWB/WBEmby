package com.whitebear.emby.ui.screens.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.whitebear.emby.core.net.WbLog

/**
 * 起播链路的分步计时 + 主线程卡顿探针（tag=Player）。
 *
 * 只做两件事，都很便宜：
 *  1. 每个起播节点打一行 `起播阶段=… 距点击=…ms 线程=…`。线程名是关键证据：原生调用如果还留在
 *     main 上，这里读到的就是 `main`；搬到 [MpvPlayer] 的原生队列之后读到的就是 `mpv-native`。
 *  2. 打开探针：主线程每 [PROBE_INTERVAL_MS]ms post 一次，实测间隔超过 [STALL_THRESHOLD_MS] 就打
 *     一行 `主线程阻塞=XXXms（阶段=…）`。起播结束（首帧）时再补一行"本次起播最大阻塞"，那一行是
 *     验收证据：修好后它是 0（或者只有首帧时的一次 <300ms 抖动）。
 *
 * 探针只在 `load()` 到首帧这段窗口里跑，最长 [PROBE_BUDGET_MS]，稳定播放期间不占主线程。
 * 探针的计时全部在主线程上做，所以它测到的间隔就是"主线程自己没能按时跑下一帧"的真实时长。
 */
internal object PlayerTrace {

    private const val TAG = "Player"

    /** 超过这个间隔就算一次卡顿（需求里的验收阈值）。 */
    private const val STALL_THRESHOLD_MS = 300L

    /** 探针周期：100ms 一次，足够分辨"卡了几百毫秒"和"卡了两秒"。 */
    private const val PROBE_INTERVAL_MS = 100L

    /** 探针最长运行时间：起播失败也不会让它一直跑。 */
    private const val PROBE_BUDGET_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())

    /** 点击播放的时刻（elapsedRealtime）；0 表示当前没有正在计时的起播。 */
    @Volatile
    private var origin = 0L

    /** 当前阶段，探针打阻塞日志时读它，所以跨线程可见。 */
    @Volatile
    var phase: String = "空闲"
        private set

    private var probing = false
    private var lastTickAt = 0L
    private var probeStartedAt = 0L
    private var worstStallMs = 0L
    private var worstStallPhase = ""

    private val probe = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val gap = now - lastTickAt
            lastTickAt = now
            if (gap >= STALL_THRESHOLD_MS) {
                if (gap > worstStallMs) {
                    worstStallMs = gap
                    worstStallPhase = phase
                }
                WbLog.warn(TAG, "主线程阻塞=" + gap + "ms（阶段=" + phase + "）")
            }
            if (!probing) return
            if (now - probeStartedAt >= PROBE_BUDGET_MS) {
                stop()
                WbLog.warn(TAG, "主线程探针到达 " + PROBE_BUDGET_MS + "ms 上限，已停（阶段=" + phase + "）")
                return
            }
            main.postDelayed(this, PROBE_INTERVAL_MS)
        }
    }

    /** 一次新起播的第 0 毫秒：重置计时、清空上次的最坏阻塞、把探针叫醒。 */
    fun begin(step: String) {
        val now = SystemClock.elapsedRealtime()
        origin = now
        phase = step
        worstStallMs = 0L
        worstStallPhase = ""
        lastTickAt = now
        probeStartedAt = now
        log(step)
        if (!probing) {
            probing = true
            main.postDelayed(probe, PROBE_INTERVAL_MS)
        }
    }

    /** 起播链路上的一个节点。 */
    fun mark(step: String) {
        phase = step
        log(step)
    }

    /** 首帧到了：停探针，并打一行"这次起播里主线程最坏卡了多久"。重复调用无效。 */
    fun firstFrame() {
        if (origin == 0L) return
        phase = "首帧"
        log("首帧")
        stop()
        val worst = worstStallMs
        WbLog.warn(
            TAG,
            "起播期间主线程最大阻塞=" + worst + "ms" +
                (if (worstStallPhase.isBlank()) "" else "（阶段=" + worstStallPhase + "）") +
                "，点击→首帧=" + elapsed() + "ms",
        )
        origin = 0L
    }

    /** 页面销毁时确保探针不再占主线程。 */
    fun stop() {
        probing = false
        main.removeCallbacks(probe)
    }

    private fun log(step: String) {
        WbLog.warn(TAG, "起播阶段=" + step + " 距点击=" + elapsed() + "ms 线程=" + Thread.currentThread().name)
    }

    private fun elapsed(): Long = if (origin == 0L) 0L else SystemClock.elapsedRealtime() - origin
}
