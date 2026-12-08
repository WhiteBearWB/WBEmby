package com.whitebear.emby.core.data.impl

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.whitebear.emby.core.data.PLAYER_ENGINE_EXOPLAYER
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.PrefsStore
import com.whitebear.emby.core.data.chosenPlayerEngine
import com.whitebear.emby.core.net.EmbyHttp
import com.whitebear.emby.core.net.WbLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.prefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "wb_prefs")

/** Bounded so a corrupted/slow file can never hold up app startup. */
private const val RESTORE_TIMEOUT_MS = 2_000L

/** 和设备日志里的「引擎决策」同一个 tag：引擎这一路只认这一个名字。 */
private const val TAG_PLAYER = "Player"

private fun Preferences.asAnyMap(): Map<String, Any?> =
    asMap().entries.associate { it.key.name to it.value }

/**
 * Persists [PlaybackPrefs]. [update] merges the transform result and writes back **only the keys that
 * changed** — see [StoreCodec.encodePrefsDiff] for why a whole-map write resurrects deleted prefs.
 */
class PrefsStoreImpl internal constructor(
    private val store: DataStore<Preferences>,
) : PrefsStore {
    constructor(context: Context) : this(context.applicationContext.prefsDataStore)

    private val state = MutableStateFlow(PlaybackPrefs())
    private val lock = Mutex()

    override val prefs: StateFlow<PlaybackPrefs> = state

    init {
        val restored = runCatching { runBlocking { withTimeoutOrNull(RESTORE_TIMEOUT_MS) { store.data.first() } } }.getOrNull()
        if (restored != null) state.value = StoreCodec.decodePrefs(restored.asAnyMap())
        // No store.data collector on purpose: this instance is the only writer, and a collector could
        // re-apply a stale snapshot over a settings change that just landed (a lost update).
        logEngineState(if (restored == null) "读盘失败或超时，用默认值" else "启动读盘")
        // D4：代理在**第一次请求之前**装好（EmbyApp 先建 prefsStore 再建 repository）。没配过代理时
        // setProxy 是一次 no-op，HTTP 栈与有这个设置之前完全一样。
        runCatching { EmbyHttp.setProxy(state.value.proxy) }
    }

    override suspend fun update(transform: (PlaybackPrefs) -> PlaybackPrefs) {
        lock.withLock {
            val before = state.value
            val next = transform(before)
            if (next == before) return
            // Only the keys that actually changed: an unrelated save must never write a stale snapshot
            // back over a file the user cleared outside the app (see StoreCodec.encodePrefsDiff).
            val changed = StoreCodec.encodePrefsDiff(before, next)
            if (changed.isEmpty()) return
            store.edit { prefs -> write(prefs, changed) }
            state.value = next
            // 代理变了就丢掉缓存的 OkHttpClient：下一次请求用新的那只（"改动后下一次请求生效"）。
            if (next.proxy != before.proxy) runCatching { EmbyHttp.setProxy(next.proxy) }
        }
    }

    private fun write(prefs: MutablePreferences, values: Map<String, Any>) {
        for ((key, value) in values) {
            when (value) {
                is Int -> prefs[intPreferencesKey(key)] = value
                is Boolean -> prefs[booleanPreferencesKey(key)] = value
                is String -> prefs[stringPreferencesKey(key)] = value
            }
        }
    }

    /**
     * 启动后一次：把"盘里是什么、算不算用户选的"钉在日志里。
     *
     * 之后每一条「引擎决策：engine=… 原因=enginePref=…（用户显式选择）」都能回溯到这一行：这一行
     * chosen=false 而后面变成 true，就说明中间确实有一次「引擎偏好写入」，日志里连触发与栈一起有。
     */
    private fun logEngineState(source: String) {
        val prefs = state.value
        WbLog.warn(
            TAG_PLAYER,
            "引擎偏好现状（" + source + "）：engine=" + prefs.playerEngine +
                " chosen=" + prefs.playerEngineChosen +
                " 有效引擎=" + (prefs.chosenPlayerEngine() ?: PLAYER_ENGINE_EXOPLAYER),
        )
    }
}
