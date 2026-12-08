package com.whitebear.emby.ui.screens.home

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.whitebear.emby.BuildConfig
import com.whitebear.emby.ui.theme.LocalUiAnimations
import com.whitebear.emby.core.data.HomeSnapshot
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.homeSnapshotFile
import com.whitebear.emby.core.data.homeSnapshotOf
import com.whitebear.emby.core.data.homeSnapshotOwner
import com.whitebear.emby.core.data.libraryRowsOf
import com.whitebear.emby.core.data.readHomeSnapshot
import com.whitebear.emby.core.data.writeHomeSnapshot
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.ui.components.ColumnMemory
import com.whitebear.emby.ui.components.OverlayFrostLog
import com.whitebear.emby.ui.components.ComposeWorkTrace
import com.whitebear.emby.ui.components.LocalComposeWorkOwner
import com.whitebear.emby.ui.components.LocalFocusFrameController
import com.whitebear.emby.ui.components.EmptyState
import com.whitebear.emby.ui.components.ErrorState
import com.whitebear.emby.ui.components.FocusFrameOverlay
import com.whitebear.emby.ui.components.LibraryRow
import com.whitebear.emby.ui.components.LocalShowWatchedBadge
import com.whitebear.emby.ui.components.MediaRow
import com.whitebear.emby.ui.components.ResumeContextMenu
import com.whitebear.emby.ui.components.RowFocusRestore
import com.whitebear.emby.ui.components.SkeletonMediaRow
import com.whitebear.emby.ui.components.TopBar
import com.whitebear.emby.ui.components.WbMotion
import com.whitebear.emby.ui.components.WbToast
import com.whitebear.emby.ui.components.includeTypesFor
import com.whitebear.emby.ui.components.isPresentable
import com.whitebear.emby.ui.components.libraryRowTopInset
import com.whitebear.emby.ui.components.rememberFocusFrameController
import com.whitebear.emby.ui.components.rememberScreenBackdrop
import com.whitebear.emby.ui.components.rememberWbSession
import com.whitebear.emby.ui.components.rowGap
import com.whitebear.emby.ui.theme.WbColor
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 取证窗口的 owner 标记：过渡期间两个页面同时在组合，只有这一页的工作量才计入本页日志。 */
private const val HOME_WORK_OWNER = "home"

private const val LIBRARY_ROW_LIMIT = 16
private const val RESUME_LIMIT = 12
private const val TOAST_MS = 2_200L

/**
 * 从别的页返回首页时，"首帧之外的工作"要等导航过渡演完：过渡时长（[WbMotion.pageMillis]）再留
 * 一帧尾巴，保证落地那一帧已经画完。
 *
 * 这个延时不改变任何数据语义（刷新照样会来、焦点照样接回），只是把工作从"过渡窗口内"挪到
 * "过渡窗口外"——窗口内只有绘制，没有网络回包、没有整页重组、没有 bring-into-view。
 */
private const val NAV_SETTLE_MS: Long = WbMotion.pageMillis + 40L

/**
 * 主页滚动区首尾的留白（**滚动余量**）：屏幕高的 18%。
 *
 * 它只决定"滚到最顶端 / 最底端时留多少白"，**不参与任何聚焦定位**：首尾各一个固定高度的
 * Spacer，焦点怎么移动都不会改写纵向位置。
 *
 * 别把它和媒体库行的视觉基线混为一谈：留白留在 18% 不动，首屏看起来贴不贴顶由**初始滚动量**
 * 决定（[homeInitialScrollPx]，目标位置 [HOME_LIBRARY_TOP_RATIO]）——初始滚动先把这块留白抵掉
 * 一截，用户往回滚到最顶端时这 18% 照样还在。
 */
// 顶部留白：**只在"滚到最顶端"时可见**。原来 18% 是靠初始滚动抵掉的，于是
// "往下滚再滚回媒体库行"时那片空白会重新露出来（用户：刚打开没有、往回滚就多一片）。
// 现在留白本身归零：静置位置不变（首行仍落在顶栏底 + 行内上沿），回到顶端也不再多一片。
private const val HOME_EDGE_INSET_RATIO = 0f

/**
 * 一次返回**最多**发几次 requestFocus。
 *
 * 合同是"一次返回一次 requestFocus"：只有 requester 还没挂载（= 目标卡还没进组合，
 * `requestFocus` 会抛 IllegalStateException）才补第二次，那是"还没到"而不是"没落下"。
 * 焦点真的没落下（锚点行这次没画出来等）就立即放弃，交给用户自己移动——绝不按帧反复抢。
 *
 * 改前是 `repeat(40) { requestFocus(); delay(50) }`，后来是"按帧重试 3 次"：每一次抢焦都会
 * 触发一次焦点搜索 + 行内 LazyRow 的横向 bring-into-view，而它一旦成功就立刻触发"组合那张卡
 * + 量它的文字"——过渡刚演完的那几帧被这些重复动作持续切碎。
 */
private const val FOCUS_REQUEST_ATTEMPTS = 2

/** 骨架行落焦的重试上限（帧）：骨架是第一帧就存在的，正常一两次就够。 */
private const val SKELETON_FOCUS_RETRY_FRAMES = 10

/**
 * 首页数据在一次进程内的缓存。
 *
 * 从媒体库 / 收藏返回首页时 HomeScreen 会被重新组合，remember 的列表全部归零；
 * 若这时从空列表重新拉取，首帧只有骨架、几秒内没有任何焦点锚点（用户第 4 条）。
 * 缓存让返回后的首帧就画出上次的行，FocusRequester 立即把焦点接回离开前那张卡，
 * 网络刷新在后台静默进行、失败也不把用户从首页拽走。
 */
private object HomeCache {
    var filled = false
    var libraries: List<ItemDto> = emptyList()
    var resume: List<ItemDto> = emptyList()
    var latest: List<ItemDto> = emptyList()
    var libraryRows: List<Pair<ItemDto, List<ItemDto>>> = emptyList()

    /** 本进程是否已经试过读盘（只试一次；读坏了就当这台机器上没有快照）。 */
    private var triedDisk = false

    /** 读盘+解码耗时 / 快照字节数（只服务首页快照那一行日志）。 */
    var diskMs = -1L
    var diskBytes = 0

    /** 上次读/写盘的那一份：内容相等就不再写（沿用首页现有的"相等不重写"）。 */
    private var persisted: HomeSnapshot? = null

    /**
     * 冷启动读一次盘上快照（C1）。
     *
     * 命中就把四个字段填满、[filled] = true —— 首帧直接画上一进程的首页（继续观看 / 我的媒体 /
     * 最新添加都在），而不是骨架行；网络刷新照旧在后台跑，回包后由"相等不重写"决定要不要换。
     * 进程内只读一次；已经 [filled]（从媒体库 / 收藏返回）就只回 true，一秒都不花在盘上。
     *
     * 盘上文件不存在 / 坏掉 / 超 200KB 一律当"没有"：宁可闪一次骨架，也不拿半份数据凑画面。
     */
    fun seedFromDisk(dir: File?, owner: String): Boolean {
        if (filled) {
            triedDisk = true
            return true
        }
        if (triedDisk || dir == null) return false
        triedDisk = true
        val file = homeSnapshotFile(dir)
        val start = SystemClock.uptimeMillis()
        val snapshot = readHomeSnapshot(file)
        diskMs = SystemClock.uptimeMillis() - start
        diskBytes = runCatching { file.length().toInt() }.getOrDefault(0)
        // 换了账号 / 服务器：盘上那份不是这个账号的，宁可闪骨架也不能把别人的继续观看画出来。
        if (snapshot == null || snapshot.owner != owner) return false
        libraries = snapshot.libraries
        resume = snapshot.resume
        latest = snapshot.latest
        libraryRows = libraryRowsOf(snapshot)
        // 空快照（所有行都空）等于没命中：画出来是空布局，还不如骨架。
        filled = libraries.isNotEmpty() || resume.isNotEmpty() || latest.isNotEmpty() ||
            libraryRows.isNotEmpty()
        persisted = snapshot
        return filled
    }

