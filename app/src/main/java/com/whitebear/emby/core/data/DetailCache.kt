package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.ItemDto

/** 进程内详情缓存的上限（条）：超出的最久没看的那条被淘汰。 */
const val DETAIL_CACHE_CAPACITY = 32

/**
 * 一个详情条目要渲染的全部内容。
 *
 * 全是 data class 与不可变列表，所以"这次刷新和缓存一模一样"直接用 `==` 判定 ——
 * 相等就不写 Compose 状态，静默刷新那一帧不会重组、不会闪。
 *
 * [item] 里的 `userData` 同时带来 resume 位置（`playbackPositionTicks`）、[played] 与 [favorite]，
 * [playTarget] 是主按钮真正要播的条目（剧集 = 继续看的那一集），所以"回到这一页接着看"需要的
 * 数据全在这一个对象里。
 */
data class DetailSnapshot(
    val item: ItemDto,
    val playTarget: ItemDto? = null,
    /** 播放目标还在解析（剧集的 NextUp / 本季第一集）：主按钮禁用。 */
    val playTargetPending: Boolean = false,
    val played: Boolean = false,
    val favorite: Boolean = false,
    val seasons: List<ItemDto> = emptyList(),
    val seasonId: String? = null,
    val episodes: List<ItemDto> = emptyList(),
    val similar: List<ItemDto> = emptyList(),
)

/**
 * 详情页的进程内缓存：key = itemId，LRU，最多 [DETAIL_CACHE_CAPACITY] 条，不落盘。
 *
 * DetailScreen 一旦离开组合，`remember(itemId) { DetailState(...) }` 就没了；再进来时 DetailState
 * 是新的、`loading` 又从 true 起（DetailState.kt:19），于是**第二次进入同一条目也会先闪一帧骨架**。
 * 有了这份缓存，DetailState 在构造时就把它读出来（首帧 `loading = false`），骨架判据从
 * "正在请求"改成"没有可渲染内容"。
 *
 * 访问序是 LRU（`accessOrder = true`）：`get` 命中即把条目提到队尾，淘汰的永远是最久没看的那条。
 * 不按服务器清空 —— 条目 id 是 GUID，换服务器不会撞车；进程被杀时整份缓存自然消失。
 */
object DetailCache {

    private val entries = object : LinkedHashMap<String, DetailSnapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DetailSnapshot>): Boolean =
            size > DETAIL_CACHE_CAPACITY
    }

    @Synchronized
    fun get(itemId: String): DetailSnapshot? = entries[itemId]

    @Synchronized
    fun put(itemId: String, snapshot: DetailSnapshot) {
        entries[itemId] = snapshot
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}
