package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * libass 渲染 ASS 时的"几何 + 字体"设置。
 *
 * 为什么需要这一组显式取值：mpv 的 `--sub-ass-override` 默认不是 `no`（上游把它调成了
 * `scale`），也就是说 mpv 会**用用户样式覆盖 ASS 自带的样式**——字号取自 `sub-font-size`、
 * 颜色/描边/对齐取自 `sub-color`/`sub-align` 一族，还会再乘一次 `--sub-scale`。表现就是
 * "字幕出来了，但字号/位置/颜色全错、重叠、跑出画面"，文件里的 ASS 排版完全没被尊重。
 *
 * 这里的值都是纯数据（不碰 Android / JNI），所以映射逻辑可以在单元测试里钉死，不需要真机。
 */
internal object AssRenderOptions {

    /** 系统字体目录：libass 在没有 fontconfig 的构建里靠它扫字体。 */
    const val FONTS_DIR = "/system/fonts"

    /** 末位兜底家族：即使一个中文字体文件都没命中，也发一个通用家族名而不是空串。 */
    const val FALLBACK_FAMILY = "sans-serif"

    /**
     * Android 上真实存在的字体文件名 -> 家族名，顺序即优先级：
     * CJK 全量字体（一个文件里带 JP/KR/SC/TC）在前，单语言 SC 在后，老设备的 Droid 兜底字体最后。
     * 家族名是 libass 真正拿去匹配的名字（fontconfig 的 family 或内置 matcher 解析出的 family）。
     */
    val FONT_FILES: List<Pair<String, String>> = listOf(
        "NotoSansCJK-Regular.ttc" to "Noto Sans CJK SC",
        "NotoSansCJKsc-Regular.otf" to "Noto Sans CJK SC",
        "NotoSansSC-Regular.otf" to "Noto Sans SC",
        "NotoSansHans-Regular.otf" to "Noto Sans Hans",
        "DroidSansFallback.ttf" to "Droid Sans Fallback",
    )

    /**
     * 逗号分隔的家族列表，末位固定 [FALLBACK_FAMILY]：前半段是这台设备真有的中文字体，
     * 后半段保证 libass 至少能落到系统默认无衬线字体上（否则中文会回退成西文字体、
     * 字号度量和行高一起错）。
     */
    fun fontFamilies(available: Set<String>): String {
        val families = FONT_FILES
            .filter { available.contains(it.first) }
            .map { it.second }
            .distinct()
        return (families + FALLBACK_FAMILY).joinToString(",")
    }

    /**
     * 屏宽倍率 → `sub-scale` 文本：1080p 恰好 `1.0`（与改动前逐字符一致），4K 是 `2.0`。
     *
     * 两位小数再掐掉末尾的 0：中间档（1360dp = 1.4166x）写 `1.42` 而不是一长串小数，
     * 而 1.0 / 2.0 这类整数档仍然写成 `1.0` / `2.0`（mpv 只认浮点文本，不接受 `.0` 省略）。
     */
    fun formatSubScale(scale: Float): String {
        val text = String.format(Locale.US, "%.2f", scale)
        return if (text.endsWith("0")) text.dropLast(1) else text
    }

    /** 这台设备上命中的中文字体文件名（只用于取证日志）。 */
    fun matchedFontFiles(available: Set<String>): List<String> =
        FONT_FILES.map { it.first }.filter { available.contains(it) }

    /**
     * 交给 mpv 的字幕选项，顺序固定：
     *  - `sub-ass-override=no`：ASS 自带样式说了算（这条就是"样式全错"的直接原因）。
     *  - `sub-ass-vsfilter-aspect-compat=no`：不再按 VSFilter 的 4:3/16:9 兼容规则二次缩放。
     *  - `sub-scale` + `sub-scale-with-window=no`：字幕不跟窗口/用户倍数叠加缩放；`sub-scale`
     *    自己取屏宽倍率（1080p = 1.0 原样，4K = 2.0），字幕才和大屏上已经放大的 UI 同比例。
     *  - `sub-use-margins=yes` + `sub-pos=100`：底部安全区内排版，不跑出画面。
     *  - `sub-visibility=yes`：显式打开（别处把它写成 no 就会整段不显示）。
     *  - `sub-fonts-dir` + `sub-font`：字体来源与中文回退家族列表。
     */
    fun styleOptions(
        fontsDir: String,
        font: String,
        subScale: Float = 1f,
    ): List<Pair<String, String>> = listOf(
        "sub-ass-override" to "no",
        "sub-ass-vsfilter-aspect-compat" to "no",
        "sub-scale" to formatSubScale(subScale),
        "sub-scale-with-window" to "no",
        "sub-use-margins" to "yes",
        "sub-pos" to "100",
        "sub-visibility" to "yes",
        "sub-fonts-dir" to fontsDir,
        "sub-font" to font,
    )
}
