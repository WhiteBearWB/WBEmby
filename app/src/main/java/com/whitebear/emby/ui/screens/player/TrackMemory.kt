package com.whitebear.emby.ui.screens.player

/**
 * A2：一条条目上用户选过的**字幕**与**音轨**。
 *
 * 两条轨都由用户在面板里手动选过一次就记住：面板里「字幕」「音轨」两段并列（见 [TracksSheet]），
 * 记忆回答的是"上次看的字幕是哪条 / 有没有关掉 / 音轨听的是哪条"。
 *
 * 音轨这一位**只是覆盖**：没记过时默认音轨仍由「优先可直通音轨 + 编码优先级」决定（见
 * [DefaultAudioTrack]），记过了才让记忆盖过它——用户手动选过的，下一次不该被自动判定改回去。
 *
 * 两个下标都用 -1 表示"没记过"，[subtitlesOff] 单独记"用户主动关字幕"——关字幕和"没选过"是两件事，
 * 混成一个 null 会让"我明明关过字幕，下次怎么又冒出字幕"复现。
 */
internal data class TrackPick(
    val subtitle: Int = -1,
    val audio: Int = -1,
    val subtitlesOff: Boolean = false,
    /**
     * 用户选过的**版本（片源）** id：`MediaSourceDto.id`；空串 = 没记过。
     *
     * 和音轨/字幕两位放在同一条记忆里，是因为它对"按片记忆"的要求完全一样：同一季的每一集共用
     * 一条记忆（[TrackMemoryKey]），电影按条目。另造一套存储会出现"轨道记住了、版本没记住"这种
     * 只在多版本剧集上才复现的错位。
     *
     * **这个 id 跨不了集**：每一集是独立的 media source，服务器给的 id 各不相同，所以第二集拿第一集
     * 的 id 去 `info.mediaSources` 里找必然找不到。真正能跨集的是下面那几位
     * （[sourceQuality] / [sourceResolution] / [sourceStableIndex] / [sourceLabel]，判定见 [pickMediaSource]）。
     */
    val source: String = "",
    /**
     * 用户选的那一版在**当次原始列表里**的序号（0 基）；-1 = 没记过。
     *
     * 旧版本只写过这一位，现在它只剩两个用途：读旧记忆时给"稳定序号"当兜底
     * （[SourceMemory.indexHint]），以及让回滚到旧版本的用户仍能认出位置。
     */
    val sourceOrdinal: Int = -1,
    /**
     * 用户选的那一版的可读标签（例如 `4K HDR 10 HEVC` / `1080p`）；空串 = 没记过。
     *
     * 这一档**排在画质/分辨率之后**（见 [pickMediaSource]）：它是"服务器改了名、分辨率也没给"时的
     * 最后一道文本兜底，比较前的归一化在 [normalizeSourceLabel]。
     */
    val sourceLabel: String = "",
    /**
     * 画质归一化标签：[SOURCE_QUALITY_DOVI] / [SOURCE_QUALITY_HDR] / [SOURCE_QUALITY_SDR]。
     * 空串 = 旧记忆没记过这一位（不参与判定，不抛异常）。
     */
    val sourceQuality: String = "",
    /** 分辨率排序值（按高度归一，见 [resolutionSortValue]）；0 = 没记过 / 服务器没给高度。 */
    val sourceResolution: Int = 0,
    /** 那一版在**优先级序**里的位置（见 [stableSourceOrder]）；-1 = 没记过。 */
    val sourceStableIndex: Int = -1,
) {
    val isEmpty: Boolean
        get() = subtitle < 0 && audio < 0 && !subtitlesOff &&
            source.isBlank() && sourceOrdinal < 0 && sourceLabel.isBlank() &&
            sourceQuality.isBlank() && sourceResolution <= 0 && sourceStableIndex < 0

    /** 版本这一位单独取出来给选源用（[pickMediaSource] 只关心 id/画质/分辨率/序号/标签）。 */
    val sourceMemory: SourceMemory
        get() = SourceMemory(
            id = source,
            ordinal = sourceOrdinal,
            label = sourceLabel,
            quality = sourceQuality,
            resolution = sourceResolution,
            stableIndex = sourceStableIndex,
        )

    /** 把一条版本记忆整体写进来（"记住本季此版本"的唯一写入形状）。 */
    fun withSourceMemory(memory: SourceMemory): TrackPick = copy(
        source = memory.id,
        sourceOrdinal = memory.ordinal,
        sourceLabel = memory.label,
        sourceQuality = memory.quality,
        sourceResolution = memory.resolution,
        sourceStableIndex = memory.stableIndex,
    )
}

