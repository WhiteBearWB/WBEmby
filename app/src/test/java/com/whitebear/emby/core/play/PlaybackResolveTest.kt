package com.whitebear.emby.core.play

import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.core.model.PlaybackInfoResponse
import com.whitebear.emby.support.InMemorySessionStore
import com.whitebear.emby.support.MockEmby
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Direct-play vs. HLS-transcode decisions, mixing live mock data with hand-built edge cases. */
class PlaybackResolveTest {

    private lateinit var repository: EmbyRepositoryImpl
    private lateinit var session: Session
    private lateinit var moviesLibraryId: String

    @Before
    fun setUp() = runBlocking {
        MockEmby.requireRunning()
        repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        session = repository.login("127.0.0.1:8096", MockEmby.USER, MockEmby.PASSWORD)
        moviesLibraryId = repository.views().first { it.collectionType == "movies" }.id
    }

    @Test
    fun directPlayableItemResolvesToStreamUrl() = runBlocking {
        val movie = repository.items(parentId = moviesLibraryId, includeItemTypes = listOf("Movie"), limit = 1)
            .items.first()
        val info = repository.playbackInfo(movie.id)

        val resolved = PlaybackResolver.resolve(session.apiBase, session.token, movie.id, info, PlaybackPrefs())

        assertEquals(PlaybackResolver.METHOD_DIRECT, resolved.playMethod)
        assertFalse(resolved.isHls)
        assertTrue(resolved.url.startsWith(MockEmby.BASE))
        assertTrue(resolved.url.contains("/videos/${movie.id}/stream"))
        assertTrue(resolved.url.contains("api_key=${MockEmby.TOKEN}"))
        assertEquals(movie.id, resolved.mediaSourceId)
        assertTrue(resolved.playSessionId.isNotBlank())
    }