    /**
     * 落盘（IO 线程调用）：和上次读/写的那份比，相等就什么都不做 —— 这正是"相等不重写"在盘上的
     * 那一半：后台刷新回包内容没变时，一次写盘也不该发生。
     */
    fun persistToDisk(dir: File?, owner: String) {
        if (dir == null || !filled) return
        val snapshot = homeSnapshotOf(libraries, resume, latest, libraryRows, owner)
        if (snapshot == persisted) return
        if (writeHomeSnapshot(homeSnapshotFile(dir), snapshot)) persisted = snapshot
    }
}

/**
 * 首页：TopBar + 库卡行（首屏第一块，无标题文字）→ 继续观看 → 最新添加 → 各库内容行。
 *
 * **滚动区是 `Column + verticalScroll`**（v23 的形态，用户熟悉的旧行为）：整页高度一次量清，
 * 纵向落点由**替换掉的 bring-into-view 规范**（[HomeRowLeadBringIntoViewSpec]）一次算完：起点/项高/
 * 视口高三者交给它，它返回"行顶该落在视口 30%"的距离，动画就是它自己那条 spring(1, 200)。
 * 规范只在焦点项**没有被完整看见**时才会被问，所以焦点本来就在视口里时一个像素都不滚。
 *
 * **纵向落点是 30% lead，不是居中**（ChaiChai 实测：它的 BringIntoViewSpec 把焦点行的**顶边**
 * 钉在视口高度的 30% 处，du.java:23-30）。数学只有一份（[homeRowLeadScrollDistance]）：规范和
 * 纯函数 [homeRowLeadDelta] 都调它。行内左右换卡不改变纵向位置、卡片本来就在视口里，所以同排横移
 * 不触发纵向滚动；首次落焦（首屏基线 / 从别的页接回焦点）由 [verticalLeadArmed] 挡在门外，静置位置
 * 保持不变；首行 / 末行够不到时由滚动范围自然夹取。
 *
 * **列记忆**（ChaiChai gc1.java:8-59 + mb1.java:5-7）：换行后焦点落回"和上一行同一列"的那张卡，
 * 而不是让系统的几何搜索随便挑一张。每行把自己的卡片中心 X 登记进 [ColumnMemory]，页面记住最后
 * 聚焦那张卡的中心 X，换行时挑 `|cardCenterX - lastCenterX|` 最小的那张 requestFocus。
 *
 * 懒加载版本（LazyColumn）能少组合几行，但视口外的行根本没进组合、也就拿不到焦点，方向键走到
 * 最后一行会停住；以"宁稳不炫"为准退回整页滚动。落地那一帧要量的行数已经不靠弹性兜底：
 * [HOME_FIRST_SCREEN_LIBRARY_ROWS] 把首批请求压到 3 个库，其余行在过渡演完之后才生成。
 *
 * 行间距跟着"海报尺寸"推导（[rowGap] 12/14/16/18/20dp），上下余量是首尾两个固定高度的 Spacer；
 * 离开首页时的**焦点**锚点（行 key + 项下标）走 rememberSaveable，返回后只接回焦点、不定位。
 *
 * **滚动位置**分两段：首次进入由 [homeInitialScrollPx] 落一次初始滚动量，把顶部 18% 的留白抵掉
 * 一截，让媒体库行卡顶落在屏高 [HOME_LIBRARY_TOP_RATIO]（= 优化前那版的位置，不是"居中"）；
 * 之后滚动位置完全归用户与 [rememberScrollState]（rememberSaveable），从媒体库 / 详情返回
 * 回到离开时的偏移量，绝不会被再推回基线。
 */
