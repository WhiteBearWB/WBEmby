package com.whitebear.emby.core.data.impl

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.whitebear.emby.core.data.MAIN_LINE
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.ServerLine
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.SessionStore
import com.whitebear.emby.core.data.directEndpoints
import com.whitebear.emby.core.data.lineSwitchLog
import com.whitebear.emby.core.data.usesEndpoint
import com.whitebear.emby.core.net.DirectHosts
import com.whitebear.emby.core.net.WbLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "wb_session")

private val DEVICE_ID_KEY = stringPreferencesKey(StoreCodec.DEVICE_ID)
private val SERVERS_KEY = stringPreferencesKey(StoreCodec.SERVERS_JSON)

/** Bounded so a corrupted/slow file can never hold up app startup. */
private const val RESTORE_TIMEOUT_MS = 2_000L

/** Switches between lines and servers share the network log tag, so one grep shows the whole history. */
private const val LINE_LOG_TAG = "WbNet"

/** 设备 id 的读盘失败与"多出来的一台设备"是同一件事，单独一个 tag 好 grep。 */
private const val DEVICE_ID_LOG_TAG = "WbDeviceId"

/** 读盘重试次数：一次 DataStore 抖动不该直接变成"读不到存档"。 */
private const val DEVICE_ID_READ_ATTEMPTS = 2

/**
 * 设备 id 的取舍。**读盘失败 ≠ 没有存档**：前者只是"这一次读不到"，后者才是"这台机器上确实
 * 还没生成过 id"。
 *
 * 旧实现把两者混为一谈（`getOrNull()` → 生成新 id → 立刻写盘永久覆盖），于是 DataStore 抖动
 * 一次就换掉一个设备 id，服务器上永久多出一台设备 —— 用户看到的就是"播放设备太多"的 423。
 */
internal enum class DeviceIdPlan {
    /** 读到了存档：用它。 */
    USE_STORED,

    /** 读盘成功但确实没有存档（首次安装 / 清过数据）：生成并持久化。 */
    GENERATE_AND_PERSIST,

    /** 读盘失败：沿用内存里的 id（没有就是"未知"），**绝不**生成新 id，也绝不写盘。 */
    KEEP_UNPERSISTED,
}

internal fun deviceIdPlan(readFailed: Boolean, stored: String?): DeviceIdPlan = when {
    !readFailed && !stored.isNullOrBlank() -> DeviceIdPlan.USE_STORED
    !readFailed -> DeviceIdPlan.GENERATE_AND_PERSIST
    else -> DeviceIdPlan.KEEP_UNPERSISTED
}

/** `设备 id：读盘失败，本次沿用 <id|未知>（未重新生成）` */
internal fun deviceIdReadFailureLog(known: String?): String =
    "设备 id：读盘失败，本次沿用 " + (known?.takeIf { it.isNotBlank() } ?: "未知") + "（未重新生成）"

private fun Preferences.asStringMap(): Map<String, String?> =
    asMap().entries.associate { it.key.name to (it.value as? String) }

/**
 * Persists the login session, the stable device id and the list of remembered servers in DataStore
 * Preferences, so a relaunch lands on the home screen instead of the onboarding flow and the
 * server picker can switch between servers without a new login.
 *
 * The legacy single-session keys are still written (they are the cheapest way to keep one current
 * login) and are folded into [servers] on the first launch after the multi-server upgrade.
 *
 * D1 lives here too: each record owns its 备用线路 ([SavedServer.lines]) and which of them was used last
 * ([SavedServer.activeLine]); [switchTo] and [switchToLine] restore the session on that endpoint. The
 * 仅直连 lines are pushed into [DirectHosts] whenever the list changes, which is what keeps them out of
 * the proxy (D4).
 */
