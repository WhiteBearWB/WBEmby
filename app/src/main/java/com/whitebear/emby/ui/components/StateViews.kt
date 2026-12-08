package com.whitebear.emby.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/** 错误态：图标 + 一句话 + 可聚焦"重试"。 */
@Composable
fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String = "重试",
    retryFocusRequester: FocusRequester? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AlertGlyph(WbColor.Danger, Modifier.size(40.dp))
        Spacer(Modifier.height(14.dp))
        Text(
            message,
            style = WbType.Body,
            color = WbColor.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 520.dp),
        )
        Spacer(Modifier.height(18.dp))
        FocusableButton(retryLabel, onRetry, primary = true, focusRequester = retryFocusRequester)
    }
}

/** 空态：图标 + 一句话 +（可选）操作按钮。 */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionFocusRequester: FocusRequester? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(50)).background(WbColor.Surface2),
            contentAlignment = Alignment.Center,
        ) {
            InfoGlyph(WbColor.TextTertiary, Modifier.size(26.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, style = WbType.Body, color = WbColor.TextSecondary, textAlign = TextAlign.Center)
        if (!hint.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(hint, style = WbType.Caption, color = WbColor.TextTertiary, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(18.dp))
            FocusableButton(actionLabel, onAction, primary = false, focusRequester = actionFocusRequester)
        }
    }
}
