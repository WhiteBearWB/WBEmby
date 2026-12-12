package com.whitebear.emby.ui.nav

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.whitebear.emby.BuildConfig
import com.whitebear.emby.core.data.SessionEvents
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.ui.screens.detail.DetailScreen
import com.whitebear.emby.ui.screens.favorites.FavoritesScreen
import com.whitebear.emby.ui.screens.home.HomeScreen
import com.whitebear.emby.ui.screens.library.LibraryScreen
import com.whitebear.emby.ui.screens.onboarding.ConnectScreen
import com.whitebear.emby.ui.screens.onboarding.LoginScreen
import com.whitebear.emby.ui.screens.person.PersonScreen
import com.whitebear.emby.ui.screens.player.PlayerScreen
import com.whitebear.emby.ui.screens.search.SearchScreen
import com.whitebear.emby.ui.screens.servers.ServerPickerScreen
import com.whitebear.emby.ui.screens.settings.SettingsOverlay
import com.whitebear.emby.ui.screens.settings.SettingsPanelExitTransition
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbToast
import com.whitebear.emby.ui.components.rememberScreenBackdrop
import com.whitebear.emby.ui.components.wbPanelProgress
import com.whitebear.emby.ui.components.wbPanelSpec
import com.whitebear.emby.ui.components.wbPanelUnderlay
import com.whitebear.emby.ui.components.settingsPanelLift
import com.whitebear.emby.ui.screens.settings.SettingsPanelOuterEnter
import com.whitebear.emby.ui.theme.LocalPosterScale
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.ui.theme.PosterScale
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 页面级过渡的位移：**四个方向共用同一个 X**，按屏宽比例算，X = 2%。
 *
 *   前进: 旧页 fadeOut(260) 位移 0 → -X   新页 fadeIn(340，延迟 260) 位移 +X → 0
 *   返回: 当前页 fadeOut(260) 位移 0 → +X  上一页 fadeIn(340，延迟 260) 位移 -X → 0
 *
 * 返回就是前进的**严格逆放**（整段乘 -1），不是另调一套数字：改前退出用 1%、进入用 2%，于是旧页
 * 退场时停在 -1%，而它回来时却是从 -2% 起步——同一张页在返回路径上"从一个它从未待过的位置滑回来"，
 * 这 1% 的缺口就是用户说的"回程生硬"。同一个 X 之后，[pageSlidePx] 让 push 的退出位移与 pop 的
 * 进入位移**逐位相等**，缺口不再存在（先取整再乘符号，绝对值完全相同）。
 *
 * 为什么 X 取 2% 而不是把进入段也压到 1%：纯淡入淡出在电视上看不出"新页从哪边来"，容易读成
 * "闪一下"；2% 屏宽（电视上约 8~19px）刚好说清方向。退出段的位移被它自己那 260ms 的淡出掩掉，
 * 让它去对齐进入段几乎不增加可感成本——所以是"跑龙套的退出段"去对齐"主角进入段"，不是反过来。
 *
 * 两段都只有 alpha + ≤2% 平移：alpha 与平移在 RenderNode 上都是一次合成，不改变内容分辨率，
 * 每帧成本与"静止时画这一帧"接近（改前那层全屏 scale 0.98 每帧都要重采样整层，是 v24 掉帧的主因）。
 */
internal const val PageSlideFraction = 0.02f

/** X 的百分数形式，只给日志用：改 [PageSlideFraction] 时这一行自动跟着变，不会两处各写一个数。 */
internal val PageSlidePercent: Int = (PageSlideFraction * 100f).roundToInt()

/**
 * 四个方向的位移（px）：前进/返回一个符号，进入/退出一个符号，乘起来就是全部规则——
 * `[前进 = +1，返回 = -1] × [进入 = +1，退出 = -1] × X × 屏宽`。
 *
 * 一个表达式就是"怎么进的就怎么反着出"的全部内容：[forward] 与 [entering] 任一取反，位移整体取反。
 * 先对"X × 屏宽"取整、再乘符号，所以"前进的退出位移"与"返回的进入位移"绝对值逐位相等——这正是
 * 镜像必须成立的那条等式，用浮点各自乘一遍是拿不到的。
 */
internal fun pageSlidePx(width: Int, forward: Boolean, entering: Boolean): Int {
    val magnitude = (width * PageSlideFraction).toInt()
    return if (forward == entering) magnitude else -magnitude
}

/**
 * 返回首页时的收尾时长（毫秒）：**只有"离开的那一页淡出"这一段**，没有进入段。
 *
 * 首页由常驻层（见 HomeLayer）提供、从进程开始到结束都没有离开屏幕，所以"进入首页"这件事根本
 * 不存在——照旧演 340ms 的进入段，只会让一张一直在那儿的页面重新淡入一遍，看起来像"闪一下"。
 *
 * 四个方向本身的参数（260 / 340 + 2% 位移）**一个字都不动**；只有"目标是 HOME"这一条分支换成
 * 这条更短的收尾，判据是 [isHomeReturn]。
 */
internal const val HomeReturnMs = 200

