package com.whitebear.emby.ui.screens.servers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.lineSummary
import com.whitebear.emby.core.data.usesEndpoint
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.SkeletonBox
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftPanelCorner
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.WB_FOCUS_SCALE
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * 服务器选择页：列出所有连接过的服务器（最近使用在最前），OK 直接切回，
 * 右侧「移除」走确认面板；顶部固定「添加服务器」。
 */
/** 卡片右侧「线路 / 移除」的内边距：两颗同宽，横向串起来时不会看起来在跳。 */
private val CardButtonPad = PaddingValues(horizontal = 18.dp, vertical = 9.dp)

@Composable
fun ServerPickerScreen(
    onAddServer: () -> Unit,
    onServerReady: () -> Unit,
    onNeedLogin: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val store = remember { runCatching { ServiceLocator.sessionStore }.getOrNull() }
    val fallbackServers = remember { MutableStateFlow<List<SavedServer>>(emptyList()) }
    val fallbackSession = remember { MutableStateFlow<Session?>(null) }
    val serversFlow = remember(store) { store?.servers ?: fallbackServers }
    val sessionFlow = remember(store) { store?.session ?: fallbackSession }
    val servers by serversFlow.collectAsState()
    val session by sessionFlow.collectAsState()

    var loading by remember { mutableStateOf(store != null) }
    var retry by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<SavedServer?>(null) }
    var initialApiBase by remember { mutableStateOf<String?>(null) }
    // D1：详情（线路 + 测速）是这一页上的浮层，不新增路由。
    // 页头原先还有一颗「网络代理」入口（D4），已随代理面板一起移除：这一页只负责挑服务器。
    var detailServer by remember { mutableStateOf<SavedServer?>(null) }

    // StateFlow 的首帧立即到达：收到任意一帧就不再是"加载中"。
    LaunchedEffect(serversFlow, retry) {
        if (store == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        serversFlow.collect {
            loading = false
        }
    }

    LaunchedEffect(initialApiBase, servers) {
        if (initialApiBase == null && servers.isNotEmpty()) {
            initialApiBase = (servers.maxByOrNull { it.lastUsedAt } ?: servers.first()).apiBase
        }
    }

    val now = remember(servers) { System.currentTimeMillis() }
    val addFocus = remember { FocusRequester() }
    val initialFocus = remember { FocusRequester() }
    var addFocused by remember { mutableStateOf(false) }
    var initialFocused by remember { mutableStateOf(false) }

    fun useServer(server: SavedServer) {
        if (busy) return
        val s = store ?: return
        busy = true
        scope.launch {
            val ok = runCatching { s.switchTo(server.apiBase) }.getOrDefault(false)
            busy = false
            if (ok) onServerReady() else onNeedLogin(server.address)
        }
    }

    val loadError = if (store == null) "读取本地服务器列表失败，请重启应用后再试" else null
    val showList = loadError == null && !loading && servers.isNotEmpty()

    if (!showList) RequestInitialFocus(addFocus, addFocused) else RequestInitialFocus(initialFocus, initialFocused)

    // 全屏焦点框的控制器：整页一个；框本体是这个 Box 的最后一个子节点（画在最上层）。
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WbDimens.ScreenPadH, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column {
                    Text("选择服务器", style = WbType.Title, color = WbColor.TextPrimary)
                    val sub = session?.let { s ->
                        listOfNotNull(
                            s.serverName.takeIf { it.isNotBlank() } ?: s.serverUrl.takeIf { it.isNotBlank() },
                            s.userName.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").takeIf { it.isNotBlank() }
                    }
                    Text(
                        sub ?: "连接到一台 Emby 服务器开始使用",
                        style = WbSoftCaption,
                        color = WbColor.TextTertiary,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (busy) {
                    CircularProgressIndicator(
                        color = WbColor.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                }
                FocusableButton(
                    text = "添加服务器",
                    onClick = onAddServer,
                    primary = true,
                    focusRequester = addFocus,
                    onFocusChanged = { addFocused = it },
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    loadError != null -> ErrorState(
                        message = loadError,
                        onRetry = { retry++ },
                        modifier = Modifier.fillMaxSize(),
                    )

                    loading -> Column(Modifier.padding(horizontal = WbDimens.ScreenPadH)) {
                        repeat(3) {
                            SkeletonBox(
                                Modifier.fillMaxWidth().height(88.dp),
                                RoundedCornerShape(WbSoftCardCorner),
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    servers.isEmpty() -> EmptyState(
                        title = "还没有连接过任何服务器",
                        hint = "点右上角「添加服务器」，输入 Emby 服务器地址即可连接。",
                        modifier = Modifier.fillMaxSize(),
                    )

                    else -> LazyColumn(
                        // 上沿 8dp：第一张服务器卡直接贴列表视口上沿，焦点态 1.01 缩放
                        // 会把卡片上沿连同 2dp 描边顶出视口（下沿 28dp 同理兜住最后一张）。
                        contentPadding = PaddingValues(
                            start = WbDimens.ScreenPadH,
                            top = 8.dp,
                            end = WbDimens.ScreenPadH,
                            bottom = 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(servers.size) { index ->
                            val server = servers[index]
                            ServerCard(
                                server = server,
                                // 任何一条线路在用都算"当前连接中"：切到备用线路之后，卡片不能装作没连上。
                                active = server.usesEndpoint(session?.apiBase),
                                now = now,
                                onUse = { useServer(server) },
                                onRemove = { pendingRemove = server },
                                onDetail = { detailServer = server },
                                focusRequester = if (server.apiBase == initialApiBase) initialFocus else null,
                                onFocusChanged = { focused ->
                                    if (server.apiBase == initialApiBase) initialFocused = focused
                                },
                            )
                        }
                    }
                }
            }
        }

        val detail = detailServer
        if (detail != null) {
            ServerDetailPanel(
                server = servers.firstOrNull { it.apiBase == detail.apiBase } ?: detail,
                store = store,
                activeApiBase = session?.apiBase,
                onClose = { detailServer = null },
                onConnected = { detailServer = null; onServerReady() },
                onNeedLogin = { address -> detailServer = null; onNeedLogin(address) },
            )
        }

        val target = pendingRemove
        if (target != null) {
            RemoveConfirmPanel(
                server = target,
                onCancel = { pendingRemove = null },
                onConfirm = {
                    pendingRemove = null
                    val s = store
                    if (s != null) scope.launch { runCatching { s.forget(target.apiBase) } }
                },
            )
        }

        // 服务器卡 / 线路行 / 详情面板 / 移除确认共用这一个框：焦点在页内怎么走都只是框移过去。
        // 框画在这一层（而不是每张卡自己画一次），列表视口就裁不到它。
        FocusFrameOverlay()
    }
    }
}

/** 一台服务器：整行 OK 切回，右侧「移除」独立可聚焦。 */
@Composable
private fun ServerCard(
    server: SavedServer,
    active: Boolean,
    now: Long,
    onUse: () -> Unit,
    onRemove: () -> Unit,
    onDetail: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = wbSoftSurface(focused)
    // 卡片图：卡片 →「线路」→「移除」，左键原路退回，上下先回卡片本身（见 ServerFocusMap.kt）。
    // 卡片自己已经是焦点节点、两颗按钮又在它的子树里，二维几何搜索进不来，所以显式串。
    val focus = remember { CardRequesters() }
    val title = server.name.takeIf { it.isNotBlank() } ?: server.address
    val meta = listOfNotNull(
        server.userName?.takeIf { it.isNotBlank() }?.let { "用户 " + it },
        relativeTime(now, server.lastUsedAt),
    ).joinToString(" · ")

    Row(
        modifier = modifier
            .fillMaxWidth()
            .cardFocus(CardSlot.Card, focus)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .wbClickable(onUse)
            // 焦点框排在缩放图层之前：测量节点必须在缩放层外面，否则框整体偏左上。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_FOCUS_SCALE, focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(bg)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (active) WbSoftFill else WbColor.Surface3),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title.take(1).uppercase(),
                style = WbType.Section,
                color = if (active) WbColor.TextPrimary else WbColor.TextSecondary,
            )
        }
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    title,
                    style = WbType.Body,
                    color = WbColor.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 520.dp),
                )
                if (active) Badge("使用中")
            }
            Spacer(Modifier.height(3.dp))
            Text(
                server.address,
                style = WbType.Caption,
                color = WbColor.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(server.lineSummary(), meta.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = WbType.Caption,
                color = WbColor.TextTertiary,
                maxLines = 1,
            )
        }
        FocusableButton(
            text = "线路",
            onClick = onDetail,
            primary = false,
            modifier = Modifier.cardFocus(CardSlot.Lines, focus),
            contentPadding = CardButtonPad,
        )
        FocusableButton(
            text = "移除",
            onClick = onRemove,
            primary = false,
            modifier = Modifier.cardFocus(CardSlot.Remove, focus),
            contentPadding = CardButtonPad,
        )
    }
}

