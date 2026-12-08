package com.whitebear.emby.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 页面层级（谁画在谁之上）的结构性回归。
 *
 * 起因：真机上「收藏」页出现过一次"整页只剩一片模糊、卡片看不见、只剩一个空的焦点框"。
 * 根因不是背景盖住了内容，而是**浮层放错了容器**：[FocusFrameOverlay] 是
 * `Canvas(Modifier.fillMaxSize())`，被写成了内容 `Column` 的最后一个子节点 ——
 * 于是 `Column` 先把剩余高度整个量给它，权重 `1f` 的内容区只能拿到 0 高度（一个卡片都不画，
 * 整页透出全局模糊背景），同时 Canvas 的坐标原点被顶栏整体下移（框画在没有卡片的空处）。
 *
 * 这里把"绘制层级"抽成一层显式模型 + 一个源码扫描器，钉住四件事：
 *  1. 整页顺序必须是 背景 → 内容 → 焦点框（背景在最下、浮层在最上）；
 *  2. 浮层只能挂在 `Box` 下（与内容同级叠画），不能挂在 `Column` / `Row` 下（会参与测量）；
 *  3. 浮层必须在 `LocalFocusFrameController` 的 provider 里，且是本作用域的最后一个子节点；
 *  4. 页面不许用 `graphicsLayer { alpha }` 给整棵内容树压 alpha（内容整体透明）。
 *
 * 扫描器读的是真实源码文件，所以它拦的是"代码被改回去"，而不是一条手写的常量。
 */

// ================================================================ 纯函数：层级模型

/** 一页的绘制层，自下而上。 */
enum class PageLayer { BACKGROUND, CONTENT, OVERLAY }

/**
 * 参与审查的页面 + 它们的源码路径（相对仓库根）。
 *
 * 服务器 / 连接 / 登录三页是后来才补上宿主模板的：早先整页没有 provider + overlay，每张卡只能走
 * 单卡退化路径自己画框 —— 框画在列表项里，会被列表视口裁掉一圈，观感和全站的玻璃框对不上。
 *
 * [com.whitebear.emby.ui.screens.servers.ServerDetailPanel] 是服务器页上的浮层（不是路由目的地），
 * 宿主跟着它所在的那一页走，所以它单独不在这个列表里。
 */
enum class WbPage(val id: String, val sourcePath: String) {
    FAVORITES(
        "favorites",
        "app/src/main/java/com/whitebear/emby/ui/screens/favorites/FavoritesScreen.kt",
    ),
    LIBRARY(
        "library",
        "app/src/main/java/com/whitebear/emby/ui/screens/library/LibraryScreen.kt",
    ),
    SEARCH(
        "search",
        "app/src/main/java/com/whitebear/emby/ui/screens/search/SearchScreen.kt",
    ),
    PERSON(
        "person",
        "app/src/main/java/com/whitebear/emby/ui/screens/person/PersonScreen.kt",
    ),
    SERVER_PICKER(
        "servers",
        "app/src/main/java/com/whitebear/emby/ui/screens/servers/ServerPickerScreen.kt",
    ),
    CONNECT(
        "connect",
        "app/src/main/java/com/whitebear/emby/ui/screens/onboarding/ConnectScreen.kt",
    ),
    LOGIN(
        "login",
        "app/src/main/java/com/whitebear/emby/ui/screens/onboarding/LoginScreen.kt",
    ),
}

/** 会参与测量的布局容器：浮层挂在它们下面就会被量进那一列/那一行。 */
private val LayoutScopeNames = setOf(
    "Box",
    "Column",
    "Row",
    "BoxWithConstraints",
    "LazyColumn",
    "LazyRow",
    "LazyVerticalGrid",
    "LazyHorizontalGrid",
)

/** 页面自己那一层里的模糊/暗角底衬调用：出现即说明这一页自己声明了一个 BACKGROUND 层。 */
private val PageBackdropCalls = listOf(
    "rememberScreenBackdrop(",
    "backdropSnapshot(",
    ".wbAura(",
)

private const val OVERLAY_CALL = "FocusFrameOverlay"

/**
 * 只在焦点 / 选中时出现的**纯白面**，以及它的近黑字：任何一页都不许有。
 *
 * 白面 + 那圈「白 96% → 白 12%」的玻璃边叠在一起，就是用户说的「半黑半白的框」：白面上的
 * 那一段边看不见、背光面的那一段又看得见，一圈框只亮一半。所以焦点面统一是
 * 「常态 8% 白底（[com.whitebear.emby.ui.components.wbSoftSurface]）+ 玻璃焦点框」，白面一个不留。
 */
