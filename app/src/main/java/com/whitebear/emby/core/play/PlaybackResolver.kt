package com.whitebear.emby.core.play

import com.whitebear.emby.core.data.EmbyException
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.model.MediaSourceDto
import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.core.model.PlaybackInfoResponse

/**
 * What the player needs to open a stream: an absolute URL plus the streams to offer in the menus.
 */
data class ResolvedPlayback(
    val url: String,
    val isHls: Boolean,
    val mediaSourceId: String?,
    val playSessionId: String,
    val playMethod: String,
    /**
     * 服务器声明的转码能力（Emby 的 `SupportsTranscoding`）。false = 这台服务器没有转码权限/没装编码器，
     * 这条流只能直连 —— 起播日志里那一句"直连 4K，服务器无转码权限，无法降低码率"读的就是它。
     */
    val supportsTranscoding: Boolean = false,
    val audioStreams: List<MediaStreamDto>,
    val subtitleStreams: List<MediaStreamDto>,
)

/**
 * Decides between direct play and HLS transcoding from the server's [PlaybackInfoResponse] and the
 * user's [PlaybackPrefs]. Emby hands back *relative* URLs, so [apiBase] and the token are needed to
 * turn them into something ExoPlayer can open.
 */
object PlaybackResolver {
    const val METHOD_DIRECT = "DirectPlay"
    const val METHOD_TRANSCODE = "Transcode"
    private const val NO_PLAYABLE_URL = "服务器没有返回可播放地址"

    fun resolve(
        apiBase: String,
        token: String,
        itemId: String,
        playbackInfo: PlaybackInfoResponse,
        prefs: PlaybackPrefs,
    ): ResolvedPlayback {
        val mediaSource = playbackInfo.mediaSources.firstOrNull()
            ?: throw EmbyException(NO_PLAYABLE_URL)

        val bitrateLimit = prefs.maxBitrateKbps.coerceAtLeast(0) * 1000L
        val sourceBitrate = mediaSource.bitrate ?: 0L
        val overBudget = bitrateLimit > 0L && sourceBitrate > 0L && sourceBitrate > bitrateLimit
        val wantsTranscode = prefs.forceTranscode || !mediaSource.supportsDirectPlay || overBudget

        val transcodeUrl = mediaSource.transcodingUrl?.takeIf { it.isNotBlank() }
        val directUrl = mediaSource.directStreamUrl?.takeIf { it.isNotBlank() }
        val mediaSourceId = mediaSource.id?.takeIf { it.isNotBlank() } ?: itemId
        val playSessionId = playbackInfo.playSessionId.orEmpty()

        val url: String
        val playMethod: String
        when {
            wantsTranscode && transcodeUrl != null -> {
                url = withBitrateLimit(absolutize(apiBase, transcodeUrl, token), bitrateLimit)
                playMethod = METHOD_TRANSCODE
            }
            // Real Emby 4.8 returns no TranscodingUrl at all while it believes direct play is fine
            // (e.g. HEVC+DTS source, SupportsDirectPlay=true). A forced transcode or a bitrate cap
            // therefore has to address the HLS endpoint itself, otherwise the setting silently does
            // nothing and DTS/PGS sources stay unplayable on this device.
            wantsTranscode -> {
                url = synthesizeHlsUrl(apiBase, token, itemId, mediaSourceId, playSessionId, bitrateLimit)
                playMethod = METHOD_TRANSCODE
            }
            directUrl != null -> {
                url = absolutize(apiBase, directUrl, token)
                playMethod = METHOD_DIRECT
            }
            transcodeUrl != null -> {
                url = withBitrateLimit(absolutize(apiBase, transcodeUrl, token), bitrateLimit)
                playMethod = METHOD_TRANSCODE
            }
            else -> throw EmbyException(NO_PLAYABLE_URL)
        }

        return ResolvedPlayback(
            url = url,
            isHls = url.contains(".m3u8", ignoreCase = true),
            mediaSourceId = mediaSourceId,
            playSessionId = playSessionId,
            playMethod = playMethod,
            supportsTranscoding = mediaSource.supportsTranscoding,
            audioStreams = streamsOf(mediaSource, "Audio"),
            subtitleStreams = streamsOf(mediaSource, "Subtitle"),
        )
    }

    private fun withBitrateLimit(url: String, bitrateLimit: Long): String =
        if (bitrateLimit > 0L) appendParam(url, "MaxStreamingBitrate", bitrateLimit.toString()) else url

    /**
     * Builds the URL Emby would have returned in `TranscodingUrl`: `/videos/{id}/master.m3u8` with a
     * ts/hls h264+aac target, so ExoPlayer can open it as an HLS source.
     */
    private fun synthesizeHlsUrl(
        apiBase: String,
        token: String,
        itemId: String,
        mediaSourceId: String?,
        playSessionId: String,
        bitrateLimit: Long,
    ): String {
        var url = "${apiBase.trimEnd('/')}/videos/$itemId/master.m3u8"
        val params = listOf(
            "MediaSourceId" to mediaSourceId,
            "PlaySessionId" to playSessionId.takeIf { it.isNotBlank() },
            "api_key" to token.takeIf { it.isNotBlank() },
            "VideoCodec" to "h264",
            "AudioCodec" to "aac,mp3",
            "TranscodingContainer" to "ts",
            "TranscodingProtocol" to "hls",
            "Static" to "true",
        )
        for ((name, value) in params) {
            if (!value.isNullOrBlank()) url = appendParam(url, name, value)
        }
        return withBitrateLimit(url, bitrateLimit)
    }

    private fun streamsOf(source: MediaSourceDto, type: String): List<MediaStreamDto> =
        source.mediaStreams.filter { it.type?.equals(type, ignoreCase = true) == true }

    private fun absolutize(apiBase: String, raw: String, token: String): String {
        val trimmed = raw.trim()
        val root = apiBase.trimEnd('/')
        val absolute = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed

            trimmed.startsWith("/") -> root + trimmed
            else -> "$root/$trimmed"
        }
        if (token.isBlank() || absolute.contains("api_key=", ignoreCase = true) ||
            absolute.contains("apikey=", ignoreCase = true)
        ) {
            return absolute
        }
        return appendParam(absolute, "api_key", token)
    }

    /** Works for URLs that already carry a query string (`?`) and for bare ones. */
    private fun appendParam(url: String, name: String, value: String): String = when {
        url.endsWith("?") || url.endsWith("&") -> "$url$name=$value"
        url.contains('?') -> "$url&$name=$value"
        else -> "$url?$name=$value"
    }
}
