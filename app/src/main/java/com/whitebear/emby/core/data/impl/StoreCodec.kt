package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.FORCE_FFMPEG_AUDIO_DEFAULT
import com.whitebear.emby.core.data.MAIN_LINE
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ProxyConfig
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.ServerLine
import com.whitebear.emby.core.data.Session
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Key/value codec for the two DataStore files. Deliberately free of Android types so the mapping can
 * be unit tested on a plain JVM.
 *
 * On-disk layout of `wb_session`:
 *  - `session.*` — the *current* login, the same keys every previous version wrote;
 *  - `session.servers` — a JSON array of every remembered server (newest first), the multi-server
 *    replacement for "one session per install". A file written by an older build has no such key,
 *    which is how [SessionStoreImpl] detects the record it has to migrate.
 */
internal object StoreCodec {
    const val DEVICE_ID = "device_id"
    const val SERVER_URL = "session.server_url"
    const val API_BASE = "session.api_base"
    const val TOKEN = "session.token"
    const val USER_ID = "session.user_id"
    const val USER_NAME = "session.user_name"
    const val SERVER_NAME = "session.server_name"
    const val SERVER_VERSION = "session.server_version"
    const val SESSION_DEVICE_ID = "session.device_id"
    const val SERVERS_JSON = "session.servers"

    const val MAX_BITRATE_KBPS = "prefs.max_bitrate_kbps"
    const val FORCE_TRANSCODE = "prefs.force_transcode"
    const val AUTO_PLAY_NEXT = "prefs.auto_play_next"
    const val AUDIO_LANGUAGE = "prefs.preferred_audio_language"
    const val SUBTITLES_ENABLED = "prefs.subtitles_enabled"
    const val POSTER_SCALE = "prefs.poster_scale"
    const val PLAYER_ENGINE = "prefs.player_engine"
    /**
     * Whether [PLAYER_ENGINE] is a value the user picked. Every save of a build that knows the flag
     * writes it; a missing key therefore means "written by an older build" — and those builds wrote
     * their own MPV default without asking anyone, which is exactly the case this flag disambiguates.
     * Missing = false = never chosen (the one-time migration in [decodePrefs]).
     */
    const val PLAYER_ENGINE_CHOSEN = "prefs.player_engine_chosen"
    const val MPV_VO_PLAN = "prefs.mpv_vo_plan"
    /** "" = never probed, "true"/"false" = result. Stored as text so the prefs map stays Map<String, Any>. */
    const val MPV_VIDEO_SUPPORTED = "prefs.mpv_video_supported"
    /** The build + plan the verdict above belongs to (see [PlaybackPrefs.mpvSupportStamp]). */
    const val MPV_SUPPORT_STAMP = "prefs.mpv_support_stamp"
    const val MPV_DEBUG_OVERLAY = "prefs.mpv_debug_overlay"
    const val MPV_SURFACE_MODE = "prefs.mpv_surface_mode"
    const val ASS_PREFER_MPV = "prefs.ass_prefer_mpv"
    /**
     * Marker written by every save of a build that actually owns the ASS switch. Until it exists a
     * stored [ASS_PREFER_MPV] value was never a user choice, which is what [decodePrefs] keys the
     * one-time reset on.
     */
    const val ASS_PREFER_MPV_DEFAULTED = "prefs.ass_prefer_mpv_defaulted"
    const val SHOW_WATCHED_BADGE = "prefs.show_watched_badge"
    const val DEFAULT_SORT = "prefs.default_sort"
    const val UI_ANIMATIONS = "prefs.ui_animations"
    const val IMAGE_QUALITY = "prefs.image_quality"
    const val SUBTITLE_LANGUAGE = "prefs.preferred_subtitle_language"
    const val AUTO_RESUME = "prefs.auto_resume"
    // A5 解码 / 音画微调
    const val DECODE_MODE = "prefs.decode_mode"
    const val FORCE_FFMPEG_AUDIO = "prefs.force_ffmpeg_audio"
    const val AUDIO_DELAY_MS = "prefs.audio_delay_ms"
    const val SCALE_MODE = "prefs.scale_mode"
    // A2 轨道记忆 / 编码优先级
    const val PREFER_PASSTHROUGH_AUDIO = "prefs.prefer_passthrough_audio"
    const val AUDIO_CODEC_PRIORITY = "prefs.audio_codec_priority"
    const val TRACK_MEMORY = "prefs.track_memory"
    // A1 起播解析
    const val MAX_VIDEO_BITRATE_MBPS = "prefs.max_video_bitrate_mbps"
    const val TRANSCODE_QUALITY = "prefs.transcode_quality"
    // B2 倍速 / 步长
    const val PLAYBACK_SPEED_PERMILLE = "prefs.playback_speed_permille"
    const val SEEK_STEP_SECONDS = "prefs.seek_step_seconds"
    // B4 跳过片头片尾
    const val SKIP_INTRO = "prefs.skip_intro"
    const val SKIP_OUTRO = "prefs.skip_outro"
    // A7 崩溃守卫
    const val MPV_PLAYING_MARK = "prefs.mpv_playing_mark"
    // D4 网络代理（拆成五个标量键：DataStore 的偏好表只存 Int/Boolean/String）
    const val PROXY_TYPE = "prefs.proxy_type"
    const val PROXY_HOST = "prefs.proxy_host"
    const val PROXY_PORT = "prefs.proxy_port"
    const val PROXY_USER = "prefs.proxy_user"
    const val PROXY_PASS = "prefs.proxy_pass"

