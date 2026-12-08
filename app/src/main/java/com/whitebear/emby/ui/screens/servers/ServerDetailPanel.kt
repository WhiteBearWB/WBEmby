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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.whitebear.emby.core.data.LineRtt
import com.whitebear.emby.core.data.MAIN_LINE
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.ServerLine
import com.whitebear.emby.core.data.SessionStore
import com.whitebear.emby.core.data.fastestLine
import com.whitebear.emby.core.data.lineLabel
import com.whitebear.emby.core.data.lineTargets
import com.whitebear.emby.core.data.speedLog
import com.whitebear.emby.core.net.LinePing
import com.whitebear.emby.core.net.WbLog
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.FocusableChip
import com.whitebear.emby.ui.components.FocusableToggle
import com.whitebear.emby.ui.components.RequestInitialFocus
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftPanelCorner
import com.whitebear.emby.ui.components.WbSoftPanelPad
import com.whitebear.emby.ui.components.WbSoftSectionTitle
import com.whitebear.emby.ui.components.WbTextField
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import kotlinx.coroutines.launch

/** 线路日志与 401 重登共用同一个 tag，一条 grep 就能把"换了哪条线路"和"重登"对上。 */
private const val LINE_LOG_TAG = "WbNet"

/** 面板在一屏里能占的最大高度，剩下的留给遮罩，遥控器上仍看得出这是一层浮层。 */
private val PanelMaxHeight = 640.dp

/**
 * 服务器详情（D1 §2/§3）：主线路 + 各备用线路的测速结果、逐条连接、上移/下移/删除、新增。
 *
 * 打开即测速：一进来就并发 ping 主线路与每条备用线路的 `/System/Info/Public`（3s 上限），
 * 结果是"这条线现在通不通"的唯一依据——用户手动挑，这里只给数字，不替他切。
 */
