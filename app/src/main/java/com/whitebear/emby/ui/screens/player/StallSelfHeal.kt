package com.whitebear.emby.ui.screens.player

/**
 * 引擎兜底的闸门：**只在解码侧失败时换一次引擎**，并且必须带熔断。
 *
 * 为什么没有"卡顿时换引擎"：参考实现（ChaiChaiEmby）只在**解析/解码失败**时临时尝试另一个内核，
 * 从不在丢帧率上做自动切换（其源码里没有任何 dropped-frames 驱动的引擎切换，只有用户手动
 * 「临时切换播放内核」）。按用户要求对齐这个口径 —— 卡顿只做诊断（`播放卡顿：`/`卡顿结论：` 日志），
 * 不再自动换引擎。
 *
 * 触发方只有两条，都来自解码侧：
 *  - ExoPlayer `DecoderInitializationException`（解码器建不起来）；
 *  - 首帧超时 / 丢帧率 > 20% 且缓冲充足（见 [HardwareDecodeFallback]）。
 *
 * 熔断是三层，缺一层就会变成"两个引擎来回跳"：
 *  1. **每场最多 [MAX_ATTEMPTS] 次**（默认 1 次）；
 *  2. **失败即熔断**：[onSwitchFailed] 把闸门永久关掉，本场不再试；
 *  3. 换引擎失败时上层必须**恢复原引擎**（引擎切换代码本身做的就是这件事）。
 */
internal class StallSelfHeal(
    private val maxAttempts: Int = MAX_ATTEMPTS,
) {

    /** 已经尝试过几次切换。 */
    var attempts: Int = 0
        private set

    /** 熔断：切换失败过，本场不再尝试。 */
    var tripped: Boolean = false
        private set

    /** 本场是否还允许尝试（日志/诊断用）。 */
    val available: Boolean
        get() = !tripped && attempts < maxAttempts

    /**
     * 立即判定（解码器建不起来 / 首帧超时 / 丢帧率 > 20% 且缓冲充足这一族）：不要求连续采样，
     * 只尊重本场的额度与熔断。
     *
     * @return true = 现在就切一次；返回 true 的这一刻 [attempts] 已经 +1。
     */
    fun shouldAttemptImmediately(): Boolean {
        if (!available) return false
        attempts++
        return true
    }

    /** 切换成功：那个引擎接管了播放（尝试次数不再回退，本场仍然最多一次）。 */
    fun onSwitchSucceeded() {
        tripped = false
    }

    /** 切换失败：熔断，本场不再尝试（上层负责把原引擎恢复回来）。 */
    fun onSwitchFailed() {
        tripped = true
    }

    /** 新的一场播放：次数与熔断归零。 */
    fun reset() {
        attempts = 0
        tripped = false
    }

    /** 诊断面板/日志里的状态一行：`已用 0/1 熔断=否`。 */
    fun statusText(): String =
        "已用 " + attempts + "/" + maxAttempts + " 熔断=" + (if (tripped) "是" else "否")

    /** 固定格式的失败行：切换失败 → 恢复原引擎=…，本场不再尝试（熔断）。 */
    fun failureLine(restoredEngine: String, reason: String): String = PREFIX + "切换失败（" +
        (reason.ifBlank { "新引擎没接管" }) + "）→ 恢复原引擎=" + restoredEngine +
        "，本场不再尝试（熔断，" + statusText() + "）"

    companion object {

        /** 日志前缀。 */
        const val PREFIX = "引擎兜底："

        /** 每场最多切换次数（一次）。 */
        const val MAX_ATTEMPTS = 1
    }
}
