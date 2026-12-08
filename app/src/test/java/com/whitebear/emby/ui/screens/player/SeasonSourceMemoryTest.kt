package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2：本季版本记忆的**写入时机**。
 *
 * 三条边界：
 *  1. 本季还没有记忆 + 第一次播放 → 把那一场实际用的那一版写进去（id + 画质 + 分辨率 + 稳定序号 + 标签）；
 *  2. 本季已经有记忆 → 后续任何一场播放都不覆盖它（跨集连播每集都会走 load()，不能每场都写）；
 *  3. 这一场的版本来自"同集临时改" → 一位都不写（用户的意图是只看这一次）。
 */
class SeasonSourceMemoryTest {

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

    private val seasonKey = TrackMemoryKey.of("ep1", seriesId = "series1", seasonId = "season1")

    @Test
    fun `the first playback of a season writes the version it really played`() {
        // 本季还没有记忆，这一场播的是第 2 项（1080p）。
        val write = requireNotNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 1))
        assertEquals("ep1-1080", write.memory.id)
        assertEquals(1080, write.memory.resolution)
        assertEquals(1, write.memory.stableIndex)
        // 落进的是**本季**那条记忆：同一季的下一集用 id 找不到（id 每集不同），靠画质/分辨率认回同一版。
        val stored = requireNotNull(TrackMemoryCodec.get(write.trackMemory, seasonKey))
        assertEquals("ep1-1080", stored.source)
        assertEquals(1080, stored.sourceResolution)
        val nextEpisode = pickMediaSource(stored.sourceMemory, ep2)
        assertEquals("ep2-1080", nextEpisode.source?.id)
        assertTrue(nextEpisode.hit)
    }

    @Test
    fun `an existing season memory is never overwritten by a later playback`() {
        val first = requireNotNull(SeasonSourceMemory.firstPlaybackWrite(null, seasonKey, null, ep1, 0))
        // 第二场（同一季的另一集）：记忆已经在了 —— 写不写都是 null，原来那一版一位都不动。
        val existing = TrackMemoryCodec.get(first.trackMemory, seasonKey)
        assertNull(SeasonSourceMemory.firstPlaybackWrite(first.trackMemory, seasonKey, existing, ep2, 1))
        assertEquals("ep1-4k", TrackMemoryCodec.get(first.trackMemory, seasonKey)?.source)
    }

    @Test
    fun `a temporary pick of one episode never becomes the season memory`() {
        // 这一场的版本是抽屉里"同集临时改"带过来的：只看这一次，持久记忆一位都不写。
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 1, sessionPick = true))
        // 同一场再问一次也一样（判定是纯函数，没有隐含状态）。
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 1, sessionPick = true))
    }

    @Test
    fun `the write keeps the audio and subtitle memory of the same season`() {
        // 音轨/字幕早在别的播放里记过（同一个 TrackPick）：补版本那几位时不能被洗掉。
        val raw = TrackMemoryCodec.put(null, seasonKey, TrackPick(audio = 2, subtitle = 1))
        val write = requireNotNull(SeasonSourceMemory.firstPlaybackWrite(raw, seasonKey, TrackPick(audio = 2, subtitle = 1), ep1, 0))
        val stored = requireNotNull(TrackMemoryCodec.get(write.trackMemory, seasonKey))
        assertEquals(2, stored.audio)
        assertEquals(1, stored.subtitle)
        assertEquals("ep1-4k", stored.source)
    }

    @Test
    fun `nothing is written without a key or without a source`() {
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", "", null, ep1, 0))
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, emptyList(), 0))
        // 下标越界（列表在中途空了 / 记忆指向的一版这次不在）：没有可记的东西。
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 9))
        assertNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, -1))
    }

    @Test
    fun `the first-playback log line names the key and the version`() {
        val write = requireNotNull(SeasonSourceMemory.firstPlaybackWrite("", seasonKey, null, ep1, 0))
        val line = SeasonSourceMemory.line(seasonKey, write.memory)
        assertTrue(line.contains("key=" + seasonKey))
        assertTrue(line.contains("4K HDR"))
        assertTrue(line.contains("之后不再自动覆盖"))
    }
}
