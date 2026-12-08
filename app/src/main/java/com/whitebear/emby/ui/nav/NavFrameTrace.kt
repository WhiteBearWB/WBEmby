package com.whitebear.emby.ui.nav

import android.util.Log
import android.view.Choreographer

/**
 * 导航过渡的帧级取证：**只在一次过渡期间**打开，时间窗一到自己关掉并打一行汇总。
 *
 * 为什么挂在 Choreographer 上：这里要的是"应用这一侧到底有没有在 16.7ms 内交出一帧"，所以直接读
 * 每一帧的 [Choreographer.FrameCallback] 时间戳，而不是被合成/上屏时钟揉过的统计。窗内只做
 * "记一个差值"，不分配对象、不打日志，不会自己制造掉帧。
 *
 * 生命周期：调用方（[AppNav]）在目的地真的变了的那一刻 [start]，窗长 = **整段**过渡时长 + 一帧尾巴；窗一到
 * [finish] 自动打日志并解绑回调。同一次过渡重复 [start] 会先把上一次收尾，不会并发两个窗。
 *
 * 全部只在主线程使用（`Choreographer.getInstance()` 要求当前线程有 Looper，调用点是 LaunchedEffect）。
 */
internal object NavFrameTrace {
    private const val TAG = "WBEmby"

    /** 窗尾：过渡最后一段时间之外再多看一帧，让"落地那一帧"的耗时也算进 [NavFrameScan.longestMs]。 */
    private const val TAIL_MS = 50L

    private var scan = NavFrameScan()
    private var label = ""
    private var running = false
    private var startNs = 0L
    private var lastFrameNs = 0L
    private var windowNs = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            // 第一帧只作为"上一帧"的基准：它自己前面的那段空档是过渡开始前的静止时间，不算掉帧。
            if (lastFrameNs != 0L) scan.record((frameTimeNanos - lastFrameNs) / 1_000_000.0)
            lastFrameNs = frameTimeNanos
            if (frameTimeNanos - startNs >= windowNs) {
                finish()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    /** @param label 形如 `pop=library→home`；@param transitionMs **整段**过渡时长（退出段 + 进入段，见 [com.whitebear.emby.ui.components.WbMotion.pageMillis] / [NavTransitionState.transitionMs]）。 */
    fun start(label: String, transitionMs: Int) {
        if (running) finish()
        this.label = label
        scan = NavFrameScan()
        windowNs = (transitionMs + TAIL_MS) * 1_000_000L
        startNs = System.nanoTime()
        lastFrameNs = 0L
        running = true
        val choreographer = Choreographer.getInstance()
        choreographer.removeFrameCallback(callback)
        choreographer.postFrameCallback(callback)
    }

    /** 提前收尾（过渡被打断、或 uiAnimations 被关掉时）。没在跑就什么都不做。 */
    fun finish() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        Log.i(TAG, scan.summary(label))
    }
}
