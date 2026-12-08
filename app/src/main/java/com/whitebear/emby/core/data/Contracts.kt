package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.AuthResult
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import com.whitebear.emby.core.model.PlaybackInfoResponse
import com.whitebear.emby.core.model.PublicSystemInfo
import com.whitebear.emby.core.model.UserData
import kotlinx.coroutines.flow.StateFlow

/** Persisted login session. [apiBase] already contains the resolved Emby API prefix, e.g. `http://host:8096/emby`. */
data class Session(
    val serverUrl: String,
    val apiBase: String,
    val token: String,
    val userId: String,
    val userName: String,
    val serverName: String = "",
    val serverVersion: String = "",
    val deviceId: String = "",
)

/** [PlaybackPrefs.playerEngine] value that selects the bundled libmpv. */
const val PLAYER_ENGINE_MPV = "MPV"

/** [PlaybackPrefs.playerEngine] value of the system-decoder player — also the engine used when never chosen. */
const val PLAYER_ENGINE_EXOPLAYER = "EXOPLAYER"

/** [PlaybackPrefs.decodeMode]: let each engine decide (mpv keeps its VO plan, ExoPlayer keeps its decoders). */
const val DECODE_MODE_AUTO = "AUTO"

/** [PlaybackPrefs.decodeMode]: ask for hardware decoding first (mpv: `hwdec=mediacodec`). */
const val DECODE_MODE_HW = "HW"

/** [PlaybackPrefs.decodeMode]: software only (mpv: `hwdec=no`). */
const val DECODE_MODE_SW = "SW"

/** [PlaybackPrefs.scaleMode]: keep the aspect ratio, bars where needed. */
const val SCALE_MODE_FIT = "FIT"

/** [PlaybackPrefs.scaleMode]: stretch to the window (aspect ignored). */
const val SCALE_MODE_STRETCH = "STRETCH"

/** [PlaybackPrefs.scaleMode]: fill the window, crop what does not fit. */
const val SCALE_MODE_CROP = "CROP"

/** [PlaybackPrefs.transcodeQuality]: no extra cap, the server's own quality. */
const val TRANSCODE_QUALITY_ORIGINAL = "ORIGINAL"

/**
 * [PlaybackPrefs.forceFfmpegAudio] 的默认值：**开**。
 *
 * 新装用户从第一场播放起就是"ExoPlayer 优先用内置 FFmpeg 解码器处理音轨"—— AC3/E-AC3/DTS/TrueHD
 * 这类本机 MediaCodec 没有的音轨因此能出声，而不是静音或整片交给 mpv 软解。
 *
 * 已有用户在磁盘上写过 `false` 的仍然是 `false`：落盘解码只在**缺键**时回落到这个默认值
 * （见 StoreCodec.decodePrefs），绝不覆盖用户自己关掉的选择。
 */
const val FORCE_FFMPEG_AUDIO_DEFAULT = true

/** Audio codec order the default audio track is picked with, best first (see AudioCodecPriority). */
const val DEFAULT_AUDIO_CODEC_PRIORITY = "AAC,AC3,EAC3,DTS,TRUEHD,FLAC"

/** [EmbyRepository.reportProgress] 的 eventName 默认值：进度心跳在 Emby 里就叫 TimeUpdate。 */
const val EVENT_TIME_UPDATE = "TimeUpdate"