private val WhiteFaceTokens = listOf(
    "WbSoftSelectedFill",
    "WbSoftOnSelected",
)

/** 旧焦点环：贴边 2dp 环 / 外扩 3dp 环 / 「缩放 + 贴边环」那个组合。全站只剩 FocusFrame 那一圈玻璃边。 */
private val LegacyFocusRingCalls = listOf(
    "wbSoftFocusRing(",
    "wbSoftFocusRingOutside(",
    "wbSoftFocus(",
    "wbSoftBorder(",
)

/** 一次 `FocusFrameOverlay()` 调用的位置信息（源码扫描的产物）。 */
data class OverlaySite(
    /** 外层容器链，自外向内；最后一个就是它所在的那个 `{ ... }` 作用域的头部（函数名 / 容器名）。 */
    val scope: List<String>,
    /** 调用点到"它所在作用域结束"之间的源码（注释与字符串已抹平）。 */
    val trailing: String,
) {
    /** 最内层的**布局**容器：这才是决定它参不参与测量的那个。 */
    val layoutParent: String? get() = scope.lastOrNull { it in LayoutScopeNames }

    /** 它是不是本作用域的最后一个子节点（后面除了收尾括号什么都没有）。 */
    val isLastChild: Boolean get() = trailing.isBlank()

    /** 它是在 `LocalFocusFrameController` 的 provider 里吗。 */
    val insideFocusProvider: Boolean get() = scope.contains("CompositionLocalProvider")
}

/**
 * 纯函数：浮层允许挂的父容器。
 *
 * 只有 `Box` 是"叠画"语义（子节点各自铺满、后画的在上）；`Column` / `Row` 会把子节点量进
 * 自己的主轴 —— `fillMaxSize` 的 Canvas 于是抢走了本该归权重内容的全部高度。
 */
fun overlayParentAllowed(layoutParent: String?): Boolean = layoutParent == "Box"

/**
 * 纯函数：一页自己的层栈（自下而上）。
 *
 * [hasLocalBackground] = 这一页自己画了背景层（模糊 / 暗角底衬）；
 * [hasOverlay] = 这一页挂了共享焦点框。
 * 背景永远在最下、内容居中、浮层永远在最上 —— 顺序由本函数定，不由调用点定。
 */
fun pageLayerOrder(hasLocalBackground: Boolean, hasOverlay: Boolean): List<PageLayer> = buildList {
    if (hasLocalBackground) add(PageLayer.BACKGROUND)
    add(PageLayer.CONTENT)
    if (hasOverlay) add(PageLayer.OVERLAY)
}

/**
 * 纯函数：层栈是否合法。
 *
 *  - 必须有 CONTENT；
 *  - 不许出现重复层；
 *  - BACKGROUND 若存在必须在最下（第 0 位）——画在内容之后就是"背景盖住内容"；
 *  - OVERLAY 若存在必须在最上（最后一位）——画在内容之前等于被内容盖住。
 */
fun isValidLayerOrder(layers: List<PageLayer>): Boolean {
    if (layers.isEmpty()) return false
    if (layers.toSet().size != layers.size) return false
    if (PageLayer.CONTENT !in layers) return false
    val background = layers.indexOf(PageLayer.BACKGROUND)
    if (background >= 0 && background != 0) return false
    val overlay = layers.indexOf(PageLayer.OVERLAY)
    return overlay < 0 || overlay == layers.lastIndex
}

/**
 * 纯函数：源码里有没有"给整层压 alpha"的 `graphicsLayer { alpha = ... }`。
 *
 * 整层 alpha 会把内容树包进离屏层：《[PageLayer.CONTENT] 整体变透明》就是它最坏的样子
 * （焦点缩放变量被误用到 alpha 上时正是这个症状）。颜色上的 `copy(alpha = ...)` 不算。
 */
fun usesLayerAlpha(source: String): Boolean {
    val text = neutralize(source)
    val blocks = braceMatches(text)
    var index = text.indexOf("graphicsLayer")
    while (index >= 0) {
        val open = text.indexOf('{', index)
        if (open in 0 until blocks.size && open - index < 200 && blocks[open] > open) {
            val close = blocks[open]
            if (text.substring(open, close).contains("alpha")) return true
            index = text.indexOf("graphicsLayer", close)
        } else {
            index = text.indexOf("graphicsLayer", index + 1)
        }
    }
    return false
}

