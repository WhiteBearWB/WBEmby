package com.whitebear.emby.ui.screens.home

import com.whitebear.emby.core.model.ItemDto
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 首页滚动区里一行的种类。 */
internal enum class HomeRowKind {
    /** 首屏第一块：横向库卡行（没有标题文字）。 */
    LIBRARIES,
    RESUME,
    LATEST,
    /** 某个库的内容行（有库名标题 + "查看全部"）。 */
    LIBRARY_CONTENT,
}

/** 行 key：焦点锚点、滚动区里的行身份（`key(row.key)`）都用它。 */
internal const val ROW_KEY_LIBRARIES = "library"
internal const val ROW_KEY_RESUME = "resume"
internal const val ROW_KEY_LATEST = "latest"

internal fun libraryRowKeyOf(libraryId: String): String = "lib:" + libraryId

/**
 * 首页滚动区的**行模型**：一行是什么、有哪些条目、key 叫什么。
 *
 * 行模型把"有哪些行"抽成一个纯函数结果：滚动区按它逐行渲染，焦点锚点 → 行下标也退化成
 * 一次 indexOf，不需要在组合里遍历。数据侧的并发与分批（[splitLibraryFetch]、[mapLimited]）
 * 同样建在它上面。
 *
 * 纯数据、不依赖 Compose 与 Android，格式与顺序由单元测试钉住。
 */
internal data class HomeRow(
    val key: String,
    val kind: HomeRowKind,
    val title: String,
    val items: List<ItemDto>,
    /** LIBRARY_CONTENT 行对应的那个库；其余行为 null。 */
    val source: ItemDto? = null,
)

/**
 * 按首页的展示顺序生成行模型：库卡行 → 继续观看 → 最新添加 → 各库内容行。
 *
 * 空行一律不生成（改前是 `if (resume.isNotEmpty())` 那种逐段判断，这里统一收口）。
 * key 保证唯一：库 id 重复时（服务器偶尔会给出同名同 id 的视图）追加序号，
 * 否则 LazyColumn 会因重复 item key 直接抛异常。
 */
internal fun buildHomeRows(
    libraries: List<ItemDto>,
    resume: List<ItemDto>,
    latest: List<ItemDto>,
    libraryRows: List<Pair<ItemDto, List<ItemDto>>>,
): List<HomeRow> {
    val rows = ArrayList<HomeRow>(3 + libraryRows.size)
    val usedKeys = HashSet<String>(3 + libraryRows.size)

    fun add(row: HomeRow) {
        var key = row.key
        var n = 2
        while (!usedKeys.add(key)) {
            key = row.key + "#" + n
            n++
        }
        rows += if (key == row.key) row else row.copy(key = key)
    }

    if (libraries.isNotEmpty()) {
        add(HomeRow(ROW_KEY_LIBRARIES, HomeRowKind.LIBRARIES, "", libraries))
    }
    if (resume.isNotEmpty()) {
        add(HomeRow(ROW_KEY_RESUME, HomeRowKind.RESUME, "继续观看", resume))
    }
    if (latest.isNotEmpty()) {
        add(HomeRow(ROW_KEY_LATEST, HomeRowKind.LATEST, "最新添加", latest))
    }
    for ((library, items) in libraryRows) {
        if (items.isEmpty()) continue
        add(
            HomeRow(
                key = libraryRowKeyOf(library.id),
                kind = HomeRowKind.LIBRARY_CONTENT,
                title = library.name,
                items = items,
                source = library,
            ),
        )
    }
    return rows
}

/**
 * 媒体库行卡顶距屏幕顶部的**视觉基线**，占屏幕高的比例。
 *
 * 这是**视觉基线，不是滚动余量**：它只回答"首屏第一块（媒体库行）的卡顶应该落在屏幕高度的百分之几"，
 * 用来反算首屏的初始滚动量（[homeInitialScrollPx]）。滚动余量是另一个数字（HomeScreen 里的
 * HOME_EDGE_INSET_RATIO = 18%）：滚到最顶端时仍要留白、末行能滚到偏下。
 *
 * 取值依据：优化前那版（v23）截图里媒体库行卡顶 ≈14% 屏高（1080p/240dpi 下 720dp 屏高 ≈ 150px，
 * 也就是顶栏正下方很近）。用户要的是"优化之前那版媒体库的位置"，不是把这一行居中。
 */
internal const val HOME_LIBRARY_TOP_RATIO = 0.14f