@Composable
fun HomeScreen(
    /**
     * 这一页此刻是不是真的在屏幕上。
     *
     * 首页现在住在 NavHost 之外的常驻层里（见 AppNav 的 HomeLayer）：不可见时它**仍在组合里**——这正是
     * "返回首页不再重新组合 + 重新布局"的来源——所以"不可见"这件事必须显式传进来，否则它会在别的页
     * 上继续抢焦点、继续刷新、继续写状态。默认 true 让预览 / 单次使用保持原样。
     */
    visible: Boolean = true,
    /**
     * 打开详情页：`(itemId, episodeId)`。
     *
     * [episodeId] 只在「继续观看」那一行的单集上有值（见 detailEpisodeId）：详情页要靠它
     * 才能知道用户点的是哪一集，否则只能按默认季猜 —— S0 特别篇永远排第一，于是播错集。
     * 其它行（最新添加 / 媒体库内容）没有这个语义，一律传 null。
     */
    onOpenDetail: (String, String?) -> Unit,
    onOpenLibrary: (String, String, String?) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
) {
    val session = rememberWbSession()
    val prefs by ServiceLocator.prefsStore.prefs.collectAsState()
    val scope = rememberCoroutineScope()
    // ---- 首页快照（C1）：冷启动先用上一进程的快照渲染，再后台刷新 ----
    // 读盘就发生在这一次组合里（进程内只读一次，盘上文件有 200KB 上限，读坏了当没有），所以这一次落地
    // 的首帧画的就是上次的继续观看 / 我的媒体 / 最新添加，而不是骨架行。下面几个值只服务"首页快照"
    // 那一行日志：之后的刷新不再改写它们，日志记的永远是首帧那份事实。
    val filesDir = LocalContext.current.applicationContext.filesDir
    // 快照属于谁（apiBase + userId）：换账号后旧快照直接作废，见 homeSnapshotOwner。
    val snapshotOwner = remember { homeSnapshotOwner(session) }
    val snapshotHit = remember { HomeCache.seedFromDisk(filesDir, snapshotOwner) }
    val snapshotRendered = remember { HomeCache.filled }
    val snapshotDiskMs = remember { HomeCache.diskMs }
    val snapshotBytes = remember { HomeCache.diskBytes }
    // 取证窗口：本实例组合的起点（remember 无 key → 每次"落地"只跑一次，正是我们要测的那一次）。
    // 窗口带 owner（[LocalComposeWorkOwner]）：过渡期间两个页面同时在组合，只有标着 "home" 的
    // 行 / 条目 / 图片才计入这一页的数字，否则媒体库页开窗时会把首页正在重组的工作量算进去。
    // traceWindow[0] = 组合起点；[1] = 布局结束时刻（根节点第一次 onGloballyPositioned 时写）。
    val traceWindow = remember {
        val now = SystemClock.uptimeMillis()
        ComposeWorkTrace.reset(HOME_WORK_OWNER, now)
        longArrayOf(now, 0L)
    }
    val traceStartMs = traceWindow[0]
    // 数据构建/写状态的耗时（pop 命中缓存时为 0：落地那一帧不重建任何行）。
    var traceDataMs by remember { mutableStateOf(0L) }
    // 组合耗时在 SideEffect 里落账，首帧那一行再引用它。
    var traceComposeMs by remember { mutableStateOf(0L) }
    var traceReported by remember { mutableStateOf(false) }
    // 骨架行和真实库卡行各用各的 FocusRequester：同一个 requester 先后挂在"占位卡"和"真卡"上，
    // 占位卡被移除后会留下失效的挂载，后续 requestFocus 就不再落到真卡上（首屏没有焦点）。
    val libraryRowFocus = remember { FocusRequester() }
    val skeletonRowFocus = remember { FocusRequester() }
    var skeletonRowFocused by remember { mutableStateOf(false) }
    // 有缓存时（从媒体库/收藏返回）首帧就有内容，不再闪骨架。
    var loading by remember { mutableStateOf(!HomeCache.filled) }
    var error by remember { mutableStateOf<String?>(null) }
    var libraries by remember { mutableStateOf(HomeCache.libraries) }
    var resume by remember { mutableStateOf(HomeCache.resume) }
    var latest by remember { mutableStateOf(HomeCache.latest) }
    var libraryRows by remember { mutableStateOf(HomeCache.libraryRows) }
    var retry by remember { mutableStateOf(0) }
    // 长按只负责"把菜单钉在哪张卡上"；真正的执行必须再按一次 OK / 点一次（用户第 11 条）。
    var menuForItemId by remember { mutableStateOf<String?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }

    // 离开前的焦点锚点：行 key + 项下标。rememberSaveable 才能跨"进媒体库再返回"活下来。
    var anchorRowKey by rememberSaveable { mutableStateOf<String?>(null) }
    var anchorItemIndex by rememberSaveable { mutableIntStateOf(0) }
    // 焦点是否已经落回某一行：落下后不再抢焦点，用户随时能自己移动。
    var anchorRestored by remember { mutableStateOf(false) }

    // ---- 常驻层的"露出次数"（进程内）----
    // 首页现在是 NavHost 之外的常驻层：它只组合一次，remember 不再像改前那样"每次从媒体库 / 收藏
    // 返回都重跑一遍"。所以"这次是从别的页返回"不能再靠组合时求值（那会永远冻在冷启动那一刻），
    // 只能由**可见性翻转**来计数：1 → 首次落地（冷启动 / 刚登录）；≥ 2 → 从别的页返回。
    // 普通 IntArray 而不是 snapshot state：这两个值只在 effect 里被读，写它不该引出一次重组。
    val showCount = remember { intArrayOf(if (visible) 1 else 0) }
    // 首次组合已经由上面的初值承担，effect 的第一次运行要跳过（它只服务"以后每一次露出"）。
    val firstShowEffect = remember { booleanArrayOf(true) }
    // 这个 effect 声明在刷新 / 抢焦点那两个之前，所以同一帧里它先落地——下面那两个读到的永远是新值。
    LaunchedEffect(visible) {
        if (firstShowEffect[0]) {
            firstShowEffect[0] = false
            return@LaunchedEffect
        }
        if (visible) {
            showCount[0]++
        } else {
            // 藏起来 = 这一页暂时不在画面上：把"焦点已接回"复位，下次露出来再接一次（一次露出只接
            // 一次，绝不按帧抢）。滚动位置不在这里复位——那是用户的，回来就该还在原处。
            anchorRestored = false
        }
    }
    // 本次露出是不是"从别的页返回"（≥ 2）：返回时要等过渡演完再刷新、再抢焦点。
    // 改前这是 remember { HomeCache.filled }，靠"每次返回都重新组合"重新求值；常驻之后只能这么数。
    fun resumedFromNav(): Boolean = isResumedShow(showCount[0])
    // 顶栏实际高度（px）。初始滚动量要从"整屏"里减掉顶栏，否则媒体库行会整体下移一个顶栏；
    // 顶栏高度不是一个常量（标题行 + 图标按钮取大者），所以这里量一次，不靠估算。
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    // 首屏初始滚动量是否已经落过。rememberSaveable：从媒体库 / 详情返回时保持 true，
    // 于是回到"用户离开时的滚动位置"，而不是每次都被推回视觉基线。
    var initialScrollDone by rememberSaveable { mutableStateOf(false) }

    // ---- 换行 → 30% lead 落点 + 列记忆（ChaiChai 的实测做法）----
    // 焦点所在**行**的 key。行内左右换卡片只会反复写同一个 key，值不变 →
    // LaunchedEffect(focusedRowKey) 不重启 → 纵向一个像素都不动（这是上一版被投诉的点）。
    var focusedRowKey by remember { mutableStateOf<String?>(null) }
    // 本次落地的第一次落焦是哪一行（null = 还没有过）：用来把"首次落焦"和"换行"区分开——
    // 首屏 / 返回首页的落焦必须原地不动，静置位置是 [HOME_LIBRARY_TOP_RATIO] 那条基线。
    var landingRowKey by remember { mutableStateOf<String?>(null) }
    // 纵向落点规范是否已武装（true = 本次落地已经换过行，spec 可以把行顶直接钉到 30%）。
    // 普通数组而不是快照状态：spec 在**布局阶段每帧**都会读它，写成状态等于每帧触发一次重组。
    val verticalLeadArmed = remember { booleanArrayOf(false) }
    // 换行那一刻的时刻（普通数组，理由同上）：日志里的 "…ms" = 换行 → spec 算出落点的耗时。
    val verticalLeadAt = remember { longArrayOf(0L) }
    // 纵向落点日志的判据：一次换行一行，同一行不重复打。
    val verticalLeadLog = remember { HomeRowLeadLog() }
    // 动画开关：与横向行同一份判据。关掉动画时纵向落点也一次到位（spec 用 0ms 曲线），不插值。
    val animationsOn = LocalUiAnimations.current
    // 列记忆：每行一份"按中心 X 挑列"的能力。行把**自己这一帧的几何**（行左边线 + LazyRow 的
    // 可见项偏移/宽度）绑进去，页面只在焦点变化那一刻问一次——没有 per-card 测量、没有每帧重算的表。
    val columnMemories = remember { HashMap<String, ColumnMemory>() }
    // 列记忆：每张卡一个长期复用的 FocusRequester（行 key#下标 → requester）。卡片上常驻它，
    // 于是页面挑好列之后直接 requestFocus，不需要为了"挂载点"再重组一帧。
    val columnRequesters = remember { HashMap<String, FocusRequester>() }
    // 上一次聚焦卡片的中心 X（root 坐标，px）。行内左右换卡也会刷新它——它记的永远是
    // "最后看见的那张卡的列"。NaN = 还没量到（首次落焦之前）。
    val lastCardCenterX = remember { floatArrayOf(Float.NaN) }
    // 落地取证：这一帧里"焦点 / 挑列 / 纵向落点 / 滚动 / 测量回调"各发生了几次。
    // 普通可变对象（**不是**快照状态）：这些计数只服务日志，写一次状态就等于多一次重组。
    val landing = remember { HomeLandingStats() }

    // 每行一个 FocusRequester（按行 key 复用），焦点恢复时挂到目标项上。
    val rowRequesters = remember { HashMap<String, FocusRequester>() }
    fun requesterFor(rowKey: String): FocusRequester = rowRequesters.getOrPut(rowKey) { FocusRequester() }

    // 列记忆的两根线：行把卡片中心 X 登记进来，页面按"行 key + 下标"发 requester。
    fun columnMemoryFor(rowKey: String): ColumnMemory =
        columnMemories.getOrPut(rowKey) { ColumnMemory() }

    fun columnRequesterFor(rowKey: String, index: Int): FocusRequester =
        columnRequesters.getOrPut(rowKey + "#" + index) { FocusRequester() }

    fun markRowFocus(rowKey: String, index: Int) {
        // 锚点：离开首页再回来时把焦点接回同一张卡。
        anchorRowKey = rowKey
        anchorItemIndex = index
        anchorRestored = true
        // 列记忆：记下最后聚焦这张卡的中心 X。行自己算（左边线 + 可见项偏移），页面只读一次，
        // 写普通数组不触发重组。
        columnMemories[rowKey]?.centerOf(index)?.let { lastCardCenterX[0] = it }
        // 纵向落点只看"焦点在哪一行"：行没变就什么都不做（同排左右换卡片走的就是这条）。
        if (focusedRowKey != rowKey) {
            focusedRowKey = rowKey
            // 本次落地的第一次落焦只登记、不武装：spec 这时对任何询问都返回 0，静置位置仍是
            // 初始滚动量决定的那条基线；真的换到第二行起才由 spec 一段滚到位。
            // 武装写在这里（焦点回调）而不是 LaunchedEffect 里：换行那一帧的 bring-into-view
            // 询问发生在布局阶段，必须早于它就知道"这一段已经过了第一次落焦"。
            if (landingRowKey == null) landingRowKey = rowKey else verticalLeadArmed[0] = true
            // 日志里的 "…ms"：焦点换行那一刻 → spec 算出落点那一刻。
            verticalLeadAt[0] = SystemClock.uptimeMillis()
        }
    }

    // 纵向落点日志（tag=WBEmby，只在 debug 打）：spec 在一段滚动里每帧都会被问一次落点，
    // 这里按"一次换行一行 + 同一行不重复打"收口，日志里不会出现刷屏。
    fun logVerticalLead(distancePx: Float) {
        // 取证：这一段落点到底滚了多少 px（落地归属那一行要这个数，见 homeFrameAttributionLine）。
        landing.scrollPx += kotlin.math.abs(distancePx).toInt()
        if (!BuildConfig.DEBUG) return
        val now = SystemClock.uptimeMillis()
        val row = focusedRowKey ?: "未知"
        if (!verticalLeadLog.shouldLog(row, now)) return
        Log.i("WBEmby", homeVerticalLeadLine(row, distancePx, now - verticalLeadAt[0]))
    }

    // 只有"尚未接回焦点、且就是这一行"才把恢复锚点交给行，避免每行都去抢焦点。
    fun restoreFor(rowKey: String): RowFocusRestore? =
        if (!anchorRestored && rowKey == anchorRowKey) {
            RowFocusRestore(anchorItemIndex, requesterFor(rowKey))
        } else {
            null
        }

    fun removeFromResume(item: ItemDto) {
        val snapshot = resume
        resume = resume.filterNot { it.id == item.id }
        scope.launch {
            val ok = runCatching { ServiceLocator.repository.setPlayed(item.id, false) }.isSuccess
            if (ok) {
                toast = "已从继续观看中移除"
                HomeCache.resume = resume
            } else {
                resume = snapshot
                toast = "移除失败，已恢复"
            }
        }
    }

    // 行参数里的这三个 lambda 只建一次：每次组合都新建闭包的话，逐帧补行时"已经组好的行"
    // 会因为参数永不相等而全部重算一遍（等于把省下来的工作又加回去）。
    val onLongClickItem: (ItemDto) -> Unit = remember { { item -> menuForItemId = item.id } }
    val onDismissMenu: () -> Unit = remember { { menuForItemId = null } }
    val onRemoveFromResume: (ItemDto) -> Unit = remember { { removeFromResume(it) } }

    // 常驻之后"不可见"就等于"没人在看"：不请求、不写状态——那些写入会转成一次整页重新测量，
    // 正好落在别的页正在演的那几帧上。重新可见时这一次 effect 会重启，刷新也就接上了。
    LaunchedEffect(retry, visible) {
        if (!visible) return@LaunchedEffect
        // 有内容可画（进程内缓存，或冷启动读到的盘上快照）就不闪骨架：首帧直接就是首页。
        val hadContent = HomeCache.filled
        loading = !hadContent
        error = null
        // 过渡期间"只画不动"：返回首页时 NavHost 会把这一页从头组合一遍，effect 于是重新跑一次。改前
        // 它在这一刻就发 views / resume / latest 三个请求，再为每个库各发一个行请求，回包正好落在 520ms
        // 的过渡窗口里，状态写入 → 整页重组 → 掉帧。现在有缓存就先等过渡演完再刷新：
        // 窗口内零请求、零状态写入，画面上只有位移。
        if (resumedFromNav()) delay(NAV_SETTLE_MS)

        // 一个库的内容行。失败只让这一行空着，不连累同批的兄弟请求；取消要往外抛，否则
        // runCatching 会把"这个 effect 已经不用干活了"也当成一次失败吞掉。
        suspend fun rowOf(view: ItemDto): List<ItemDto> = runCatching {
            ServiceLocator.repository.items(
                parentId = view.id,
                // 剧集库只要 Series，否则会被"最近添加的单集"刷屏（第 10 集 / 第 9 集 …）
                includeItemTypes = includeTypesFor(view.collectionType),
                limit = LIBRARY_ROW_LIMIT,
                sortBy = "DateCreated",
                sortOrder = "Descending",
                recursive = true,
            ).items.filter(::isPresentable)
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            emptyList()
        }

        // ---- 三个基础请求（视图 / 继续观看 / 最新添加）并发发出，整段跑在 Default 上 ----
        // 改前是三个串行 suspend：views → resume → latest 一个等一个；回包后的 JSON 反序列化
        // （kotlinx.serialization）跟着 resumption 回到主线程做。现在三个一起发、解析也停在后台
        // 线程，主线程只在 withContext 返回时收一次结果（= 一次状态写入）。
        val base = runCatching {
            withContext(Dispatchers.Default) {
                coroutineScope {
                    val viewsRequest = async { ServiceLocator.repository.views() }
                    val resumeRequest = async { ServiceLocator.repository.resume(limit = RESUME_LIMIT) }
                    val latestRequest = async { ServiceLocator.repository.latest(limit = 24) }
                    Triple(
                        viewsRequest.await(),
                        resumeRequest.await().filter(::isPresentable),
                        latestRequest.await().filter(::isPresentable),
                    )
                }
            }
        }
        // 行请求真正跑在哪条线程上（真机上是 DefaultDispatcher-worker-N）：取证行要用它。
        var workerThread = "-"

        base.onSuccess { (viewItems, resumeItems, latestItems) ->
            // ---- 取证：状态写入耗时 ----
            val writeStart = SystemClock.uptimeMillis()
            // 相等不重写：这三个列表同样是整页重组的输入，后台刷新逐字段没变时就不该写状态
            // （写一次 = 一次重组 + 重测，而回包内容通常和上一轮一模一样）。
            if (viewItems != libraries) libraries = viewItems
            if (resumeItems != resume) resume = resumeItems
            if (latestItems != latest) latest = latestItems
            loading = false
            val writeMs = SystemClock.uptimeMillis() - writeStart

            if (hadContent) {
                // ---- 后台刷新：并发度 4 一次算齐，再决定要不要写 ----
                val buildStart = SystemClock.uptimeMillis()
                val rebuilt = withContext(Dispatchers.Default) {
                    workerThread = Thread.currentThread().name
                    mapLimited(viewItems, HOME_ROW_FETCH_CONCURRENCY) { view -> view to rowOf(view) }
                        .filter { it.second.isNotEmpty() }
                }
                val buildMs = SystemClock.uptimeMillis() - buildStart
                traceDataMs = buildMs
                // 命中缓存的这次刷新，内容通常和上次一模一样。改前是无条件赋值：即使数据逐字段相等，
                // 也会把 libraryRows 换成一个新实例 → 整个滚动区重组 + 重新测量（落地约 560ms 后
                // 又来一次整帧级的工作）。相等就不写，这一帧工作直接消失。
                val rewritten = rebuilt != libraryRows
                if (rewritten) {
                    libraryRows = rebuilt
                    HomeCache.libraryRows = rebuilt
                }
                Log.i(
                    "WBEmby",
                    homeRefreshTraceLine(
                        thread = workerThread + "→" + Thread.currentThread().name,
                        concurrency = HOME_ROW_FETCH_CONCURRENCY,
                        rebuildMs = buildMs,
                        writeMs = writeMs,
                        libraries = viewItems.size,
                        rows = rebuilt.size,
                        rewritten = rewritten,
                    ),
                )
            } else {
                // ---- 首屏：只请求"一屏之内会看见的那几行" ----
                // 改前这里按库串行请求、每到一个就 libraryRows = libraryRows + (view to row)：12 次 RTT
                // 排队，外加 12 次（解析 + 整页重组 + 重新测量）全落在主线程——真机取证首屏行重建
                // 6860ms。现在首批并发 4、一次算齐、只写一次状态；其余行等过渡演完再取。
                val (firstBatch, restBatch) = splitLibraryFetch(viewItems, HOME_FIRST_SCREEN_LIBRARY_ROWS)
                val firstStart = SystemClock.uptimeMillis()
                val first = withContext(Dispatchers.Default) {
                    workerThread = Thread.currentThread().name
                    mapLimited(firstBatch, HOME_ROW_FETCH_CONCURRENCY) { view -> view to rowOf(view) }
                        .filter { it.second.isNotEmpty() }
                }
                val firstMs = SystemClock.uptimeMillis() - firstStart
                libraryRows = first
                HomeCache.libraryRows = first
                traceDataMs = firstMs

                var restMs = 0L
                var rest: List<Pair<ItemDto, List<ItemDto>>> = emptyList()
                if (restBatch.isNotEmpty()) {
                    // 过渡演完再取其余库：窗口里只有绘制，没有回包带来的整页重组。
                    delay(NAV_SETTLE_MS)
                    val restStart = SystemClock.uptimeMillis()
                    rest = withContext(Dispatchers.Default) {
                        mapLimited(restBatch, HOME_ROW_FETCH_CONCURRENCY) { view -> view to rowOf(view) }
                            .filter { it.second.isNotEmpty() }
                    }
                    restMs = SystemClock.uptimeMillis() - restStart
                }
                val merged = first + rest
                if (merged != libraryRows) {
                    libraryRows = merged
                    HomeCache.libraryRows = merged
                }
                Log.i(
                    "WBEmby",
                    homeDataTraceLine(
                        thread = workerThread + "→" + Thread.currentThread().name,
                        concurrency = HOME_ROW_FETCH_CONCURRENCY,
                        firstScreenMs = firstMs,
                        restMs = restMs,
                        libraries = viewItems.size,
                        rows = merged.size,
                    ),
                )
            }
            HomeCache.libraries = viewItems
            HomeCache.resume = resumeItems
            HomeCache.latest = latestItems
            HomeCache.filled = true
            // 首页快照落盘（C1）：内容真的变了才写（[HomeCache.persistToDisk] 自己比对），
            // 写在做 IO 的线程上，失败只影响下一次冷启动。
            withContext(Dispatchers.IO) { HomeCache.persistToDisk(filesDir, snapshotOwner) }
        }.onFailure {
            loading = false
            // 有缓存时刷新失败：保留已有内容，不把正在看首页的用户拽到错误页。
            if (!hadContent) {
                error = it.message?.takeIf { m -> m.isNotBlank() } ?: "无法加载首页内容"
            }
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            delay(TOAST_MS)
            toast = null
        }
    }

    // 骨架期就把焦点放进"库卡行"的第一张占位卡，加载完成后再交给真实内容。
    // 一旦占位卡真的拿到焦点就停手——继续 requestFocus 会把用户的方向键顶回去（用户第 4 条）。
    // 改前这里 `repeat(100) { requestFocus(); delay(50) }`：五秒内每 50ms 抢一次焦点。骨架卡第一帧
    // 就在组合里，抢焦只需要一两次；按帧重试足够，且同样是一拿到焦点就收手。
    LaunchedEffect(loading, visible) {
        if (!visible) return@LaunchedEffect
        if (!loading) return@LaunchedEffect
        skeletonRowFocused = false
        repeat(SKELETON_FOCUS_RETRY_FRAMES) {
            if (skeletonRowFocused) return@LaunchedEffect
            runCatching { skeletonRowFocus.requestFocus() }
            if (skeletonRowFocused) return@LaunchedEffect
            withFrameNanos { }
        }
    }

    // 行模型：从状态派生一次就够。
    // 改前每次组合都要把 libraryRows 重新摊开成一个个 MediaRow；现在这里只算出一个不可变的行列表，
    // 四个输入（都是 Compose 状态）不变就一行都不重算——pop 命中 HomeCache 时就是"零重建"。
    val homeRows = remember(libraries, resume, latest, libraryRows) {
        buildHomeRows(libraries, resume, latest, libraryRows)
    }

    // ---- 逐帧组行：把"整页一次组完"拆成"首屏那几行本帧组、其余行逐帧补" ----
    // 首页是 Column + verticalScroll，所有行都在组合里（方向键能走到屏外那几行靠的就是这一点）。
    // 返回首页时 NavHost 把这一页从头组合一遍：15 行 × 每行约 6 张卡 ≈ 90 张卡全落在同一帧，
    // 那一帧就是"停 650ms 然后瞬间到位"。首屏看得见的那几行（+ 焦点锚点那一行）第一帧就组，
    // 其余行每帧补 1 行——它们本来就在视口外，晚几帧出现用户看不见。
    val rowCount = homeRows.size
    val anchorRowIndex = remember(homeRows, anchorRowKey) {
        homeRows.indexOfFirst { it.key == anchorRowKey }
    }
    var grownRows by remember { mutableIntStateOf(0) }
    val rowsShown = materializedRowCount(rowCount, grownRows, anchorRowIndex)
    // 补齐完成的那一刻打一行：整页被拆成了几帧、花了多久（取证，不是每帧都打）。
    val materializeStats = remember { IntArray(2) }
    LaunchedEffect(rowCount, anchorRowIndex) {
        val startedAt = SystemClock.uptimeMillis()
        while (true) {
            val shown = materializedRowCount(rowCount, grownRows, anchorRowIndex)
            if (shown >= rowCount) {
                // 只报一次：首帧就已经全部组完（行少 / 冷启动首屏那几行）时不报。
                if (materializeStats[0] == 0 && rowCount > HOME_MATERIALIZE_FIRST_ROWS) {
                    materializeStats[0] = 1
                    Log.i(
                        "WBEmby",
                        homeMaterializeLine(
                            rows = rowCount,
                            frames = materializeStats[1],
                            elapsedMs = SystemClock.uptimeMillis() - startedAt,
                            firstRows = materializedRowCount(rowCount, 0, anchorRowIndex),
                        ),
                    )
                }
                return@LaunchedEffect
            }
            withFrameNanos { }
            materializeStats[1]++
            grownRows = shown + HOME_MATERIALIZE_ROWS_PER_FRAME
        }
    }

    val hasContent = homeRows.isNotEmpty()
    val gap = rowGap()

    CompositionLocalProvider(
        LocalShowWatchedBadge provides prefs.showWatchedBadge,
        LocalComposeWorkOwner provides HOME_WORK_OWNER,
        // 全屏焦点框的控制器：整页一个，卡片通过它上报"谁是焦点"（见 FocusFrame.kt）。
        LocalFocusFrameController provides rememberFocusFrameController(),
    ) {
        // 布局结束锚点：根节点被放置完 = 这一次落地的测量/布局已经走完，剩下的才是绘制与上屏。
        // 写进普通 LongArray 而不是 snapshot state：这个写只发生在布局阶段，绝不能反过来触发重组。
        // 长按气泡菜单的毛玻璃底衬：**菜单打开之前**就开始录这一屏（active 翻 true 的那一刻录一帧，
        // 见 rememberScreenBackdrop）。菜单自己住在 Popup（另一个窗口）里，不会被录进自己。
        //
        // 为什么绕一个 state：rememberScreenBackdrop 的 content 就是"这一屏的全部内容"，而菜单本身也长在
        // 这棵子树里 —— 子树不能引用"录制结果"（那是它自己的初始值）。所以录制结果由下面一行
        // LaunchedEffect 发布进 state，子树（菜单）读 state。位图本来就晚几帧才到（录制 + 盒滤），
        // 这段时间菜单是不透明降级态，和设置面板走的是同一条路径。
        val menuBackdrop = remember { mutableStateOf<ImageBitmap?>(null) }
        val recordedMenuBackdrop = rememberScreenBackdrop(active = menuForItemId != null) {
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    if (traceWindow[1] == 0L) traceWindow[1] = SystemClock.uptimeMillis()
                },
        ) {
    Column(Modifier.fillMaxSize()) {
        TopBar(
            serverName = session?.serverName.orEmpty(),
            userName = session?.userName.orEmpty(),
            // 量一次顶栏高度（写布局结果，只在变化时写，不会每帧触发重组）。
            modifier = Modifier.onGloballyPositioned {
                if (topBarHeightPx != it.size.height) topBarHeightPx = it.size.height
            },
            onOpenSearch = onOpenSearch,
            onOpenSettings = onOpenSettings,
            onOpenFavorites = onOpenFavorites,
        )
        // 顶栏留在滚动区外固定不动（用户第 3 条），这里只让内容纵向滚动。
        // 视口尺寸不用再自己量：bring-into-view 规范拿到的 containerSize 就是它。
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            // 上下余量：各占滚动视口 18%（首行能滚到偏上、末行能滚到偏下）。
            val edgeInset = maxHeight * HOME_EDGE_INSET_RATIO
            // 滚动位置由 [rememberScrollState]（内部是 rememberSaveable + ScrollState.Saver）自己保存与
            // 恢复：从媒体库 / 详情返回就回到离开时的偏移量。这里不按任何一行定位，也不监听焦点。
            val scrollState = rememberScrollState()
            val density = LocalDensity.current
            val edgeInsetPx = with(density) { edgeInset.roundToPx() }
            // 库卡行自己还有一段上沿留白（焦点缩放的溢出 + 描边），"卡顶在哪里"要把它算进去。
            val libraryTopInsetPx = with(density) { libraryRowTopInset().roundToPx() }
            val viewportPx = with(density) { maxHeight.roundToPx() }

            // 首屏初始滚动：把这 18% 的顶部留白抵掉一截，让媒体库行的卡顶回到屏高的
            // [HOME_LIBRARY_TOP_RATIO]（= 优化前那版的位置），而不是整块留白都摊在视口里。
            // 只落一次：initialScrollDone 走 rememberSaveable，所以从媒体库 / 详情返回时保持 true，
            // 滚动位置归用户 + rememberScrollState，绝不会被再推回基线。
            LaunchedEffect(initialScrollDone, hasContent, topBarHeightPx, visible) {
                if (!visible) return@LaunchedEffect
                if (initialScrollDone) return@LaunchedEffect
                if (!hasContent) return@LaunchedEffect
                // 顶栏还没量到：等它量完（onGloballyPositioned 写一次状态，下一轮就是已知值）。
                if (topBarHeightPx <= 0) return@LaunchedEffect
                val offsetPx = homeInitialScrollPx(
                    topBarPx = topBarHeightPx,
                    viewportPx = viewportPx,
                    edgeInsetPx = edgeInsetPx,
                    libraryRowTopInsetPx = libraryTopInsetPx,
                )
                scrollState.scrollTo(offsetPx)
                initialScrollDone = true
                // 落位与日志用的是同一批 px：日志里那个百分比就是屏幕上的实际位置。
                Log.i(
                    "WBEmby",
                    homeInitialScrollLine(
                        offsetPx = offsetPx,
                        topBarPx = topBarHeightPx,
                        viewportPx = viewportPx,
                        edgeInsetPx = edgeInsetPx,
                        libraryRowTopInsetPx = libraryTopInsetPx,
                    ),
                )
            }

            // 数据到位：优先接回离开前那张卡；锚点行这次没画出来（库行没加载出来/内容变了）就退回第一张库卡。
            // 焦点一到手（markRowFocus）立即停手，绝不在之后继续抢焦。
            // 每次露出只接一次焦点：隐藏时 anchorRestored 会被复位（见上面那个 effect），露出来再跑一次。
            LaunchedEffect(loading, error, hasContent, anchorRowKey, anchorRestored, visible) {
                if (!visible) return@LaunchedEffect
                if (loading || anchorRestored) return@LaunchedEffect
                if (error != null) return@LaunchedEffect
                if (!hasContent) return@LaunchedEffect
                // 焦点接回同样要等过渡结束：requestFocus 会触发行内 LazyRow 的横向 bring-into-view，
                // 过渡窗口里去组合"离开前那张卡"要多布局一屏海报，这是落地前几帧掉帧的第二个来源。
                // 冷启动（无缓存）不等。
                if (resumedFromNav()) delay(NAV_SETTLE_MS)
                // 只接焦点，**不定位**：恢复出来的滚动位置在哪里，焦点就在哪里落下。锚点行这次没画
                // 出来（库没加载出来 / 行被服务器换掉）就退回第一张库卡，绝不为了它去滚一下页面。
                val anchorRow = anchorRowKey?.let { k -> homeRows.indexOfFirst { it.key == k } } ?: -1
                val target =
                    if (anchorRow >= 0) anchorRowKey?.let { key -> rowRequesters[key] } ?: libraryRowFocus
                    else libraryRowFocus
                // ---- 一次返回最多一次 requestFocus ----
                // 只有"requester 还没挂载"（目标卡还没进组合，requestFocus 会抛）才补第二次；
                // 焦点真的没落下就立即放弃，交给用户自己移动，绝不按帧反复抢。
                var attempts = 0
                var costMs = 0L
                var attached = false
                while (attempts < FOCUS_REQUEST_ATTEMPTS && !anchorRestored) {
                    attempts++
                    landing.focusRequests++
                    val askedAt = SystemClock.uptimeMillis()
                    attached = runCatching { target.requestFocus() }.isSuccess
                    costMs += SystemClock.uptimeMillis() - askedAt
                    // 给一帧让焦点事件落账（onFocusChanged 不一定同步回调），再判"落下没有"。
                    withFrameNanos { }
                    if (!attached) continue
                    break
                }
                Log.i(
                    "WBEmby",
                    homeFocusTraceLine(
                        attempts = attempts,
                        landed = anchorRestored,
                        costMs = costMs,
                        target = anchorRowKey ?: "首张库卡",
                    ),
                )
            }

            // ---- 换行 → 列记忆（纵向落点已交给 [ProvideHomeRowLeadSpec]，这里一个像素都不滚）----
            // 唯一触发条件是 focusedRowKey 变化。行内左右换卡片写的还是同一个 key，
            // 所以"同排横移不触发纵向滚动"是结构上成立的，不靠判据去拦。
            LaunchedEffect(focusedRowKey) {
                val rowKey = focusedRowKey ?: return@LaunchedEffect
                landing.leadRuns++
                // 一次执行打一行：这是"返回时这个 effect 有没有连跑几次"的直接证据。
                Log.i(
                    "WBEmby",
                    homeLeadTraceLine(landing.leadRuns, rowKey, "纵向落点交给 spec → 这里不滚"),
                )
                // 本次落地的第一次落焦：没有"上一行"可比，列记忆无从谈起（纵向也还没武装）。
                // 之后真的换行才挑列——纵向位移已经由 spec 一段演完，本 effect 不再发任何滚动。
                if (!verticalLeadArmed[0]) return@LaunchedEffect
                // ---- 列记忆：先把焦点挪到"和上一行同一列"的那张卡 ----
                // 系统按方向键自己挑的卡是几何就近挑的；两行卡宽不同（继续观看 16:9 横版 / 最新添加
                // 2:3 海报）、或行内已经横滚过一截时会横跳好几列。这里按上一张焦点卡的中心 X 重挑一次。
                // 挑列只发**一次** requestFocus：目标卡没挂载就当场放弃（吞掉异常、焦点留在系统挑的
                // 那张上），绝不重试多帧。
                val memory = columnMemories[rowKey]
                val anchorX = lastCardCenterX[0]
                val greedyPick = anchorItemIndex
                if (memory != null && !anchorX.isNaN()) {
                    val target = memory.closestTo(anchorX)
                    if (target != null && target != greedyPick) {
                        landing.columnPicks++
                        val picked = runCatching {
                            columnRequesterFor(rowKey, target).requestFocus()
                        }.isSuccess
                        Log.i(
                            "WBEmby",
                            homeColumnPickLine(
                                rowKey = rowKey,
                                anchorX = anchorX,
                                targetX = memory.centerOf(target),
                                target = target,
                                greedy = greedyPick,
                                picked = picked,
                            ),
                        )
                    }
                }
            }

            when {
                loading -> Column(Modifier.fillMaxSize()) {
                    // 占位卡可聚焦（自绘焦点环），首屏加载期间方向键照样能用。
                    // 行内 inset 自己带上沿留白，这里不再叠 Spacer（否则首屏顶部空一大块）。
                    SkeletonMediaRow(
                        focusRequester = skeletonRowFocus,
                        onAnyFocusChanged = { skeletonRowFocused = it },
                    )
                    Spacer(Modifier.height(rowGap()))
                    SkeletonMediaRow(wide = true)
                }

                error != null -> ErrorState(
                    message = error!!,
                    onRetry = { retry++ },
                    retryFocusRequester = libraryRowFocus,
                    modifier = Modifier.height(320.dp),
                )

                !hasContent -> EmptyState(
                    title = "服务器上还没有可播放的内容",
                    hint = "先在 Emby 服务器里添加媒体库与影片",
                    actionLabel = "重新加载",
                    onAction = { retry++ },
                    actionFocusRequester = libraryRowFocus,
                    modifier = Modifier.height(320.dp),
                )

                // 纵向只有这一层滚动。落点规范换成了 [HomeRowLeadBringIntoViewSpec]：系统那一次
                // bring-into-view 询问拿到的就是"行顶钉在视口 30%"的距离，一条 spring(1, 200) 演完——
                // 不再有"系统先挪一小段、事后补一段"的第二段动画（那就是用户看到的顿挫）。
                // 只包 verticalScroll 这一层：行内 LazyRow 的横向规范各自独立。
                else -> ProvideHomeRowLeadSpec(
                    isArmed = { verticalLeadArmed[0] },
                    isAnimated = { animationsOn },
                    onLead = { distance -> logVerticalLead(distance) },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState),
                    ) {
                        // 上端余量（滚动余量）：滚到最顶端时首行也停在 18% 视口高之下。
                        // 首屏实际看到的不是这个位置：初始滚动量先抵掉了其中一截，卡顶落在 14% 屏高处。
                        Spacer(Modifier.height(edgeInset))
                        // 只组前 [rowsShown] 行：首屏几行 + 焦点锚点那行在第一帧，其余行逐帧补上。
                        homeRows.forEachIndexed { index, row ->
                            if (index >= rowsShown) return@forEachIndexed
                            if (index > 0) Spacer(Modifier.height(gap))
                            // key(row.key)：行在列表里增删（后台刷新换了行）时状态跟着行走，不串行。
                            key(row.key) {
                                ComposeWorkTrace.rowComposed(LocalComposeWorkOwner.current)
                                val rowKey = row.key
                                // 行级测量回调**一行一次**（不是一卡一次），只数取证计数：纵向落点不再
                                // 读行矩形——它由 bring-into-view 规范自己算。每次组合都新建一个 Modifier
                                // 会让这一行永远不可跳过（逐帧补行时每次都重算一遍），所以按行 key 记一次。
                                val rowModifier = remember(rowKey) {
                                    Modifier.onGloballyPositioned { landing.rowMeasures++ }
                                }
                                val onItemFocused = remember(rowKey) {
                                    { itemIndex: Int -> markRowFocus(rowKey, itemIndex) }
                                }
                                val columnRequester = remember(rowKey) {
                                    { itemIndex: Int -> columnRequesterFor(rowKey, itemIndex) }
                                }
                                HomeRowContent(
                                    row = row,
                                    modifier = rowModifier,
                                    firstLibraryFocusRequester = libraryRowFocus,
                                    menuForItemId = menuForItemId,
                                    menuBackdrop = menuBackdrop.value,
                                    onOpenDetail = onOpenDetail,
                                    onOpenLibrary = onOpenLibrary,
                                    onItemFocused = onItemFocused,
                                    restoreFocus = restoreFor(row.key),
                                    // 列记忆：行自己绑"这一帧的几何"（LazyRow 的可见项），页面按列点名。
                                    columnMemory = columnMemoryFor(row.key),
                                    columnRequester = columnRequester,
                                    onItemLongClick = onLongClickItem,
                                    onDismissMenu = onDismissMenu,
                                    onRemoveFromResume = onRemoveFromResume,
                                )
                            }
                        }
                        // 下端余量：最后一行能滚到偏下。
                        Spacer(Modifier.height(edgeInset))
                    }
                }
            }
        }
    }

    toast?.let { text ->
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp)) {
            WbToast(text)
        }
    }

    // 全屏唯一的焦点框：Box 的最后一个子节点 = 画在内容之上，不参与布局，也不吃焦点。
    FocusFrameOverlay()
        }
        }
        // 录制结果 → 菜单可读的 state（只在这一页的组合作用域里流动，不跨页）。
        LaunchedEffect(recordedMenuBackdrop) { menuBackdrop.value = recordedMenuBackdrop }
        // 一行事实：这一页的浮层拿没拿到模糊图（生效=是/否 + 原因）。
        OverlayFrostLog("home", menuBackdrop.value)
    }

    // ---- 取证汇总：一次落地的组合/条目/行/图片请求，打一行（tag=WBEmby）。 ----
    SideEffect {
        if (!traceReported) {
            traceReported = true
            ComposeWorkTrace.stop()
            val composeMs = SystemClock.uptimeMillis() - traceStartMs
            traceComposeMs = composeMs
            Log.i(
                "WBEmby",
                homeTraceLine(
                    items = ComposeWorkTrace.items,
                    rows = ComposeWorkTrace.rows,
                    composeMs = composeMs,
                    dataMs = traceDataMs,
                    images = ComposeWorkTrace.images,
                ),
            )
        }
    }

    // 组合结束 ≠ 第一帧上屏：布局与绘制还在后面。首帧到达时再补一行，把"组合"和"首帧"分开，
    // 排查时能立刻看出大头是在组合还是在测量/绘制。
    LaunchedEffect(Unit) {
        withFrameNanos { }
        val firstFrameMs = SystemClock.uptimeMillis() - traceStartMs
        Log.i(
            "WBEmby",
            "主页首帧取证：组合=" + traceComposeMs + "ms 首帧=" + firstFrameMs +
                "ms 行=" + ComposeWorkTrace.rows +
                " 条目=" + ComposeWorkTrace.items + " 图片请求=" + ComposeWorkTrace.images,
        )
        // 同上，但把"组合之后那 600ms"拆开：布局（放置完成）与绘制上屏各占多少，图片请求落在哪一刻。
        Log.i(
            "WBEmby",
            firstFrameSegmentsLine(
                composeMs = traceComposeMs,
                startMs = traceStartMs,
                layoutAtMs = traceWindow[1],
                firstFrameMs = firstFrameMs,
                images = ComposeWorkTrace.images,
                firstRequestMs = ComposeWorkTrace.firstRequestMs,
                firstShownMs = ComposeWorkTrace.firstShownMs,
            ),
        )
        // 这一帧的归属一句话说清：组合 / 布局 / 绘制上屏 三段谁是最大头，外加"焦点、滚动、测量回调"
        // 各发生了多少次——650ms 那一帧到底该记在谁头上，靠这行判决，不靠猜。
        Log.i(
            "WBEmby",
            homeFrameAttributionLine(
                segments = homeFrameSegments(
                    composeMs = traceComposeMs,
                    startMs = traceStartMs,
                    layoutAtMs = traceWindow[1],
                    firstFrameMs = firstFrameMs,
                ),
                rowMeasures = landing.rowMeasures,
                // per-card 的 onGloballyPositioned 已经删掉：这一项恒为 0。写出来是为了可验证——
                // 日志里若出现非 0，说明有人又把"每卡一个布局回调"挂回去了。
                perCardMeasures = 0,
                focusRequests = landing.focusRequests,
                columnPicks = landing.columnPicks,
                leadRuns = landing.leadRuns,
                scrollPx = landing.scrollPx,
                rowsShown = rowsShown,
                rowsTotal = rowCount,
                items = ComposeWorkTrace.items,
                images = ComposeWorkTrace.images,
            ),
        )
        // 首页快照（C1）：这一次落地的首帧画的是快照还是骨架。命中 = 有一份可用的快照；行 / 条目就是
        // 快照当场画出来的块数与卡片数（走骨架时都是 0，因为骨架不是行、只是占位）。
        Log.i(
            "WBEmby",
            homeSnapshotLine(
                hit = snapshotHit,
                rows = if (snapshotRendered) homeRows.size else 0,
                renderedFromSnapshot = snapshotRendered,
                items = if (snapshotRendered) homeRows.sumOf { it.items.size } else 0,
                diskMs = snapshotDiskMs,
                bytes = snapshotBytes,
            ),
        )
    }

}

