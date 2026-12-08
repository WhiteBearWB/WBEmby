package com.whitebear.emby.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.verticalRevealDelta
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.wbScaleTo
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import com.whitebear.emby.ui.theme.WbType

/** 主面板里"字幕"那一行：折叠入口，确定键进二级页。 */
private const val KIND_SUBTITLES = 1

/** 主面板里"音轨"那一行：同上。 */
private const val KIND_AUDIO = 2

/** 播放微调的动作行（倍速 / 步长 / 缩放 / 延迟 / 打点 / ASS 开关）。 */
private const val KIND_TUNING = 3

/** 字幕二级页里的"关闭字幕"。 */
private const val KIND_SUBTITLE_OFF = 4

/** 字幕二级页里的一条字幕轨。 */
private const val KIND_SUBTITLE_TRACK = 5

/** 音轨二级页里的一条音轨。 */
private const val KIND_AUDIO_TRACK = 6

/**
 * 面板的当前页。二级页只是**同一个面板**换了内容与选择集，不是另开一层窗口：
 * 面板的位置、宽度、顶栏样式都不变，返回时焦点自然落回进二级页的那一行。
 */
private enum class SheetPage { MAIN, SUBTITLES, AUDIO }

/**
 * 面板里的一行"动作"（不是轨道）：倍速、快进步长、画面缩放、音频延迟、片头片尾打点与开关都走这里。
 *
 * [choose] 是 OK 那一下（循环/加一格），[adjust] 是左右键那一格 —— 即设置页 OptionStepper /
 * OptionSlider 方向键步进在播放器上的对应实现。两者都返回一行反馈（null = 这一下没有变化，不提示）。
 */
internal data class SheetAction(
    val label: String,
    val detail: String,
    /** 左右键微调：delta = -1 / +1；null = 这一行不吃左右键。 */
    val adjust: ((Int) -> String?)? = null,
    val choose: () -> String?,
)

private sealed interface SheetRow {
    data class Header(val text: String) : SheetRow

    /**
     * @param kind 行身份的种类（见文件头的 KIND_*）
     * @param position 该种类里的下标（动作 = actions 下标，轨道 = 轨道下标，「关闭字幕」= -1）
     * @param current 这一行是不是**当前生效**的那一条（二级页用它标出"现在用的是我"）
     */
    data class Entry(
        val label: String,
        val detail: String,
        val kind: Int,
        val position: Int,
        val current: Boolean = false,
    ) : SheetRow
}

/**
 * 选中项按**行身份**记（kind + position），不按行号。
 *
 * 动作行的 detail 每调一格就变一次，rows 随之重建；按行号记会把选中打回第一行 —— 那样"按住右键
 * 连调音频延迟"第二下就跑到别的行上去了。主面板与二级页各记一份：从二级页返回时那份键没被动过，
 * 焦点自然落回刚才那一行。
 */
private fun keyOf(kind: Int, position: Int): String = kind.toString() + ":" + position

private fun rowKey(row: SheetRow): String = when (row) {
    is SheetRow.Entry -> keyOf(row.kind, row.position)
    is SheetRow.Header -> "h:" + row.text
}

/**
 * Subtitle rows stay selectable for every codec: the ExoPlayer branch renders PGS/VobSub through the
 * media3-extractor parsers and libmpv renders container subtitles itself, so the old "设备不支持"
 * gate only hid tracks that actually work.
 *
 * The format tag (ASS / SRT / PGS / VobSub …) is part of the detail line on purpose: it is the
 * explanation for why an ASS track looks flat on ExoPlayer, and the sheet repeats it as a footnote.
 */
private fun subtitleDetail(stream: MediaStreamDto): String {
    val source = if (stream.isExternal) "外挂" else "内嵌"
    val format = subtitleFormatTag(stream)
    return if (format.isBlank()) source else source + " · " + format
}

