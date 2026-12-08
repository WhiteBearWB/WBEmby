package com.whitebear.emby.ui.screens.detail

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.whitebear.emby.core.data.DetailCache
import com.whitebear.emby.core.data.DetailSnapshot
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.isPlayable
import com.whitebear.emby.core.model.ItemDto
import kotlinx.coroutines.CancellationException

/**
 * 详情页状态：整页数据只拉一次，剧情集按季缓存，切季只换剧集区，不整页闪烁。
 * 页面用 remember(itemId) 持有，离开页面即释放。
 *
 * **第二次进入同一条目不再闪骨架**：页面离开组合时本类会被丢掉，新实例的 `loading` 又从 true 起，
 * 所以构造时先去 [DetailCache] 取一次上一次的快照 —— 命中就当场铺满状态、`loading = false`，
 * 首帧直接渲染缓存内容，网络刷新在 [load] 里静默进行（见 [refresh]）。缓存未命中才走骨架那条老路。
 * [hasContent]（"有没有可渲染内容"）是骨架的唯一判据。
 */
class DetailState(
    val itemId: String,
    /**
     * 入口带进来的那一集（首页「继续观看」那一行），null = 没指定。
     *
     * 详情页拿到的是**剧**（itemId），而用户点的是**某一集**：只看剧的话只能按默认季猜，
     * 于是点 S1E1 会播成 S0E1（见 [preferredSeason] / [startingSeason]）。带上来就能定季 + 定播放目标。
     */
    val episodeId: String? = null,
) {

    var item by mutableStateOf<ItemDto?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var seasons by mutableStateOf<List<ItemDto>>(emptyList())
        private set
    var seasonId by mutableStateOf<String?>(null)
        private set
    var episodes by mutableStateOf<List<ItemDto>>(emptyList())
        private set
    var episodesLoading by mutableStateOf(false)
        private set
    var episodesError by mutableStateOf<String?>(null)
        private set

    var similar by mutableStateOf<List<ItemDto>>(emptyList())
        private set

    var played by mutableStateOf(false)
        private set
    var favorite by mutableStateOf(false)
        private set

    /**
     * 主按钮的播放目标：**永远是能直接出流的条目** —— 电影是自身，剧集是"继续看"的那一集。
     *
     * 容器条目（Series/Season/BoxSet）绝不会出现在这里：它们的 PlaybackInfo 没有媒体源，
     * 真实服务器回 4xx 而不是流地址。剧集条目要等 NextUp / 本季第一集解析出来才赋值，
     * 这段等待用 [playTargetPending] 标出来，主按钮期间保持禁用。
     */
    var playTarget by mutableStateOf<ItemDto?>(null)
        private set

    /** 播放目标还在解析（剧集的季/集/NextUp）：主按钮禁用，焦点也别抢跑。 */
    var playTargetPending by mutableStateOf(false)
        private set

    var overviewExpanded by mutableStateOf(false)
        private set

    /** 底部一次性提示（操作结果 / 失败回滚说明）。 */
    var message by mutableStateOf<String?>(null)

    private val episodeCache = HashMap<String, List<ItemDto>>()

    /**
     * 构造时同步读出的缓存快照（null = 未命中）。
     *
     * 必须在**构造期**读，不能等 [load]：`load` 跑在 LaunchedEffect 里，那是首帧组合之后才执行的，
     * 摆在那里的话第一帧仍然是 `loading = true`，骨架照样闪一下。
     */
    private val cached: DetailSnapshot? = DetailCache.get(itemId)

    init {
        cached?.let {
            apply(it)
            loading = false
        }
    }

    val isSeries: Boolean
        get() = item?.type == "Series"

    /** 有没有可渲染内容 —— 骨架判据（不是"正在请求"）：有内容就画内容，空刷新不再把整页换回骨架。 */
    val hasContent: Boolean
        get() = item != null

    suspend fun load() {
        val hit = cached
        if (hit != null) {
            Log.i(LOG_TAG, "详情缓存：命中 itemId=" + itemId + " 渲染=缓存 刷新=开始")
            refresh(hit)
            return
        }
        Log.i(LOG_TAG, "详情缓存：未命中 itemId=" + itemId + " 渲染=骨架 刷新=开始")
        loading = true
        error = null
        item = null
        seasons = emptyList()
        seasonId = null
        episodes = emptyList()
        episodesError = null
        episodesLoading = false
        similar = emptyList()
        playTarget = null
        playTargetPending = false
        overviewExpanded = false
        episodeCache.clear()
        try {
            val dto = ServiceLocator.repository.item(itemId)
            item = dto
            played = dto.userData?.played ?: false
            favorite = dto.userData?.isFavorite ?: false
            // 只有自己能出流的条目可以立刻成为播放目标。剧集（Series）自己没有媒体源：
            // 立刻把 Series 交给播放器，PlaybackInfo 就会拿一个没有片源的 id 去问服务器（400）。
            playTarget = dto.takeIf { it.isPlayable() }
            playTargetPending = playTarget == null
            loading = false
            persist()
            if (dto.type == "Series") loadSeries() else loadSimilar(dto.id, dto.parentId)
            persist()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            loading = false
            playTargetPending = false
            error = t.message?.takeIf { it.isNotBlank() } ?: "加载失败，请检查网络后重试"
        }
    }

    /**
     * 命中缓存后的静默刷新：不碰 `loading` / `error`，失败也只留一行日志。
     *
     * 结果和缓存**逐字段相等**就不写任何状态（[DetailSnapshot] 是 data class，`==` 就是逐字段比）：
     * 一次等价的刷新本来就不该产生一帧重组。不相等才 [apply]，画面从旧内容平滑换成新内容。
     *
     * "你可能还喜欢"是 `sortBy=Random` 的推荐行，重取一次必然不一样 —— 那不是"内容变了"而是
     * 每次请求都换一批，所以刷新保留缓存里那一批，把它当成详情页的背景装饰而不是待更新数据。
     */
    private suspend fun refresh(cachedSnapshot: DetailSnapshot) {
        val dto = try {
            ServiceLocator.repository.item(itemId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            // 有缓存就不把用户从详情页拽到整页错误：继续显示缓存内容。
            Log.i(LOG_TAG, "详情缓存：刷新失败 itemId=" + itemId + " 保留缓存 cause=" + causeOf(t))
            return
        }
        val fresh = try {
            refreshed(cachedSnapshot, dto)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.i(LOG_TAG, "详情缓存：刷新失败 itemId=" + itemId + " 保留缓存 cause=" + causeOf(t))
            return
        }
        if (fresh == cachedSnapshot) {
            Log.i(LOG_TAG, "详情缓存：刷新无变化 itemId=" + itemId)
            return
        }
        apply(fresh)
        DetailCache.put(itemId, fresh)
    }

    /** 后台重取一次全量数据，形状和第一次加载一致（剧集按"用户当前看的这一季"取集）。 */
    private suspend fun refreshed(cachedSnapshot: DetailSnapshot, dto: ItemDto): DetailSnapshot {
        var seasons = cachedSnapshot.seasons
        var seasonId = cachedSnapshot.seasonId
        var episodes = cachedSnapshot.episodes
        var playTarget = dto.takeIf { it.isPlayable() }
        if (dto.type == "Series") {
            seasons = orFallback(seasons) {
                ServiceLocator.repository.seasons(itemId).sortedBy { it.indexNumber ?: 0 }
            }
            // 入口那一集（可能为 null）：刷新期间只用一次，免得同一个 id 请求两遍。
            val hint = hintEpisode()
            // 入口那一集所在的季：命中缓存时它就是"用户点的那一集"，必须压过缓存里的季 ——
            // 否则老缓存里记着 S0（改前默认季永远是 S0）就会把播放目标拉回 S0E1，
            // 用户看到的还是同一个 bug（第二次进这一页就复现）。
            val hintedSeason = hint?.seasonId?.let { sid -> seasons.firstOrNull { it.id == sid } }
            // 没有入口集时才有"用户上次切到哪一季"这回事：能留住就留住，季被删了才退回默认季
            // （不把用户的选择偷偷重置）；缓存里压根没有季（老快照）时同样退回默认季。
            val season = hintedSeason
                ?: seasons.firstOrNull { it.id == seasonId }
                ?: preferredSeason(seasons)
            seasonId = season?.id
            episodes = if (season == null) {
                emptyList()
            } else {
                orFallback(if (season.id == cachedSnapshot.seasonId) episodes else emptyList()) {
                    ServiceLocator.repository.episodes(itemId, season.id).sortedBy { it.indexNumber ?: 0 }
                }
            }
            val nextUp = orNull { ServiceLocator.repository.nextUp(itemId, 1).firstOrNull() }
            // NextUp 是服务器认定的"继续看"，优先；它空着才用入口那一集，最后才退本季第一集
            // （真实服务器上 /NextUp 会返回空，原来就直接落到默认季第一集 = S0E1）。
            playTarget = (nextUp ?: hintedPlayTarget(hint, season) ?: episodes.firstOrNull())
                ?.takeIf { it.isPlayable() }
        }
        return DetailSnapshot(
            item = dto,
            playTarget = playTarget,
            playTargetPending = false,
            played = dto.userData?.played ?: false,
            favorite = dto.userData?.isFavorite ?: false,
            seasons = seasons,
            seasonId = seasonId,
            episodes = episodes,
            // 推荐行不刷新（Random 排序，见 refresh 的说明）。
            similar = cachedSnapshot.similar,
        )
    }

    /** 把一份快照整体铺到状态上（构造期命中缓存 / 刷新有变化时）。 */
    private fun apply(snapshot: DetailSnapshot) {
        item = snapshot.item
        played = snapshot.played
        favorite = snapshot.favorite
        seasons = snapshot.seasons
        seasonId = snapshot.seasonId
        episodes = snapshot.episodes
        similar = snapshot.similar
        playTarget = snapshot.playTarget
        playTargetPending = snapshot.playTargetPending
        episodesError = null
        episodesLoading = false
        episodeCache.clear()
        val id = snapshot.seasonId
        if (id != null && snapshot.episodes.isNotEmpty()) episodeCache[id] = snapshot.episodes
    }

    /** 把当前状态写回 [DetailCache]：下次进入这一条就能首帧直出。 */
    private fun persist() {
        val dto = item ?: return
        DetailCache.put(
            itemId,
            DetailSnapshot(
                item = dto,
                playTarget = playTarget,
                playTargetPending = playTargetPending,
                played = played,
                favorite = favorite,
                seasons = seasons,
                seasonId = seasonId,
                episodes = episodes,
                similar = similar,
            ),
        )
    }

    fun toggleOverview() {
        overviewExpanded = !overviewExpanded
    }

    suspend fun selectSeason(id: String) {
        seasonId = id
        episodesError = null
        val hit = episodeCache[id]
        if (hit != null) {
            episodes = hit
            episodesLoading = false
            persist()
            return
        }
        episodes = emptyList()
        episodesLoading = true
        try {
            val list = ServiceLocator.repository.episodes(itemId, id).sortedBy { it.indexNumber ?: 0 }
            episodeCache[id] = list
            // 真实服务器上 /NextUp 可能 404，这里兜底：剧集没有播放目标时用本季第一集。
            if (playTarget == null) playTarget = list.firstOrNull()?.takeIf { it.isPlayable() }
            if (seasonId == id) episodes = list
            persist()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            if (seasonId == id) {
                episodesError = t.message?.takeIf { it.isNotBlank() } ?: "剧集加载失败，请重试"
            }
        } finally {
            if (seasonId == id) episodesLoading = false
        }
    }

    suspend fun retryEpisodes() {
        val id = seasonId ?: return
        episodeCache.remove(id)
        selectSeason(id)
    }

    suspend fun togglePlayed() {
        val id = itemId.takeIf { it.isNotBlank() } ?: return
        val target = !played
        val previous = played
        played = target
        try {
            val updated = ServiceLocator.repository.setPlayed(id, target)
            if (updated != null) played = updated.played
            persist()
            message = if (played) "已标记为已看" else "已标记为未看"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            played = previous
            message = "操作失败，已还原：" + (t.message?.takeIf { it.isNotBlank() } ?: "网络异常")
        }
    }

    suspend fun toggleFavorite() {
        val id = itemId.takeIf { it.isNotBlank() } ?: return
        val target = !favorite
        val previous = favorite
        favorite = target
        try {
            val updated = ServiceLocator.repository.setFavorite(id, target)
            if (updated != null) favorite = updated.isFavorite
            persist()
            message = if (favorite) "已加入收藏" else "已取消收藏"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            favorite = previous
            message = "操作失败，已还原：" + (t.message?.takeIf { it.isNotBlank() } ?: "网络异常")
        }
    }

    private suspend fun loadSeries() {
        val list = try {
            ServiceLocator.repository.seasons(itemId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            emptyList()
        }
        seasons = list.sortedBy { it.indexNumber ?: 0 }
        // 定季：入口带了集就按那一集的 seasonId 定（用户点的是 S1E1，就该站在 S1、播 S1E1），
        // 没带 / 取不到才退回默认季（正片季优先，S0 特别篇最后，见 preferredSeason）。
        val hint = hintEpisode()
        val season = startingSeason(seasons, hint)
        if (season != null) selectSeason(season.id)
        val nextUp = try {
            ServiceLocator.repository.nextUp(itemId, 1).firstOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            null
        }
        // 入口那一集排在 NextUp 之前：用户点的就是这一集，服务器给的"继续看"不该把它顶掉。
        // 没有入口集时顺序与改前一致（NextUp → 本季第一集）。
        playTarget = (hintedPlayTarget(hint, season)
            ?: nextUp
            ?: season?.let { s -> episodeCache[s.id]?.firstOrNull() })
            ?.takeIf { it.isPlayable() }
        playTargetPending = false
        persist()
    }

    /**
     * 入口带上来的那一集（[episodeId]）；取不到就 null，让调用方退回默认季。
     *
     * 失败一律吞掉：这只是"更准一点"的提示，不该让详情页报错 —— 老路径本来就不知道是哪一集。
     */
    private suspend fun hintEpisode(): ItemDto? {
        val id = episodeId?.takeIf { it.isNotBlank() } ?: return null
        val dto = orNull { ServiceLocator.repository.item(id) } ?: return null
        return dto.takeIf { it.seasonId != null }
    }

    private suspend fun loadSimilar(id: String, parentId: String?) {
        val list = try {
            ServiceLocator.repository.items(
                parentId = parentId,
                includeItemTypes = listOf("Movie"),
                limit = 14,
                sortBy = "Random",
            ).items
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            emptyList()
        }
        similar = list.filter { it.id != id }.take(10)
        persist()
    }

    private suspend fun <T> orFallback(fallback: T, block: suspend () -> T): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            fallback
        }

    private suspend fun <T> orNull(block: suspend () -> T?): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            null
        }

    private fun causeOf(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    private companion object {
        const val LOG_TAG = "WBEmby"
    }
}
