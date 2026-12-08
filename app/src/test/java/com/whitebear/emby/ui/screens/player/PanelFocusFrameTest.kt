package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.braceMatches
import com.whitebear.emby.ui.screens.neutralize
import com.whitebear.emby.ui.screens.overlayParentAllowed
import com.whitebear.emby.ui.screens.overlaySites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 播放器面板（「播放微调」+ 字幕 / 音轨）焦点视觉的结构性回归。
 *
 * 用户原话：「播放页内的播放微调页面也是既有白底又有框，而且框还不是我们现在统一的焦点框，
 * 把白底去掉保留框」。所以这里钉住三件事，全部读真实源码，拦的是"代码被改回去"：
 *
 *  1. 面板里不再有第二套焦点视觉（`wbSoftFocus*`，2dp 外扩环）与白底焦点填充
 *     （`WbSoftSelectedFill` / `WbSoftOnSelected`），行底色恒为白 8%；
 *  2. 焦点框宿主是**面板自己**的：overlay 与面板内容处在同一个 `Box` 里、是该作用域的最后一个
 *     子节点、在 `LocalFocusFrameController` 的 provider 里；播放页本身不挂整页浮层；
 *  3. 上报端量到的矩形**原样上报**，不被夹进宿主范围（"框贴在容器顶边不动"那类 bug 的末梢）；
 *  4. 面板把选中行**带进视口**，而不是每次选中都把它滚到列表顶端（"框贴在面板顶上"的根因）；
 *  5. 行模型（[SheetRow] / [SheetAction]）不带任何"焦点白底"字段 —— 视觉只由那圈框表达。
 *
 * 扫描器直接复用 [com.whitebear.emby.ui.screens.PageLayerOrderTest] 的那一份
 * （`overlaySites` / `overlayParentAllowed`），两边对"浮层挂哪儿"只有一套判据。
 */
class PanelFocusFrameTest {

    // ============================================================ 1. 白底与旧焦点环

    @Test
    fun `sheet rows use the shared glass frame and no white focus fill`() {
        val source = readSource(SHEET)
        assertFalse(
            "面板里不许再有旧的焦点环（wbSoftFocus / wbSoftFocusRing / wbSoftFocusRingOutside）：" +
                foundLines(source) { it.contains("wbSoftFocus") },
            source.contains("wbSoftFocus"),
        )
        for (token in listOf("WbSoftSelectedFill", "WbSoftOnSelected")) {
            assertFalse(
                "面板里不许再用白底焦点填充 $token（行底色恒为白 8%）：" + foundLines(source) { it.contains(token) },
                source.contains(token),
            )
        }
        // 唯一入口 + 恒定底色：两行就是"去掉白底、保留框"的代码形态。
        assertTrue("行的焦点视觉必须走全站唯一的入口 wbFocusableFrame", source.contains("wbFocusableFrame("))
        assertTrue("行的底色必须恒定是白 8%（WbSoftFill）", source.contains(".background(WbSoftFill)"))
        // 框的 key 必须是 remember 出来的稳定对象：每次重组换一个 key 会把目标每一帧重报一次。
        assertTrue("frame key 必须是 remember 的稳定对象", source.contains("val focusKey = remember"))
    }

    @Test
    fun `no sheet background is switched by the cursor`() {
        val fills = backgroundArguments(readSource(SHEET))
        assertTrue("面板里应当至少有一处 background(...)", fills.isNotEmpty())
        for (arg in fills) {
            assertFalse(
                "底色不许跟着光标变（" + arg.trim() + "）：焦点只由那一圈框表达",
                arg.contains("isSelected") || arg.contains("focused") || arg.contains("if ("),
            )
        }
    }

    // ============================================================ 2. 面板局部的框宿主