    private val json = Json { ignoreUnknownKeys = true }

    fun sessionKeys(): List<String> =
        listOf(SERVER_URL, API_BASE, TOKEN, USER_ID, USER_NAME, SERVER_NAME, SERVER_VERSION, SESSION_DEVICE_ID)

    fun encodeSession(session: Session): Map<String, String> = buildMap {
        put(SERVER_URL, session.serverUrl)
        put(API_BASE, session.apiBase)
        put(TOKEN, session.token)
        put(USER_ID, session.userId)
        put(USER_NAME, session.userName)
        put(SERVER_NAME, session.serverName)
        put(SERVER_VERSION, session.serverVersion)
        put(SESSION_DEVICE_ID, session.deviceId)
    }

    /** Returns null when the file holds no usable login (first launch or after [SessionStoreImpl.clear]). */
    fun decodeSession(values: Map<String, String?>): Session? {
        fun read(key: String): String = values[key].orEmpty()
        if (read(TOKEN).isBlank() || read(API_BASE).isBlank() || read(USER_ID).isBlank()) return null
        return Session(
            serverUrl = read(SERVER_URL),
            apiBase = read(API_BASE),
            token = read(TOKEN),
            userId = read(USER_ID),
            userName = read(USER_NAME),
            serverName = read(SERVER_NAME),
            serverVersion = read(SERVER_VERSION),
            deviceId = read(SESSION_DEVICE_ID),
        )
    }

    /** The remembered-server record a successful login produces. */
    fun toSavedServer(session: Session, lastUsedAt: Long): SavedServer = SavedServer(
        address = session.serverUrl,
        apiBase = session.apiBase,
        name = session.serverName,
        version = session.serverVersion,
        userName = session.userName,
        userId = session.userId,
        token = session.token,
        lastUsedAt = lastUsedAt,
    )

    /**
     * Rebuilds the login a switch needs, or null when the record cannot log in on its own — the caller
     * must show the login screen instead. The token is the credential; the user id is required too,
     * because a session without one reaches the home screen and then 401s on every request.
     */
    fun toSession(server: SavedServer, deviceId: String): Session? {
        val token = server.token?.takeIf { it.isNotBlank() } ?: return null
        val userId = server.userId?.takeIf { it.isNotBlank() } ?: return null
        if (server.apiBase.isBlank()) return null
        // D1：记住的那条线路优先 —— 切回来时用的就是上次真正连上的端点（含测速测出来的那个前缀）。
        val apiBase = server.lines.getOrNull(server.activeLine)?.apiBase()?.takeIf { it.isNotBlank() }
            ?: server.apiBase
        return Session(
            serverUrl = server.address.ifBlank { server.apiBase },
            apiBase = apiBase,
            token = token,
            userId = userId,
            userName = server.userName.orEmpty(),
            serverName = server.name,
            serverVersion = server.version,
            deviceId = deviceId,
        )
    }

    fun encodeServers(servers: List<SavedServer>): String =
        json.encodeToString(ListSerializer(SavedServerJson.serializer()), servers.map { it.toJson() })

