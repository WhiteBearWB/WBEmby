package com.whitebear.emby.ui.screens.detail

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.currentPlaybackPrefsOrNull
import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.core.net.WbLog
import com.whitebear.emby.ui.screens.player.DefaultSubtitle
import com.whitebear.emby.ui.screens.player.SUBTITLE_SOURCE_DETAIL
import com.whitebear.emby.ui.screens.player.SourceMemory
import com.whitebear.emby.ui.screens.player.TrackMemoryCodec
import com.whitebear.emby.ui.screens.player.TrackMemoryKey
import com.whitebear.emby.ui.screens.player.TrackMemoryLookup
import com.whitebear.emby.ui.screens.player.TrackPick
import com.whitebear.emby.ui.screens.player.pickMediaSource
import com.whitebear.emby.ui.screens.player.subtitleCandidateSetOf
import com.whitebear.emby.ui.screens.player.subtitleCandidatesLog
import com.whitebear.emby.ui.screens.player.subtitleChoices
import com.whitebear.emby.ui.screens.player.sourceMemoryOf
import com.whitebear.emby.ui.screens.player.sourcePreferenceOf
import com.whitebear.emby.ui.screens.player.subtitleFormatTag
import com.whitebear.emby.ui.screens.player.trackMemoryMigratedLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 详情页三列抽屉（片源 / 字幕 / 音轨）的取数、选择与记忆：只认仓库既有的
 * [com.whitebear.emby.core.data.EmbyRepository.playbackInfo]，不新造接口。
 * 三列都从这个响应的 MediaSources 里取。
 *
 * 选择状态**在这里**（[selection]）：抽屉是页面的一部分而不是弹层，所以"现在选的是哪一版 /
 * 哪条字幕 / 哪条音轨"必须活得比任何一次展开更久，并且每选一次就立刻落进 choice.itemId。
 * 落盘的那一份就是播放器开播时读的那一份（[rememberedChoice]），所以抽屉里显示的值与
 * 「开始播放」真正用的值不可能分叉——两者共用同一条链路，没有第二套存储。
 *
 * 默认选中规则（记忆优先，其次服务器默认，最后第一项）：
 *  - 片源：本集的临时覆盖 → 本季记忆（id → 画质+分辨率 → 分辨率 → 画质 → 标签）→ 第一个源。
 *    判定与播放器共用 [pickMediaSource]，所以抽屉片源列**列头显示的那个名字**就是真的会被开播的那一版；
 *  - 音轨：上次选择 → 服务器 IsDefault 轨 → 第一条；
 *  - 字幕：上次选择（含"关闭字幕"）→ 服务器 IsDefault 轨 → 关闭字幕。
 *
 * 版本（片源）记忆的写入时机是 **C2**：
 *  - 某一季**第一次播放**时由播放器把那一场实际用的那一版记下来
 *    （[com.whitebear.emby.ui.screens.player.SeasonSourceMemory]），本季已经有记忆就不再自动覆盖；
 *  - 抽屉里换一版默认只写 [episodeSourceOverrides]（会话内、离开详情页失效），不会把"只想改这一集"
 *    变成"整季都改了"；
 *  - 唯一的例外是 [drawerPickWritesSeasonMemory]：这一集**还没有播放进度**时，抽屉里选的那一版直接写成本季
 *    记忆 —— C2 之后这是用户唯一能改本季偏好的入口，靠的是既有的选中动作，不新增按钮、不新增行。
 *
 * 长按 OK 那个"记住本季此版本"的入口已经删掉（用户明确改成 C2）：确定键在抽屉里只有短按一种语义。
 */
