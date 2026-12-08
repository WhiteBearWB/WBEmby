package com.whitebear.emby.ui.components

/**
 * 库类型 → Items 请求的 IncludeItemTypes。
 * 剧集库必须只要 Series：不加过滤时 Emby 会按"最近添加"把单集推到最前面，
 * 首页那一行就变成"第 10 集 / 第 9 集"，库页总数也变成集数（实测 83649 项 vs 剧集数）。
 */
fun includeTypesFor(collectionType: String?): List<String> = when (collectionType?.lowercase()) {
    "tvshows" -> listOf("Series")
    "movies" -> listOf("Movie")
    "boxsets" -> listOf("BoxSet")
    "music" -> listOf("MusicAlbum")
    "musicvideos" -> listOf("MusicVideo")
    else -> emptyList()
}

/** 媒体库排序键，与 Emby 的 SortBy / SortOrder 参数一一对应。 */
object SortKey {
    const val NAME = "SortName"
    const val DATE_ADDED = "DateCreated"
    const val YEAR = "ProductionYear"
    const val RATING = "CommunityRating"

    val ALL = listOf(NAME to "名称", DATE_ADDED to "添加时间", YEAR to "年份", RATING to "评分")

    fun label(key: String): String = when (key) {
        DATE_ADDED -> "添加时间"
        YEAR -> "年份"
        RATING -> "评分"
        else -> "名称"
    }

    fun order(key: String): String = if (key == NAME) "Ascending" else "Descending"
}