@Composable
internal fun ServerDetailPanel(
    server: SavedServer,
    store: SessionStore?,
    activeApiBase: String?,
    onClose: () -> Unit,
    onConnected: () -> Unit,
    onNeedLogin: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val displayName = server.name.takeIf { it.isNotBlank() } ?: server.address
    val targets = remember(server.apiBase, server.lines) { server.lineTargets() }

    var rtvs by remember(server.apiBase, server.lines) { mutableStateOf<List<LineRtt>>(emptyList()) }
    var testing by remember(server.apiBase, server.lines) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var testRound by remember { mutableStateOf(0) }

    val closeFocus = remember { FocusRequester() }
    var closeFocused by remember { mutableStateOf(false) }
    RequestInitialFocus(closeFocus, closeFocused)

    // 进入详情 / 手动「重新测速」都走这里：并发测，测完打一行「服务器测速：…」。
    LaunchedEffect(targets, testRound) {
        testing = true
        rtvs = emptyList()
        val measured = runCatching { LinePing.pingAll(targets) }.getOrDefault(emptyList())
        rtvs = measured
        testing = false
        WbLog.warn(LINE_LOG_TAG, speedLog(displayName, measured))
    }

    fun connect(index: Int) {
        if (busy) return
        val target = store ?: return
        busy = true
        scope.launch {
            // 用测速真正答话的那个端点，而不是"照配置拼出来的那个"：无路径的线路可能只在 /emby 答话。
            val settled = rtvs.firstOrNull { it.index == index && it.ok }?.apiBase.orEmpty()
            val ok = runCatching { target.switchToLine(server.apiBase, index, settled) }.getOrDefault(false)
            busy = false
            if (ok) onConnected() else onNeedLogin(server.address)
        }
    }

    fun mutate(block: suspend () -> Unit) {
        val target = store ?: return
        scope.launch { runCatching { block() } }
    }

    val fastest = fastestLine(rtvs)

    // 焦点图（见 ServerFocusMap.kt）：面板先排成「带」，每个槽位的四向落点由 panelLinks 给出。
    // 「关闭」复用 closeFocus —— 进面板的初始焦点还是它，一个 requester 只挂一个节点。
    val requesters = remember(closeFocus) { SlotRequesters(closeFocus) }
    val bands = remember(server.lines.size, testing, busy, fastest) {
        panelBands(
            backupLines = server.lines.size,
            retestEnabled = !testing,
            fastestEnabled = !busy && fastest != null,
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && (event.key == Key.Back || event.key == Key.Escape)) {
                    onClose()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 860.dp)
                .heightIn(max = PanelMaxHeight)
                .clip(RoundedCornerShape(WbSoftPanelCorner))
                .background(WbColor.Surface)
                .padding(WbSoftPanelPad),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("服务器线路", style = WbSoftSectionTitle, color = WbColor.TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        displayName + " · " + server.address,
                        style = WbSoftCaption,
                        color = WbColor.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FocusableButton(
                    text = "关闭",
                    onClick = onClose,
                    primary = false,
                    modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.Close), bands, requesters),
                    onFocusChanged = { closeFocused = it },
                )
            }
            Spacer(Modifier.height(16.dp))

            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                LineRow(
                    label = "主线路",
                    endpoint = server.apiBase,
                    rtt = rtvs.firstOrNull { it.index == MAIN_LINE },
                    testing = testing,
                    active = activeApiBase == server.apiBase,
                    onConnect = { connect(MAIN_LINE) },
                    modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.LineRow, 0), bands, requesters),
                    connectModifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.Connect, 0), bands, requesters),
                )
                Spacer(Modifier.height(10.dp))

                if (server.lines.isEmpty()) {
                    Text(
                        "还没有备用线路。下面可以添加，例如同一台服务器的局域网地址。",
                        style = WbSoftCaption,
                        color = WbColor.TextTertiary,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                server.lines.forEachIndexed { index, line ->
                    // 行号 0 是主线路，备用线路从 1 起：焦点图的行号与它同源。
                    val row = index + 1
                    LineRow(
                        label = lineLabel(index) + (if (line.directOnly) "（仅直连）" else ""),
                        endpoint = line.alias.takeIf { it.isNotBlank() }?.let { it + " · " + line.apiBase() }
                            ?: line.apiBase(),
                        rtt = rtvs.firstOrNull { it.index == index },
                        testing = testing,
                        active = activeApiBase != null && activeApiBase.trimEnd('/') == line.apiBase().trimEnd('/'),
                        onConnect = { connect(index) },
                        modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.LineRow, row), bands, requesters),
                        connectModifier = Modifier.slotFocus(
                            PanelSlot(PanelSlotKind.Connect, row),
                            bands,
                            requesters,
                        ),
                        extra = {
                            FocusableButton(
                                text = "上移",
                                onClick = { mutate { store?.moveLine(server.apiBase, index, -1) } },
                                primary = false,
                                enabled = index > 0,
                                modifier = Modifier.slotFocus(
                                    PanelSlot(PanelSlotKind.MoveUp, row),
                                    bands,
                                    requesters,
                                ),
                                contentPadding = LineButtonPad,
                            )
                            FocusableButton(
                                text = "下移",
                                onClick = { mutate { store?.moveLine(server.apiBase, index, 1) } },
                                primary = false,
                                enabled = index < server.lines.lastIndex,
                                modifier = Modifier.slotFocus(
                                    PanelSlot(PanelSlotKind.MoveDown, row),
                                    bands,
                                    requesters,
                                ),
                                contentPadding = LineButtonPad,
                            )
                            FocusableButton(
                                text = "删除",
                                onClick = { mutate { store?.removeLine(server.apiBase, index) } },
                                primary = false,
                                modifier = Modifier.slotFocus(
                                    PanelSlot(PanelSlotKind.Delete, row),
                                    bands,
                                    requesters,
                                ),
                                contentPadding = LineButtonPad,
                            )
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                }

                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FocusableButton(
                        text = if (testing) "测速中…" else "重新测速",
                        onClick = { testRound++ },
                        primary = false,
                        enabled = !testing,
                        modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.Retest), bands, requesters),
                    )
                    FocusableButton(
                        text = "用最快线路连接",
                        onClick = { fastest?.let { connect(it.index) } },
                        primary = true,
                        enabled = !busy && fastest != null,
                        modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.Fastest), bands, requesters),
                    )
                }

                Spacer(Modifier.height(18.dp))
                AddLineForm(
                    defaultPath = if (server.apiBase.endsWith("/emby", ignoreCase = true)) "emby" else "",
                    onAdd = { line -> mutate { store?.addLine(server.apiBase, line) } },
                    bands = bands,
                    requesters = requesters,
                )
            }
        }
    }
}

