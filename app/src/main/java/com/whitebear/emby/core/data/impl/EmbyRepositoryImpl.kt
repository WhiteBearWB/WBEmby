package com.whitebear.emby.core.data.impl

import android.content.Context
import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.EmbyRepository
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.SessionEvents
import com.whitebear.emby.core.data.currentPlaybackPrefsOrNull
import com.whitebear.emby.core.data.playbackInfoRequest
import com.whitebear.emby.core.data.SessionStore
import com.whitebear.emby.core.model.AuthResult
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.core.model.PlaybackInfoResponse
import com.whitebear.emby.core.model.PublicSystemInfo
import com.whitebear.emby.core.model.UserData
import com.whitebear.emby.core.net.DeviceInfo
import com.whitebear.emby.core.net.EmbyHttp
import com.whitebear.emby.core.net.EmbyTransport
import com.whitebear.emby.core.net.ImageCacheConfig
import com.whitebear.emby.core.net.RELOGIN_LOG_TAG
import com.whitebear.emby.core.net.ResponseCache
import com.whitebear.emby.core.net.SilentRelogin
import com.whitebear.emby.core.net.ServerAddress
import com.whitebear.emby.core.net.WbLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Fields every list request asks for: posters, blurbs, badges, progress and episode counts.
private const val ITEM_FIELDS =
    "PrimaryImageAspectRatio,Overview,Genres,ProductionYear,OfficialRating,CommunityRating,UserData,RunTimeTicks,ChildCount"

/**
 * Per-candidate budget: a public port that silently drops packets must not hold the connect screen for
 * the client's 15s/30s defaults. Four candidates x 4s is the worst case any user can observe.
 */
private const val PROBE_TIMEOUT_MS = 4_000L

/** PlaybackInfo 的日志与播放器同 tag，logcat 里一条 grep 就能排出请求-响应对。 */
private const val PLAYBACK_LOG_TAG = "Player"

private val IMAGE_QUERY = listOf(
    "Fields" to ITEM_FIELDS as String?,
    "ImageTypeLimit" to "1",
    "EnableImageTypes" to "Primary,Backdrop,Thumb",
)

/**
 * Real Emby 4.x repository over OkHttp.
 *
 * [context] may be null: it only provides the HTTP/image disk caches, the reported device model and
 * the client version, none of which are needed when the class is driven from JVM unit tests.
 * [initialSession] lets a test start already logged in.
 */