/**
 * 版本（片源）记忆的一条：`id` + 画质 + 分辨率 + 稳定序号 + 标签，一起描述"用户上次选的是哪一版"。
 *
 * 为什么要这么多位（对应 ChaiChai 的 `VideoVersionMemory`）：id 只在**同一集重播**时有效（每集的
 * media source id 都不同）；画质 + 分辨率是跨集最稳的两位（各集版本名单通常一致）；稳定序号区分
 * "同一档画质分辨率有两版"；标签是服务器改了名时的文本兜底。判定顺序见 [pickMediaSource]。
 *
 * 缺位一律是"没记过"（`""` / `0` / `-1`），不是错误：旧记忆只有 id 或 id+标签，照样能退化命中。
 */
internal data class SourceMemory(
    val id: String = "",
    /** 在**当次原始列表**里的 0 基序号；-1 = 没记过（旧版本的唯一序号位）。 */
    val ordinal: Int = -1,
    val label: String = "",
    val quality: String = "",
    /** 分辨率排序值（2160/1080/720…，见 [resolutionSortValue]）；0 = 没记过。 */
    val resolution: Int = 0,
    /** 在**优先级序**里的 0 基位置（见 [stableSourceOrder]）；-1 = 没记过。 */
    val stableIndex: Int = -1,
) {
    val isEmpty: Boolean
        get() = id.isBlank() && ordinal < 0 && label.isBlank() &&
            quality.isBlank() && resolution <= 0 && stableIndex < 0

    /**
     * ②③④ 里"再按稳定序号取"用的那一位。
     *
     * 新记忆有 [stableIndex]；旧记忆只写过 [ordinal]（原始列表下标），拿它当提示是能接受的最接近
     * 近似 —— 两条都没有时返回 -1，调用方退回"取匹配到的第一项"。
     */
    val indexHint: Int get() = if (stableIndex >= 0) stableIndex else ordinal

    /** 日志里的 `记忆=…`：标签优先（人能读），其次 id，再其次画质/分辨率/序号。 */
    val describe: String
        get() = when {
            label.isNotBlank() -> label.trim() + "(id=" + id.takeIf { it.isNotBlank() }?.trim().orEmpty().ifEmpty { "无" } + ")"
            id.isNotBlank() -> id.trim()
            else -> qualityResolutionText().ifEmpty { "无" }
        }

    private fun qualityResolutionText(): String {
        val parts = ArrayList<String>(3)
        if (quality.isNotBlank()) parts += quality.trim()
        if (resolution > 0) parts += resolution.toString() + "p"
        if (indexHint >= 0) parts += "#" + (indexHint + 1)
        return parts.joinToString(" ")
    }
}

/**
 * A2：记忆的键 —— **同季共享，电影按条目**（对齐 ChaiChai 的 `seriesId|seasonId`）。
 *
 * 改动前剧集按**整部剧**记（`series:<seriesId>`）：第二季往往换了版本名单（1080p → 4K），
 * 拿着第一季选的那一版去第二季找，命中不了只能回落第一项；换季时还会把用户的第二季选择反过来
 * 写到第一季的整部剧记忆里。现在一季一条记录，跨季互不污染。
 *
 * 键的构造（`fs2.java:49-61`、`fs2.java:338` 的口径）：
 *  - 剧集：`seriesId + "|" + season`，`season` 依次退 seasonId → parentId → `season_<季号>` → `series`；
 *  - 电影 / 其它（含拿不到 seriesId 的脏数据）：itemId；
 *  - 旧键（`series:<seriesId>` / `item:<itemId>`）留在 [Keys.legacy] 里**只读**，命中后一次迁移到新键
 *    （[TrackMemoryLookup]），迁移是幂等的：新键一旦有了值就不再读旧键。
 */
