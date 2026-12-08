package com.whitebear.emby.ui.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.LoadingOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.OnScreenKeyboard
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.WB_KEY_BACKSPACE
import com.whitebear.emby.ui.components.WB_KEY_ENTER
import com.whitebear.emby.ui.components.WbTextField
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.launch

private enum class LoginField { USER, PASSWORD }

/**
 * 登录页：服务器地址只读展示 + 用户名/密码 + 登录/返回。
 *
 * [initialUsername] / [initialPassword] 是扫码带回来的凭据：两者都有时进页面就直接登录一次，
 * 用户不必再看着已经填好的账号密码按一次「登录」。
 */
@Composable
fun LoginScreen(
    address: String,
    onLoggedIn: () -> Unit,
    onBack: () -> Unit,
    initialUsername: String = "",
    initialPassword: String = "",
) {
    val scope = rememberCoroutineScope()
    val userFocus = remember { FocusRequester() }
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf(initialPassword) }
    var active by remember { mutableStateOf(LoginField.USER) }
    var loggingIn by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var userFocused by remember { mutableStateOf(false) }

    RequestInitialFocus(userFocus, userFocused)

    fun doLogin() {
        if (loggingIn) return
        if (username.isBlank()) {
            error = "请输入用户名"
            return
        }
        loggingIn = true
        error = null
        scope.launch {
            val result = runCatching {
                // 原始地址直接交给数据层（它自己会归一化并跑候选链）
                ServiceLocator.repository.login(address.trim(), username.trim(), password)
            }
            loggingIn = false
            result.onSuccess { onLoggedIn() }
                .onFailure { error = it.message?.takeIf { m -> m.isNotBlank() } ?: "登录失败，请检查用户名和密码" }
        }
    }

    // 扫码带回了完整凭据：只自动试一次，失败就停在这一页让用户自己改（不重试、不弹窗）。
    var autoLogged by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!autoLogged && username.isNotBlank() && password.isNotBlank()) {
            autoLogged = true
            doLogin()
        }
    }

    // 全屏焦点框的控制器：整页一个；框本体是这个 Box 的最后一个子节点（画在最上层）。
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = WbDimens.ScreenPadH, vertical = 26.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("登录", style = WbType.Display, color = WbColor.TextPrimary)
                Spacer(Modifier.width(16.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(WbColor.Surface2)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        // 显示用户输入的原始地址，不展示被猜测过的 http:// 形态
                        address.trim().ifBlank { "未指定服务器地址" },
                        style = WbType.Caption,
                        color = WbColor.TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                WbTextField(
                    value = username,
                    onValueChange = { username = it },
                    placeholder = "输入用户名",
                    label = "用户名",
                    height = 46.dp,
                    focusRequester = userFocus,
                    onFocusChanged = {
                        userFocused = it
                        if (it) active = LoginField.USER
                    },
                    modifier = Modifier.fillMaxWidth(0.32f),
                )
                WbTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = "输入密码",
                    label = "密码",
                    mask = true,
                    height = 46.dp,
                    onFocusChanged = { if (it) active = LoginField.PASSWORD },
                    modifier = Modifier.fillMaxWidth(0.5f),
                )
            }
            Spacer(Modifier.height(12.dp))
            if (error != null) {
                Text(error!!, style = WbType.BodySmall, color = WbColor.Danger)
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FocusableButton("登录", onClick = { doLogin() })
                FocusableButton("返回", onClick = onBack, primary = false)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "遥控器：用下方键盘输入，或在该输入框上按 OK 唤出系统输入法。",
                style = WbType.Caption,
                color = WbColor.TextTertiary,
            )
            Spacer(Modifier.weight(1f))
            // 和「添加服务器」页同一套位置：键盘贴左下，右侧留白（那里是连接页的「扫码添加」）。
            Row(Modifier.fillMaxWidth()) {
                OnScreenKeyboard(
                    onKey = { ch ->
                        when (ch) {
                            WB_KEY_BACKSPACE -> {
                                if (active == LoginField.USER) {
                                    if (username.isNotEmpty()) username = username.dropLast(1)
                                } else if (password.isNotEmpty()) {
                                    password = password.dropLast(1)
                                }
                            }

                            WB_KEY_ENTER -> doLogin()

                            else -> if (active == LoginField.USER) username += ch else password += ch
                        }
                    },
                    keyWidth = 44.dp,
                    keyHeight = 28.dp,
                    modifier = Modifier.fillMaxWidth(0.78f),
                )
            }
        }
        LoadingOverlay(visible = loggingIn, text = "正在登录…")

        // 用户名 / 密码 / 两颗按钮 / 屏幕键盘共用这一个框（键盘的键也在这一层上报）。
        FocusFrameOverlay()
    }
    }
}