    @Test
    fun `focus frame overlay is a Box sibling and the last child of the sheet`() {
        val source = readSource(SHEET)
        val sites = overlaySites(source)
        assertEquals("面板应当且只应当有一处 FocusFrameOverlay()", 1, sites.size)
        val site = sites.single()
        assertTrue(
            "浮层挂在 " + site.layoutParent + " 下（作用域 " + site.scope + "）；它必须挂在 Box 下",
            overlayParentAllowed(site.layoutParent),
        )
        assertTrue("浮层必须在 LocalFocusFrameController 的 provider 里", site.insideFocusProvider)
        assertTrue("浮层必须是本作用域的最后一个子节点", site.isLastChild)
        // provider 必须直接是这个 Box 的子节点：面板内容与浮层于是同级叠画（内容在下、框在上）。
        val providerIndex = site.scope.lastIndexOf("CompositionLocalProvider")
        assertTrue("浮层不在 provider 里：作用域 " + site.scope, providerIndex > 0)
        assertEquals(
            "provider 必须直接包在 Box 里（实际 " + site.scope.getOrNull(providerIndex - 1) + "）",
            "Box",
            site.scope[providerIndex - 1],
        )
        // 整文件只有这一个宿主：面板的行和这个浮层因此必然在同一个 Box 作用域里。
        assertEquals("面板只该有一个焦点框宿主", 1, countOf(source, "CompositionLocalProvider("))
    }

    @Test
    fun `player screen never hosts a page wide focus frame`() {
        // 框只能由面板自己画：播放页挂整页浮层 = 框会跟着坐标画到视频画面上。
        assertTrue(
            "播放页不该出现 FocusFrameOverlay()（框是面板局部的）",
            overlaySites(readSource(SCREEN)).isEmpty(),
        )
        assertFalse(
            "播放页不该建立整页的焦点框控制器",
            readSource(SCREEN).contains("rememberFocusFrameController"),
        )
    }

    // ============================================================ 3. 上报值本身不被夹取

    @Test
    fun `reported rect is measured in root coordinates and never clamped`() {
        // 用户反馈的"焦点框贴在页面顶部"排查到最后一层：上报端把矩形夹进宿主范围（coerceIn(0, …)）
        // 会让框永远停在容器顶边、直到目标真的离开那一栏。这里把那一类写法挡在门外。
        val body = bodyAfter(readSource(FRAME), "fun Modifier.wbFocusableFrame(")
        assertTrue("找不到 wbFocusableFrame 的实现（上报端唯一入口）", body.isNotBlank())
        assertFalse(
            "上报矩形不许被夹取（coerce / coerceIn / coerceAtLeast）：" + foundLines(body) { it.contains("coerce") },
            body.contains("coerce"),
        )
        // 矩形只能由两个 localToRoot 角点量出来：mix 位置与布局尺寸就是"框和行对不上"的来源。
        assertEquals("矩形必须由两个 localToRoot 角点量出（topLeft + bottomRight）", 2, countOf(body, "localToRoot"))
        assertTrue("量到的矩形必须原样交给宿主", body.contains("host.report("))
    }

    @Test
    fun `the sheet reveals the selected row instead of pinning it to the top`() {
        // 老写法：每次选中都 animateScrollToItem(selectedRow) —— 把选中行钉在列表顶端，于是"往下选"
        // 变成"框贴在面板顶上不动"，只有滚到列表尽头才恢复（真机 logcat 已复现）。
        // 注释里说明老写法不算代码：扫描前先把注释与字符串抹平，只查真正跑起来的那一份。
        val source = neutralize(readSource(SHEET))
        assertFalse(
            "不许再出现「每次选中都把行滚到顶端」的那一下：" + foundLines(source) { it.contains("animateScrollToItem(selectedRow)") },
            source.contains("animateScrollToItem(selectedRow)"),
        )
        assertTrue("选中行必须走最小位移的贴合判据", source.contains("sheetRevealDelta("))
        for (name in listOf("internal fun sheetRevealDelta(", "internal fun sheetJumpScrollOffset(")) {
            val body = bodyAfter(source, name)
            assertTrue(name + " 找不到", body.isNotBlank())
            assertFalse(
                name + " 里不许夹位置：" + foundLines(body) { it.contains("coerce") },
                body.contains("coerce"),
            )
        }
    }

    // ============================================================ 4. 行模型不带焦点视觉字段