@Composable
private fun Badge(text: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(WbSoftFill)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(text, style = WbType.Caption, color = WbColor.TextPrimary)
    }
}

/** 移除确认面板：默认焦点在「取消」上，Back 键等同取消。 */
@Composable
private fun RemoveConfirmPanel(
    server: SavedServer,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    var cancelFocused by remember { mutableStateOf(false) }
    RequestInitialFocus(cancelFocus, cancelFocused)
    val title = server.name.takeIf { it.isNotBlank() } ?: server.address
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && (event.key == Key.Back || event.key == Key.Escape)) {
                    onCancel()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(WbSoftPanelCorner))
                .background(WbColor.Surface)
                .padding(28.dp),
        ) {
            Text("移除这台服务器？", style = WbType.Section, color = WbColor.TextPrimary)
            Spacer(Modifier.height(10.dp))
            Text(
                "将从列表里移除「" + title + "」。服务器上的媒体文件不受影响。",
                style = WbType.Body,
                color = WbColor.TextSecondary,
            )
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FocusableButton(
                    text = "取消",
                    onClick = onCancel,
                    primary = false,
                    // 确认框压在服务器列表上：左 / 上 / 下原地收口，右键去「移除」——
                    // 不钉住的话二维搜索会落到遮罩背后的卡片上，看起来像"按了没反应"。
                    // 收口指回自己而不是 FocusRequester.Cancel：Cancel 只是取消这次搜索，
                    // 方向事件还会继续往上传（列表 / 滚动再处理一次）。
                    modifier = Modifier.focusProperties {
                        left = cancelFocus
                        up = cancelFocus
                        down = cancelFocus
                        right = confirmFocus
                    },
                    focusRequester = cancelFocus,
                    onFocusChanged = { cancelFocused = it },
                )
                FocusableButton(
                    text = "移除",
                    onClick = onConfirm,
                    primary = true,
                    modifier = Modifier.focusProperties {
                        left = cancelFocus
                        up = confirmFocus
                        down = confirmFocus
                        right = confirmFocus
                    },
                    focusRequester = confirmFocus,
                )
            }
        }
    }
}