/**
 * 一条线路：名称 + 端点 + RTT + 「连接」，[extra] 是备用线路额外的上移/下移/删除。
 *
 * 整行本身是一个焦点停靠点（OK = 用这条线路）：从行上按右键进「连接」，从「连接」按左键回到
 * 行上，两段都是显式串的（[panelLinks]），不靠几何搜索。行不加缩放，只加焦点环——行是满宽
 * 贴滚动视口的，1.01 会把描边顶出可视区。
 */
@Composable
private fun LineRow(
    label: String,
    endpoint: String,
    rtt: LineRtt?,
    testing: Boolean,
    active: Boolean,
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
    connectModifier: Modifier = Modifier,
    extra: @Composable () -> Unit = {},
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onConnect)
            // 行不加缩放（满宽贴滚动视口），所以框的 scale 传 1f。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, 1f, focused)
            .clip(shape)
            .background(if (active) WbColor.Surface3 else WbColor.Surface2)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = WbType.Body, color = WbColor.TextPrimary)
                if (active) {
                    Spacer(Modifier.width(8.dp))
                    Text("使用中", style = WbType.Caption, color = WbColor.TextTertiary)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                endpoint,
                style = WbType.Caption,
                color = WbColor.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(rttText(rtt, testing), style = WbType.Caption, color = WbColor.TextPrimary)
        FocusableButton(
            text = "连接",
            onClick = onConnect,
            primary = false,
            modifier = connectModifier,
            contentPadding = ConnectButtonPad,
        )
        extra()
    }
}

/** 测速结果的文字形态：测速中 / 超时 / N ms —— 失败就是失败，不写 0ms。 */
internal fun rttText(rtt: LineRtt?, testing: Boolean): String = when {
    rtt != null && rtt.ok -> rtt.rttMs.toString() + " ms"
    rtt != null -> "超时"
    testing -> "测速中…"
    else -> "—"
}

/**
 * 新增备用线路的表单。
 *
 * 只有"新增/删除/上下移"，没有原地编辑（需求 D1 §2 就要这三样）：线路是一个不可变值，改一条就等于
 * 删掉再加一条，少一条"编辑中途失败留下半条线"的状态。
 */
