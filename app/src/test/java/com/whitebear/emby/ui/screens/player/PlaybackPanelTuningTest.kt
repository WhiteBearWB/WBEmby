package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.data.DEFAULT_AUDIO_CODEC_PRIORITY
import com.whitebear.emby.core.data.SCALE_MODE_CROP
import com.whitebear.emby.core.data.SCALE_MODE_FIT
import com.whitebear.emby.core.data.SCALE_MODE_STRETCH
import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 播放页设置整合：面板四项微调的档位阶梯 + 默认音轨的唯一判定路径。
 *
 * 两组断言都是"真机上看不出来"的那类：档位错一格只是手感不对，默认音轨挑错就是"声音没了"。
 * 面板上的方向键步进和 OK 循环全部经由这里的纯函数，所以阶梯在这里钉死。
 */
class PlaybackPanelTuningTest {

    // ---------------------------------------------------------------- 音频延迟（±500ms / 10ms）

    @Test
    fun `audio delay snaps onto the ten millisecond ladder inside the range`() {
        assertEquals(-500, AudioDelayTune.align(-9_999))
        assertEquals(500, AudioDelayTune.align(9_999))
        assertEquals(0, AudioDelayTune.align(0))
        // 不在梯子上的历史值先对齐一次（7 → 10，-4 → 0）：界面显示的永远是会落盘的那个值。
        assertEquals(10, AudioDelayTune.align(7))
        assertEquals(0, AudioDelayTune.align(-4))
        assertEquals(-150, AudioDelayTune.align(-150))
    }

    @Test
    fun `audio delay steps by ten and stops at both ends`() {
        assertEquals(10, AudioDelayTune.stepBy(0, 1))
        assertEquals(-10, AudioDelayTune.stepBy(0, -1))
        assertEquals(120, AudioDelayTune.stepBy(110, 1))
        // 到头停住，不循环：连按不会从 +500 跳回 -500。
        assertEquals(500, AudioDelayTune.stepBy(500, 1))
        assertEquals(-500, AudioDelayTune.stepBy(-500, -1))
        // 已经越界的值先夹回来再走一格。
        assertEquals(500, AudioDelayTune.stepBy(900, 1))
    }

    @Test
    fun `audio delay label keeps the sign visible`() {
        assertEquals("0 ms", AudioDelayTune.label(0))
        assertEquals("+10 ms", AudioDelayTune.label(10))
        assertEquals("-150 ms", AudioDelayTune.label(-150))
        assertEquals("+500 ms", AudioDelayTune.label(700))
    }

    // ---------------------------------------------------------------- 倍速（0.5x - 3.0x）

    @Test
    fun `speed ladders walk the preset table and stop at the ends`() {
        assertEquals(1250, PlaybackSpeed.stepBy(1000, 1))
        assertEquals(750, PlaybackSpeed.stepBy(1000, -1))
        // 到头停住（左/右键不循环），OK 才循环。
        assertEquals(3000, PlaybackSpeed.stepBy(3000, 1))
        assertEquals(500, PlaybackSpeed.stepBy(500, -1))
        assertEquals(500, PlaybackSpeed.next(3000))
        assertEquals(750, PlaybackSpeed.next(500))
        // 表外的值从 1.0x 那一档算起，而不是跳到第一档（否则按一下右键就从 1.1x 掉回 0.5x）。
        assertEquals(1250, PlaybackSpeed.stepBy(1100, 1))
    }

    // ---------------------------------------------------------------- 快进步长（5s - 60s / 5s）

    @Test
    fun `seek step ladders walk five seconds and wrap only on OK`() {
        assertEquals(15, SeekStep.stepBy(10, 1))
        assertEquals(5, SeekStep.stepBy(10, -1))
        assertEquals(60, SeekStep.stepBy(60, 1))
        assertEquals(5, SeekStep.stepBy(5, -1))
        // OK 那一圈：60 → 5，其余 +5。
        assertEquals(5, SeekStep.next(60))
        assertEquals(15, SeekStep.next(10))
    }

