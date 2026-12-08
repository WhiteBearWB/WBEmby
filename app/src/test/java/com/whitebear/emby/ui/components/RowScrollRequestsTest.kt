package com.whitebear.emby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * "执行期间只接同向测量"的契约（用户反馈"往回拉几下"的修法）。
 *
 * 焦点系统在目标执行期间量到的是半路快照，方向可能和正在走的那一条相反；把它当新目标追下去
 * 就是先回拽、再前补。同向测量必须照收——那是连按的累加，丢一条就会停在"差一点"的位置。
 */
class RowScrollRequestsTest {

    private fun RowScrollRequests.distance(): Float = target.value.distance

    private fun RowScrollRequests.serial(): Long = target.value.serial

    @Test
    fun idleAcceptsAnyMeasurement() {
        val requests = RowScrollRequests()
        requests.request(120f)
        assertEquals(120f, requests.distance(), 0.01f)
        requests.request(-80f)
        assertEquals(-80f, requests.distance(), 0.01f)
    }

    @Test
    fun zeroDistanceIsNotATarget() {
        val requests = RowScrollRequests()
        val before = requests.serial()
        requests.request(0f)
        assertEquals(before, requests.serial())
    }

    @Test
    fun reverseEchoIsDroppedWhileChasing() {
        val requests = RowScrollRequests()
        requests.request(200f)
        requests.chaseSign = 1
        requests.request(-60f)
        // 反向回测被丢掉，手里还是原来那条同向目标。
        assertEquals(200f, requests.distance(), 0.01f)
    }

    @Test
    fun sameDirectionMeasurementIsStillAccepted() {
        val requests = RowScrollRequests()
        requests.request(200f)
        requests.chaseSign = 1
        // 按住连按：焦点又换了一张卡，同向的新目标必须照收。
        requests.request(320f)
        assertEquals(320f, requests.distance(), 0.01f)
    }

    @Test
    fun oppositeDirectionIsAcceptedAgainOnceIdle() {
        val requests = RowScrollRequests()
        requests.chaseSign = 1
        requests.request(200f)
        requests.chaseSign = 0
        requests.request(-150f)
        assertEquals(-150f, requests.distance(), 0.01f)
    }
}