/**
 * 首帧分段（一行日志）：**组合 / 布局绘制 / 图片**。
 *
 * 每一段都是量出来的时间差，不是估的；量不到就给 -1 并写明原因，绝不填一个好看的数字：
 *  - 组合：[SideEffect] 落地那一刻（组合跑完、布局还没开始）减窗口起点；
 *  - 布局绘制：[根节点第一次 onGloballyPositioned]（放置完成）减组合结束 = 布局；首帧回调减放置完成
 *    = 绘制+上屏；
 *  - 图片：窗口内构造了几个 ImageRequest，以及"第一次请求"和"第一张真的画上屏"分别落在窗口的第几
 *    毫秒（-1 = 首帧之前都没发生，说明这些图被推到了过渡之后——这正是本轮要的效果）。
 */
private fun firstFrameSegmentsLine(
    composeMs: Long,
    startMs: Long,
    layoutAtMs: Long,
    firstFrameMs: Long,
    images: Int,
    firstRequestMs: Long,
    firstShownMs: Long,
): String {
    val segments = homeFrameSegments(composeMs, startMs, layoutAtMs, firstFrameMs)
    val laidOut = segments.laidOut
    val layoutMs = segments.layoutMs
    val drawMs = segments.drawMs
    return "主页首帧分段：组合=" + composeMs + "ms 布局绘制=" +
        (if (laidOut) layoutMs.toString() + "ms+" + drawMs + "ms(布局+绘制上屏)" else "-1ms(没量到根节点放置)") +
        " 图片=" + images + "个请求(首请求=+" + firstRequestMs + "ms 首张上屏=+" + firstShownMs + "ms)"
}