    /** Never throws: a hand-edited or truncated list degrades to "no remembered servers", not a crash on launch. */
    fun decodeServers(raw: String?): List<SavedServer> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(SavedServerJson.serializer()), raw)
        }.getOrNull() ?: return emptyList()
        return parsed.map { it.toSavedServer() }
            .filter { it.apiBase.isNotBlank() }
            .sortedByDescending { it.lastUsedAt }
    }

    fun encodePrefs(prefs: PlaybackPrefs): Map<String, Any> = mapOf(
        MAX_BITRATE_KBPS to prefs.maxBitrateKbps,
        FORCE_TRANSCODE to prefs.forceTranscode,
        AUTO_PLAY_NEXT to prefs.autoPlayNext,
        AUDIO_LANGUAGE to prefs.preferredAudioLanguage,
        SUBTITLES_ENABLED to prefs.subtitlesEnabled,
        POSTER_SCALE to prefs.posterScale,
        PLAYER_ENGINE to prefs.playerEngine,
        PLAYER_ENGINE_CHOSEN to prefs.playerEngineChosen,
        MPV_VO_PLAN to prefs.mpvVoPlan,
        MPV_VIDEO_SUPPORTED to (prefs.mpvVideoSupported?.toString() ?: ""),
        MPV_SUPPORT_STAMP to prefs.mpvSupportStamp,
        MPV_DEBUG_OVERLAY to prefs.mpvDebugOverlay,
        MPV_SURFACE_MODE to prefs.mpvSurfaceMode,
        ASS_PREFER_MPV to prefs.assPreferMpv,
        ASS_PREFER_MPV_DEFAULTED to true,
        SHOW_WATCHED_BADGE to prefs.showWatchedBadge,
        DEFAULT_SORT to prefs.defaultSort,
        UI_ANIMATIONS to prefs.uiAnimations,
        IMAGE_QUALITY to prefs.imageQuality,
        SUBTITLE_LANGUAGE to prefs.preferredSubtitleLanguage,
        AUTO_RESUME to prefs.autoResume,
        DECODE_MODE to prefs.decodeMode,
        FORCE_FFMPEG_AUDIO to prefs.forceFfmpegAudio,
        AUDIO_DELAY_MS to prefs.audioDelayMs,
        SCALE_MODE to prefs.scaleMode,
        PREFER_PASSTHROUGH_AUDIO to prefs.preferPassthroughAudio,
        AUDIO_CODEC_PRIORITY to prefs.audioCodecPriority,
        TRACK_MEMORY to prefs.trackMemory,
        MAX_VIDEO_BITRATE_MBPS to prefs.maxVideoBitrateMbps,
        TRANSCODE_QUALITY to prefs.transcodeQuality,
        PLAYBACK_SPEED_PERMILLE to prefs.playbackSpeedPermille,
        SEEK_STEP_SECONDS to prefs.seekStepSeconds,
        SKIP_INTRO to prefs.skipIntro,
        SKIP_OUTRO to prefs.skipOutro,
        MPV_PLAYING_MARK to prefs.mpvPlayingMark,
        PROXY_TYPE to prefs.proxy.type,
        PROXY_HOST to prefs.proxy.host,
        PROXY_PORT to prefs.proxy.port,
        PROXY_USER to prefs.proxy.username,
        PROXY_PASS to prefs.proxy.password,
    )

    /**
     * 只交出 [next] 相对 [before] 真的变了的键 —— [PrefsStoreImpl.update] 用它落盘。
     *
     * 为什么不能整份写回：内存里的 [PlaybackPrefs] 是**启动那一刻**读到的快照。用户在应用外面删掉
     * DataStore 文件之后它仍然带着旧值，于是任意一次无关的保存（切 surface、播完记 MPV 探针结论）
     * 都会把这份旧快照原样写回去，连 [PLAYER_ENGINE_CHOSEN] 一起 —— "文件已删，下一场播放却又
     * enginePref=MPV（用户显式选择）"就是这么回来的。只写变了的键，删掉的东西就不会被无关的保存复活。
     *
     * ASS 的两个键例外，每次保存都写：标记位 [ASS_PREFER_MPV_DEFAULTED] 不是 [PlaybackPrefs] 的字段，
     * 只表示"这一版有控件"，跟着 diff 走就永远等不到它（见 [decodePrefs] 的一次性迁移）。
     */
    fun encodePrefsDiff(before: PlaybackPrefs, next: PlaybackPrefs): Map<String, Any> {
        val old = encodePrefs(before)
        return encodePrefs(next).filter { (key, value) ->
            key == ASS_PREFER_MPV || key == ASS_PREFER_MPV_DEFAULTED || old[key] != value
        }
    }

    /** Every key falls back to [PlaybackPrefs]' own default, so a file written by an older build stays valid. */
    fun decodePrefs(values: Map<String, Any?>): PlaybackPrefs {
        val defaults = PlaybackPrefs()
        return PlaybackPrefs(
            maxBitrateKbps = (values[MAX_BITRATE_KBPS] as? Number)?.toInt() ?: defaults.maxBitrateKbps,
            forceTranscode = values[FORCE_TRANSCODE] as? Boolean ?: defaults.forceTranscode,
            autoPlayNext = values[AUTO_PLAY_NEXT] as? Boolean ?: defaults.autoPlayNext,
            preferredAudioLanguage = values[AUDIO_LANGUAGE] as? String ?: defaults.preferredAudioLanguage,
            subtitlesEnabled = values[SUBTITLES_ENABLED] as? Boolean ?: defaults.subtitlesEnabled,
            posterScale = values[POSTER_SCALE] as? String ?: defaults.posterScale,
            playerEngine = values[PLAYER_ENGINE] as? String ?: defaults.playerEngine,
            // 一次性迁移：缺键 = 旧版本写的。那一版把默认值 MPV 当用户选择落过盘，所以"没这个键"
            // 只能读成"用户从没选过"（false），语义直接落到默认 ExoPlayer，不需要回写磁盘。
            playerEngineChosen = values[PLAYER_ENGINE_CHOSEN] as? Boolean ?: defaults.playerEngineChosen,
            mpvVoPlan = values[MPV_VO_PLAN] as? String ?: defaults.mpvVoPlan,
            mpvVideoSupported = (values[MPV_VIDEO_SUPPORTED] as? String)?.toBooleanStrictOrNull(),
            mpvSupportStamp = values[MPV_SUPPORT_STAMP] as? String ?: defaults.mpvSupportStamp,
            mpvDebugOverlay = values[MPV_DEBUG_OVERLAY] as? Boolean ?: defaults.mpvDebugOverlay,
            mpvSurfaceMode = values[MPV_SURFACE_MODE] as? String ?: defaults.mpvSurfaceMode,
            // 一次性迁移：ASS 开关是后加的，更早的版本可能已经写过 false，但那时没有任何控件能让用户
            // 表达这个选择。标记 [ASS_PREFER_MPV_DEFAULTED] 只在"有控件之后的第一次保存"写入 —— 标记
            // 缺失就是"用户从没表过态"，此时一律重置为默认的开；标记已在，读到的值才是用户自己关的。
            assPreferMpv = if (values[ASS_PREFER_MPV_DEFAULTED] == true) {
                values[ASS_PREFER_MPV] as? Boolean ?: defaults.assPreferMpv
            } else {
                defaults.assPreferMpv
            },
            showWatchedBadge = values[SHOW_WATCHED_BADGE] as? Boolean ?: defaults.showWatchedBadge,
            defaultSort = values[DEFAULT_SORT] as? String ?: defaults.defaultSort,
            uiAnimations = values[UI_ANIMATIONS] as? Boolean ?: defaults.uiAnimations,
            imageQuality = (values[IMAGE_QUALITY] as? Number)?.toInt() ?: defaults.imageQuality,
            preferredSubtitleLanguage = values[SUBTITLE_LANGUAGE] as? String ?: defaults.preferredSubtitleLanguage,
            autoResume = values[AUTO_RESUME] as? Boolean ?: defaults.autoResume,
            decodeMode = values[DECODE_MODE] as? String ?: defaults.decodeMode,
            // 缺键 = 老版本写的（那时还没有这个设置 / 默认是关）→ 读成 [FORCE_FFMPEG_AUDIO_DEFAULT]
            // （开，与 [PlaybackPrefs] 的字段默认值同一个常量）。磁盘上写过 false 的仍然是 false：
            // 这个默认值只在**没有键**时生效，绝不覆盖用户自己关掉的选择。
            forceFfmpegAudio = values[FORCE_FFMPEG_AUDIO] as? Boolean ?: FORCE_FFMPEG_AUDIO_DEFAULT,
            audioDelayMs = (values[AUDIO_DELAY_MS] as? Number)?.toInt() ?: defaults.audioDelayMs,
            scaleMode = values[SCALE_MODE] as? String ?: defaults.scaleMode,
            preferPassthroughAudio = values[PREFER_PASSTHROUGH_AUDIO] as? Boolean ?: defaults.preferPassthroughAudio,
            audioCodecPriority = values[AUDIO_CODEC_PRIORITY] as? String ?: defaults.audioCodecPriority,
            trackMemory = values[TRACK_MEMORY] as? String ?: defaults.trackMemory,
            maxVideoBitrateMbps = (values[MAX_VIDEO_BITRATE_MBPS] as? Number)?.toInt() ?: defaults.maxVideoBitrateMbps,
            transcodeQuality = values[TRANSCODE_QUALITY] as? String ?: defaults.transcodeQuality,
            playbackSpeedPermille = (values[PLAYBACK_SPEED_PERMILLE] as? Number)?.toInt()
                ?: defaults.playbackSpeedPermille,
            seekStepSeconds = (values[SEEK_STEP_SECONDS] as? Number)?.toInt() ?: defaults.seekStepSeconds,
            skipIntro = values[SKIP_INTRO] as? Boolean ?: defaults.skipIntro,
            skipOutro = values[SKIP_OUTRO] as? Boolean ?: defaults.skipOutro,
            mpvPlayingMark = values[MPV_PLAYING_MARK] as? Boolean ?: defaults.mpvPlayingMark,
            // 没有代理键 = 从没配过代理 → ProxyConfig() 的 NONE，也就是这个设置存在之前的行为。
            proxy = ProxyConfig(
                type = values[PROXY_TYPE] as? String ?: defaults.proxy.type,
                host = values[PROXY_HOST] as? String ?: defaults.proxy.host,
                port = (values[PROXY_PORT] as? Number)?.toInt() ?: defaults.proxy.port,
                username = values[PROXY_USER] as? String ?: defaults.proxy.username,
                password = values[PROXY_PASS] as? String ?: defaults.proxy.password,
            ),
        )
    }

    /** The persisted shape of one server; kept separate so [SavedServer] stays free of serialization. */
    @Serializable
    private data class SavedServerJson(
        @SerialName("address") val address: String = "",
        @SerialName("apiBase") val apiBase: String = "",
        @SerialName("name") val name: String = "",
        @SerialName("version") val version: String = "",
        @SerialName("userName") val userName: String? = null,
        @SerialName("userId") val userId: String? = null,
        @SerialName("token") val token: String? = null,
        @SerialName("lastUsedAt") val lastUsedAt: Long = 0L,
        /** D2：只为静默重登保存，缺键（老文件）就是"没有口令"，那一路会退回"登出并回服务器页"。 */
        @SerialName("password") val password: String? = null,
        /** D1：0..N 条备用线路，缺键（老文件）就是单线路。 */
        @SerialName("lines") val lines: List<ServerLineJson> = emptyList(),
        /** D1：[MAIN_LINE] 或 lines 的下标，缺键就是主线路。 */
        @SerialName("activeLine") val activeLine: Int = MAIN_LINE,
    ) {
        fun toSavedServer(): SavedServer = SavedServer(
            address = address,
            apiBase = apiBase,
            name = name,
            version = version,
            userName = userName,
            userId = userId,
            token = token,
            lastUsedAt = lastUsedAt,
            password = password,
            lines = lines.map { it.toServerLine() },
            activeLine = activeLine,
        )
    }

    /** One 备用线路 on disk. Field-by-field so a hand-edited or older file still parses. */
    @Serializable
    private data class ServerLineJson(
        @SerialName("alias") val alias: String = "",
        @SerialName("scheme") val scheme: String = "http",
        @SerialName("host") val host: String = "",
        @SerialName("port") val port: Int = 0,
        @SerialName("path") val path: String = "",
        @SerialName("directOnly") val directOnly: Boolean = false,
        @SerialName("settledApiBase") val settledApiBase: String = "",
    ) {
        fun toServerLine(): ServerLine = ServerLine(
            alias = alias,
            scheme = scheme,
            host = host,
            port = port,
            path = path,
            directOnly = directOnly,
            settledApiBase = settledApiBase,
        )
    }

    private fun ServerLine.toJson(): ServerLineJson = ServerLineJson(
        alias = alias,
        scheme = scheme,
        host = host,
        port = port,
        path = path,
        directOnly = directOnly,
        settledApiBase = settledApiBase,
    )

    private fun SavedServer.toJson(): SavedServerJson = SavedServerJson(
        address = address,
        apiBase = apiBase,
        name = name,
        version = version,
        userName = userName,
        userId = userId,
        token = token,
        lastUsedAt = lastUsedAt,
        password = password,
        lines = lines.map { it.toJson() },
        activeLine = activeLine,
    )
}