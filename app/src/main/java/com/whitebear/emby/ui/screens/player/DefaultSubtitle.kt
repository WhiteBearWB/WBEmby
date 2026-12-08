package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto

/**
 * 一条字幕轨在"默认该选哪条"这道判定里用得上的**全部**输入。
 *
 * 单独抽出来（而不是直接吃 [MediaStreamDto]）的理由是：判定本身要能在纯 JVM 单测里钉住，
 * 而"forced 从哪儿认"这种脏活留在 [subtitleChoiceOf] 一处。
 *
 * [isDefault] 只是把 Emby 的 IsDefault 原样带进判定边界（字段与解析都保留），**它不参与默认
 * 选择** —— 服务器这一位表达的是"这一集压制时的选择"，不是观众的偏好。要不要用到它由
 * [DefaultSubtitle] 一处说了算，现在是"不用"。
 *
 * [external]（外挂 .srt/.ass，或服务器给了 DeliveryUrl）同样**不参与**判定：ChaiChai 的
 * `nt3.f()` 把外挂与内嵌一起放进同一张候选表，排序只看语言档与原始顺序，两支没有权重差。
 * 字段保留是为了让这条结论能被单测钉住、也让日志能说清"这条是外挂还是内嵌"。
 */
internal data class SubtitleChoice(
    val position: Int,
    val language: String?,
    val title: String?,
    val forced: Boolean,
    val isDefault: Boolean,
    val external: Boolean = false,
)

/**
 * 用户手动选过、并被记忆下来的那个答案 —— 判定最上面的一级。它有两种形态，缺一不可：
 * 某一条轨（[Track]），或者用户自己把字幕关掉了（[Off]）。少了 [Off] 这一支，"记忆"就只能
 * 表达"选哪条"，用户关掉字幕这件事会在下一次进播放页时被自动判定重新打开。
 */
internal sealed interface SubtitleMemory {
    /** 用户关掉了字幕：自动判定不许再把它打开。 */
    data object Off : SubtitleMemory

    /** 用户选中的那条轨，[position] 与面板/轨道列表同一套下标。 */
    data class Track(val position: Int) : SubtitleMemory
}

/**
 * 进播放页时默认选哪条字幕 —— 纯函数，四个输入、一个输出（轨下标或 [OFF]），不碰任何 Android 状态。
 *
 * 改动的起点是现象：多字幕轨片源一进播放页字幕是「关闭」。原因是 ExoPlayer 的
 * DefaultTrackSelector 只有在轨道带 DEFAULT 位（或命中首选语言）时才会选中一条，而"Emby 默认轨"
 * 那个旗标只落在其中某一条上。所以"默认选谁"必须由我们自己算一次，不能再交给引擎的默认行为。
 *
 * 口径照 **ChaiChai** 的默认语言优先级表（反编译核实过的那一版）：
 * 简体中文 1 → 简体双语 2 → 中文 3 → 中文双语 4 → 繁体 5 → 繁体双语 6 → 英/日/韩 7 → 其它 8；
 * 格式（ASS/SRT/PGS）优先级全 1（`SubtitleFormatPriorityType` 的默认值，distinct 恒为 1 →
 * `hasFormatPriority()==false` → 不参与排序）；forced **不参与排序**，它只在 ChaiChai 的
 * "引擎轨 ↔ API 流"配对打分里 +20（`nt3.java:869-871`），排序比较器 `zk0` 只比
 * 语言优先级 → 格式优先级 → 原始下标。选择顺序因此是
 * **记忆 → 语言优先级 → 原始顺序**，"关闭字幕"那一项被排除在自动选择之外。
 *
 * 优先级（顺序即优先级，越靠上越强）：
 *  1. [remembered]：用户手动选过并记忆的选择 —— **最高**，任何自动判定都不覆盖它，连记忆为
 *     [SubtitleMemory.Off]（用户自己关掉字幕）也一样；记忆里的下标越界时（换了片源、轨道变少）
 *     当没记过，回到自动判定；
 *  2. 「字幕默认开启」被关掉 或 片源没有字幕轨 → [OFF]；
 *  3. 语言优先级：简中 → 简中双语 → 中文 → 中文双语 → 繁体 → 繁体双语 → 英/日/韩 → 其它
 *     （档位见 [tierOf]；双语见 [isBilingual]，简繁见 [scriptOf]）；
 *  4. **同一语言档内**：按列表里的原始顺序（不是 [SubtitleChoice.position] 的值）。
 *     forced / isDefault / 外挂内嵌都不再是档内次序（对照表见 [tierOf] 与 DefaultSubtitleTest）；
 *  5. 没有任何中文/英日韩时，全体落进"其它"档 → 取第一条，**不**落回「关闭字幕」。
 *
 * 这里**没有**"服务器 IsDefault 优先"这一级（上一轮加过，已删）：ChaiChai 的口径里没有这一位，
 * 而且第 4 条已经把"同档内谁先谁后"定成了 forced + 原始顺序，再塞一个 IsDefault 进去只会让
 * "同语言的两条轨谁该默认"变得不可预测。字段与解析都还在（[SubtitleChoice.isDefault]），
 * 要恢复只需要在 [pick] 里加一级。
 *
 * 返回 [OFF] 只有三种情形：用户记忆里就是「关闭字幕」、设置里关掉了「字幕默认开启」
 * （[subtitlesEnabled] = false）、或者片源根本没有字幕轨。
 */
