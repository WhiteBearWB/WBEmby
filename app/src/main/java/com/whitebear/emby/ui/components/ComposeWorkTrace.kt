package com.whitebear.emby.ui.components

import androidx.compose.runtime.compositionLocalOf

/**
 * "这一坨组合是哪一个页面在算"的标记：由页面（首页 / 媒体库页）用 [androidx.compose.runtime.CompositionLocalProvider]
 * 提供给自己的内容，行容器与图片容器把它原样带进计数器。
 *
 * 为什么要这个标记：过渡期间**两个页面同时在组合**（退出页还没被移除）。没有标记时，媒体库页开的
 * 取证窗口会把首页正在重组出来的行/图片请求一起算进去，那一行日志就是假的。计数器现在只认
 * "窗口属于谁、请求也来自谁"的那部分。
 */
val LocalComposeWorkOwner = compositionLocalOf { "" }

/**
 * 一次"页面落地"期间的工作量计数器：组合出了几行、几个卡片条目、发起了几个图片请求，外加三个
 * 时间锚点（首次图片请求 / 首张图片上屏），用来把"组合 / 布局绘制 / 图片"这三段分开。
 *
 * 为什么是全局可变计数：这些量只能在**真正的组合过程中**数（LazyRow / LazyColumn 的 item
 * lambda 里），而组合过程不接受额外的参数注入；计数本身是几个 Int 自增，不分配、不加锁，
 * 不会反过来制造掉帧。
 *
 * 生命周期由页面掌控：落地那一帧开始时 [reset]（开窗并记下起点），首帧之后 [stop]（关窗，读数
 * 仍保留供汇总行使用）。同一时刻只有一个窗口，窗口用 owner 字符串分辨"谁的工作量"。
 */
object ComposeWorkTrace {
    var rows: Int = 0
        private set
    var items: Int = 0
        private set
    var images: Int = 0
        private set

    /** 窗口内第一次构造 ImageRequest 的时刻（相对窗口起点，毫秒；-1 = 没发生）。 */
    var firstRequestMs: Long = -1L
        private set

    /** 窗口内第一张图真正画上屏的时刻（相对窗口起点，毫秒；-1 = 没发生）。 */
    var firstShownMs: Long = -1L
        private set

    private var collecting = false
    private var windowOwner: String = ""
    private var startedAtMs: Long = 0L

    /** 开窗：清零、记下起点与"这一窗算谁的"。 */
    fun reset(owner: String, nowMs: Long) {
        windowOwner = owner
        startedAtMs = nowMs
        rows = 0
        items = 0
        images = 0
        firstRequestMs = -1L
        firstShownMs = -1L
        collecting = true
    }

    /** 关窗：之后的自增不再计数（读数仍然保留，供汇总行使用）。 */
    fun stop() {
        collecting = false
    }

    fun rowComposed(tag: String) {
        if (collecting && tag == windowOwner) rows++
    }

    fun itemComposed(tag: String) {
        if (collecting && tag == windowOwner) items++
    }

    fun imageRequested(tag: String, nowMs: Long) {
        if (!collecting || tag != windowOwner) return
        images++
        if (firstRequestMs < 0L) firstRequestMs = relative(nowMs)
    }

    fun imageShown(tag: String, nowMs: Long) {
        if (!collecting || tag != windowOwner) return
        if (firstShownMs < 0L) firstShownMs = relative(nowMs)
    }

    /** 相对窗口起点的毫秒数；窗口起点不明时给 -1（不编数字）。 */
    private fun relative(nowMs: Long): Long =
        if (startedAtMs <= 0L) -1L else nowMs - startedAtMs
}
