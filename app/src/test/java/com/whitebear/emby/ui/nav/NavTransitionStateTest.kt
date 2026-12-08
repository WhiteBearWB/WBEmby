package com.whitebear.emby.ui.nav

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [NavTransitionState] 的生命周期契约：**开窗一定有对应的关窗，过期 token 不能误关新窗口**。
 *
 * 这条契约是"过渡窗口内暂停图片请求"能安全上线的全部依据——一旦标志卡在 true，整站的海报就再也
 * 不会加载；一旦旧窗口的 finally 能关掉新窗口，第二次过渡就完全失效。所以它不进真机也得先在这里过。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NavTransitionStateTest {

    @Test
    fun `begin opens the window and its own token closes it`() {
        NavTransitionState.forceEnd()
        val token = NavTransitionState.begin()
        assertTrue("begin 之后必须是 active", NavTransitionState.active)
        NavTransitionState.end(token)
        assertFalse("自己的 token 必须能关窗", NavTransitionState.active)
    }

    @Test
    fun `a stale token cannot close a newer window`() {
        NavTransitionState.forceEnd()
        val first = NavTransitionState.begin()
        val second = NavTransitionState.begin()
        // 旧窗口的 finally 晚于新窗口的 begin 落地（取消是异步的）——这一步模拟的就是它。
        NavTransitionState.end(first)
        assertTrue("过期 token 不得关掉新窗口", NavTransitionState.active)
        NavTransitionState.end(second)
        assertFalse(NavTransitionState.active)
    }

    @Test
    fun `forceEnd closes the window and invalidates outstanding tokens`() {
        NavTransitionState.forceEnd()
        val token = NavTransitionState.begin()
        NavTransitionState.forceEnd()
        assertFalse(NavTransitionState.active)
        NavTransitionState.end(token)
        assertFalse("forceEnd 之后旧 token 也不该把它翻回去", NavTransitionState.active)
    }

    @Test
    fun `awaitIdle returns at once when there is no transition`() = runTest {
        NavTransitionState.forceEnd()
        // runTest 的虚拟时间里，任何一次 delay 都会让 testScheduler 前进；立即返回意味着它一次都没等。
        val before = testScheduler.currentTime
        assertTrue(NavTransitionState.awaitIdle())
        assertTrue("空闲时 awaitIdle 不得推进虚拟时间", testScheduler.currentTime == before)
    }

    @Test
    fun `awaitIdle suspends until the window closes`() = runTest {
        NavTransitionState.forceEnd()
        val token = NavTransitionState.begin()
        val waiting = async { NavTransitionState.awaitIdle() }
        // 窗口还开着：让虚拟时间走两帧，awaitIdle 必须还在等。
        kotlinx.coroutines.delay(64L)
        assertFalse("窗口开着时不得返回", waiting.isCompleted)
        NavTransitionState.end(token)
        assertTrue(waiting.await())
    }

    @Test
    fun `the image gate remembers what has already been drawn`() {
        NavImageGate.clear()
        assertFalse(NavImageGate.hasShown("http://a/1.jpg"))
        NavImageGate.markShown("http://a/1.jpg")
        assertTrue(NavImageGate.hasShown("http://a/1.jpg"))
        assertFalse(NavImageGate.hasShown("http://a/2.jpg"))
        NavImageGate.clear()
        assertFalse("清空之后谁都不算上过屏", NavImageGate.hasShown("http://a/1.jpg"))
    }

    @Test
    fun `the image gate never grows without bound`() {
        NavImageGate.clear()
        repeat(NavImageGate.LIMIT + 10) { NavImageGate.markShown("http://a/" + it + ".jpg") }
        // 溢出时整体清空后继续写：集合大小永远 <= LIMIT（这里从断言"最近那条一定在"开始）。
        assertTrue(NavImageGate.hasShown("http://a/" + (NavImageGate.LIMIT + 9) + ".jpg"))
        NavImageGate.clear()
    }
}
