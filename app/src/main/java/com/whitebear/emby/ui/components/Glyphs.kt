package com.whitebear.emby.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

/** 手绘矢量图标：不引入 material-icons 依赖，尺寸完全由调用方 Modifier 决定。 */
@Composable
fun SearchGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(
            color = tint,
            radius = w * 0.29f,
            center = Offset(w * 0.42f, h * 0.42f),
            style = Stroke(width = w * 0.11f),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.64f, h * 0.64f),
            end = Offset(w * 0.86f, h * 0.86f),
            strokeWidth = w * 0.11f,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
fun SettingsGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val lines = listOf(h * 0.24f, h * 0.5f, h * 0.76f)
        val knobs = listOf(w * 0.66f, w * 0.36f, w * 0.58f)
        for (y in lines) {
            drawLine(tint, Offset(w * 0.10f, y), Offset(w * 0.90f, y), strokeWidth = w * 0.085f, cap = StrokeCap.Round)
        }
        for (i in 0..2) {
            drawCircle(tint, radius = w * 0.115f, center = Offset(knobs[i], lines[i]))
            drawCircle(Color(0xFF07090C), radius = w * 0.045f, center = Offset(knobs[i], lines[i]))
        }
    }
}

@Composable
fun AlertGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(tint, radius = w * 0.46f, center = Offset(w / 2f, h / 2f), style = Stroke(width = w * 0.09f))
        drawLine(tint, Offset(w * 0.5f, h * 0.28f), Offset(w * 0.5f, h * 0.56f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.5f, h * 0.71f))
    }
}

@Composable
fun InfoGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(tint, radius = w * 0.46f, center = Offset(w / 2f, h / 2f), style = Stroke(width = w * 0.09f))
        drawLine(tint, Offset(w * 0.5f, h * 0.44f), Offset(w * 0.5f, h * 0.72f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.5f, h * 0.29f))
    }
}

@Composable
fun PlayGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.16f, h * 0.08f)
            lineTo(w * 0.88f, h * 0.5f)
            lineTo(w * 0.16f, h * 0.92f)
            close()
        }
        drawPath(path, tint)
    }
}

/** 暂停（两根圆角竖条），与 [PlayGlyph] 配对做播放状态指示。 */
@Composable
fun PauseGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val barWidth = w * 0.2f
        val radius = androidx.compose.ui.geometry.CornerRadius(barWidth * 0.35f)
        for (x in listOf(w * 0.24f, w * 0.56f)) {
            drawRoundRect(
                color = tint,
                topLeft = Offset(x, h * 0.12f),
                size = androidx.compose.ui.geometry.Size(barWidth, h * 0.76f),
                cornerRadius = radius,
            )
        }
    }
}

/** 快进（两个右向三角），进度调整时画面右侧的大图案。 */
@Composable
fun FastForwardGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (start in listOf(0.06f, 0.52f)) {
            val path = Path().apply {
                moveTo(w * start, h * 0.14f)
                lineTo(w * (start + 0.42f), h * 0.5f)
                lineTo(w * start, h * 0.86f)
                close()
            }
            drawPath(path, tint)
        }
    }
}

/** 快退（两个左向三角），与 [FastForwardGlyph] 镜像。 */
@Composable
fun FastRewindGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (start in listOf(0.94f, 0.48f)) {
            val path = Path().apply {
                moveTo(w * start, h * 0.14f)
                lineTo(w * (start - 0.42f), h * 0.5f)
                lineTo(w * start, h * 0.86f)
                close()
            }
            drawPath(path, tint)
        }
    }
}

/** 收藏（心形）。 */
@Composable
fun HeartGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.9f)
            cubicTo(w * 0.1f, h * 0.62f, w * 0.04f, h * 0.34f, w * 0.24f, h * 0.19f)
            cubicTo(w * 0.38f, h * 0.08f, w * 0.47f, h * 0.15f, w * 0.5f, h * 0.26f)
            cubicTo(w * 0.53f, h * 0.15f, w * 0.62f, h * 0.08f, w * 0.76f, h * 0.19f)
            cubicTo(w * 0.96f, h * 0.34f, w * 0.9f, h * 0.62f, w * 0.5f, h * 0.9f)
            close()
        }
        drawPath(path, tint)
    }
}