/**
 * 焦点缩放（库卡 / 横版卡 / 海报卡统一 1.05，token = \`WbMotion.FocusScaleUp\`）的**溢出余量不在这里**。
 *
 * 它由行自己的垂直 contentPadding 承担，公式在 ui/components：
 * `libraryRowTopInset` / `libraryRowScaleInset` / `posterRowScaleInset` / `backdropRowScaleInset`
 * （卡高 × (缩放 − 1) / 2 + 2dp 描边 + 6dp 呼吸量，再兜一个下限）。首页只消费
 * `libraryRowTopInset()` 这一个数字去算首屏初始滚动量（见 [homeInitialScrollPx]）。
 *
 * 所以"卡片放大不被行容器裁切"在首页是**已经成立**的，这里不需要再加一层 padding ——
 * 加了反而会把行距和贴边推开（行距 / 滚动参数是冻结项）。余量够不够由
 * `HomeRowFocusScaleTest` 按上面那条公式逐档钉住：谁把缩放调大却没调下限，那个测试先红。
 */

/**
 * 首页首次进入时的初始滚动量（px）。
 *
 * 布局形态是"顶部 18% 屏高的 Spacer + 整页 verticalScroll"：滚动量停在 0 时那一整块留白全看得见，
 * 媒体库行被顶到 ≈30% 屏高，这就是用户说的"媒体库这一行上面留的间隙太大"。把初始滚动量设成
 * "留白 - 想要的视觉位置"，同一块留白就被抵掉一截，卡顶落回 [HOME_LIBRARY_TOP_RATIO]。
 *
 * 三个约束：
 *  - 卡顶的绝对位置 = 顶栏高 + 留白 + 行内上沿 inset - 滚动量，所以顶栏高与行内 inset 都要先减掉，
 *    否则算出来的位置会整体下移一个顶栏；
 *  - 滚动量夹在 [0, edgeInsetPx]：小于 0 说明这块屏幕根本放不到那么高（顶栏 + 行内 inset 已经超过基线，
 *    例如 540dp 高的屏），不夹会滚出内容；大于留白则把媒体库行推出视口上沿、被裁掉；
 *  - 纯函数：密度与屏高由调用方量好传进来，比例由单元测试钉住。
 */
internal fun homeInitialScrollPx(
    topBarPx: Int,
    viewportPx: Int,
    edgeInsetPx: Int,
    libraryRowTopInsetPx: Int,
    topRatio: Float = HOME_LIBRARY_TOP_RATIO,
): Int {
    val screenPx = topBarPx + viewportPx
    val wantedTopPx = screenPx * topRatio
    val raw = topBarPx + edgeInsetPx + libraryRowTopInsetPx - wantedTopPx
    return raw.roundToInt().coerceIn(0, edgeInsetPx)
}

/** 初始滚动量生效后媒体库行卡顶落在屏高的百分之几（四舍五入；分母是"顶栏 + 滚动视口"= 整屏）。 */
internal fun homeLibraryTopPercent(
    offsetPx: Int,
    topBarPx: Int,
    viewportPx: Int,
    edgeInsetPx: Int,
    libraryRowTopInsetPx: Int,
): Int {
    val screenPx = topBarPx + viewportPx
    if (screenPx <= 0) return 0
    val cardTopPx = topBarPx + edgeInsetPx + libraryRowTopInsetPx - offsetPx
    return (cardTopPx * 100f / screenPx).roundToInt()
}

/**
 * 换行时焦点行的**顶边**要停在滚动视口高度的百分之几（ChaiChai 实测：不是居中）。
 *
 * 取值出处：ChaiChai 的 LazyColumn 装了一个自定义 BringIntoViewSpec（du.java:23-30），把焦点行的
 * 顶边钉在 30% 视口高处，而不是把行中心对到视口中心。电视遥控上下换行时，观众的视线本来就落在
 * 视口偏上那一带——顶边钉 30% 意味着"这一行完整可见 + 下面还露出下一行的头"，居中反而把上一行
 * 挤没、下一次换行看不出方向。
 */
internal const val HOME_ROW_LEAD_FRACTION = 0.30f

