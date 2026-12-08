package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.ItemDto

/**
 * 哪些条目能直接拿去播放。
 *
 * 详情页的「播放」按钮把 [ItemDto] 原样交给播放器，而 Emby 只为"有媒体源"的条目出流：
 * Series / Season / BoxSet 这类**容器**条目在 `POST /Items/{id}/PlaybackInfo` 上拿不到 MediaSources
 * （真实 4.8 上直接 4xx），播放器只会把它变成一句「服务器返回错误（HTTP 400）」。
 * 详情页因此不能把容器条目当播放目标 —— 剧集要等 NextUp / 本季第一集解析出来。
 *
 * 用黑名单而不是白名单：Emby 的类型词表比这里大得多（Trailer、MusicVideo、Clip…），
 * 不认识的类型一律当作可播放，避免误拦真实片源。
 */
private val CONTAINER_TYPES = setOf(
    "series",
    "season",
    "boxset",
    "playlist",
    "folder",
    "collectionfolder",
    "userview",
    "person",
    "musicartist",
    "musicalbum",
    "photoalbum",
)

/** true 表示这个条目自己有媒体源，可以进 PlaybackInfo。 */
fun ItemDto.isPlayable(): Boolean {
    val kind = type?.trim()?.lowercase() ?: return true
    return kind !in CONTAINER_TYPES
}