@Composable
private fun HomeRowContent(
    row: HomeRow,
    modifier: Modifier,
    firstLibraryFocusRequester: FocusRequester,
    menuForItemId: String?,
    /** 这一页录到的模糊图（见 HomeScreen 里的 rememberScreenBackdrop）；null = 降级。 */
    menuBackdrop: ImageBitmap?,
    onOpenDetail: (String, String?) -> Unit,
    onOpenLibrary: (String, String, String?) -> Unit,
    onItemFocused: (Int) -> Unit,
    restoreFocus: RowFocusRestore?,
    columnMemory: ColumnMemory,
    columnRequester: (Int) -> FocusRequester?,
    onItemLongClick: (ItemDto) -> Unit,
    onDismissMenu: () -> Unit,
    onRemoveFromResume: (ItemDto) -> Unit,
) {
    when (row.kind) {
        HomeRowKind.LIBRARIES -> LibraryRow(
            modifier = modifier,
            libraries = row.items,
            onOpen = { onOpenLibrary(it.id, it.name, it.collectionType) },
            firstFocusRequester = firstLibraryFocusRequester,
            onItemFocused = onItemFocused,
            restoreFocus = restoreFocus,
            columnMemory = columnMemory,
            columnRequester = columnRequester,
        )

        HomeRowKind.RESUME -> MediaRow(
            title = row.title,
            items = row.items,
            // 单集要进"剧的详情页"（能选季/集），不是直接进这一集（用户第 10 条）。
            // 进的是剧的详情页，但**是哪一集**也要带过去：详情页据此定季与播放目标。
            onItemClick = { onOpenDetail(detailTargetId(it), detailEpisodeId(it)) },
            wide = true,
            showProgress = true,
            // 长按只开菜单，松手不做任何事。
            onItemLongClick = onItemLongClick,
            menuForItemId = menuForItemId,
            onItemFocused = onItemFocused,
            modifier = modifier,
            restoreFocus = restoreFocus,
            columnMemory = columnMemory,
            columnRequester = columnRequester,
            contextMenu = { item ->
                ResumeContextMenu(
                    label = "从继续观看中移除",
                    onDismiss = onDismissMenu,
                    onConfirm = {
                        onDismissMenu()
                        onRemoveFromResume(item)
                    },
                    // 宿主录到模糊图 → 真毛玻璃气泡；没录到 → 保持不传（降级）。
                    backdrop = menuBackdrop,
                )
            },
        )

        HomeRowKind.LATEST -> MediaRow(
            title = row.title,
            items = row.items,
            onItemClick = { onOpenDetail(it.id, null) },
            onItemFocused = onItemFocused,
            modifier = modifier,
            restoreFocus = restoreFocus,
            columnMemory = columnMemory,
            columnRequester = columnRequester,
        )

        HomeRowKind.LIBRARY_CONTENT -> {
            val library = row.source
            MediaRow(
                title = row.title,
                items = row.items,
                onItemClick = { onOpenDetail(it.id, null) },
                onSeeAll = {
                    if (library != null) {
                        onOpenLibrary(library.id, library.name, library.collectionType)
                    }
                },
                onItemFocused = onItemFocused,
                modifier = modifier,
                restoreFocus = restoreFocus,
                columnMemory = columnMemory,
                columnRequester = columnRequester,
            )
        }
    }
}

