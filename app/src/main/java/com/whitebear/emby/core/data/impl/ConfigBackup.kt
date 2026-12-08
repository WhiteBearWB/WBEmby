package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.usesEndpoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * D5 配置备份：版本号、文件结构与编解码。
 *
 * 文件长这样（键名 = 把 [StoreCodec] 的 `prefs.xxx` 前缀去掉，于是两处永远同一份映射，
 * 不会出现"偏好加了字段、备份忘了跟"这种漂移）：
 *
 * ```json
 * {
 *   "format": "wbemby.backup",
 *   "version": 1,
 *   "createdAt": 1760000000000,
 *   "appVersion": "1.0.0",
 *   "includesPasswords": false,
 *   "prefs": { "force_transcode": false, "poster_scale": "MEDIUM", ... },
 *   "servers": [ { "address": "http://host:8096", "apiBase": "...", "name": "...", ... } ]
 * }
 * ```
 *
 * 版本策略：
 *  - **只有 [BACKUP_VERSION] 这一版能被导入**。缺 version、或 version 不等于 1 —— 一律拒绝
 *    （[BackupDecode.Rejected]），不做"尽力而为"的部分导入：一个字段对不上的覆盖式导入，
 *    比干脆不导入危险得多。
 *  - **未知字段忽略**（顶层与 prefs 段都是逐个读的，多余的键直接跳过），所以把手改过的、或者
 *    以后版本加过字段的文件丢进旧版本，也不会炸。
 *  - **缺字段取默认**：prefs 段交给 [StoreCodec.decodePrefs]，每个键自己回退到 [PlaybackPrefs]
 *    的默认值；服务器段的缺字段由 [StoreCodec.decodeServers] 同样按默认处理。
 *  - 例外只有一个：**服务器段整个缺失 ≠ 空列表**。缺 = [ConfigBackup.servers] 为 null =
 *    "这份文件不谈服务器，导入时别动它们"；写了个空数组才是"一台都不要"。
 *
 * 口令策略（见 [ConfigBackup.includesPasswords]）：
 *  - 默认不写口令：[SavedServer.password] 与代理口令 `proxy_pass` 都不进 JSON；
 *  - 用户显式勾选"包含服务器口令"才写，UI 必须红字提示风险；
 *  - [SavedServer.token] **任何情况下都不写**。它是一个完整的登录凭据（拿到就能代替用户说话），
 *    而且与设备 id 绑定，跨设备复制本来也没有意义；导入后重新登录一次即可。
 */

/** 备份文件版本号。只有这一版可以导入，见 [BackupCodec.decode]。 */
const val BACKUP_VERSION = 1

/** 文件里的格式标记：用来一眼认出"这是 WBEmby 的配置备份"，而不是随便一个 JSON。 */
const val BACKUP_FORMAT = "wbemby.backup"

/** [StoreCodec] 偏好键的前缀；备份文件里去掉它，读回来再补上。 */
private const val PREFS_PREFIX = "prefs."

/** 一份可导入 / 导出的配置快照。 */
data class ConfigBackup(
    val prefs: PlaybackPrefs = PlaybackPrefs(),
    /** null = 文件没带服务器段（导入时保持现有服务器不动）；空列表 = 文件明确写了"没有服务器"。 */
    val servers: List<SavedServer>? = null,
    /** 这份文件是否写了明文口令（只用于 UI 提示，导入时不影响解码）。 */
    val includesPasswords: Boolean = false,
)

/** [BackupCodec.decode] 的结果：要么能用，要么带着一句可展示的中文原因被拒绝。 */
sealed interface BackupDecode {
    data class Ok(val backup: ConfigBackup) : BackupDecode
    data class Rejected(val reason: String) : BackupDecode
}

/** 导入前逐项展示的一行：改了什么、从什么变成什么。 */
data class BackupChange(val label: String, val from: String, val to: String)

object BackupCodec {

    private val writer = Json { prettyPrint = true }
    private val reader = Json { ignoreUnknownKeys = true }

    /** 写成 JSON 文本。[createdAt] / [appVersion] 只做记录，解码时不看它们。 */
    fun encode(backup: ConfigBackup, createdAt: Long, appVersion: String): String {
        val root = buildJsonObject {
            put("format", BACKUP_FORMAT)
            put("version", BACKUP_VERSION)
            put("createdAt", createdAt)
            put("appVersion", appVersion)
            put("includesPasswords", backup.includesPasswords)
            put("prefs", encodePrefs(backup.prefs, backup.includesPasswords))
            backup.servers?.let { put("servers", encodeServers(it, backup.includesPasswords)) }
        }
        return writer.encodeToString(root)
    }

