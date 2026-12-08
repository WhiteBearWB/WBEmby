package com.whitebear.emby.ui.screens.servers

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/** 二维码边长占屏高的比例：电视上够远距离对焦，又给左栏文字留出足够高度。 */
private const val QR_SIDE_FRACTION = 0.52f

/**
 * 右栏宽度里留给码的余量：码边长取「栏宽 - 32dp」与「屏高 52%」的较小值，
 * 两栏因此都不会被对方挤到贴边。
 */
private val QR_COLUMN_GUTTER = 32.dp

/** 码与说明文字之间的间距。 */
private val QR_CAPTION_GAP = 10.dp

/** 空态的圆角。码本身不裁圆角：圆角会啃掉自带的静区，露出深色页底色。 */
private val QR_PLACEHOLDER_CORNER: Shape = RoundedCornerShape(8.dp)

/**
 * TV 端展示给手机的二维码：内容由调用方给（现在是一条"手机可访问的本机添加页"地址）。
 *
 * TV 没有摄像头，所以这里只出码。没有内容可出时（还没绑上端口、或这台电视没连局域网）
 * 不画一张扫不出东西的空码，而是显示 [emptyHint] 说明原因——占位块与码同尺寸，布局不会跳。
 *
 * 码外面**没有**白卡：白边只由码内部那 4 个模块的静区提供（见 [encodeQr] 的 MARGIN），
 * 深色页底色因此永远贴不到模块边缘。
 */
@Composable
fun ServerQrPanel(
    content: String?,
    modifier: Modifier = Modifier,
    caption: String = "手机扫码后，在打开的网页里填写服务器地址、账号和密码",
    emptyHint: String = "正在准备扫码地址…",
) {
    // 边长 = min(屏高 52%, 栏宽 - 32dp)。用 BoxWithConstraints 读栏宽而不是把数字写死在调用点：
    // 两栏比例以后再动，码自己跟着缩，不会溢出。
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val byHeight = (LocalConfiguration.current.screenHeightDp * QR_SIDE_FRACTION).dp
        // maxWidth 在无界约束（例如外面套一层可滚动容器）时是 Infinity：那就只用屏高那一档。
        val byWidth = if (maxWidth.value.isFinite()) (maxWidth - QR_COLUMN_GUTTER).coerceAtLeast(0.dp) else byHeight
        val side = minOf(byHeight, byWidth)
        val sidePx = with(LocalDensity.current) { side.roundToPx() }
        // 只在内容或目标像素尺寸变化时重算位图；位图按最终像素尺寸生成，1:1 显示不会再被缩放糊掉。
        val bitmap = remember(content, sidePx) {
            content?.takeIf { it.isNotBlank() && sidePx > 0 }?.let { encodeQr(it, sidePx) }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(side),
                    contentScale = ContentScale.Fit,
                )
                Spacer(Modifier.height(QR_CAPTION_GAP))
                Text(
                    text = caption,
                    style = WbType.BodySmall,
                    color = WbColor.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = side),
                )
            } else {
                Box(
                    Modifier
                        .size(side)
                        .clip(QR_PLACEHOLDER_CORNER)
                        .background(WbColor.Surface2)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = emptyHint,
                        style = WbType.BodySmall,
                        color = WbColor.TextTertiary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * 纠错级别 M（约 15% 冗余）：手机离得远、屏幕有反光时仍能读出，同时不让码变得过密。
 *
 * MARGIN = 4 是码内静区（扫码器定位三个角点要它）。**现在它是码唯一的白边**：外圈那 12dp
 * 白卡已经去掉，所以这 4 个模块必须保留。ZXing 在码本身比目标像素小时会把静区补得更宽
 * （1080p 上 562px 的码：一模块约 11~13px、静区 50px 以上），深色页底色贴不到模块边缘。
 */
private fun encodeQr(content: String, sizePx: Int): Bitmap? {
    val matrix = runCatching {
        QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 4,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull() ?: return null

    val width = matrix.width
    val height = matrix.height
    val white = 0xFFFFFFFF.toInt()
    val black = 0xFF000000.toInt()
    val pixels = IntArray(width * height) { white }
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) if (matrix.get(x, y)) pixels[row + x] = black
    }
    return runCatching { Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
}
