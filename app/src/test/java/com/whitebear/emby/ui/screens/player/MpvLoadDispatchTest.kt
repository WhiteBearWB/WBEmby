package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 起播"loadfile 到底投没投"的回归。
 *
 * 真机症状是：内核 init 完了、探测循环在等 track-list、看门狗 4s 后判"这台设备出不了画"——而
 * `loadfile` 从来没进过命令流。这里钉住两件事：投递判据（未 init / 没地址 / 本代已投 都必须拒绝，
 * 且换一代之后必须重新投）和探测日志的降噪频率。
 */
class MpvLoadDispatchTest {

    private fun shouldIssue(
        released: Boolean = false,
        mpvMode: Boolean = true,
        hasBackend: Boolean = true,
        surfaceAttached: Boolean = true,
        hasUrl: Boolean = true,
        generation: Int = 1,
        submittedGeneration: Int = -1,
    ) = MpvLoadDispatch.shouldIssue(
        released = released,
        mpvMode = mpvMode,
        hasBackend = hasBackend,
        surfaceAttached = surfaceAttached,
        hasUrl = hasUrl,
        generation = generation,
        submittedGeneration = submittedGeneration,
    )

    @Test
    fun `a ready kernel with an address issues the loadfile`() {
        assertTrue(shouldIssue())
    }

    @Test
    fun `a kernel that is not initialised yet does not issue the loadfile`() {
        // 绑定还没回来（live=false）：地址先挂起，等 init 完成再由唯一入口投递。
        assertFalse(shouldIssue(surfaceAttached = false))
    }

    @Test
    fun `the same generation never issues the loadfile twice`() {
        // 首次 BOUND 与"0 尺寸延迟后的重试 BOUND"都是同一条路径：第二次必须是空操作。
        assertFalse(shouldIssue(generation = 7, submittedGeneration = 7))
    }

    @Test
    fun `a new generation issues the loadfile again`() {
        // 换片 / 重建内核换代后必须重新投递，否则新一代永远停在"文件尚未打开"。
        assertTrue(shouldIssue(generation = 8, submittedGeneration = 7))
    }

    @Test
    fun `no address or no backend means nothing to issue`() {
        assertFalse(shouldIssue(hasUrl = false))
        assertFalse(shouldIssue(hasBackend = false))
        assertFalse(shouldIssue(released = true))
        assertFalse(shouldIssue(mpvMode = false))
    }

    @Test
    fun `the probe logs the first and the fifth sample and then every tenth`() {
        val logged = (1..30).filter { MpvLoadDispatch.probeLogDue(it) }
        assertTrue(logged == listOf(1, 5, 10, 20, 30))
    }
}