data class PlaybackPrefs(
    /** Deprecated: the bitrate-cap UI was removed in 1.1; kept so old persisted state still parses. */
    val maxBitrateKbps: Int = 0,
    val forceTranscode: Boolean = false,
    val autoPlayNext: Boolean = true,
    val preferredAudioLanguage: String = "",
    val subtitlesEnabled: Boolean = true,
    /** XS | SMALL | MEDIUM | LARGE | XL — five-step card size slider. */
    val posterScale: String = "MEDIUM",
    /** MPV | EXOPLAYER — playback engine. MPV falls back to the built-in player when not installed. */
    val playerEngine: String = PLAYER_ENGINE_EXOPLAYER,
    /**
     * Whether [playerEngine] is a value the **user** picked, not a default some build wrote on its own.
     *
     * Builds up to 1.2 shipped `MPV` as the default and persisted it on every save, so a stored `MPV`
     * says nothing about the user's intent. Only this flag does — see [chosenPlayerEngine]. A file that
     * predates the flag has no key and decodes to `false` (= never chosen), which *is* the one-time
     * migration: no rewrite needed, old installs simply fall back to ExoPlayer until the user picks.
     */
    val playerEngineChosen: Boolean = false,
    /** Winning libmpv video-output plan id ("" = probe on next playback). */
    val mpvVoPlan: String = "",
    /** null = never probed, true = libmpv renders here, false = fall back to ExoPlayer without retrying. */
    val mpvVideoSupported: Boolean? = null,
    /**
     * The build + VO plan [mpvVideoSupported] was measured on, as `<versionCode>:<mpvVoPlan>`.
     *
     * A verdict that does not match the running build is treated as *unknown* (see
     * PlayerViewModel.mpvVideoSupportedNow), so one failed probe by an older APK can never disable
     * libass for good — the worst case is one fresh probe per build.
     */
    val mpvSupportStamp: String = "",
    /** Draws mpv's vo/vid/sid state on screen (screencap cannot capture the video layer). */
    val mpvDebugOverlay: Boolean = false,
    /** default | media-overlay | on-top | texture — how libmpv's surface is composited. */
    val mpvSurfaceMode: String = "texture",
    /** Play ASS/SSA titles with the built-in MPV engine, which renders them through libass. */
    val assPreferMpv: Boolean = true,
    val showWatchedBadge: Boolean = true,
    /** SortName | DateCreated | ProductionYear | CommunityRating */
    val defaultSort: String = "DateCreated",
    /** Deprecated (removed from the settings UI in 1.2). */
    val uiAnimations: Boolean = true,
    /** Deprecated (removed from the settings UI in 1.2); kept so old state still parses. */
    val imageQuality: Int = 90,
    val preferredSubtitleLanguage: String = "chi",
    val autoResume: Boolean = true,
    // ---------------------------------------------------------------- A5 解码 / 音画微调
    /** [DECODE_MODE_AUTO] / [DECODE_MODE_HW] / [DECODE_MODE_SW]. mpv maps it onto `hwdec`; ExoPlayer has no
     *  public "software only" switch, so there it only picks the decoder-fallback policy (see PlayerViewModel). */
    val decodeMode: String = DECODE_MODE_AUTO,
    /** ExoPlayer: try the bundled FFmpeg audio extension before the platform decoder (PREFER vs ON). */
    val forceFfmpegAudio: Boolean = FORCE_FFMPEG_AUDIO_DEFAULT,
    /** Audio delay compensation in ms; forwarded to libmpv as `audio-delay`. */
    val audioDelayMs: Int = 0,
    /** [SCALE_MODE_FIT] / [SCALE_MODE_STRETCH] / [SCALE_MODE_CROP] — video scaling. */
    val scaleMode: String = SCALE_MODE_FIT,
    // ---------------------------------------------------------------- A2 轨道记忆 / 编码优先级
    /** Rank the item's audio tracks by [audioCodecPriority] when nothing was picked yet. */
    val preferPassthroughAudio: Boolean = true,
    /** Comma separated codec ids, best first; see AudioCodecPriority for the canonical list. */
    val audioCodecPriority: String = DEFAULT_AUDIO_CODEC_PRIORITY,
    /** Persisted audio/subtitle picks, keyed per movie or per series (see TrackMemoryCodec). */
    val trackMemory: String = "",
    // ---------------------------------------------------------------- A1 起播解析
    /** Video bitrate ceiling in Mbps: 40 (default) / 20 / 8. Translated into the resolver's kbps cap. */
    val maxVideoBitrateMbps: Int = 40,
    /** [TRANSCODE_QUALITY_ORIGINAL] / HIGH / MEDIUM / LOW — quality target when the server has to transcode. */
    val transcodeQuality: String = TRANSCODE_QUALITY_ORIGINAL,
    // ---------------------------------------------------------------- B2 倍速 / 步长
    /** Remembered playback speed in permille (1000 = 1.0x, range 500..3000). */
    val playbackSpeedPermille: Int = 1000,
    /** Seek step of the left/right keys in seconds: 5..60 in steps of 5 (default 10). */
    val seekStepSeconds: Int = 10,
    // ---------------------------------------------------------------- B4 跳过片头片尾
    val skipIntro: Boolean = false,
    val skipOutro: Boolean = false,
    // ---------------------------------------------------------------- D4 网络代理
    /** HTTP/SOCKS5 proxy for every API request; [ProxyConfig] defaults to "no proxy". */
    val proxy: ProxyConfig = ProxyConfig(),
    // ---------------------------------------------------------------- A7 崩溃守卫
    /** True while libmpv owned playback; a native crash with this flag set disables mpv for the next run. */
    val mpvPlayingMark: Boolean = false,
)

