package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.screens.player.subtitleFormatTag
import java.util.Locale

/**
 * 「片源 / 字幕 / 音轨」三列抽屉的**纯数据**部分：没有 Android、没有 Composable，
 * 所以"当前值怎么拼、第几项是当前项、选中之后落到哪个下标"这几件事都能在 JVM 上逐条钉住。
 *
 * 三列的顺序就是屏幕上的顺序：左 = 片源、中 = 字幕、右 = 音轨（见 [DrawerColumn] 的声明顺序，
 * [DrawerModel.columns] 直接按它排列，UI 不再自己排一遍）。
 */

/** 抽屉的三列。声明顺序 = 从左到右的显示顺序。 */
enum class DrawerColumn(val title: String) {
    Source("片源"),
    Subtitle("字幕"),
    Audio("音轨"),
}

/** 字幕列的第 0 项固定是「关闭字幕」（需求第 5 条）。 */
internal const val SUBTITLES_OFF_LABEL = "关闭字幕"
private const val SUBTITLES_OFF_DETAIL = "不显示字幕"

/** 没有可选片源 / 音轨时的当前值。 */
internal const val DRAWER_NO_SOURCE = "暂无片源"
internal const val DRAWER_NO_AUDIO = "无音轨"

/**
 * 展开后的一行可选项。
 *
 * @param position 列内 0 基序号，也是 [applyDrawerPick] 认的坐标（字幕列的 0 = 关闭字幕）。
 * @param label 主行文案；[detail] 是次行（分辨率/码率、内嵌外挂/格式、语言/声道/编码）。
 * @param current 是不是**当前正在生效**的那一项：抽屉任何时候都要能一眼看出"现在用的是哪个"。
 */
data class DrawerOption(
    val position: Int,
    val label: String,
    val detail: String,
    val current: Boolean,
)

/**
 * 一列的显示状态：恒定两行（标题 + 当前值），展开时多一份可选项。
 *
 * [expandable] 为 false 时这一列**置灰且不可展开**：单版本片源、没有字幕轨、只有一条音轨，
 * 都属于"没有第二个选项可选"，展开一个只有一项的列表只是给用户多按一次确定。
 */
data class DrawerColumnState(
    val column: DrawerColumn,
    val value: String,
    val options: List<DrawerOption>,
    val expandable: Boolean,
) {
    val title: String get() = column.title
}

/** 三列的整体状态；[columns] 的次序就是显示次序。 */
data class DrawerModel(val columns: List<DrawerColumnState>) {

    fun column(column: DrawerColumn): DrawerColumnState =
        columns.firstOrNull { it.column == column }
            ?: DrawerColumnState(column, "", emptyList(), expandable = false)

    val source: DrawerColumnState get() = column(DrawerColumn.Source)
    val subtitle: DrawerColumnState get() = column(DrawerColumn.Subtitle)
    val audio: DrawerColumnState get() = column(DrawerColumn.Audio)
}

/**
 * 三列当前选中的下标快照（-1 = 关闭字幕 / 没有可选音轨）。
 *
 * 只描述"选了什么"，不持有数据：从 DTO 列表到这份快照的推导在 [buildDrawerModel]，
 * 反向的"选中之后变成什么"在 [applyDrawerPick]，两个方向都是纯函数。
 */
data class DrawerSelection(
    val source: Int = 0,
    val subtitle: Int = -1,
    val audio: Int = -1,
)

/**
 * 拼一份三列模型。
 *
 * @param sourceIndex 当前片源下标（越界 = 没有片源）
 * @param subtitleIndex 当前字幕在 [subtitles] 里的下标；-1 = 关闭字幕
 * @param audioIndex 当前音轨在 [audio] 里的下标；-1 = 没有可选音轨
 */
