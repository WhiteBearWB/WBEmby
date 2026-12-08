package com.whitebear.emby.support

import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.EmbyRepository
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.SessionStore
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.core.model.PlaybackInfoResponse
import com.whitebear.emby.core.model.PublicSystemInfo
import com.whitebear.emby.core.model.UserData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Shared access to the real mock Emby server that the integration tests talk to. */
object MockEmby {
    const val BASE = "http://127.0.0.1:8096"
    const val USER = "u1"
    const val PASSWORD = "123456"
    const val TOKEN = "mock-token-123"

    private val healthClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    fun requireRunning() {
        val reachable = try {
            healthClient.newCall(Request.Builder().url("$BASE/health").build()).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
        check(reachable) { "Mock Emby 未运行：先执行 tools/mock-emby/start.ps1（$BASE/health 无响应）" }
    }

    fun projectRoot(): File {
        var dir: File = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            if (File(dir, "tools/mock-emby/state").isDirectory) return dir
            dir = dir.parentFile ?: break
        }
        error("找不到项目根目录（缺少 tools/mock-emby/state）")
    }

    fun sessionsLog(): File = File(projectRoot(), "tools/mock-emby/state/sessions.jsonl")
}

/** JVM stand-in for the DataStore-backed store: the real one needs an Android Context. */
class InMemorySessionStore(private val device: String = "jvm-test-device") : SessionStore {
    private val state = MutableStateFlow<Session?>(null)
    private val serverList = MutableStateFlow<List<SavedServer>>(emptyList())
    override val session: StateFlow<Session?> = state
    override val servers: StateFlow<List<SavedServer>> = serverList

    override suspend fun save(session: Session) {
        state.value = session
        val fresh = SavedServer(
            address = session.serverUrl,
            apiBase = session.apiBase,
            name = session.serverName,
            version = session.serverVersion,
            userName = session.userName,
            userId = session.userId,
            token = session.token,
            lastUsedAt = serverList.value.size.toLong() + 1,
        )
        serverList.value = listOf(fresh) + serverList.value.filterNot { it.apiBase == fresh.apiBase }
    }

    override suspend fun clear() { state.value = null }

    override suspend fun switchTo(apiBase: String): Boolean {
        val target = serverList.value.firstOrNull { it.apiBase == apiBase } ?: return false
        val token = target.token?.takeIf { it.isNotBlank() } ?: return false
        state.value = Session(
            serverUrl = target.address.ifBlank { target.apiBase },
            apiBase = target.apiBase,
            token = token,
            userId = target.userId.orEmpty(),
            userName = target.userName.orEmpty(),
            serverName = target.name,
            serverVersion = target.version,
            deviceId = device,
        )
        return true
    }

    override suspend fun forget(apiBase: String) {
        serverList.value = serverList.value.filterNot { it.apiBase == apiBase }
    }

    override suspend fun deviceId(): String = device
}

/** Repository whose reporting calls always fail, used to prove ProgressReporter never surfaces errors. */
class FailingReportRepository : EmbyRepository {
    var attempts = 0
        private set

    override suspend fun reportPlaying(itemId: String, playSessionId: String, positionTicks: Long, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long) = boom()
    override suspend fun reportProgress(itemId: String, playSessionId: String, positionTicks: Long, isPaused: Boolean, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long, nextEpisodeIds: List<String>, eventName: String) = boom()
    override suspend fun reportStopped(itemId: String, playSessionId: String, positionTicks: Long, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long, playedToCompletion: Boolean) = boom()

    private fun boom(): Nothing {
        attempts++
        throw EmbyException("模拟网络故障")
    }

    override suspend fun probeServer(address: String): PublicSystemInfo = unsupported()
    override suspend fun login(address: String, username: String, password: String): Session = unsupported()
    override suspend fun logout() = unsupported()
    override suspend fun views(): List<ItemDto> = unsupported()
    override suspend fun resume(limit: Int): List<ItemDto> = unsupported()
    override suspend fun latest(parentId: String?, limit: Int): List<ItemDto> = unsupported()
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
    ): ItemsResult = unsupported()

    override suspend fun personItems(personId: String, startIndex: Int, limit: Int): ItemsResult = unsupported()

    override suspend fun item(itemId: String): ItemDto = unsupported()
    override suspend fun seasons(seriesId: String): List<ItemDto> = unsupported()
    override suspend fun episodes(seriesId: String, seasonId: String?): List<ItemDto> = unsupported()
    override suspend fun nextUp(seriesId: String, limit: Int): List<ItemDto> = unsupported()
    override suspend fun setPlayed(itemId: String, played: Boolean): UserData? = unsupported()
    override suspend fun setFavorite(itemId: String, favorite: Boolean): UserData? = unsupported()
    override suspend fun playbackInfo(itemId: String, mediaSourceId: String?): PlaybackInfoResponse = unsupported()
    override fun imageUrl(itemId: String, imageType: String, tag: String?, maxWidth: Int?, maxHeight: Int?): String? = unsupported()
    override fun imageUrlFor(item: ItemDto, imageType: String, maxWidth: Int?, maxHeight: Int?): String? = unsupported()

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by this test")
}

/**
 * Repository whose reporting calls are refused by the server with a specific status code
 * (423 播放设备/并发受限, 429 限流) — the shape ProgressReporter must short-circuit on.
 */
class BlockedReportRepository(private val statusCode: Int) : EmbyRepository {
    var attempts = 0
        private set

    override suspend fun reportPlaying(itemId: String, playSessionId: String, positionTicks: Long, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long) = boom()
    override suspend fun reportProgress(itemId: String, playSessionId: String, positionTicks: Long, isPaused: Boolean, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long, nextEpisodeIds: List<String>, eventName: String) = boom()
    override suspend fun reportStopped(itemId: String, playSessionId: String, positionTicks: Long, playMethod: String, mediaSourceId: String?, playbackRate: Double, runTimeTicks: Long, playedToCompletion: Boolean) = boom()

    private fun boom(): Nothing {
        attempts++
        throw EmbyException("模拟限流", statusCode)
    }

    override suspend fun probeServer(address: String): PublicSystemInfo = unsupported()
    override suspend fun login(address: String, username: String, password: String): Session = unsupported()
    override suspend fun logout() = unsupported()
    override suspend fun views(): List<ItemDto> = unsupported()
    override suspend fun resume(limit: Int): List<ItemDto> = unsupported()
    override suspend fun latest(parentId: String?, limit: Int): List<ItemDto> = unsupported()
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
    ): ItemsResult = unsupported()

    override suspend fun personItems(personId: String, startIndex: Int, count: Int): ItemsResult = unsupported()
    override suspend fun item(itemId: String): ItemDto = unsupported()
    override suspend fun seasons(seriesId: String): List<ItemDto> = unsupported()
    override suspend fun episodes(seriesId: String, seasonId: String?): List<ItemDto> = unsupported()
    override suspend fun nextUp(seriesId: String, limit: Int): List<ItemDto> = unsupported()
    override suspend fun setPlayed(itemId: String, played: Boolean): UserData? = unsupported()
    override suspend fun setFavorite(itemId: String, favorite: Boolean): UserData? = unsupported()
    override suspend fun playbackInfo(itemId: String, mediaSourceId: String?): PlaybackInfoResponse = unsupported()
    override fun imageUrl(itemId: String, imageType: String, tag: String?, maxWidth: Int?, maxHeight: Int?): String? = unsupported()
    override fun imageUrlFor(item: ItemDto, imageType: String, maxWidth: Int?, maxHeight: Int?): String? = unsupported()

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by this test")
}