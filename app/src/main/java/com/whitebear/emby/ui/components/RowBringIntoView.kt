package com.whitebear.emby.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.whitebear.emby.ui.theme.WbDimens

/**
 * 焦点卡片"贴边留白"的 bring-into-view 规范：焦点项与前后缘之间至少留 [padPx]。
 *
 * 系统默认规范只把焦点项**最小限度**塞进可视区（横向 LazyRow 的自动滚动同样来自
 * `ContentInViewNode`），所以一行滚到中间位置时，拿到焦点的卡片会停在 offset=0
 * （左贴边）或 offset+size=containerSize（右贴边）。这里把"刚好贴边"改成"至少留出
 * [padPx]"，返回 0 表示当前位置已经舒服、不要滚（否则每条焦点事件都会滚一次）。
 *
 * [BringIntoViewSpec] 的 offset / size / containerSize 都是**单轴**像素量，
 * 所以横向 LazyRow 与纵向 LazyGrid 共用同一份实现。
 */
internal class RowBringIntoViewSpec(private val padPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
        // 起点离前缘太近：往回收（负值 = 反方向滚）。
        offset < padPx -> offset - padPx
        // 终点离后缘太近：往前推。
        offset + size > containerSize - padPx -> (offset + size) - (containerSize - padPx)
        // 两边都够宽：不动。
        else -> 0f
    }
}

/**
 * 给一行/一个网格提供"贴边留白"规范。
 *
 * [pad] 默认取行内容内边 [WbDimens.ScreenPadH]（56dp），与 LazyRow / LazyGrid 的
 * contentPadding 同值：首/末项停在 contentPadding 上时差值为 0，不会再多滚一次。
 */
@Composable
internal fun rememberRowBringIntoViewSpec(pad: Dp = WbDimens.ScreenPadH): BringIntoViewSpec {
    // roundToPx 与 LazyList/LazyGrid 内部把 contentPadding 转 px 的方式一致，
    // 免得 0.4px 的差值让首/末项也被判成"贴边"。
    val padPx = with(LocalDensity.current) { pad.roundToPx().toFloat() }
    return remember(padPx) { RowBringIntoViewSpec(padPx) }
}

/**
 * 把 [rememberRowBringIntoViewSpec] 提供给 [content]——**只包滚动容器本身**。
 *
 * 只包横向容器：纵向滚动层（首页的 `Column + verticalScroll`、详情页的 LazyColumn）必须保留
 * 系统默认规范，否则焦点被推出视口时整页不会跟着滚。
 *
 * [LocalBringIntoViewSpec] 在当前 Compose 版本仍是 `@ExperimentalFoundationApi`，
 * 所以 opt-in 收敛在这一个地方，行/网格的调用点不用各写一遍。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ProvideRowBringIntoViewSpec(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides rememberRowBringIntoViewSpec(),
    ) {
        content()
    }
}
