package com.whitebear.emby.ui.screens.settings

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.data.PLAYER_ENGINE_EXOPLAYER
import com.whitebear.emby.core.data.PLAYER_ENGINE_MPV
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.chosenPlayerEngine
import com.whitebear.emby.core.data.withChosenEngine
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.net.WbLog
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.ui.components.BackGlyph
import com.whitebear.emby.ui.components.FocusableButton
import com.whitebear.emby.ui.components.WbIconButton
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbToast
import com.whitebear.emby.ui.components.rememberWbPrefs
import com.whitebear.emby.ui.components.rememberWbSession
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftPanelCorner
import com.whitebear.emby.ui.components.WbSoftPanelPad
import com.whitebear.emby.ui.components.WbSoftRowGap
import com.whitebear.emby.ui.components.WbSoftRowPadH
import com.whitebear.emby.ui.components.WbSoftRowPadV
import com.whitebear.emby.ui.components.backdropSnapshot
import com.whitebear.emby.ui.components.panelSurface
import com.whitebear.emby.ui.components.wbAnimate
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbPanelSlideSpec
import com.whitebear.emby.ui.components.wbPanelSpec
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.screens.player.DecodeMode
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.PosterScale
import com.whitebear.emby.ui.theme.UiAppearanceStore
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import com.whitebear.emby.ui.theme.rememberUiAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 面板宽度占屏宽比例（需求上限 50%）。 */
private const val PANEL_WIDTH_FRACTION = 0.46f

/** 右侧遮罩的黑度（苹果化后更柔和）。 */
private const val SCRIM_ALPHA = 0f

/** 面板内各行依次进场的相邻延迟：第 i 项等 i × 35ms。 */
private const val STAGGER_STEP_MS = 35L

/** 首次请求焦点前先让出的一帧：等面板里的节点真正挂上焦点系统。 */
private const val FOCUS_FIRST_FRAME_MS = 32L

/** 面板内各行进场的起始位移：从左侧 24dp 滑到 0。 */
private val StaggerSlideIn = 24.dp

/** 子页 ⇄ 根页**内容区**的方向性轻量位移：进子页从右 +16dp，回根页从左 -16dp（标题栏不参与）。 */
private val PageSlideShift = 16.dp

/**
 * 层次（从底到顶）：
 *  1. 模糊快照层 —— [backdropSnapshot]，画在面板**正后方**（面板的兄弟节点，满屏 Box 里只铺左侧）。
 *     源矩形取快照的「原屏幕左 46% × 满高」，目标矩形是 `面板宽 × 1.12`（≈ 51.5% 屏宽）× 满高、
 *     左上角对齐，alpha 0.92 —— 留 8% 给实时画面透气，但透出来的主要是糊过的画面；
 *  2. 面板半透明底 —— [panelSurface] 里的 WbColor.Bg 55%，所以静止态（reveal = 1）也是透的；
 *  3. 文字暗层 —— WbColor.Bg 18%，压在透上来的模糊画面上保白字可读（发虚就调到 0.28 封顶）；
 *  4. 白色 6% 提亮 —— 苹果设置页那种微微发亮的层次。
 *
 * 这里**没有**第 5 层：以前还有一道「右缘 1dp 白 12% 描边」，在深色面板上就是一条隐约的灰竖线
 * （用户："设置面板右边有一条隐约的灰线"）。面板与主页的分界由 46% 宽度 + 右侧圆角 + 提亮层说清，
 * 那一条线已经删掉，不要再加回来。
 *
 * 为什么快照层要在面板**外面**：以前这四层全画在面板自己的 drawBehind 里、底下还垫一层不透明
 * WbColor.Bg，于是滑入过程中面板 alpha < 1 看着是透的，一停下来 alpha = 1 就完全不透。
 * 现在面板只留 55% 的底，糊过的画面来自它背后那一层，透明和模糊才同时成立。
 *
 * 两层用**同一个** reveal 值驱动位移/淡入，共用一条曲线，所以不会出现背景先单独露一帧。
 */

/** 播放器说明：两个选项都是内置引擎，不再依赖外部 mpv-android。 */
private const val PLAYER_SUBTITLE = "MPV 使用内置 libmpv 播放，兼容性更好；ExoPlayer 使用系统解码"

/** 引擎日志的 tag：和设备日志里的「引擎决策」同一路，两边能直接对上。 */
private const val TAG_PLAYER = "Player"

/** 栈只留前 5 帧：调用点就在这几帧里，再往下是 Compose 内部噪声。 */
private const val STACK_FRAMES = 5

/**
 * 引擎偏好真的落盘时打一行：写成什么、被哪一次交互触发、以及前 5 帧调用栈。
 *
 * 一条写入一行，不在别处重复打（组合期、焦点变化都不写，见 OptionSlider 的换档出口）。
 */
private fun logEngineWrite(engine: String, trigger: String) {
    val stack = Throwable().stackTrace
        .drop(1)
        .take(STACK_FRAMES)
        .joinToString(" ← ") { frame ->
            frame.className.substringAfterLast('.') + "." + frame.methodName + ":" + frame.lineNumber
        }
    WbLog.warn(
        TAG_PLAYER,
        "引擎偏好写入：engine=" + engine + " chosen=true 触发=" + trigger + "（stack=" + stack + "）",
    )
}

/** MPV | EXOPLAYER（持久化值 → 显示文案）。 */
private val PLAYER_OPTIONS = listOf(PLAYER_ENGINE_MPV to "MPV（内置）", PLAYER_ENGINE_EXOPLAYER to "ExoPlayer")

/** 所有布尔项统一用两档滑块：左「关」右「开」。 */
private val SWITCH_OPTIONS = listOf(false to "关", true to "开")

/** 卡片尺寸五档（很小/小/中/大/很大），枚举顺序即滑轨方向。 */
private val POSTER_SCALE_OPTIONS = PosterScale.entries.map { it to it.label }

