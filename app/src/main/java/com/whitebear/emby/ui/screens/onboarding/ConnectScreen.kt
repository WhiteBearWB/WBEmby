package com.whitebear.emby.ui.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.model.PublicSystemInfo
import com.whitebear.emby.core.net.LanAddServer
import com.whitebear.emby.core.net.LanAddSubmission
import com.whitebear.emby.core.net.LanAddresses
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.WbTextField
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.rememberWbSession
import com.whitebear.emby.ui.screens.servers.ServerQrPanel
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

private const val ADDRESS_HINT = "http://192.168.1.10:8096"

/** 两栏比例（左 : 右）。扣掉 32dp 栏距后左栏约占内容宽 46.2%，落在目标的 46~50% 区间。 */
private const val LEFT_COLUMN_WEIGHT = 0.48f
private const val RIGHT_COLUMN_WEIGHT = 0.52f

/** 左右两栏之间的固定间距：二维码那一侧靠它跟文字栏拉开，码本身不再贴栏边。 */
private val COLUMN_GAP = 32.dp

/**
 * 连接页（也是「添加服务器」页）：左栏文字 + 地址输入，右栏一张供手机扫的大二维码。
 *
 * 屏上软键盘已经取消（用户要求）：按键区那一整块让给二维码，地址栏改成"按 OK 唤系统输入法 /
 * 蓝牙键盘 / 手机扫码"三种输入方式。输入框本身仍然可聚焦，焦点链只剩 输入框 ⇄ 连接。
 *
 * 右栏是这台 TV 自己的"添加服务器"页面二维码：TV 起一个只绑局域网地址的小 HTTP 服务，
 * 码的内容是 http://<tv-ip>:<port>/add?t=<一次性 token>。手机扫码打开这个地址，在网页里填
 * 服务器地址/账号/密码，提交后 TV 回填并直接去连接——不用拿遥控器敲地址。
 *
 * 服务只在页面可见时存在：离页、息屏、收到提交、或超过 5 分钟都会关掉（见 [LanAddServer]）。
 */
