package com.whitebear.emby.ui.nav

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.whitebear.emby.R
import com.whitebear.emby.ui.theme.WbColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 全站背景（`app_bg_blur` + 竖直渐变 scrim）的一个**预合成、降采样、后台解码**版本。
 *
 * 改前：`painterResource(R.drawable.app_bg_blur)` 在组合里同步解码一张 1920×1278 的 JPEG（ARGB_8888
 * ≈ 9.8MB），第一帧绘制时才做纹理上传，之后每一帧再各做一次"图像混合 + 渐变混合"两遍满屏填充。
 * 真机取证对得上这笔账：组合 130ms、首帧 742ms，中间那 600ms 的大头就是"首帧一次性把大图搬上 GPU"。
 *
 * 现在拆成三件互不相关的事：
 *
 *  1. **后台解码**：`Dispatchers.Default` 上 `decodeResource(inSampleSize = 2)` → 960×639（≈2.4MB，
 *     32 位进程的堆上省下 7MB 以上），主线程一帧都不占。解码完成前画纯色 [WbColor.Bg]——
 *     一两次深色帧换掉一次几百毫秒的卡顿，这是明确的取舍；
 *  2. **预合成 scrim**：把竖直渐变直接画进同一张位图。于是"照片 + 渐变"从**每帧两遍满屏混合**
 *     变成**每帧一遍不透明拷贝**（源图已经不透，硬件可以直接 blit，不需要 blend）；
 *  3. **静态层**：这层不参与任何过渡（[AppNav] 把它画在 NavHost 的兄弟位置，不在 NavHost 内容里），
 *     过渡期间它既不会被重组、也没有 alpha 通道，只有上面那一次拷贝。
 *
 * 渐变三个色标与改前的 `Brush.verticalGradient(0 → 0xD907090C, 0.35 → 0x9907090C, 1 → 0xC707090C)`
 * 逐字节一致，视觉不变量：文字对比度、右侧清晰区的压暗都保持原样。
 */
private const val BackdropSample = 2

/** scrim 的三个色标（ARGB，与改前那条 verticalGradient 完全相同）。 */
private val ScrimColors = intArrayOf(0xD907090C.toInt(), 0x9907090C.toInt(), 0xC707090C.toInt())

/** scrim 的三个位置。 */
private val ScrimStops = floatArrayOf(0f, 0.35f, 1f)

/**
 * 取（并在后台烘好）全站背景。第一次返回 null（还要解码），之后返回烘好的位图。
 *
 * 只在 [AppNav] 一处调用：背景是**全站唯一**的一张，页面切换不应该各自再解码一次。
 */
@Composable
fun rememberAppBackdrop(): ImageBitmap? {
    val appContext = LocalContext.current.applicationContext
    var backdrop by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(appContext) {
        val baked = withContext(Dispatchers.Default) {
            runCatching { bakeAppBackdrop(appContext) }.getOrNull()
        }
        if (baked != null) backdrop = baked
    }
    return backdrop
}

/** 铺这一层：位图就位后是一次不透明拷贝，没就位（首帧）就用底色兜住，绝不闪白。 */
fun Modifier.appBackdropLayer(backdrop: ImageBitmap?): Modifier = drawBehind {
    val image = backdrop
    if (image == null) {
        drawRect(WbColor.Bg)
        return@drawBehind
    }
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(
            size.width.roundToInt().coerceAtLeast(1),
            size.height.roundToInt().coerceAtLeast(1),
        ),
        // 图已经被降采样过一次（本来就是一张模糊图），这里再线性采样一次不会有可见差别，
        // 但省掉 mipmap 的取样成本。
        filterQuality = FilterQuality.Low,
    )
}

/** 解码 + 把 scrim 烘进同一张位图。纯后台函数：不碰 Compose，不做线程切换。 */
private fun bakeAppBackdrop(context: android.content.Context): ImageBitmap? {
    val options = BitmapFactory.Options().apply {
        inSampleSize = BackdropSample
        inPreferredConfig = Bitmap.Config.ARGB_8888
        // inMutable 让 decodeResource 直接给一张可写的位图，省掉一次全图 copy。
        inMutable = true
    }
    val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.app_bg_blur, options)
        ?: return null
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            bitmap.height.toFloat(),
            ScrimColors,
            ScrimStops,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), paint)
    return bitmap.asImageBitmap()
}