/**
 * 音轨行的 detail：语言 · 编码 · 默认。
 *
 * 编码用 [AudioCodecPriority.label] 归一（"ac3"→"AC3"），与设置页「音频编码优先级」里看到的名字同一套；
 * 「默认」标的是服务器认定的默认轨 —— 自动选轨就是围着它判定的（算出来是它就不切，见 [DefaultAudioTrack]），
 * 不给标记的话用户看不出"为什么这一条本来就是播放中的那条"。
 */
private fun audioDetail(stream: MediaStreamDto): String {
    val parts = ArrayList<String>(3)
    stream.language?.trim()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    stream.codec?.trim()?.takeIf { it.isNotBlank() }?.let { parts.add(AudioCodecPriority.label(it)) }
    if (stream.isDefault) parts.add("默认")
    return parts.joinToString(" · ")
}

/** 字幕/音轨行的标题：优先服务器给的 displayTitle，其次语言 · 编码。 */
private fun labelOf(stream: MediaStreamDto): String {
    val title = stream.displayTitle
    if (!title.isNullOrBlank()) return title
    val language = stream.language
    val codec = stream.codec
    return when {
        !language.isNullOrBlank() && !codec.isNullOrBlank() -> language + " · " + codec
        !language.isNullOrBlank() -> language
        !codec.isNullOrBlank() -> codec
        else -> "轨道 " + (stream.index + 1)
    }
}

/**
 * 主面板：轨道（字幕 / 音轨各一行折叠入口）在最上面 → 播放微调的动作行。
 *
 * 顺序是需求原文（用户：「把字幕和音轨选项放到最上面」）：一进面板先看到的就是这两行，
 * 倍速/步长/缩放/延迟排在它们下面。落点仍在第一条动作行（见 [TracksSheet] 里的 defaultRow），
 * 所以"进面板 → 播放微调"依旧是零步 —— 两件事互不冲突，因为一屏内这两段同时可见。
 */
private fun mainRows(
    actions: List<SheetAction>,
    subtitleSummary: String,
    audioSummary: String?,
): List<SheetRow> = buildList {
    add(SheetRow.Header(TrackPanelLayout.SECTION_TRACKS))
    add(SheetRow.Entry(TrackPanelLayout.SECTION_SUBTITLE, subtitleSummary, KIND_SUBTITLES, 0))
    if (audioSummary != null) {
        add(SheetRow.Entry(TrackPanelLayout.SECTION_AUDIO, audioSummary, KIND_AUDIO, 0))
    }
    if (actions.isNotEmpty()) {
        add(SheetRow.Header(TrackPanelLayout.SECTION_TUNING))
        actions.forEachIndexed { index, action ->
            add(SheetRow.Entry(action.label, action.detail, KIND_TUNING, index))
        }
    }
}

/**
 * 主面板从上到下的**行序**（纯函数，单测钉的就是这一条）：标题行写成 `#标题`，可选行就是它的标签。
 *
 * 由 [mainRows] 自己推出来，所以面板画的和测试断言的是同一份顺序 —— 把某一段挪走、或者把
 * 字幕/音轨又塞回动作行下面，这个测试立刻红。
 */
internal fun mainRowOutline(
    actions: List<SheetAction>,
    subtitleSummary: String,
    audioSummary: String?,
): List<String> = mainRows(actions, subtitleSummary, audioSummary).map { row ->
    when (row) {
        is SheetRow.Header -> "#" + row.text
        is SheetRow.Entry -> row.label
    }
}

/** 字幕二级页：关闭字幕 + 全部字幕轨（当前那条打「当前」）。 */
private fun subtitlePageRows(streams: List<MediaStreamDto>, picked: Int): List<SheetRow> = buildList {
    add(SheetRow.Header(TrackPanelLayout.SECTION_SUBTITLE))
    add(
        SheetRow.Entry(
            label = TrackPanelLayout.SUBTITLE_OFF,
            detail = "不显示字幕",
            kind = KIND_SUBTITLE_OFF,
            position = -1,
            current = picked < 0,
        ),
    )
    streams.forEachIndexed { index, stream ->
        add(
            SheetRow.Entry(
                label = labelOf(stream),
                detail = subtitleDetail(stream),
                kind = KIND_SUBTITLE_TRACK,
                position = index,
                current = index == picked,
            ),
        )
    }
}

