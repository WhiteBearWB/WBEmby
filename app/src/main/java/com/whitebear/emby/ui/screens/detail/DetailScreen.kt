package com.whitebear.emby.ui.screens.detail

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.isPlayable
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.formatDuration
import com.whitebear.emby.core.model.ticksToMillis
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.rememberVisibleOnlyRowState
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.detailFocusLogLine
import com.whitebear.emby.ui.components.verticalRevealDelta
import com.whitebear.emby.ui.components.verticalRevealJudge
import com.whitebear.emby.ui.components.wbSpringScrollBy
import com.whitebear.emby.ui.screens.player.TrackMemoryKey
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 影视详情页（电影 / 剧集通用）。
 *
 * 纵向区块顺序（自上而下，也是焦点上下相邻关系的次序）：
 * 标题 / 简介 → 当前集名（可空）→ 动作行 → 三列抽屉 → **剧集列表 → 季列表** → 演员 → 你可能还喜欢。
 * 集选项在季选项**上面**（用户要求把集列表上移）；电影没有这两块，剩下的顺序不变。
 *
 * 焦点基线：进入页面焦点落在主按钮（播放 / 从 mm:ss 继续），
 * 操作行从左到右是"播放 / 从 mm:ss 继续 → 从头播放（只看了一半才有）→ 标记已看 → 收藏"，
 * 焦点顺序与视觉顺序一致；操作行**下方**是三列抽屉 [DetailTrackDrawer]（片源 / 字幕 / 音轨）。
 * 演员行可点进人物页（[onOpenPerson]）。
 *
 * 集卡片：**焦点移动只移动焦点**，按 OK 才选中（＝待播，抽屉跟着切），同一集再按一次 OK 才开播
 * （见 [episodePressOnOk] / [episodePendingOnFocus]）。
 *
 * 播放不再经过任何弹层：抽屉里选什么就记住什么（choice.itemId），主按钮开播时原样带上。
 */
@Composable
fun DetailScreen(
    itemId: String,
    /**
     * 从哪一集进来的（首页「继续观看」那一行带上来的），null = 没指定。
     *
     * 只影响"默认站在哪一季 / 主按钮播哪一集"：用户在页面里手动切季照样生效
     * （见 DetailState 的 seasonId 优先与 selectSeason 的 if (playTarget == null)）。
     */
    episodeId: String? = null,
    onPlay: (String, Long) -> Unit,
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
    onOpenPerson: (String, String) -> Unit = { _, _ -> },
) {
    // 换集数等于换"看哪一集"：key 带上 episodeId，同一部剧从不同集进来会重新解析播放目标。
    val state = remember(itemId, episodeId) { DetailState(itemId, episodeId) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val playFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    var playFocused by remember { mutableStateOf(false) }
    var backFocused by remember { mutableStateOf(false) }
    // 手柄 A 连按会在一次导航落地前再触发一次 onClick，直接叠出两个播放器（两份解码 + 两份会话）。
    // 一个短窗口足够吃掉连点，又不会挡住"看完返回再播"这种正常操作。
    var lastPlayAt by remember(itemId) { mutableStateOf(0L) }

    // 主按钮直连播放：把上一次记住的选择交给播放器（[PlaybackChoice] 是进程内一次性传递），
    // 没有记忆就不写，播放器自己走服务器默认轨。
    //
    // 播放目标必须能直接出流：容器条目（Series / Season）没有媒体源，拿它的 id 去问
    // PlaybackInfo 只会换回一句 HTTP 400。DetailState 已经把这类条目挡在 playTarget 之外，
    // 这一层是兜底 —— 万一上游又放了容器进来，宁可提示一句也不进播放器。
    val playDirect: (ItemDto, Long) -> Unit = { target, resume ->
        val now = System.currentTimeMillis()
        when {
            // 连点：第一次已经在导航了，这次什么也不做。
            now - lastPlayAt < PLAY_REPEAT_GUARD_MS -> Unit
            target.isPlayable() -> {
                lastPlayAt = now
                rememberedChoice(context, target.id)?.let { PlaybackChoice.put(it) }
                onPlay(target.id, resume)
            }
            else -> state.message = "这条不是可播放条目，请选择具体一集"
        }
    }
    // 同集（临时）片源覆盖只属于这一次详情页会话：离开就清掉，"临时改一集"不会带到下一次。
    // 整季的持久记忆不在这里，它只由抽屉里显式"记住本季此版本"写（见 PlaybackOptionsState）。
    DisposableEffect(Unit) {
        onDispose { episodeSourceOverrides.clear() }
    }
    LaunchedEffect(itemId) { state.load() }

    LaunchedEffect(state.message) {
        val shown = state.message ?: return@LaunchedEffect
        delay(2400)
        if (state.message == shown) state.message = null
    }

    // 数据就绪后把焦点交给主按钮；重试成功后同样生效。
    val ready = state.hasContent
    LaunchedEffect(ready, state.playTarget, state.playTargetPending) {
        if (!ready) return@LaunchedEffect
        // 剧集的播放目标还在解析（NextUp / 本季第一集）：既别抢焦到返回键，也别抢到还禁用着的按钮上。
        if (state.playTargetPending) return@LaunchedEffect
        if (state.playTarget == null) {
            // 没有可播放目标（例如某一季一集都没有）时退到返回键，保证一定有焦点锚点。
            repeat(10) {
                if (backFocused) return@LaunchedEffect
                runCatching { backFocus.requestFocus() }
                delay(50)
            }
            return@LaunchedEffect
        }
        repeat(30) {
            if (playFocused) return@LaunchedEffect
            runCatching { playFocus.requestFocus() }
            delay(50)
        }
    }

    // 失败态：焦点交给"重试"。
    LaunchedEffect(state.error) {
        if (state.error == null) return@LaunchedEffect
        repeat(10) {
            runCatching { retryFocus.requestFocus() }
            delay(50)
        }
    }

    // 纵向滚动状态提到最外层：头部模糊海报背景的视差要读它，而读点在**绘制阶段**
    // （见 detailBackdropLayer），所以滚动时只有那一层重绘，整页不重组。
    // 区块贴合 / 回顶仍然在 DetailBody 里用同一个 state，行为一个字没变。
    val listState = rememberLazyListState()
    val backdropParallax = rememberDetailParallaxProbe(listState)

    // 全屏焦点框的控制器：整页一个；框本体是这个 Box 的最后一个子节点（画在最上层）。
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
    Box(Modifier.fillMaxSize()) {
        val item = state.item
        if (item != null) DetailBackdrop(item, parallaxPx = backdropParallax)

        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = WbDimens.ScreenPadH, end = WbDimens.ScreenPadH, top = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WbIconButton(
                    onClick = onBack,
                    label = "返回",
                    focusRequester = backFocus,
                    onFocusChanged = { backFocused = it },
                ) { tint ->
                    BackGlyph(tint, Modifier.size(18.dp))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // 骨架判据是"没有可渲染内容"，不是"正在请求"：命中详情缓存时首帧就有 item，
                // 后台静默刷新期间一直画内容；刷新失败也不会把这一页换成整页错误（DetailState 只打日志）。
                when {
                    item != null -> DetailBody(
                        state = state,
                        item = item,
                        listState = listState,
                        onPlayDirect = playDirect,
                        onOpenDetail = onOpenDetail,
                        onOpenPerson = onOpenPerson,
                        playFocus = playFocus,
                        onPlayFocusChanged = { playFocused = it },
                    )
                    // 一条内容都没拿到（缓存也没有）才是整页错误 —— 这时"重试"是唯一出路。
                    state.error != null -> ErrorState(
                        message = state.error ?: "加载失败",
                        onRetry = { scope.launch { state.load() } },
                        retryFocusRequester = retryFocus,
                    )
                    // 没有内容、没有错误 = 第一次进入且请求还在路上：骨架。
                    else -> DetailSkeleton()
                }
            }
        }

        MessageToast(
            text = state.message,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp),
        )

        // 剧集 / 季 / 演员 / 相关影片四行共用这一个框：焦点在行之间跳也只是框移过去。
        FocusFrameOverlay()
    }
    }
}