/** 纯函数：这一页自己声明了背景层吗（模糊 / 暗角底衬）。 */
fun pageDrawsOwnBackground(source: String): Boolean {
    val text = neutralize(source)
    return PageBackdropCalls.any { text.contains(it) }
}

// ================================================================ 扫描器：从源码里取出浮层的位置

/** 扫描源码里的 `FocusFrameOverlay()` 调用点（跳过 import 与 `foo.FocusFrameOverlay` 这类成员调用）。 */
fun overlaySites(source: String): List<OverlaySite> {
    val text = neutralize(source)
    val blocks = braceMatches(text)
    val stack = ArrayList<Int>()
    val sites = ArrayList<OverlaySite>()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '{') {
            stack.add(i)
            i++
        } else if (c == '}') {
            if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            i++
        } else if (isOverlayCall(text, i)) {
            val open = stack.lastOrNull()
            val callEnd = callEndAfter(text, i + OVERLAY_CALL.length)
            val close = if (open == null) -1 else blocks[open]
            sites += OverlaySite(
                scope = stack.map { headBefore(text, it) },
                trailing = if (close >= 0) text.substring(callEnd, close) else "",
            )
            i = callEnd
        } else {
            i++
        }
    }
    return sites
}

/** 注释与字符串内容抹成空格（长度与换行不变），这样大括号计数不会被打字面量里的括号带跑。 */
internal fun neutralize(source: String): String {
    val out = source.toCharArray()
    val n = source.length
    var i = 0
    while (i < n) {
        when {
            source[i] == '/' && i + 1 < n && source[i + 1] == '/' -> {
                while (i < n && source[i] != '\n') { out[i] = ' '; i++ }
            }

            source[i] == '/' && i + 1 < n && source[i + 1] == '*' -> {
                while (i < n && !(source[i] == '*' && i + 1 < n && source[i + 1] == '/')) {
                    if (source[i] != '\n') out[i] = ' '
                    i++
                }
                repeat(2) { if (i < n) { out[i] = ' '; i++ } }
            }

            source[i] == '"' -> {
                val raw = source.startsWith("\"\"\"", i)
                val delimiter = if (raw) "\"\"\"" else "\""
                i += delimiter.length
                while (i < n) {
                    if (source.startsWith(delimiter, i)) { i += delimiter.length; break }
                    if (!raw && source[i] == '\\') { out[i] = ' '; i++ }
                    if (i < n && source[i] != '\n') out[i] = ' '
                    i++
                }
            }

            source[i] == '\'' -> {
                i++
                while (i < n && source[i] != '\'') {
                    if (source[i] != '\n') out[i] = ' '
                    i++
                }
                i++
            }

            else -> i++
        }
    }
    return String(out)
}

/** `{` 下标 → 与之配对的 `}` 下标。 */
internal fun braceMatches(text: String): IntArray {
    val matches = IntArray(text.length) { -1 }
    val stack = ArrayList<Int>()
    for (i in text.indices) {
        when (text[i]) {
            '{' -> stack.add(i)
            '}' -> if (stack.isNotEmpty()) {
                val open = stack.removeAt(stack.size - 1)
                matches[open] = i
            }
        }
    }
    return matches
}

/** `{` 前面那个名字：`Column(...) {` → `Column`，`when` 之类没有括号的照样取到关键字。 */
private fun headBefore(text: String, openBrace: Int): String {
    var j = openBrace - 1
    while (j >= 0 && text[j].isWhitespace()) j--
    if (j >= 0 && text[j] == ')') {
        var depth = 0
        while (j >= 0) {
            if (text[j] == ')') depth++
            if (text[j] == '(') {
                depth--
                if (depth == 0) break
            }
            j--
        }
        j--
        while (j >= 0 && text[j].isWhitespace()) j--
    }
    val end = j + 1
    while (j >= 0 && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '.')) j--
    return text.substring(j + 1, end)
}