/** 音轨二级页：全部音轨（当前那条打「当前」）。 */
private fun audioPageRows(streams: List<MediaStreamDto>, picked: Int): List<SheetRow> = buildList {
    add(SheetRow.Header(TrackPanelLayout.SECTION_AUDIO))
    streams.forEachIndexed { index, stream ->
        add(
            SheetRow.Entry(
                label = labelOf(stream),
                detail = audioDetail(stream),
                kind = KIND_AUDIO_TRACK,
                position = index,
                current = index == picked,
            ),
        )
    }
}

/**
 * 字幕 / 音轨 / 播放微调面板，两层结构（见 [TrackPanelLayout]）。
 *
 * 交互（与改动前一致，只是多了一层返回）：
 *  - ↑ ↓ 在当前页的行之间走；← → 只在"播放微调"的动作行上吃一格（倍速/步长/缩放/延迟），
 *    其余行不吃，方向键也就不会漏到下面的播放器上去进退画面；
 *  - 确定：动作行进一格/循环，轨道行"进入二级页"，二级页里选中一条就应用并回到主面板；
 *  - 返回：二级页里回主面板（焦点落回刚才那一行），主面板里关面板。
 *
 * 落点：主面板停在**第一条动作行**（也就是"倍速"），所以"进面板 → 播放微调"是零步而不是滚一段。
 */