/**
 * 把一项的顶边送到"视口 30% 那条线"要走的**滚动量**（px）：正 = 往下滚（内容上移），负 = 往回滚。
 *
 * 这是**唯一一份 30% lead 数学**：焦点系统的 BringIntoViewSpec 回调
 * （见 [HomeRowLeadBringIntoViewSpec]）直接拿它的 (offset, size, containerSize) 调它；
 * 纯函数 [homeRowLeadDelta] 只是把"滚动内容坐标"换算成"视口坐标"后再调它——
 * 两套数学各写一遍迟早会走样，真机上就会出现"spec 落在一个位置、纯函数算出另一个"。
 *
 * 参数就是 BringIntoViewSpec 的三个单轴量：offset = 项顶边在视口里的位置，
 * size = 项高，containerSize = 视口高。公式与 ChaiChai 的 du.java:23-30 一字不差：
 *
 *     lead  = 0.30 * containerSize                          （目标落点，视口坐标）
 *     delta = offset - lead                                 （项顶现在在哪 - 它该在哪）
 *
 * 三条退化，必须一条都不少（少一条就是真机上的一处跳动）：
 *  - 项高 > 视口剩下的 70%（containerSize - lead < size）：钉 30% 会把项尾顶出视口下沿，
 *    退化成"刚好完整显示"——lead 收到 containerSize - size（ChaiChai 的同一句夹取）；
 *  - 项比视口还高：怎么钉都露不全（凑近了看就是每帧目标都在变），对齐项顶；
 *  - 视口高度还没量到（0 / 负）：返回 0，一个像素都不滚。
 *
 * 边界（首行 / 末行）不在这里夹：滚动容器自己的可滚范围会夹住它，
 * 纯函数只回答"要滚多少"。
 */
internal fun homeRowLeadScrollDistance(
    offset: Float,
    size: Float,
    containerSize: Float,
    leadFraction: Float = HOME_ROW_LEAD_FRACTION,
): Float {
    if (containerSize <= 0f) return 0f
    // 项比视口还高：钉哪儿都露不全，对齐项顶（和详情页 verticalRevealDelta 的同一档处理）。
    if (size >= containerSize) return offset
    var lead = leadFraction * containerSize
    // 项高超过"视口剩下的那截"：钉 30% 会把项尾挤出下沿，退化成刚好完整显示。
    if (containerSize - lead < size) lead = containerSize - size
    return offset - lead
}

/**
 * 换行时把焦点行送到"顶边落在视口 30% 处"要走的**滚动量**（px）：正 = 往下滚（内容上移），负 = 往回滚。
 *
 * 公式 = [homeRowLeadScrollDistance]（30% lead 的唯一实现），这里只负责把"滚动内容坐标"
 * （rowTop / viewportOffset）换算成它要的"视口坐标"：
 *
 *     delta = homeRowLeadScrollDistance(rowTop - viewportOffset, rowHeight, viewportHeight)
 *
 * 也正因为是同一份实现，纯函数和 spec 在真机上不会给出两个不同的落点。
 */
internal fun homeRowLeadDelta(
    rowTop: Float,
    rowHeight: Float,
    viewportOffset: Float,
    viewportHeight: Float,
    leadFraction: Float = HOME_ROW_LEAD_FRACTION,
): Float = homeRowLeadScrollDistance(
    offset = rowTop - viewportOffset,
    size = rowHeight,
    containerSize = viewportHeight,
    leadFraction = leadFraction,
)

/** 一行纵向落点日志：段=1 表示这次换行只有一段动画（旧实现是"系统挪一小段 + 再补一段"）。 */
internal fun homeVerticalLeadLine(row: String, distancePx: Float, elapsedMs: Long): String =
    "纵向落点：row=" + row + " delta=" + distancePx + "px " + elapsedMs + "ms 段=1"

/**
 * 间隔超过它就当作"新的一次换行"：一帧约 16ms，100ms 足够跨过一整段 spring（约 320ms 里每帧都会问）。
 */
internal const val WB_LEAD_LOG_GAP_MS = 100L

/**
 * 纵向落点日志的判据：**一次换行只打一行，同一行不重复打**。
 *
 * BringIntoViewSpec 在一段滚动里会被问很多次（动画每帧都要重新算一次落点），照着打就是刷屏。
 * 所以只有"新的一段"（距上次询问超过 [WB_LEAD_LOG_GAP_MS]）才可能打，而且这一段的行 key 与
 * 上一次打过的那一行相同时直接跳过——同一行（同一个落点）永远只有一行日志。
 */
internal class HomeRowLeadLog {
    private var lastAskedMs = -1L
    private var lastRow: String? = null