internal object DefaultSubtitle {

    /** 「关闭字幕」在这套坐标里的取值，与 [TrackMemoryCodec] 的 -1 同一个口径。 */
    const val OFF = -1

    /** ChaiChai 语言优先级表的档位，数值越小越优先。 */
    private const val TIER_SIMPLIFIED = 1
    private const val TIER_SIMPLIFIED_BILINGUAL = 2
    private const val TIER_CHINESE = 3
    private const val TIER_CHINESE_BILINGUAL = 4
    private const val TIER_TRADITIONAL = 5
    private const val TIER_TRADITIONAL_BILINGUAL = 6
    private const val TIER_EN_JA_KO = 7
    private const val TIER_OTHER = 8

    /** ISO 639-2/3 与 Emby 的繁简写法 → ISO 639-1。只列会真出现的那几个，认不出来的原样保留。 */
    private val BASE_CODES = mapOf(
        "chi" to "zh", "zho" to "zh", "cmn" to "zh", "yue" to "zh", "chs" to "zh", "cht" to "zh",
        "eng" to "en", "jpn" to "ja", "kor" to "ko",
        "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de",
        "spa" to "es", "rus" to "ru", "ita" to "it", "por" to "pt", "tha" to "th", "vie" to "vi",
    )

    /** 这三档语言之外的一律"其它"。 */
    private val EN_JA_KO = setOf("en", "ja", "ko")

    /** Emby 有时把没标的轨写成这些值：当"不知道"，让标题兜底。 */
    private val UNKNOWN_CODES = setOf("und", "unknown", "mul", "zxx", "mis")

    /** 区域码/三字码里的简体写法（含 BCP-47 的 script 子标签）。 */
    private val SIMPLIFIED_CODES = setOf("chs", "zh-cn", "zh-sg", "zh-my", "zh-hans")

    /** 区域码/三字码里的繁体写法。 */
    private val TRADITIONAL_CODES = setOf("cht", "zh-tw", "zh-hk", "zh-mo", "zh-hant")

    /** 标题里的简体标记（"简"/"简体"/"简体中文" 都命中）。 */
    private val SIMPLIFIED_MARKERS = listOf("简", "simplified", "chs")

    /** 标题里的繁体标记（"繁"/"繁体"/"繁體中文" 都命中）。 */
    private val TRADITIONAL_MARKERS = listOf("繁", "traditional", "cht")