@Composable
internal fun TracksSheet(
    subtitleStreams: List<MediaStreamDto>,
    audioStreams: List<MediaStreamDto>,
    /** 当前字幕下标（-1 = 关闭）；主面板那一行显示它，二级页也用它标「当前」。 */
    subtitlePicked: Int,
    /** 当前音轨下标（-1 = 没算出来）。 */
    audioPicked: Int,
    hint: String?,
    onDisableSubtitles: () -> Unit,
    onSelectSubtitle: (Int) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onClose: () -> Unit,
    actions: List<SheetAction> = emptyList(),
) {
    /** 动作行的反馈（"倍速 1.5x" / "音频延迟 +40 ms"）；字幕选择失败仍然走外层的 [hint]。 */
    var actionHint by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(SheetPage.MAIN) }

    val subtitleSummary = remember(subtitleStreams, subtitlePicked) {
        when {
            subtitleStreams.isEmpty() -> TrackPanelLayout.NO_SUBTITLE_TRACKS
            subtitlePicked < 0 -> TrackPanelLayout.SUBTITLE_OFF
            // 记忆里的下标可能比这一次的轨道数大（换了版本/片源）：认不出来就按"关闭"回显，
            // 不在面板上抛越界。
            else -> subtitleStreams.getOrNull(subtitlePicked)?.let { labelOf(it) }
                ?: TrackPanelLayout.SUBTITLE_OFF
        }
    }
    val audioSummary = remember(audioStreams, audioPicked) {
        when {
            audioStreams.isEmpty() -> null
            audioPicked < 0 -> TrackPanelLayout.NO_AUDIO_TRACKS
            else -> audioStreams.getOrNull(audioPicked)?.let { labelOf(it) }
                ?: TrackPanelLayout.NO_AUDIO_TRACKS
        }
    }

    // rows 的 key 必须按**值**比较：actions 每次重组都是新 List（里面的 lambda 引用每次也不同），
    // 用它当 key 会让 rows 每 200~300ms 重建一次 —— 而选中项是按行身份记的，重建不会丢选中。
    val actionsKey = actions.joinToString("|") { action -> action.label + "=" + action.detail }
    val sheets = remember(subtitleStreams, audioStreams, subtitlePicked, audioPicked, actionsKey) {
        Triple(
            mainRows(actions, subtitleSummary, audioSummary),
            subtitlePageRows(subtitleStreams, subtitlePicked),
            audioPageRows(audioStreams, audioPicked),
        )
    }
    val rows: List<SheetRow> = when (page) {
        SheetPage.MAIN -> sheets.first
        SheetPage.SUBTITLES -> sheets.second
        SheetPage.AUDIO -> sheets.third
    }
    val selectable = remember(rows) { rows.indices.filter { index -> rows[index] is SheetRow.Entry } }

    // 每页各记一份选中键：从二级页回来，主面板那份还在原来那一行上。
    var mainKey by remember { mutableStateOf<String?>(null) }
    var subKey by remember { mutableStateOf<String?>(null) }
    val activeKey = if (page == SheetPage.MAIN) mainKey else subKey

    /**
     * 当前页的默认落点：
     *  - 主面板：**第一条动作行**（"倍速"），不落在「字幕」那一行上——那样"进面板 → 连按两下确定"
     *    就变成了"进字幕二级页再选条字幕"，不是打开面板该有的后果。字幕/音轨排在最上面之后这个
     *    落点仍然成立：两段在一屏内同时可见，光标停在倍速上，"往下"也照样能先走到轨道那两行；
     *  - 二级页：**当前生效的那一条**（用户进来就是为了改它），没有就第一条。
     */
    val defaultRow = remember(rows, page) {
        val current = rows.indexOfFirst { row -> (row as? SheetRow.Entry)?.current == true }
        val tuning = if (page == SheetPage.MAIN) {
            rows.indexOfFirst { row -> (row as? SheetRow.Entry)?.kind == KIND_TUNING }
        } else {
            -1
        }
        when {
            current >= 0 -> current
            tuning >= 0 -> tuning
            else -> selectable.firstOrNull() ?: 0
        }
    }
    val selectedRow = selectable.firstOrNull { rowKey(rows[it]) == activeKey } ?: defaultRow

    /** True while OK is held on the sheet: the selected row dips and nothing is applied yet. */
    var pressed by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val frameHost = rememberFocusFrameController()
    val density = LocalDensity.current

    /**
     * 把选中行带进视口：**已完整可见就一个滚动命令都不发**，被裁了才走最小必要位移。
     *
     * 老写法是每次选中都 `animateScrollToItem(selectedRow)` —— 它把选中行钉在列表**顶端**（真机日志里
     * 滚动偏移每次都变成"下一项 / 0"），于是往下选时框一直贴在面板顶上、内容往上抽，只有滚到底、
     * 钉不动了才恢复。这里换成"按当前布局算还差多少"，框与行在滚动中逐帧贴合，不会跳。
     */
    suspend fun revealSelected(index: Int) {
        val info = listState.layoutInfo
        val padPx = with(density) { SheetListPad.toPx() }
        val row = info.visibleItemsInfo.firstOrNull { it.index == index }
        val delta = sheetRevealDelta(
            rowOffset = row?.offset,
            rowSize = row?.size,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset,
            padPx = padPx,
        )
        if (delta != null) {
            if (delta != 0f) runCatching { listState.animateScrollBy(delta) }
            return
        }
        // 目标行还没进组合（在另一屏之外）：按索引滚一次，贴它**进来的那一边**，不贴顶。
        val entrySize = info.visibleItemsInfo.firstOrNull { rows.getOrNull(it.index) is SheetRow.Entry }?.size ?: 0
        val offset = sheetJumpScrollOffset(
            targetIndex = index,
            firstVisibleIndex = info.visibleItemsInfo.firstOrNull()?.index ?: 0,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset,
            entrySizePx = entrySize,
            padPx = padPx,
        )
        runCatching { listState.animateScrollToItem(index, offset) }
    }

    fun setKey(key: String) {
        if (page == SheetPage.MAIN) mainKey = key else subKey = key
    }

    fun moveBy(delta: Int) {
        if (selectable.isEmpty()) return
        val cursor = selectable.indexOf(selectedRow).let { if (it < 0) 0 else it }
        setKey(rowKey(rows[selectable[(cursor + delta + selectable.size) % selectable.size]]))
    }

    fun openPage(target: SheetPage) {
        page = target
        // 进二级页先落在"当前那一条"上（不是第一条）：用户是来改它的。
        subKey = when (target) {
            SheetPage.SUBTITLES -> if (subtitlePicked < 0) {
                keyOf(KIND_SUBTITLE_OFF, -1)
            } else {
                keyOf(KIND_SUBTITLE_TRACK, subtitlePicked)
            }

            SheetPage.AUDIO -> keyOf(KIND_AUDIO_TRACK, audioPicked.coerceAtLeast(0))
            SheetPage.MAIN -> mainKey
        }
    }

    fun choose(rowIndex: Int) {
        val row = rows.getOrNull(rowIndex) as? SheetRow.Entry ?: return
        when (row.kind) {
            KIND_TUNING -> actionHint = actions.getOrNull(row.position)?.choose()
            KIND_SUBTITLES -> openPage(SheetPage.SUBTITLES)
            KIND_AUDIO -> openPage(SheetPage.AUDIO)
            // 二级页里选中就落地，并立刻回到主面板（焦点还停在"字幕"/"音轨"那一行上，
            // 那一行的 detail 已经换成了新选中的轨 —— 回显就在原地）。
            KIND_SUBTITLE_OFF -> {
                onDisableSubtitles()
                page = SheetPage.MAIN
            }

            KIND_SUBTITLE_TRACK -> {
                if (row.position >= 0) onSelectSubtitle(row.position)
                page = SheetPage.MAIN
            }

            KIND_AUDIO_TRACK -> {
                if (row.position >= 0) onSelectAudio(row.position)
                page = SheetPage.MAIN
            }
        }
    }

    /**
     * 左右键：只在动作行上吃（delta = -1/+1）。返回 true 表示这一下已被面板消化 ——
     * 否则方向键会漏到下面的播放器，面板开着的时候画面就开始进退。
     */
    fun adjustSelected(delta: Int): Boolean {
        val row = rows.getOrNull(selectedRow) as? SheetRow.Entry ?: return false
        if (row.kind != KIND_TUNING) return false
        val action = actions.getOrNull(row.position) ?: return true
        action.adjust?.let { adjust -> actionHint = adjust(delta) }
        return true
    }

    LaunchedEffect(page, selectedRow) {
        // 等这一帧的组合与布局落地再量：换页时 layoutInfo 还停在上一页的行上，量出来的偏移是别人的。
        withFrameNanos { }
        revealSelected(selectedRow)
    }

    val pageTitle = if (page == SheetPage.MAIN) {
        TrackPanelLayout.TITLE
    } else {
        TrackPanelLayout.pageTitle(subtitles = page == SheetPage.SUBTITLES)
    }
    val keyHint = if (page == SheetPage.MAIN) {
        "↑ ↓ 选择 · ← → 微调 · 确定 应用/进入 · 返回 关闭"
    } else {
        "↑ ↓ 选择 · 确定 应用 · 返回 上一层"
    }

    FocusableOverlay(
        onKey = { event ->
            when (event.key) {
                Key.DirectionUp -> {
                    moveBy(-1)
                    true
                }

                Key.DirectionDown -> {
                    moveBy(1)
                    true
                }

                Key.DirectionLeft -> adjustSelected(-1)
                Key.DirectionRight -> adjustSelected(1)

                // Press reacts, release commits: the row dips here, choose() runs on the KeyUp.
                Key.DirectionCenter, Key.Enter -> {
                    pressed = true
                    true
                }

                Key.Back -> {
                    // 二级页里返回 = 回主面板（焦点落在进二级页的那一行上），主面板里返回 = 关面板。
                    if (page == SheetPage.MAIN) onClose() else page = SheetPage.MAIN
                    true
                }

                else -> false
            }
        },
        onKeyUp = { event ->
            when (event.key) {
                Key.DirectionCenter, Key.Enter -> {
                    val wasPressed = pressed
                    pressed = false
                    if (wasPressed) choose(selectedRow)
                    true
                }

                else -> false
            }
        },
    ) {
        // 面板自己的焦点框宿主（局部）：控制器随本面板建立、随本面板销毁，框不会活到面板之外。
        //  · overlay 必须是这个 Box 的最后一个子节点 —— 画在行之上，且和内容同一个 provider 作用域；
        //  · Box 必须与页面根同原点：FocusFrameOverlay 是 Canvas(Modifier.fillMaxSize())，按 **root 坐标**
        //    画框（上报端 wbFocusableFrame 用 localToRoot 量矩形）。把 Box 收窄到面板那一块，每一帧都会
        //    整体偏移一个"面板左上角"，框直接跑到屏幕外。
        //  · 框也画不到视频上：控制器是面板新造的，只有面板里的行会上报目标，目标以外没有任何绘制。
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalFocusFrameController provides frameHost) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // 一屏内一定看得见首项：整块面板先按可用高度收口，列表再吃掉剩下的空间（weight），
                    // 于是 480dp 那一列永远不会被内容顶出屏幕上边缘 —— 主面板如此，轨道很多的二级页更是
                    // 如此（多的行在列表里滚，顶栏和"返回 上一层"那行提示始终在位）。
                    val panelMaxHeight = maxHeight * 0.92f
                    Column(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = WbDimens.ScreenPadH)
                            .width(480.dp)
                            .heightIn(max = panelMaxHeight)
                            .clip(RoundedCornerShape(20.dp))
                            .background(WbColor.Surface2)
                            .padding(vertical = 22.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 26.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(pageTitle, style = WbType.Section, color = WbColor.TextPrimary)
                            Spacer(Modifier.width(12.dp))
                            Text(keyHint, style = WbType.Caption, color = WbColor.TextTertiary)
                        }
                        Spacer(Modifier.height(14.dp))
                        // contentPadding：焦点框比行边界再多出 5.25dp（外扩 4dp + 2.5dp 描边的一半），
                        // LazyColumn 会按视口裁，首/末行要靠这点余量才能把框画全（6dp = 4dp + 1.25dp + 余量）。
                        TrackRowList(
                            rows = rows,
                            selectedRow = selectedRow,
                            pressed = pressed,
                            listState = listState,
                        )
                        Spacer(Modifier.height(10.dp))
                        // 音频延迟那一项的边界说明（需求：仅 MPV 生效的说明保留一行小字）。
                        Row(Modifier.padding(horizontal = 26.dp)) {
                            Text(
                                text = "音频延迟只有 MPV 引擎生效（ExoPlayer 没有对应参数）",
                                style = WbType.Caption,
                                color = WbColor.TextTertiary,
                            )
                        }
                        val shownHint = actionHint ?: hint
                        if (!shownHint.isNullOrBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.padding(horizontal = 26.dp)) {
                                Text(shownHint, style = WbType.Caption, color = WbColor.Danger)
                            }
                        }
                    }
                }
                FocusFrameOverlay()
            }
        }
    }
}