@Composable
private fun AddLineForm(
    defaultPath: String,
    onAdd: (ServerLine) -> Unit,
    bands: List<List<PanelSlot>>,
    requesters: SlotRequesters,
) {
    var alias by remember { mutableStateOf("") }
    // 「添加」的上键落点：面板底沿从这里往上收。
    val portFocus = remember { FocusRequester() }
    // 「添加」自己的 requester：底沿的其它三向原地收口（见下面的 focusProperties）。
    val submitFocus = remember { FocusRequester() }
    var scheme by remember { mutableStateOf("http") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("8096") }
    var path by remember { mutableStateOf(defaultPath) }
    var directOnly by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Text("新增备用线路", style = WbSoftSectionTitle, color = WbColor.TextPrimary)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("协议", style = WbType.Caption, color = WbColor.TextTertiary)
            FocusableChip(
                "http",
                scheme == "http",
                { scheme = "http" },
                modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.ChipHttp), bands, requesters),
            )
            FocusableChip(
                "https",
                scheme == "https",
                { scheme = "https" },
                modifier = Modifier.slotFocus(PanelSlot(PanelSlotKind.ChipHttps), bands, requesters),
            )
            Spacer(Modifier.width(4.dp))
            Text("仅直连", style = WbType.Caption, color = WbColor.TextTertiary)
            FocusableToggle(
                title = if (directOnly) "开" else "关",
                subtitle = null,
                checked = directOnly,
                onToggle = { directOnly = it },
                modifier = Modifier
                    .slotFocus(PanelSlot(PanelSlotKind.DirectOnly), bands, requesters)
                    .widthIn(max = 120.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WbTextField(
                value = alias,
                onValueChange = { alias = it },
                placeholder = "例如 家里备用",
                label = "别名",
                modifier = Modifier.weight(1f),
            )
            WbTextField(
                value = path,
                onValueChange = { path = it },
                placeholder = "emby 或留空",
                label = "路径",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WbTextField(
                value = host,
                onValueChange = { host = it },
                placeholder = "192.168.1.13",
                label = "主机",
                modifier = Modifier.weight(1f),
            )
            WbTextField(
                value = port,
                onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                placeholder = "8096",
                label = "端口",
                modifier = Modifier.width(140.dp),
                focusRequester = portFocus,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FocusableButton(
                text = "添加",
                onClick = {
                    onAdd(
                        ServerLine(
                            alias = alias.trim(),
                            scheme = scheme,
                            host = host.trim(),
                            port = port.toIntOrNull() ?: 0,
                            path = path.trim(),
                            directOnly = directOnly,
                        ),
                    )
                    host = ""
                    alias = ""
                },
                primary = true,
                enabled = host.isNotBlank(),
                modifier = Modifier
                    .focusProperties {
                        // 面板底沿收口：焦点不许漏到遮罩背后的服务器列表；上键回到「端口」。
                        // 输入框本身保持默认二维搜索（与全站一致），所以这里只钉死最下面这一格。
                        // 左 / 右 / 下都指回自己（原地不动），不用 FocusRequester.Cancel。
                        up = portFocus
                        down = submitFocus
                        left = submitFocus
                        right = submitFocus
                    }
                    .focusRequester(submitFocus),
            )
            Text(
                "「仅直连」的线路不会走代理（见「网络代理」）。",
                style = WbSoftCaption,
                color = WbColor.TextTertiary,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

/** 线路行里那几个小按钮的内边距（上移 / 下移 / 删除同宽，串起来才不会看起来在跳列）。 */
private val LineButtonPad = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

/** 「连接」的内边距。 */
private val ConnectButtonPad = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

/**
 * 面板里每个槽位的 FocusRequester：整个面板生命周期内复用。
 *
 * 每次重组重建 requester 会让在途的焦点请求落空（新实例还没挂上节点），表现为"按了没反应"。
 */
private class SlotRequesters(private val close: FocusRequester) {
    private val map = mutableMapOf<FocusSlot, FocusRequester>()

    fun of(slot: FocusSlot): FocusRequester =
        if (slot == PanelSlot(PanelSlotKind.Close)) close else map.getOrPut(slot) { FocusRequester() }
}

/**
 * 一次给全「四向落点 + FocusRequester」。
 *
 * focusProperties 必须排在可聚焦节点**之前**：[FocusableButton] / [FocusableChip] /
 * [FocusableToggle] 的 modifier 参数正好在 clickable 前面，串在其它位置描述的就是别的节点。
 */
private fun Modifier.slotFocus(
    slot: PanelSlot,
    bands: List<List<PanelSlot>>,
    requesters: SlotRequesters,
): Modifier {
    val links = panelLinks(bands, slot)
    val self = requesters.of(slot)
    return focusProperties {
        left = links.left.resolve(requesters, self)
        right = links.right.resolve(requesters, self)
        up = links.up.resolve(requesters, self)
        down = links.down.resolve(requesters, self)
    }.focusRequester(self)
}

/**
 * 落点 → FocusRequester。
 *
 * [FocusTarget.Seal] 用的是**当前节点自己的** requester：焦点原地不动，方向键由这一次移动吃掉。
 * 不用 FocusRequester.Cancel —— 它只是取消这次搜索，方向事件还会继续往上传，父容器（列表 / 滚动）
 * 再处理一次，用户看到的就是"按了没反应"。
 */
private fun FocusTarget.resolve(requesters: SlotRequesters, self: FocusRequester): FocusRequester =
    when (this) {
        is FocusTarget.Cell -> requesters.of(slot)
        FocusTarget.Seal -> self
        FocusTarget.Open -> FocusRequester.Default
    }