internal fun buildDrawerModel(
    sources: List<MediaSourceDto>,
    sourceIndex: Int,
    subtitles: List<MediaStreamDto>,
    subtitleIndex: Int,
    audio: List<MediaStreamDto>,
    audioIndex: Int,
): DrawerModel {
    val currentSource = sources.getOrNull(sourceIndex)
    val currentSubtitle = subtitles.getOrNull(subtitleIndex)
    val currentAudio = audio.getOrNull(audioIndex)
    val subtitleOptions = ArrayList<DrawerOption>(subtitles.size + 1)
    // 「关闭字幕」永远是第 0 项：字幕列的第一项就是"不要字幕"，排在所有真实轨道之前。
    subtitleOptions += DrawerOption(
        position = 0,
        label = SUBTITLES_OFF_LABEL,
        detail = SUBTITLES_OFF_DETAIL,
        current = subtitleIndex < 0,
    )
    subtitles.forEachIndexed { position, stream ->
        subtitleOptions += DrawerOption(
            position = position + 1,
            label = streamLabel(stream),
            detail = subtitleDetail(stream),
            current = position == subtitleIndex,
        )
    }
    // 只有 1 个版本 = 没有第二个可选项：列置灰、不可展开，选项列表也留空
    // （"展开一个只有一项的列表"只是让用户多按一次确定）。当前版本名照常显示。
    val sourceExpandable = sources.size > 1
    val audioExpandable = audio.size > 1
    val subtitleExpandable = subtitles.isNotEmpty()
    return DrawerModel(
        columns = listOf(
            DrawerColumnState(
                column = DrawerColumn.Source,
                // 收起状态下列头这一行就是"当前播的是哪一版"（不加「（当前）」后缀：列头本身就
                // 是当前值，后缀只会把名字顶宽）。展开后当前项由 DrawerOption.current 标出。
                value = currentSource?.let { sourceLabel(it) } ?: DRAWER_NO_SOURCE,
                options = if (sourceExpandable) {
                    sources.mapIndexed { position, source ->
                        DrawerOption(position, sourceLabel(source), sourceDetail(source), position == sourceIndex)
                    }
                } else {
                    emptyList()
                },
                expandable = sourceExpandable,
            ),
            DrawerColumnState(
                column = DrawerColumn.Subtitle,
                value = currentSubtitle?.let { subtitleValueOf(it) } ?: SUBTITLES_OFF_LABEL,
                // 一条字幕轨都没有时"关闭字幕"是唯一选项 = 没得选，列表同样留空。
                options = if (subtitleExpandable) subtitleOptions else emptyList(),
                // 有字幕轨就一定可展开：哪怕只有一条，也还要能选回「关闭字幕」。
                expandable = subtitleExpandable,
            ),
            DrawerColumnState(
                column = DrawerColumn.Audio,
                value = currentAudio?.let { audioValueOf(it) } ?: DRAWER_NO_AUDIO,
                options = if (audioExpandable) {
                    audio.mapIndexed { position, stream ->
                        DrawerOption(position, streamLabel(stream), audioDetail(stream), position == audioIndex)
                    }
                } else {
                    emptyList()
                },
                expandable = audioExpandable,
            ),
        ),
    )
}

/** 取数中 / 取数失败的占位模型：三列都只有一行说明，谁也不能展开。 */
internal fun pendingDrawerModel(value: String): DrawerModel = DrawerModel(
    listOf(
        DrawerColumnState(DrawerColumn.Source, value, emptyList(), expandable = false),
        DrawerColumnState(DrawerColumn.Subtitle, value, emptyList(), expandable = false),
        DrawerColumnState(DrawerColumn.Audio, value, emptyList(), expandable = false),
    ),
)

/**
 * 展开某一列时的初始光标：停在**当前项**上，而不是每次都从第一项开始。
 *
 * 关闭字幕是字幕列的第 0 项，所以它天然落在 0；找不到当前项（数据刚变过）时退回 0。
 */
internal fun currentOptionIndex(options: List<DrawerOption>): Int {
    val at = options.indexOfFirst { it.current }
    return if (at >= 0) at else 0
}

/**
 * 在 [column] 列里选中第 [position] 项之后的新快照。
 *
 * 规则只有两条：字幕列的 0 是「关闭字幕」（= -1），其余列用序号本身；越界一律夹到合法范围。
 * 抽成纯函数是为了让"关闭字幕"与"第 k 条字幕"之间的 ±1 偏移只在一处出现。
 */
internal fun applyDrawerPick(
    selection: DrawerSelection,
    column: DrawerColumn,
    position: Int,
    sourceCount: Int,
    subtitleCount: Int,
    audioCount: Int,
): DrawerSelection = when (column) {
    DrawerColumn.Source -> selection.copy(source = clampPosition(position, sourceCount))
    DrawerColumn.Subtitle ->
        selection.copy(subtitle = if (position <= 0) -1 else clampPosition(position - 1, subtitleCount))

    // 音轨列没有"关闭"这一项：列表为空就是没有可选音轨，保持 -1。
    DrawerColumn.Audio ->
        selection.copy(audio = if (audioCount <= 0) -1 else clampPosition(position, audioCount))
}

/** 下标夹到 0 until count；count <= 0 时退回 0（没有可选项时不越界、也不抛）。 */
internal fun clampPosition(position: Int, count: Int): Int =
    if (count <= 0) 0 else position.coerceIn(0, count - 1)

/**
 * 字幕列的当前值：服务器给的 DisplayTitle（真实服务器上通常已经带 ASS / SRT 后缀），
 * 没带格式标签时补上——需求要的是「简体中文 ASS」这种一眼能分辨格式的写法。
 */
internal fun subtitleValueOf(stream: MediaStreamDto): String {
    val base = streamLabel(stream)
    val tag = subtitleFormatTag(stream)
    if (tag.isBlank() || base.contains(tag, ignoreCase = true)) return base
    return base + " " + tag
}