/**
 * 一行回退开关（**保命用，别删**）：首页要不要住在 NavHost 之外。
 *
 *  - true —— 本次改造：首页是常驻层（[HomeLayer]），返回首页不再重新组合 + 重新布局。
 *  - false —— 回到改前的路径：同一个 [HomeLayer] 摆在 composable(HOME) 里，随导航进出组合。
 *
 * 两条路径共用同一份 [HomeLayer] / [HomeScreen]，所以把它改成 false 就能整体切回老行为，
 * 不用动别的任何一行代码（真机上万一常驻层出问题——比如某个机型的焦点行为不对——就改这一个常量）。
 */
private const val HomeOutsideNavHost = true

/**
 * 这次过渡的目标是不是常驻层提供的那一页（HOME）。
 *
 * 纯函数（不碰导航库、不碰 Compose）：[AppNav] 四个方向的 transition lambda 全部只在这一个判据上
 * 分支，所以"哪些路径走短收尾、哪些路径照旧"可以在 JVM 单测里逐条钉住（见 HomeLayerTest）。
 */
internal fun isHomeReturn(targetRoute: String?): Boolean = targetRoute == Routes.HOME

/**
 * 常驻首页层该不该露出来：目的地是 HOME，或者导航图还没装好（null）。
 *
 * 最后那一支是冷启动第一帧：NavHost 的图在它自己的 effect 里才装上，这一帧还没有任何目的地；
 * 有会话时首页正是要显示的那一页，所以按 HOME 处理，避免"先黑一帧再出首页"。
 */
internal fun isHomeRoute(route: String?): Boolean = route == null || route == Routes.HOME

/**
 * 首页「再按一次返回退出」该不该接管这一次 BACK：**有会话（常驻首页层真的在组合）+ 当前路由就是 HOME**。
 *
 * 故意不复用 [isHomeRoute]：那个判据把 `route == null`（导航图还没装好那一帧）也算成首页——那时候
 * 屏幕上确实是首页，但"返回"还没有任何可回退的历史，不能被二次确认顶掉（冷启动第一帧按返回仍然
 * 直接退出应用，这是原来的行为）。所以这里只认**字面上的 HOME**。
 *
 * 其它任何目的地（servers / login / library / detail / player / search / favorites …）都返回 false：
 * 本单元一个字节都不改它们的返回路径，仍然由 NavHost 自己 popBackStack。
 *
 * 纯函数（不碰导航库、不碰 Compose），拦截边界见 [BackExitPolicyTest]。
 */
internal fun interceptsHomeBack(route: String?, sessionPresent: Boolean): Boolean =
    sessionPresent && route == Routes.HOME

/** 进入段：fadeIn + 从 ±X 归位，整段延迟退出段的长度（[WbMotion.pageEnter] 的 delay 就是串行的接缝）。 */
private fun pageEnter(motionOn: Boolean, forward: Boolean): EnterTransition =
    if (!motionOn) {
        EnterTransition.None
    } else {
        fadeIn(animationSpec = WbMotion.pageEnter()) +
            slideInHorizontally(animationSpec = WbMotion.pageEnter()) { width ->
                pageSlidePx(width, forward = forward, entering = true)
            }
    }

/** 退出段：fadeOut + 向 ∓X 退，没有 delay，必须在进入段开始之前演完。 */
private fun pageExit(motionOn: Boolean, forward: Boolean): ExitTransition =
    if (!motionOn) {
        ExitTransition.None
    } else {
        fadeOut(animationSpec = WbMotion.pageExit()) +
            slideOutHorizontally(animationSpec = WbMotion.pageExit()) { width ->
                pageSlidePx(width, forward = forward, entering = false)
            }
    }

/**
 * @param initialRoute optional one-shot destination to open right after the graph is installed.
 *   Only the debug build passes it (see MainActivity's debug deep link handling); null means none.
 */
