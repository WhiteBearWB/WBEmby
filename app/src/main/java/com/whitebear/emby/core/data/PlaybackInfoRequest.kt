package com.whitebear.emby.core.data

import com.whitebear.emby.core.net.DeviceProfile
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * PlaybackInfo 的请求构造 —— 纯函数，一处生成查询串与请求体。
 *
 * 为什么要单独抽出来：这次给请求加了一个可选参数 [MEDIA_SOURCE_ID_PARAM]，
 * 而「默认档请求体与改前逐字节一致」是既有约束（PlaybackInfoBodyTest 拿改前抓下来的原文钉着）。
 * 构造逻辑散在请求流程里时，这个约束只能靠"读代码确认自己没多写一个字段"，抽成纯函数之后
 * 可以直接对着 query/body 断言"空 mediaSourceId 时没有多出任何参数"。
 *
 * 约定：mediaSourceId 为空 / 空白 = 不带这个参数（与改前完全一致），此时服务器按默认版本回答；
 * 非空时作为 **query** 参数发出（Emby 4.x 认 query 里的 MediaSourceId），请求体一个字节都不动。
 */
internal data class PlaybackInfoRequest(
    /** 按顺序拼进 URL 的查询参数；空值的项在传输层被跳过（见 EmbyTransport.buildUrl）。 */
    val query: List<Pair<String, String>>,
    /** JSON 请求体原文。 */
    val body: String,
)

/** Emby 的片源参数名（query）。 */
internal const val MEDIA_SOURCE_ID_PARAM = "MediaSourceId"

/**
 * 组装一次 PlaybackInfo 请求。
 *
 * @param userId 当前会话用户。
 * @param videoBitrateMbps 设置页的码率档（40/20/8，其它值由 [DeviceProfile.bitrateBps] 退回默认档）。
 * @param mediaSourceId 选中的片源 id；null/空白 = 不指定（服务器默认版本）。
 */
internal fun playbackInfoRequest(
    userId: String,
    videoBitrateMbps: Int,
    mediaSourceId: String? = null,
): PlaybackInfoRequest {
    // UserId 既在 query（真实 4.8 认这个）也在 body（PlaybackInfoDto 的同名字段），两处都发不冲突。
    // 码率档从 prefs 读（A1）：默认档 40 Mbps 下这两个数字与 1.x 完全一样。
    val body = buildJsonObject {
        put("UserId", userId)
        // 顶层字段是给只看 PlaybackInfoDto 的服务器实现用的，与 DeviceProfile 里的上限一致。
        put("MaxStreamingBitrate", DeviceProfile.bitrateBps(videoBitrateMbps))
        put("DeviceProfile", DeviceProfile.build(videoBitrateMbps))
    }.toString()
    val query = buildList {
        add("UserId" to userId)
        mediaSourceId?.takeIf { it.isNotBlank() }?.let { add(MEDIA_SOURCE_ID_PARAM to it) }
    }
    return PlaybackInfoRequest(query, body)
}