/**
 * The single read path for "which engine did the user actually ask for" — the player
 * (`PlayerViewModel.forcedEngine`) and the settings page both go through it.
 *
 * `null` = never chosen: pre-1.3 builds wrote their own default into the store, so [PlaybackPrefs.playerEngine]
 * alone cannot be trusted ([PlaybackPrefs.playerEngineChosen] is the only honest signal). Callers fall back
 * to [PLAYER_ENGINE_EXOPLAYER] — measured ~2s faster to first frame than libmpv's software decode on the
 * device this was tuned against. An unrecognised string is treated the same as "never chosen": bad data
 * must not lock playback into an engine that does not exist.
 */
fun PlaybackPrefs.chosenPlayerEngine(): String? {
    if (!playerEngineChosen) return null
    return when {
        playerEngine.trim().equals(PLAYER_ENGINE_MPV, ignoreCase = true) -> PLAYER_ENGINE_MPV
        playerEngine.trim().equals(PLAYER_ENGINE_EXOPLAYER, ignoreCase = true) -> PLAYER_ENGINE_EXOPLAYER
        else -> null
    }
}

/**
 * 用户在设置页把引擎切到 [key] 时需要落盘的那一笔 edit；**null = 不写**。
 *
 * 判据是"当前有效引擎"（[chosenPlayerEngine] 回退 [PLAYER_ENGINE_EXOPLAYER]），不是存储里的那个串：
 * 存储里的 [PLAYER_ENGINE_MPV] 可能是旧版本自己写的默认值，只有 [PlaybackPrefs.playerEngineChosen]
 * 才能把它读成"用户要的"。于是两类空动作都不会再改状态：
 *  - 这一下没有真的改变有效引擎（回调落在了当前档上）→ 不写，也就不会凭一次空动作把
 *    "用户选过"的标记置起来，把用户终身锁进一个他从没选过的引擎；
 *  - 认不出的字符串 → 不写，坏数据不会把播放钉在一个不存在的引擎上。
 */
fun PlaybackPrefs.withChosenEngine(key: String): PlaybackPrefs? {
    val target = when {
        key.trim().equals(PLAYER_ENGINE_MPV, ignoreCase = true) -> PLAYER_ENGINE_MPV
        key.trim().equals(PLAYER_ENGINE_EXOPLAYER, ignoreCase = true) -> PLAYER_ENGINE_EXOPLAYER
        else -> return null
    }
    if (target == (chosenPlayerEngine() ?: PLAYER_ENGINE_EXOPLAYER)) return null
    return copy(playerEngine = target, playerEngineChosen = true)
}

/** One remembered server, with the last successful login so switching back needs no re-login. */
data class SavedServer(
    val address: String,
    val apiBase: String,
    val name: String = "",
    val version: String = "",
    val userName: String? = null,
    val userId: String? = null,
    val token: String? = null,
    val lastUsedAt: Long = 0L,
    /**
     * The password this server was last logged in with. Kept only so a 401 can be re-authenticated
     * silently (D2): Emby has no token refresh, `AuthenticateByName` needs the password every time.
     * Never logged, never rendered.
     */
    val password: String? = null,
    /** 0..N alternative endpoints to the same server; [address]/[apiBase] remain the main line. */
    val lines: List<ServerLine> = emptyList(),
    /** [MAIN_LINE] or a 0-based index into [lines]: the endpoint the last successful connect used. */
    val activeLine: Int = MAIN_LINE,
)