    /** 标题里出现这些字样就是"中文轨"（语言码缺失时兜底）。 */
    private val CHINESE_MARKERS = listOf(
        "中文", "中字", "中英", "中日", "中韩", "中韓", "国语", "國語", "普通话", "汉语", "漢語",
        "chinese",
    )

    /** 标题里的"另一种语言"整词写法。 */
    private val FOREIGN_MARKERS = listOf(
        "英文", "英语", "英語", "english",
        "日文", "日语", "日語", "日本語", "japanese",
        "韩文", "韩语", "韓文", "韓語", "korean",
    )

    /** 标题里的"另一种语言"单字写法 —— "中英" / "简日" 这种双语标题只给一个字。 */
    private val FOREIGN_CHARS = listOf("英", "日", "韩", "韓")

    /** 标题里直接写着"双语"的，也算双语轨。 */
    private val BILINGUAL_MARKERS = listOf("双语", "雙語", "bilingual")

    /** 标题里出现这些字样就是 forced 轨（[MediaStreamDto] 没有 IsForced 这一位）。 */
    private val FORCED_MARKERS = listOf("forced", "强制")

    fun pick(
        candidates: List<SubtitleChoice>,
        subtitlesEnabled: Boolean = true,
        remembered: SubtitleMemory? = null,
    ): Int {
        // 1. 用户说了算：记忆里是「关闭」就关着，任何自动判定都不许把它打开。
        if (remembered is SubtitleMemory.Off) return OFF
        // 2. 只有这两种情况会真的没有字幕：设置关掉了，或者片源没有字幕轨。
        if (!subtitlesEnabled || candidates.isEmpty()) return OFF
        // 记忆里的下标越界（换了片源/轨道少了）：作废，回到自动判定。
        if (remembered is SubtitleMemory.Track && candidates.any { it.position == remembered.position }) {
            return remembered.position
        }
        // 3/4/5. 语言档 → 原始顺序。forced 不在排序里（ChaiChai 只把它当配对打分 +20，不当偏好），
        // 外挂/内嵌同权，IsDefault 不参与。没有任何中文/英日韩时全体都在"其它"档，
        // 于是这一行等价于"取第一条" —— 有字幕轨就不该落回「关闭字幕」。
        return candidates
            .withIndex()
            .minWithOrNull(
                compareBy<IndexedValue<SubtitleChoice>>(
                    { tierOf(it.value) },
                    { it.index },
                ),
            )
            ?.value
            ?.position
            ?: OFF
    }

    /**
     * 这条轨落在 ChaiChai 优先级表的哪一档。
     *
     * 中文那一半先看"简体/繁体/没写"，再叠"是否双语"：原档 1、简中双语 2、中文 3、
     * 中文双语 4、繁体 5、繁体双语 6；英/日/韩一整档 7；其余 8。
     */
    fun tierOf(choice: SubtitleChoice): Int {
        if (isChineseChoice(choice)) {
            val bilingual = isBilingual(choice)
            return when (scriptOf(choice)) {
                Script.Simplified -> if (bilingual) TIER_SIMPLIFIED_BILINGUAL else TIER_SIMPLIFIED
                Script.Traditional -> if (bilingual) TIER_TRADITIONAL_BILINGUAL else TIER_TRADITIONAL
                Script.Generic, Script.None -> if (bilingual) TIER_CHINESE_BILINGUAL else TIER_CHINESE
            }
        }
        return if (baseOf(choice) in EN_JA_KO) TIER_EN_JA_KO else TIER_OTHER
    }

    /** 语言码归一：小写、下划线当连字符、取连字符之前那一段、再折成 ISO 639-1。 */
    fun baseCode(language: String?): String {
        val code = normalizedCode(language)
        if (code.isEmpty()) return ""
        val head = code.substringBefore('-')
        return BASE_CODES[head] ?: head
    }

    fun isChinese(language: String?): Boolean = baseCode(language) == "zh"