internal class PlaybackOptionsState(
    private val context: Context,
    val itemId: String,
    /**
     * 轨道/版本记忆的键（[com.whitebear.emby.ui.screens.player.TrackMemoryKey]）：剧集 = **同一季**共享，
     * 电影 = 条目。旧键在 [TrackMemoryKey.Keys.legacy] 里只读，命中后由 [load] 迁移到新键。
     */
    private val memoryKeys: TrackMemoryKey.Keys = TrackMemoryKey.Keys(""),
    /**
     * 落盘用的协程作用域（页面自己的 rememberCoroutineScope）：写记忆是 suspend 的偏好更新，
     * 不能占住主线程。为 null 时只更新屏幕状态、不落盘（JVM 侧没有偏好存储时也不会崩）。
     */
    private val scope: CoroutineScope? = null,
    /**
     * 这一集已经看到哪儿（0 = 没看过）。只给"抽屉里改片源要不要写成本季记忆"这个判据用：
     * 没看过的那一集改版本 = 定这一季的偏好；看过的那一集改版本 = 只看这一次
     * （见 [drawerPickWritesSeasonMemory]）。
     */
    private val playbackPositionTicks: Long = 0L,
) {

    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var sources by mutableStateOf<List<MediaSourceDto>>(emptyList())
        private set

    /** 当前片源下标（sources 内的顺序号）。 */
    var sourceIndex by mutableStateOf(0)
        private set

    /** 当前音轨在该片源 Audio 轨列表内的顺序号；-1 = 没有可选音轨。 */
    var audioIndex by mutableStateOf(-1)
        private set

    /** 当前字幕在该片源 Subtitle 轨列表内的顺序号；-1 = 关闭字幕。 */
    var subtitleIndex by mutableStateOf(-1)
        private set

    /** 本季的版本记忆（读一次，[load] 里刷新）：id + 画质 + 分辨率 + 稳定序号 + 标签。 */
    private var seasonMemory: SourceMemory? = null

    val source: MediaSourceDto?
        get() = sources.getOrNull(sourceIndex)

    val audioStreams: List<MediaStreamDto>
        get() = streamsOf("Audio")

    /**
     * 字幕候选 = [subtitleCandidateSetOf]（与播放器**同一个函数**）。
     *
     * 详情页没有"播放器侧已解析的字幕轨"，所以 playbackStreams 传空、由选中片源那一份顶上；
     * 播放器侧传的是自己解析出来的那份，两边合并的规则一致，同一影片同一片源得到同一份列表。
     */
    val subtitleStreams: List<MediaStreamDto>
        get() = subtitleCandidateSetOf(
            sources = sources,
            selectedSourceId = source?.id,
            playbackStreams = emptyList(),
        ).streams

    /** 三列当前选中的下标快照（纯数据，界面与落盘都从这一份取值）。 */
    val selection: DrawerSelection
        get() = DrawerSelection(source = sourceIndex, subtitle = subtitleIndex, audio = audioIndex)

    /** 抽屉要用的一份完整模型：取数中 / 取数失败走占位，正常走 [buildDrawerModel]。 */
    fun drawerModel(): DrawerModel = when {
        loading -> pendingDrawerModel("读取中…")
        error != null -> pendingDrawerModel("读取失败")
        else -> buildDrawerModel(
            sources = sources,
            sourceIndex = sourceIndex,
            subtitles = subtitleStreams,
            subtitleIndex = subtitleIndex,
            audio = audioStreams,
            audioIndex = audioIndex,
        )
    }

    suspend fun load() {
        loading = true
        error = null
        sources = emptyList()
        sourceIndex = 0
        audioIndex = -1
        subtitleIndex = -1
        try {
            // 先看按 itemId 的内存缓存：剧集列表里焦点逐集移动时，抽屉每一集都会切过去一次
            // （见 [drawerOwnerItemId]），没有这份缓存就是"动一下焦点发一个 PlaybackInfo"。
            val fetched = PlaybackSourceCache.get(itemId) ?: run {
                val info = ServiceLocator.repository.playbackInfo(itemId)
                info.mediaSources.also { PlaybackSourceCache.put(itemId, it) }
            }
            sources = fetched
            val remembered = PlaybackMemory.read(context, itemId)
            seasonMemory = readSeasonMemory()
            // 版本的记忆链与播放器完全一样（同一个纯函数 [pickMediaSource]）：本集的临时覆盖 >
            // 本季记忆里的 id → 画质+分辨率 → 分辨率 → 画质 → 标签 > 第一项。
            // **跨集**靠的就是后四位：每一集的 media source id 都不同，只按 id 找必然回落第一项。
            sourceIndex = pickSource(rememberedSourcePreference())
            audioIndex = pickAudio(remembered?.audioStreamIndex)
            subtitleIndex = pickSubtitle(remembered?.subtitleStreamIndex)
            // 抽屉此刻显示的那一版，就是主按钮直连播放要用的那一版（[rememberedChoice] 从这里读）。
            // 它只是**会话内**的临时覆盖：整季的持久记忆只由"第一次播放"（C2）或"改一集还没看过的片源"写。
            rememberSessionSource("抽屉默认")
            publishShownChoice()
            loading = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            loading = false
            error = t.message?.takeIf { it.isNotBlank() } ?: "播放信息加载失败"
        }
    }

    /**
     * 抽屉里选中了一项：写进本页状态并**立刻**落盘，当前值那一行随组合一起更新。
     *
     * 换片源 = 换一整套媒体流，所以音轨/字幕要在新片源的那份列表里重新挑一次
     * （仍然优先用记忆里的绝对流号，找不到才落服务器默认轨），不能把旧下标硬套上去。
     */
    fun pick(column: DrawerColumn, position: Int) {
        val next = applyDrawerPick(
            selection = selection,
            column = column,
            position = position,
            sourceCount = sources.size,
            subtitleCount = subtitleStreams.size,
            audioCount = audioStreams.size,
        )
        val versionChanged = next.source != sourceIndex
        if (versionChanged) {
            sourceIndex = next.source
            val remembered = PlaybackMemory.read(context, itemId)
            audioIndex = pickAudio(remembered?.audioStreamIndex)
            subtitleIndex = pickSubtitle(remembered?.subtitleStreamIndex)
        }
        if (next.subtitle != subtitleIndex) subtitleIndex = next.subtitle
        if (next.audio != audioIndex) audioIndex = next.audio
        persistSelection()
        publishShownChoice()
        if (!versionChanged) return
        // 改片源分两种意图（判据见 [drawerPickWritesSeasonMemory]）：
        //  - 这一集还没看过 → 顺手写成本季记忆（C2 之后用户唯一能改本季偏好的入口，不新增按钮/行）；
        //  - 看过的这一集 → 只写会话内的临时覆盖，否则"只想这一集换 1080p"会把整季一起改掉。
        // 写不成（没有记忆键 / 没有片源）时退回会话覆盖：抽屉里显示的那一版必须立刻生效。
        if (drawerPickWritesSeasonMemory(playbackPositionTicks) && rememberSeasonSource("抽屉改片源（本集还没有播放进度）")) {
            return
        }
        rememberSessionSource("抽屉选择")
    }

    /**
     * 把"当前这一版"记成**这一集**的临时覆盖（会话内，离开详情页失效）。
     *
     * 不写持久记忆：用户只是这一次想看这一版。整季的默认版本由 [rememberSeasonSource]（"这一集还没看过"
     * 时的选中）或播放器的"本季第一次播放"写，不是任何一次自动判定。
     */
    private fun rememberSessionSource(reason: String) {
        val id = sources.getOrNull(sourceIndex)?.id?.trim().orEmpty()
        if (!episodeSourceOverrides.put(itemId, id)) return
        WbLog.warn(
            "Player",
            "同集版本覆盖（仅本次会话）：itemId=" + itemId + " sourceId=" + id +
                " 记忆键=" + memoryKeys.current.ifBlank { "无" } + " 来源=" + reason + "（未写持久记忆）",
        )
    }

    /**
     * 把当前这一版写进 [memoryKeys] 的**持久记忆**（同季共享）。
     *
     * 只在 [pick] 里那一个条件成立时被调用（[drawerPickWritesSeasonMemory]：这一集还没有播放进度）——
     * 长按 OK 那个显式入口已经按用户要求删掉了，C2 之后本季偏好主要是"第一次播放那一版"自动记下来的。
     * 写的是 ChaiChai `VideoVersionMemory` 那一套：id + 画质 + 分辨率 + 稳定序号 + 标签 —— id 让同一集
     * 重播精确命中，后四位让换集之后还能认回同一版。
     * 读改写都在 prefStore.update 的同一把锁里，与播放器侧的并发写入不会互相覆盖。
     *
     * @return 写没写（false = 没有片源 / 没有记忆键）。
     */
    private fun rememberSeasonSource(reason: String): Boolean {
        if (memoryKeys.isBlank) return false
        val memory = sourceMemoryOf(sources, sourceIndex) ?: return false
        WbLog.warn(
            "Player",
            "版本记忆已写入（本季）：key=" + memoryKeys.current + " sourceId=" + memory.id.ifBlank { "无" } +
                " 画质=" + memory.quality.ifBlank { "无" } + " 分辨率=" + memory.resolution +
                " 稳定序号=" + memory.stableIndex + " label=" + memory.label.ifBlank { "无" } +
                " 来源=" + reason,
        )
        // 同一集也立刻生效：覆盖与持久记忆指向同一版，播放器两条路读到的都是它。
        episodeSourceOverrides.put(itemId, memory.id)
        val target = scope ?: return true
        target.launch {
            runCatching {
                ServiceLocator.prefsStore.update { prefs ->
                    val previous = TrackMemoryCodec.get(prefs.trackMemory, memoryKeys.current) ?: TrackPick()
                    val next = previous.withSourceMemory(memory)
                    if (next == previous) prefs
                    else prefs.copy(trackMemory = TrackMemoryCodec.put(prefs.trackMemory, memoryKeys.current, next))
                }
            }
        }
        return true
    }

    /**
     * 读本季的版本记忆：**新键 → 旧键回落**，回落命中就顺手迁移（只写一次，幂等）。
     *
     * 日志 `版本记忆：旧键迁移 key=series:abc → abc|season1（同季共享）` 只在真正迁移的那一次打：
     * 迁移后旧键已删、新键有值，下一次读直接命中新键，不会再进这条分支。
     */
    private fun readSeasonMemory(): SourceMemory? {
        if (memoryKeys.isBlank) return null
        val raw = runCatching { currentPlaybackPrefsOrNull()?.trackMemory }.getOrNull()
        val lookup = TrackMemoryLookup.read(raw, memoryKeys)
        if (lookup.needsMigration) {
            val migrated = lookup.migrated.orEmpty()
            WbLog.warn("Player", trackMemoryMigratedLog(lookup.migratedFrom.orEmpty(), memoryKeys.current))
            scope?.launch {
                runCatching {
                    ServiceLocator.prefsStore.update { prefs -> prefs.copy(trackMemory = migrated) }
                }
            }
        }
        return lookup.pick?.sourceMemory?.takeIf { !it.isEmpty }
    }

    /**
     * 把当前三列的选择写进 choice.itemId（= 播放器开播时读的那一份）。
     *
     * 下标与绝对流号都给：绝对流号（[MediaStreamDto.index]）是播放器按轨取的坐标，
     * 顺序号（[audioIndex] / [subtitleIndex]）是 selectAudio / selectSubtitle 直接吃的坐标。
     * 字幕落在"关闭"时两项都留空，播放器据此 disableSubtitles()（见 [rememberedChoice]）。
     */
    fun persistSelection() {
        val audio = audioStreams.getOrNull(audioIndex)
        val subtitle = subtitleStreams.getOrNull(subtitleIndex)
        persist(
            audioStreamIndex = audio?.index,
            subtitleStreamIndex = subtitle?.index,
            audioPosition = if (audio != null) audioIndex else null,
            subtitlePosition = if (subtitle != null) subtitleIndex else null,
        )
    }

    /**
     * 把选择写进 choice.itemId（音轨 / 字幕），下次打开抽屉预选，
     * 也让主按钮直连播放时能不开抽屉就还原这次选择。
     *
     * **版本（片源）不在这里落盘**：同集覆盖只活在 [episodeSourceOverrides] 里（会话内），
     * 整季的默认版本由 [rememberSeasonSource] 这条单独的路写。落盘会让"临时改一集"在重启后又活过来。
     *
     * [subtitleStreamIndex] 传 null 表示关闭字幕（内部记成 -1，与旧版本写入的条目同一个口径）。
     */
    fun persist(
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        audioPosition: Int? = null,
        subtitlePosition: Int? = null,
    ) {
        PlaybackMemory.write(
            context = context,
            itemId = itemId,
            audioStreamIndex = audioStreamIndex,
            subtitleStreamIndex = subtitleStreamIndex ?: -1,
            audioPosition = audioPosition,
            subtitlePosition = subtitlePosition,
        )
    }

    private fun streamsOf(type: String): List<MediaStreamDto> =
        source?.mediaStreams?.filter { it.type?.equals(type, ignoreCase = true) == true }.orEmpty()

    /**
     * 版本（片源）下标：记忆命中且可播 → 它，否则第一项。
     *
     * 判定在播放器侧的纯函数里（[pickMediaSource]），抽屉不另写一套 —— 两套规则一旦分叉，
     * 抽屉会显示 A 而开播用 B，用户看到的就是"选了也没用"。
     */
    private fun pickSource(remembered: SourceMemory): Int = pickMediaSource(remembered, sources).index

    /**
     * 这一条的记忆：本集的临时覆盖盖过 id，本季记忆的其余位（画质/分辨率/序号/标签）留着兜底。
     *
     * 与播放器侧同一条规则（[sourcePreferenceOf]），所以抽屉列头显示的那一版就是真的会被开播的那一版。
     */
    private fun rememberedSourcePreference(): SourceMemory =
        sourcePreferenceOf(episodeSourceOverrides.get(itemId), seasonMemory)

    private fun pickAudio(rememberedIndex: Int?): Int {
        val list = audioStreams
        if (list.isEmpty()) return -1
        if (rememberedIndex != null) {
            val at = list.indexOfFirst { it.index == rememberedIndex }
            if (at >= 0) return at
        }
        val default = list.indexOfFirst { it.isDefault }
        return if (default >= 0) default else 0
    }

    /**
     * 字幕的默认选中：**与播放器同一套判定**（[DefaultSubtitle] 的中文优先表），不再是"服务器
     * IsDefault 轨，没有就关闭"。
     *
     * 改动前这一行是 `indexOfFirst { it.isDefault }` 否则 -1：于是"服务器没标默认轨"的影片在抽屉里
     * 显示「关闭字幕」，而播放器自己会算出一条中文字幕 —— 抽屉显示的值和真正播的值分叉，用户的原话
     * 就是"默认选中文字幕的逻辑还是有问题，有一些电影还是默认不显示字幕"。
     *
     * 优先级（与播放器一致）：
     *  1. 与播放器**同一份**轨道记忆 [TrackPick]（[memoryKeys]）：`subtitlesOff` 就是不显示，
     *     `subtitle` 是用户上次在播放器面板里选的位置 —— 这一位是"用户关过字幕，下次别自动打开"的
     *     唯一来源，所以详情页必须先读它；
     *  2. 详情页自己的记忆（绝对流号）；-1 表示上次明确选了「关闭字幕」；
     *  3. 中文优先的默认判定（[DefaultSubtitle.pick]），返回 OFF 才是真的关闭。
     */
    private fun pickSubtitle(rememberedIndex: Int?): Int {
        val list = subtitleStreams
        if (list.isEmpty()) return -1
        val trackPick = memoryKeys.takeIf { !it.isBlank }?.let { keys ->
            TrackMemoryLookup.read(currentPlaybackPrefsOrNull()?.trackMemory, keys).pick
        }
        if (trackPick?.subtitlesOff == true) return -1
        trackPick?.subtitle?.takeIf { it in list.indices }?.let { return it }
        // -1 = 上次选的"关闭字幕"，尊重它，别每次打开又把字幕打开。
        if (rememberedIndex != null && rememberedIndex < 0) return -1
        if (rememberedIndex != null) {
            val at = list.indexOfFirst { it.index == rememberedIndex }
            if (at >= 0) return at
        }
        val subtitlesEnabled = runCatching { currentPlaybackPrefsOrNull()?.subtitlesEnabled }.getOrNull() ?: true
        val auto = DefaultSubtitle.pick(
            candidates = subtitleChoices(list),
            subtitlesEnabled = subtitlesEnabled,
        )
        return if (auto == DefaultSubtitle.OFF) -1 else auto
    }

    /**
     * 把"抽屉此刻显示的选择"发布给播放器（[PlaybackChoice.noteShown]）并留一行日志。
     *
     * 这是"详情页显示的选择 = 播放的初始期望"的落地处：显示什么就交什么，不再经过
     * "有没有顺手写进记忆"这道容易漏的关卡（旧实现只在用户手动点过之后才写记忆，于是"抽屉显示了
     * 一条字幕、播放器却收到一份关闭字幕的选择"）。
     */
    private fun publishShownChoice() {
        val candidates = subtitleCandidateSetOf(
            sources = sources,
            selectedSourceId = source?.id,
            playbackStreams = emptyList(),
        )
        WbLog.warn("Player", subtitleCandidatesLog(SUBTITLE_SOURCE_DETAIL, candidates))
        val subtitle = subtitleStreams.getOrNull(subtitleIndex)
        val audio = audioStreams.getOrNull(audioIndex)
        PlaybackChoice.noteShown(
            PlaybackChoice.Choice(
                itemId = itemId,
                sourceId = source?.id,
                audioStreamIndex = audio?.index,
                audioPosition = if (audio != null) audioIndex else null,
                subtitleStreamIndex = subtitle?.index,
                subtitlePosition = if (subtitle != null) subtitleIndex else null,
                subtitleKnown = true,
            )
        )
        WbLog.warn(
            "Player",
            "字幕初始期望：来源=detail 位置=" + subtitleIndex +
                " 轨道=" + (subtitle?.index?.toString() ?: "关闭") +
                "（抽屉显示值 → 本次播放的显式期望）",
        )
    }
}