private val SORT_OPTIONS = listOf(
    "SortName" to "名称",
    "DateCreated" to "添加时间",
    "ProductionYear" to "年份",
    "CommunityRating" to "评分",
)

/**
 * 「解码方式」的档位与文案从播放器那一侧的同名对象取（[DecodeMode]），设置页不再抄一份枚举 ——
 * 播放器面板和设置页读写的是同一个键，档位名一旦分叉，用户会在两个地方看到两套说法。
 *
 * 画面缩放 / 最大码率 / 转码质量 / 倍速 / 快进步长 / 音频延迟这几项的**控件**
 * 已经搬去播放页面：设置页只留"这一项是什么"的开关，一次性调好的东西跟着播放器走。对应的 prefs
 * 键一个都没动（播放器仍然按老名字读），所以搬走的只是 UI，不是配置。
 *
 * 音轨编码优先级的**只读卡与恢复默认按钮**也不在这里了（同上，属于播放页面）。prefs 键
 * （[PlaybackPrefs.audioCodecPriority] / [PlaybackPrefs.preferPassthroughAudio]）与 AudioCodecPriority
 * 的判定逻辑照旧保留，默认音轨仍然按它们挑。
 */
private val DECODE_OPTIONS = DecodeMode.VALUES.map { it to DecodeMode.label(it) }

/** 持久化字符串 → 选项值；未知值退回默认档。 */
private fun optionKey(options: List<Pair<String, String>>, value: String?, fallback: String): String =
    options.firstOrNull { it.first.equals(value, ignoreCase = true) }?.first ?: fallback

/** 提示药丸在屏幕上的停留时长。 */
private const val TOAST_MS = 1800L

/**
 * 面板内的焦点边界：给某个方向钉一个目标，null 表示该方向保持默认（交给几何搜索）。
 * 传 [FocusRequester.Cancel] 表示"到此为止，不要再往外找"——焦点留在原地，
 * 不会跑到面板背后的首页上。
 */
private fun Modifier.panelFocus(
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    left: FocusRequester? = null,
    right: FocusRequester? = null,
): Modifier = focusProperties {
    up?.let { this.up = it }
    down?.let { this.down = it }
    left?.let { this.left = it }
    right?.let { this.right = it }
}

/**
 * 设置面板里每个可聚焦行的裁切余量：焦点放大不会被面板边缘 / 滚动视口切掉。
 *
 * 面板宽 46%、内容左右各 28dp，纵向却贴着滚动视口：第一行贴视口上沿、滚到底时最后一行贴下沿，
 * 1.01 放大后的圆角与 1dp 内描边就会落到视口之外。把余量放在行容器**最外层**，滚动会把
 * "整行（含余量）"带进可视区，描边永远有落点。
 *
 * 焦点框现在画在整页共享的那一个 overlay 上（[com.whitebear.emby.ui.components.wbFocusableFrame]），
 * 不再由行自己描边，所以 4dp 外扩也不会被面板裁掉；保留 3dp 是为了不动既有布局（行间距、面板
 * 内边距都按这个值排过），也顺手兜住 4K 上 1.01 缩放的实际溢出。
 */
internal val FocusScaleSlack: Modifier = Modifier.padding(3.dp)

/** 换页起点的方向：进子页从右侧（+），回根页从左侧（-）。 */
private fun pageSlideStart(category: SettingsCategory?): Float =
    if (category != null) PageSlideShift.value else -PageSlideShift.value

/**
 * 面板里"按索引依次进场"：第 [index] 项先等 `index × [STAGGER_STEP_MS]`，再淡入并从左侧
 * [StaggerSlideIn] 滑到位（透明度 gentle、位移 standard）。
 *
 * 只动图层的 alpha / translationX，不动布局：所有行从第一帧起就占满自己的位置，进场过程中
 * 列表不会因为"某一行刚变可见"整体上下跳，滚动位置与焦点几何都不受影响。
 *
 * ⚠ 这一层是按 alpha 合成的图层，**绘制内容一旦超出图层边界就会被裁**（alpha < 1 时要先合成到
 * 一张离屏缓冲，缓冲范围就是图层边界）。所以调用方必须把 [FocusScaleSlack] 放在本函数**之后**
 * （= 图层里面）：反过来放，焦点环（1.01 放大 + 2dp 描边画在控件边界之外）在进场那 400 多毫秒里
 * 左右两侧会被切掉，要等 alpha 到 1 才恢复——设置页「服务器」「关于」两页曾经正是这个症状。
 *
 * 复位：面板关闭时整棵子树由外层 AnimatedVisibility 移除，这里的 `arrived` 随之丢弃；
 * 下次打开、以及子页 ⇄ 根页换页（换页会重建那一页的组合）都是全新的一轮，进场自然重放。
 * 关掉 UI 动画（[LocalUiAnimations] = false）时直接返回原 Modifier：不挂图层、不延迟，一次性到位。
 */
@Composable
internal fun Modifier.wbStaggerIn(index: Int): Modifier {
    if (!LocalUiAnimations.current) return this
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (index > 0) delay(index * STAGGER_STEP_MS)
        arrived = true
    }
    // 面板整族一条 spec：淡入与位移都是 WbMotion.panel()，与面板本身的滑入同一个时长。
    val alpha by wbAnimate(target = if (arrived) 1f else 0f, spec = WbMotion.panel())
    val shift by wbAnimate(
        target = if (arrived) 0f else -StaggerSlideIn.value,
        spec = WbMotion.panel(),
    )
    return this.graphicsLayer {
        this.alpha = alpha
        translationX = shift.dp.toPx()
    }
}