internal object TrackMemoryKey {

    /** 旧键前缀：整部剧共享（只读，供迁移）。 */
    const val SERIES_PREFIX = "series:"
    /** 旧键前缀：条目级（只读，供迁移）。 */
    const val ITEM_PREFIX = "item:"
    /** 新键里 seriesId 与季那一段之间的分隔符。 */
    const val SEPARATOR = "|"
    /** 季号那一段的前缀：`season_2`。 */
    const val SEASON_INDEX_PREFIX = "season_"
    /** 拿不到季 id、父条目、季号时的最后兜底（整部剧一条）。 */
    const val SEASON_FALLBACK = "series"

    /**
     * 一次读取要用的两个键。
     *
     * @param current 新键（写入用）。
     * @param legacy 旧键（读不到新键时回落，迁移后删除）；没有旧键或与 [current] 相同时是 null。
     */
    data class Keys(val current: String, val legacy: String? = null) {
        val isBlank: Boolean get() = current.isBlank()
    }

    /** 新键 + 旧键。判据只有 [type] / [seriesId] 两个，seasonId 缺失也照旧能落出稳定的键。 */
    fun keysOf(
        itemId: String,
        seriesId: String? = null,
        seasonId: String? = null,
        parentId: String? = null,
        parentIndexNumber: Int? = null,
        type: String? = null,
    ): Keys {
        val id = itemId.trim()
        val series = seriesId?.trim().orEmpty()
        val isEpisode = series.isNotEmpty() || type?.trim().equals("Episode", ignoreCase = true)
        val legacy = when {
            series.isNotEmpty() -> SERIES_PREFIX + series
            id.isNotEmpty() -> ITEM_PREFIX + id
            else -> ""
        }.takeIf { it.isNotEmpty() }
        // 剧集且拿得到 seriesId 才走"同季共享"；否则按条目（脏数据/音乐视频不该和别人共用记忆）。
        if (!isEpisode || series.isEmpty()) return Keys(current = id, legacy = legacy)
        val current = series + SEPARATOR + seasonSegment(seasonId, parentId, parentIndexNumber)
        return Keys(current = current, legacy = legacy?.takeIf { it != current })
    }

    /** 只要新键的入口（绝大多数调用点）。 */
    fun of(
        itemId: String,
        seriesId: String? = null,
        seasonId: String? = null,
        parentId: String? = null,
        parentIndexNumber: Int? = null,
        type: String? = null,
    ): String = keysOf(itemId, seriesId, seasonId, parentId, parentIndexNumber, type).current

    /** 季那一段：seasonId → parentId → `season_<季号>` → [SEASON_FALLBACK]。 */
    fun seasonSegment(seasonId: String?, parentId: String?, parentIndexNumber: Int?): String {
        seasonId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        parentId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        parentIndexNumber?.let { return SEASON_INDEX_PREFIX + it }
        return SEASON_FALLBACK
    }
}

/**
 * 读一条记忆：**先新键，读不到再回落旧键**，回落命中时顺手给出一份迁移后的整串。
 *
 * 纯函数（不碰偏好存储、不打日志），所以"新键优先 / 旧键回落 / 只迁移一次"这三件事可以在 JVM 上
 * 逐个钉住；写回由调用方做（播放器与详情页各有自己的 prefs 快照）。
 *
 * 幂等：新键一旦有值就直接返回，不会再读旧键 —— 所以同一个用户重复进出详情页只会迁移一次。
 */
internal object TrackMemoryLookup {