@Composable
fun ConnectScreen(
    onConnected: (address: String, username: String, password: String) -> Unit,
    onAlreadyLoggedIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val fieldFocus = remember { FocusRequester() }
    var address by remember { mutableStateOf("") }
    // 手机带回来的账号密码：只有"扫码添加"这一路会填。地址栏是用户手输的，
    // 两者分开存，用户一改地址就把扫码凭据丢掉，免得拿旧密码去登新服务器。
    var pendingUser by remember { mutableStateOf("") }
    var pendingPass by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<PublicSystemInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var fieldFocused by remember { mutableStateOf(false) }
    var navigated by remember { mutableStateOf(false) }

    // 已经登录过就直接进首页；用 StateFlow 而不是读一次 value，
    // 这样会话从磁盘异步恢复（或 deep link 刚写入）时也能立刻跳转。
    val session = rememberWbSession()
    LaunchedEffect(session) {
        if (session != null) onAlreadyLoggedIn()
    }
    RequestInitialFocus(fieldFocus, fieldFocused)

    fun connect(raw: String, user: String, pass: String) {
        if (probing) return
        // 探测必须传"用户原始输入"：数据层只有在既没写 scheme 也没写端口时才会补 https 候选，
        // 先本地归一化成 http://host:8096 会把这条兜底掐掉（裸域名 media.example.com 就永远连不上）。
        val text = raw.trim()
        if (text.isBlank()) {
            error = "请输入服务器地址"
            return
        }
        probing = true
        error = null
        scope.launch {
            val result = runCatching { ServiceLocator.repository.probeServer(text) }
            probing = false
            result.onSuccess { systemInfo ->
                // 先让用户看到"服务器名 + 版本"，再自动进入登录页；期间按"连接"可立即跳。
                info = systemInfo
                kotlinx.coroutines.delay(1400)
                if (!navigated) {
                    navigated = true
                    onConnected(text, user, pass)
                }
            }.onFailure { error = it.message?.takeIf { m -> m.isNotBlank() } ?: "无法连接到服务器，请检查地址与网络" }
        }
    }

    fun probe() {
        if (info != null) {
            if (!navigated) {
                navigated = true
                // 交给登录页的必须是用户原始输入：登录时数据层还要再跑一遍候选链，
                // 传归一化后的 http://host 会让它只能试 http 候选而必然失败。
                onConnected(address.trim(), pendingUser, pendingPass)
            }
            return
        }
        connect(address, pendingUser, pendingPass)
    }

    fun editAddress(next: String) {
        address = next
        pendingUser = ""
        pendingPass = ""
    }

    // ---- 手机扫码添加：本机局域网服务 ----
    // 服务回调跑在它自己的收线程上，所以只往 Channel 里塞，状态一律在主线程改。
    val submissions = remember { Channel<LanAddSubmission>(Channel.CONFLATED) }
    val running = remember { AtomicReference<LanAddServer?>(null) }
    var qrUrl by remember { mutableStateOf<String?>(null) }
    var lanMissing by remember { mutableStateOf(false) }
    var qrFailed by remember { mutableStateOf(false) }
    var received by remember { mutableStateOf(false) }

    fun startAddServer() {
        if (running.get() != null) return
        received = false
        val endpoint = LanAddresses.discover()
        if (endpoint == null) {
            // 没有局域网就没有手机能访问到的入口：不出空码，直说原因。
            lanMissing = true
            qrFailed = false
            qrUrl = null
            return
        }
        val server = LanAddServer(endpoint, onSubmission = { submissions.trySend(it) })
        when (val started = server.start()) {
            is LanAddServer.Start.Ready -> {
                running.set(server)
                lanMissing = false
                qrFailed = false
                qrUrl = started.url
            }

            is LanAddServer.Start.Failed -> {
                // "没连局域网"和"端口起不来"是两件事，二维码处的说明要分开讲。
                lanMissing = started.message == LanAddServer.NO_LAN_MESSAGE
                qrFailed = !lanMissing
                qrUrl = null
                error = started.message
            }
        }
    }

    fun stopAddServer() {
        running.getAndSet(null)?.stop()
        qrUrl = null
    }

    DisposableEffect(Unit) {
        startAddServer()
        onDispose { stopAddServer() }
    }

    // 服务只在页面可见时活着：息屏/切后台立刻关，回来时换一个新 token 重新起。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startAddServer()
                Lifecycle.Event.ON_STOP -> stopAddServer()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        for (submission in submissions) {
            // 一次性：收到就关服务，不给第二次提交的机会。
            stopAddServer()
            received = true
            address = submission.address
            pendingUser = submission.username
            pendingPass = submission.password
            connect(submission.address, submission.username, submission.password)
        }
    }

    // 全屏焦点框的控制器：整页一个；框本体是外层 Box 的最后一个子节点（画在最上层）。
    // Box 只负责叠一层 Canvas：里面的 Row 仍然铺满整页，两栏比例与边距一个字没改。
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Box(Modifier.fillMaxSize()) {
    // 两栏都垂直居中：左栏（文字 + 输入 + 连接）约占内容宽 46%，右栏（大码）吃掉剩下的宽度。
    // 整页四周留的是全站统一的安全边距，水平居中由两栏铺满宽度保证。
    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = WbDimens.ScreenPadH, vertical = WbDimens.ScreenPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
    ) {
        // 左栏：原顶部那一整堆内容（标题 / 说明 / 地址 / 连接 / 状态）现在竖排在左栏里居中。
        // focusGroup 是屏内焦点边界：键盘删掉后只剩输入框和「连接」两个可聚焦点，
        // 方向键在组内找不到目标时不会顺着一维搜索掉到背景页上。
        Column(
            Modifier
                .weight(LEFT_COLUMN_WEIGHT)
                .focusGroup(),
            horizontalAlignment = Alignment.Start,
        ) {
            Text("连接服务器", style = WbType.Display, color = WbColor.TextPrimary)
            Spacer(Modifier.height(6.dp))
            Text(
                "输入 Emby 服务器地址，或者用手机扫码把地址、账号、密码发到这台电视。",
                style = WbType.Body,
                color = WbColor.TextSecondary,
            )
            Spacer(Modifier.height(20.dp))
            WbTextField(
                value = address,
                onValueChange = { editAddress(it) },
                placeholder = ADDRESS_HINT,
                label = "服务器地址",
                height = 48.dp,
                focusRequester = fieldFocus,
                onFocusChanged = { fieldFocused = it },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            // 焦点链的终点：下/右钉成 Cancel（"到此为止"，与设置面板同一套收口写法），
            // 方向键停在按钮上，不会跑到右栏的码上（码不可聚焦），也不会掉到背景页。
            // 再往外一层就是系统返回键：出本页（NavHost 出栈 / 关闭）。
            FocusableButton(
                "连接",
                onClick = { probe() },
                modifier = Modifier.focusProperties {
                    down = FocusRequester.Cancel
                    right = FocusRequester.Cancel
                },
            )
            Spacer(Modifier.height(6.dp))
            Text("例如 " + ADDRESS_HINT, style = WbType.Caption, color = WbColor.TextTertiary)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(66.dp), contentAlignment = Alignment.TopStart) {
                when {
                    probing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = WbColor.Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(10.dp))
                        Text("正在探测服务器…", style = WbType.BodySmall, color = WbColor.TextSecondary)
                    }

                    info != null -> ServerCard(info!!.serverName.orEmpty(), info!!.version.orEmpty())
                    error != null -> Text(error!!, style = WbType.BodySmall, color = WbColor.Danger)
                }
            }
        }
        // 右栏：只有一张大字码（不可聚焦）。没有内容可出时占位块沿用同一尺寸，布局不跳。
        Column(
            Modifier.weight(RIGHT_COLUMN_WEIGHT),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ServerQrPanel(
                content = qrUrl,
                emptyHint = when {
                    received -> "已收到手机的服务器信息\n正在连接…"
                    lanMissing -> "未连接局域网\n请先把电视接入 Wi-Fi 或网线"
                    qrFailed -> "扫码服务没能启动\n请退出本页后重试"
                    else -> "正在准备扫码地址…"
                },
            )
        }
    }

    // 地址框与「连接」共用这一个框：焦点在两格之间走只是框移过去。
    FocusFrameOverlay()
    }
    }
}

@Composable
private fun ServerCard(name: String, version: String) {
    Column(
        Modifier
            .widthIn(max = 420.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(WbColor.Surface2)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(name.ifBlank { "Emby 服务器" }, style = WbType.Body, color = WbColor.TextPrimary)
        Text(
            if (version.isBlank()) "已连接" else "版本 " + version + " · 已连接",
            style = WbType.Caption,
            color = WbColor.TextSecondary,
        )
    }
}