    fun shouldLog(row: String, nowMs: Long): Boolean {
        val newBurst = lastAskedMs < 0L || nowMs - lastAskedMs > WB_LEAD_LOG_GAP_MS
        lastAskedMs = nowMs
        if (!newBurst) return false
        if (row == lastRow) return false
        lastRow = row
        return true
    }
}

/**
 * 取证行（冷启动首屏一次）：初始滚动量是多少、顶部留白多大、媒体库行最终落在屏高百分之几。
 *
 * 三个数字都是量出来的 px，不是估的；比例由 [homeLibraryTopPercent] 从同一批 px 反算，
 * 所以"日志里的百分比"和"屏幕上看到的位置"永远一致。后面几个字段只用于下次调参时对照。
 * 格式由单元测试钉住。
 */
internal fun homeInitialScrollLine(
    offsetPx: Int,
    topBarPx: Int,
    viewportPx: Int,
    edgeInsetPx: Int,
    libraryRowTopInsetPx: Int,
): String = "首页初始滚动：offset=" + offsetPx + "px（顶部留白=" + edgeInsetPx + "px，媒体库行顶≈" +
    homeLibraryTopPercent(offsetPx, topBarPx, viewportPx, edgeInsetPx, libraryRowTopInsetPx) + "%屏高）" +
    " 屏高=" + (topBarPx + viewportPx) + "px 顶栏=" + topBarPx + "px 行内上沿=" + libraryRowTopInsetPx + "px"

/**
 * 取证行（logcat tag=WBEmby，一次 pop 落地打一行）。
 *
 * 字段含义：条目 = 这次落地组合出来的卡片数；行 = 组合出来的行数；组合 = HomeScreen 组合耗时；
 * 数据 = 本次落地里构建行模型 / 写状态的耗时（命中缓存时不重建，就是 0）；图片请求 = 新建的
 * ImageRequest 数量。格式由单元测试钉住，换个人改格式就会红。
 */
internal fun homeTraceLine(items: Int, rows: Int, composeMs: Long, dataMs: Long, images: Int): String =
    "主页重组取证：条目=" + items + " 行=" + rows + " 组合=" + composeMs + "ms 数据=" + dataMs +
        "ms 图片请求=" + images

/**
 * 一次首页刷新里"库内容行"的并发度。
 *
 * 真机取证（v24）：12 个库**串行**请求，首屏行重建 6860ms——12 次 RTT 一个接一个排队，而每次回包
 * 都要在主线程做一次 JSON 反序列化 + 一次状态写入（= 整页重组 + 重新测量）。
 *
 * 取 4 是两头都顾的折中：12 个库从 12 个 RTT 压到 3 个 RTT，同时在飞的连接最多 4 条——32 位电视
 * 盒子上 OkHttp 连接池够用，服务器也不会被一屏首页打出限流。
 */
internal const val HOME_ROW_FETCH_CONCURRENCY = 4

/**
 * 首屏**只预取**这么多库行，其余等过渡结束 / 用户往下滚再取。
 *
 * 这个数不是布局约束（行的顺序、空行过滤由 [buildHomeRows] 决定），只是"第一批请求发几个"：
 * 电视一屏大致放得下 2~3 个内容行，取 3 让首屏不会出现"画得出来但还没请求"的空白行，
 * 同时把首批请求量从 12 压到 3。
 */
internal const val HOME_FIRST_SCREEN_LIBRARY_ROWS = 3

/**
 * 把库列表切成"首屏要的"与"其余的"两段，保持原有顺序。
 *
 * [firstScreen] 越界时按列表长度收口（库不足 3 个就全在首批，"其余"为空），所以调用方不需要
 * 自己判空；切分只做一次 subList → toList，不复制列表元素本身。
 */
internal fun splitLibraryFetch(
    libraries: List<ItemDto>,
    firstScreen: Int = HOME_FIRST_SCREEN_LIBRARY_ROWS,
): Pair<List<ItemDto>, List<ItemDto>> {
    val split = firstScreen.coerceIn(0, libraries.size)
    return libraries.subList(0, split).toList() to libraries.subList(split, libraries.size).toList()
}

