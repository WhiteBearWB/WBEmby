package com.whitebear.emby.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 设置页底部「当前服务器资源」那一块要的四个数字。
 *
 * 只有四个字段是因为那一块只展示四项：电影 / 剧集（含集数）/ 总条目。Emby 的
 * `/Items/Counts` 还会回 TrailerCount、AlbumCount、SongCount、BoxSetCount、BookCount，
 * 这里刻意不建模 —— 多出来的字段会让"这块显示的到底是什么"变得说不清。
 */
internal data class ServerCounts(
    val movieCount: Int = 0,
    val seriesCount: Int = 0,
    val episodeCount: Int = 0,
    val itemCount: Int = 0,
)

/** `GET {apiBase}/Items/Counts` 的返回体；字段名是 Emby 原样的大写驼峰。 */
@Serializable
private data class CountsDto(
    @SerialName("MovieCount") val movieCount: Int = 0,
    @SerialName("SeriesCount") val seriesCount: Int = 0,
    @SerialName("EpisodeCount") val episodeCount: Int = 0,
    @SerialName("ItemCount") val itemCount: Int = 0,
)

/**
 * 只读统计接口：`GET {apiBase}/Items/Counts?UserId=…`（[apiBase] 已含 `/emby` 前缀）。
 *
 * 为什么自己发这一条请求、而不是走 [com.whitebear.emby.core.data.EmbyRepository]：仓库接口里没有
 * 统计方法，而这次改动的边界只到「只读统计」这一层 —— 加一个方法就得碰仓库实现与它的缓存策略。
 * 传输复用 [EmbyHttp] 里那一个共享 OkHttp（取 no-cache 实例：一个只读数字不值得占磁盘缓存），
 * 请求头与 [EmbyTransport] 保持一致，服务器日志里能和 App 其它请求认成同一个设备。
 *
 * 失败一律回 null：设置页显示「—」，界面不弹任何错误，只在日志里留一行。
 */
internal object ServerCountsApi {

    private const val TAG = "ServerCounts"
    private const val PATH = "/Items/Counts"
    private const val CLIENT_NAME = "WhiteBear Emby"

    /** 设置页打开时才发一次，不能让一块只读信息把面板卡住：8s 后当作失败。 */
    private const val TIMEOUT_MS = 8_000L

    suspend fun fetch(
        apiBase: String,
        token: String?,
        userId: String?,
        deviceId: String?,
    ): ServerCounts? {
        val url = runCatching {
            val root = apiBase.trimEnd('/')
            val parsed = (root + PATH).toHttpUrlOrNull() ?: return@runCatching null
            parsed.newBuilder()
                .apply { userId?.takeIf { it.isNotBlank() }?.let { addQueryParameter("UserId", it) } }
                .build()
        }.getOrNull() ?: run {
            WbLog.warn(TAG, "统计请求跳过：服务器地址无效（" + apiBase + "）")
            return null
        }

        val builder = Request.Builder()
            .url(url)
            .header("X-Emby-Authorization", authorizationHeader(deviceId))
            .header("Accept", "application/json")
        token?.takeIf { it.isNotBlank() }?.let { builder.header("X-Emby-Token", it) }

        val call = EmbyHttp.client(null).newCall(builder.build())
        return withContext(Dispatchers.IO) {
            try {
                call.timeout().timeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                call.execute().use { response ->
                    val body = runCatching { response.body.string() }.getOrDefault("")
                    if (!response.isSuccessful) {
                        WbLog.warn(TAG, "HTTP " + response.code + " " + url + " :: " + body.take(200))
                        return@withContext null
                    }
                    parse(body)
                }
            } catch (e: IOException) {
                WbLog.warn(TAG, "统计请求失败：" + url, e)
                null
            }
        }
    }

    /** 解析单独拆出来：字段名对不上时只有一个地方要改，也不依赖网络就能读。 */
    internal fun parse(body: String): ServerCounts? =
        runCatching { EmbyHttp.json.decodeFromString(CountsDto.serializer(), body) }
            .onFailure { WbLog.warn(TAG, "统计解析失败：" + it.javaClass.simpleName, it) }
            .getOrNull()
            ?.let { ServerCounts(it.movieCount, it.seriesCount, it.episodeCount, it.itemCount) }

    private fun authorizationHeader(deviceId: String?): String {
        val device = DeviceInfo.model(null).replace("\"", "'")
        val id = deviceId?.takeIf { it.isNotBlank() }?.replace("\"", "'") ?: device
        return "MediaBrowser Client=\"" + CLIENT_NAME + "\", Device=\"" + device +
            "\", DeviceId=\"" + id + "\", Version=\"" + DeviceInfo.clientVersion(null) + "\""
    }
}

/**
 * 60 秒内存缓存：设置页每打开一次就问一次，只有超过 [TTL_MS] 或者服务器/账号换了才真的再发请求。
 *
 * 失败也记时间戳 —— 一台连不上的服务器不该被每开一次设置页就撞一次 8 秒超时。
 * 只缓存内存里的一个值：这里没有任何落盘行为，进程重启后自然重新问一次。
 */
internal object ServerCountsCache {

    private const val TTL_MS = 60_000L

    private val lock = Mutex()
    private var key: String = ""
    private var at: Long = 0L
    private var value: ServerCounts? = null

    suspend fun counts(
        apiBase: String,
        token: String?,
        userId: String?,
        deviceId: String?,
    ): ServerCounts? {
        val cacheKey = listOf(apiBase.trim(), userId.orEmpty(), deviceId.orEmpty(), token.orEmpty())
            .joinToString("|")
        val now = System.currentTimeMillis()
        lock.withLock {
            if (cacheKey == key && now - at in 0 until TTL_MS) return value
        }
        val fetched = ServerCountsApi.fetch(apiBase, token, userId, deviceId)
        lock.withLock {
            key = cacheKey
            at = System.currentTimeMillis()
            value = fetched
        }
        return fetched
    }
}