/**
 * 动作行上方的当前集名：『第 3 集 · 深海の童話』/『S01E24 · 密室逃脱』。
 *
 * 拼接规则全部在 [nowPlayingLine] 里（纯函数，单测 [NowPlayingLineTest] 钉住）：服务器上很多剧集的
 * `Name` 本身就是集号（`第24集` / `E24` / `24`），老实现无条件 `第 N 集 · name` 会把它写两遍
 * （真机 `第 24 集 · 第 24 集`）。这一层只决定"这一页要不要这一行"：不是单集就不显示。
 */
private fun currentEpisodeLabel(target: ItemDto): String? {
    if (target.type != "Episode") return null
    return nowPlayingLine(target.parentIndexNumber, target.indexNumber, target.name)
}

/** 吃连点的时间窗：一次导航落地（含转场）通常远小于这个值。 */
private const val PLAY_REPEAT_GUARD_MS = 800L

/** 焦点日志的 tag（`adb logcat -s Detail`）：每帧焦点变化一行，量纲一眼可查。 */
private const val DetailLogTag = "Detail"

/** 「回顶」日志的 tag：与详情页其它诊断行同一路（`adb logcat -s WBEmby`）。 */
private const val TopReturnLogTag = "WBEmby"

/**
 * 整页纵向区块下标：标题区 → 当前集名（可能空高）→ 动作行（4–5 个按钮）→ 三列抽屉 →
 * 剧集列表 → 季列表 → 演员 → 相关影片。焦点按区块上下移动，滚动按区块定位。
 *
 * 这八个 item **恒定存在**（不适用时高度为 0），否则下标会随条目类型（电影 / 剧集）、
 * 有没有季、有没有演员而漂移，焦点贴合就会滚错位置。次序 = 视觉次序（[DetailBlockOrderTest] 钉住）。
 */
internal const val HeadIndex = 0
internal const val NowPlayingIndex = 1
internal const val ActionsIndex = 2
internal const val OptionsIndex = 3
internal const val EpisodesIndex = 4
internal const val SeasonsIndex = 5
internal const val PeopleIndex = 6
internal const val SimilarIndex = 7

/** 焦点当前所在区块的取值（见 DetailBody 的 focusedBlock）。 */
private const val NoBlock = -1
private const val BlockActions = 1
private const val BlockOptions = 2
private const val BlockEpisodes = 3
private const val BlockSeasons = 4
private const val BlockPeople = 5
private const val BlockSimilar = 6

/** 焦点节点因懒加载晚一帧挂载时的短暂重试窗口。 */
private const val DetailFocusRetryFrames = 12

/** 区块身份进「详情回顶」日志时的可读名。 */
private fun blockLabel(block: Int): String = when (block) {
    BlockActions -> "动作行"
    BlockOptions -> "三列抽屉"
    BlockEpisodes -> "剧集列表"
    BlockSeasons -> "季列表"
    BlockPeople -> "演员"
    BlockSimilar -> "相关影片"
    else -> "首帧"
}

/** 回顶判定的容差（px）：起点已经 ≤ 1px 就当"已在顶端"，不再起动画。 */
internal const val DETAIL_TOP_RETURN_EPS_PX = 1f

/**
 * 「回顶」要不要触发：[distancePx] 为 null 表示首可见区块之前的区块高度还没量到
 * （位置不可知，肯定不在顶端）→ 触发；已经在顶端（≤ [DETAIL_TOP_RETURN_EPS_PX]）→ 不触发。
 */
internal fun detailTopReturnNeeded(distancePx: Float?): Boolean =
    distancePx == null || distancePx > DETAIL_TOP_RETURN_EPS_PX

