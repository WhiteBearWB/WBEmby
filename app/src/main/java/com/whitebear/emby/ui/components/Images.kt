package com.whitebear.emby.ui.components

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.ui.nav.NavImageGate
import com.whitebear.emby.ui.nav.NavTransitionState
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.ui.theme.WbColor
import androidx.compose.ui.unit.dp

/**
 * 图片地址统一入口，始终走数据层。
 * 优先用 [com.whitebear.emby.core.data.EmbyRepository.imageUrlFor]：tag 为空也出图，
 * 且 Episode 会回退到所属剧集的图；仍拿不到才退回老的按 id 拼法。
 */
fun wbImageUrl(item: ItemDto, imageType: String, maxWidth: Int, tag: String? = null): String? {
    if (item.id.isBlank()) return null
    val fromItem = runCatching {
        ServiceLocator.repository.imageUrlFor(item, imageType, maxWidth, null)
    }.getOrNull()
    if (!fromItem.isNullOrBlank()) return fromItem
    return runCatching {
        ServiceLocator.repository.imageUrl(item.id, imageType, tag, maxWidth, null)
    }.getOrNull()
}

/**
 * 海报/背景图。解码尺寸限制在 targetWidth x targetHeight，避免整图解码拖慢滚动。
 * [fallbackUrl] 用于"图片地址 404"兜底（例如条目没有 backdrop 时退回主图）。
 *
 * **过渡窗口内不发新请求**：读 [NavTransitionState.active]（它一翻回 false 就会把这些图重新组合
 * 一遍，请求届时才真正发出）。判定标准是"这张图在本进程里上过屏没有"（[NavImageGate]）：
 * 上过屏的图在 Coil 内存缓存里，重新组合只是一次内存命中（不走网络、不解码），照常显示；
 * 没上过屏的图才是真成本，窗口里只画占位。这也是"目的地首帧"那 600ms 里最粗的一笔。
 */
@Composable
fun WbAsyncImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    targetWidth: Int = 360,
    targetHeight: Int = 540,
    placeholderText: String? = null,
    fallbackUrl: String? = null,
) {
    var useFallback by remember(url, fallbackUrl) { mutableStateOf(false) }
    val effective = if (useFallback) fallbackUrl else url
    if (effective.isNullOrBlank()) {
        ImagePlaceholder(placeholderText, modifier)
        return
    }
    if (NavTransitionState.active && !NavImageGate.hasShown(effective)) {
        ImagePlaceholder(placeholderText, modifier)
        return
    }
    val context = LocalContext.current
    val owner = LocalComposeWorkOwner.current
    val request = remember(effective, targetWidth, targetHeight, context) {
        // 取证：真正新建了一个 ImageRequest（解码尺寸已经被 targetWidth/targetHeight 夹住，
        // 不会按原始大图请求）。这个块只在 url/尺寸变化时执行，命中 Coil 内存缓存时不会重复触发。
        ComposeWorkTrace.imageRequested(owner, SystemClock.uptimeMillis())
        buildImageRequest(context, effective, targetWidth, targetHeight)
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier,
        onState = { state ->
            when {
                // 上过屏就登记：下次过渡窗口里它属于"已缓存，可显示"。
                state is AsyncImagePainter.State.Success -> {
                    NavImageGate.markShown(effective)
                    ComposeWorkTrace.imageShown(owner, SystemClock.uptimeMillis())
                }
                state is AsyncImagePainter.State.Error && !useFallback && !fallbackUrl.isNullOrBlank() -> {
                    useFallback = true
                }
            }
        },
    )
}

/**
 * 请求尺寸限制在 [width] x [height]（整图解码会拖慢滚动），内存缓存**显式**打开。
 *
 * 显式打开是为了让"返回上一页不重新解码"变成一条写下来的约定而不是 Coil 的默认值：从媒体库退回
 * 主页时，每一张海报都会重新组合出一个新的 ImageRequest，唯一让它不重新走网络/解码的就是内存缓存
 * （[com.whitebear.emby.core.net.ImageCacheConfig] 给到 25% 内存）。缓存命中时 Coil 直接回同步结果，
 * 不会有 drawable 交叉淡入，所以这里不需要（也不应该）再开 crossfade——过渡期间多一层透明度动画
 * 只会让每张海报都重画。
 */
private fun buildImageRequest(context: Context, url: String, width: Int, height: Int): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(width, height)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .build()

/** 无图占位：底色 + 低透明度剧照图标，不用单个汉字撑满整块（会被误认成渲染错误）。 */
@Composable
private fun ImagePlaceholder(text: String?, modifier: Modifier) {
    Box(
        modifier.background(WbColor.Surface2),
        contentAlignment = Alignment.Center,
    ) {
        PlayGlyph(WbColor.TextTertiary.copy(alpha = 0.35f), Modifier.size(26.dp))
    }
}