class SessionStoreImpl internal constructor(
    private val store: DataStore<Preferences>,
) : SessionStore {
    constructor(context: Context) : this(context.applicationContext.sessionDataStore)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<Session?>(null)
    private val serverState = MutableStateFlow<List<SavedServer>>(emptyList())
    private val deviceIdLock = Mutex()

    /** Serialises every read-modify-write of the current session and the server list. */
    private val writeLock = Mutex()

    @Volatile
    private var deviceIdCache: String? = null

    /**
     * [deviceIdCache] 是"读盘失败时凑出来的临时 id"：它只活在这个进程里，绝不写盘。
     * 为 true 时后续调用仍会重试读盘（磁盘恢复就换回真正的 id），并且 [persistSession] 跳过写盘 ——
     * 否则临时 id 会被当成真正的存档永久落盘，那正是"一次抖动 = 永久多一台设备"的成因。
     */
    @Volatile
    private var deviceIdEphemeral: Boolean = false

    override val session: StateFlow<Session?> = state
    override val servers: StateFlow<List<SavedServer>> = serverState

    init {
        // Restore synchronously: the first composition must already know whether the user is logged in.
        runCatching { runBlocking { withTimeoutOrNull(RESTORE_TIMEOUT_MS) { restore() } } }
        scope.launch { runCatching { ensureDeviceId() } }
        // No store.data collector on purpose: this instance is the only writer (DataStore refuses a second
        // instance on the same file), and a collector would re-apply a stale snapshot over a fresh write.
    }

    private suspend fun restore() {
        val prefs = store.data.first()
        deviceIdCache = prefs[DEVICE_ID_KEY]
        deviceIdEphemeral = false
        applyStored(prefs)
        // First launch after the upgrade: the file only knows the single legacy session.
        val legacy = state.value
        if (legacy != null && StoreCodec.decodeServers(prefs[SERVERS_KEY]).isEmpty()) {
            val migrated = listOf(StoreCodec.toSavedServer(legacy, System.currentTimeMillis()))
            serverState.value = migrated
            runCatching { store.edit { it[SERVERS_KEY] = StoreCodec.encodeServers(migrated) } }
        }
        syncDirectHosts(serverState.value)
    }

    private fun applyStored(prefs: Preferences) {
        val loaded = StoreCodec.decodeSession(prefs.asStringMap())
        val stored = StoreCodec.decodeServers(prefs[SERVERS_KEY])
        state.value = loaded
        serverState.value = when {
            stored.isNotEmpty() -> stored
            // A file from the pre-multi-server build: the current login is the one server we know of.
            loaded != null -> listOf(StoreCodec.toSavedServer(loaded, 0L))
            else -> emptyList()
        }
    }

    override suspend fun save(session: Session) {
        writeLock.withLock {
            val deviceId = ensureDeviceId()
            val effective = if (session.deviceId.isBlank()) session.copy(deviceId = deviceId) else session
            val servers = upsert(serverState.value, StoreCodec.toSavedServer(effective, System.currentTimeMillis()))
            persistSession(effective, servers, deviceId)
            state.value = effective
            serverState.value = servers
            syncDirectHosts(servers)
        }
    }

    override suspend fun clear() {
        writeLock.withLock {
            store.edit { prefs ->
                for (key in StoreCodec.sessionKeys()) prefs.remove(stringPreferencesKey(key))
                // The device id and the server list survive a logout: switching back needs no re-login
                // and the server keeps the same device record.
            }
            state.value = null
        }
    }

    override suspend fun switchTo(apiBase: String): Boolean = writeLock.withLock {
        val target = serverState.value.firstOrNull { it.apiBase == apiBase } ?: return@withLock false
        // No token (or nothing to switch to) means the caller must show the login screen.
        // StoreCodec.toSession already resolves the remembered line, so switching back uses the same
        // endpoint (and therefore the same RTT) the user left on.
        activate(target, target.activeLine, settledApiBase = "", forceSettled = false)
    }

    override suspend fun switchToLine(apiBase: String, line: Int, settledApiBase: String): Boolean =
        writeLock.withLock {
            val target = serverState.value.firstOrNull { it.apiBase == apiBase } ?: return@withLock false
            if (line != MAIN_LINE && line !in target.lines.indices) return@withLock false
            activate(target, line, settledApiBase, forceSettled = true)
        }

    /**
     * Restores [server]'s session on [line] and makes it the most recent record.
     *
     * [forceSettled] writes the endpoint the speed test actually measured into the line; a plain
     * [switchTo] keeps whatever was persisted (there is nothing new to measure).
     */
    private suspend fun activate(
        server: SavedServer,
        line: Int,
        settledApiBase: String,
        forceSettled: Boolean,
    ): Boolean {
        val settled = settledApiBase.trim()
        val withLine = server.copy(
            activeLine = line,
            lines = if (forceSettled && line != MAIN_LINE && settled.isNotEmpty()) {
                server.lines.mapIndexed { index, it -> if (index == line) it.copy(settledApiBase = settled) else it }
            } else {
                server.lines
            },
            lastUsedAt = System.currentTimeMillis(),
        )
        val deviceId = ensureDeviceId()
        val restored = StoreCodec.toSession(withLine, deviceId) ?: return false
        // Prepend + dedupe: the chosen server leads even when both timestamps land in the same millisecond.
        val servers = listOf(withLine) + serverState.value.filterNot { it.apiBase == server.apiBase }
        persistSession(restored, servers, deviceId)
        state.value = restored
        serverState.value = servers
        syncDirectHosts(servers)
        WbLog.warn(LINE_LOG_TAG, lineSwitchLog(withLine.name.ifBlank { withLine.address }, line))
        return true
    }

    override suspend fun forget(apiBase: String) {
        writeLock.withLock {
            val current = serverState.value
            val remaining = current.filterNot { it.apiBase == apiBase }
            if (remaining.size == current.size) return@withLock
            // Removing the server you are logged in to is a logout; removing any other is just a delete.
            val wasCurrent = state.value?.apiBase?.let { active ->
                current.firstOrNull { it.apiBase == apiBase }?.usesEndpoint(active) ?: false
            } ?: false
            store.edit { prefs ->
                prefs[SERVERS_KEY] = StoreCodec.encodeServers(remaining)
                if (wasCurrent) for (key in StoreCodec.sessionKeys()) prefs.remove(stringPreferencesKey(key))
            }
            serverState.value = remaining
            if (wasCurrent) state.value = null
            syncDirectHosts(remaining)
        }
    }

    override suspend fun replaceServers(servers: List<SavedServer>): Boolean = writeLock.withLock {
        val cleaned = servers
            .filter { it.apiBase.isNotBlank() }
            .distinctBy { it.apiBase }
            .sortedByDescending { it.lastUsedAt }
        // 只动服务器列表这一个键：当前会话（session.*）保持原样，导入配置不等于登出。
        store.edit { prefs -> prefs[SERVERS_KEY] = StoreCodec.encodeServers(cleaned) }
        serverState.value = cleaned
        syncDirectHosts(cleaned)
        true
    }

    override suspend fun deviceId(): String = ensureDeviceId()

    // ------------------------------------------------------------------ D1 备用线路

    override suspend fun addLine(apiBase: String, line: ServerLine): Boolean {
        if (!line.usable()) return false
        return mutateServer(apiBase) { server -> server.copy(lines = server.lines + line) }
    }

    override suspend fun removeLine(apiBase: String, index: Int): Boolean = mutateServer(apiBase) { server ->
        if (index !in server.lines.indices) return@mutateServer null
        val lines = server.lines.toMutableList().apply { removeAt(index) }
        server.copy(lines = lines, activeLine = afterRemove(server.activeLine, index))
    }

    override suspend fun moveLine(apiBase: String, index: Int, delta: Int): Boolean = mutateServer(apiBase) { server ->
        val target = index + delta
        if (index !in server.lines.indices || target !in server.lines.indices) return@mutateServer null
        val lines = server.lines.toMutableList()
        lines.add(target, lines.removeAt(index))
        server.copy(lines = lines, activeLine = afterMove(server.activeLine, index, target))
    }

    /** [activeLine] after removing [removed]: the removed line becomes "main", later lines shift down. */
    private fun afterRemove(active: Int, removed: Int): Int = when {
        active == removed -> MAIN_LINE
        active > removed -> active - 1
        else -> active
    }

    /** [activeLine] after moving [from] to [to] (the front-to-back move the picker performs). */
    private fun afterMove(active: Int, from: Int, to: Int): Int = when {
        active == from -> to
        from < active && active <= to -> active - 1
        to <= active && active < from -> active + 1
        else -> active
    }

    /** Read-modify-write of one record; null from [transform] means "nothing to do" (returns false). */
    private suspend fun mutateServer(apiBase: String, transform: (SavedServer) -> SavedServer?): Boolean =
        writeLock.withLock {
            val current = serverState.value
            val index = current.indexOfFirst { it.apiBase == apiBase || it.usesEndpoint(apiBase) }
            if (index < 0) return@withLock false
            val next = transform(current[index]) ?: return@withLock false
            val servers = current.toMutableList().apply { this[index] = next }
            store.edit { prefs -> prefs[SERVERS_KEY] = StoreCodec.encodeServers(servers) }
            serverState.value = servers
            syncDirectHosts(servers)
            true
        }

    // ------------------------------------------------------------------ D2 静默重登的口令

    override suspend fun password(apiBase: String): String? =
        serverState.value.firstOrNull { it.usesEndpoint(apiBase) || it.apiBase == apiBase }
            ?.password
            ?.takeIf { it.isNotBlank() }

    override suspend fun rememberPassword(apiBase: String, password: String) {
        if (password.isBlank()) return
        mutateServer(apiBase) { server -> server.copy(password = password) }
    }

    // ------------------------------------------------------------------ internals

    /**
     * One record per server, newest first; a re-login refreshes the existing entry **without touching its
     * lines, its saved password or the active line** -- logging in again must never cost the user the
     * backup lines they configured, and a login always lands on the main line (that is the address the
     * login went to).
     */
    private fun upsert(current: List<SavedServer>, fresh: SavedServer): List<SavedServer> {
        val existing = current.firstOrNull {
            it.apiBase == fresh.apiBase || (fresh.address.isNotBlank() && it.address == fresh.address)
        }
        val merged = if (existing == null) {
            fresh
        } else {
            fresh.copy(
                password = fresh.password ?: existing.password,
                lines = existing.lines,
                activeLine = fresh.activeLine,
            )
        }
        val rest = current.filterNot { it.apiBase == merged.apiBase || it.apiBase == existing?.apiBase }
        return (listOf(merged) + rest).sortedByDescending { it.lastUsedAt }
    }

    private suspend fun persistSession(session: Session, servers: List<SavedServer>, deviceId: String) {
        store.edit { prefs ->
            for ((key, value) in StoreCodec.encodeSession(session)) prefs[stringPreferencesKey(key)] = value
            // 临时 id（读盘失败时凑出来的）绝不能落盘：写下去就等于把存档里真正的 id 永久覆盖掉。
            if (!deviceIdEphemeral) prefs[DEVICE_ID_KEY] = deviceId
            prefs[SERVERS_KEY] = StoreCodec.encodeServers(servers)
        }
    }

    /** 仅直连 lines are a proxy exemption, so the proxy layer gets the current set on every change. */
    private fun syncDirectHosts(servers: List<SavedServer>) {
        runCatching { DirectHosts.set(directEndpoints(servers)) }
    }

    /**
     * 稳定的设备 id。**fail-closed**：读盘失败时绝不生成新 id、绝不写盘。
     *
     * 读盘失败只意味着"这一次读不到"，重试一次仍不行就沿用内存里的 id（没有就是"未知"，用一个
     * 只活在本次进程里的临时 id 顶上）并留一行 WARN；磁盘恢复后下一次调用会重新读到真 id。
     * 只有"读盘成功 + 确实没有存档"才 [newDeviceId] 并持久化 —— 那是首次安装。
     */
    private suspend fun ensureDeviceId(): String {
        // 临时 id 不封锁重试：否则一次读盘抖动会让整个进程都用临时 id。
        if (!deviceIdEphemeral) deviceIdCache?.takeIf { it.isNotBlank() }?.let { return it }
        return deviceIdLock.withLock {
            if (!deviceIdEphemeral) deviceIdCache?.takeIf { it.isNotBlank() }?.let { return@withLock it }
            val read = readStoredDeviceId()
            when (deviceIdPlan(readFailed = read.failed, stored = read.value)) {
                DeviceIdPlan.USE_STORED -> {
                    // deviceIdPlan 只在 stored 非空时才给这个分支，这里不会再是 null。
                    val id = read.value.orEmpty()
                    deviceIdCache = id
                    deviceIdEphemeral = false
                    id
                }

                DeviceIdPlan.GENERATE_AND_PERSIST -> {
                    val id = newDeviceId()
                    deviceIdCache = id
                    deviceIdEphemeral = false
                    runCatching { store.edit { it[DEVICE_ID_KEY] = id } }
                    id
                }

                DeviceIdPlan.KEEP_UNPERSISTED -> {
                    val known = deviceIdCache?.takeIf { it.isNotBlank() }
                    val id = known ?: newDeviceId()
                    deviceIdCache = id
                    deviceIdEphemeral = true
                    WbLog.warn(DEVICE_ID_LOG_TAG, deviceIdReadFailureLog(known))
                    id
                }
            }
        }
    }

    /** 读存档里的设备 id；失败重试一次，两次都失败才算"读盘失败"（而不是"没有存档"）。 */
    private suspend fun readStoredDeviceId(): DeviceIdRead {
        repeat(DEVICE_ID_READ_ATTEMPTS) { attempt ->
            try {
                return DeviceIdRead(store.data.first()[DEVICE_ID_KEY], failed = false)
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                WbLog.warn(DEVICE_ID_LOG_TAG, "设备 id：读盘失败（第 " + (attempt + 1) + " 次）", t)
            }
        }
        return DeviceIdRead(null, failed = true)
    }

    private class DeviceIdRead(val value: String?, val failed: Boolean)

    private fun newDeviceId(): String = UUID.randomUUID().toString().replace("-", "")
}