/** 一张卡片内的 FocusRequester（卡片 / 线路 / 移除各一个，列表项生命周期内复用）。 */
private class CardRequesters {
    private val map = mutableMapOf<FocusSlot, FocusRequester>()

    fun of(slot: FocusSlot): FocusRequester = map.getOrPut(slot) { FocusRequester() }
}

/**
 * 把 [cardLinks] 的四向落点与 requester 一次挂上。
 *
 * focusProperties 必须排在可聚焦节点**之前**：[FocusableButton] 的 modifier 参数正好在 clickable 前面，
 * 串在其它位置描述的就是别的节点。「停在原地」用的是当前节点自己的 requester，不是 FocusRequester.Cancel。
 */
private fun Modifier.cardFocus(slot: CardSlot, requesters: CardRequesters): Modifier {
    val links = cardLinks(slot)
    val self = requesters.of(slot)
    return focusProperties {
        left = links.left.resolve(requesters, self)
        right = links.right.resolve(requesters, self)
        up = links.up.resolve(requesters, self)
        down = links.down.resolve(requesters, self)
    }.focusRequester(self)
}

private fun FocusTarget.resolve(requesters: CardRequesters, self: FocusRequester): FocusRequester =
    when (this) {
        is FocusTarget.Cell -> requesters.of(slot)
        FocusTarget.Seal -> self
        FocusTarget.Open -> FocusRequester.Default
    }

/** 相对时间：「刚刚 / N 分钟前 / N 小时前 / N 天前 / N 个月前 / N 年前」。 */
private fun relativeTime(now: Long, at: Long): String? {
    if (at <= 0L) return null
    val diff = now - at
    if (diff < 0L) return "刚刚"
    val minutes = diff / 60_000L
    if (minutes < 1L) return "刚刚"
    if (minutes < 60L) return minutes.toString() + " 分钟前"
    val hours = minutes / 60L
    if (hours < 24L) return hours.toString() + " 小时前"
    val days = hours / 24L
    if (days < 30L) return days.toString() + " 天前"
    val months = days / 30L
    if (months < 12L) return months.toString() + " 个月前"
    return (months / 12L).toString() + " 年前"
}