    /** 永不抛异常：读不懂的输入变成 [BackupDecode.Rejected]。 */
    fun decode(text: String): BackupDecode {
        val root = runCatching { reader.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: return BackupDecode.Rejected("这不是有效的 JSON 配置文件")

        val format = (root["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format != null && format != BACKUP_FORMAT) {
            return BackupDecode.Rejected("这不是 WBEmby 的配置备份（format=$format）")
        }

        val version = (root["version"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull
            ?: return BackupDecode.Rejected("备份缺少版本号，无法确认兼容性")
        if (version != BACKUP_VERSION) {
            return BackupDecode.Rejected("备份版本 $version 与当前版本 $BACKUP_VERSION 不兼容")
        }

        val prefs = (root["prefs"] as? JsonObject)?.let { decodePrefs(it) } ?: PlaybackPrefs()
        val servers = decodeServers(root["servers"])
        val includesPasswords = (root["includesPasswords"] as? JsonPrimitive)?.booleanOrNull ?: false
        return BackupDecode.Ok(ConfigBackup(prefs, servers, includesPasswords))
    }

    // ------------------------------------------------------------------ prefs 段

    private fun encodePrefs(prefs: PlaybackPrefs, withPasswords: Boolean): JsonObject =
        buildJsonObject {
            for ((key, value) in StoreCodec.encodePrefs(prefs)) {
                // 代理口令同样是明文口令，默认一个字节都不写。
                if (!withPasswords && key == StoreCodec.PROXY_PASS) continue
                put(key.removePrefix(PREFS_PREFIX), jsonValue(value))
            }
        }

    private fun decodePrefs(obj: JsonObject): PlaybackPrefs {
        val values = HashMap<String, Any?>(obj.size)
        for ((key, element) in obj) {
            val value = primitiveValue(element) ?: continue
            values[PREFS_PREFIX + key] = value
        }
        return StoreCodec.decodePrefs(values)
    }

    // ------------------------------------------------------------------ servers 段

    private fun encodeServers(servers: List<SavedServer>, withPasswords: Boolean): JsonElement =
        reader.parseToJsonElement(StoreCodec.encodeServers(servers.map { it.forBackup(withPasswords) }))

    private fun decodeServers(element: JsonElement?): List<SavedServer>? {
        val array = element as? JsonArray ?: return null
        return StoreCodec.decodeServers(array.toString())
    }

    /** 令牌永不进文件；口令只在用户显式勾选时才留。 */
    private fun SavedServer.forBackup(withPasswords: Boolean): SavedServer = copy(
        token = null,
        password = if (withPasswords) password else null,
    )

    // ------------------------------------------------------------------ 值 <-> JSON

    private fun jsonValue(value: Any): JsonElement = when (value) {
        is Boolean -> JsonPrimitive(value)
        is Int -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    /** 只认标量；类型按 JSON 自己的写法还原（字符串 "true" 仍是字符串，[StoreCodec.decodePrefs] 自己判）。 */
    private fun primitiveValue(element: JsonElement): Any? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        if (primitive.isString) return primitive.content
        return primitive.booleanOrNull
            ?: primitive.longOrNull?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            ?: primitive.content
    }
}

// ---------------------------------------------------------------------- 导入前的逐项差异

/** 偏好里真正会变的项，按 [StoreCodec.encodePrefs] 的键序（= 设置页的阅读顺序）。 */
fun prefsChanges(before: PlaybackPrefs, after: PlaybackPrefs): List<BackupChange> {
    val old = StoreCodec.encodePrefs(before)
    val new = StoreCodec.encodePrefs(after)
    val changes = mutableListOf<BackupChange>()
    for ((key, to) in new) {
        val from = old[key]
        if (from == to) continue
        val short = key.removePrefix(PREFS_PREFIX)
        changes += BackupChange(prefLabel(short), displayValue(short, from), displayValue(short, to))
    }
    return changes
}

/** 服务器列表会怎么变：新增 / 移除 / 更新（账号、线路、口令、令牌有变就算更新）。 */
fun serverChanges(current: List<SavedServer>, imported: List<SavedServer>): List<BackupChange> {
    val changes = mutableListOf<BackupChange>()
    val kept = current.associateBy { it.apiBase }
    val incoming = imported.associateBy { it.apiBase }
    for ((apiBase, server) in incoming) {
        val existing = kept[apiBase]
        if (existing == null) {
            changes += BackupChange("新增服务器 · " + serverLabel(server), "", "")
        } else if (serverSignature(existing) != serverSignature(server)) {
            changes += BackupChange(
                "更新服务器 · " + serverLabel(server),
                serverSignature(existing),
                serverSignature(server),
            )
        }
    }
    for ((apiBase, server) in kept) {
        if (apiBase !in incoming) changes += BackupChange("移除服务器 · " + serverLabel(server), "", "")
    }
    return changes
}

/**
 * 导入服务器列表时**永远保留当前正在用的那台**。
 *
 * 覆盖式导入本来会把登录着的服务器一起换掉：文件里没有它，用户下一次进"服务器"页就找不到
 * 自己正在用的那一台，看起来像"导入把我登出了"。所以缺的那一台补回来。
 */
fun mergeImportedServers(
    imported: List<SavedServer>,
    current: List<SavedServer>,
    sessionApiBase: String?,
): List<SavedServer> {
    val base = imported.filter { it.apiBase.isNotBlank() }.distinctBy { it.apiBase }
    val active = current.firstOrNull { it.usesEndpoint(sessionApiBase) }
    val merged = if (active != null && base.none { it.apiBase == active.apiBase }) base + active else base
    return merged.sortedByDescending { it.lastUsedAt }
}

private fun serverLabel(server: SavedServer): String = server.name.takeIf { it.isNotBlank() }
    ?: server.address.takeIf { it.isNotBlank() }
    ?: server.apiBase

private fun serverSignature(server: SavedServer): String = buildString {
    append(server.userName?.takeIf { it.isNotBlank() } ?: "未登录")
    append(" · 线路 ").append(1 + server.lines.size)
    if (!server.password.isNullOrBlank()) append(" · 有口令")
    if (!server.token.isNullOrBlank()) append(" · 有令牌")
}

/** 值 → 人话。口令只显示"有没有"，绝不把明文摊到确认页上。 */
private fun displayValue(shortKey: String, value: Any?): String = when (shortKey) {
    "proxy_pass" -> if (value?.toString().isNullOrEmpty()) "未设置" else "已设置"
    else -> value?.toString()?.takeIf { it.isNotBlank() } ?: "（空）"
}

/** 备份里每个键的中文名；认不出的键直接显示原键名（未来版本加的字段也不会变成空白）。 */
private fun prefLabel(shortKey: String): String = when (shortKey) {
    "max_bitrate_kbps" -> "码率上限（旧字段）"
    "force_transcode" -> "强制转码"
    "auto_play_next" -> "自动播放下一集"
    "preferred_audio_language" -> "首选音轨语言"
    "subtitles_enabled" -> "启用字幕"
    "poster_scale" -> "卡片尺寸"
    "player_engine" -> "播放引擎"
    "player_engine_chosen" -> "播放引擎是否手动选择过"
    "mpv_vo_plan" -> "MPV 视频输出方案"
    "mpv_video_supported" -> "MPV 视频渲染结论"
    "mpv_support_stamp" -> "MPV 结论对应的版本"
    "mpv_debug_overlay" -> "MPV 调试浮层"
    "mpv_surface_mode" -> "MPV 渲染方式"
    "ass_prefer_mpv" -> "ASS 字幕优先 MPV"
    "ass_prefer_mpv_defaulted" -> "ASS 开关标记"
    "show_watched_badge" -> "已看角标"
    "default_sort" -> "默认排序"
    "ui_animations" -> "界面动画"
    "image_quality" -> "图片质量"
    "preferred_subtitle_language" -> "首选字幕语言"
    "auto_resume" -> "自动续播"
    "decode_mode" -> "解码模式"
    "force_ffmpeg_audio" -> "优先 FFmpeg 音频"
    "audio_delay_ms" -> "音频延迟"
    "scale_mode" -> "画面缩放"
    "prefer_passthrough_audio" -> "首选直通音轨"
    "audio_codec_priority" -> "音轨编码优先级"
    "track_memory" -> "轨道记忆"
    "max_video_bitrate_mbps" -> "视频码率上限"
    "transcode_quality" -> "转码质量"
    "playback_speed_permille" -> "播放速度"
    "seek_step_seconds" -> "快进步长"
    "skip_intro" -> "跳过片头"
    "skip_outro" -> "跳过片尾"
    "mpv_playing_mark" -> "MPV 播放标记"
    "proxy_type" -> "代理类型"
    "proxy_host" -> "代理地址"
    "proxy_port" -> "代理端口"
    "proxy_user" -> "代理用户名"
    "proxy_pass" -> "代理口令"
    else -> shortKey
}