/**
 * 限流并发 map：同时最多有 [concurrency] 个 [block] 在飞，结果**按输入顺序**返回。
 *
 * 为什么不是 items.map { async { … } }：那样 12 个库会一起冲出去，在 32 位盒子上同时开 12 条连接，
 * 服务器侧限流、客户端侧内存都吃亏。为什么不是串行：12 次 RTT 就是首屏那次 6860ms 的来源。
 *
 * 每个请求都在自己的协程里，彼此独立：一个失败（[block] 自己 catch）不会连带取消同批的兄弟；
 * 真正的取消（effect 被丢弃）仍然会正常往上抛。
 */
internal suspend fun <T, R> mapLimited(
    items: List<T>,
    concurrency: Int = HOME_ROW_FETCH_CONCURRENCY,
    block: suspend (T) -> R,
): List<R> {
    if (items.isEmpty()) return emptyList()
    val gate = Semaphore(concurrency.coerceAtLeast(1))
    val slots = arrayOfNulls<Any?>(items.size)
    // 必须先等所有子协程收工再读 slots：coroutineScope 的返回**就是**"全部结清"，所以列表在
    // scoped 块**外面**构造——写在里面会在子协程还没被调度时就取到一排 null。
    coroutineScope {
        items.forEachIndexed { index, item ->
            launch { gate.withPermit { slots[index] = block(item) } }
        }
    }
    @Suppress("UNCHECKED_CAST")
    return List(items.size) { slots[it] as R }
}

/**
 * 取证行（冷启动首屏）：一行同时回答"跑在哪条线程 / 并发几路 / 两段各花了多久"。
 *
 * - 线程：worker→main，前者是请求与解析真正所在的线程，后者是写状态的那条；
 * - 并发：[HOME_ROW_FETCH_CONCURRENCY]；
 * - 首屏行重建：首批（[HOME_FIRST_SCREEN_LIBRARY_ROWS] 个库）的墙钟耗时；
 * - 其余行：第二批（等过渡结束 / 用户滚动后）的墙钟耗时，没有第二批就是 0。
 *
 * 格式由单元测试钉住。
 */
internal fun homeDataTraceLine(
    thread: String,
    concurrency: Int,
    firstScreenMs: Long,
    restMs: Long,
    libraries: Int,
    rows: Int,
): String = "主页数据取证（线程=" + thread + " 并发=" + concurrency + " 首屏行重建=" + firstScreenMs +
    "ms 其余行=" + restMs + "ms 库=" + libraries + " 行=" + rows + "）"

/**
 * 取证行（首页快照，冷启动一次）：这一次落地的首帧画的到底是快照还是骨架。
 *
 * 字段含义：
 *  - 命中 / 未命中：这次落地有没有一份可用的快照（进程内上一轮留下的，或盘上上一次进程写的）；
 *  - 行：快照画出来的行数（走骨架时是 0——骨架不是行，只是占位）；
 *  - 渲染：快照 | 骨架，就是首帧真实看到的那个；
 *  - 条目：快照里画出来的卡片数（"行=…"给的是块数，这一项给的是体量）；
 *  - 读盘：读盘 + 解码吃了多少毫秒（-1 = 这次根本没读盘，例如从别的页返回、或者没有目录）；
 *  - 体积：盘上快照的字节数（0 = 没有文件）。
 *
 * 格式由单元测试钉住。
 */
internal fun homeSnapshotLine(
    hit: Boolean,
    rows: Int,
    renderedFromSnapshot: Boolean,
    items: Int,
    diskMs: Long,
    bytes: Int,
): String = "首页快照：" + (if (hit) "命中" else "未命中") +
    " 行=" + rows +
    " 渲染=" + (if (renderedFromSnapshot) "快照" else "骨架") +
    " 条目=" + items +
    " 读盘=" + diskMs + "ms" +
    " 体积=" + bytes + "B"

/**
 * 取证行（带缓存的返回 / 后台刷新）：同样的字段口径，只是没有"两段"——刷新是一次并发算齐的，
 * 所以只有 [rebuildMs] 与"这一帧到底写没写状态"（[rewritten]）。
 */
internal fun homeRefreshTraceLine(
    thread: String,
    concurrency: Int,
    rebuildMs: Long,
    writeMs: Long,
    libraries: Int,
    rows: Int,
    rewritten: Boolean,
): String = "主页数据取证（线程=" + thread + " 并发=" + concurrency + " 行重建=" + rebuildMs +
    "ms 写状态=" + writeMs + "ms 库=" + libraries + " 行=" + rows +
    (if (rewritten) " 已重写" else " 内容未变，不重写") + "）"