/**
 * 当前纵向滚动量（px）：0 = 内容起点与视口顶边对齐 = 真正的最顶端。
 *
 * `首可见区块之前各区块高度之和 − 首可见区块的 offset`：LazyColumn 的 item offset 是
 * 相对视口顶边的（首个可见区块的 offset 恰好等于 −累计滚动量），所以把它上方那些区块的
 * 高度加回去就还原出累计滚动量。4K 与 1080P 屏密度同为 2.0，这里全是 px，不做 dp 换算。
 *
 * [sizeOf] 缺任何一项（该区块从未进过视口）就返回 null —— 位置不可知，绝不猜一个数。
 */
internal fun detailScrollOffsetPx(
    firstVisibleIndex: Int,
    firstVisibleOffset: Float,
    sizeOf: (Int) -> Int?,
): Float? {
    var above = 0
    for (i in 0 until firstVisibleIndex) above += sizeOf(i) ?: return null
    return above - firstVisibleOffset
}

/**
 * `详情回顶：从=内容区(季/剧集/演员) 目标=0 位移=1234px 用时=288ms`
 *
 * 位移未知时记 `-1(未知)`，与 `详情页焦点` 行里 scrollY 的记法保持一致。
 */
internal fun detailTopReturnLine(from: String, distancePx: Float?, elapsedMs: Long): String {
    val moved = if (distancePx == null) {
        "-1(未知)"
    } else {
        String.format(Locale.US, "%.0f", distancePx) + "px"
    }
    return "详情回顶：从=" + from + " 目标=0 位移=" + moved + " 用时=" + elapsedMs + "ms"
}

/**
 * 整页是一个纵向 [LazyColumn]，纵向行为只有两条规则：
 *
 *  - **焦点纵向进入顶部动作行（播放 / 从 mm:ss 继续这一排）→ 平滑回顶**：滚到 `offset = 0`
 *    （真正的最顶端，标题与封面回到画面），动画是页面其它纵向滚动同一条弹簧
 *    `WbMotion.standard`。从「季」上来、从「剧集」上来、从演员 / 相关影片上来全走这一条
 *    （见 [onActionFocus] / [returnToTop]）—— 判据里没有"标题区此刻是否还可见"这种
 *    跟滚动深度有关的条件，那正是改前"从季上来不回顶、从剧集上来才回顶"的成因。
 *  - **焦点在下方各行之间移动 → 只补最小必要位移（px）**：区块已完整可见则一个像素都不滚
 *    （[verticalRevealDelta]）；而在动作行内**横向**换按钮（播放 → 从头播放 →
 *    已看 → 收藏）不产生任何纵向滚动命令。
 */
