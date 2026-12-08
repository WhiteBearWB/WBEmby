package com.whitebear.emby.ui.screens.player

/**
 * ExoPlayer 缓冲的**字节**红线（纯算术，不 import 任何 Android 类，单测可直接钉住）。
 *
 * media3 1.11.1 的 `DefaultLoadControl` 默认字节上限是 muxed 144MB / video 131MB。我们这个进程里
 * 同时还挂着 libmpv + libass，armeabi-v7a 是 32 位 —— 默认值等于把 OOM 的概率写在配置里。
 * 时间窗口（min/max buffer）由 PlayerViewModel 那边决定，这里只管"最多允许多少字节"。
 *
 * 取值只分两档：低内存设备 64MB，其余 128MB。两个常量分开写，方便以后单独调其中一档。
 */
internal object ExoBufferBudget {

    /** `ActivityManager.isLowRamDevice` 为 true 时的字节上限。 */
    const val LOW_RAM_LIMIT_MB = 64

    /** 其余设备（含 TV 盒子）的字节上限。 */
    const val DEFAULT_LIMIT_MB = 128

    /** 字节上限（[DefaultLoadControl.Builder.setTargetBufferBytes] 吃的是字节，不是 MB）。 */
    fun bufferBytesFor(lowRam: Boolean): Int =
        (if (lowRam) LOW_RAM_LIMIT_MB else DEFAULT_LIMIT_MB) * 1024 * 1024

    fun mbOf(bytes: Int): Int = bytes / (1024 * 1024)

    /**
     * 并进既有缓冲参数日志行的那一段：`字节上限=128MB 低内存=否`。
     *
     * 时间窗口那几项一个都没动，所以字节上限必须和它们出现在**同一行**里 —— 调缓冲时看到的
     * 应该是这一整套参数，而不是分散在两条日志里各说一半。
     */
    fun logSuffix(bytes: Int, lowRam: Boolean): String =
        "字节上限=" + mbOf(bytes) + "MB 低内存=" + (if (lowRam) "是" else "否")
}