    /**
     * @param pick 命中的记忆；null = 新键旧键都没有。
     * @param migrated 需要写回的整串（已经删掉旧键、把同一条写到新键下）；null = 不用写。
     * @param migratedFrom 迁移自哪个旧键（写日志用）。
     */
    data class Result(
        val pick: TrackPick?,
        val migrated: String? = null,
        val migratedFrom: String? = null,
    ) {
        val hit: Boolean get() = pick != null
        val needsMigration: Boolean get() = pick != null && migrated != null
    }

    fun read(raw: String?, keys: TrackMemoryKey.Keys): Result {
        val current = keys.current
        if (current.isBlank()) return Result(null)
        TrackMemoryCodec.get(raw, current)?.let { return Result(it) }
        val legacy = keys.legacy?.takeIf { it.isNotBlank() && it != current } ?: return Result(null)
        val old = TrackMemoryCodec.get(raw, legacy) ?: return Result(null)
        return Result(
            pick = old,
            migrated = TrackMemoryCodec.move(raw, from = legacy, to = current, pick = old),
            migratedFrom = legacy,
        )
    }
}

/** `版本记忆：旧键迁移 key=series:abc → abc|season1（同季共享）`。 */
internal fun trackMemoryMigratedLog(legacyKey: String, currentKey: String): String =
    "版本记忆：旧键迁移 key=" + legacyKey + " → " + currentKey + "（同季共享）"

/**
 * A2：轨道记忆的持久化编码（一个 String 键）。
 *
 * 为什么不用 JSON：这是 DataStore 里的一条纯偏好，值域只有"下标 + 一个开关 + 几个短标签"，一个自定义
 * 的紧凑格式比引入第二套序列化便宜；而且解析必须**永不抛**——一条手改坏了的串只应该让记忆失效，
 * 不能让启动崩。
 *
 * 布局：`key|a=1|s=2|o=0|v=<sourceId>|n=<ordinal>|l=<label>|q=<quality>|r=<resolution>|i=<stableIndex>`，
 * 多条之间用 `;` 分隔。解析时任何一段认不出来就跳过那一段。
 *
 * `v` / `n` / `l` 是 A2 以后加的三位，`q` / `r` / `i` 是"同季共享 + 四级命中链"这次加的
 * 三位，全部**可选**：旧串没有它们 = 没记过，音轨字幕照旧生效；没有值可记时不写这一段，
 * 所以只有音轨/字幕的记忆不会因为这次改动被重写一遍，缺少的位也不会被写成垃圾值。
 *
 * 字段顺序不参与判定（解析按名字取值），所以旧版本写下的 `key|s=1|o=0`（没有音轨那一位）照旧可读：
 * 缺哪个名字就是 -1，手上升级过来的用户不会因为一棵少字段的历史串丢记忆。
 */
internal object TrackMemoryCodec {

    /** 只留最近这么多条，防止偏好串无限增长。 */
    const val MAX_ENTRIES = 64