interface SessionStore {
    val session: StateFlow<Session?>
    /** Every server the user has connected to, most recent first. */
    val servers: StateFlow<List<SavedServer>>
    /** Persists the session and upserts the corresponding [SavedServer]. */
    suspend fun save(session: Session)
    /** Logs out the current server but keeps it in [servers]. */
    suspend fun clear()
    /** Activates a remembered server; returns false when it has no usable token (caller must show login). */
    suspend fun switchTo(apiBase: String): Boolean
    /** Removes one remembered server. */
    suspend fun forget(apiBase: String)
    /** Device id used for the Emby device header; stable across launches. */
    suspend fun deviceId(): String

    // ------------------------------------------------------------------ D1 备用线路 / D2 静默重登
    //
    // 这几个都有默认实现：它们只在真机上用得到（UI 只拿到 SessionStore 接口），而 JVM 测试里的
    // 冒名实现（InMemorySessionStore 之类）没必要跟着改一遍 —— 默认的"没有备用线路、没有口令"
    // 就是单线路安装本来的行为。

    /** The password saved for [apiBase], or null when this server was never logged in with one. */
    suspend fun password(apiBase: String): String? = null

    /** Records (or replaces) the password used for [apiBase]; called right after a successful login. */
    suspend fun rememberPassword(apiBase: String, password: String) {}

    /** Appends [line] to the server [apiBase]; false when the server is unknown or the line has no host. */
    suspend fun addLine(apiBase: String, line: ServerLine): Boolean = false

    /** Removes the line at [index] of the server [apiBase]; false when that index does not exist. */
    suspend fun removeLine(apiBase: String, index: Int): Boolean = false

    /** Moves the line at [index] by [delta] positions (-1 up, +1 down); false when it cannot move. */
    suspend fun moveLine(apiBase: String, index: Int, delta: Int): Boolean = false

    /**
     * Connects through one line of the server [apiBase]: [MAIN_LINE] for the main line, otherwise the
     * 0-based position in its [SavedServer.lines]. [settledApiBase] is the endpoint the speed test saw
     * answer, remembered so the next launch talks to the same prefix.
     *
     * Returns false when the server or line is unknown or the record has no token (caller shows login).
     */
    suspend fun switchToLine(apiBase: String, line: Int, settledApiBase: String = ""): Boolean = false

    /**
     * 用 [servers] 整份替换记住的服务器列表（D5 配置导入）。当前登录的会话键不动：导入配置
     * 不该顺手把用户登出，那要用户自己在服务器页点。
     *
     * 默认 false = "这个存储不支持整份替换"，JVM 测试里的冒名实现不必跟着改。
     */
    suspend fun replaceServers(servers: List<SavedServer>): Boolean = false
}

interface PrefsStore {
    val prefs: StateFlow<PlaybackPrefs>
    suspend fun update(transform: (PlaybackPrefs) -> PlaybackPrefs)
}

/** Raised for any non-2xx or transport failure; [message] is already user-presentable Chinese text. */
class EmbyException(message: String, val statusCode: Int = 0, cause: Throwable? = null) : Exception(message, cause)

interface EmbyRepository {
    /** Server discovery against a user-entered address; resolves the Emby API prefix and caches nothing. */
    suspend fun probeServer(address: String): PublicSystemInfo

    /** Authenticates and persists the resulting [Session]. */
    suspend fun login(address: String, username: String, password: String): Session

    suspend fun logout()

    suspend fun views(): List<ItemDto>
    suspend fun resume(limit: Int = 12): List<ItemDto>
    suspend fun latest(parentId: String? = null, limit: Int = 16): List<ItemDto>
    suspend fun items(
        parentId: String? = null,
        includeItemTypes: List<String> = emptyList(),
        recursive: Boolean = true,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        startIndex: Int = 0,
        limit: Int = 60,
        searchTerm: String? = null,
        filters: List<String> = emptyList(),
    ): ItemsResult

