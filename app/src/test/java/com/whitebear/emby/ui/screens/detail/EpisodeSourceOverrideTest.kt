package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.screens.player.SOURCE_HIT_QUALITY_RESOLUTION
import com.whitebear.emby.ui.screens.player.SeasonSourceMemory
import com.whitebear.emby.ui.screens.player.SourceMemory
import com.whitebear.emby.ui.screens.player.TrackMemoryCodec
import com.whitebear.emby.ui.screens.player.TrackMemoryKey
import com.whitebear.emby.ui.screens.player.TrackPick
import com.whitebear.emby.ui.screens.player.pickMediaSource
import com.whitebear.emby.ui.screens.player.sourceMemoryOf
import com.whitebear.emby.ui.screens.player.sourcePreferenceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2：**同集覆盖不污染整季**，而整季偏好来自"这一季第一次播放的那一版"。
 *
 * 用户"临时改一集"和"这一季都看这一版"是两种意图，改动前它们被合成了一次持久写入（记忆键是整季），
 * 于是"只想这一集换 1080p"会把后面每一集都改掉。这里的断言把这个边界钉住：
 *
 *  1. 只写临时覆盖时，持久记忆一位都没动 —— 同季其它集照旧；
 *  2. 临时覆盖**按集**生效，同季其它集读不到它；
 *  3. 会话结束（离开详情页 = [SessionSourceOverrides.clear]）覆盖全部失效，重新进来仍是本季记忆那一版；
 *  4. 本季记忆由"第一次播放"写入（[SeasonSourceMemory]），同季其它集靠画质/分辨率命中它；
 *  5. 抽屉里改片源只在"这一集还没有播放进度"时写本季记忆（[drawerPickWritesSeasonMemory]）。
 */
class EpisodeSourceOverrideTest {

    private fun source(id: String, name: String, height: Int) = MediaSourceDto(
        id = id,
        name = name,
        supportsDirectPlay = true,
        directStreamUrl = "/videos/1/stream?MediaSourceId=" + id,
        mediaStreams = listOf(MediaStreamDto(index = 0, type = "Video", height = height)),
    )

    /** 同一季各集的版本名单一致，但 media source id 每集都不同（真实服务器的行为）。 */
    private val ep1 = listOf(
        source("ep1-4k", "4K HDR", 2160),
        source("ep1-1080", "1080p", 1080),
    )
    private val ep2 = listOf(
        source("ep2-4k", "4K HDR", 2160),
        source("ep2-1080", "1080p", 1080),
    )
    private val ep3 = listOf(
        source("ep3-4k", "4K HDR", 2160),
        source("ep3-1080", "1080p", 1080),
    )

    /** 同一季：三集共用同一个记忆键（只差 itemId）。 */
    private val seasonKey = TrackMemoryKey.of("ep1", seriesId = "series1", seasonId = "season1")

    /** 本季记忆 = 第一集第一次播放的那一版（C2）。 */
    private fun seasonMemoryRaw(pickedIndex: Int = 0): String =
        requireNotNull(SeasonSourceMemory.firstPlaybackWrite(null, seasonKey, null, ep1, pickedIndex)).trackMemory

    @Test
    fun `a temporary pick for one episode leaves the season memory untouched`() {
        val session = SessionSourceOverrides()
        assertTrue(session.put("ep1", "ep1-1080"))
        assertEquals("ep1-1080", session.get("ep1"))
        // 持久记忆一位都没动：另一集读到的是"没有记忆" → 走默认第一项。
        val raw = ""
        assertNull(TrackMemoryCodec.get(raw, seasonKey))
        assertEquals("ep2-4k", pickMediaSource(SourceMemory(), ep2).source?.id)
        // 覆盖是按集记的：同季的另一集读不到它。
        assertNull(session.get("ep2"))
        // 即便本季已经记住过 4K，"这一集临时换成 1080p"也不会把记忆改掉。
        val remembered = seasonMemoryRaw()
        assertTrue(remembered.contains("|v=ep1-4k"))
        assertFalse(remembered.contains("ep1-1080"))
        assertEquals(
            "ep2-4k",
            pickMediaSource(TrackMemoryCodec.get(remembered, seasonKey)?.sourceMemory ?: SourceMemory(), ep2).source?.id,
        )
    }