/**
 * 落地那一帧先组合几行。
 *
 * 一屏大致放得下 3 个内容行（库卡行 + 继续观看 + 最新添加 已经是 3 行），取 4 让"首屏看得见的
 * 那一块"在第一帧就齐；其余行由 [HOME_MATERIALIZE_ROWS_PER_FRAME] 逐帧补上。
 */
internal const val HOME_MATERIALIZE_FIRST_ROWS = 4

/**
 * 落地之后每帧补几行。
 *
 * 为什么不是"一帧组完"：首页是 `Column + verticalScroll`，**所有行都在组合里**（这正是方向键
 * 能走到屏外那几行的前提）。返回首页时 NavHost 把这一页从头组合一遍：15 行 × 每行约 6 张卡
 * ≈ 90 张卡全落在同一帧，那一帧就是用户看到的"停 650ms 然后瞬间到位"。
 *
 * 逐帧补行的代价只是"屏外那几行晚几帧出现"——它们本来就在视口外，用户看不见；而方向键从首屏
 * 走到第 5 行需要 4 次按键，远慢于补行完成（1 行/帧 ⇒ 11 帧 ≈ 180ms）。
 */
internal const val HOME_MATERIALIZE_ROWS_PER_FRAME = 1

/**
 * 这一帧要组合到第几行（材料化窗口的上界）。
 *
 * 三条约束，缺一条就会出可见问题：
 *  - 首批至少 [firstRows] 行：首屏那块必须第一帧就齐，不能一行行往下"长"；
 *  - **焦点锚点那一行必须在首批里**（[anchorRow] ≥ 0 时抬到它）：锚点行不在组合里，返回首页
 *    的 requestFocus 就没有挂载点，"接回离开前那张卡"直接失效；
 *  - 不长过总行数：行因刷新减少时窗口立刻收口，绝不多画。
 *
 * 纯函数，边界由单元测试钉住。
 */
internal fun materializedRowCount(
    totalRows: Int,
    grownRows: Int,
    anchorRow: Int,
    firstRows: Int = HOME_MATERIALIZE_FIRST_ROWS,
): Int {
    if (totalRows <= 0) return 0
    val first = if (anchorRow >= 0) maxOf(firstRows, anchorRow + 1) else firstRows
    return maxOf(grownRows, minOf(first, totalRows)).coerceIn(0, totalRows)
}

/**
 * 取证行（**每一次**纵向落点 effect 执行都打一行）。
 *
 * 为什么要数"第几次"：返回首页时 focusedRowKey 会被"系统焦点恢复 + 接回锚点 + 列记忆挑列"
 * 各写一次，effect 若跟着连跑几次，每次都可能带一次 40 帧的"等系统滚动演完"+一次补滚——
 * 这就是"一次返回顺带滚好几下"的来源。次数打在日志里，是"有没有连跑"的直接证据。
 */
internal fun homeLeadTraceLine(
    run: Int,
    rowKey: String,
    phase: String,
): String = "首页纵向落点：第" + run + "次 row=" + rowKey + " " + phase

/**
 * 落地首帧的**分段归属**：这一帧的毫秒数到底花在组合、布局、还是绘制上屏。
 *
 * 输入与 [homeFrameSegments] 同一套口径（都是量出来的时刻相减，量不到就给 -1 并写明），
 * 所以"日志里的归属"和"日志里的毫秒"永远对得上。字段含义：
 *  - 行级 / 每卡：这一帧的测量回调数。per-card 的 onGloballyPositioned 已经删掉，恒为 0；
 *    行级的仍然保留（一行一次，算换行落点用），两者之比就是"per-card 开销还在不在"的证据；
 *  - requestFocus / 挑列 / 纵向落点 / 滚动：焦点与滚动这两段在这一帧里各发生了多少次、滚了多少 px。
 *
 * 格式由单元测试钉住。
 */
internal fun homeFrameAttributionLine(
    segments: HomeFrameSegments,
    rowMeasures: Int,
    perCardMeasures: Int,
    focusRequests: Int,
    columnPicks: Int,
    leadRuns: Int,
    scrollPx: Int,
    rowsShown: Int,
    rowsTotal: Int,
    items: Int,
    images: Int,
): String = "主页帧归属：" +
    "组合=" + segments.composeMs + "ms 布局=" + segments.layoutMs + "ms 绘制上屏=" + segments.drawMs +
    "ms → 归属=" + segments.owner +
    " | 焦点 requestFocus=" + focusRequests + "次 挑列=" + columnPicks + "次 纵向落点=" + leadRuns +
    "次 滚动=" + scrollPx + "px" +
    " | 测量回调 行级=" + rowMeasures + "次 每卡=" + perCardMeasures + "次" +
    " | 行=" + rowsShown + "/" + rowsTotal + " 条目=" + items + " 图片请求=" + images

