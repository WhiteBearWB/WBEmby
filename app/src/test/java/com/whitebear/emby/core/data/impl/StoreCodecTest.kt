package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.support.InMemorySessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Codec coverage for the two DataStore files (the stores themselves need an Android Context). */
class StoreCodecTest {

    private val session = Session(
        serverUrl = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        token = "mock-token-123",
        userId = "u1",
        userName = "白熊",
        serverName = "WhiteBear Mock Emby",
        serverVersion = "4.8.0.0",
        deviceId = "abc123",
    )

    @Test
    fun sessionSurvivesAFullRoundTrip() {
        val decoded = StoreCodec.decodeSession(StoreCodec.encodeSession(session))
        assertEquals(session, decoded)
    }

    @Test
    fun incompleteSessionIsNotRestored() {
        assertNull(StoreCodec.decodeSession(emptyMap()))
        assertNull(StoreCodec.decodeSession(StoreCodec.encodeSession(session) - StoreCodec.TOKEN))
        assertNull(StoreCodec.decodeSession(StoreCodec.encodeSession(session) - StoreCodec.API_BASE))
        assertNull(StoreCodec.decodeSession(StoreCodec.encodeSession(session) - StoreCodec.USER_ID))
    }

    @Test
    fun aDiffCarriesOnlyWhatChangedPlusTheAssMarker() {
        val before = PlaybackPrefs(playerEngine = "MPV", playerEngineChosen = true)

        val diff = StoreCodec.encodePrefsDiff(before, before.copy(mpvSurfaceMode = "on-top"))

        assertEquals(setOf("on-top"), diff.filterKeys { it == StoreCodec.MPV_SURFACE_MODE }.values.toSet())
        assertEquals("没变的东西一个都不许出现", null, diff[StoreCodec.PLAYER_ENGINE])
        assertEquals("引擎选择更不能被无关的保存带出来", null, diff[StoreCodec.PLAYER_ENGINE_CHOSEN])
        assertEquals("老的键也不能复活", null, diff[StoreCodec.MAX_BITRATE_KBPS])
        // 标记位不是 PlaybackPrefs 的字段，只跟着保存走；它必须留在每一笔写入里（见 decodePrefs 的迁移）。
        assertEquals(true, diff[StoreCodec.ASS_PREFER_MPV_DEFAULTED])
        assertEquals(true, diff[StoreCodec.ASS_PREFER_MPV])
        assertEquals(3, diff.size)
    }

    @Test
    fun aDiffWithNoChangeIsEmpty() {
        val prefs = PlaybackPrefs()
        assertEquals(
            "只有 ASS 那一对键会跟着写，其余一个都没有",
            setOf(StoreCodec.ASS_PREFER_MPV, StoreCodec.ASS_PREFER_MPV_DEFAULTED),
            StoreCodec.encodePrefsDiff(prefs, prefs).keys,
        )
    }

    @Test
    fun prefsRoundTripAndFallBackToDefaults() {
        val prefs = PlaybackPrefs(
            maxBitrateKbps = 8000,
            forceTranscode = true,
            autoPlayNext = false,
            preferredAudioLanguage = "chi",
            subtitlesEnabled = false,
        )
        assertEquals(prefs, StoreCodec.decodePrefs(StoreCodec.encodePrefs(prefs)))
        assertEquals(PlaybackPrefs(), StoreCodec.decodePrefs(emptyMap()))
    }

    @Test
    fun playerEngineHasItsOwnKeyAndFallsBackToExoPlayer() {
        val encoded = StoreCodec.encodePrefs(PlaybackPrefs(playerEngine = "EXOPLAYER"))

        assertEquals("EXOPLAYER", encoded[StoreCodec.PLAYER_ENGINE])
        assertEquals("EXOPLAYER", StoreCodec.decodePrefs(encoded).playerEngine)
        assertEquals("缺键回默认", "EXOPLAYER", StoreCodec.decodePrefs(emptyMap()).playerEngine)
        assertEquals("空值也回默认", "EXOPLAYER", StoreCodec.decodePrefs(mapOf(StoreCodec.PLAYER_ENGINE to null)).playerEngine)
    }

    @Test
    fun aStoredEngineWithoutTheChoiceMarkerReadsAsNeverChosen() {
        // 旧安装的真机状态：prefs.player_engine=MPV 躺在盘里，但没有任何控件让用户选过 —— 缺标记键就是
        // "从没选过"（一次性迁移，不需要回写），存储串本身仍然原样保留。
        val legacy = StoreCodec.decodePrefs(mapOf<String, Any>(StoreCodec.PLAYER_ENGINE to "MPV"))
        assertEquals("MPV", legacy.playerEngine)
        assertEquals("缺键 = 用户没选过", false, legacy.playerEngineChosen)

        // 用户真的选了之后，同一笔保存既写引擎也写标记，重启后两者都读得回来。
        val saved = StoreCodec.encodePrefs(PlaybackPrefs(playerEngine = "MPV", playerEngineChosen = true))
        assertEquals(true, saved[StoreCodec.PLAYER_ENGINE_CHOSEN])
        assertEquals(true, StoreCodec.decodePrefs(saved).playerEngineChosen)
        // 显式写下的 false 也要被尊重：标记是布尔值，不是"存在即真"。
        assertEquals(
            false,
            StoreCodec.decodePrefs(mapOf(StoreCodec.PLAYER_ENGINE_CHOSEN to false)).playerEngineChosen,
        )
    }

    @Test
    fun assPreferMpvIsResetOnceUntilAChoiceCouldBeMade() {
        // 旧版本写下的 false 没有对应控件，读到它必须先当成"用户没表过态"重置为开。
        assertEquals(true, StoreCodec.decodePrefs(mapOf(StoreCodec.ASS_PREFER_MPV to false)).assPreferMpv)
        // 保存过一次（标记落盘）之后，用户关掉的值必须被尊重。
        val saved = StoreCodec.encodePrefs(PlaybackPrefs(assPreferMpv = false))
        assertEquals(true, saved[StoreCodec.ASS_PREFER_MPV_DEFAULTED])
        assertEquals(false, StoreCodec.decodePrefs(saved).assPreferMpv)
    }

    @Test
    fun mpvSupportVerdictCarriesTheBuildStamp() {
        val prefs = PlaybackPrefs(mpvVideoSupported = false, mpvSupportStamp = "8:")
        assertEquals(prefs, StoreCodec.decodePrefs(StoreCodec.encodePrefs(prefs)))
        // 没有版本戳的旧记录：判定留着，但调用方会因为戳不匹配把它当成"未知"重探一次。
        assertEquals("", StoreCodec.decodePrefs(mapOf(StoreCodec.MPV_VIDEO_SUPPORTED to "false")).mpvSupportStamp)
    }

    @Test
    fun inMemoryStoreKeepsTheSessionUntilCleared() = runBlocking {
        val store = InMemorySessionStore()
        assertNull(store.session.value)
        store.save(session)
        assertEquals(session, store.session.value)
        assertEquals("jvm-test-device", store.deviceId())
        store.clear()
        assertNull(store.session.value)
    }
}