/**
 * C2：抽屉里改片源算不算"改本季偏好"。
 *
 * 判据是**这一集有没有播放进度**（`0` = 没看过）：没看过的那一集改版本，用户还没有"这一次只看这一版"
 * 的语境，写成本季记忆正好等于"这一季第一次播放会记下的那一版"；看过的这一集再改，就只写会话覆盖
 * （[SessionSourceOverrides]），离开详情页失效。
 *
 * 为什么选"播放进度"而不是"是不是本季第一集"：第一集看完之后同样需要一条改整季的路，而进度这一位
 * 屏幕上本来就有（「从 mm:ss 继续」就是它），不必为判据另取一次数据。
 */
internal fun drawerPickWritesSeasonMemory(playbackPositionTicks: Long): Boolean = playbackPositionTicks <= 0L

/**
 * 按 itemId 缓存的 MediaSources（进程内、只在主线程读写）。
 *
 * 存在理由只有一个：待播集的抽屉要"焦点到哪一集就立刻显示那一集的片源"，而焦点是逐集移动的。
 * 缓存命中时 [PlaybackOptionsState.load] 完全不发请求，所以在一部剧里上下挪焦点不会打出一串
 * PlaybackInfo。片源列表在一次会话期内是稳定的，缓存不会让用户看到过期数据；写选择（choice）
 * 不经过这里，仍然每次实时落盘。
 */