/**
 * 设置面板：贴屏幕左边缘、宽 46%、右侧两个角（右上 + 右下）都是 [WbSoftPanelCorner] 圆角，
 * 叠在主页之上（主页仍在下层组合）。右下角必须与右上角同值：只圆上面一只角时，面板下沿是一条
 * 直边切在屏幕上，看起来像"右上圆、右下直"。两角都圆也不会被父容器裁掉——外层只有满屏
 * Box / Row，都没有 clip。
 * 左侧半透明遮罩点击等同 BACK 关闭，自身不是可聚焦节点。
 *
 * 结构是两层钻取：根页是分类列表（播放 / 界面 / 服务器 / 关于），点进去是该类子页，
 * 标题栏变成「‹ 返回 分类名」；BACK 或返回项先回根列表，再按一次才关闭面板。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    onSwitchServer: () -> Unit,
    /** 打开面板那一刻现算出来的模糊底衬；null = 还没算好，用不透明底色兜住。 */
    backdrop: ImageBitmap? = null,
) {
    val scope = rememberCoroutineScope()
    val session = rememberWbSession()
    val prefs = rememberWbPrefs()

    // null = 根分类列表；非 null = 该类子页。
    var category by remember { mutableStateOf<SettingsCategory?>(null) }
    var lastCategory by remember { mutableStateOf(SettingsCategory.PLAY) }
    // true = 「关于 → 打赏作者」这一层（第三层）：BACK 先回「关于」，再回根列表，最后才关面板。
    var donateOpen by remember { mutableStateOf(false) }
    // 打赏页里唯一可聚焦的是标题栏那颗「返回」，打开时焦点必须落在它上面。AutoFocus 需要一个
    // "已经到位"的信号，这个旗标由 SubHeader 的焦点回调翻起来（页面每次重进都是全新一轮）。
    var donateHeaderReached by remember { mutableStateOf(false) }
    var loggingOut by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf<String?>(null) }
    val contentScroll = rememberScrollState()
    // 面板顶部的第一个可聚焦节点（根页的关闭 / 子页的返回）；首项「上」直接指回它。
    val headerFocus = remember { FocusRequester() }

    // 面板进场只演一次：起点（位移 = -自身宽度、alpha = 0）在**第一帧**就是 wbAnimate 的初值，
    // 底衬和内容同属一个节点，所以滑入之前它们根本不会被画出来——没有"先出现一个框"的中间帧。
    var entered by remember { mutableStateOf(false) }
    val reveal by wbAnimate(if (entered) 1f else 0f, WbMotion.panel())

    // 遮罩 0 → 0.45 的淡入：等首帧之后再翻 true，wbAnimate 才会真的从 0 出发。
    var scrimIn by remember { mutableStateOf(false) }
    val scrimAlpha by wbAnimate(if (scrimIn) SCRIM_ALPHA else 0f, WbMotion.panel())

    // 换页的方向性推入：起点在组合期就摆好（remember(category)），新页面第一帧就落在 ±16dp 上，
    // 不会"先画一帧在 0、下一帧再跳过去"；0 = 已就位。
    var pageSeen by remember { mutableStateOf(false) }
    val animationsOn = LocalUiAnimations.current
    val pageShift = remember(category, donateOpen) {
        Animatable(if (pageSeen && animationsOn) pageSlideStart(category) else 0f)
    }

    fun savePrefs(transform: (PlaybackPrefs) -> PlaybackPrefs) {
        scope.launch { runCatching { ServiceLocator.prefsStore.update(transform) } }
    }

    fun openCategory(target: SettingsCategory) {
        lastCategory = target
        // 换分类时先把打赏页收掉：它的父页不再是刚才那个，留着就等于挂在一个不存在的父页下面。
        donateOpen = false
        category = target
    }

    /** BACK 语义，由内到外逐层退：打赏页 → 子页 → 根列表，最后一层才真正关闭设置面板。 */
    fun goBack() {
        when {
            donateOpen -> donateOpen = false
            category != null -> category = null
            else -> onBack()
        }
    }

    LaunchedEffect(category, donateOpen) { runCatching { contentScroll.scrollTo(0) } }

    // 打赏页：只有标题栏那颗「返回」可聚焦，焦点在面板打开后请到它身上（这是全页唯一的焦点落点）。
    if (donateOpen) AutoFocus(headerFocus) { donateHeaderReached }

    LaunchedEffect(Unit) {
        entered = true
        scrimIn = true
    }

    // 换页（根页 ⇄ 子页 ⇄ 打赏页）：起点已经由 remember(category, donateOpen) 摆好，这里只负责弹回 0。首屏不动。
    LaunchedEffect(category, donateOpen) {
        pageSeen = true
        if (animationsOn) pageShift.animateTo(0f, WbMotion.panel())
    }

    LaunchedEffect(toastText) {
        if (toastText != null) {
            delay(TOAST_MS)
            toastText = null
        }
    }

    // 面板**正后方**那一层模糊快照（方案 A）：比面板宽 12%、只覆盖左侧、满高。
    // 它和面板共用同一个 reveal 值（同一条滑入 + 淡入曲线），所以不会在面板进场之前单独露一帧；
    // 面板自己的半透明底压在它上面，透出来的就是这张糊过的画面，而不是清晰的实时主页。
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 满屏节点：宽度 = 屏宽，所以位移按面板宽度（屏宽 × 46%）算，与面板自己的位移一致。
                    translationX = -size.width * PANEL_WIDTH_FRACTION * (1f - reveal)
                    alpha = reveal
                }
                .backdropSnapshot(backdrop, PANEL_WIDTH_FRACTION),
        )

        Row(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Back) {
                        goBack()
                        true
                    } else {
                        false
                    }
                },
        ) {
            // 面板贴屏幕左边缘，右侧上下两角圆角（左缘与屏幕边重合，保持直角）；右侧留给遮罩，主页仍在其后。
            //
            // 进场：半透明底 + 文字暗层 + 提亮 + 内容 + 描边都是这一个节点的 drawBehind，从自身宽度外
            // 滑进来并淡入；模糊快照是它背后那个兄弟层，用同一个 reveal，两层不会错位。退场不在这里演：
            // 面板关闭时外层 AnimatedVisibility 会把整个 overlay 摘掉，退场交给它的 exit（[SettingsPanelExitTransition]）。
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(PANEL_WIDTH_FRACTION)
                    .graphicsLayer {
                        translationX = -size.width * (1f - reveal)
                        alpha = reveal
                    }
                    .clip(RoundedCornerShape(topEnd = WbSoftPanelCorner, bottomEnd = WbSoftPanelCorner))
                    .panelSurface(backdrop)
                    .focusGroup(),
            ) {
                Column(Modifier.fillMaxSize()) {
                    val page = category
                    when {
                        // 打赏页是「关于」下面的一层：标题栏和别的子页同一套（‹ 返回 + 标题）。
                        donateOpen -> SubHeader(
                            title = "打赏作者",
                            onBackToRoot = { donateOpen = false },
                            focusRequester = headerFocus,
                            onFocused = { if (it) donateHeaderReached = true },
                        )

                        page == null -> RootHeader(onClose = onBack, focusRequester = headerFocus)

                        else -> SubHeader(
                            title = page.label,
                            onBackToRoot = { category = null },
                            focusRequester = headerFocus,
                        )
                    }

                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            // 换页的方向性推入（进子页从右 / 回根页从左）：只推这一块滚动内容，
                            // 不改布局、不动焦点。**标题栏不在这一层**——整页一起推会把"播放"/"关于"
                            // 这两个大字也从右往左滑一遍，用户读到的是"标题在做横向入场动画"。
                            .graphicsLayer { translationX = pageShift.value.dp.toPx() }
                            .verticalScroll(contentScroll)
                            .padding(
                                start = WbSoftPanelPad,
                                end = WbSoftPanelPad,
                                bottom = WbSoftPanelPad,
                            ),
                    ) {
                        if (donateOpen) {
                            DonatePage()
                        } else when (page) {
                            null -> {
                                CategoryList(
                                    initialIndex = SettingsCategory.entries
                                        .indexOf(lastCategory)
                                        .coerceAtLeast(0),
                                    headerFocus = headerFocus,
                                    onOpen = { openCategory(it) },
                                )
                                // 资源块**不在**根页：它是「服务器」子页里的区块，跟着服务器信息走。
                            }

                            SettingsCategory.PLAY -> PlayPage(
                                prefs = prefs,
                                headerFocus = headerFocus,
                                savePrefs = { transform -> savePrefs(transform) },
                            )

                            SettingsCategory.UI -> UiPage(
                                prefs = prefs,
                                headerFocus = headerFocus,
                                savePrefs = { transform -> savePrefs(transform) },
                            )

                            SettingsCategory.SERVER -> ServerPage(
                                session = session,
                                headerFocus = headerFocus,
                                loggingOut = loggingOut,
                                onSwitchServer = onSwitchServer,
                                onLogout = {
                                    if (!loggingOut) {
                                        loggingOut = true
                                        scope.launch {
                                            runCatching { ServiceLocator.repository.logout() }
                                            loggingOut = false
                                            onLoggedOut()
                                        }
                                    }
                                },
                            )

                            SettingsCategory.ABOUT -> AboutPage(
                                serverVersion = session?.serverVersion,
                                headerFocus = headerFocus,
                                onClearCache = {
                                    (ServiceLocator.repository as? EmbyRepositoryImpl)?.clearCache()
                                    toastText = "缓存已清除"
                                },
                                onOpenDonate = {
                                    // 每次打开都是全新一轮：旗标清掉，AutoFocus 才会真的去请焦点。
                                    donateHeaderReached = false
                                    donateOpen = true
                                },
                            )
                        }
                    }
                }

                toastText?.let { message ->
                    WbToast(
                        text = message,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp),
                    )
                }
            }

            // 右侧遮罩：点击等同 BACK 关闭，且不会成为可聚焦节点；alpha 从 0 淡到 0.45。
            // 只用 graphicsLayer 的 alpha、不叠不透明底：面板滑入之前这里连一块实心矩形都没有。
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer { alpha = scrimAlpha }
                    .background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures { onBack() } },
            )
        }
    }
}

