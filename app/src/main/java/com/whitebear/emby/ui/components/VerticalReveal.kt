package com.whitebear.emby.ui.components

import java.util.Locale

/**
 * 纵向"把某一项带进视口"的距离（px）。
 *
 * 契约（用户反馈：4K 屏上详情页横向换按钮会让画面上下滑）：
 *  - **已完整可见 → 恒返回 0**。调用点据此一个滚动命令都不发，横向移动因此不可能改变纵向位置。
 *  - 不可见时只走**最小必要量**（带符号：负 = 往上滚，正 = 往下滚），不做"锚点式"整块跳转。
 *  - 输入全是滚动容器自己的**像素**量（[androidx.compose.foundation.lazy.LazyListLayoutInfo]
 *    的 offset / size / viewportStartOffset / viewportEndOffset），调用点不做任何 dp 换算：
 *    4K 屏与 1080P 屏同为 320dpi（密度 2.0），px 与 dp 的比值完全一样，量纲只要混用就会在
 *    两台设备上同时犯同一个错 —— 所以本函数只认 px，判据里也不出现 dp。
 *
 * [padPx] 是两侧预留（px，>= 0）：只在真的要滚动时把目标往里收，不改变"已可见 → 0"这条。
 * 目标项比可视区间还高时退化成"对齐上缘"（与系统 BringIntoViewSpec 的默认行为一致）：
 * 居中会让每一帧的目标位置都不一样，连续按键就会来回拉。
 */
internal fun verticalRevealDelta(
    offset: Float,
    size: Float,
    viewportStart: Float,
    viewportEnd: Float,
    padPx: Float = 0f,
): Float {
    val pad = padPx.coerceAtLeast(0f)
    val paddedStart = viewportStart + pad
    val paddedEnd = viewportEnd - pad
    // 预留把可视区间挤没了（极窄视口 / 超大预留）：退回不带预留的原始区间，绝不产生位移。
    val rangeStart = if (paddedEnd > paddedStart) paddedStart else viewportStart
    val rangeEnd = if (paddedEnd > paddedStart) paddedEnd else viewportEnd
    val itemStart = offset
    val itemEnd = offset + size
    return when {
        // 比可视区间还高：只保证上缘露出来，不做"整块塞进去"（那会滚过头）。
        size > rangeEnd - rangeStart ->
            if (itemStart < rangeStart) itemStart - rangeStart else 0f
        itemStart < rangeStart -> itemStart - rangeStart
        itemEnd > rangeEnd -> itemEnd - rangeEnd
        else -> 0f
    }
}

/** 判据的人类可读描述（进日志）：把 px 数字原样抄出来，一眼能看出有没有拿 dp 当 px。 */
internal fun verticalRevealJudge(
    composed: Boolean,
    offset: Float,
    size: Float,
    viewportStart: Float,
    viewportEnd: Float,
    deltaPx: Float?,
): String {
    if (!composed || deltaPx == null) return "目标项未组合(必然不可见)→按索引贴合"
    val range = pxText(offset) + ".." + pxText(offset + size) +
        " 视口" + pxText(viewportStart) + ".." + pxText(viewportEnd)
    return when {
        deltaPx == 0f -> "已完整可见→0 [$range]"
        deltaPx < 0f -> "上缘被裁→" + pxText(deltaPx) + "px [" + range + "]"
        else -> "下缘被裁→+" + pxText(deltaPx) + "px [" + range + "]"
    }
}

/**
 * 详情页每帧焦点变化打的一行（tag = `Detail`）：
 *
 * ```
 * 详情页焦点：target=播放选项 视口dp=1920x1080(px=3840x2160) 密度=2.0
 *   scrollY(px)=0(0.0dp) 目标scrollY(px)=0(0.0dp) 判据=同一行内横向移动→不参与纵向贴合 是否发生滚动=false
 * ```
 *
 * 视口与 scrollY 都同时给 dp 与 px：4K 屏上 dp : px 恒为 1 : 密度（2.0），只要日志里这个比值
 * 突然不成立，就是某处把 dp 当成了 px（或反之）。`scrollY=-1` 表示目标项未组合、位置未知。
 */
internal fun detailFocusLogLine(
    target: String,
    viewportDpWidth: Int,
    viewportDpHeight: Int,
    viewportPxWidth: Int,
    viewportPxHeight: Int,
    density: Float,
    scrollYPx: Float,
    targetScrollYPx: Float,
    judge: String,
    scrolled: Boolean,
): String {
    val scroll = if (scrollYPx < 0f) "-1(未知)" else pxText(scrollYPx) + "(" + dpText(scrollYPx, density) + "dp)"
    val targetScroll =
        if (targetScrollYPx < 0f) "-1(未知)" else pxText(targetScrollYPx) + "(" + dpText(targetScrollYPx, density) + "dp)"
    return "详情页焦点：target=" + target +
        " 视口dp=" + viewportDpWidth + "x" + viewportDpHeight +
        "(px=" + viewportPxWidth + "x" + viewportPxHeight + ")" +
        " 密度=" + String.format(Locale.US, "%.2f", density) +
        " scrollY(px)=" + scroll +
        " 目标scrollY(px)=" + targetScroll +
        " 判据=" + judge +
        " 是否发生滚动=" + scrolled
}

private fun pxText(value: Float): String = String.format(Locale.US, "%.0f", value)

private fun dpText(px: Float, density: Float): String =
    if (density <= 0f) "?" else String.format(Locale.US, "%.1f", px / density)