    // ---------------------------------------------------------------- 画面缩放（适应/拉伸/裁剪）

    @Test
    fun `scale modes step and cycle through the three options`() {
        assertEquals(SCALE_MODE_STRETCH, ScaleMode.stepBy(SCALE_MODE_FIT, 1))
        assertEquals(SCALE_MODE_CROP, ScaleMode.stepBy(SCALE_MODE_STRETCH, 1))
        assertEquals(SCALE_MODE_CROP, ScaleMode.stepBy(SCALE_MODE_CROP, 1))
        assertEquals(SCALE_MODE_FIT, ScaleMode.stepBy(SCALE_MODE_FIT, -1))
        // OK 那一圈：裁剪 → 适应。
        assertEquals(SCALE_MODE_FIT, ScaleMode.next(SCALE_MODE_CROP))
        assertEquals(SCALE_MODE_STRETCH, ScaleMode.next(SCALE_MODE_FIT))
        // 认不出来的历史值按"适应"处理。
        assertEquals(SCALE_MODE_STRETCH, ScaleMode.stepBy("胡说", 1))
    }

    // ---------------------------------------------------------------- 默认音轨（与编码优先级逐字一致，面板恢复音轨列表没有改它）

    @Test
    fun `the default audio decision is exactly the codec priority decision`() {
        val streams = listOf(
            MediaStreamDto(index = 0, type = "Audio", codec = "flac", isDefault = true),
            MediaStreamDto(index = 1, type = "Audio", codec = "ac3"),
            MediaStreamDto(index = 2, type = "Audio", codec = "aac"),
        )
        val picked = AudioCodecPriority.pickDefault(
            streams,
            AudioCodecPriority.order(DEFAULT_AUDIO_CODEC_PRIORITY),
        )
        // 用户没手动选过音轨时走的就是这一条：结果与编码优先级判定逐字相同。
        assertEquals(picked, DefaultAudioTrack.pick(streams, preferPassthrough = true, priority = DEFAULT_AUDIO_CODEC_PRIORITY))
        assertEquals(2, DefaultAudioTrack.pick(streams, preferPassthrough = true, priority = DEFAULT_AUDIO_CODEC_PRIORITY))
        // 用户把 AC3 拖到最前：选择跟着优先级表走。
        assertEquals(1, DefaultAudioTrack.pick(streams, preferPassthrough = true, priority = "AC3"))
    }

    @Test
    fun `the default audio decision leaves the server default track alone`() {
        // 算出来的就是 Emby 标的默认轨：不切（null = 不写引擎）。
        val alreadyDefault = listOf(
            MediaStreamDto(index = 0, type = "Audio", codec = "aac", isDefault = true),
            MediaStreamDto(index = 1, type = "Audio", codec = "ac3"),
        )
        assertNull(DefaultAudioTrack.pick(alreadyDefault, preferPassthrough = true, priority = DEFAULT_AUDIO_CODEC_PRIORITY))
        // 只有一条音轨：没什么可挑。
        assertNull(
            DefaultAudioTrack.pick(
                listOf(MediaStreamDto(index = 0, type = "Audio", codec = "dts")),
                preferPassthrough = true,
                priority = DEFAULT_AUDIO_CODEC_PRIORITY,
            ),
        )
        // 关掉「优先可直通音轨」：一律用服务器默认轨。
        val twoTracks = listOf(
            MediaStreamDto(index = 0, type = "Audio", codec = "ac3"),
            MediaStreamDto(index = 1, type = "Audio", codec = "aac"),
        )
        assertNull(DefaultAudioTrack.pick(twoTracks, preferPassthrough = false, priority = DEFAULT_AUDIO_CODEC_PRIORITY))
        assertNull(DefaultAudioTrack.pick(emptyList(), preferPassthrough = true, priority = DEFAULT_AUDIO_CODEC_PRIORITY))
    }
}