/** 已看角标（对勾）。 */
@Composable
fun CheckGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.16f
        drawLine(tint, Offset(w * 0.16f, h * 0.54f), Offset(w * 0.42f, h * 0.78f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.42f, h * 0.78f), Offset(w * 0.86f, h * 0.24f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** 电影（胶片框）。 */
@Composable
fun FilmGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.1f, h * 0.2f),
            size = androidx.compose.ui.geometry.Size(w * 0.8f, h * 0.6f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.1f),
            style = Stroke(width = w * 0.09f),
        )
        for (i in 0..2) {
            val x = w * (0.28f + 0.22f * i)
            drawCircle(tint, radius = w * 0.045f, center = Offset(x, h * 0.2f))
            drawCircle(tint, radius = w * 0.045f, center = Offset(x, h * 0.8f))
        }
        drawLine(tint, Offset(w * 0.5f, h * 0.36f), Offset(w * 0.5f, h * 0.64f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

/** 剧集（电视屏幕）。 */
@Composable
fun TvGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.1f, h * 0.22f),
            size = androidx.compose.ui.geometry.Size(w * 0.8f, h * 0.56f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.1f),
            style = Stroke(width = w * 0.09f),
        )
        drawLine(tint, Offset(w * 0.34f, h * 0.94f), Offset(w * 0.66f, h * 0.94f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.5f, h * 0.78f), Offset(w * 0.5f, h * 0.94f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

/** 音乐（音符）。 */
@Composable
fun MusicGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.3f, h * 0.76f))
        drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.74f, h * 0.68f))
        drawLine(tint, Offset(w * 0.42f, h * 0.76f), Offset(w * 0.42f, h * 0.2f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.86f, h * 0.68f), Offset(w * 0.86f, h * 0.14f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.42f, h * 0.2f), Offset(w * 0.86f, h * 0.14f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

/** 合集（叠放的方盒）。 */
@Composable
fun BoxGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.26f, h * 0.1f),
            size = androidx.compose.ui.geometry.Size(w * 0.62f, h * 0.62f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.09f),
            style = Stroke(width = w * 0.085f),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.1f, h * 0.28f),
            size = androidx.compose.ui.geometry.Size(w * 0.62f, h * 0.62f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.09f),
            style = Stroke(width = w * 0.085f),
        )
    }
}

/** 媒体库（九宫格）。 */
@Composable
fun LibraryGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cell = w * 0.34f
        val gap = w * 0.12f
        for (row in 0..1) {
            for (col in 0..1) {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.08f + col * (cell + gap), h * 0.08f + row * (cell + gap)),
                    size = androidx.compose.ui.geometry.Size(cell, cell),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.06f),
                )
            }
        }
    }
}

@Composable
fun BackGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.12f
        drawLine(tint, Offset(w * 0.62f, h * 0.16f), Offset(w * 0.30f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.30f, h * 0.5f), Offset(w * 0.62f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** 上一集（左向三角 + 竖条），顶部栏用的纯图案。 */
@Composable
fun SkipPreviousGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.18f),
            size = androidx.compose.ui.geometry.Size(w * 0.12f, h * 0.64f),
        )
        val path = Path().apply {
            moveTo(w * 0.90f, h * 0.16f)
            lineTo(w * 0.30f, h * 0.5f)
            lineTo(w * 0.90f, h * 0.84f)
            close()
        }
        drawPath(path, tint)
    }
}

/** 下一集（右向三角 + 竖条），与 [SkipPreviousGlyph] 镜像。 */
@Composable
fun SkipNextGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            color = tint,
            topLeft = Offset(w * 0.76f, h * 0.18f),
            size = androidx.compose.ui.geometry.Size(w * 0.12f, h * 0.64f),
        )
        val path = Path().apply {
            moveTo(w * 0.10f, h * 0.16f)
            lineTo(w * 0.70f, h * 0.5f)
            lineTo(w * 0.10f, h * 0.84f)
            close()
        }
        drawPath(path, tint)
    }
}