@Composable
private fun DetailBody(
    state: DetailState,
    item: ItemDto,
    /** 整页纵向滚动状态：由 [DetailScreen] 创建，头部视差与区块贴合读的是**同一个**实例。 */
    listState: LazyListState,
    onPlayDirect: (ItemDto, Long) -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenPerson: (String, String) -> Unit,
    playFocus: FocusRequester,
    onPlayFocusChanged: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // 取证用：视口 dp/px、密度、scrollY(px/dp)、目标 scrollY、判据、是否滚动，全在一行日志里。
    // 4K 屏（≈1920x1080dp / 3840x2160px）与 1080P 屏（960x540dp）密度同为 2.0，所以"dp 当 px"
    // 这类量纲错误在两台设备上表现完全一致 —— 日志里 dp : px 必须恒等于 1 : 密度。
    val localDensity = LocalDensity.current
    val configuration = LocalConfiguration.current
    val animated = LocalUiAnimations.current
    // 焦点当前所在的纵向区块：只有**换区块**（纵向进入）才允许纵向贴合；
    // 同一行内横向换按钮（播放 → 从头播放 → 已看 → 收藏）一律不发任何滚动命令。
    var focusedBlock by remember { mutableStateOf(NoBlock) }
    var revealJob by remember { mutableStateOf<Job?>(null) }
    var navigationJob by remember { mutableStateOf<Job?>(null) }
    var pendingBlock by remember { mutableStateOf<Int?>(null) }
    var queuedBlock by remember { mutableStateOf<Int?>(null) }
    // 区块导航必须落到真实可聚焦的第一张卡片。区块外层 Column 只负责滚动和焦点记账，
    // 不能作为 FocusRequester 的目标。
    val firstContentFocus = remember { List(SimilarIndex + 1) { FocusRequester() } }
    val peopleRowState = rememberLazyListState()
    val similarRowState = rememberVisibleOnlyRowState()
    // 各纵向区块的高度（px）：滚到深处后标题区不再组合，"到 offset = 0 还差多少"就只能靠
    // "首可见区块上方那些区块的高度之和"算出来（见 detailScrollOffsetPx）。只在算纵向位移的
    // 那几次回调里记账，不按帧采样，所以没有额外的每帧开销。
    val blockSizes = remember { HashMap<Int, Int>() }
    val target = state.playTarget
    // ---- 剧集「按 OK 才选中、再按一次才播放」：选中的那一集 ----
    // 焦点移动**不产生选中态**（[episodePendingOnFocus] 原样返回上一次的值）；按第一次 OK 才把它
    // 标成"选中"（＝待播：集卡片描边 + 角标）并把下方向抽屉切到这一集的数据，同一集再按一次 OK
    // 才真的开播（[episodePressOnOk]）。焦点移到别的集，选中的仍然是上一次按 OK 的那一集。
    var pendingEpisode by remember(state.itemId) { mutableStateOf<EpisodePending?>(null) }
    // 换季：选中态只属于它自己那一季 —— 不清掉的话切走再切回来它会自己复活。
    LaunchedEffect(state.seasonId) {
        pendingEpisode = episodePendingAfterSeasonChange(pendingEpisode, state.seasonId)
    }
    // 选中集在本季列表里的那份条目（拿 seriesId/type 拼记忆键、拿续播点开播）。列表换代 / 换季之后
    // 找不到就是 null → 选中态视为失效，绝不把抽屉钉在一个没有数据的 itemId 上。
    val pendingItem = pendingEpisode?.let { pending -> state.episodes.firstOrNull { it.id == pending.itemId } }
    val activePending = pendingItem?.let { pendingEpisode }
    // 三列抽屉当前操作的条目：有选中集就是它（**不看焦点在哪**），否则回落到主按钮目标。
    // 记忆键与播放器同一条规则（剧集 = 整部剧），所以同一部剧换一集时抽屉里预选的还是同一版。
    val drawerItemId = drawerOwnerItemId(activePending, target?.id)
    val drawerItem: ItemDto? = when {
        drawerItemId == null -> null
        drawerItemId == pendingItem?.id -> pendingItem
        else -> target?.takeIf { it.id == drawerItemId }
    }
    val context = LocalContext.current.applicationContext
    // 这一集已经看到哪儿（0 = 没看过）：抽屉里改片源时用它区分"只这一次"与"整季"
    // （[drawerPickWritesSeasonMemory]），所以它也进 remember 的键 —— 播完一集回到详情页，判据必须是新的。
    val drawerProgressTicks = drawerItem?.userData?.playbackPositionTicks ?: 0L
    val optionsState = remember(drawerItemId, drawerProgressTicks) {
        drawerItem?.let {
            // 记忆键 = seriesId|seasonId（同季共享，缺季时依次退 parentId / season_<季号> / series），
            // 电影按条目；旧键只在内部回落读取时用（见 TrackMemoryKey / TrackMemoryLookup）。
            // scope：抽屉里改片源时要把整季的版本记忆写进偏好（[PlaybackOptionsState.pick]）。
            val keys = TrackMemoryKey.keysOf(
                itemId = it.id,
                seriesId = it.seriesId,
                seasonId = it.seasonId,
                parentId = it.parentId,
                parentIndexNumber = it.parentIndexNumber,
                type = it.type,
            )
            PlaybackOptionsState(context, it.id, keys, scope, drawerProgressTicks)
        }
    }
    // 键是 optionsState 本身（而不是 drawerItemId）：进度变化会换一个实例，新实例必须重新 load()，
    // 否则抽屉会停在 loading 上。
    LaunchedEffect(optionsState) {
        val options = optionsState ?: return@LaunchedEffect
        options.load()
        // 选中的那一集：抽屉里这份**默认**选择也要落盘 —— 用户按 OK 选中后直接再按一次 OK 开播时，
        // 播放器读到的必须正是抽屉里显示的那一版（同一条 choice.itemId 链路，没有第二套存储）。
        if (drawerItemId != null && drawerItemId == activePending?.itemId) {
            options.persistSelection()
            Log.d(
                DetailLogTag,
                episodePendingLogLine(drawerItemId, options.sources.size, options.drawerModel().source.value, "选中"),
            )
        }
    }
    // 大按钮（播放 / 从 mm:ss 继续 / 从头播放）作用的那一条：**有待播集就是它**，否则维持原行为。
    val actionTarget = pendingItem ?: target
    val resumeTicks = actionTarget?.userData?.playbackPositionTicks ?: 0L
    // 「从头播放」只对**看了一半**的条目出现：没播过（resume = 0）与已看完（≥95%）都不需要。
    // 片长未知（服务器没给 RunTimeTicks）时按"没看完"处理，否则这条按钮会被判据永久藏起来。
    val runtimeTicks = actionTarget?.runTimeTicks ?: 0L
    val fromStartVisible = resumeTicks > 0L &&
        (runtimeTicks <= 0L || resumeTicks * 100L < runtimeTicks * 95L)
    // 继续播放的是某一集时，动作行上方标出当前集名；电影、没有进度的集都不显示。
    val currentEpisode = actionTarget?.takeIf { resumeTicks > 0L }?.let { currentEpisodeLabel(it) }
    // 目标还在解析（剧集要等 NextUp / 本季第一集）：按钮禁用并直说在等什么，
    // 而不是给一个按下去会 400 的按钮。
    val playLabel = when {
        actionTarget == null && state.playTargetPending -> "正在载入剧集…"
        // 有待播集：按钮直接点名"会播哪一集"（那一集的片源由下方抽屉决定），不让用户猜按钮认谁。
        pendingItem != null -> pendingPlayButtonLabel(pendingItem.indexNumber)
        resumeTicks > 0L -> "从 " + formatDuration(resumeTicks.ticksToMillis()) + " 继续"
        else -> "播放"
    }

    /** 开播日志里的片源名：抽屉此刻正对着这一条就用它显示的版本名，否则用落盘记忆里的 sourceId。 */
    fun playedSourceLabel(id: String): String {
        val live = optionsState?.takeIf { it.itemId == id }?.drawerModel()?.source?.value
        return playSourceLabel(live, rememberedChoice(context, id)?.sourceId)
    }

    /**
     * 大按钮 / 从头播放共用的开播入口：**有待播集就播它**（用它自己那份已选片源），否则维持原行为。
     *
     * 选择怎么到播放器：抽屉把选择写进 choice.itemId（[PlaybackOptionsState.persistSelection] 落盘），
     * 这里只调 [onPlayDirect] —— 它把这份选择交给 [PlaybackChoice]，播放器在 load 里 consume。
     * 所以"抽屉里选的那一版"和"开播真正用的一版"是同一条链路，不存在第二条存储。
     */
    fun startPlayback(fromStart: Boolean) {
        val episode = pendingItem
        val item = episode ?: target ?: return
        val resume = when {
            fromStart -> 0L
            episode != null -> episode.userData?.playbackPositionTicks ?: 0L
            else -> resumeTicks
        }
        // 电影不走待播这条路径：只有真正开播一集时才记这一行（tag=Detail）。
        if (item.type?.equals("Episode", ignoreCase = true) == true) {
            Log.d(DetailLogTag, episodePlayLogLine(item.id, playedSourceLabel(item.id)))
        }
        onPlayDirect(item, resume)
    }

    /**
     * 集卡片按键：第一次 OK 只把它**选中**（[episodePressOnOk] 的 play 位是 false，
     * **一个播放请求都不会发**），同一集第二次 OK 才真的开播，带的正是抽屉里给它选好的片源。
     * 在另一集上按 OK = 改选那一集（play 仍是 false），不会误播。
     */
    val onEpisodePress: (ItemDto) -> Unit = { episode ->
        val result = episodePressOnOk(activePending, episode.id, state.seasonId)
        pendingEpisode = result.pending
        if (result.play) {
            Log.d(DetailLogTag, episodePlayLogLine(episode.id, playedSourceLabel(episode.id)))
            onPlayDirect(episode, episode.userData?.playbackPositionTicks ?: 0L)
        }
        // 选中日志不在这里打：此刻抽屉的数据多半还在路上，"sources=N 片源=…"要到手了才有意义
        // （见上面 LaunchedEffect(optionsState) 里那一行，来源=选中）。
    }

    /**
     * 焦点落到某一集：**只移动焦点**（[episodePendingOnFocus] 原样返回选中态）——
     * "焦点变化不产生选中态、也不切抽屉"这条要求就落在这里。
     */
    val onEpisodeFocus: (ItemDto) -> Unit = { episode ->
        pendingEpisode = episodePendingOnFocus(pendingEpisode, episode.id)
    }

    /**
     * 记下当前可见区块的高度（px）：滚到深处后标题区不再组合，而"到 offset = 0 还差多少"
     * 仍要由"首可见区块上方那些区块的高度之和"算出来（见 [detailScrollOffsetPx]）。
     */
    fun rememberBlockSizes() {
        listState.layoutInfo.visibleItemsInfo.forEach { blockSizes[it.index] = it.size }
    }

    /** 当前纵向滚动量（px，0 = 真正最顶端）；上方区块高度还没量到 → null（位置不可知）。 */
    fun scrollOffsetPx(): Float? {
        val first = listState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return null
        return detailScrollOffsetPx(first.index, first.offset.toFloat()) { blockSizes[it] }
    }

    /**
     * 回顶：焦点**纵向进入**顶部动作行时，平滑滚到 `offset = 0`（真正的最顶端，标题与封面
     * 回到画面）。
     *
     * 动画与页面其它纵向滚动**同一个**弹簧：[wbSpringScrollBy] 内部就是 `WbMotion.standard`
     * （≈260–300ms 缓出），不是瞬间到位、也不是更快的一档；只有 [LocalUiAnimations] 关掉时才一次到位。
     *
     * 从「季」上来与从「剧集」上来走的是**同一个入口**：触发条件只看"焦点是不是从行外进的
     * 这一行"，不看标题区此刻还在不在组合里、也不看当前滚了多深。
     */
    fun returnToTop(from: String) {
        rememberBlockSizes()
        // 首帧还没布局：没有可滚的东西，也不该记一条假日志。
        if (listState.layoutInfo.visibleItemsInfo.isEmpty()) return
        val distance = scrollOffsetPx()
        if (!detailTopReturnNeeded(distance)) {
            Log.d(TopReturnLogTag, "详情回顶：从=" + from + " 已在顶端(位移=0px)→不触发")
            return
        }
        // 新目标直接覆盖旧目标：连按"上"不会排队一串动画。
        revealJob?.cancel()
        revealJob = scope.launch {
            val startedAt = System.currentTimeMillis()
            when {
                // 动画关闭：与 [wbSpringScrollBy] 的契约一致，一次到位（等同 snap）。
                !animated -> listState.scrollToItem(HeadIndex)
                // 与页面其它纵向滚动同一条弹簧（`animateScrollBy(…, WbMotion.standard)`）。
                distance != null -> wbSpringScrollBy(listState, -distance, animated = true)
                // 上方区块高度还没量到（正常路径走不到）：按索引贴合，至少保证回到顶端。
                else -> listState.animateScrollToItem(HeadIndex)
            }
            Log.d(
                TopReturnLogTag,
                detailTopReturnLine(from, distance, System.currentTimeMillis() - startedAt),
            )
        }
    }

    /**
     * 把第 [index] 个纵向区块带进视口：**按当前真实布局算最小必要位移（px）**。
     *
     * - 判据全用 [androidx.compose.foundation.lazy.LazyListLayoutInfo] 的像素量
     *   （offset / size / viewportStartOffset / viewportEndOffset），这里不做任何 dp 换算。
     * - 区块已完整可见 → [verticalRevealDelta] 返回 0 → **不发滚动命令**，纵向位置一动不动。
     * - [allowScroll] = false 时只打日志、绝不滚动：横向换按钮走的就是这条。
     * - 区块根本没进组合（必然不可见）才退回按索引贴合；动画关闭时一次到位，不做插值。
     */
    fun revealBlock(index: Int, label: String, allowScroll: Boolean) {
        rememberBlockSizes()
        val info = listState.layoutInfo
        val viewportStart = info.viewportStartOffset.toFloat()
        val viewportEnd = info.viewportEndOffset.toFloat()
        val row = info.visibleItemsInfo.firstOrNull { it.index == index }
        val delta = row?.let {
            verticalRevealDelta(it.offset.toFloat(), it.size.toFloat(), viewportStart, viewportEnd)
        }
        // scrollY(px)：以标题区顶边为基准的累计滚动量（Compose 的 item offset 以内容起点为 0，
        // 往下滚时它变负）。标题区未组合时位置不可知，日志里记 -1。
        val headRow = info.visibleItemsInfo.firstOrNull { it.index == HeadIndex }
        val scrollPx = if (headRow != null) (-headRow.offset).coerceAtLeast(0).toFloat() else -1f
        val effective = if (allowScroll) delta else 0f
        val willScroll = allowScroll && (delta == null || delta != 0f)
        Log.d(
            DetailLogTag,
            detailFocusLogLine(
                target = label,
                viewportDpWidth = configuration.screenWidthDp,
                viewportDpHeight = configuration.screenHeightDp,
                viewportPxWidth = info.viewportSize.width,
                viewportPxHeight = info.viewportSize.height,
                density = localDensity.density,
                scrollYPx = scrollPx,
                targetScrollYPx = if (scrollPx < 0f || effective == null) -1f else scrollPx + effective,
                judge = if (!allowScroll) {
                    "同一行内横向移动→不参与纵向贴合"
                } else {
                    verticalRevealJudge(
                        composed = row != null,
                        offset = row?.offset?.toFloat() ?: 0f,
                        size = row?.size?.toFloat() ?: 0f,
                        viewportStart = viewportStart,
                        viewportEnd = viewportEnd,
                        deltaPx = delta,
                    )
                },
                scrolled = willScroll,
            ),
        )
        if (!willScroll) return
        revealJob?.cancel()
        revealJob = scope.launch {
            if (delta == null) {
                if (animated) listState.animateScrollToItem(index) else listState.scrollToItem(index)
            } else {
                // 最小必要位移；[wbSpringScrollBy] 在动画关闭时走 scrollBy（一次到位，等同 snap）。
                wbSpringScrollBy(listState, delta, animated)
            }
        }
    }

    /**
     * 动作行的焦点回调（4–5 个按钮共用）。
     *
     * [focused] 为 true 时：
     *  - [focusedBlock] 还不是动作行 = **从别的区块纵向进来** → 回顶（[returnToTop]）：
     *    焦点一落到这一行，页面就平滑滚回 `offset = 0`。从「季」上来、从「剧集」上来、
     *    从演员 / 相关影片上来全走这一条，触发条件里不含"标题区是否还可见"这类跟滚动深度
     *    有关的条件（旧实现正是靠它挑分支，才有"从季上来不回顶"）。
     *  - 已经是动作行 = **行内横向换按钮**（播放 → 从头播放 → 播放选项 → 已看 → 收藏）
     *    → allowScroll=false：一条纵向滚动命令都不发，只打日志。
     */
    fun onActionFocus(label: String, focused: Boolean) {
        if (!focused) return
        val entering = focusedBlock != BlockActions
        val from = blockLabel(focusedBlock)
        focusedBlock = BlockActions
        // 选中态不在这里动：焦点离开集列表到按钮行，选中的那一集与抽屉里它的片源都保留。
        if (entering && navigationJob?.isActive != true) returnToTop(from)
        else if (!entering) revealBlock(ActionsIndex, label, allowScroll = false)
    }

    /**
     * 三列抽屉的焦点回调。
     *
     * 抽屉紧贴动作行下方，所以从动作行按「下」进来时**不回顶**：只补最小必要位移，
     * 正常情况下位移就是 0（这一排本来就跟着动作行在同一屏里）。
     * 展开某一列会让区块变高，[onColumnReveal] 再贴合一次，保证展开出来的列表不会吊在视口下缘外。
     */
    fun onOptionsFocus(label: String) {
        val entering = focusedBlock != BlockOptions
        val from = blockLabel(focusedBlock)
        focusedBlock = BlockOptions
        // 选中态同样不动：抽屉一直对着选中的那一集（[drawerOwnerItemId] 只看选中，不看焦点）。
        if (entering && navigationJob?.isActive != true) returnToTop(from)
        else if (!entering) revealBlock(OptionsIndex, label, allowScroll = false)
    }

    /**
     * 内容区各区块（剧集列表 / 季列表 / 演员 / 相关影片）的焦点记账。
     *
     * [block] 是区块身份，[index] 是它在 [LazyColumn] 里的固定下标 —— 只有**从别的区块纵向进来**
     * 才贴合一次。focusGroup 汇总整行焦点，方向导航按区块顺序查找目标。
     */
    fun contentBlockModifier(block: Int, index: Int, label: String): Modifier =
        Modifier.onFocusChanged { focus ->
            if (!focus.hasFocus) return@onFocusChanged
            val entering = focusedBlock != block
            focusedBlock = block
            if (pendingBlock == index) pendingBlock = null
            // moveToBlock() already owns the scroll while a directional transition is in flight.
            // Do not start a second bring-into-view animation from the focus callback itself.
            if (navigationJob?.isActive != true) {
                revealBlock(index, label, allowScroll = entering)
            }
        }.focusGroup()

    fun blockForIndex(index: Int): Int = when (index) {
        ActionsIndex -> BlockActions
        OptionsIndex -> BlockOptions
        EpisodesIndex -> BlockEpisodes
        SeasonsIndex -> BlockSeasons
        PeopleIndex -> BlockPeople
        SimilarIndex -> BlockSimilar
        else -> NoBlock
    }

    // 先启动滚动让目标参与布局，同时尽早请求焦点。离屏 LazyColumn item 没有可用的焦点节点，
    // 但目标一进入组合就应立即接收焦点，不能等整段滚动动画结束。
    fun moveToBlock(index: Int) {
        if (navigationJob?.isActive == true) {
            if (pendingBlock != index) queuedBlock = index
            return
        }
        revealJob?.cancel()
        pendingBlock = index
        queuedBlock = null
        navigationJob = scope.launch {
            val requester = when (index) {
                ActionsIndex -> playFocus
                else -> firstContentFocus[index]
            }

            if (index == PeopleIndex) peopleRowState.scrollToItem(0)
            if (index == SimilarIndex) similarRowState.scrollToItem(0)

            // 滚动和聚焦并行进行。旧逻辑等待 LazyColumn 动画完整结束，再额外等两帧才
            // requestFocus，导致按键后焦点框明显晚于按键。滚动仍保留原有平滑动画，
            // 目标节点一进入组合就立即接收焦点。
            val scrollJob = launch {
                // 播放和片源都回到详情页最顶端。其它区块只做最小必要位移。
                if (index == ActionsIndex || index == OptionsIndex) {
                    if (animated) listState.animateScrollToItem(HeadIndex) else listState.scrollToItem(HeadIndex)
                } else {
                    val targetInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                    if (targetInfo == null) {
                        if (animated) listState.animateScrollToItem(index) else listState.scrollToItem(index)
                    } else {
                        val info = listState.layoutInfo
                        val delta = verticalRevealDelta(
                            targetInfo.offset.toFloat(),
                            targetInfo.size.toFloat(),
                            info.viewportStartOffset.toFloat(),
                            info.viewportEndOffset.toFloat(),
                        )
                        if (delta != 0f) wbSpringScrollBy(listState, delta, animated)
                    }
                }
            }
            var focused = false
            for (attempt in 0 until DetailFocusRetryFrames) {
                if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                    focused = true
                    break
                }
                withFrameNanos { }
            }
            // 保证本次导航的滚动协程在清理 pending 状态前结束，避免下一次方向键与旧
            // 的动画相互覆盖。焦点本身已经在上面的重试中尽早落地。
            scrollJob.join()
            if (focused) focusedBlock = blockForIndex(index)
            Log.d(DetailLogTag, "区块导航：target=" + index + " focused=" + focused)

            pendingBlock = null
        }.also { job ->
            job.invokeOnCompletion {
                if (navigationJob === job) {
                    navigationJob = null
                    val next = queuedBlock
                    queuedBlock = null
                    if (next != null && next != index) {
                        scope.launch { moveToBlock(next) }
                    }
                }
            }
        }
    }

    val focusableBlocks = listOfNotNull(
        ActionsIndex,
        OptionsIndex,
        EpisodesIndex.takeIf { state.isSeries && !state.episodesLoading && (state.episodes.isNotEmpty() || state.episodesError != null) },
        SeasonsIndex.takeIf { state.isSeries && state.seasons.isNotEmpty() },
        PeopleIndex.takeIf { item.people.any { !it.name.isNullOrBlank() } },
        SimilarIndex.takeIf { state.similar.isNotEmpty() },
    )

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            // 片源抽屉有自己的 preview handler，列内上下移动和跨区块出口必须由抽屉处理。
            // 其它区块在 preview 阶段抢先接管上下键，避免 Compose 默认二维搜索先跳到返回按钮。
            if (focusedBlock == BlockOptions) return@onPreviewKeyEvent false
            val direction = when (event.key) {
                Key.DirectionUp -> -1
                Key.DirectionDown -> 1
                else -> return@onPreviewKeyEvent false
            }
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val current = when (focusedBlock) {
                BlockActions -> ActionsIndex
                BlockOptions -> OptionsIndex
                BlockEpisodes -> EpisodesIndex
                BlockSeasons -> SeasonsIndex
                BlockPeople -> PeopleIndex
                BlockSimilar -> SimilarIndex
                else -> return@onPreviewKeyEvent false
            }
            // When an animation is active, calculate the next target from the queued destination.
            // This makes rapid up/down presses cancel out naturally instead of being interpreted
            // against the block that is still animating on screen.
            val navigationCurrent = queuedBlock ?: pendingBlock ?: current
            val target = detailAdjacentBlock(focusableBlocks, navigationCurrent, direction)
                ?: return@onPreviewKeyEvent if (direction < 0 && current == ActionsIndex) {
                    // Keep the vertical edge inside the detail page. Compose's default
                    // two-dimensional search otherwise sees the fixed back button above the
                    // LazyColumn and moves focus there when Up is pressed at the action row.
                    // The playback button is the explicit top anchor for the whole page.
                    runCatching { playFocus.requestFocus() }
                    true
                } else {
                    true
                }
            moveToBlock(target)
            true
        },
        contentPadding = PaddingValues(top = 12.dp, bottom = WbDimens.ScreenPadV),
    ) {
        item(key = "head") {
            Column {
                DetailTitle(item)
                Spacer(Modifier.height(10.dp))
                MetaLine(
                    item = item,
                    modifier = Modifier.padding(horizontal = WbDimens.ScreenPadH),
                )
                Spacer(Modifier.height(14.dp))
                OverviewBlock(
                    overview = item.overview.orEmpty(),
                    expanded = state.overviewExpanded,
                    onToggle = { state.toggleOverview() },
                )
                // 区块之间统一 20dp。
                Spacer(Modifier.height(20.dp))
            }
        }
        // 当前集名称：动作行上方单独一行。这个 item **恒定存在**（无内容时高度为 0），
        // 否则下面区块的 LazyColumn 下标会随条目类型（电影/剧集）漂移，焦点贴合就会滚错位置。
        item(key = "now-playing") {
            Column(Modifier.fillMaxWidth().padding(horizontal = WbDimens.ScreenPadH)) {
                val label = currentEpisode
                if (label != null) {
                    Text(
                        label,
                        style = WbSoftCaption,
                        color = WbColor.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        // 动作行：**必须是普通 Row**，按钮永远同一行、绝不换行（没有 FlowRow、没有 weight、
        // 文案 maxLines = 1）。换行会让"横向换按钮"变成"纵向换行"，那才是焦点移动改变纵向位置。
        item(key = "actions") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = WbDimens.ScreenPadH)
                    .then(contentBlockModifier(BlockActions, ActionsIndex, "动作行")),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailButton(
                    text = playLabel,
                    // 直连播放：有待播集就播它（用它自己那份已选片源），没有就播当前条目
                    // （用记住的选择，没有记忆就走服务器默认轨）。
                    onClick = { startPlayback(fromStart = false) },
                    primary = true,
                    enabled = actionTarget != null,
                    leadingGlyph = true,
                    focusRequester = playFocus,
                    onFocusChanged = { focused ->
                        onPlayFocusChanged(focused)
                        onActionFocus("播放", focused)
                    },
                )
                // 「从头播放」紧挨「从 mm:ss 继续」右侧：走同一条播放路径（onPlayDirect），
                // 只把起点换成 0 —— 记住的音轨/字幕选择（PlaybackChoice）照旧带上。
                // 次级按钮：白 8% / 焦点 14% 叠层 + 焦点环 + 1.01 缩放。
                if (fromStartVisible) {
                    DetailButton(
                        text = "从头播放",
                        // 同一条开播入口，只把起点换成 0：待播集同样优先，选好的片源照旧带上。
                        onClick = { startPlayback(fromStart = true) },
                        onFocusChanged = { onActionFocus("从头播放", it) },
                    )
                }
                // 「播放选项」这颗按钮与它弹出的面板已经去掉：片源/字幕/音轨改在下面的三列抽屉里选
                // （见 track-drawer 区块），这一排只剩"播放 / 从头播放 / 已看 / 收藏"。
                DetailButton(
                    text = if (state.played) "标记为未看" else "标记为已看",
                    onClick = { scope.launch { state.togglePlayed() } },
                    // 文案走纯白（不是 #F2F5F9 的 TextPrimary）；禁用态仍由 DetailButton 压成低透明度。
                    textColor = Color.White,
                    onFocusChanged = { onActionFocus("已看", it) },
                )
                DetailButton(
                    text = if (state.favorite) "取消收藏" else "收藏",
                    onClick = { scope.launch { state.toggleFavorite() } },
                    onFocusChanged = { onActionFocus("收藏", it) },
                )
            }
        }
        // 三列抽屉：片源 / 字幕 / 音轨。位置固定在动作行**下方**、内容区**上方**（需求第 2 条），
        // 这一项恒定存在（没有播放目标时三列显示占位说明），否则下面区块的 LazyColumn 下标会漂移，
        // 焦点贴合就会滚错位置。
        item(key = "track-drawer") {
            val model = optionsState?.drawerModel() ?: pendingDrawerModel("无播放目标")
            DetailTrackDrawer(
                model = model,
                onPick = { column, position ->
                    optionsState?.pick(column, position)
                    // 用户在这一条上改了一版：日志点名选择落在哪个 itemId 上（待播集也有自己的一行）。
                    val owner = drawerItemId
                    if (column == DrawerColumn.Source && owner != null) {
                        Log.d(
                            DetailLogTag,
                            episodePendingLogLine(
                                owner,
                                optionsState?.sources?.size ?: 0,
                                optionsState?.drawerModel()?.source?.value.orEmpty(),
                                "抽屉",
                            ),
                        )
                    }
                },
                // 长按不再有额外动作（C2：本季偏好由"这一季第一次播放"决定，见 SeasonSourceMemory）；
                // 普通选中写会话覆盖，只有"这一集还没看过"时才顺手写成本季记忆（PlaybackOptionsState.pick）。
                onColumnFocus = { label -> onOptionsFocus(label) },
                onColumnReveal = { label ->
                    if (navigationJob?.isActive != true) revealBlock(OptionsIndex, label, allowScroll = true)
                },
                // 未展开时按方向键上来的显式落点就是这颗播放按钮。
                firstFocusRequester = firstContentFocus[OptionsIndex],
                playFocus = playFocus,
                onExitUp = { moveToBlock(ActionsIndex) },
                onExitDown = { detailAdjacentBlock(focusableBlocks, OptionsIndex, 1)?.let(::moveToBlock) },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(contentBlockModifier(BlockOptions, OptionsIndex, "三列抽屉"))
                    .padding(horizontal = WbDimens.ScreenPadH)
                    .padding(top = 12.dp),
            )
        }
        // 剧集列表：**在季列表之前**（用户要求：集选项挪到季选项上面）。
        // 这一项恒定存在（电影 / 非剧集时高度为 0），否则下面区块的 LazyColumn 下标会漂移，
        // 焦点贴合就会滚错位置。
        item(key = "episodes") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(contentBlockModifier(BlockEpisodes, EpisodesIndex, "剧集列表")),
            ) {
                if (state.isSeries) {
                    Spacer(Modifier.height(20.dp))
                    SeriesSection(
                        state = state,
                        // 选中（＝待播）的那一集：集卡片自己画选中描边 + 待播角标。
                        pendingEpisodeId = activePending?.itemId,
                        // 焦点只是焦点：不改选中态，也不切抽屉（见 episodePendingOnFocus）。
                        onEpisodeFocus = onEpisodeFocus,
                        // 按 OK 不再直接开播：第一次选中、同一集第二次才播（判定在 episodePressOnOk）。
                        onEpisodePress = onEpisodePress,
                        firstFocusRequester = firstContentFocus[EpisodesIndex],
                    )
                }
            }
        }
        // 季列表：紧跟在剧集列表**下面**。没有季（电影）时整块高度为 0，不画空的"季"标题。
        item(key = "seasons") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(contentBlockModifier(BlockSeasons, SeasonsIndex, "季列表")),
            ) {
                if (state.isSeries && state.seasons.isNotEmpty()) {
                    // 与剧集列表之间 12dp：和改动前"季海报 → 剧集"那一处是同一个间距。
                    Spacer(Modifier.height(12.dp))
                    SeasonSection(state, firstFocusRequester = firstContentFocus[SeasonsIndex])
                }
            }
        }
        // 演员：接在季列表下面。没有演员数据时高度为 0。
        item(key = "people") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(contentBlockModifier(BlockPeople, PeopleIndex, "演员")),
            ) {
                if (item.people.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    PeopleRow(
                        people = item.people,
                        onOpenPerson = onOpenPerson,
                        rowState = peopleRowState,
                        firstFocusRequester = firstContentFocus[PeopleIndex],
                    )
                }
            }
        }
        // 电影底部的"你可能还喜欢"：接在演员下面；剧集没有这一行（similar 为空，高度为 0）。
        item(key = "similar") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(contentBlockModifier(BlockSimilar, SimilarIndex, "相关影片")),
            ) {
                if (state.similar.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    SimilarRow(
                        items = state.similar,
                        onOpenDetail = onOpenDetail,
                        listState = similarRowState,
                        firstFocusRequester = firstContentFocus[SimilarIndex],
                    )
                }
            }
        }
    }
}