    /**
     * 这条轨的中文身份：语言码认得出中文，或者标题里的简繁/中文标记认得出中文。
     * Emby 把没标语言的轨留成 null / "und" 时，标题是唯一的线索。
     */
    fun isChineseChoice(choice: SubtitleChoice): Boolean =
        isChinese(choice.language) ||
            scriptOf(choice) != Script.None ||
            containsAny(titleText(choice.title), CHINESE_MARKERS)

    /**
     * 双语判定：同时含中文与另一种语言名（"中英" / "简体&英文" / "简体中文-English"），
     * 或者标题直接写着"双语"。中文那一侧交给 [isChineseChoice]（语言码也算一份），
     * 另一侧看整词（英文 / English）与单字（英 / 日 / 韩）。
     */
    fun isBilingual(choice: SubtitleChoice): Boolean {
        val text = titleText(choice.title) + " " + choice.language.orEmpty().lowercase()
        if (containsAny(text, BILINGUAL_MARKERS)) return true
        if (!isChineseChoice(choice)) return false
        return containsAny(text, FOREIGN_MARKERS) || containsAny(text, FOREIGN_CHARS)
    }

    /** 简繁判定：标题优先（标题最贴片源原话），标题没说才看语言码的区域码。 */
    fun scriptOf(choice: SubtitleChoice): Script {
        val title = titleText(choice.title)
        return when {
            containsAny(title, SIMPLIFIED_MARKERS) -> Script.Simplified
            containsAny(title, TRADITIONAL_MARKERS) -> Script.Traditional
            else -> scriptOfCode(choice.language)
        }
    }

    /** Emby 的 forced 只能从标题认（服务端把 Forced 塞进 DisplayTitle）。认不出来就当完整字幕。 */
    fun isForced(displayTitle: String?): Boolean =
        containsAny(titleText(displayTitle), FORCED_MARKERS)

    private fun scriptOfCode(language: String?): Script {
        val code = normalizedCode(language)
        if (code.isEmpty() || !isChinese(code)) return Script.None
        return when {
            SIMPLIFIED_CODES.any { code == it || code.startsWith("$it-") } -> Script.Simplified
            TRADITIONAL_CODES.any { code == it || code.startsWith("$it-") } -> Script.Traditional
            else -> Script.Generic
        }
    }

    /** 语言基线：语言码优先，认不出来（空 / und）才用标题里的语言名兜底。 */
    private fun baseOf(choice: SubtitleChoice): String {
        val code = baseCode(choice.language)
        if (code.isNotEmpty() && code !in UNKNOWN_CODES) return code
        return languageOfTitle(choice.title)
    }

    /** 标题里的语言名 → ISO 639-1。中文先判（"中英" 也含英字，但它是中文轨）。 */
    private fun languageOfTitle(title: String?): String {
        val text = titleText(title)
        if (text.isEmpty()) return ""
        if (containsAny(text, CHINESE_MARKERS) ||
            containsAny(text, SIMPLIFIED_MARKERS) ||
            containsAny(text, TRADITIONAL_MARKERS)
        ) {
            return "zh"
        }
        return when {
            containsAny(text, listOf("英文", "英语", "英語", "english")) -> "en"
            containsAny(text, listOf("日文", "日语", "日語", "日本語", "japanese")) -> "ja"
            containsAny(text, listOf("韩文", "韩语", "韓文", "韓語", "korean")) -> "ko"
            else -> ""
        }
    }

    /** 小写 + 去首尾空白，语言码与标题共用同一个归一。 */
    private fun normalizedCode(language: String?): String =
        language?.trim()?.lowercase()?.replace('_', '-') ?: ""

    private fun titleText(title: String?): String = title?.lowercase().orEmpty()

    private fun containsAny(text: String, markers: List<String>): Boolean =
        text.isNotEmpty() && markers.any { text.contains(it) }