/**
 * 这一次"露出"是不是从别的页返回。
 *
 * 常驻层的露出次数从 1 起算（1 = 首次落地：冷启动 / 刚登录，2 起才算返回），所以判据就是 >= 2。
 * 抽成纯函数是因为它是"返回时才等过渡、才抢焦点"的唯一依据：漏一次会让冷启动白等 640ms，
 * 多一次会让每次落地都去抢焦点——两条都在 JVM 单测里钉住（见 HomeLayerTest）。
 */
internal fun isResumedShow(showIndex: Int): Boolean = showIndex > 1

/**
 * 点击某个条目时应该打开哪一页的详情。
 *
 * Episode 有 seriesId 时进"剧"的详情页（详情页里能选季选集，用户第 10 条）；
 * Movie / Series / 其它一律还是自己的 id。
 */
internal fun detailTargetId(item: ItemDto): String {
    val seriesId = item.seriesId
    return if (item.type == "Episode" && !seriesId.isNullOrBlank()) seriesId else item.id
}

/**
 * 进详情页时要一并带过去的那一集（null = 没有"哪一集"这个概念）。
 *
 * 和 [detailTargetId] 是一对：后者决定**进谁的**详情页，前者决定**进的那一集是哪一集**。
 * 「继续观看」里的单集带 seriesId，于是详情页拿到的只有剧 id —— 只知道剧、不知道集，
 * 就只能按默认季猜；S0 特别篇 indexNumber=0 永远排第一，于是点 S1E1 播出来的是 S0E1。
 * 这里把集 id 也传下去，详情页就能按该集的 seasonId 定季、把播放目标定成该集。
 */
internal fun detailEpisodeId(item: ItemDto): String? {
    val seriesId = item.seriesId
    return if (item.type == "Episode" && !seriesId.isNullOrBlank()) item.id else null
}

/**
 * 一次落地期间的计数（只服务取证行，不参与任何布局/焦点决策）。
 *
 * 全是普通 Int / 对象字段而不是 Compose 状态：这些数每变一次都不该引出一次重组，
 * 而它们本来也只被"落地首帧那一行日志"读一次。
 */
private class HomeLandingStats {
    /** requestFocus 实际发出去的次数（一次返回应当 ≤ 1，最多 2）。 */
    var focusRequests: Int = 0

    /** 列记忆接管焦点的次数（换行时重挑列）。 */
    var columnPicks: Int = 0

    /** 纵向落点 effect 的执行次数。 */
    var leadRuns: Int = 0

    /** 纵向落点（bring-into-view 规范算出、真正交给滚动的）像素总量。 */
    var scrollPx: Int = 0

    /** 行级 onGloballyPositioned 回调次数（一行一次，用于换行落点）。 */
    var rowMeasures: Int = 0
}