internal object PlaybackSourceCache {

    private val entries = HashMap<String, List<MediaSourceDto>>()

    @Synchronized
    fun get(itemId: String): List<MediaSourceDto>? = entries[itemId]

    @Synchronized
    fun put(itemId: String, sources: List<MediaSourceDto>) {
        entries[itemId] = sources
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

/** choice.itemId 的读写：详情页自己持有，键为 choice.itemId。 */
internal object PlaybackMemory {

    private const val PREFS_NAME = "wb_detail_playback_choice"
    private const val KEY_PREFIX = "choice."
    private const val SEP = "|"

    data class Stored(
        val audioStreamIndex: Int?,
        /** -1 = 关闭字幕，null = 没有记忆。 */
        val subtitleStreamIndex: Int?,
        /** 该片源 Audio 轨里的顺序号；null = 旧版本记忆没写过这一项。 */
        val audioPosition: Int? = null,
        /** 该片源 Subtitle 轨里的顺序号；-1 = 关闭字幕；null = 旧版本记忆。 */
        val subtitlePosition: Int? = null,
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(context: Context, itemId: String): Stored? {
        val raw = runCatching { prefs(context).getString(KEY_PREFIX + itemId, null) }.getOrNull() ?: return null
        val parts = raw.split(SEP)
        if (parts.size < 3) return null
        return Stored(
            audioStreamIndex = parts[1].toIntOrNull(),
            subtitleStreamIndex = parts[2].toIntOrNull(),
            // 旧版本只写了 3 段，这两项读到 null —— 抽屉照常按服务器默认轨预选。
            audioPosition = parts.getOrNull(3)?.toIntOrNull(),
            subtitlePosition = parts.getOrNull(4)?.toIntOrNull(),
        )
    }

    /**
     * 写音轨/字幕记忆。第 0 段是**旧版本写过的 sourceId 位**，现在恒写空串：
     * 版本走会话内的 [episodeSourceOverrides]，不再落盘（见 [persist] 的说明）。
     */
    fun write(
        context: Context,
        itemId: String,
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        audioPosition: Int? = null,
        subtitlePosition: Int? = null,
    ) {
        val raw = listOf(
            "",
            audioStreamIndex?.toString().orEmpty(),
            subtitleStreamIndex?.toString().orEmpty(),
            audioPosition?.toString().orEmpty(),
            subtitlePosition?.toString().orEmpty(),
        ).joinToString(SEP)
        runCatching { prefs(context).edit().putString(KEY_PREFIX + itemId, raw).apply() }
    }
}

/**
 * 详情页主按钮直连播放时的一份选择：只读本地记忆 choice.itemId，不碰网络。
 *
 * 播放器侧（PlayerViewModel.load）会 [PlaybackChoice.consume] 这一次性选择并按
 * audioPosition / subtitlePosition 覆盖音轨字幕；记忆里没有这两项（旧版本写入的条目）
 * 时对应字段留空，播放器就沿用服务器默认轨 —— "记住的优先，没有就走默认"。
 * 没有记忆时返回 null，调用方不写 [PlaybackChoice]，同样落到服务器默认轨。
 */
internal fun rememberedChoice(context: Context, itemId: String): PlaybackChoice.Choice? {
    // 版本只从**会话内**的临时覆盖读（见 [SessionSourceOverrides]）：离开详情页就失效，
    // 所以"临时改一集"不会变成下次进来还在的整季设定。
    val sourceId = episodeSourceOverrides.get(itemId)
    // ① 抽屉此刻显示的选择（[PlaybackChoice.noteShown]）：显示什么就播什么。
    //    这一支是本次修复的核心 —— 旧实现只读"用户手动点过之后才写下的记忆"，于是"抽屉里显示了
    //    中文字幕、但记忆里没有"的影片会被当成"用户要关闭字幕"交给播放器。
    PlaybackChoice.shown(itemId)?.let { shown ->
        return if (shown.sourceId == sourceId || sourceId.isNullOrBlank()) shown else shown.copy(sourceId = sourceId)
    }
    // ② 没进过抽屉（自动连播 / 直接进播放器）：只有落盘记忆。这里**没有**字幕记忆时必须把
    //    subtitleKnown 留 false —— "没选过"和"选了关闭"是两件事，混成一个就是"默认不显示字幕"。
    val stored = PlaybackMemory.read(context, itemId)
    if (stored == null && sourceId == null) return null
    val rememberedSubtitle = stored?.subtitleStreamIndex
    val subtitleKnown = rememberedSubtitle != null
    // 上一次明确选了"关闭字幕"：字幕两项都留空 + subtitleKnown=true，播放器据此 disableSubtitles()。
    val subtitlesOff = rememberedSubtitle != null && rememberedSubtitle < 0
    val keptSubtitle = rememberedSubtitle?.takeIf { !subtitlesOff && it >= 0 }
    return PlaybackChoice.Choice(
        itemId = itemId,
        sourceId = sourceId,
        audioStreamIndex = stored?.audioStreamIndex?.takeIf { it >= 0 },
        audioPosition = stored?.audioPosition?.takeIf { it >= 0 },
        subtitleStreamIndex = keptSubtitle,
        subtitlePosition = if (keptSubtitle == null) null else stored?.subtitlePosition?.takeIf { it >= 0 },
        subtitleKnown = subtitleKnown,
    )
}

// ------------------------------------------------------------------ 文案

/**
 * 片源在抽屉里的名字，**不带任何"当前"后缀**。
 *
 * 抽屉的片源列列头本来就显示当前这一版的名字（[com.whitebear.emby.ui.screens.detail.buildDrawerModel]），
 * 所以展开后的每一行只写名字就够：后缀会让"4K HDR 10 HEVC（当前）"这种行变长，撞上列宽还要截断，
 * 而"哪个是当前"在收起状态下已经写在列头上了。
 */
internal fun sourceLabel(source: MediaSourceDto): String =
    source.name?.takeIf { it.isNotBlank() } ?: "片源 " + ((source.id?.takeIf { it.isNotBlank() }) ?: "默认")

internal fun sourceDetail(source: MediaSourceDto): String {
    val parts = ArrayList<String>(3)
    source.container?.takeIf { it.isNotBlank() }?.let { parts += it.uppercase(Locale.US) }
    parts += resolutionOf(source)
    parts += bitrateOf(source)
    return parts.filter { it.isNotBlank() }.joinToString(" · ")
}

internal fun resolutionOf(source: MediaSourceDto): String {
    val height = source.mediaStreams
        .filter { it.type?.equals("Video", ignoreCase = true) == true }
        .mapNotNull { it.height }
        .maxOrNull() ?: return ""
    return when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> height.toString() + "p"
    }
}

internal fun bitrateOf(source: MediaSourceDto): String {
    val bitrate = source.bitrate ?: return ""
    if (bitrate <= 0L) return ""
    return if (bitrate >= 1_000_000L) {
        String.format(Locale.US, "%.1f Mbps", bitrate / 1_000_000.0)
    } else {
        (bitrate / 1000L).toString() + " kbps"
    }
}

/** 音轨 / 字幕的标题：优先服务器给的 DisplayTitle，其次语言 + 编码。 */
internal fun streamLabel(stream: MediaStreamDto): String {
    val title = stream.displayTitle
    if (!title.isNullOrBlank()) return title
    val language = stream.language
    val codec = stream.codec?.uppercase(Locale.US)
    return when {
        !language.isNullOrBlank() && !codec.isNullOrBlank() -> language + " · " + codec
        !language.isNullOrBlank() -> language
        !codec.isNullOrBlank() -> codec
        else -> "轨道 " + (stream.index + 1)
    }
}

/** 音轨副行：语言 · 声道 · 编码。 */
internal fun audioDetail(stream: MediaStreamDto): String {
    val parts = ArrayList<String>(3)
    stream.language?.takeIf { it.isNotBlank() }?.let { parts += it }
    channelsOf(stream).takeIf { it.isNotBlank() }?.let { parts += it }
    stream.codec?.takeIf { it.isNotBlank() }?.let { parts += it.uppercase(Locale.US) }
    return parts.joinToString(" · ")
}

/** 字幕副行：语言 · 内嵌/外挂 · ASS/SRT/PGS 类型。 */
internal fun subtitleDetail(stream: MediaStreamDto): String {
    val parts = ArrayList<String>(3)
    stream.language?.takeIf { it.isNotBlank() }?.let { parts += it }
    parts += if (stream.isExternal) "外挂" else "内嵌"
    subtitleFormatTag(stream).takeIf { it.isNotBlank() }?.let { parts += it }
    return parts.joinToString(" · ")
}

internal fun channelsOf(stream: MediaStreamDto): String {
    val channels = stream.channels ?: return ""
    return when (channels) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> channels.toString() + " 声道"
    }
}
