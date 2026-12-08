package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.support.CapturingEmbyServer
import com.whitebear.emby.support.InMemorySessionStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A1：DeviceProfile 的码率档从 prefs 读，但**默认档（40 Mbps）的 PlaybackInfo 请求体必须与改前逐字节一致**。
 *
 * [BEFORE] 是改代码之前用同一个 item、同一份 session 从真实 HTTP 请求里抓下来的原文
 * （app/build/tmp/playback-bodies-before.json，抓取脚本已删，字符串原样冻结在这里）。
 */
class PlaybackInfoBodyTest {

    private val before =
        """{"UserId":"u1","MaxStreamingBitrate":40000000,"DeviceProfile":{"MaxStreamingBitrate":40000000,""" +
            """"MaxStaticBitrate":40000000,"DirectPlayProfiles":[{"Type":"Video","Container":"mp4,mkv",""" +
            """"VideoCodec":"h264,hevc","AudioCodec":"aac,mp3,opus,flac"}],"TranscodingProfiles":[{"Type":"Video",""" +
            """"Container":"ts","VideoCodec":"h264","AudioCodec":"aac,mp3","Protocol":"hls","Context":"Streaming",""" +
            """"MaxAudioChannels":"2"}],"SubtitleProfiles":[{"Format":"srt","Method":"External"},""" +
            """{"Format":"ass","Method":"External"},{"Format":"vtt","Method":"External"}]}}"""

    private fun bodyFor(prefs: PlaybackPrefs): String {
        CapturingEmbyServer().use { server ->
            val repository = EmbyRepositoryImpl(
                context = null,
                sessionStore = InMemorySessionStore(),
                initialSession = server.session(),
                prefsProvider = { prefs },
            )
            runBlocking { repository.playbackInfo("m1") }
            return server.bodyOf("/Items/m1/PlaybackInfo") ?: error("没有抓到 PlaybackInfo 请求体")
        }
    }

    @Test
    fun defaultTierSendsTheExactPreChangeBody() {
        assertEquals("默认 40 Mbps 档的请求体必须与改前逐字节一致", before, bodyFor(PlaybackPrefs()))
    }

    @Test
    fun defaultTierFieldsAreUnchangedOneByOne() {
        val json = Json.parseToJsonElement(bodyFor(PlaybackPrefs())).jsonObject
        val profile = json.getValue("DeviceProfile").jsonObject

        assertEquals("u1", json.getValue("UserId").jsonPrimitive.content)
        assertEquals("40000000", json.getValue("MaxStreamingBitrate").jsonPrimitive.content)
        assertEquals("40000000", profile.getValue("MaxStreamingBitrate").jsonPrimitive.content)
        assertEquals("40000000", profile.getValue("MaxStaticBitrate").jsonPrimitive.content)
        // 音频那一路没有独立字段，跟着同一条上限走：改前是 40 Mbps，改后默认档仍然是 40 Mbps。
        assertEquals(
            """[{"Type":"Video","Container":"mp4,mkv","VideoCodec":"h264,hevc","AudioCodec":"aac,mp3,opus,flac"}]""",
            profile.getValue("DirectPlayProfiles").toString(),
        )
        assertEquals(
            """[{"Type":"Video","Container":"ts","VideoCodec":"h264","AudioCodec":"aac,mp3","Protocol":"hls",""" +
                """"Context":"Streaming","MaxAudioChannels":"2"}]""",
            profile.getValue("TranscodingProfiles").toString(),
        )
        assertEquals(
            """[{"Format":"srt","Method":"External"},{"Format":"ass","Method":"External"},{"Format":"vtt","Method":"External"}]""",
            profile.getValue("SubtitleProfiles").toString(),
        )
    }

    @Test
    fun onlyTheBitrateNumbersMoveWithTheTier() {
        val twenty = bodyFor(PlaybackPrefs(maxVideoBitrateMbps = 20))
        assertEquals("20 Mbps 档：除了两个码率数字，请求体与默认档完全一样", before.replace("40000000", "20000000"), twenty)

        val eight = bodyFor(PlaybackPrefs(maxVideoBitrateMbps = 8))
        assertEquals("8 Mbps 档：除了两个码率数字，请求体与默认档完全一样", before.replace("40000000", "8000000"), eight)
    }

    @Test
    fun unknownTierFallsBackToTheDefault() {
        assertTrue(
            "40/20/8 以外的值一律退回默认档（请求体与改前一致）",
            bodyFor(PlaybackPrefs(maxVideoBitrateMbps = 30)) == before,
        )
    }
}