/**
 * 设置页的根分类；根列表里作为钻取入口。
 *
 * 没有「网络」这一页了：网络代理不再有任何界面入口（代理面板已删，服务器页页头那颗按钮也一并
 * 拿掉），代理的 prefs 字段与 core 实现原样保留、默认 NONE，行为等同直连 —— 所以这里也留不出
 * 一个"点进去什么都不能改"的分类。
 */
private enum class SettingsCategory(val label: String, val desc: String) {
    PLAY("播放", "播放器与自动播放"),
    UI("界面", "字号与显示"),
    SERVER("服务器", "连接信息与账号"),
    ABOUT("关于", "版本与缓存"),
}

/**
 * 进页面时把焦点请到指定节点。
 * requester 由调用方用 remember 在本页面内创建：页面每次重新进入都是新实例，
 * 避免复用已 detach 的 FocusRequester 导致请求静默失效。
 */
@Composable
private fun AutoFocus(requester: FocusRequester, reached: () -> Boolean) {
    LaunchedEffect(requester) {
        // 面板进场是 AnimatedVisibility：内容一进组合就会布局，但焦点系统要等这一帧挂完之后才认节点，
        // 所以第一个请求几乎必然落空。先让出一帧再开始重试，首项拿到焦点的时刻不受影响。
        delay(FOCUS_FIRST_FRAME_MS)
        // 用定时器而不是 withFrameNanos：帧时钟在没有动画时可能不推进，会让首个请求永远等不到。
        repeat(60) {
            if (reached()) return@LaunchedEffect
            runCatching { requester.requestFocus() }
            delay(50)
        }
    }
}

/** 只包住一个元素，用 hasFocus 反推该元素是否拿到焦点。 */
@Composable
private fun FocusProbe(onFocus: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.onFocusChanged { if (it.hasFocus) onFocus() }) { content() }
}