    @Test
    fun transcodeOnlyItemResolvesToHls() = runBlocking {
        val item = repository.items(
            parentId = moviesLibraryId,
            includeItemTypes = listOf("Movie"),
            searchTerm = "转码专用测试片",
            limit = 1,
        ).items.first()
        val info = repository.playbackInfo(item.id)
        assertFalse("mock 中该条目必须声明 SupportsDirectPlay=false", info.mediaSources.first().supportsDirectPlay)

        val resolved = PlaybackResolver.resolve(session.apiBase, session.token, item.id, info, PlaybackPrefs())

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.isHls)
        assertTrue(resolved.url.contains("/videos/${item.id}/master.m3u8"))
        assertTrue(resolved.url.contains("api_key=${MockEmby.TOKEN}"))
        assertTrue(resolved.url.startsWith(MockEmby.BASE))
    }

    @Test
    fun forceTranscodeFlipsADirectItemToHls() = runBlocking {
        val movie = repository.items(parentId = moviesLibraryId, includeItemTypes = listOf("Movie"), limit = 1)
            .items.first()
        val info = repository.playbackInfo(movie.id)

        val resolved = PlaybackResolver.resolve(
            session.apiBase,
            session.token,
            movie.id,
            info,
            PlaybackPrefs(forceTranscode = true, maxBitrateKbps = 4000),
        )

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.isHls)
        assertTrue(resolved.url.contains("MaxStreamingBitrate=4000000"))
    }

    /**
     * Real Emby 4.8 answers a direct-playable source with `TranscodingUrl=null` (verified against a
     * live 4.8.11 server), so "force transcode" has to address the HLS endpoint itself.
     */
    @Test
    fun forcedTranscodeBuildsTheHlsUrlWhenServerSendsNone() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(
                source(
                    transcode = null,
                    direct = "/videos/892913/original.mkv?MediaSourceId=x&api_key=server-key",
                ),
            ),
            playSessionId = "ps-8",
        )

        val resolved = PlaybackResolver.resolve(
            "https://media.example.com", "tok", "892913", info, PlaybackPrefs(forceTranscode = true),
        )

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.isHls)
        assertTrue(resolved.url.startsWith("https://media.example.com/videos/892913/master.m3u8?"))
        assertTrue(resolved.url.contains("MediaSourceId=x"))
        assertTrue(resolved.url.contains("PlaySessionId=ps-8"))
        assertTrue(resolved.url.contains("api_key=tok"))
        assertTrue(resolved.url.contains("VideoCodec=h264"))
        assertTrue(resolved.url.contains("AudioCodec=aac,mp3"))
        assertTrue(resolved.url.contains("TranscodingContainer=ts"))
        assertTrue(resolved.url.contains("TranscodingProtocol=hls"))
        assertTrue(resolved.url.contains("Static=true"))
        assertFalse(resolved.url.contains("MaxStreamingBitrate"))
        assertEquals("媒体源 id 用服务器返回的那个，而不是 itemId", "x", resolved.mediaSourceId)
    }

    @Test
    fun theSameSourceStillDirectPlaysWithoutForceTranscode() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(
                source(transcode = null, direct = "/videos/892913/original.mkv?MediaSourceId=x&api_key=server-key"),
            ),
            playSessionId = "ps-9",
        )

        val resolved = PlaybackResolver.resolve(
            "https://media.example.com", "tok", "892913", info, PlaybackPrefs(),
        )

        assertEquals(PlaybackResolver.METHOD_DIRECT, resolved.playMethod)
        assertFalse(resolved.isHls)
        assertEquals("https://media.example.com/videos/892913/original.mkv?MediaSourceId=x&api_key=server-key", resolved.url)
    }

    @Test
    fun synthesizedHlsHonoursTheBitrateCap() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(transcode = null)),
            playSessionId = "ps-10",
        )

        val resolved = PlaybackResolver.resolve(
            "http://h:8096", "tok", "7", info, PlaybackPrefs(forceTranscode = true, maxBitrateKbps = 8000),
        )

        assertTrue(resolved.isHls)
        assertTrue(resolved.url.contains("MaxStreamingBitrate=8000000"))
    }

    @Test
    fun bitrateOverBudgetAlsoBuildsHlsWhenServerSendsNone() {
        // Mirrors the real source: 10211539 bps HEVC+DTS with a 4000 kbps cap.
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(bitrate = 10_211_539L, transcode = null)),
            playSessionId = "ps-11",
        )

        val resolved = PlaybackResolver.resolve(
            "http://h:8096", "tok", "7", info, PlaybackPrefs(maxBitrateKbps = 4000),
        )

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.isHls)
        assertTrue(resolved.url.contains("MaxStreamingBitrate=4000000"))
    }

    @Test
    fun transcodeOnlySourceWithoutAnyUrlStillTranscodes() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(supportsDirectPlay = false, transcode = null, direct = null)),
            playSessionId = "ps-12",
        )

        val resolved = PlaybackResolver.resolve("http://h:8096", "tok", "7", info, PlaybackPrefs())

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.url.startsWith("http://h:8096/videos/7/master.m3u8?"))
    }

    @Test
    fun bitrateBudgetForcesTranscode() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(bitrate = 8_000_000L)),
            playSessionId = "ps-1",
        )

        val resolved = PlaybackResolver.resolve(
            "http://h:8096",
            "tok",
            "item-1",
            info,
            PlaybackPrefs(maxBitrateKbps = 1000),
        )

        assertEquals(PlaybackResolver.METHOD_TRANSCODE, resolved.playMethod)
        assertTrue(resolved.url.contains("MaxStreamingBitrate=1000000"))
    }

    @Test
    fun unknownBitrateKeepsDirectPlay() {
        val info = PlaybackInfoResponse(mediaSources = listOf(source(bitrate = null)), playSessionId = "ps-2")

        val resolved = PlaybackResolver.resolve(
            "http://h:8096",
            "tok",
            "item-2",
            info,
            PlaybackPrefs(maxBitrateKbps = 1000),
        )

        assertEquals(PlaybackResolver.METHOD_DIRECT, resolved.playMethod)
        assertFalse(resolved.url.contains("MaxStreamingBitrate"))
    }

    @Test
    fun queryStringJoiningHandlesBothShapes() {
        val withQuery = PlaybackInfoResponse(
            mediaSources = listOf(source(transcode = "/videos/x/master.m3u8?VideoCodec=h264")),
            playSessionId = "ps-3",
        )
        val resolvedWithQuery = PlaybackResolver.resolve(
            "http://h:8096/emby", "tok", "x", withQuery, PlaybackPrefs(forceTranscode = true, maxBitrateKbps = 2000),
        )
        assertEquals(
            "http://h:8096/emby/videos/x/master.m3u8?VideoCodec=h264&api_key=tok&MaxStreamingBitrate=2000000",
            resolvedWithQuery.url,
        )

        val withoutQuery = PlaybackInfoResponse(
            mediaSources = listOf(source(transcode = "/videos/x/master.m3u8")),
            playSessionId = "ps-4",
        )
        val resolvedWithoutQuery = PlaybackResolver.resolve(
            "http://h:8096", "tok", "x", withoutQuery, PlaybackPrefs(forceTranscode = true, maxBitrateKbps = 2000),
        )
        assertEquals(
            "http://h:8096/videos/x/master.m3u8?api_key=tok&MaxStreamingBitrate=2000000",
            resolvedWithoutQuery.url,
        )
    }

    @Test
    fun absoluteUrlKeepsItsOwnApiKey() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(transcode = "http://cdn.example.com/live/master.m3u8?api_key=outer")),
            playSessionId = "ps-5",
        )

        val resolved = PlaybackResolver.resolve("http://h:8096", "tok", "x", info, PlaybackPrefs(forceTranscode = true))

        assertTrue(resolved.url.startsWith("http://cdn.example.com/live/master.m3u8?api_key=outer"))
        assertEquals(1, resolved.url.split("api_key=").size - 1)
    }

    @Test
    fun missingUrlsRaiseChineseError() {
        val info = PlaybackInfoResponse(
            mediaSources = listOf(source(direct = null, transcode = null)),
            playSessionId = "ps-6",
        )

        val error = assertThrows(EmbyException::class.java) {
            PlaybackResolver.resolve("http://h:8096", "tok", "x", info, PlaybackPrefs())
        }
        assertEquals("服务器没有返回可播放地址", error.message)
    }

    @Test
    fun audioAndSubtitleStreamsAreSeparated() {
        val streams = listOf(
            MediaStreamDto(type = "Video", index = 0, codec = "h264"),
            MediaStreamDto(type = "Audio", index = 1, codec = "aac", language = "chi", isDefault = true),
            MediaStreamDto(type = "Subtitle", index = 2, codec = "srt", isExternal = true, deliveryUrl = "/videos/x/0/Subtitles/2/0/Stream.srt"),
        )
        val info = PlaybackInfoResponse(mediaSources = listOf(source(streams = streams)), playSessionId = "ps-7")

        val resolved = PlaybackResolver.resolve("http://h:8096", "tok", "x", info, PlaybackPrefs())

        assertEquals(1, resolved.audioStreams.size)
        assertEquals("aac", resolved.audioStreams.first().codec)
        assertEquals(1, resolved.subtitleStreams.size)
        assertTrue(resolved.subtitleStreams.first().isExternal)
    }

    private fun source(
        bitrate: Long? = null,
        direct: String? = "/videos/x/stream?Static=true",
        transcode: String? = "/videos/x/master.m3u8",
        supportsDirectPlay: Boolean = true,
        streams: List<MediaStreamDto> = emptyList(),
    ) = MediaSourceDto(
        id = "x",
        supportsDirectPlay = supportsDirectPlay,
        supportsDirectStream = true,
        supportsTranscoding = true,
        directStreamUrl = direct,
        transcodingUrl = transcode,
        transcodingSubProtocol = "hls",
        bitrate = bitrate,
        mediaStreams = streams,
    )
}