/** 音轨列的当前值：DisplayTitle 优先，缺失时拼「语言 编码 声道」（例如 English EAC3 5.1）。 */
internal fun audioValueOf(stream: MediaStreamDto): String {
    val title = stream.displayTitle
    if (!title.isNullOrBlank()) return title
    val parts = ArrayList<String>(3)
    stream.language?.takeIf { it.isNotBlank() }?.let { parts += it }
    stream.codec?.takeIf { it.isNotBlank() }?.let { parts += it.uppercase(Locale.US) }
    channelsOf(stream).takeIf { it.isNotBlank() }?.let { parts += it }
    return if (parts.isEmpty()) "轨道 " + (stream.index + 1) else parts.joinToString(" ")
}

// ------------------------------------------------------------------ 交互状态机（纯 Kotlin，没 Compose）

/**
 * 三列抽屉的交互状态：**哪一列展开着** + 列内光标停在第几项。
 *
 * 只描述"屏幕此刻该长什么样"，不含 Compose：确定 / 上下 / 换列 / 收起都是这个类型的纯函数变换。
 * 于是"按确定能不能展开"、"到头会不会跑出去"、"选完是不是立刻收回"这几件事都能在 JVM 上逐条钉住，
 * 不需要真机、也不需要 instrumented 测试。
 */
data class DrawerInteraction(
    /** 展开中的列；null = 三列都收起。同一时刻最多一列展开。 */
    val expanded: DrawerColumn? = null,
    /** 列内光标（0 基，对应 [DrawerColumnState.options] 的下标）；只在 [expanded] 非空时有意义。 */
    val cursor: Int = 0,
) {
    fun isOpen(column: DrawerColumn): Boolean = expanded == column

    /** 收起（返回键 / 换列 / 焦点离开抽屉）。 */
    fun close(): DrawerInteraction = DrawerInteraction()
}

/** 一次写入：某一列的第 [position] 项（字幕列的 0 = 关闭字幕）。 */
data class DrawerPick(val column: DrawerColumn, val position: Int)

/** 确定键的结果：新状态 + 可能要写回的选择（展开时没有选择，收起/选中时没有别的动作）。 */
data class DrawerConfirm(val state: DrawerInteraction, val pick: DrawerPick? = null)

/**
 * 确定键：未展开 → 展开这一列，光标停在当前项；已展开 → 选中光标那一项并收回。
 *
 * 不可展开的列（单版本片源 / 没有字幕轨 / 单音轨）**原样返回**：置灰的列按确定没有任何反应，
 * 但焦点仍然落在上面（焦点链不能缺一个落点）。
 */
internal fun DrawerInteraction.confirm(model: DrawerModel, column: DrawerColumn): DrawerConfirm {
    if (expanded != column) return DrawerConfirm(open(model, column))
    // 数据刚换代、列表已经空了：只收起，不写入任何东西。
    val option = model.column(column).options.getOrNull(cursor)
        ?: return DrawerConfirm(DrawerInteraction())
    return DrawerConfirm(DrawerInteraction(), DrawerPick(column, option.position))
}

/** 展开某一列：光标落在**当前项**上（字幕列因此天然落在「关闭字幕」或当前那条字幕）。 */
internal fun DrawerInteraction.open(model: DrawerModel, column: DrawerColumn): DrawerInteraction {
    val card = model.column(column)
    if (!card.expandable || card.options.isEmpty()) return this
    return DrawerInteraction(expanded = column, cursor = currentOptionIndex(card.options))
}

/** 列内上下移光标：到头即停（不循环、不把焦点漏到列外）。 */
internal fun DrawerInteraction.move(
    model: DrawerModel,
    column: DrawerColumn,
    delta: Int,
): DrawerInteraction {
    if (expanded != column) return this
    val options = model.column(column).options
    if (options.isEmpty()) return this
    return copy(cursor = (cursor + delta).coerceIn(0, options.lastIndex))
}

// ------------------------------------------------------------------ 尺寸（纯函数）

/** 每列宽度相对"改动前三列等分"的倍率：横向缩短三分之一。 */
internal const val DRAWER_COLUMN_WIDTH_RATIO = 2f / 3f

/**
 * 一列的宽度（dp）：先按"内容区宽度减掉列间距后三列等分"还原**改动前**的列宽，再取 2/3。
 *
 * 三列仍并排、列间距不变、整体左对齐内容区左边界 —— 剩下那 1/3 就是右侧的空白，
 * 不用来填充整行（需求 A2）。
 */
internal fun drawerColumnWidthDp(contentWidthDp: Float, gapDp: Float, count: Int = 3): Float {
    if (count <= 0 || contentWidthDp <= 0f) return 0f
    val evenShare = (contentWidthDp - gapDp * (count - 1)) / count
    return (evenShare * DRAWER_COLUMN_WIDTH_RATIO).coerceAtLeast(0f)
}
