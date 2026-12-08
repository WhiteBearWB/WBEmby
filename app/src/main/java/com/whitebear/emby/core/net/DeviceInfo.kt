package com.whitebear.emby.core.net

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Value sources for the `X-Emby-Authorization` header; safe to call from plain JVM unit tests. */
internal object DeviceInfo {
    private const val FALLBACK_MODEL = "Android"
    private const val FALLBACK_VERSION = "1.0.0"

    fun model(context: Context?): String = try {
        val model = android.os.Build.MODEL?.trim()
        if (model.isNullOrEmpty()) FALLBACK_MODEL else model.replace("\"", "'")
    } catch (t: Throwable) {
        FALLBACK_MODEL
    }

    fun clientVersion(context: Context?): String {
        val ctx = context ?: return FALLBACK_VERSION
        return try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName?.takeIf { it.isNotBlank() }
                ?: FALLBACK_VERSION
        } catch (t: Throwable) {
            FALLBACK_VERSION
        }
    }
}

/**
 * 这台设备的 DeviceProfile（PlaybackInfo 请求体里那份）以及它隐含的码率上限。
 *
 * 码率上限：
 *  - **视频**读设置里的三档 [VIDEO_BITRATE_TIERS_MBPS]（prefs.max_video_bitrate_mbps，默认 40）；
 *  - **音频**没有独立的 DeviceProfile 字段，沿用同一条上限（今天就是 40 Mbps）。
 *
 * 默认档（40 Mbps）下这里产出的 JSON 与 1.x **逐字段一致**；只有用户主动把档位调低，两个码率字段
 * 才会跟着变。这条「默认一致」由 DeviceProfileBodyTest 用改前抓下来的请求体做断言。
 *
 * DTS / AC3 / EAC3 / TrueHD 与图形字幕（PGS）故意不列：真实 4.8 服务器随后会用 TranscodingUrl
 * 回答 HEVC+DTS+PGS 的片子，而不是把用户钉在这台盒子解不了的流上。盒子真能解的照旧直连。
 */
internal object DeviceProfile {
    /** 设置页给的正是这三档；其它值（0、99、脏数据）一律退回默认档，不做猜测。 */
    val VIDEO_BITRATE_TIERS_MBPS = listOf(40, 20, 8)

    const val DEFAULT_VIDEO_BITRATE_MBPS = 40

    /** 40 → 40_000_000（Emby 的码率字段是 bps）。 */
    fun bitrateBps(mbps: Int): Long {
        val tier = if (mbps in VIDEO_BITRATE_TIERS_MBPS) mbps else DEFAULT_VIDEO_BITRATE_MBPS
        return tier * 1_000_000L
    }

    /** The `DeviceProfile` object of a PlaybackInfo request; [mbps] is the user's video cap tier. */
    fun build(mbps: Int): JsonObject {
        val bps = bitrateBps(mbps)
        return buildJsonObject {
            put("MaxStreamingBitrate", bps)
            put("MaxStaticBitrate", bps)
            putJsonArray("DirectPlayProfiles") {
                addJsonObject {
                    put("Type", "Video")
                    put("Container", "mp4,mkv")
                    put("VideoCodec", "h264,hevc")
                    put("AudioCodec", "aac,mp3,opus,flac")
                }
            }
            putJsonArray("TranscodingProfiles") {
                addJsonObject {
                    put("Type", "Video")
                    put("Container", "ts")
                    put("VideoCodec", "h264")
                    put("AudioCodec", "aac,mp3")
                    put("Protocol", "hls")
                    put("Context", "Streaming")
                    put("MaxAudioChannels", "2")
                }
            }
            putJsonArray("SubtitleProfiles") {
                for (format in listOf("srt", "ass", "vtt")) {
                    addJsonObject {
                        put("Format", format)
                        put("Method", "External")
                    }
                }
            }
        }
    }
}