@Composable
private fun RootHeader(onClose: () -> Unit, focusRequester: FocusRequester) {
    Row(
        Modifier.fillMaxWidth().padding(
            start = WbSoftPanelPad,
            end = WbSoftRowPadH,
            top = 20.dp,
            bottom = WbSoftRowGap,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("设置", style = WbType.Display, color = WbColor.TextPrimary)
        Spacer(Modifier.weight(1f))
        // 面板最上面那一行：上 / 左 / 右 全部钉住，焦点只能往下回到分类列表。
        WbIconButton(
            onClick = onClose,
            label = "关闭",
            modifier = Modifier.panelFocus(
                up = FocusRequester.Cancel,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            ),
            focusRequester = focusRequester,
        ) { tint ->
            BackGlyph(tint, Modifier.size(18.dp))
        }
    }
}

/**
 * 子页标题栏：「‹ 返回 分类名」，返回项本身可聚焦。
 *
 * [onFocused] 只是把"返回抢到焦点了没有"告诉调用方：打赏页没有别的可聚焦节点，要靠它收口 AutoFocus。
 */
@Composable
private fun SubHeader(
    title: String,
    onBackToRoot: () -> Unit,
    focusRequester: FocusRequester,
    onFocused: (Boolean) -> Unit = {},
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = wbSoftSurface(focused, idle = Color.Transparent, focusedColor = WbSoftFill)
    Row(
        Modifier.fillMaxWidth().padding(
            start = WbSoftRowPadH,
            end = WbSoftPanelPad,
            top = 16.dp,
            // 标题 → 首行 = 16dp，与行间距同一个值（[SETTINGS_HEADER_ROW_GAP_DP]）：
            // 以前这里是 10dp，读起来像"标题下面挤着第一行、行与行之间却更松"。
            bottom = WbSoftRowGap,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                // 「返回」在面板最上沿：上 / 左 / 右 都留在面板内（下按进内容首项）。
                .panelFocus(
                    up = FocusRequester.Cancel,
                    left = FocusRequester.Cancel,
                    right = FocusRequester.Cancel,
                )
                .then(FocusScaleSlack)
                .focusRequester(focusRequester)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocused(it.isFocused)
                }
                .wbClickable(onBackToRoot)
                // 同上：缩放在 clip 之外，焦点框那 4dp 外扩也不会被自己裁掉。
                // 焦点框排在缩放图层之前：测量节点必须在缩放层外面，否则框整体偏左上。
                .wbFocusableFrame(focusKey, pill = true, scale = WB_SOFT_FOCUS_SCALE, focused = focused)
                .wbFocusScale(focused, WB_SOFT_FOCUS_SCALE)
                .clip(shape)
                .background(bg)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackGlyph(
                if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
                Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "返回",
                style = WbType.BodySmall,
                color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(title, style = WbType.Title, color = WbColor.TextPrimary, maxLines = 1)
    }
}

/** 根页：四个分类，每行右侧一个 › 箭头。 */
@Composable
private fun CategoryList(
    initialIndex: Int,
    headerFocus: FocusRequester,
    onOpen: (SettingsCategory) -> Unit,
) {
    val items = SettingsCategory.entries
    val requesters = remember { List(items.size) { FocusRequester() } }
    var reached by remember { mutableStateOf(false) }
    AutoFocus(requesters.getOrElse(initialIndex) { requesters.first() }) { reached }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(WbSoftRowGap)) {
        items.forEachIndexed { index, item ->
            val first = index == 0
            val last = index == items.lastIndex
            CategoryRow(
                label = item.label,
                desc = item.desc,
                modifier = Modifier
                    .panelFocus(
                        // 首项「上」指回顶部关闭按钮，末项「下」到此为止；整列没有左右邻居。
                        up = if (first) headerFocus else null,
                        down = if (last) FocusRequester.Cancel else null,
                        left = FocusRequester.Cancel,
                        right = FocusRequester.Cancel,
                    )
                    .wbStaggerIn(index),
                focusRequester = requesters[index],
                onFocused = { reached = true },
                onClick = { onOpen(item) },
            )
        }
    }
}

@Composable
private fun CategoryRow(
    label: String,
    desc: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(WbSoftCardCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = wbSoftSurface(focused)
    Row(
        modifier = modifier
            .then(FocusScaleSlack)
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .wbClickable(onClick)
            // 焦点态 = 提亮（bg 8% → 14%）+ 全站统一的那一圈玻璃框（不再画 1dp 内描边）。
            // 框排在缩放图层之前（测量节点要在缩放层外面）：缩放仍画在 clip 之外，
            // 否则放大后的圆角填充与描边会被自己的 clip(shape) 切掉。
            .wbFocusableFrame(focusKey, WbSoftCardCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused, WB_SOFT_FOCUS_SCALE)
            .clip(shape)
            .background(bg)
            // 行内边距用 22 / 16 这两个 token（不再各写一套 20/16）：
            // 分类行与子页里的选项行因此左右边线、上下行高完全对齐。
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = WbType.Section, color = WbColor.TextPrimary)
            Spacer(Modifier.height(4.dp))
            Text(desc, style = WbSoftCaption, color = WbColor.TextSecondary)
        }
        Text(
            "›",
            style = WbType.Section,
            color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
        )
    }
}

// ---------------- 子页内容 ----------------

