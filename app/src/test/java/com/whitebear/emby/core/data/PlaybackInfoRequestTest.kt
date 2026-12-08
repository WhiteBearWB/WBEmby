package com.whitebear.emby.core.data

import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.support.CapturingEmbyServer
import com.whitebear.emby.support.InMemorySessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PlaybackInfo 的请求构造（[playbackInfoRequest]）：mediaSourceId 只加 query 参数，不动请求体。
 *
 * 「默认档请求体逐字节不变」这条既有约束由 PlaybackInfoBodyTest 端到端钉着；这里从两个角度补：
 *  - 纯函数：空 / 非空 / 空白 mediaSourceId 时 query 与 body 分别是什么；
 *  - 真请求：抓服务端收到的查询串，证明"不带版本时 URL 里没有任何新参数"。
 */
class PlaybackInfoRequestTest {

    /** 改前抓下来的默认档请求体原文（与 PlaybackInfoBodyTest 冻结的那一份同源）。 */
    private val defaultBody =
        """{"UserId":"u1","MaxStreamingBitrate":40000000,"DeviceProfile":{"MaxStreamingBitrate":40000000,""" +
            """"MaxStaticBitrate":40000000,"DirectPlayProfiles":[{"Type":"Video","Container":"mp4,mkv",""" +
            """"VideoCodec":"h264,hevc","AudioCodec":"aac,mp3,opus,flac"}],"TranscodingProfiles":[{"Type":"Video",""" +
            """"Container":"ts","VideoCodec":"h264","AudioCodec":"aac,mp3","Protocol":"hls","Context":"Streaming",""" +
            """"MaxAudioChannels":"2"}],"SubtitleProfiles":[{"Format":"srt","Method":"External"},""" +
            """{"Format":"ass","Method":"External"},{"Format":"vtt","Method":"External"}]}}"""

    // ---------------------------------------------------------------- 纯函数

    @Test
    fun withoutMediaSourceIdNothingNewIsAdded() {
        val request = playbackInfoRequest("u1", 40, null)

        assertEquals("默认档的查询串只有 UserId", listOf("UserId" to "u1"), request.query)
        assertEquals("默认档的请求体必须与改前逐字节一致", defaultBody, request.body)
        assertFalse("空 mediaSourceId 时请求体里绝不能出现 MediaSourceId", request.body.contains("MediaSourceId"))
    }

    @Test
    fun withMediaSourceIdOnlyTheQueryGrows() {
        val request = playbackInfoRequest("u1", 40, "source-2")

        assertEquals(
            "非空 mediaSourceId 只多一个 query 参数，且排在 UserId 之后",
            listOf("UserId" to "u1", "MediaSourceId" to "source-2"),
            request.query,
        )
        assertEquals("请求体一个字节都不动（版本只走 query）", defaultBody, request.body)
    }

    @Test
    fun blankMediaSourceIdCountsAsAbsent() {
        listOf("", "   ").forEach { blank ->
            val request = playbackInfoRequest("u1", 40, blank)
            assertEquals("空白 mediaSourceId 等同于不指定（" + blank.length + " 个空白）", 1, request.query.size)
            assertEquals(defaultBody, request.body)
        }
    }

    @Test
    fun bitrateTierStillMovesOnlyTheTwoNumbers() {
        val twenty = playbackInfoRequest("u1", 20, "source-2")
        assertEquals(
            "带版本时码率档照旧只改两个数字",
            defaultBody.replace("40000000", "20000000"),
            twenty.body,
        )
    }

    // ---------------------------------------------------------------- 真请求

    private fun <T> withServer(block: (server: CapturingEmbyServer, repository: EmbyRepositoryImpl) -> T): T =
        CapturingEmbyServer().use { server ->
            val repository = EmbyRepositoryImpl(
                context = null,
                sessionStore = InMemorySessionStore(),
                initialSession = server.session(),
                prefsProvider = { PlaybackPrefs() },
            )
            block(server, repository)
        }

    @Test
    fun defaultRequestUrlCarriesNoMediaSourceId() = withServer { server, repository ->
        runBlocking { repository.playbackInfo("m1") }
        assertEquals("默认请求的 URL 与改前一致：只有 UserId", "UserId=u1", server.queryOf("/Items/m1/PlaybackInfo"))
        assertEquals(defaultBody, server.bodyOf("/Items/m1/PlaybackInfo"))
    }

    @Test
    fun selectedSourceIsSentAsAQueryParameter() = withServer { server, repository ->
        runBlocking { repository.playbackInfo("m1", "source-2") }
        assertTrue(
            "带版本时 URL 里必须有 MediaSourceId=source-2（实际=" +
                server.queryOf("/Items/m1/PlaybackInfo") + "）",
            server.queryOf("/Items/m1/PlaybackInfo").orEmpty().contains("MediaSourceId=source-2"),
        )
        assertEquals("带版本也不改请求体", defaultBody, server.bodyOf("/Items/m1/PlaybackInfo"))
    }
}
