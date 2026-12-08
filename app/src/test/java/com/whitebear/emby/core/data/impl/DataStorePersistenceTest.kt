package com.whitebear.emby.core.data.impl

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the real [SessionStoreImpl] / [PrefsStoreImpl] logic — restore-on-construction, device id
 * stability, preference merging — over an in-memory [DataStore].
 *
 * "Restart" is modelled by building a second store instance on the same persisted state, which is what
 * a relaunch does after the file is read. DataStore's own file I/O is not unit-tested here: its atomic
 * .tmp rename does not work on a Windows JVM; the device acceptance run covers that path.
 */
class DataStorePersistenceTest {

    private class InMemoryPreferencesStore : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private val session = Session(
        serverUrl = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        token = "mock-token-123",
        userId = "u1",
        userName = "白熊",
        serverName = "WhiteBear Mock Emby",
        serverVersion = "4.8.0.0",
        deviceId = "",
    )

    @Test
    fun sessionIsRestoredAfterRestart() = runBlocking {
        val disk = InMemoryPreferencesStore()
        val first = SessionStoreImpl(disk)
        first.save(session)
        val deviceId = first.deviceId()
        assertTrue(deviceId.isNotBlank())

        val reopened = SessionStoreImpl(disk)

        val restored = reopened.session.value
        assertNotNull("重启后必须自动恢复登录态", restored)
        assertEquals("mock-token-123", restored!!.token)
        assertEquals("http://192.168.1.12:8096/emby", restored.apiBase)
        assertEquals("u1", restored.userId)
        assertEquals("白熊", restored.userName)
        assertEquals("WhiteBear Mock Emby", restored.serverName)
        assertEquals("4.8.0.0", restored.serverVersion)
        assertEquals(deviceId, restored.deviceId)
        assertEquals("设备 id 必须跨重启保持稳定", deviceId, reopened.deviceId())
    }

    @Test
    fun logoutKeepsTheDeviceIdButDropsTheSession() = runBlocking {
        val disk = InMemoryPreferencesStore()
        val first = SessionStoreImpl(disk)
        first.save(session)
        val deviceId = first.deviceId()
        first.clear()
        assertNull(first.session.value)

        val reopened = SessionStoreImpl(disk)
        assertNull("登出后重启必须回到未登录态", reopened.session.value)
        assertEquals("设备 id 必须跨登出保持稳定", deviceId, reopened.deviceId())
    }

    @Test
    fun playbackPrefsArePersistedAndMerged() = runBlocking {
        val disk = InMemoryPreferencesStore()
        val first = PrefsStoreImpl(disk)
        assertEquals(PlaybackPrefs(), first.prefs.value)

        first.update { it.copy(maxBitrateKbps = 12000, forceTranscode = true) }
        first.update { it.copy(subtitlesEnabled = false, preferredAudioLanguage = "chi") }

        val current = first.prefs.value
        assertEquals(12000, current.maxBitrateKbps)
        assertTrue(current.forceTranscode)
        assertFalse(current.subtitlesEnabled)
        assertEquals("chi", current.preferredAudioLanguage)
        assertTrue("未触碰的字段必须保持默认", current.autoPlayNext)

        val reopened = PrefsStoreImpl(disk)
        assertEquals("五个字段都必须从磁盘恢复", current, reopened.prefs.value)
    }
}