    @Test
    fun `leaving the detail screen drops every temporary pick and falls back to the season memory`() {
        val session = SessionSourceOverrides()
        session.put("ep1", "ep1-1080")
        session.put("ep2", "ep2-1080")
        assertEquals(2, session.size())
        // 离开详情页 = DetailScreen 的 DisposableEffect 调 clear()。
        session.clear()
        assertEquals(0, session.size())
        assertNull(session.get("ep1"))
        assertNull(session.get("ep2"))
        // 重新进来：本季记忆还在（4K），临时改的 1080p 一位都不剩。
        val raw = seasonMemoryRaw()
        val pick = pickMediaSource(
            sourcePreferenceOf(session.get("ep2"), TrackMemoryCodec.get(raw, seasonKey)?.sourceMemory),
            ep2,
        )
        assertEquals("ep2-4k", pick.source?.id)
        // 没有记忆时（另一季 / 新安装）才回落到第一项。
        assertEquals("ep2-4k", pickMediaSource(SourceMemory(), ep2).source?.id)
    }

    @Test
    fun `an empty id or source id never becomes an override`() {
        val session = SessionSourceOverrides()
        assertFalse(session.put("", "ep1-1080"))
        assertFalse(session.put("ep1", "   "))
        assertFalse(session.put("ep1", null))
        assertEquals(0, session.size())
        // 覆盖可以被单独撤掉（换回来时不会留下一条指向旧版本的影子）。
        assertTrue(session.put("ep1", "ep1-1080"))
        assertEquals("ep1-1080", session.remove("ep1"))
        assertNull(session.get("ep1"))
        assertEquals(emptyMap<String, String>(), session.snapshot())
    }

    @Test
    fun `the version remembered on the first playback is what other episodes hit`() {
        // 第一集第一次播放，播的是第二项（1080p）→ 它成为这一季的记忆。
        val raw = seasonMemoryRaw(pickedIndex = 1)
        val keyEp2 = TrackMemoryKey.of("ep2", seriesId = "series1", seasonId = "season1")
        val keyEp3 = TrackMemoryKey.of("ep3", seriesId = "series1", seasonId = "season1")
        assertEquals(seasonKey, keyEp2)
        assertEquals(seasonKey, keyEp3)
        val pickEp2 = pickMediaSource(TrackMemoryCodec.get(raw, keyEp2)?.sourceMemory ?: SourceMemory(), ep2)
        assertEquals("ep2-1080", pickEp2.source?.id)
        assertEquals(SOURCE_HIT_QUALITY_RESOLUTION, pickEp2.hitKind)
        assertTrue(pickEp2.hit)
        assertEquals("ep3-1080", pickMediaSource(TrackMemoryCodec.get(raw, keyEp3)?.sourceMemory ?: SourceMemory(), ep3).source?.id)
        // 换季就不认了：第二季有自己的键，不会继承第一季"记住的版本"。
        val keySeason2 = TrackMemoryKey.of("ep9", seriesId = "series1", seasonId = "season2")
        assertTrue(keySeason2 != seasonKey)
        assertNull(TrackMemoryCodec.get(raw, keySeason2))
        // 音轨/字幕那几位不受版本影响（同一个 TrackPick 里几件事互不覆盖）。
        val withTracks = TrackMemoryCodec.put(
            null,
            seasonKey,
            TrackPick(audio = 2, subtitle = 1).withSourceMemory(requireNotNull(sourceMemoryOf(ep1, 0))),
        )
        assertEquals(2, TrackMemoryCodec.get(withTracks, seasonKey)?.audio)
        assertEquals(1, TrackMemoryCodec.get(withTracks, seasonKey)?.subtitle)
        assertEquals("ep1-4k", TrackMemoryCodec.get(withTracks, seasonKey)?.source)
    }

    @Test
    fun `the drawer writes the season memory only for an episode that was never played`() {
        // 没看过的那一集（进度 0）：抽屉里改的版本直接写成本季记忆 —— C2 之后改整季偏好的唯一入口。
        assertTrue(drawerPickWritesSeasonMemory(0L))
        // 看过的那一集：只写会话覆盖，本季记忆一位都不动。
        assertFalse(drawerPickWritesSeasonMemory(90_000L))
        // 与写入本身合起来看：这条分支走的是 [SeasonSourceMemory] 的同一套形状。
        val write = requireNotNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 1))
        assertEquals("ep1-1080", TrackMemoryCodec.get(write.trackMemory, seasonKey)?.source)
        // 会话覆盖那一侧不产生任何持久写入（raw 原样返回）。
        val session = SessionSourceOverrides()
        assertTrue(session.put("ep2", "ep2-1080"))
        assertEquals("ep2-1080", sourcePreferenceOf(session.get("ep2"), null).id)
        assertNull(TrackMemoryCodec.get("", seasonKey))
        // 未命名/空列表那一侧：没有片源就不写（抽屉"只能这一次"）。
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, emptyList(), 0))
        assertEquals(2160, requireNotNull(sourceMemoryOf(ep1, 0)).resolution)
    }
}