/** `FocusFrameOverlay` 在这里是不是一次真正的调用：后面（跳过空白）紧跟 `(`。 */
private fun isOverlayCall(text: String, index: Int): Boolean {
    if (!text.startsWith(OVERLAY_CALL, index)) return false
    if (prefixedByIdentifier(text, index)) return false
    var j = index + OVERLAY_CALL.length
    while (j < text.length && text[j].isWhitespace()) j++
    return j < text.length && text[j] == '('
}

/** 从名字末尾跳到这次调用的右括号之后（`FocusFrameOverlay()` → 完整吃进 `)`）。 */
private fun callEndAfter(text: String, from: Int): Int {
    var j = from
    while (j < text.length && text[j].isWhitespace()) j++
    if (j >= text.length || text[j] != '(') return j
    var depth = 0
    while (j < text.length) {
        if (text[j] == '(') depth++
        if (text[j] == ')') {
            depth--
            if (depth == 0) return j + 1
        }
        j++
    }
    return text.length
}

private fun prefixedByIdentifier(text: String, index: Int): Boolean {
    var j = index - 1
    while (j >= 0 && text[j].isWhitespace()) j--
    return j >= 0 && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '.')
}

// ================================================================ 断言

class PageLayerOrderTest {

    @Test
    fun `pages draw background then content then focus frame`() {
        // 每一页自己都只有「内容 + 浮层」两层：新加的页面自动落进断言，不用再改一张手写的表。
        val expected = WbPage.entries.associateWith { listOf(PageLayer.CONTENT, PageLayer.OVERLAY) }
        for (page in WbPage.entries) {
            val source = readSource(page)
            // 这些页面自己都不画背景层：背景由 AppNav 的全站模糊底衬（NavHost 的兄弟节点）负责，
            // 它是整棵树的第一个子节点 = 画在所有内容之下。
            assertFalse("${page.id} 不该自己画背景层（它依赖 AppNav 的全站底衬）", pageDrawsOwnBackground(source))
            val own = pageLayerOrder(
                hasLocalBackground = pageDrawsOwnBackground(source),
                hasOverlay = overlaySites(source).isNotEmpty(),
            )
            assertEquals("${page.id} 页面自己的层栈", expected.getValue(page), own)
            // 叠上全站背景之后，整页顺序必须是 背景 → 内容 → 浮层。
            val whole = listOf(PageLayer.BACKGROUND) + own
            assertEquals(listOf(PageLayer.BACKGROUND, PageLayer.CONTENT, PageLayer.OVERLAY), whole)
            assertTrue("${page.id} 的整页层序不合法：$whole", isValidLayerOrder(whole))
        }
    }

    @Test
    fun `focus frame overlay is a Box sibling and the last child`() {
        for (page in WbPage.entries) {
            val sites = overlaySites(readSource(page))
            assertEquals("${page.id} 应当且只应当有一处 FocusFrameOverlay()", 1, sites.size)
            val site = sites.single()
            assertTrue(
                "${page.id}: 浮层挂在 ${site.layoutParent} 下（作用域 $site.scope）；" +
                    "它必须挂在 Box 下，否则 fillMaxSize 的 Canvas 会把权重内容挤成 0 高度",
                overlayParentAllowed(site.layoutParent),
            )
            assertTrue("${page.id}: 浮层必须在 LocalFocusFrameController 的 provider 里", site.insideFocusProvider)
            assertTrue("${page.id}: 浮层必须是本作用域的最后一个子节点", site.isLastChild)
        }
    }

    @Test
    fun `pages never wrap their content in a graphics layer alpha`() {
        for (page in WbPage.entries) {
            assertFalse("${page.id} 用 graphicsLayer 给整层压了 alpha", usesLayerAlpha(readSource(page)))
        }
    }

    @Test
    fun `pages never paint a white focus face or the legacy focus ring`() {
        for (page in WbPage.entries) {
            val text = neutralize(readSource(page))
            for (token in WhiteFaceTokens) {
                assertFalse(
                    "${page.id} 还在用 $token：焦点面必须是「常态 8% 白底 + 玻璃焦点框」——" +
                        "白面会和那一圈大白到透明的玻璃边叠成「半黑半白的框」",
                    text.contains(token),
                )
            }
            for (call in LegacyFocusRingCalls) {
                assertFalse(
                    "${page.id} 还在画旧焦点环 $call（全站只有 FocusFrame 那一圈玻璃边）",
                    text.contains(call),
                )
            }
        }
    }