@Composable
fun AppNav(initialRoute: String? = null) {
    val nav = rememberNavController()
    val prefs by ServiceLocator.prefsStore.prefs.collectAsState()
    val session by ServiceLocator.sessionStore.session.collectAsState()
    val startDestination = remember { if (session != null) Routes.HOME else Routes.SERVERS }

    // D2：静默重登失败时仓储层已经登出（session 被清空），这里负责把用户送回服务器页。
    // 只加这一条目的地跳转，不碰任何过渡参数（260/340 串行镜像原样保留）。
    val sessionExpiries by SessionEvents.sessionExpired.collectAsState()
    LaunchedEffect(sessionExpiries) {
        if (sessionExpiries > 0) {
            nav.navigate(Routes.SERVERS) { popUpTo(0) { inclusive = true } }
        }
    }

    // 导航级过渡：**串行两段**——旧页先彻底消失（退出段 260ms），新页再出现（进入段 340ms，
    // 整段延迟 260ms 才开始）。用户原话："应该是旧的页面消失之后，再新的页面出现，现在这两个
    // 动画是叠在一起的。"
    //
    // 改前四个方向共用同一条 WbMotion.page()（520ms 交叉淡化）：两页在半透明状态里重叠 520ms，
    // 读起来是"化开"而不是"换掉"。现在把时长拆成两段，并让进入段整体**延迟**退出段的长度：
    //
    //   0ms ───────────────── 260ms ───────────────────── 600ms
    //   │ 旧页 fadeOut + 0→-X │ 新页 fadeIn + +X→0（同一个 X）│
    //
    // 返回是上面这张图的**严格逆放**：整段乘 -1，也就是当前页 0→+X 淡出、上一页 -X→0 延迟 260ms
    // 淡入。所以"怎么进的就怎么反着出"在这里是一条可以逐位对上的等式（[pageSlidePx]），不是两套
    // 手调的数字。
    //
    // delay 是 Compose transition 的一等公民，不是这里的土办法：
    //  - `VectorizedDurationBasedAnimationSpec.getDurationNanos = (delayMillis + durationMillis) × 1e6`，
    //    即一条带 delay 的 tween 的**总时长**已经把 delay 算进去了；
    //  - `Transition.calculateTotalDurationNanos()` 取所有通道的 `Math.max`，所以这条 transition 的
    //    整段 = max(退出 260, 延迟 260 + 进入 340) = 600ms = WbMotion.pageMillis；
    //  - delay 期间进入段的每条通道都停在**初值**（alpha = 0、位移 = ±X），而退出段的 tween 在第
    //    260ms 走到 alpha = 0 并冻结在终值上。
    // 于是不存在"两页同时半透明"的那一帧：t < 260 只有旧页可见，t ≥ 260 才轮到新页上台。
    //
    // 代价：0~260ms 之间整屏没有页面（旧页已透明、新页还没亮），会露出 NavHost 下面那层静态背景
    // （见下面的 appBackdropLayer）。这是"串行"的必然结果，**不要**为此给背景补一次淡入淡出——
    // 那只是把交叉淡化从页面挪到背景，又变回叠加。
    //
    // 关掉 UI 动画（prefs.uiAnimations = false）时四个方向全部 None，一次都不演。
    val motionOn = prefs.uiAnimations
    // 前进：旧页向 -X 淡出；新页延迟 260ms 才开始淡入，并从 +X 归位。
    val forwardEnter: EnterTransition = pageEnter(motionOn, forward = true)
    val forwardExit: ExitTransition = pageExit(motionOn, forward = true)
    // 返回：当前页向 +X 淡出，上一页再延迟 260ms 淡入并从 -X 归位——前进的严格逆放。
    val backEnter: EnterTransition = pageEnter(motionOn, forward = false)
    val backExit: ExitTransition = pageExit(motionOn, forward = false)
    // 目标是 HOME 的那一条分支专用：常驻层已经在屏幕上，只需要离开的那一页淡出（[HomeReturnMs]）。
    // 上面四条参数（forwardEnter / forwardExit / backEnter / backExit）原样不动，别处一律继续用它们。
    val homeReturnExit: ExitTransition =
        if (!motionOn) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = tween(HomeReturnMs, easing = FastOutSlowInEasing))
        }

    // 一行"动效已经统一"的自证日志（不新增任何界面文案）：page / panel / press 三类时长一旦被谁改回
    // 各自的数字，logcat 里这一行立刻就不对了。连开关状态一起打，排查"为什么没动画"时不用再猜。
    LaunchedEffect(Unit) {
        Log.i(
            "WBEmby",
            "动效统一：page=" + WbMotion.pageMillis + "ms(出" + WbMotion.pageExitMs + "+进" +
                WbMotion.pageEnterMs + ") panel=" + WbMotion.panelMillis +
                "ms press=" + WbMotion.pressMillis + "ms（uiAnimations=" + motionOn + "）",
        )
    }

    // 全站背景：后台解码 + 预合成，全局只有这一张（见 [rememberAppBackdrop]）。
    val backdrop = rememberAppBackdrop()

    // 当前目的地：常驻首页层露不露出来由它决定（[isHomeRoute]）。它同时供下面那行过渡日志使用。
    val navEntry by nav.currentBackStackEntryAsState()
    val homeActive = isHomeRoute(navEntry?.destination?.route)

    // 常驻层什么时候**真的画出来**。路由一到 HOME，NavHost 里还留着"正在离开的那一页"再淡出
    // [HomeReturnMs]；而全站的页面都是画在同一张背景图上的（页面自己不带不透明底），两页同时在
    // 画面上就是双重曝光。所以先让那一页淡完，再把常驻层露出来——看上去就是"旧页淡出 → 首页就在
    // 那儿"，首页自己一次也不演进入段。
    // 冷启动那一帧是个例外：常驻层出生时就已经露着，没有"离开的页面"要等，绝不能让首页晚 200ms 出现。
    val shownAtStart = remember { homeActive }
    val firstShowConsumed = remember { booleanArrayOf(shownAtStart) }
    var homeDrawn by remember { mutableStateOf(shownAtStart) }
    LaunchedEffect(homeActive) {
        if (!homeActive) {
            // 离开首页：首页已经不在 NavHost 里，退出段没有"承载者"了，所以按原来的节奏**保持**
            // 退出段这么久再交接——下一层的进入段正好在这一刻开始，两层永远不会同时可见
            // （页面都不带不透明底，同时可见就是双重曝光）。
            if (motionOn) delay(WbMotion.pageExitMs.toLong())
            homeDrawn = false
            return@LaunchedEffect
        }
        if (firstShowConsumed[0]) {
            // 冷启动那一帧：常驻层出生时就已经露着，没有"离开的页面"要等。
            firstShowConsumed[0] = false
        } else if (motionOn) {
            // 等离开的那一页淡完——它用的是 [homeReturnExit]，时长就是 [HomeReturnMs]。
            // 关掉 UI 动画时两者都是一帧到位，这里一次都不等。
            delay(HomeReturnMs.toLong())
        }
        homeDrawn = true
    }

    CompositionLocalProvider(
        LocalPosterScale provides PosterScale.from(prefs.posterScale),
        LocalUiAnimations provides prefs.uiAnimations,
    ) {
        Box(Modifier.fillMaxSize()) {
            // App-wide backdrop: **静态层**。它故意画在 NavHost 的兄弟位置（不在 NavHost 的内容里），
            // 所以不参与任何页面过渡，过渡期间既不会被重组、也没有 alpha 通道。
            // 图（预模糊静帧）+ 竖直渐变 scrim 已被 [rememberAppBackdrop] **预合成成一张半分辨率位图**：
            // 每帧从"照片混合 + 渐变混合两遍满屏填充"降到"一次不透明拷贝"，解码也搬到了后台线程。
            // 改前这里是 painterResource：在组合里同步解码 1920×1278 的 JPEG（9.8MB），再在首帧上传纹理
            // ——真机"组合 130ms / 首帧 742ms"里那 600ms 的大头正是这一笔。
            Box(Modifier.fillMaxSize().appBackdropLayer(backdrop))

            // ---- 常驻首页层：**在 NavHost 之外**，只要还有会话就一直留在组合里 ----
            // 会话为空（服务器选择页 / 连接页）时它既画不出东西、也不该在那些页面上读盘，所以不组合；
            // 有会话时它从进程开始一直在，返回首页只是把 NavHost 那一层清掉让它露出来。
            if (HomeOutsideNavHost && session != null) {
                HomeLayer(active = homeDrawn, nav = nav)
            }

        // ---- 导航层：叠在常驻首页层上面，只承载"非 HOME"的目的地 ----
        // HOME 仍然是图里的一个目的地（不然 navigate(HOME) / 系统返回都会因为没有落点而抛异常），
        // 但它一个像素都不画：屏幕上露出来的是下面那层常驻首页。
        NavHost(
            navController = nav,
            startDestination = startDestination,
            enterTransition = {
                if (isHomeReturn(targetState.destination.route)) EnterTransition.None else forwardEnter
            },
            exitTransition = {
                if (isHomeReturn(targetState.destination.route)) homeReturnExit else forwardExit
            },
            popEnterTransition = {
                if (isHomeReturn(targetState.destination.route)) EnterTransition.None else backEnter
            },
            popExitTransition = {
                if (isHomeReturn(targetState.destination.route)) homeReturnExit else backExit
            },
        ) {

            composable(Routes.SERVERS) {
                ServerPickerScreen(
                    onAddServer = { nav.navigate(Routes.connect()) },
                    onServerReady = { nav.navigate(Routes.HOME) { popUpTo(0) { inclusive = true } } },
                    onNeedLogin = { address -> nav.navigate(Routes.login(address)) },
                )
            }

            composable(
                route = Routes.CONNECT,
                arguments = listOf(
                    // true = 用户主动点了「添加服务器」，见 Routes.CONNECT。
                    navArgument("add") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                // 「添加服务器」是"再加一台"的显式意图，而连接页自带一条"已有会话就直接进首页"的
                // 自动跳转。若那条跳转在添加入口上照样生效，用户一点「添加服务器」就被弹回首页
                // （看起来就像"被解析成了选中当前服务器"）。所以只让非添加入口走那次跳转。
                val adding = entry.arguments?.getBoolean("add") == true
                ConnectScreen(
                    onConnected = { address, user, pass -> nav.navigate(Routes.login(address, user, pass)) },
                    onAlreadyLoggedIn = {
                        if (!adding) nav.navigate(Routes.HOME) { popUpTo(0) { inclusive = true } }
                    },
                )
            }

            composable(
                route = Routes.LOGIN,
                arguments = listOf(
                    navArgument("address") { type = NavType.StringType; defaultValue = "" },
                    // 扫码带回来的账号密码（没有就是空串，等于"只有地址"）。
                    navArgument("user") { type = NavType.StringType; defaultValue = "" },
                    navArgument("pass") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                LoginScreen(
                    address = entry.arguments?.getString("address").orEmpty(),
                    onLoggedIn = { nav.navigate(Routes.HOME) { popUpTo(0) { inclusive = true } } },
                    onBack = { nav.popBackStack() },
                    initialUsername = entry.arguments?.getString("user").orEmpty(),
                    initialPassword = entry.arguments?.getString("pass").orEmpty(),
                )
            }

            composable(Routes.HOME) {
                if (HomeOutsideNavHost) {
                    // 空目的地：首页由常驻层（[HomeLayer]）画，这里只保证"HOME 在图里有一个落点"——
                    // navigate(HOME) { popUpTo(0) } 与系统返回都要落到它上面。
                    // 它刻意铺满（而不是 0×0）：AnimatedContent 会按内容尺寸做收放，空内容会让正在
                    // 淡出的那一页在收尾段里被裁一刀。
                    Box(Modifier.fillMaxSize())
                } else {
                    // 回退路径（[HomeOutsideNavHost] = false）：首页回到 NavHost 里，随导航进出组合。
                    HomeLayer(active = true, nav = nav)
                }
            }

            composable(
                route = Routes.LIBRARY,
                arguments = listOf(
                    navArgument("libraryId") { type = NavType.StringType },
                    navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    navArgument("collectionType") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                LibraryScreen(
                    libraryId = entry.arguments?.getString("libraryId").orEmpty(),
                    title = entry.arguments?.getString("title").orEmpty(),
                    collectionType = entry.arguments?.getString("collectionType").orEmpty(),
                    onOpenDetail = { id -> nav.navigate(Routes.detail(id)) },
                    onBack = { nav.popBackStack() },
                )
            }

            composable(Routes.FAVORITES) {
                FavoritesScreen(
                    onOpenDetail = { id -> nav.navigate(Routes.detail(id)) },
                    onBack = { nav.popBackStack() },
                )
            }

            composable(
                route = Routes.DETAIL,
                arguments = listOf(
                    navArgument("itemId") { type = NavType.StringType },
                    // 从「继续观看」进来时带着那一集；老路径 detail/{itemId} 落到这里就是空串。
                    navArgument("episodeId") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                DetailScreen(
                    itemId = entry.arguments?.getString("itemId").orEmpty(),
                    // 空串 = 没有指定集，详情页照旧自己挑默认季/集。
                    episodeId = entry.arguments?.getString("episodeId").orEmpty().takeIf { it.isNotBlank() },
                    onPlay = { id, resumeTicks -> nav.navigate(Routes.player(id, resumeTicks)) },
                    onOpenDetail = { id -> nav.navigate(Routes.detail(id)) },
                    onOpenPerson = { personId, personName -> nav.navigate(Routes.person(personId, personName)) },
                    onBack = { nav.popBackStack() },
                )
            }

            composable(
                route = Routes.PERSON,
                arguments = listOf(
                    navArgument("personId") { type = NavType.StringType },
                    navArgument("name") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                PersonScreen(
                    personId = entry.arguments?.getString("personId").orEmpty(),
                    personName = entry.arguments?.getString("name").orEmpty(),
                    onOpenDetail = { id -> nav.navigate(Routes.detail(id)) },
                    onBack = { nav.popBackStack() },
                )
            }

            composable(Routes.SEARCH) {
                SearchScreen(
                    onOpenDetail = { id -> nav.navigate(Routes.detail(id)) },
                    onBack = { nav.popBackStack() },
                )
            }


            composable(
                route = Routes.PLAYER,
                arguments = listOf(
                    navArgument("itemId") { type = NavType.StringType },
                    navArgument("resumeTicks") { type = NavType.LongType; defaultValue = 0L },
                ),
            ) { entry ->
                PlayerScreen(
                    itemId = entry.arguments?.getString("itemId").orEmpty(),
                    resumeTicks = entry.arguments?.getLong("resumeTicks") ?: 0L,
                    onExit = { nav.popBackStack() },
                )
            }
        }

            // ---- 首页返回二次确认（「再按一次返回退出」）：只在首页接管 BACK ----
            // 判据是 [interceptsHomeBack]，位置**不是随便放的**：这一块在 NavHost 之后组合，
            // [BackHandler] 的 OnBackPressedCallback 才排在导航库那个回调之后——OnBackPressedDispatcher
            // 是"后加先调"，本次 BACK 因此先到我们手里，拦截点就在这里。非 HOME 页（或没有会话）时
            // 这一整块根本不在组合里，导航库的 popBackStack 一个字节都不受影响。
            if (interceptsHomeBack(navEntry?.destination?.route, session != null)) {
                HomeBackExit()
            }

            // 一行过渡日志（不新增任何界面文案）：只在真的换了目的地时打，logcat 里能把"这次是前进还是
            // 返回"和实际时长对上。push / pop 靠"这个 entry 之前是否访问过"判断——返回时落回的 entry
            // 一定在访问顺序里，前进时新 entry 一定是新的；不读导航库的内部 back queue。
            // （navEntry 在上面的常驻层判断里已经取过，这里复用同一份。）
            val visitOrder = remember { mutableListOf<String>() }
            var lastRoute by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(navEntry?.id) {
                val entry = navEntry ?: return@LaunchedEffect
                val route = entry.destination.route ?: return@LaunchedEffect
                val seen = visitOrder.indexOf(entry.id)
                val isPop = seen >= 0
                if (isPop) {
                    while (visitOrder.size > seen + 1) visitOrder.removeAt(visitOrder.lastIndex)
                } else {
                    visitOrder.add(entry.id)
                }
                val from = lastRoute
                lastRoute = route
                if (from != null) {
                    // 一行"过渡形态"的自证日志：形态、两段时长、以及四个方向共用的位移 X 一起打出来。
                    // 谁把 260/340 或 X 改回各写各的，logcat 里这一行立刻就不对了——
                    // 例如 push=home→library 形态=串行镜像 exit=260ms(位移-2%) enter=340ms(延迟260,从+2%)。
                    // 目标是首页的那条分支形态不同（常驻层已经在屏幕上，只剩离开的那一页淡出），
                    // 所以它单独报一句，别让日志把 260/340 说成它也在演——那一行本来就是"自证"用的。
                    val shape = if (isHomeReturn(route)) {
                        " 形态=回首页收尾 exit=" + HomeReturnMs + "ms(淡出,无进入段)"
                    } else {
                        " 形态=串行镜像 exit=" + WbMotion.pageExitMs + "ms(位移" +
                            (if (isPop) "+" else "-") + PageSlidePercent + "%) enter=" +
                            WbMotion.pageEnterMs + "ms(延迟" + WbMotion.pageExitMs + "," +
                            (if (isPop) "从-" else "从+") + PageSlidePercent + "%)"
                    }
                    Log.i(
                        "WBEmby",
                        "导航过渡：" + (if (isPop) "pop" else "push") + "=" + shortRoute(from) +
                            "→" + shortRoute(route) + shape,
                    )
                    // 帧级取证只在这一刻打开：窗长 = **整段**过渡（退出 260 + 进入 340 = 600ms，见 NavTransitionState.transitionMs）+ 一帧尾巴，
                    // 动画关掉时四个方向都是 None，没有过渡可测，也就不开窗。
                    if (motionOn) {
                        NavFrameTrace.start(
                            label = (if (isPop) "pop" else "push") + "=" +
                                shortRoute(from) + "→" + shortRoute(route),
                            transitionMs = NavTransitionState.transitionMs,
                        )
                        // 同一个窗里同时**暂停"新"图片请求/解码**（[NavTransitionState] + [NavImageGate]）：
                        // 目的地的几十个 ImageRequest 本来全落在窗口里，解码 + 纹理上传把主线程和 GPU
                        // 一起占住。这里开窗、等满整段（600ms）+ 尾巴再关窗；关窗时 WbAsyncImage 读到的
                        // active 翻转会把这些图重组一遍，请求届时统一补上。
                        //
                        // 复位保证：token + finally。effect 被下一次导航取消、宿主销毁、或下面 suspend
                        // 抛异常，finally 都会跑；而 end() 只认自己那一代 token，所以异步取消的旧 finally
                        // 不会误关掉新窗口。动画被关掉 / 首个目的地这两条"没有过渡"的路径走 forceEnd()。
                        val token = NavTransitionState.begin()
                        try {
                            delay(NavTransitionState.windowMs)
                        } finally {
                            NavTransitionState.end(token)
                        }
                    } else {
                        NavTransitionState.forceEnd()
                    }
                } else {
                    // 首个目的地（冷启动落地）没有过渡：不暂停，图片就该尽早出来。
                    NavTransitionState.forceEnd()
                }
            }

            // NavHost installs its graph in its own effect, so wait for a destination before navigating.
            LaunchedEffect(initialRoute) {
                val route = initialRoute ?: return@LaunchedEffect
                repeat(20) {
                    if (nav.currentDestination != null) {
                        runCatching { nav.navigate(route) }
                        return@LaunchedEffect
                    }
                    delay(16)
                }
            }
        }
    }
}

/** `library/{libraryId}?title=…` → `library`：帧级取证的标签里只留目的地名（`pop=library→home`）。 */
private fun shortRoute(route: String): String = route.substringBefore('/').substringBefore('?')

/**
 * 首页的「再按一次返回退出」：第一次 BACK 只弹底部轻提示，[BackExitWindowMs] 内再按一次才
 * `finishAffinity()` 退出；超过窗口再按，重新只弹提示。
 *
 * 为什么用 [BackHandler]（OnBackPressedDispatcher）而不是 `onPreviewKeyEvent { Key.Back }`：
 *
 *  - 需求第 2 条要求"提示出现时不能被焦点链吃掉按键"。按键拦截依赖焦点链的那种写法要求提示（或首页）
 *    此刻**确实持有焦点**：首页在长按菜单、设置面板、行间滚动这些路径上焦点会挪走，一旦挪走，这一次
 *    BACK 就会绕过判定直接退出——那正是这个功能最不能出错的地方。
 *  - dispatcher 与导航库的 popBackStack 是同一关，所以"首页的返回"和"别的页的返回"走的是同一条路径，
 *    区别只在谁先拿到（见 [AppNav] 里这块摆在 NavHost 之后）。
 *
 * 提示本身**没有任何可聚焦节点**（一颗 [WbToast] 药丸），它只负责被看见、不参与按键，所以"提示亮着"
 * 这件事不会改变焦点，也不会改变下一次 BACK 的去向。
 */
@Composable
private fun BoxScope.HomeBackExit() {
    val context = LocalContext.current
    // 退出 = 真的退出：结束任务 + 结束进程。
    // 只调 finishAffinity() 的话进程还活着（最近任务里还留着、播放器/协程线程也还在），
    // 用户要的是"完全关闭、不保留后台"，所以补上 finishAndRemoveTask + killProcess，
    // 让系统把任务卡一起移除、进程连同后台线程一起结束。
    val exitApp = remember(context) {
        {
            // finishAndRemoveTask：结束 Activity 并把这张任务卡从最近任务里移除。
            context.activityOrNull()?.finishAndRemoveTask()
            // 主动结束进程：这是"不保留后台"的关键一步（协程/播放器线程一并结束）。
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
    // **唯一的一格状态**：非空 = 第一次按下已记下（提示亮着、窗口在走）；空 = 没有第一次按下
    // （从没按过 / 已超时 / 刚刚退出）。判定全部交给 [BackExitPolicy]，这里只负责搬状态。
    var firstPressAtMs by remember { mutableStateOf<Long?>(null) }

    // 超时消失：窗口一到就清空状态，于是提示自己消失、下一次按下重新算"第一次"。键就是这个状态自己，
    // 状态一变这个 effect 立刻被取消，所以不存在"旧窗口把新窗口关掉"。
    LaunchedEffect(firstPressAtMs) {
        if (firstPressAtMs == null) return@LaunchedEffect
        delay(BackExitWindowMs)
        firstPressAtMs = null
    }

    BackHandler {
        val state = BackExitPolicy.stateAfter(SystemClock.elapsedRealtime(), firstPressAtMs)
        // 先落状态再退出：退出那条分支带回的是 null，提示在 finish 之前就已经被拿掉。
        firstPressAtMs = state.nextFirstPressAtMs
        if (state.exit) exitApp()
    }

    // 底部居中的药丸：与首页自己那些轻提示同一个形状、同一个位置（[WbToast] + 36dp 下边距）。
    val hintSpec = wbPanelSpec()
    AnimatedVisibility(
        visible = firstPressAtMs != null,
        enter = fadeIn(animationSpec = hintSpec),
        exit = fadeOut(animationSpec = hintSpec),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        Box(Modifier.padding(bottom = 36.dp)) { WbToast(BackExitHint) }
    }
}

/** 从 Compose 的 Context 里取出宿主 Activity：[Activity.finishAffinity] 只有它才有。 */
private fun Context.activityOrNull(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * 常驻首页层：**HOME 不在 NavHost 里**，而是叠在它下面、始终留在组合里的一层。
 *
 * 这一层是"返回首页卡顿"的根治办法。改前 NavHost 一旦离开 HOME 就把它的 composition 丢掉，返回时
 * 整页从头组合 + 从头测量（真机 v47：返回首页那一帧 8 帧、最长 233.3ms，其中布局 203ms，归属=布局）。
 * 现在返回首页只是把 NavHost 那一层清空，露出一直在那儿的首页——不组合、不测量，这一帧只剩
 * "离开的页面淡出"（[HomeReturnMs]）这点成本。
 *
 * 隐藏时这一层必须同时满足四件事，缺一件就是"看不见却抢得走"或"看得见却点不着"：
 *
 *  1. **不绘制 / 不命中 / 不可聚焦**：用 [HiddenWhenInactive] 让整棵子树**不放置**。不放置的节点
 *     LayoutNode.isPlaced = false，而 Compose 的绘制（NodeCoordinator 的 drawBlock 先看 isPlaced）
 *     与焦点搜索（FocusTraversalKt.isEligibleForFocusSearch 的判据就是 isPlaced && isAttached）
 *     都以它为前提，所以这三件事是同一个开关，不是一个一个补的。
 *  2. **不抢焦点**：[HomeScreen] 拿到 visible = false，它内部那些 requestFocus 全部停手
 *     （常驻之后它的 effect 不再随"重新进入"重启，抢焦点只能由可见性翻转来驱动）。
 *  3. **不接点击**：即使不放置，重叠的兄弟节点也可能被命中测试一并收集，所以再压一层吞事件的兄弟
 *     节点，把首页这一层的指针事件在 Initial 阶段就吃掉。
 *  4. **不留后台工作**：不可见时 HomeScreen 不发刷新请求、不写状态——否则那些写入会转成一次整页
 *     重新测量，正好落在别的页正在演的那几帧上。
 *
 * 隐藏**不摘掉组合**：remember / rememberScrollState / rememberSaveable 全部活下来，这正是
 * "返回首页不再重新初始化、滚动位置与焦点锚点都还在"的来源。
 */
@Composable
private fun HomeLayer(active: Boolean, nav: NavHostController) {
    // Settings is a panel drawn over the home page so the content stays visible behind it.
    var settingsOpen by remember { mutableStateOf(false) }
    // 打开链路的取证行（tag=WBEmby，只在 debug 打）：state 翻了没有、这一层此刻在不在放。
    // 真机上"按了确定/点了齿轮什么都没发生"时，先看这行有没有出现 open=true——它区分
    // "回调没进来"（这行不出现）与"进来了但面板没被测量/放置"（出现 open=true 却 可见=否）。
    if (BuildConfig.DEBUG) {
        LaunchedEffect(settingsOpen, active) {
            Log.d(
                "WBEmby",
                "设置面板：open=$settingsOpen 层=HomeLayer(active=$active) " +
                    "可见=" + (if (settingsOpen && active) "是" else "否"),
            )
        }
    }
    // 分层语义：面板滑入时底层主页也后退一点、压暗一点（与面板同一条 WbMotion.panel 曲线），
    // 不是"只有面板在动、背景死板"。只动 graphicsLayer，底层不重新测量。
    val underlay by wbPanelProgress(settingsOpen)
    Box(Modifier.fillMaxSize()) {
        HiddenWhenInactive(active = active) {
            // 设置面板的模糊底衬是"现算"的：settingsOpen 翻 true 的那一刻把主页这一帧录进
            // GraphicsLayer → 缩到 1/4 → 高斯模糊；关掉就丢掉。不是每帧录，也不是静态预烘图。
            val backdrop = rememberScreenBackdrop(active = settingsOpen) {
                Box(Modifier.fillMaxSize().wbPanelUnderlay(underlay)) {
                    HomeScreen(
                        visible = active,
                        onOpenDetail = { id, episodeId -> nav.navigate(Routes.detail(id, episodeId)) },
                        onOpenLibrary = { id, title, type -> nav.navigate(Routes.library(id, title, type)) },
                        onOpenSearch = { nav.navigate(Routes.SEARCH) },
                        onOpenSettings = { settingsOpen = true },
                        onOpenFavorites = { nav.navigate(Routes.FAVORITES) },
                    )
                }
            }
            // 进 / 退场参数一字不动（SettingsPanelOuterEnter / SettingsPanelExitTransition 是设置面板那一族
            // 的既有曲线）；这里只多挂一层 8dp 位移：进场从 +8dp 浮上来、退场落回 +8dp。
            // 淡入淡出**不在这里再叠一条** —— 面板自己的 reveal 与 exit 的 fadeOut 已经是面板曲线（420ms），
            // 再压一条 220ms 的 alpha 会把还没滑出去的面板提前抹掉（见 settingsPanelLift 的注释）。
            AnimatedVisibility(
                visible = settingsOpen,
                enter = SettingsPanelOuterEnter,
                exit = SettingsPanelExitTransition(),
            ) {
                Box(Modifier.fillMaxSize().settingsPanelLift(settingsOpen)) {
                    // Swallow taps on the content behind the panel so the drawer never leaks clicks to the home page.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            }
                    )
                    SettingsOverlay(
                        backdrop = backdrop,
                        onBack = { settingsOpen = false },
                        onLoggedOut = {
                            settingsOpen = false
                            nav.navigate(Routes.SERVERS) { popUpTo(0) { inclusive = true } }
                        },
                        onSwitchServer = {
                            settingsOpen = false
                            nav.navigate(Routes.SERVERS) { popUpTo(0) { inclusive = true } }
                        },
                    )
                }
            }
        }
        // 隐藏时的指针屏蔽：首页不画，但它和上层页面完全重合——Compose 的命中测试会把重叠的兄弟
        // 节点一并收集，不挡住的话详情页空白处的点击会穿透到首页的卡片上（那是"点一下就跳走"）。
        // 放在这层的**最上面**（draw 顺序最后 = 命中顺序最前），Initial 阶段就 consume，于是首页
        // 那些 clickable 在 Main 阶段看到的永远是已消费的事件。
        if (!active) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    }
            )
        }
    }
}

/**
 * "组合还在、但那棵子树不放置"的一层。
 *
 * 为什么不是 alpha = 0，也不是 focusProperties { canFocus = false }：
 *  - alpha = 0 仍然照常绘制（只是混成 0），15 行列表每帧都要把绘制命令录一遍；
 *  - canFocus = false 只表示"这个节点自己不是候选"：焦点搜索走到一个 canFocus = false 的节点时
 *    会继续往它的子节点里走（OneDimensionalFocusSearch 的 forwardFocusSearch 就是走
 *    pickChildForForwardSearch 那一支），整棵子树照样抢得走方向键；
 *  - 不放置的节点 isPlaced = false，Compose 的绘制与焦点搜索都以它为前提（见 [HomeLayer] 注释），
 *    一个开关同时管住"不画"和"不聚焦"。
 *
 * **测量结果保留**：隐藏期间约束没变，重新露出来时子节点的 measure 是一次缓存命中，只有"放置"
 * 这一步要走——这正是返回首页不再出现 203ms 布局的原因（那 203ms 是测量 + 文本排版）。
 *
 * **必须逐个放置所有子节点**：这一层里现在住着两个兄弟——首页那一棵（[rememberScreenBackdrop] 的
 * Box）和设置面板的 [AnimatedVisibility]。曾经这里只 measure/place 了 `measurables.firstOrNull()`，
 * 于是面板即使 `visible` 翻成 true、内容照常组合、动画照常跑，也从来没进入过布局，屏幕上一个像素
 * 都不画：
 *
 *   - 判据在 Custom Layout 里：没被 measure 的子节点拿不到 Placeable，也就永远不会被 place；
 *   - [AnimatedVisibility] 在 `visible = false` 时**一个 layout 节点都不发**，所以闭合态下
 *     measurables 只有 1 个，看不出问题；点开设置的那一刻它才成为第 2 个（被忽略的那一个），
 *     于是"点了没反应、也不报错"——子节点没被测量不是异常，只是不参与布局。
 *
 * 新增兄弟节点时这一条是硬约束：只取第一个的写法会把后加的那一层悄悄变成"存在但不可见"。
 */
@Composable
private fun HiddenWhenInactive(active: Boolean, content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        // **每一个**子节点都要测量并放置：只认 firstOrNull() 会让后面的兄弟节点永远不进入
        // 布局，于是"组合里明明有、屏幕上一个像素都不画"——设置面板就是这样消失的（见函数注释）。
        val placeables = measurables.map { it.measure(constraints) }
        if (placeables.isEmpty()) {
            layout(constraints.minWidth, constraints.minHeight) {}
        } else {
            // 尺寸按全体子节点的外接框算（每个子节点都拿到同一份 constraints，通常就等于容器尺寸）。
            val width = placeables.maxOf { it.width }.coerceIn(constraints.minWidth, constraints.maxWidth)
            val height = placeables.maxOf { it.height }.coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(width, height) {
                if (active) placeables.forEach { it.place(0, 0) }
            }
        }
    }
}