    /** 中文的书写体系：简中 / 繁中 / 没写 / 不是中文。 */
    enum class Script { Simplified, Traditional, Generic, None }
}

/**
 * 进播放器时字幕的**初始期望**：详情页显示的选择 > 轨道记忆 > 自动判定（[pick] 留 null）。
 *
 * 抽成一个纯函数 + 一个类型，是因为"详情页选了字幕、进播放器却是关闭"的成因正是**两个输入被混成
 * 一个 null**：旧代码用 `subtitleStreamIndex == null && subtitlePosition == null` 同时表示
 * "用户要关闭字幕"和"详情页没有这条记忆"。现在 ([detailChoiceKnown], [detailChoiceOff]) 是两个
 * 独立的布尔，混不起来，也能在 JVM 单测里逐条钉住（见 SubtitleCandidatesTest）。
 *
 * @param pick  采用的面板位置（与 [DefaultSubtitle.pick] 同一坐标）；null 且 [off]=false 表示
 *              这一场没有显式期望，交给自动判定。
 * @param off   这一场**明确不要字幕**（详情页选了「关闭字幕」，或记忆里就是关闭）。
 */
internal data class InitialSubtitleExpectation(val pick: Int?, val off: Boolean)

internal fun initialSubtitleExpectationOf(
    detailChoiceKnown: Boolean,
    detailChoiceOff: Boolean,
    detailChoicePosition: Int?,
    memory: TrackPick?,
): InitialSubtitleExpectation {
    // ① 详情页显示的选择压过一切 —— 抽屉显示第 k 条，播放就用第 k 条。
    if (detailChoiceKnown) {
        val position = detailChoicePosition?.takeIf { it >= 0 }
        return if (detailChoiceOff || position == null) {
            InitialSubtitleExpectation(pick = null, off = true)
        } else {
            InitialSubtitleExpectation(pick = position, off = false)
        }
    }
    // ② 没有详情页期望时看轨道记忆（用户在播放器面板里手动选过的那一次）。
    if (memory != null) {
        if (memory.subtitlesOff) return InitialSubtitleExpectation(pick = null, off = true)
        memory.subtitle.takeIf { it >= 0 }?.let { return InitialSubtitleExpectation(pick = it, off = false) }
    }
    // ③ 都没有：什么都不定，交给 [DefaultSubtitle] 的中文优先判定。
    return InitialSubtitleExpectation(pick = null, off = false)
}

/** 日志行（需求钉死的形状）：`字幕初始期望：来源=detail 位置=… 轨道=…`。 */
internal fun subtitleInitialExpectationLog(
    detailKnown: Boolean,
    detailPosition: Int?,
    detailStreamIndex: Int?,
    expectation: InitialSubtitleExpectation,
): String = "字幕初始期望：来源=detail 位置=" + (detailPosition?.toString() ?: "无") +
    " 轨道=" + (detailStreamIndex?.toString() ?: "关闭") +
    " 详情页已定=" + (if (detailKnown) 1 else 0) +
    " 采用=" + (expectation.pick?.toString() ?: "关闭")

/** [MediaStreamDto] → 判定输入。位置就是它在 resolved.subtitleStreams 里的下标（与面板同坐标）。 */
internal fun subtitleChoiceOf(stream: MediaStreamDto, position: Int): SubtitleChoice = SubtitleChoice(
    position = position,
    language = stream.language,
    title = stream.displayTitle,
    forced = DefaultSubtitle.isForced(stream.displayTitle),
    isDefault = stream.isDefault,
    // 外挂 = 服务器标了 IsExternal，或者给了可下载的 DeliveryUrl（与 [subtitlePickOf] 同一个口径）。
    external = stream.isExternal || !stream.deliveryUrl.isNullOrBlank(),
)

internal fun subtitleChoices(streams: List<MediaStreamDto>): List<SubtitleChoice> =
    streams.mapIndexed { index, stream -> subtitleChoiceOf(stream, index) }
