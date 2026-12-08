package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.SocketException

/**
 * 断流重连的两道闸门 + 那一行取证 + 那句可读错误（逐字）。
 *
 * 防的是三件事：
 *  1. 起播阶段的 IO 错误被误当成"断流"（< 60s 不触发，交给既有引擎/片源兜底）；
 *  2. 重连变成循环（每场一次，第二次 GIVE_UP）；
 *  3. 取证行/文案被顺手改字（用户与 logcat 都靠它对齐）。
 */
class PlaybackIoRecoveryTest {

    @Test
    fun aBreakAfterSixtySecondsReconnectsExactlyOnce() {
        val recovery = PlaybackIoRecovery()

        assertEquals(PlaybackIoRecovery.Action.RECONNECT, recovery.onFailure(2000, 3 * 60_000L))
        assertTrue(recovery.used)

        // 熔断：本场不再重连，直接把可读错误交给界面。
        assertEquals(PlaybackIoRecovery.Action.GIVE_UP, recovery.onFailure(2000, 4 * 60_000L))
        assertEquals(PlaybackIoRecovery.Action.GIVE_UP, recovery.onFailure(2000, 5 * 60_000L))
    }

    @Test
    fun aBreakBeforeSixtySecondsNeverReconnects() {
        val recovery = PlaybackIoRecovery()

        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(2000, 0L))
        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(2000, 59_999L))
        assertFalse("没越过门槛就不该消耗那一次机会", recovery.used)
        // 机会还在：随后真的"播了一会儿才断"仍然能重连一次。
        assertEquals(PlaybackIoRecovery.Action.RECONNECT, recovery.onFailure(2000, 60_000L))
    }

    @Test
    fun theThresholdIsSixtySeconds() {
        assertEquals(60_000L, PlaybackIoRecovery.MIN_PLAYED_MS)
        assertEquals(setOf(2000, 2001, 2002), PlaybackIoRecovery.IO_ERROR_CODES)
        assertEquals(2000, PlaybackIoRecovery.IO_UNSPECIFIED)
    }

    @Test
    fun everyIoCodeGoesThroughTheSameGate() {
        for (code in PlaybackIoRecovery.IO_ERROR_CODES) {
            val recovery = PlaybackIoRecovery()
            assertEquals(code.toString(), PlaybackIoRecovery.Action.RECONNECT, recovery.onFailure(code, 90_000L))
            assertEquals(code.toString(), PlaybackIoRecovery.Action.GIVE_UP, recovery.onFailure(code, 90_000L))
        }
    }

    @Test
    fun nonIoErrorsNeverReconnect() {
        val recovery = PlaybackIoRecovery()

        // 2003 不是媒体、2004 HTTP 状态码、3003 容器不支持、4003 解码失败：都不是"链路被掐"。
        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(2003, 10 * 60_000L))
        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(2004, 10 * 60_000L))
        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(3003, 10 * 60_000L))
        assertEquals(PlaybackIoRecovery.Action.NONE, recovery.onFailure(4003, 10 * 60_000L))
        assertFalse(recovery.used)
    }

    @Test
    fun aNewPlaybackGetsItsOwnChance() {
        val recovery = PlaybackIoRecovery()
        recovery.onFailure(2000, 90_000L)
        assertEquals(PlaybackIoRecovery.Action.GIVE_UP, recovery.onFailure(2000, 90_000L))

        recovery.reset()

        assertFalse(recovery.used)
        assertEquals(PlaybackIoRecovery.Action.RECONNECT, recovery.onFailure(2000, 90_000L))
    }

    @Test
    fun theEvidenceLineIsVerbatim() {
        assertEquals(
            "播放IO错误：cause=SocketException message=Connection reset 位置=182s 缓冲=12s 已读字节=7340032 " +
                "请求Range=bytes=1073741824- 引擎=exo",
            PlaybackIoRecovery.ioErrorLog(
                cause = "SocketException",
                message = "Connection reset",
                positionMs = 182_400L,
                bufferedAheadMs = 12_300L,
                bytesRead = 7_340_032L,
                range = "bytes=1073741824-",
                engine = "exo",
            ),
        )
    }

    @Test
    fun unreadableFieldsAreWrittenAsUnknownNotNullAsZero() {
        assertEquals(
            "播放IO错误：cause=未知 message=未知 位置=未知 缓冲=未知 已读字节=未知 请求Range=未知 引擎=mpv",
            PlaybackIoRecovery.ioErrorLog(
                cause = null,
                message = "   ",
                positionMs = null,
                bufferedAheadMs = null,
                bytesRead = null,
                range = "",
                engine = "mpv",
            ),
        )
        // 负数也是"读不到"，不许当成 0。
        assertTrue(
            PlaybackIoRecovery.ioErrorLog(null, null, -1L, -1L, -1L, null, null)
                .contains("已读字节=未知"),
        )
    }

    @Test
    fun theMessageIsFlattenedAndCutToEightyChars() {
        val long = "unexpected end of stream\n  at okhttp3.internal.http2.Http2Stream " + "x".repeat(200)

        val line = PlaybackIoRecovery.ioErrorLog("IOException", long, 0L, 0L, 0L, null, "exo")

        assertFalse("换行必须压掉，否则这一行 grep 不到", line.contains("\n"))
        val message = line.substringAfter("message=").substringBefore(" 位置=")
        assertEquals(PlaybackIoRecovery.MESSAGE_MAX_CHARS, message.length)
        assertEquals(80, PlaybackIoRecovery.MESSAGE_MAX_CHARS)
        assertTrue(message, message.startsWith("unexpected end of stream at okhttp3"))
    }

    @Test
    fun zeroIsARealValueNotUnknown() {
        // 位置 0s / 缓冲 0s / 已读字节 0 都是"真的读到了 0"，不许被写成未知（那会把两类成因混在一起）。
        assertEquals(
            "播放IO错误：cause=ConnectException message=Failed to connect 位置=0s 缓冲=0s 已读字节=0 请求Range=未知 引擎=exo",
            PlaybackIoRecovery.ioErrorLog("ConnectException", "Failed to connect", 0L, 0L, 0L, null, "exo"),
        )
    }

    @Test
    fun rootCauseIsTheDeepestOne() {
        val root = SocketException("Connection reset")
        val wrapped = IOException("unexpected end of stream", root)

        assertEquals("SocketException", PlaybackIoRecovery.rootCauseName(wrapped))
        assertEquals("Connection reset", PlaybackIoRecovery.rootCauseMessage(wrapped))
        // 没有 cause 链的异常自己就是最内层。
        assertEquals("EOFException", PlaybackIoRecovery.rootCauseName(EOFException("unexpected end of stream")))
        assertNull(PlaybackIoRecovery.rootCause(null))
        assertNull(PlaybackIoRecovery.rootCauseName(null))
        assertTrue(
            PlaybackIoRecovery.ioErrorLog(null, null, null, null, null, null, null).startsWith("播放IO错误：cause=未知"),
        )
    }

    @Test
    fun reconnectLogsNameThePositionAndTheMediaSource() {
        assertEquals(
            "播放IO：断流重连（已播=192s 位置=192345ms 引擎=exo）",
            PlaybackIoRecovery.reconnectLog(192_345L, 192_345L, "exo"),
        )
        assertEquals(
            "播放IO：已按位置重连（mediaSourceId=src-1 位置=192345ms）",
            PlaybackIoRecovery.reconnectedLog("src-1", 192_345L),
        )
        assertEquals(
            "播放IO：已按位置重连（mediaSourceId=未知 位置=0ms）",
            PlaybackIoRecovery.reconnectedLog("  ", 0L),
        )
        assertTrue(PlaybackIoRecovery.giveUpLog().startsWith("播放IO："))
    }

    @Test
    fun theReadableFailureTextIsVerbatim() {
        assertEquals(
            "播放失败：网络连接中断（HTTP IO 2000），请重试或切换线路",
            PlaybackIoRecovery.GIVE_UP_TEXT,
        )
        // 取证行的前缀也是需求点名的那一串（grep 用）。
        assertEquals("播放IO错误：", PlaybackIoRecovery.LOG_PREFIX)
        assertEquals("未知", PlaybackIoRecovery.UNKNOWN)
    }
}
