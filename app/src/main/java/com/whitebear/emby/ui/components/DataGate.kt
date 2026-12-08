package com.whitebear.emby.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.Session
import kotlinx.coroutines.flow.MutableStateFlow

private val emptySession = MutableStateFlow<Session?>(null)
private val emptyPrefs = MutableStateFlow(PlaybackPrefs())

/** 当前会话（ServiceLocator 未初始化时返回 null，不抛异常）。 */
@Composable
fun rememberWbSession(): Session? {
    val fallback = remember { emptySession }
    val flow = remember { runCatching { ServiceLocator.sessionStore.session }.getOrNull() ?: fallback }
    return flow.collectAsState().value
}

/** 当前播放偏好。 */
@Composable
fun rememberWbPrefs(): PlaybackPrefs {
    val fallback = remember { emptyPrefs }
    val flow = remember { runCatching { ServiceLocator.prefsStore.prefs }.getOrNull() ?: fallback }
    return flow.collectAsState().value
}
