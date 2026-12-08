package com.whitebear.emby.core.data.impl

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.whitebear.emby.core.data.PLAYER_ENGINE_EXOPLAYER
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.chosenPlayerEngine
import com.whitebear.emby.support.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings surface: defaults for new installs, merge-on-write, and old files still parsing. */
class PrefsStoreTest {

    private val disk = InMemoryPreferencesDataStore()

    @Test
    fun defaultsWhenNothingHasBeenStored() = runBlocking {
        val prefs = PrefsStoreImpl(disk).prefs.value

        assertEquals("MEDIUM", prefs.posterScale)
        assertEquals("播放器引擎默认 EXOPLAYER", "EXOPLAYER", prefs.playerEngine)
        assertTrue(prefs.showWatchedBadge)
        assertEquals("DateCreated", prefs.defaultSort)
        assertTrue(prefs.uiAnimations)
        assertEquals(90, prefs.imageQuality)
        assertEquals("chi", prefs.preferredSubtitleLanguage)
        assertTrue(prefs.autoResume)
        assertEquals(0, prefs.maxBitrateKbps)
        assertTrue(prefs.autoPlayNext)
        assertTrue(prefs.subtitlesEnabled)
        assertFalse(prefs.forceTranscode)
    }

    @Test
    fun updateWritesEveryFieldBack() = runBlocking {
        val store = PrefsStoreImpl(disk)

        store.update { it.copy(posterScale = "LARGE") }

        val prefs = store.prefs.value
        assertEquals("LARGE", prefs.posterScale)
        assertEquals("未触碰的字段保持默认", "DateCreated", prefs.defaultSort)
        assertTrue(prefs.autoResume)
        assertEquals("写入必须落盘", "LARGE", PrefsStoreImpl(disk).prefs.value.posterScale)
    }

    @Test
    fun everyFieldRoundTripsThroughDisk() = runBlocking {
        val custom = PlaybackPrefs(
            maxBitrateKbps = 8000,
            forceTranscode = true,
            autoPlayNext = false,
            preferredAudioLanguage = "jpn",
            subtitlesEnabled = false,
            posterScale = "SMALL",
            playerEngine = "EXOPLAYER",
            showWatchedBadge = false,
            defaultSort = "SortName",
            uiAnimations = false,
            imageQuality = 70,
            preferredSubtitleLanguage = "jpn",
            autoResume = false,
        )
        val store = PrefsStoreImpl(disk)

        store.update { custom }

        assertEquals(custom, store.prefs.value)
        assertEquals("十三个字段都必须从磁盘恢复", custom, PrefsStoreImpl(disk).prefs.value)
    }

    @Test
    fun playerEnginePersistsAndReadsBack() = runBlocking {
        assertEquals("新装默认 EXOPLAYER", "EXOPLAYER", PrefsStoreImpl(disk).prefs.value.playerEngine)

        val store = PrefsStoreImpl(disk)
        store.update { it.copy(playerEngine = "EXOPLAYER") }
        assertEquals("EXOPLAYER", store.prefs.value.playerEngine)
        assertEquals("重启后读到 EXOPLAYER", "EXOPLAYER", PrefsStoreImpl(disk).prefs.value.playerEngine)
        assertEquals("写引擎不能动别的字段", "MEDIUM", PrefsStoreImpl(disk).prefs.value.posterScale)

        PrefsStoreImpl(disk).update { it.copy(playerEngine = "MPV") }
        assertEquals("切回 MPV 也要落盘", "MPV", PrefsStoreImpl(disk).prefs.value.playerEngine)
    }

    @Test
    fun separateUpdatesAccumulateInsteadOfOverwriting() = runBlocking {
        val store = PrefsStoreImpl(disk)

        store.update { it.copy(posterScale = "LARGE") }
        store.update { it.copy(uiAnimations = false) }
        store.update { it.copy(imageQuality = 60) }
        store.update { it.copy(preferredSubtitleLanguage = "eng", autoResume = false) }

        val prefs = PrefsStoreImpl(disk).prefs.value
        assertEquals("LARGE", prefs.posterScale)
        assertFalse(prefs.uiAnimations)
        assertEquals(60, prefs.imageQuality)
        assertEquals("eng", prefs.preferredSubtitleLanguage)
        assertFalse(prefs.autoResume)
        assertTrue("没写过的一定还是默认值", prefs.showWatchedBadge)
        assertEquals("DateCreated", prefs.defaultSort)
    }

