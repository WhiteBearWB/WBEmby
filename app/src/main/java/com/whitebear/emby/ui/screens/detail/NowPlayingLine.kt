package com.whitebear.emby.ui.screens.detail

/**
 * 动作行上方「当前集」那一行文字的**唯一**来源。
 *
 * 真机现象（本单元修的那条）：服务器上很多剧集的 `Name` 本身就是集号（`第24集` / `E24` / `24`），
 * 老的详情页无条件拼成 `"第 " + episode + " 集 · " + name`，于是同一行写出
 * `第 24 集 · 第 24 集`。所以这里先判「名字是不是就是集号」，是就只写一次。
 *
 * 三种形态：
 *  - 有季号：`S01E24 · 密室逃脱`（名字缺失 / 名字是集号时只有 `S01E24`）—— **选定这一档**：
 *    电视上 `SxxExx` 比「第 1 季 第 24 集」短一半，同一行里把宽度让给真正的剧名；
 *  - 只有集号：`第 24 集 · 密室逃脱` / `第 24 集`；
 *  - 没有集号：原样返回名字（`null` = 这一行不显示）。
 *
 * @param seasonNumber 季号（`ItemDto.parentIndexNumber`）；`null` / 负数 = 没有季号。
 * @param episodeNumber 集号（`ItemDto.indexNumber`）；`<= 0` = 没有集号。
 * @param episodeName 服务器给的条目名，可能为空、也可能就是一串集号。
 * @return 这一行要显示的文字；`null` = 什么都不显示（这一行的位置仍然保留，见详情页的区块下标）。
 */
internal fun nowPlayingLine(
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeName: String?,
): String? {
    val name = episodeName?.trim().orEmpty()
    val episode = episodeNumber ?: 0
    if (episode <= 0) {
        // 没有集号就没有可去重的另一半：名字原样上屏（名字本身是集号也无所谓，不会重复）。
        return name.takeIf { it.isNotEmpty() }
    }
    val label = episodeLabel(seasonNumber, episode)
    if (name.isEmpty()) return label
    // 名字就是集号 → 只写一次（这就是那个 bug 的修法）。
    if (looksLikeEpisodeNumber(name)) return label
    // 名字是「显式集号 + 真剧名」→ 去掉那段前缀再拼，否则这一行还是把集号写了两遍。
    val title = titleAfterEpisodePrefix(name) ?: name
    return if (title.isEmpty()) label else label + " · " + title
}

/** 「第 24 集」/「S01E24」：集号那一半的写法，季号只在真的有季号时才出现。 */
internal fun episodeLabel(seasonNumber: Int?, episodeNumber: Int): String {
    val season = seasonNumber?.takeIf { it >= 0 }
    return if (season != null) {
        // 两位补零：S01E24 / S00E03（特别篇就是第 0 季）/ S12E03（三位以上原样）。
        "S" + pad2(season) + "E" + pad2(episodeNumber)
    } else {
        "第 " + episodeNumber + " 集"
    }
}

private fun pad2(value: Int): String = if (value < 10) "0" + value else value.toString()

/**
 * 名字是不是**就是一串集号**（不是真剧名）。覆盖真机上见到的全部形态：
 * `第24集` / `第 24 集` / `第24話` / `第24话` / `E24` / `EP24` / `24`。
 *
 * 判据是「整段文字只有一个集号，前后没有任何别的内容」——所以 `24 小时` 这种真剧名不会被误判
 * （它多了后半段），`第24集 密室逃脱` 也不是"名字就是集号"，那种走前缀剥离（见 [titleAfterEpisodePrefix]）。
 */
internal fun looksLikeEpisodeNumber(name: String?): Boolean {
    val text = name?.trim().orEmpty()
    if (text.isEmpty()) return false
    return WholeNumberOnly.matches(text) || WholeLatinToken.matches(text) || WholeChineseToken.matches(text)
}

/**
 * 「显式集号前缀 + 真剧名」→ 返回去掉前缀后的剧名；不是这种形态返回 `null`。
 *
 * 只认**显式**前缀（`第24集` / `第24話` / `E24` / `EP24`），不认裸数字：否则
 * `24 小时`（剧名以数字开头）会被砍成 `小时`，那是把真名字改坏。
 */
internal fun titleAfterEpisodePrefix(name: String?): String? {
    val text = name?.trim().orEmpty()
    if (text.isEmpty()) return null
    val match = ChinesePrefix.find(text) ?: LatinPrefix.find(text) ?: return null
    val rest = match.groupValues.last().trim()
    return rest
}

/** 整段就是一个中文集号：`第24集` / `第 24 集` / `第24話` / `第24话`。 */
private val WholeChineseToken = Regex("^第\\s*\\d+\\s*[集话話]$")

/** 整段就是一个拉丁集号：`E24` / `EP24` / `e 24`。 */
private val WholeLatinToken = Regex("^[Ee][Pp]?\\s*\\d+$")

/** 整段就是一个裸集号：`24`。 */
private val WholeNumberOnly = Regex("^\\d+$")

/** 中文集号前缀 + 真剧名：`第24集 密室逃脱`（分隔符可以是空格 / 冒号 / 短横 / 点 / 顿号）。 */
private val ChinesePrefix = Regex("^第\\s*\\d+\\s*[集话話][\\s:：\\-—·.、,，]+(.+)$")

/** 拉丁集号前缀 + 真剧名：`E24 密室逃脱`。 */
private val LatinPrefix = Regex("^[Ee][Pp]?\\s*\\d+[\\s:：\\-—·.、,，]+(.+)$")
