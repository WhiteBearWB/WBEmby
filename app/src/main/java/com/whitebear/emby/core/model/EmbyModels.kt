package com.whitebear.emby.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.TimeUnit

@Serializable
data class PublicSystemInfo(
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("Id") val id: String? = null,
)

@Serializable
data class UserDto(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("HasPassword") val hasPassword: Boolean? = null,
)

@Serializable
data class AuthResult(
    @SerialName("AccessToken") val accessToken: String? = null,
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("User") val user: UserDto? = null,
)

@Serializable
data class UserData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0L,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
)

@Serializable
data class ImageTags(
    @SerialName("Primary") val primary: String? = null,
    @SerialName("Backdrop") val backdrop: String? = null,
    @SerialName("Thumb") val thumb: String? = null,
    @SerialName("Logo") val logo: String? = null,
)

@Serializable
data class PersonDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
)

@Serializable
data class MediaStreamDto(
    @SerialName("Type") val type: String? = null,
    @SerialName("Index") val index: Int = -1,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("Channels") val channels: Int? = null,
    /**
     * 视频 profile（H.264 的 `High` / `High 10` / `High 4:2:2` 等）。
     *
     * 这是"这条片源到底是不是 10-bit"的**第一来源**：H.264 High 10 几乎没有 Android 硬件解码器
     * （高通 OMX/C2 的 AVC 只到 High profile 8-bit），判据见 [com.whitebear.emby.ui.screens.player.VideoDecodeSupport]。
     * 有的服务器只给 Profile、有的只给 BitDepth，两者都要吃（缺省 null，ignoreUnknownKeys 语义不变）。
     */
    @SerialName("Profile") val profile: String? = null,
    /** H.264/HEVC 的 level（如 `41`）；只进诊断，不参与判定。 */
    @SerialName("Level") val level: Int? = null,
    /** 位深：10 = 10-bit（yuv420p10le）。没有 Profile 时它是唯一能看出 10-bit 的字段。 */
    @SerialName("BitDepth") val bitDepth: Int? = null,
    /** 色彩范围：`SDR` / `HDR` / `HLG` / `DOVI`。 */
    @SerialName("VideoRange") val videoRange: String? = null,
    /** 颜色空间（`bt709` 等）：只进诊断。 */
    @SerialName("ColorSpace") val colorSpace: String? = null,
)

@Serializable
data class MediaSourceDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = false,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean = false,
    @SerialName("SupportsTranscoding") val supportsTranscoding: Boolean = false,
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("TranscodingSubProtocol") val transcodingSubProtocol: String? = null,
    /**
     * 片源体积（字节）。4K 原盘轻松过 2GB，所以必须是 [Long] —— Int 在这里会溢出成负数，
     * 面板就会把一个 20GB 的片子写成"未知"。
     *
     * 这是唯一能拿到体积的地方：ExoPlayer / mpv 的运行时 API 都不给文件大小（mpv 的 file-size
     * 只有部分构建有，见 MpvLiveInfo.fileSize）。服务器不给这一项时是 null，缺字段的服务器
     * 照旧反序列化成功（ignoreUnknownKeys / 默认值语义不变）。
     */
    @SerialName("Size") val sizeBytes: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStreamDto> = emptyList(),
)

@Serializable
data class PlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<MediaSourceDto> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
)

@Serializable
data class ItemDto(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("SeasonName") val seasonName: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("ImageTags") val imageTags: ImageTags? = null,
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("PrimaryImageAspectRatio") val primaryImageAspectRatio: Double? = null,
    @SerialName("MediaSources") val mediaSources: List<MediaSourceDto> = emptyList(),
    @SerialName("People") val people: List<PersonDto> = emptyList(),
)

@Serializable
data class ItemsResult(
    @SerialName("Items") val items: List<ItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
)

const val TICKS_PER_SECOND = 10_000_000L

fun Long.ticksToMillis(): Long = this / (TICKS_PER_SECOND / 1000L)

fun Long.ticksToSeconds(): Long = this / TICKS_PER_SECOND

fun millisToTicks(millis: Long): Long = millis * (TICKS_PER_SECOND / 1000L)

fun formatDuration(millis: Long): String {
    if (millis <= 0L) return "--:--"
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, seconds)
    else String.format("%d:%02d", minutes, seconds)
}

fun formatRunTime(ticks: Long?): String =
    if (ticks == null || ticks <= 0L) "" else {
        val minutes = ticks.ticksToSeconds() / 60
        if (minutes >= 60) String.format("%d 小时 %d 分", minutes / 60, minutes % 60) else String.format("%d 分钟", minutes)
    }

val ItemDto.progressFraction: Float
    get() {
        val total = runTimeTicks ?: return 0f
        val position = userData?.playbackPositionTicks ?: 0L
        if (total <= 0L || position <= 0L) return 0f
        return (position.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

val ItemDto.isPlayable: Boolean
    get() = type == "Movie" || type == "Episode" || type == "Video" || type == "MusicVideo"