    fun decode(raw: String?): Map<String, TrackPick> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, TrackPick>()
        raw.split(';').forEach { chunk ->
            val text = chunk.trim()
            if (text.isEmpty() || !text.contains('|')) return@forEach
            val parts = text.split('|')
            // 键可以自带 '|'（新键就是 seriesId|seasonId）：字段一律长成 name=value，所以"开头那些
            // 不含 '=' 的段"合起来就是键。旧键（series:abc / item:m1）只有一段，行为与改动前一致。
            val keyParts = parts.takeWhile { !it.contains('=') }
            val key = keyParts.joinToString("|").trim()
            if (key.isEmpty()) return@forEach
            var subtitle = -1
            var audio = -1
            var off = false
            var source = ""
            var ordinal = -1
            var label = ""
            var quality = ""
            var resolution = 0
            var stableIndex = -1
            parts.drop(keyParts.size).forEach { field ->
                val name = field.substringBefore('=', "").trim().lowercase()
                val text = field.substringAfter('=', "").trim()
                val value = text.toIntOrNull()
                when (name) {
                    // "a"：音轨下标（面板里的音轨列表恢复之后，这一位重新参与记忆）。
                    "a" -> audio = value ?: -1
                    "s" -> subtitle = value ?: -1
                    "o" -> off = (value ?: 0) != 0
                    // "v"：版本（片源）id，不是数字，按原串留。
                    "v" -> source = text
                    // "n"：那一版在原始列表里的序号（旧记忆的序号位）。
                    "n" -> ordinal = value ?: -1
                    // "l"：那一版的可读标签（文本兜底那一档）。
                    "l" -> label = text
                    // "q"：画质归一化标签（DOVI / HDR / SDR）。
                    "q" -> quality = text
                    // "r"：分辨率排序值（2160 / 1080 / 720…）。
                    "r" -> resolution = value ?: 0
                    // "i"：那一版在优先级序里的位置。
                    "i" -> stableIndex = value ?: -1
                }
            }
            result[key] = TrackPick(
                subtitle = subtitle,
                audio = audio,
                subtitlesOff = off,
                source = source,
                sourceOrdinal = ordinal,
                sourceLabel = label,
                sourceQuality = quality,
                sourceResolution = resolution,
                sourceStableIndex = stableIndex,
            )
        }
        return result
    }

    fun encode(map: Map<String, TrackPick>): String =
        map.entries.toList().takeLast(MAX_ENTRIES).joinToString(";") { (key, pick) ->
            // 键只剔掉**条目**分隔符（';'）：seriesId|seasonId 之间的 '|' 是键的一部分，不能洗掉。
            keyField(key) + "|a=" + pick.audio + "|s=" + pick.subtitle + "|o=" + (if (pick.subtitlesOff) 1 else 0) +
                // id / 标签 / 画质都是服务器给的串：分隔符必须剔掉，否则一条脏值会把整份记忆切歪。
                segment("v", clean(pick.source)) +
                segment("n", if (pick.sourceOrdinal < 0) "" else pick.sourceOrdinal.toString()) +
                segment("l", clean(pick.sourceLabel)) +
                segment("q", clean(pick.sourceQuality)) +
                segment("r", if (pick.sourceResolution <= 0) "" else pick.sourceResolution.toString()) +
                segment("i", if (pick.sourceStableIndex < 0) "" else pick.sourceStableIndex.toString())
        }

    private fun clean(value: String): String =
        value.replace(";", "").replace("|", "").replace("\n", " ").trim()

    /** 键：只剔掉 ';'（条目分隔符）与换行，保留 '|'（seriesId 与季之间的分隔符）。 */
    private fun keyField(key: String): String =
        key.replace(";", "").replace("\n", " ").trim()

    /** 有值才写这一段：没有版本可记时产出的串与改动前逐字节一致。 */
    private fun segment(name: String, value: String): String =
        if (value.isBlank()) "" else "|" + name + "=" + value

    fun get(raw: String?, key: String): TrackPick? = decode(raw)[key]

    /** 写入一条：同键覆盖，并保持"最近写入的排最后"（[encode] 的 takeLast 才有意义）。 */
    fun put(raw: String?, key: String, pick: TrackPick): String {
        if (key.isBlank()) return raw.orEmpty()
        val map = LinkedHashMap(decode(raw))
        if (pick.isEmpty) map.remove(key) else {
            map.remove(key)
            map[key] = pick
        }
        return encode(map)
    }

    /**
     * 迁移一条：旧键 -> 新键（旧键删掉，避免下次又回落一次）。
     *
     * 与 [put] 分开写是因为迁移要**同时**改动两个键，而 put 只认一个；两者都走同一份 decode/encode，
     * 所以迁移出来的串与"本来就写在新键下"的串逐字节一致。
     */
    fun move(raw: String?, from: String, to: String, pick: TrackPick): String {
        if (from.isBlank() || to.isBlank() || from == to) return raw.orEmpty()
        val map = LinkedHashMap(decode(raw))
        map.remove(from)
        map.remove(to)
        map[to] = pick
        return encode(map)
    }
}