    @Test
    fun `regression - overlay inside the content Column collapses the weighted content`() {
        // 修复前的写法（收藏页 / 搜索页就是这样）：浮层写在内容 Column 里当最后一个子节点。
        val buggy = """
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalFocusFrameController provides rememberFocusFrameController()) {
                    Column(Modifier.fillMaxSize()) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) { }
                        FocusFrameOverlay()
                    }
                }
            }
        """.trimIndent()
        val site = overlaySites(buggy).single()
        assertEquals("Column", site.layoutParent)
        assertFalse(overlayParentAllowed(site.layoutParent))
        // 它在 Column 里确实是"最后一个子节点" —— 最后一个子节点必须在外层 Box 里才算对。
        assertTrue(site.isLastChild)
        assertTrue(site.insideFocusProvider)
    }

    @Test
    fun `layer order rules`() {
        assertTrue(isValidLayerOrder(listOf(PageLayer.BACKGROUND, PageLayer.CONTENT, PageLayer.OVERLAY)))
        // 页面不画背景层时，全局背景在它下面：两层的模型照样合法。
        assertTrue(isValidLayerOrder(listOf(PageLayer.CONTENT, PageLayer.OVERLAY)))
        assertTrue(isValidLayerOrder(listOf(PageLayer.CONTENT)))
        // 背景画在内容之后 = 背景盖住内容（"整页被模糊区域覆盖"）。
        assertFalse(isValidLayerOrder(listOf(PageLayer.CONTENT, PageLayer.BACKGROUND)))
        assertFalse(isValidLayerOrder(listOf(PageLayer.CONTENT, PageLayer.OVERLAY, PageLayer.BACKGROUND)))
        // 浮层画在内容之前 = 被内容盖住。
        assertFalse(isValidLayerOrder(listOf(PageLayer.BACKGROUND, PageLayer.OVERLAY, PageLayer.CONTENT)))
        // 重复层 / 没有内容层都不合法。
        assertFalse(isValidLayerOrder(listOf(PageLayer.CONTENT, PageLayer.CONTENT)))
        assertFalse(isValidLayerOrder(listOf(PageLayer.BACKGROUND, PageLayer.OVERLAY)))
        assertFalse(isValidLayerOrder(emptyList()))
    }

    @Test
    fun `focus frame call sites are found through comments and strings`() {
        // 注释里的调用不算；成员调用（X.FocusFrameOverlay）与 import 也不算。
        val source = """
            // FocusFrameOverlay()
            val text = "FocusFrameOverlay()"
            import com.whitebear.emby.ui.components.FocusFrameOverlay
            Box {
                someHost.FocusFrameOverlay()
                FocusFrameOverlay()
            }
        """.trimIndent()
        val sites = overlaySites(source)
        assertEquals(1, sites.size)
        assertEquals("Box", sites.single().layoutParent)
    }

    @Test
    fun `layer alpha is detected only inside graphicsLayer blocks`() {
        assertTrue(usesLayerAlpha("Box(Modifier.graphicsLayer { alpha = 0.4f }) { }"))
        assertFalse(usesLayerAlpha("Box(Modifier.graphicsLayer { scaleX = 1.1f }) { }"))
        assertFalse(usesLayerAlpha("Text(color = WbColor.TextSecondary.copy(alpha = 0.7f))"))
    }
}

// ================================================================ 读源码

private fun readSource(page: WbPage): String {
    val roots = repositoryRoots()
    assertTrue("找不到仓库根（工作目录=${File(".").absolutePath}）", roots.isNotEmpty())
    for (root in roots) {
        val file = File(root, page.sourcePath)
        if (file.isFile) return file.readText()
    }
    throw AssertionError(
        "找不到 ${page.sourcePath}；候选根=" + roots.joinToString { it.absolutePath },
    )
}

/** 单元测试的工作目录可能是模块目录（app/），也可能是仓库根 —— 往上找 `app/src/main/java`。 */
private fun repositoryRoots(): List<File> {
    val starts = linkedSetOf(File(".").absoluteFile, File(System.getProperty("user.dir") ?: ".").absoluteFile)
    val roots = LinkedHashSet<File>()
    for (start in starts) {
        var dir: File? = start
        var depth = 0
        while (dir != null && depth < 8) {
            if (File(dir, "app/src/main/java").isDirectory) roots.add(dir)
            dir = dir.parentFile
            depth++
        }
    }
    return roots.toList()
}