/**
 * 一次落地首帧的三个分段（组合 / 布局 / 绘制上屏）与"最大那段是谁"。
 *
 * 三个时刻：
 *  - 窗口起点 = 组合开始；
 *  - 组合结束 = [SideEffect] 落地那一刻；
 *  - 布局结束 = 根节点第一次 onGloballyPositioned（放置完成）；
 *  - 首帧 = 第一个 withFrameNanos 回调。
 *
 * 量不到布局锚点时，布局/绘制给 -1（不编数字），归属只看组合。
 */
internal data class HomeFrameSegments(
    val composeMs: Long,
    val layoutMs: Long,
    val drawMs: Long,
    val laidOut: Boolean,
) {
    /** 归属：三段里最大的那段；布局/绘制还没量到时只说组合。 */
    val owner: String
        get() {
            if (!laidOut) return "组合"
            val layout = layoutMs.coerceAtLeast(0L)
            val draw = drawMs.coerceAtLeast(0L)
            return when {
                composeMs >= layout && composeMs >= draw -> "组合"
                layout >= draw -> "布局"
                else -> "绘制上屏"
            }
        }
}

/** 由四个时刻算出 [HomeFrameSegments]（口径见类注释）。 */
internal fun homeFrameSegments(
    composeMs: Long,
    startMs: Long,
    layoutAtMs: Long,
    firstFrameMs: Long,
): HomeFrameSegments {
    val laidOut = layoutAtMs > 0L
    if (!laidOut) return HomeFrameSegments(composeMs, -1L, -1L, false)
    val layoutMs = (layoutAtMs - startMs - composeMs).coerceAtLeast(0L)
    val drawMs = (firstFrameMs - (layoutAtMs - startMs)).coerceAtLeast(0L)
    return HomeFrameSegments(composeMs, layoutMs, drawMs, true)
}

/** 材料化完成（整页行数都进组合了）：拆成了几帧、花了多久。 */
internal fun homeMaterializeLine(
    rows: Int,
    frames: Int,
    elapsedMs: Long,
    firstRows: Int,
): String = "首页逐帧组行：行=" + rows + " 首帧行=" + firstRows + " 补齐=" + frames +
    "帧 耗时=" + elapsedMs + "ms"

/**
 * 取证行（一次返回打一行）：这一次返回到底发了几次 requestFocus、花了多久、有没有落下。
 *
 * 合同是"一次返回一次 requestFocus"：`次数=1 落下=是` 是唯一正常的样子；
 * `次数=2` 说明第一次发的时候目标卡还没进组合（挂载点迟到一帧）；
 * `落下=否` 说明锚点行这次没画出来，已经放弃接管焦点（交给用户自己移动）。
 *
 * 格式由单元测试钉住。
 */
internal fun homeFocusTraceLine(
    attempts: Int,
    landed: Boolean,
    costMs: Long,
    target: String,
): String = "首页落焦：requestFocus=" + attempts + "次 耗时=" + costMs + "ms 落下=" +
    (if (landed) "是" else "否") + " 目标=" + target

/**
 * 取证行（换行时挑列打一行）：按哪个中心 X 挑、挑中哪一张、和系统几何就近挑的那张差多远。
 *
 * `挑中=否` 是允许的结果（目标卡恰好不在组合里）：这时焦点留在系统挑的那张上，
 * 页面**不会重试**——重试多帧就是"返回后焦点自己乱跳"的来源。
 *
 * 格式由单元测试钉住。
 */
internal fun homeColumnPickLine(
    rowKey: String,
    anchorX: Float,
    targetX: Float?,
    target: Int,
    greedy: Int,
    picked: Boolean,
): String = "首页列记忆：row=" + rowKey +
    " 锚点X=" + anchorX.toInt() + "px" +
    " 挑中=" + target +
    " 中心X=" + (targetX?.toInt()?.toString() ?: "-") + "px" +
    " 系统挑=" + greedy +
    " 结果=" + (if (picked) "已落焦" else "放弃(目标卡不在组合里)")