    @Test
    fun `row model carries no focus fill field`() {
        val source = readSource(SHEET)
        val blocks = mapOf(
            "SheetRow" to balancedAfter(source, "private sealed interface SheetRow"),
            "SheetAction" to balancedAfter(source, "internal data class SheetAction"),
        )
        for ((name, block) in blocks) {
            assertTrue(name + " 的声明找不到", block.isNotBlank())
            for (token in FOCUS_VISUAL_FIELDS) {
                assertFalse(
                    name + " 里不该带焦点视觉字段 " + token + "：" + block,
                    Regex("\\b" + token + "\\b", RegexOption.IGNORE_CASE).containsMatchIn(block),
                )
            }
        }
    }
}

// ================================================================ 扫描小工具

private const val SHEET =
    "app/src/main/java/com/whitebear/emby/ui/screens/player/TracksSheet.kt"

private const val SCREEN =
    "app/src/main/java/com/whitebear/emby/ui/screens/player/PlayerScreen.kt"

/** 上报端（`wbFocusableFrame`）与绘制端都在这个文件里。 */
private const val FRAME =
    "app/src/main/java/com/whitebear/emby/ui/components/FocusFrame.kt"

/** `head` 之后第一对花括号里的函数体（参数表里的圆括号不算，注释与字符串已抹平）。 */
internal fun bodyAfter(source: String, head: String): String {
    val text = neutralize(source)
    val start = text.indexOf(head)
    if (start < 0) return ""
    val open = text.indexOf('{', start + head.length)
    if (open < 0) return ""
    val close = braceMatches(text).getOrElse(open) { -1 }
    return if (close >= 0) text.substring(open + 1, close) else ""
}

/** 行模型上不许出现的"焦点视觉"字段名（按标识符整词比对，`String` 里的 ring 不算）。 */
private val FOCUS_VISUAL_FIELDS = listOf("fill", "background", "color", "alpha", "ring", "highlight", "selected")

/** 一次 `background(...)` 调用括号里的实参文本（注释与字符串已抹平）。 */
internal fun backgroundArguments(source: String): List<String> {
    val text = neutralize(source)
    val out = ArrayList<String>()
    var index = text.indexOf("background(")
    while (index >= 0) {
        val open = index + "background".length
        out += parenthesisBody(text, open)
        index = text.indexOf("background(", index + 1)
    }
    return out
}

/** `head` 之后第一对括号 / 大括号里的内容（声明块）。找不到就返回空串。 */
internal fun balancedAfter(source: String, head: String): String {
    val text = neutralize(source)
    val start = text.indexOf(head)
    if (start < 0) return ""
    val paren = text.indexOf('(', start + head.length)
    val brace = text.indexOf('{', start + head.length)
    return when {
        paren >= 0 && (brace < 0 || paren < brace) -> parenthesisBody(text, paren)
        brace >= 0 -> braceBody(text, brace)
        else -> ""
    }
}

private fun parenthesisBody(text: String, openParen: Int): String {
    var depth = 0
    var i = openParen
    while (i < text.length) {
        when (text[i]) {
            '(' -> depth++
            ')' -> {
                depth--
                if (depth == 0) return text.substring(openParen + 1, i)
            }
        }
        i++
    }
    return ""
}

private fun braceBody(text: String, openBrace: Int): String {
    val close = braceMatches(text).getOrElse(openBrace) { -1 }
    return if (close >= 0) text.substring(openBrace + 1, close) else ""
}

private fun countOf(source: String, needle: String): Int {
    val text = neutralize(source)
    var count = 0
    var index = text.indexOf(needle)
    while (index >= 0) {
        count++
        index = text.indexOf(needle, index + needle.length)
    }
    return count
}

/** 把命中的源码行拼成一条断言消息（自查时一眼看到是哪一行）。 */
private fun foundLines(source: String, predicate: (String) -> Boolean): String =
    source.lines().filter(predicate).joinToString(" | ") { it.trim() }

// ================================================================ 读源码

private fun readSource(relativePath: String): String {
    val roots = repositoryRoots()
    assertTrue("找不到仓库根（工作目录=" + File(".").absolutePath + "）", roots.isNotEmpty())
    for (root in roots) {
        val file = File(root, relativePath)
        if (file.isFile) return file.readText()
    }
    throw AssertionError("找不到 " + relativePath + "；候选根=" + roots.joinToString { it.absolutePath })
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