@Composable
private fun PlayPage(
    prefs: PlaybackPrefs,
    headerFocus: FocusRequester,
    savePrefs: ((PlaybackPrefs) -> PlaybackPrefs) -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    var reached by remember { mutableStateOf(false) }
    AutoFocus(firstFocus) { reached }

    // 这一次换档是被哪种交互碰到的：OptionSlider 在回调 onChange 之前同步写它，
    // 日志里的 触发= 才有内容（只被回调读，不参与组合，所以不引起重组）。
    val engineTrigger = remember { mutableStateOf("未标注") }

    FocusProbe({ reached = true }) {
        OptionSlider(
            title = "播放器",
            subtitle = PLAYER_SUBTITLE,
            options = PLAYER_OPTIONS,
            // 显示"实际生效的引擎"，与播放器同一个读取入口（chosenPlayerEngine）：旧版本存下的 MPV 不是
            // 用户选过的，这里也必须显示 ExoPlayer，否则设置页和「引擎决策」日志会各说一套。
            current = prefs.chosenPlayerEngine() ?: PLAYER_ENGINE_EXOPLAYER,
            // 全应用唯一的"用户显式选过引擎"写入点。
            //
            // 判据是 [withChosenEngine]：拿这一下要切到的档位去比**当前有效引擎**（不是存储里那个串，
            // 存储里的 MPV 可能只是旧版本写下的默认值）。没变就一个字节都不写——这正是这次真机事故
            // 的防线：旧代码在这里无条件 copy(playerEngine = key, playerEngineChosen = true)，
            // 于是任何一次落在当前档上的回调都会把"用户选过"焊死，之后每场播放都按那个引擎走。
            onChange = { key ->
                if (prefs.withChosenEngine(key) != null) {
                    logEngineWrite(key, engineTrigger.value)
                    // 落盘时再按 store 的**最新**状态算一次：中间若有别的写入，也不会把旧快照盖回去。
                    savePrefs { current -> current.withChosenEngine(key) ?: current }
                }
            },
            onInteraction = { engineTrigger.value = it },
            // 首项：「上」回标题栏的返回，左右没有邻居。
            modifier = Modifier
                .panelFocus(
                    up = headerFocus,
                    left = FocusRequester.Cancel,
                    right = FocusRequester.Cancel,
                )
                .wbStaggerIn(0),
            focusRequester = firstFocus,
        )
    }
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "自动播放下一集",
        subtitle = "剧集播完自动接着播下一集",
        options = SWITCH_OPTIONS,
        current = prefs.autoPlayNext,
        onChange = { value -> savePrefs { it.copy(autoPlayNext = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(2),
    )
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "自动续播",
        subtitle = "从上次看到的进度继续播放",
        options = SWITCH_OPTIONS,
        current = prefs.autoResume,
        onChange = { value -> savePrefs { it.copy(autoResume = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(3),
    )
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "字幕默认开启",
        subtitle = "有字幕轨时自动打开字幕",
        options = SWITCH_OPTIONS,
        current = prefs.subtitlesEnabled,
        onChange = { value -> savePrefs { it.copy(subtitlesEnabled = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(4),
    )
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "ASS 字幕用 MPV 渲染（libass 特效/排版）",
        subtitle = "关闭后 ASS 只显示基础样式",
        options = SWITCH_OPTIONS,
        current = prefs.assPreferMpv,
        onChange = { value -> savePrefs { it.copy(assPreferMpv = value) } },
        // 「下」不再收口：这一项后面还有解码 / 片头片尾几项，焦点要能继续往下走。
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(5),
    )

    // ------------------------------------------------ 追加项：播放器偏好接到设置页
    //
    // 下面这些键早就在 [PlaybackPrefs] 里、播放器面板也在用，这一页只是把同一批键接到设置里：
    // 键名与默认值一个都没动，全部经 savePrefs → prefsStore.update { it.copy(...) } 落盘。
    // 播放器在**起播那一刻**读一次偏好（PlayerViewModel 的 prefs 是开播时的快照），所以每项后面
    // 那行 13sp 说明写的都是"什么时候生效"；统一口径是"下一场播放开始作数"，个别的另写。
    //
    // 留在这里的都是"一次性定下来就一直那样"的开关：解码方式 / 强制 FFmpeg 音频 /
    // 跳过片头 / 跳过片尾。而**演出时要调的量**（画面缩放、最大码率、转码质量、倍速、快进步长、
    // 音频延迟）属于播放页面：那些值用户是边看边改的，放在设置里要点两次面板才能到。
    // 搬走的只有控件，prefs 的键名与默认值一个都没动，播放器那边读到的还是同一份。
    //
    // 音轨编码优先级那张**只读卡 + 恢复默认按钮**不在这里了（它属于播放页面要接的那批控件）；
    // prefs 键（[PlaybackPrefs.audioCodecPriority]）与 AudioCodecPriority 的判定逻辑照旧保留。
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "解码方式",
        subtitle = "自动交给引擎；硬解优先更省电，软解优先更稳",
        options = DECODE_OPTIONS,
        current = DecodeMode.normalize(prefs.decodeMode),
        onChange = { key -> savePrefs { it.copy(decodeMode = key) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(6),
    )

    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "强制 FFmpeg 音频",
        subtitle = "ExoPlayer 优先用内置 FFmpeg 解码器处理音轨",
        options = SWITCH_OPTIONS,
        current = prefs.forceFfmpegAudio,
        onChange = { value -> savePrefs { it.copy(forceFfmpegAudio = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(7),
    )

    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "跳过片头",
        options = SWITCH_OPTIONS,
        current = prefs.skipIntro,
        onChange = { value -> savePrefs { it.copy(skipIntro = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(8),
    )

    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "跳过片尾",
        options = SWITCH_OPTIONS,
        current = prefs.skipOutro,
        onChange = { value -> savePrefs { it.copy(skipOutro = value) } },
        // 末项：「下」到此为止，焦点不会掉到面板背后的首页。
        modifier = Modifier
            .panelFocus(
                down = FocusRequester.Cancel,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(9),
    )
}

@Composable
private fun UiPage(
    prefs: PlaybackPrefs,
    headerFocus: FocusRequester,
    savePrefs: ((PlaybackPrefs) -> PlaybackPrefs) -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    var reached by remember { mutableStateOf(false) }
    AutoFocus(firstFocus) { reached }
    // 两个播放器状态开关走 UiAppearanceStore（不是 prefsStore）：它们当场生效，
    // 不需要像播放偏好那样"下一场播放起作数"。「卡片尺寸」仍在 prefsStore 里，但改完字号也
    // 当场生效：WhiteBearTheme 读的正是这同一条 prefs flow。
    val appearance = rememberUiAppearance()

    FocusProbe({ reached = true }) {
        OptionSlider(
            title = "卡片尺寸",
            options = POSTER_SCALE_OPTIONS,
            current = PosterScale.from(prefs.posterScale),
            onChange = { scale -> savePrefs { it.copy(posterScale = scale.name) } },
            modifier = Modifier
                .panelFocus(
                    up = headerFocus,
                    left = FocusRequester.Cancel,
                    right = FocusRequester.Cancel,
                )
                .wbStaggerIn(0),
            focusRequester = firstFocus,
        )
    }
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "显示已看角标",
        subtitle = "海报上标出已看过的内容",
        options = SWITCH_OPTIONS,
        current = prefs.showWatchedBadge,
        onChange = { value -> savePrefs { it.copy(showWatchedBadge = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(1),
    )
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "默认排序",
        subtitle = "影视库里默认的排列方式",
        options = SORT_OPTIONS,
        current = optionKey(SORT_OPTIONS, prefs.defaultSort, "DateCreated"),
        onChange = { key -> savePrefs { it.copy(defaultSort = key) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(2),
    )

    // ------------------------------------------------ E1 播放器状态显示
    //
    // 下面两项的落盘键不在 [PlaybackPrefs] 里：播放器上的两个状态显示属于**纯界面**偏好，
    // 存在 [UiAppearanceStore] 那一份里（见 UiAppearance.kt）。改完当场生效：两个开关由
    // 播放器顶栏直接读同一份状态。
    //
    // 这里原本还有「界面字号」和「主题预设」两档，现在都删了：
    //  - 字号不再单独设置，它跟着上面那一项「卡片尺寸」走（字号倍率写在 PosterScale 上）；
    //  - 色阶固定用默认深色（WbPalette / ThemePreset / 落盘键全部原样保留，只是再没有任何 UI 写它）。
    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "显示时间",
        options = SWITCH_OPTIONS,
        current = appearance.showClock,
        onChange = { value -> UiAppearanceStore.update { it.copy(showClock = value) } },
        modifier = Modifier
            .panelFocus(
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(3),
    )

    Spacer(Modifier.height(WbSoftRowGap))
    OptionSlider(
        title = "显示网速",
        options = SWITCH_OPTIONS,
        current = appearance.showSpeed,
        onChange = { value -> UiAppearanceStore.update { it.copy(showSpeed = value) } },
        // 本页末项：「下」到此为止，焦点不会掉到面板背后的首页。
        modifier = Modifier
            .panelFocus(
                down = FocusRequester.Cancel,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(4),
    )
}

@Composable
private fun ServerPage(
    session: Session?,
    headerFocus: FocusRequester,
    loggingOut: Boolean,
    onSwitchServer: () -> Unit,
    onLogout: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    var reached by remember { mutableStateOf(false) }
    AutoFocus(firstFocus) { reached }

    Column(
        Modifier
            .wbStaggerIn(0)
            .fillMaxWidth()
            .clip(RoundedCornerShape(WbSoftCardCorner))
            .background(WbSoftFill)
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InfoLine("服务器", session?.serverName?.takeIf { it.isNotBlank() } ?: "未连接")
        InfoLine("地址", session?.serverUrl?.takeIf { it.isNotBlank() } ?: "未连接")
        InfoLine("用户", session?.userName?.takeIf { it.isNotBlank() } ?: "未登录")
    }
    Spacer(Modifier.height(WbSoftRowGap))
    // 当前服务器资源：三块并排（电影 / 剧集 / 总条目）放在服务器信息卡之后、可点入口之前。
    // 不可点、不参与焦点，所以「切换服务器」仍是本页第一个焦点（firstFocus 没动）。
    ServerResourceRow(session = session, modifier = Modifier.wbStaggerIn(1))
    Spacer(Modifier.height(WbSoftRowGap))
    FocusableButton(
        text = "切换服务器",
        onClick = onSwitchServer,
        modifier = Modifier
            .fillMaxWidth()
            .panelFocus(
                up = headerFocus,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(2)
            // 3dp 余量必须落在 wbStaggerIn 那一层的**里面**：那一层是按 alpha 合成的图层，
            // 绘制时按图层边界裁；1.01 放大 + 2dp 描边的焦点环一旦落在图层边界之外，进场的首帧左右
            // 两侧就被切掉，要等 alpha 到 1 才恢复。余量放进图层后，图层边界含这 3dp，首帧即完整。
            .then(FocusScaleSlack),
        primary = false,
        focusRequester = firstFocus,
        onFocusChanged = { if (it) reached = true },
    )
    Spacer(Modifier.height(WbSoftRowGap))
    FocusableButton(
        text = if (loggingOut) "正在退出…" else "退出登录",
        onClick = onLogout,
        modifier = Modifier
            .fillMaxWidth()
            .panelFocus(
                down = FocusRequester.Cancel,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(3)
            // 同上：余量在 wbStaggerIn 图层内，焦点环首帧就不会被图层边界切掉。
            .then(FocusScaleSlack),
        primary = false,
        enabled = !loggingOut,
    )
}

@Composable
private fun AboutPage(
    serverVersion: String?,
    headerFocus: FocusRequester,
    onClearCache: () -> Unit,
    onOpenDonate: () -> Unit,
) {
    // 本页两个可聚焦项：首项「打赏作者」（进入本页/从打赏页退回时的焦点落点）、末项「清除缓存」。
    val firstFocus = remember { FocusRequester() }
    val clearFocus = remember { FocusRequester() }
    var reached by remember { mutableStateOf(false) }
    AutoFocus(firstFocus) { reached }

    Column(
        Modifier
            .wbStaggerIn(0)
            .fillMaxWidth()
            .clip(RoundedCornerShape(WbSoftCardCorner))
            .background(WbSoftFill)
            .padding(horizontal = WbSoftRowPadH, vertical = WbSoftRowPadV),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InfoLine("应用版本", appVersion())
        InfoLine("Emby 版本", serverVersion?.takeIf { it.isNotBlank() } ?: "未知")
        Text(
            "本应用基于 Kotlin、Jetpack Compose、AndroidX 与 Coil 等开源项目构建，遵循 Apache-2.0 等开源许可。",
            style = WbType.Caption,
            color = WbColor.TextSecondary,
        )
    }
    Spacer(Modifier.height(WbSoftRowGap))
    FocusableButton(
        text = "打赏作者",
        onClick = onOpenDonate,
        // 首项：「上」收口到标题栏，「下」按顺序进「清除缓存」，左右不出面板。
        // 从打赏页退回来时本页会重新组合，AutoFocus 又会把焦点请到这里——正好是"关闭后焦点回到
        // 刚才点的那一项"。
        modifier = Modifier
            .fillMaxWidth()
            .panelFocus(
                up = headerFocus,
                down = clearFocus,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(1)
            // 余量在 wbStaggerIn 图层内，焦点环首帧就不会被图层边界切掉。
            .then(FocusScaleSlack),
        primary = false,
        focusRequester = firstFocus,
        onFocusChanged = { if (it) reached = true },
    )
    Spacer(Modifier.height(WbSoftRowGap))
    FocusableButton(
        text = "清除缓存",
        onClick = onClearCache,
        // 本页末项：左右不出面板，下钉成 Cancel ——「打赏作者」之下再没有别的控件了；
        // "下"若还留给几何搜索，焦点就会找到面板背后的首页上去。
        modifier = Modifier
            .fillMaxWidth()
            .panelFocus(
                down = FocusRequester.Cancel,
                up = firstFocus,
                left = FocusRequester.Cancel,
                right = FocusRequester.Cancel,
            )
            .wbStaggerIn(2)
            // 同上：余量在 wbStaggerIn 图层内，焦点环首帧就不会被图层边界切掉。
            .then(FocusScaleSlack),
        primary = false,
        focusRequester = clearFocus,
    )
    Spacer(Modifier.height(8.dp))
    Hint("清除本地缓存的列表与详情数据，不影响已登录状态。", Modifier.wbStaggerIn(3))
}

/** 读取真实的应用版本号，取不到时退回占位文案。 */
@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "1.0.0"
    }
}

/** 说明文字（Caption + TextSecondary）。 */
@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = WbSoftCaption, color = WbColor.TextSecondary, modifier = modifier)
}

/**
 * 追加项下面那行 13sp 次要色说明：[WbType.BodySmall] 本身就是 13sp，和本页其它说明文字
 * 同一档字号与颜色。非控件、不参与焦点，只解释这一项"什么时候生效"。
 */
@Composable
private fun OptionNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(start = WbSoftRowPadH, end = WbSoftRowPadH, top = 6.dp),
        style = WbType.BodySmall,
        color = WbColor.TextSecondary,
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = WbSoftCaption,
            color = WbColor.TextSecondary,
            modifier = Modifier.widthIn(min = 72.dp),
        )
        Text(value, style = WbType.Body, color = WbColor.TextPrimary)
    }
}

/**
 * Settings shown as a panel over whatever screen is behind it (currently the home page),
 * so the drawer overlays content instead of replacing it.
 *
 * 进场（面板滑入 + 各行依次进场 + 遮罩淡入）由 [SettingsScreen] 内部演；**退场不在这里**。
 * 调用方应该这样包：
 *
 * ```
 * AnimatedVisibility(
 *     visible = settingsOpen,
 *     enter = SettingsPanelOuterEnter,
 *     exit = SettingsPanelExitTransition(),
 * ) { SettingsOverlay(...) }
 * ```
 *
 * 面板关闭时整块 overlay 一起滑出 + 淡出，与内部进场共用同一条曲线；外层 enter 必须给
 * [SettingsPanelOuterEnter]，否则 AnimatedVisibility 默认的 `fadeIn + expandVertically`
 * 会把面板纵向撑开，和内部进场打两遍。
 */
@Composable
fun SettingsOverlay(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    onSwitchServer: () -> Unit,
    backdrop: ImageBitmap? = null,
) {
    // 宿主：设置页的行 / 步进器 / 滑块走共享焦点框（整页一个，画在面板之上）。
    CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
        Box(Modifier.fillMaxSize()) {
            SettingsScreen(
                onBack = onBack,
                onLoggedOut = onLoggedOut,
                onSwitchServer = onSwitchServer,
                backdrop = backdrop,
            )
            FocusFrameOverlay()
        }
    }
}

/**
 * 面板退场：向左滑出 + 淡出，**和进场同一条曲线**（`gentle`，位移与透明度共用同一组弹簧参数，
 * 一起停住）。进场是 0 → 1 的 `reveal`，退场是 1 → 0：关闭就是打开的反向播放，返回不再比打开
 * 快一截（改前退场走 `snappy`，只有进场约 40% 的时长，所以"返回很快"）。
 *
 * 位移距离也镜像进场：进场把面板推入"它自己的宽度"（屏宽 × [PANEL_WIDTH_FRACTION]），退场就按同一个
 * 距离收回。若退场用整屏宽度，即使时长相同，滑出速度也会是滑入的 2 倍多，看上去仍然是"一下就没"。
 *
 * 给外层 `AnimatedVisibility` 的 `exit` 用：面板内部只负责进场，退场由调用方一次性演完。
 * 关掉 UI 动画时两个 spec 都退回 `snap()`，一次性消失。
 */
@Composable
internal fun SettingsPanelExitTransition(): ExitTransition =
    slideOutHorizontally(animationSpec = wbPanelSlideSpec()) { width ->
        -(width * PANEL_WIDTH_FRACTION).toInt()
    } + fadeOut(animationSpec = wbPanelSpec())

/** 外层包装的进场：`None`——进场已经由 [SettingsScreen] 内部演完，见 [SettingsOverlay]。 */
internal val SettingsPanelOuterEnter: EnterTransition = EnterTransition.None