    /** Items a person took part in (used by the person page). */
    suspend fun personItems(personId: String, startIndex: Int = 0, limit: Int = 60): ItemsResult

    suspend fun item(itemId: String): ItemDto
    suspend fun seasons(seriesId: String): List<ItemDto>
    suspend fun episodes(seriesId: String, seasonId: String? = null): List<ItemDto>
    suspend fun nextUp(seriesId: String, limit: Int = 1): List<ItemDto>

    suspend fun setPlayed(itemId: String, played: Boolean): UserData?
    suspend fun setFavorite(itemId: String, favorite: Boolean): UserData?

    /**
     * 取播放信息。
     *
     * [mediaSourceId] 非空时随请求带上 `MediaSourceId`（query），让服务器**按这一版**生成流地址 /
     * 转码参数；为空时请求与改前逐字节一致（默认版本，见 [playbackInfoRequest]）。
     * 既有调用点一个都不用改：缺省即"不问版本"。
     */
    suspend fun playbackInfo(itemId: String, mediaSourceId: String? = null): PlaybackInfoResponse

    /**
     * 会话上报（A3）。前五个参数是 1.x 就有的，后面全部带默认值——**既有调用点一个都不用改**，
     * 缺省时请求体与 1.x 完全一致（0 / 1.0 / 空列表的字段直接不进 body）：
     *  - [playbackRate] 倍速（1.0 = 原速），对应 PlaybackRate；
     *  - [runTimeTicks] 片长，对应 RunTimeTicks（<= 0 表示未知，省略）；
     *  - [nextEpisodeIds] 剧集才有的 NowPlayingQueue：下一集 id 列表（空 = 不是剧集/没有下一集，省略）。
     * PlaySessionId / PlayMethod / PositionTicks / IsPaused 一直是必报字段，见 progressBody。
     */
    suspend fun reportPlaying(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
    )

    /** 进度心跳；[eventName] 默认 [EVENT_TIME_UPDATE]（Emby 只认这个名字当进度事件）。 */
    suspend fun reportProgress(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        isPaused: Boolean,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
        nextEpisodeIds: List<String> = emptyList(),
        eventName: String = EVENT_TIME_UPDATE,
    )

    /** Stop 除了 PositionTicks，还要报 [playedToCompletion]（看到片尾 = true）。 */
    suspend fun reportStopped(
        itemId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        mediaSourceId: String?,
        playbackRate: Double = 1.0,
        runTimeTicks: Long = 0L,
        playedToCompletion: Boolean = false,
    )

    /** Absolute image URL (with api_key) suitable for Coil. */
    fun imageUrl(itemId: String, imageType: String, tag: String? = null, maxWidth: Int? = null, maxHeight: Int? = null): String?

    /**
     * Image URL for a list item, with the fallbacks real Emby requires:
     *  - a missing image tag is NOT "no image": the server still serves the image without `tag=`;
     *  - Episodes usually carry no image of their own, so fall back to the parent `seriesId`.
     * Returns null only when there is nothing to ask for at all.
     */
    fun imageUrlFor(item: ItemDto, imageType: String = "Primary", maxWidth: Int? = null, maxHeight: Int? = null): String?
}

/** Simple service locator; initialised once in [com.whitebear.emby.EmbyApp]. */
object ServiceLocator {
    lateinit var repository: EmbyRepository
    lateinit var sessionStore: SessionStore
    lateinit var prefsStore: PrefsStore
}

/**
 * 当前生效的 [PlaybackPrefs]；读不到时返回 null。
 *
 * [ServiceLocator.prefsStore] 是 App 启动时注入的 lateinit —— JVM 单测里它没被初始化，读取会抛
 * UninitializedPropertyAccessException。这里吞掉并返回 null，让调用方退回 [PlaybackPrefs] 的默认值
 * （码率 40 Mbps 档），于是默认请求体不依赖任何全局初始化顺序。
 */
fun currentPlaybackPrefsOrNull(): PlaybackPrefs? =
    runCatching { ServiceLocator.prefsStore.prefs.value }.getOrNull()