/** 面板里一行动作/轨道的圆角：`wbFocusableFrame` 的框按同一个圆角外扩 4dp。 */
private val SheetRowCorner = 10.dp

/**
 * 列表上下留白：焦点框比行边界多出 5.25dp（外扩 4dp + 2.5dp 描边的一半），留 6dp 余量后
 * 首/末行的框才不会被 LazyColumn 按视口裁掉。**同一个数**也是贴合判据里的 pad —— 两处一旦分叉，
 * 要么框被裁，要么每次选中都白滚一小段。
 */
private val SheetListPad = 6.dp

/**
 * 选中行的贴合量（**纯函数**）：null = 这一行还没进组合（连量都量不到），其余是"刚好露出"的最小位移（px）。
 *
 * 与详情页 [verticalRevealDelta] 同一份契约（已完整可见 → 0 → 调用点一个滚动命令都不发），
 * 这里只是把"行没进组合"这一档显式抬成 null，让调用点去走按索引的那一次滚动 ——
 * **任何情况下都不会把行钉到视口顶端**。
 */
internal fun sheetRevealDelta(
    rowOffset: Int?,
    rowSize: Int?,
    viewportStart: Int,
    viewportEnd: Int,
    padPx: Float,
): Float? {
    if (rowOffset == null || rowSize == null) return null
    return verticalRevealDelta(
        offset = rowOffset.toFloat(),
        size = rowSize.toFloat(),
        viewportStart = viewportStart.toFloat(),
        viewportEnd = viewportEnd.toFloat(),
        padPx = padPx,
    )
}