    @Test
    fun aLegacyFileKeepsItsOldValuesAndDefaultsTheNewOnes() = runBlocking {
        // A pre-1.1 file: only the five original keys exist.
        disk.edit { prefs ->
            prefs[intPreferencesKey(StoreCodec.MAX_BITRATE_KBPS)] = 12000
            prefs[booleanPreferencesKey(StoreCodec.FORCE_TRANSCODE)] = true
            prefs[booleanPreferencesKey(StoreCodec.AUTO_PLAY_NEXT)] = false
            prefs[stringPreferencesKey(StoreCodec.AUDIO_LANGUAGE)] = "eng"
            prefs[booleanPreferencesKey(StoreCodec.SUBTITLES_ENABLED)] = false
        }

        val prefs = PrefsStoreImpl(disk).prefs.value

        assertEquals(12000, prefs.maxBitrateKbps)
        assertTrue(prefs.forceTranscode)
        assertFalse(prefs.autoPlayNext)
        assertEquals("eng", prefs.preferredAudioLanguage)
        assertFalse(prefs.subtitlesEnabled)
        assertEquals("旧文件缺的新键必须回默认值", "MEDIUM", prefs.posterScale)
        assertEquals("EXOPLAYER", prefs.playerEngine)
        assertTrue(prefs.showWatchedBadge)
        assertEquals("DateCreated", prefs.defaultSort)
        assertTrue(prefs.uiAnimations)
        assertEquals(90, prefs.imageQuality)
        assertEquals("chi", prefs.preferredSubtitleLanguage)
        assertTrue(prefs.autoResume)
    }

    @Test
    fun unrelatedSaveCannotResurrectAPrefsFileDeletedOutsideTheApp() = runBlocking {
        // 事故现场：盘里是旧版本写下的 playerEngine=MPV + chosen=true。
        disk.edit { prefs ->
            prefs[stringPreferencesKey(StoreCodec.PLAYER_ENGINE)] = "MPV"
            prefs[booleanPreferencesKey(StoreCodec.PLAYER_ENGINE_CHOSEN)] = true
        }
        val store = PrefsStoreImpl(disk)
        assertEquals("MPV", store.prefs.value.chosenPlayerEngine())

        // 用户在应用外面清掉了偏好文件（真机上是删 datastore 目录），进程还活着，
        // 内存里那份快照仍然是 chosen=true。
        disk.updateData { emptyPreferences() }

        // 之后一次与引擎完全无关的保存 —— 播放结束记 MPV 探针结论、切 surface 都是这一路。
        store.update { it.copy(mpvSurfaceMode = "on-top") }

        val reopened = PrefsStoreImpl(disk).prefs.value
        assertNull("无关的保存不能把已删除的引擎选择写回去", reopened.chosenPlayerEngine())
        assertEquals("文件里没有的东西不许被旧快照复活", PLAYER_ENGINE_EXOPLAYER, reopened.playerEngine)
        assertEquals("真正变了的那一项当然要落盘", "on-top", reopened.mpvSurfaceMode)
    }

    @Test
    fun aSaveThatChangesNothingDoesNotTouchTheDisk() = runBlocking {
        val store = PrefsStoreImpl(disk)

        store.update { it }

        assertEquals("一次空保存不该产生任何键", emptyPreferences(), disk.data.first())
        assertEquals(PlaybackPrefs(), store.prefs.value)
    }

    @Test
    fun maxBitrateStaysReadableEvenThoughTheUiNoLongerWritesIt() = runBlocking {
        val store = PrefsStoreImpl(disk)

        store.update { it.copy(maxBitrateKbps = 15000) }

        assertEquals("旧字段仍可读写，不能丢", 15000, PrefsStoreImpl(disk).prefs.value.maxBitrateKbps)
    }
}
