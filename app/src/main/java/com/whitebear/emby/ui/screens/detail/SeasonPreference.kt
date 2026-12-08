package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.data.isPlayable
import com.whitebear.emby.core.model.ItemDto

/**
 * 默认季：**正片季优先，S0 特别篇最后**。
 *
 * 这一条就是"点 S1E1 却播成 S0E1"的另一半根因：原来详情页直接取 `seasons.firstOrNull()`，
 * 而季是按 `indexNumber` 升序排的 —— 番外篇 / 特别篇的 indexNumber 是 0，永远排第一，
 * 于是任何一部有 S0 的剧，默认季都是 S0、默认集都是 S0E1。
 *
 * 顺序（[seasons] 进来时可以是任意顺序，`indexNumber` 为 null 的季排在最后）：
 *  1. 第一个 `indexNumber >= 1` 的季（= 第一季正片）；
 *  2. 只有特别篇时才退回 `indexNumber == 0`；
 *  3. 连 0 都没有（服务器给了怪数据 / indexNumber 全 null）才用第一个。
 */
internal fun preferredSeason(seasons: List<ItemDto>): ItemDto? {
    if (seasons.isEmpty()) return null
    val ordered = seasons.sortedWith(compareBy(nullsLast()) { it.indexNumber })
    return ordered.firstOrNull { (it.indexNumber ?: Int.MIN_VALUE) >= 1 }
        ?: ordered.firstOrNull { it.indexNumber == 0 }
        ?: ordered.first()
}

/**
 * 从哪一季开始（默认季的**唯一**判据：先按"用户点的那一集"定，定不到才 [preferredSeason]）。
 *
 * [episode] 是入口带进来的那一集（首页「继续观看」那一行）；它属于的季在 [seasons] 里就选它，
 * 否则（没带集 / 那一季不在列表里 / 取集失败）退回 [preferredSeason]。
 */
internal fun startingSeason(seasons: List<ItemDto>, episode: ItemDto?): ItemDto? {
    val seasonId = episode?.seasonId
    val hinted = if (seasonId.isNullOrBlank()) null else seasons.firstOrNull { it.id == seasonId }
    return hinted ?: preferredSeason(seasons)
}

/**
 * 由"入口那一集"直接得到的播放目标（null = 这一集不能当播放目标，走 NextUp / 本季第一集）。
 *
 * 只在这一集**确实属于选中的那一季**、且自己能出流时才算数：
 * 容器条目（Season/Series）没有媒体源，交给播放器只会换回一句 HTTP 400（见 isPlayable）。
 */
internal fun hintedPlayTarget(episode: ItemDto?, season: ItemDto?): ItemDto? =
    episode?.takeIf { it.isPlayable() && it.seasonId != null && it.seasonId == season?.id }