/**
 * 目标行还没进组合时，`animateScrollToItem` 的落点（**纯函数**，px）。
 *
 * `LazyListState` 的 scrollOffset 约定：0 = 行顶对齐视口顶，正数 = 再往前滚（行被推出上缘），
 * 所以"贴下缘进来"是**负数**。往下选的行从下面进来就贴下缘、往上选的行贴上缘 —— 与老写法
 * （永远 0、永远钉顶）的区别就在这里。行高未知或比视口还高时退回 0（对齐上缘，与系统一致）。
 */
internal fun sheetJumpScrollOffset(
    targetIndex: Int,
    firstVisibleIndex: Int,
    viewportStart: Int,
    viewportEnd: Int,
    entrySizePx: Int,
    padPx: Float,
): Int {
    if (targetIndex <= firstVisibleIndex) return 0
    val height = viewportEnd - viewportStart
    val inset = (height - padPx - entrySizePx).toInt()
    return if (entrySizePx <= 0 || inset <= 0) 0 else -inset
}

/**
 * 当前页那一段可滚的行。抽出来只为一处约束：它必须**吃剩余高度**（weight），而不是先按内容要
 * 520dp 再把顶栏挤出屏幕。
 */
@Composable
private fun ColumnScope.TrackRowList(
    rows: List<SheetRow>,
    selectedRow: Int,
    pressed: Boolean,
    listState: LazyListState,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .weight(1f, fill = false)
            .heightIn(max = 520.dp),
        contentPadding = PaddingValues(vertical = SheetListPad),
    ) {
        itemsIndexed(rows) { index, row ->
            when (row) {
                is SheetRow.Header -> Text(
                    text = row.text,
                    style = WbType.Caption,
                    color = WbColor.TextTertiary,
                    modifier = Modifier.padding(start = 26.dp, end = 26.dp, top = 10.dp, bottom = 6.dp),
                )

                is SheetRow.Entry -> {
                    val isSelected = index == selectedRow
                    val rowShape = RoundedCornerShape(SheetRowCorner)
                    // 焦点视觉走全站唯一的入口 wbFocusableFrame（与详情页抽屉、设置页行同一圈玻璃框）。
                    // 白底焦点填充已经删掉：行底色**恒为白 8%**，焦点只由那一圈框表达，行本身不变白。
                    val focusKey = remember { Any() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .wbScaleTo(if (isSelected && pressed) 0.97f else 1f)
                            .padding(horizontal = 14.dp, vertical = 3.dp)
                            .wbFocusableFrame(focusKey, SheetRowCorner, 1f, isSelected)
                            .clip(rowShape)
                            .background(WbSoftFill)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = row.label,
                            style = WbType.Body,
                            color = WbColor.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (row.detail.isNotBlank()) {
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = row.detail,
                                style = WbType.Caption,
                                color = WbColor.TextTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}