class EmbyRepositoryImpl(
    context: Context?,
    private val sessionStore: SessionStore,
    initialSession: Session? = null,
    /**
     * 码率档来源（A1）。App 里不传 —— 默认读 [currentPlaybackPrefsOrNull]，JVM 单测里没有
     * ServiceLocator 时退回 [PlaybackPrefs] 的默认值（40 Mbps 档），所以默认请求体不依赖初始化顺序。
     */
    private val prefsProvider: () -> PlaybackPrefs = { currentPlaybackPrefsOrNull() ?: PlaybackPrefs() },
) : EmbyRepository {
    private val appContext: Context? = context?.applicationContext

    /**
     * Read-only list/detail responses. Playback, progress and play-state calls deliberately bypass it:
     * they must reach the server every time (see [cachedGet] callers).
     */
    private val cache = ResponseCache(ResponseCache.directoryFor(appContext?.cacheDir))

    init {
        // Coil's singleton is normally configured in the Application class, which is outside this module;
        // installing it here is the one place that always runs before the first image request. Idempotent,
        // and a no-op when there is no Context (JVM tests).
        appContext?.let { ImageCacheConfig.install(it) }
    }

    /**
     * D2：401 → 静默重登。冷却（30s）与并发合流都关在 [SilentRelogin] 里，这里只提供两个动作：
     * "用存下来的用户名口令重登一次"（[silentRelogin]）和"重登也不成就登出"（[expireSession]）。
     */
    private val relogin = SilentRelogin(
        perform = { silentRelogin() },
        onGiveUp = { expireSession() },
    )

    private val transport = EmbyTransport(
        // 每次请求都问一次 EmbyHttp：改代理后下一个请求就生效（client 已改成 provider）。
        client = { EmbyHttp.client(appContext?.cacheDir) },
        deviceName = DeviceInfo.model(appContext),
        clientVersion = DeviceInfo.clientVersion(appContext),
        deviceIdProvider = { resolveDeviceId() },
        tokenProvider = { currentSession()?.token?.takeIf { it.isNotBlank() } },
        relogin = relogin,
    )

    @Volatile
    private var fallbackSession: Session? = initialSession

    @Volatile
    private var cachedApiBase: String? = initialSession?.apiBase

    /**
     * PublicSystemInfo.Id，只用于日志（PlaybackInfo 那一行）。会话里不持久化 ServerId，
     * 所以记最后一次探测/登录看到的那个值：排查 400 时要能一眼看出问的是哪台服务器。
     */
    @Volatile
    private var cachedServerId: String = ""

    /**
     * PlaybackInfo 的并发闸门。
     *
     * 同一时刻只允许一个请求在飞：详情页预取 / 播放器装载 / 连点两次播放撞在一起时，
     * 后来者等锁并复用先到者的响应 —— 也就是同一个 PlaySessionId。
     * 串行的两次调用照旧各问一次服务器（RepositoryCacheTest.playbackCallsAreNeverCached 断言），
     * 这里合并的只是重叠的那部分。
     */
    private val playbackInfoLock = Mutex()
    private var playbackInfoEpoch = 0L

    /** 正在飞的请求：itemId + epoch。等锁的人在进锁前读一次，据此判断能不能复用。 */
    @Volatile
    private var playbackInfoInFlight: Pair<String, Long>? = null

    /** 最近一次完成的响应：epoch + itemId + 响应本身。 */
    @Volatile
    private var playbackInfoLast: Triple<Long, String, PlaybackInfoResponse>? = null

    override suspend fun probeServer(address: String): PublicSystemInfo {
        var lastError: EmbyException? = null
        // A bare host also gets the https/443 pair; a spelled-out scheme or port never does.
        for (candidate in ServerAddress.probeCandidates(address)) {
            try {
                val text = transport.get(
                    candidate,
                    "/System/Info/Public",
                    withToken = false,
                    timeoutMs = PROBE_TIMEOUT_MS,
                )
                val info = EmbyHttp.json.decodeFromString(PublicSystemInfo.serializer(), text)
                cachedApiBase = candidate
                info.id?.takeIf { it.isNotBlank() }?.let { cachedServerId = it }
                return info
            } catch (e: EmbyException) {
                lastError = e
            }
        }
        throw EmbyException(ServerAddress.INVALID_SERVER_MESSAGE, 0, lastError)
    }

    override suspend fun login(address: String, username: String, password: String): Session {
        val info = probeServer(address)
        val base = cachedApiBase ?: throw EmbyException(ServerAddress.INVALID_SERVER_MESSAGE)
        val auth = authenticate(base, username, password)
        auth.serverId?.takeIf { it.isNotBlank() }?.let { cachedServerId = it }
        val token = auth.accessToken?.takeIf { it.isNotBlank() }
            ?: throw EmbyException("服务器没有返回访问令牌，请确认这是 Emby 4.x 服务器")
        val user = auth.user ?: throw EmbyException("服务器没有返回用户信息")
        val session = Session(
            // The origin we actually reached -- a bare host may have resolved to https.
            serverUrl = originOf(base),
            apiBase = base,
            token = token,
            userId = user.id,
            userName = user.name?.takeIf { it.isNotBlank() } ?: username,
            serverName = info.serverName.orEmpty(),
            serverVersion = info.version.orEmpty(),
            deviceId = resolveDeviceId(),
        )
        fallbackSession = session
        sessionStore.save(session)
        // D2：口令是静默重登唯一的凭据（Emby 没有 refresh token），所以它跟着这条服务器记录保存。
        runCatching { sessionStore.rememberPassword(base, password) }
        return session
    }

    /**
     * `POST /Users/AuthenticateByName` — the one place a password is turned into a token.
     *
     * `withToken = false` keeps the 401 path out of it: a wrong password here is an answer, not an
     * expired session, and must never start a re-login loop.
     */
    private suspend fun authenticate(base: String, username: String, password: String): AuthResult {
        val payload = buildJsonObject {
            put("Username", username)
            put("Pw", password)
        }.toString()
        val text = transport.post(base, "/Users/AuthenticateByName", body = payload, withToken = false)
        return EmbyHttp.json.decodeFromString(AuthResult.serializer(), text)
    }

    /**
     * One silent re-login with the saved credentials (D2). True = a fresh token is in place.
     *
     * Every failure mode (no saved password, server refuses, network down) returns false and lets
     * [SilentRelogin] decide — it will not retry inside its cooldown and then hands over to [expireSession].
     */
    private suspend fun silentRelogin(): Boolean {
        val current = currentSession() ?: return false
        val base = current.apiBase.takeIf { it.isNotBlank() } ?: return false
        val userName = current.userName.takeIf { it.isNotBlank() } ?: return false
        val password = runCatching { sessionStore.password(base) }.getOrNull()
        if (password.isNullOrEmpty()) {
            WbLog.warn(RELOGIN_LOG_TAG, "401 重登：没有保存的口令，跳过重登")
            return false
        }
        val auth = runCatching { authenticate(base, userName, password) }.getOrNull() ?: return false
        val token = auth.accessToken?.takeIf { it.isNotBlank() } ?: return false
        val refreshed = current.copy(
            token = token,
            userId = auth.user?.id?.takeIf { it.isNotBlank() } ?: current.userId,
            userName = auth.user?.name?.takeIf { it.isNotBlank() } ?: current.userName,
        )
        fallbackSession = refreshed
        runCatching { sessionStore.save(refreshed) }
        return true
    }

    /**
     * The 401 is final: drop the login, forget the cached rows and let the UI go back to the server page.
     * The server record (with its lines and its token) stays, so switching back is one tap.
     */
    private suspend fun expireSession() {
        WbLog.warn(RELOGIN_LOG_TAG, "401 重登：失败，登出并回服务器页")
        fallbackSession = null
        runCatching { sessionStore.clear() }
        cache.clear()
        SessionEvents.notifyExpired()
    }

    override suspend fun logout() {
        fallbackSession = null
        sessionStore.clear()
        // The next login may be a different user on the same server: never hand them this user's rows.
        cache.clear()
    }

    /** Drops every cached list/detail response (memory and disk); exposed for a "clear cache" action. */
    fun clearCache() {
        cache.clear()
    }

    override suspend fun views(): List<ItemDto> = itemsResult("/Users/${userId()}/Views").items

    override suspend fun resume(limit: Int): List<ItemDto> = itemsResult(
        "/Users/${userId()}/Items/Resume",
        listOf("Limit" to limit.toString(), "Recursive" to "true"),
    ).items

    override suspend fun latest(parentId: String?, limit: Int): List<ItemDto> {
        val query = mutableListOf<Pair<String, String?>>("Limit" to limit.toString())
        if (!parentId.isNullOrBlank()) query += "ParentId" to parentId
        val text = cachedGet("/Users/${userId()}/Items/Latest", query + IMAGE_QUERY)
        if (text.isBlank()) return emptyList()
        // Emby 4.8.11 answers with a bare array (verified against a live server); tolerate the wrapped
        // form too so a differently configured server can't break the home row.
        if (text.trimStart().startsWith("{")) {
            return EmbyHttp.json.decodeFromString(ItemsResult.serializer(), text).items
        }
        return EmbyHttp.json.decodeFromString(ListSerializer(ItemDto.serializer()), text)
    }

    override suspend fun items(
        parentId: String?,
        includeItemTypes: List<String>,
        recursive: Boolean,
        sortBy: String,
        sortOrder: String,
        startIndex: Int,
        limit: Int,
        searchTerm: String?,
        filters: List<String>,
    ): ItemsResult {
        val query = mutableListOf<Pair<String, String?>>()
        if (!parentId.isNullOrBlank()) query += "ParentId" to parentId
        if (includeItemTypes.isNotEmpty()) query += "IncludeItemTypes" to includeItemTypes.joinToString(",")
        query += "Recursive" to recursive.toString()
        query += "SortBy" to sortBy
        query += "SortOrder" to sortOrder
        query += "StartIndex" to startIndex.toString()
        if (limit > 0) query += "Limit" to limit.toString()
        if (!searchTerm.isNullOrBlank()) query += "SearchTerm" to searchTerm
        if (filters.isNotEmpty()) query += "Filters" to filters.joinToString(",")
        return itemsResult("/Users/${userId()}/Items", query)
    }

    override suspend fun personItems(personId: String, startIndex: Int, limit: Int): ItemsResult =
        itemsResult(
            "/Users/${userId()}/Items",
            listOf(
                "PersonIds" to personId,
                "Recursive" to "true",
                "IncludeItemTypes" to "Movie,Series",
                "SortBy" to "ProductionYear",
                "SortOrder" to "Descending",
                "StartIndex" to startIndex.toString(),
                "Limit" to limit.toString(),
            ),
        )

    override suspend fun item(itemId: String): ItemDto {
        val text = cachedGet("/Users/${userId()}/Items/$itemId", IMAGE_QUERY)
        return EmbyHttp.json.decodeFromString(ItemDto.serializer(), text)
    }

    override suspend fun seasons(seriesId: String): List<ItemDto> =
        itemsResult("/Shows/$seriesId/Seasons", listOf("UserId" to userId())).items

    override suspend fun episodes(seriesId: String, seasonId: String?): List<ItemDto> {
        val query = mutableListOf<Pair<String, String?>>("UserId" to userId())
        if (!seasonId.isNullOrBlank()) query += "SeasonId" to seasonId
        return itemsResult("/Shows/$seriesId/Episodes", query).items
    }

    override suspend fun nextUp(seriesId: String, limit: Int): List<ItemDto> {
        try {
            val upcoming = itemsResult(
                "/Shows/$seriesId/NextUp",
                listOf("UserId" to userId(), "Limit" to limit.toString()),
            ).items
            if (upcoming.isNotEmpty()) return upcoming
        } catch (e: EmbyException) {
            // /Shows/{id}/NextUp answers 404 on the mock AND on the live 4.8.11 server (even for a real
            // series), so degrading to "first unplayed episode" is the normal path, not an edge case.
        }
        return runCatching {
            episodes(seriesId).filter { it.userData?.played != true }.take(limit.coerceAtLeast(1))
        }.getOrDefault(emptyList())
    }

    override suspend fun setPlayed(itemId: String, played: Boolean): UserData? {
        val result = userDataMutation(if (played) "POST" else "DELETE", "/Users/${userId()}/PlayedItems/$itemId")
        // Marking watched rewrites UserData on the home rows (resume/latest), the library lists and the
        // detail page, so every cached document is stale now. Clearing is cheaper than a per-endpoint map
        // of "which list does this item appear in", and the next read refills only what is on screen.
        cache.clear()
        return result
    }

    override suspend fun setFavorite(itemId: String, favorite: Boolean): UserData? {
        val result = userDataMutation(
            if (favorite) "POST" else "DELETE",
            "/Users/${userId()}/FavoriteItems/$itemId",
        )
        // Same reasoning as [setPlayed]: the favorite flag rides along in every cached UserData blob.
        cache.clear()
        return result
    }

    /**
     * 取播放信息。
     *
     * 三件事在这里落地：
     *  1. body 里补齐 UserId / MaxStreamingBitrate（早期版本只发 DeviceProfile，
     *     服务器看不见是谁在播，某些部署上直接 400 或给出不可用的源）；
     *  2. 同一 itemId 的**并发**调用串行化并复用同一个 PlaySessionId，
     *     不会出现「流地址来自 A、进度上报用 B」；
     *  3. 完整请求 URL（去 token 由调用方处理）＋ userId/serverId 记一行 tag=Player 的日志，
     *     和播放器侧的日志能直接对上；
     *  4. [mediaSourceId] 非空时按这一版取（转码 / 直连重封装的地址是服务器按版本生成的），
     *     为空时请求与改前逐字节一致 —— 构造在纯函数 [playbackInfoRequest] 里。
     */
    override suspend fun playbackInfo(itemId: String, mediaSourceId: String?): PlaybackInfoResponse {
        if (itemId.isBlank()) {
            WbLog.warn(PLAYBACK_LOG_TAG, "播放信息请求被拒绝：itemId 为空")
            throw EmbyException("缺少条目 ID，无法获取播放信息")
        }
        val wantedSourceId = mediaSourceId?.takeIf { it.isNotBlank() }
        // 并发闸门的键带上 mediaSourceId：带版本与不带版本是**两次不同的请求**（服务器会按不同版本
        // 生成地址），不能让后到的那次复用前一次的结果。不带版本时键仍是 itemId，行为与改前一致。
        val gateKey = if (wantedSourceId == null) itemId else itemId + "#" + wantedSourceId
        // 进锁前先看一眼：此刻是否有同键的请求在飞。有就说明这次是并发重复，等它并复用结果。
        val inFlightEpoch = playbackInfoInFlight?.takeIf { it.first == gateKey }?.second
        return playbackInfoLock.withLock {
            val last = playbackInfoLast
            if (inFlightEpoch != null && last != null && last.first >= inFlightEpoch && last.second == gateKey) {
                WbLog.warn(
                    PLAYBACK_LOG_TAG,
                    "播放信息复用并发结果：itemId=" + itemId + " playSessionId=" + last.third.playSessionId.orEmpty(),
                )
                return@withLock last.third
            }
            val uid = userId()
            val epoch = ++playbackInfoEpoch
            playbackInfoInFlight = gateKey to epoch
            try {
                // 查询串与请求体都在纯函数里（[playbackInfoRequest]）：不带 mediaSourceId 时请求与改前逐字节一致。
                val request = playbackInfoRequest(uid, prefsProvider().maxVideoBitrateMbps, wantedSourceId)
                val path = "/Items/$itemId/PlaybackInfo"
                WbLog.warn(
                    PLAYBACK_LOG_TAG,
                    "播放信息请求：itemId=" + itemId + " userId=" + uid +
                        " serverId=" + cachedServerId.ifBlank { "(未探测)" } +
                        " playSessionId=(等待服务器分配)" +
                        (if (wantedSourceId == null) "" else " mediaSourceId=" + wantedSourceId) +
                        " url=" + transport.requestUrl(apiBase(), path, request.query),
                )
                val text = try {
                    transport.post(apiBase(), path, request.query, request.body)
                } catch (e: EmbyException) {
                    WbLog.warn(
                        PLAYBACK_LOG_TAG,
                        "播放信息失败：itemId=" + itemId + " http=" + e.statusCode + " msg=" + e.message,
                    )
                    throw e
                }
                val info = EmbyHttp.json.decodeFromString(PlaybackInfoResponse.serializer(), text)
                playbackInfoLast = Triple(epoch, gateKey, info)
                info
            } finally {
                playbackInfoInFlight = null
            }
        }
    }

    override suspend fun reportPlaying(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double,
        runTimeTicks: Long,
    ) {
        transport.post(
            apiBase(),
            "/Sessions/Playing",
            body = progressBody(
                itemId = itemId,
                playSessionId = playSessionId,
                positionTicks = positionTicks,
                isPaused = false,
                playMethod = playMethod,
                mediaSourceId = mediaSourceId,
                playbackRate = playbackRate,
                runTimeTicks = runTimeTicks,
            ),
        )
    }

    override suspend fun reportProgress(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        isPaused: Boolean,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double,
        runTimeTicks: Long,
        nextEpisodeIds: List<String>,
        eventName: String,
    ) {
        transport.post(
            apiBase(),
            "/Sessions/Playing/Progress",
            body = progressBody(
                itemId = itemId,
                playSessionId = playSessionId,
                positionTicks = positionTicks,
                isPaused = isPaused,
                playMethod = playMethod,
                mediaSourceId = mediaSourceId,
                playbackRate = playbackRate,
                runTimeTicks = runTimeTicks,
                nextEpisodeIds = nextEpisodeIds,
                eventName = eventName,
            ),
        )
    }

    override suspend fun reportStopped(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double,
        runTimeTicks: Long,
        playedToCompletion: Boolean,
    ) {
        transport.post(
            apiBase(),
            "/Sessions/Playing/Stopped",
            body = progressBody(
                itemId = itemId,
                playSessionId = playSessionId,
                positionTicks = positionTicks,
                isPaused = true,
                playMethod = playMethod,
                mediaSourceId = mediaSourceId,
                playbackRate = playbackRate,
                runTimeTicks = runTimeTicks,
                playedToCompletion = playedToCompletion,
            ),
        )
    }

    override fun imageUrl(
        itemId: String,
        imageType: String,
        tag: String?,
        maxWidth: Int?,
        maxHeight: Int?,
    ): String? {
        if (itemId.isBlank() || imageType.isBlank()) return null
        val session = currentSession() ?: return null
        val base = apiBaseOrNull() ?: return null
        val builder = "$base/Items/$itemId/Images/$imageType".toHttpUrlOrNull()?.newBuilder() ?: return null
        // The tag is only a cache key: a live 4.8 server serves /Images/Primary without it, so a
        // missing tag means "ask anyway", never "no image".
        if (!tag.isNullOrBlank()) builder.addQueryParameter("tag", tag)
        if (maxWidth != null && maxWidth > 0) builder.addQueryParameter("maxWidth", maxWidth.toString())
        if (maxHeight != null && maxHeight > 0) builder.addQueryParameter("maxHeight", maxHeight.toString())
        builder.addQueryParameter("quality", "90")
        builder.addQueryParameter("api_key", session.token)
        return builder.build().toString()
    }

    override fun imageUrlFor(
        item: ItemDto,
        imageType: String,
        maxWidth: Int?,
        maxHeight: Int?,
    ): String? {
        val type = imageType.takeIf { it.isNotBlank() } ?: "Primary"
        val ownTag = item.imageTagFor(type)

        // Logo is the one type with no "ask anyway" fallback: a missing Logo tag means the server has no
        // logo at all, and /Images/Logo would answer 404 into an empty box. Null lets the caller hide it.
        if (type.equals("Logo", ignoreCase = true)) {
            return ownTag?.takeIf { it.isNotBlank() }?.let { imageUrl(item.id, type, it, maxWidth, maxHeight) }
        }

        if (!ownTag.isNullOrBlank()) return imageUrl(item.id, type, ownTag, maxWidth, maxHeight)

        // Episodes rarely own artwork: real 4.8 lists them with SeriesId/SeasonId and no ImageTags,
        // so ask the parent series instead of rendering an empty card.
        if (item.type == "Episode" || !item.seriesId.isNullOrBlank()) {
            val seriesId = item.seriesId?.takeIf { it.isNotBlank() } ?: return null
            return imageUrl(seriesId, type, null, maxWidth, maxHeight)
        }
        return imageUrl(item.id, type, null, maxWidth, maxHeight)
    }

    // ------------------------------------------------------------------ internals

    /** Image tag the item carries for [type]; [ItemDto.backdropImageTags] is the fallback for backdrops. */
    private fun ItemDto.imageTagFor(type: String): String? = when (type.lowercase()) {
        "primary", "poster" -> imageTags?.primary
        "backdrop", "background", "art" -> imageTags?.backdrop ?: backdropImageTags.firstOrNull()
        "thumb" -> imageTags?.thumb
        "logo" -> imageTags?.logo
        else -> null
    }

    private fun originOf(base: String): String =
        if (base.endsWith("/emby", ignoreCase = true)) base.dropLast("/emby".length) else base

    private fun currentSession(): Session? =
        sessionStore.session.value ?: fallbackSession

    private fun apiBaseOrNull(): String? =
        currentSession()?.apiBase?.takeIf { it.isNotBlank() }
            ?: cachedApiBase?.takeIf { it.isNotBlank() }

    private fun apiBase(): String =
        apiBaseOrNull() ?: throw EmbyException("还没有连接到服务器，请先连接服务器")

    private fun userId(): String =
        currentSession()?.userId?.takeIf { it.isNotBlank() }
            ?: throw EmbyException("登录已过期，请重新登录")

    private suspend fun resolveDeviceId(): String {
        currentSession()?.deviceId?.takeIf { it.isNotBlank() }?.let { return it }
        return sessionStore.deviceId()
    }

    private suspend fun itemsResult(
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
    ): ItemsResult {
        val text = cachedGet(path, query + IMAGE_QUERY)
        return EmbyHttp.json.decodeFromString(ItemsResult.serializer(), text)
    }

    /**
     * GET through [cache]: a fresh body is served without touching the network, otherwise the response is
     * fetched and stored. Only read-only list/detail endpoints go through here -- PlaybackInfo, Sessions/Playing,
     * PlayedItems and FavoriteItems must always hit the server, because their answers drive playback and
     * reflect a state that just changed.
     */
    private suspend fun cachedGet(
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
    ): String {
        val base = apiBase()
        val url = transport.requestUrl(base, path, query)
        cache.get(url)?.let { return it }
        val body = transport.get(base, path, query)
        // An empty body is a valid Emby answer ("nothing here"); caching it would freeze an empty row
        // until the TTL ran out for no gain.
        if (body.isNotBlank()) cache.put(url, body)
        return body
    }

    private suspend fun userDataMutation(method: String, path: String): UserData? {
        val text = if (method == "DELETE") transport.delete(apiBase(), path)
        else transport.post(apiBase(), path, body = "{}")
        if (text.isBlank()) return null
        return runCatching { EmbyHttp.json.decodeFromString(UserData.serializer(), text) }.getOrNull()
    }

    /**
     * 一条 `/Sessions/Playing*` 上报的 body（A3）。
     *
     * 前七个字段是 1.x 就有的，顺序也没动；新字段追加在后面，并且**只在有真值时才写**：
     *  - PlaybackRate：倍速，1.0 也照写（客户端一直知道这个值）；
     *  - RunTimeTicks：片长，<= 0 = 未知 → 省略；
     *  - NowPlayingQueue：剧集才有的下一集 id 列表，空 → 省略；
     *  - EventName：进度事件名，空 → 省略；
     *  - PlayedToCompletion：只有 Stop 传（null = 不是 Stop），看到片尾 = true。
     * 于是"老调用点不带新参数"时 body 与 1.x 逐字节一致，见 ProgressReportBodyTest。
     */
    private fun progressBody(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        isPaused: Boolean,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
        nextEpisodeIds: List<String> = emptyList(),
        eventName: String = "",
        playedToCompletion: Boolean? = null,
    ): String = buildJsonObject {
        put("ItemId", itemId)
        put("PlaySessionId", playSessionId)
        put("PositionTicks", JsonPrimitive(positionTicks))
        put("CanSeek", true)
        put("IsPaused", isPaused)
        put("IsMuted", false)
        if (playMethod.isNotBlank()) put("PlayMethod", playMethod)
        if (!mediaSourceId.isNullOrBlank()) put("MediaSourceId", mediaSourceId)
        if (playbackRate > 0.0) put("PlaybackRate", playbackRate)
        if (runTimeTicks > 0L) put("RunTimeTicks", JsonPrimitive(runTimeTicks))
        if (nextEpisodeIds.isNotEmpty()) {
            putJsonArray("NowPlayingQueue") {
                for (id in nextEpisodeIds.filter { it.isNotBlank() }) addJsonObject { put("Id", id) }
            }
        }
        if (eventName.isNotBlank()) put("EventName", eventName)
        if (playedToCompletion != null) put("PlayedToCompletion", playedToCompletion)
    }.toString()

}