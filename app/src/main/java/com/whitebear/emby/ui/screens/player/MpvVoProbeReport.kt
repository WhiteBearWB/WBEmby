package com.whitebear.emby.ui.screens.player

/**
 * 「内置 MPV 为什么出不了画面」那两行（纯逻辑，可进 JVM 单测）。
 *
 * 现场（1.0.6 真机，TCL MT5879）：诊断面板只留下一句 `切换原因=mpvVideoSupported=false（版本戳=
 * 2:?tcl_mt5879_cn，内置 MPV 出不了画面）`。**这句话是结论，不是原因**：没有任何一行说清是哪个 VO 方案
 * 挂的、挂在哪一步。所以本轮只做取证增强 —— 不换默认引擎、不自动降级、不猜参数，只让"为什么出不了画面"
 * 在下一份日志里可见。
 *
 * 两行，各一个出口：
 *  - 汇总（起播失败时，一次性）：`mpv VO 探测：plan=gpu 结果=失败(原因=…) plan=gpu-next …`
 *  - 环境（每场一次）：`mpv 环境：surface=已就绪 vo=gpu hwdec=mediacodec 屏幕=1920x1080@60
 *    设备=tcl_mt5879_cn` —— 同一个 VO 方案在不同 Surface/HDR/尺寸下可以是两种结果，缺了这一行，
 *    下一轮的结论就只能靠猜。
 */
internal object MpvVoProbeReport {

    const val SUMMARY_PREFIX = "mpv VO 探测："

    const val ENV_PREFIX = "mpv 环境："

    /** 原因取首条有效行后再截这么多字：一行日志塞得下，grep 也还看得出是哪一层（vo/gpu、hwdec）。 */
    const val CAUSE_CHARS = 80

    const val RESULT_FAILED = "失败"
    const val RESULT_OK = "成功"
    const val RESULT_NOT_TRIED = "未试"

    /** 失败但既没有 mpv 错误行、也没有上层给的原因（例如重建内核失败）。 */
    const val NO_CAUSE = "无有效行"

    const val UNKNOWN_DEVICE = "未知"

    /** 一条方案的结果。 */
    internal data class Entry(val planId: String, val result: String, val cause: String? = null)

    /**
     * 首条有效行：去掉空行/纯空白之后，第一条含字母或数字的行。
     *
     * mpv 的日志是"前缀: 正文"形态，起播窗口里还夹着成片的空行和进度噪声；`"有效"` 的口径写死在这里，
     * 免得下一轮有人按别的口径挑出另一行，把结论又搞乱。
     */
    fun firstValidLine(lines: List<String>): String? = lines
        .asSequence()
        .map { it.trim() }
        .firstOrNull { line -> line.isNotEmpty() && line.any { it.isLetterOrDigit() } }

    /** 原因文本：首条有效行 → 空白压成单个空格 → 截 [CAUSE_CHARS]；都没有 → [NO_CAUSE]。 */
    fun cause(raw: String?, maxChars: Int = CAUSE_CHARS): String {
        val text = firstValidLine(raw.orEmpty().split('\n', '\r')) ?: return NO_CAUSE
        val flat = text.replace(Regex("[\r\n\t]+"), " ").replace(Regex(" {2,}"), " ").trim()
        if (flat.isEmpty()) return NO_CAUSE
        return if (flat.length <= maxChars) flat else flat.substring(0, maxChars)
    }

    /** 一条方案那一段：`plan=<id> 结果=<失败|成功|未试>(原因=<…>)`，失败才带原因。 */
    fun segment(entry: Entry): String {
        val head = "plan=" + entry.planId + " 结果=" + entry.result
        return if (entry.result == RESULT_FAILED) head + "(原因=" + cause(entry.cause) + ")" else head
    }

    /** 汇总行：按探测顺序拼接，方案顺序就是探测顺序（**不重排**，那是下一轮的判据）。 */
    fun line(entries: List<Entry>): String =
        SUMMARY_PREFIX + (if (entries.isEmpty()) "无方案" else entries.joinToString(" ") { segment(it) })

    /** 屏幕：`1920x1080@60`；刷新率读不到时 `@?`（不写 0，0 会被读成"屏幕 0Hz"）。 */
    fun screenText(width: Int, height: Int, refreshHz: Float?): String {
        val hz = refreshHz?.takeIf { it.isFinite() && it > 0f }
        val hzText = when {
            hz == null -> "?"
            // 60 / 59.94 这类：差不到 0.05 就写整数，否则留一位小数。
            kotlin.math.abs(hz - kotlin.math.round(hz)) < 0.05f -> kotlin.math.round(hz).toInt().toString()
            else -> String.format(java.util.Locale.US, "%.1f", hz)
        }
        return width.coerceAtLeast(0).toString() + "x" + height.coerceAtLeast(0) + "@" + hzText
    }

    /**
     * 设备型号：小写 + 空格转下划线（`TCL MT5879 CN` → `tcl_mt5879_cn`）。
     *
     * 归一的意义是**能 grep**：同一个型号在戳里、在这行里、在用户贴的截图里必须长得一样。
     */
    fun deviceText(model: String?): String {
        val text = model?.trim().orEmpty()
        if (text.isEmpty()) return UNKNOWN_DEVICE
        return text.lowercase(java.util.Locale.US)
            .replace(Regex("[\\s\\-]+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .ifEmpty { UNKNOWN_DEVICE }
    }

    /** 环境行：surface → vo → hwdec → 屏幕 → 设备（顺序固定，grep 与阅读都按它）。 */
    fun envLine(surface: String?, vo: String?, hwdec: String?, screen: String, device: String): String =
        ENV_PREFIX +
            "surface=" + value(surface) +
            " vo=" + value(vo) +
            " hwdec=" + value(hwdec) +
            " 屏幕=" + screen +
            " 设备=" + device

    private fun value(text: String?): String = text?.trim()?.takeIf { it.isNotEmpty() } ?: "无"
}
