package com.whitebear.emby.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "用户到底选没选过引擎"只有一个判据：[PlaybackPrefs.playerEngineChosen]。
 *
 * 真机 v15 的教训：旧版本的默认值 MPV 被写进了存储，只看 [PlaybackPrefs.playerEngine] 就会把
 * "谁都没选过"读成"用户要 mpv"，而且再也分不清后来那位用户是真的选了还是没动过。
 */
class EngineChoiceTest {

    @Test
    fun `a stored engine nobody picked is not a choice`() {
        // 旧安装的真实状态：盘里躺着 MPV，但用户从没点过任何控件。
        assertNull(PlaybackPrefs(playerEngine = PLAYER_ENGINE_MPV).chosenPlayerEngine())
    }

    @Test
    fun `an explicit choice wins and is normalised`() {
        // 显式选过才认存储值，并且大小写不影响判定（旧文件里可能存着小写串）。
        assertEquals(
            PLAYER_ENGINE_MPV,
            PlaybackPrefs(playerEngine = PLAYER_ENGINE_MPV, playerEngineChosen = true).chosenPlayerEngine(),
        )
        assertEquals(
            PLAYER_ENGINE_EXOPLAYER,
            PlaybackPrefs(playerEngine = "exoplayer", playerEngineChosen = true).chosenPlayerEngine(),
        )
    }

    @Test
    fun `a pick that does not change the effective engine writes nothing`() {
        // 真机事故的最小复现：存储里躺着旧版本写的 MPV，chosen=false，设置页这一行显示的是默认
        // ExoPlayer。此时回调拿"当前档"回来（EXOPLAYER），旧代码照样 copy(playerEngineChosen = true)
        // ——没有改变任何东西，却把用户终身焊进了某个引擎。
        val never = PlaybackPrefs(playerEngine = PLAYER_ENGINE_MPV)
        assertNull("选的正是当前有效引擎，不许写", never.withChosenEngine(PLAYER_ENGINE_EXOPLAYER))
        assertNull("大小写不同但仍是同一档，也不许写", never.withChosenEngine("exoplayer"))

        // 真的换了才写：引擎与标记同一笔 edit，值也归一化。
        val switched = never.withChosenEngine(PLAYER_ENGINE_MPV)!!
        assertEquals(PLAYER_ENGINE_MPV, switched.playerEngine)
        assertEquals(true, switched.playerEngineChosen)

        // 已经是用户选的 MPV，再"选一次 MPV"没有任何变化，同样不许写。
        assertNull(switched.withChosenEngine(PLAYER_ENGINE_MPV))
        // 反过来切 ExoPlayer 是一次真实选择。
        val back = switched.withChosenEngine("exoplayer")!!
        assertEquals(PLAYER_ENGINE_EXOPLAYER, back.playerEngine)
        assertEquals(true, back.playerEngineChosen)
    }

    @Test
    fun `an unrecognised pick is not a choice`() {
        assertNull(PlaybackPrefs().withChosenEngine("MPV-ANDROID"))
        assertNull(PlaybackPrefs().withChosenEngine("  "))
    }

    @Test
    fun `an unknown stored string falls back to never chosen`() {
        // 坏数据不能把播放锁进一个不存在的引擎：按"没选过"处理，调用方回默认 ExoPlayer。
        assertNull(PlaybackPrefs(playerEngine = "MPV-ANDROID", playerEngineChosen = true).chosenPlayerEngine())
        assertNull(PlaybackPrefs(playerEngine = "  ", playerEngineChosen = true).chosenPlayerEngine())
    }
}
