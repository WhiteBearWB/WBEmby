package com.whitebear.emby.core.play

import org.junit.Assert.assertEquals
import org.junit.Test

/** A3 的日志行：`进度上报：event=… pos=… rate=… method=… queue=…` —— logcat 与服务器 body 一一对应。 */
class ProgressLogLineTest {

    @Test
    fun formatsEventPositionRateMethodAndQueue() {
        assertEquals(
            "进度上报：event=TimeUpdate pos=3.0s rate=1.50x method=DirectPlay queue=ep-2,ep-3",
            progressLogLine("TimeUpdate", 30_000_000L, 1.5, "DirectPlay", listOf("ep-2", "ep-3")),
        )
    }

    @Test
    fun emptyQueueAndBlankMethodDegradeToDash() {
        assertEquals(
            "进度上报：event=Stop pos=0.0s rate=1.00x method=- queue=-",
            progressLogLine("Stop", 0L, 1.0, "", emptyList()),
        )
    }

    @Test
    fun blankQueueEntriesAreDropped() {
        assertEquals(
            "进度上报：event=TimeUpdate pos=2.0s rate=1.00x method=Transcode queue=ep-9",
            progressLogLine("TimeUpdate", 20_000_000L, 1.0, "Transcode", listOf("", "ep-9")),
        )
    }
}
