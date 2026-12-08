package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.data.ProxyConfig
import com.whitebear.emby.core.net.proxyUrlFor

/**
 * 弱机友好的 mpv 选项组：**让这一档设备把有限的算力用在出画面上**。
 *
 * 这一组与起播窗口那几个数（`cache-secs` / `readahead` / `probesize` / `vd-lavc-threads` 的线程数）
 * 是两件不同的事，边界写在这里以免下次又被动过：
 *  - 本组每一项都**只影响已经起来之后的画质/丢帧策略**，不改变 demuxer 的预读窗口，因此不会让起播变慢；
 *  - 历史上被真机证明"改小更慢"的那三个数（v13 5525ms/4707ms → v14 7588ms/6404ms）**刻意不碰**，
 *    见 [MpvPlayer.STARTUP_CACHE_SECS]/[MpvPlayer.STARTUP_READAHEAD_SECS]/[MpvPlayer.LAVF_PROBE_BYTES]。
 *
 * 分三组：
 *  - [alwaysOptions]：任何 plan 都写。它们要么是"画音优先保音"的丢帧策略，要么是把 mpv 自己已经很好的
 *    默认值**显式钉住**（deband/interpolation 默认就是 no，写出来是为了防止别处再打开时没人发现）；
 *  - [softwareOptions]：**只在软件解码档**（`hwdec=no`）写。软件档已经跑不动了，这时唯一还有意义的
 *    取舍是"便宜的缩放器 + 便宜的色调映射"，画质让位给帧率；硬件档一个字都不改（它的瓶颈不在这些）；
 *  - [networkOptions]：与画质无关的网络项（`network-timeout`）。单独一组是为了不破坏上面那条
 *    "本组只影响起来之后的画质策略"的边界。
 *
 * 代理选项（[proxyDecision]）也在这里出决定、在同一个写入点写，但它**按每一次 loadfile 的地址**判：
 * mpv 没有 bypass 列表，详见 [proxyDecision] 的说明。
 */
internal object MpvTuning {

    /**
     * 解码跟不上时**丢帧而不是整条管线一起卡住**。
     *
     * `vo` = 只允许 VO 丢它来不及显示的那一帧：mpv 继续按音频时钟推进，声音不断、画面掉帧。
     * 默认的 `no` 会让 mpv 停下来等解码，症状正是用户说的"整个卡住"——一帧慢，后面全等。
     */
    const val FRAMEDROP = "vo"

    /** 时钟压在音频设备上：声音是连续的，画面必须追它，反过来会让音频一顿一顿（更难受）。 */
    const val VIDEO_SYNC = "audio"

    /**
     * 解码线程数 = `0`（自动，lavc 按核数取）。**不是**"不用多线程"。
     *
     * 钉死 4 的那一版（v14）真机首帧从 4707ms 掉到 6404ms：线程数写死之后与 demuxer/VO 抢时间片，
     * 反而不如让 lavc 自己按核数分配。
     *
     * 但 `0`（自动）在部分 mpv 构建上会退化成单线程 —— 10-bit H.264 1080p 软解正是最吃线程的那一类，
     * 所以**软件解码档**改用 [threadsFor]（CPU 核数，显式写死），硬件档保持 `0` 不动（那里没有意义）。
     */
    const val VD_LAVC_THREADS = "0"

    /** 软件解码档的线程数上下界：1 是下限（0 会退化成自动），16 之上对 1080p10 没有意义。 */
    const val MIN_SOFTWARE_THREADS = 1
    const val MAX_SOFTWARE_THREADS = 16

    /** CPU 核数 → `vd-lavc-threads` 的取值（纯函数，可单测）。 */
    fun threadsFor(cores: Int): String =
        cores.coerceIn(MIN_SOFTWARE_THREADS, MAX_SOFTWARE_THREADS).toString()

    /**
     * 软件解码档掉环路滤波：非参考帧跳过环内滤波（`yes` = 全部跳过，画质有损）。
     *
     * 10-bit H.264 1080p 在这类设备上只能软解，"跑不满帧率"比"少一层滤波"更难接受；硬件档一个字都不写
     * （那条路的瓶颈不在这里，瓶颈是解码器本身）。
     */
    const val VD_LAVC_FAST = "yes"

    /** 环路滤波的跳过粒度：`nonkey` = 只跳过非关键帧（保留关键帧的画质基准）。 */
    const val VD_LAVC_SKIPLOOPFILTER = "nonkey"

    /**
     * 显式关掉去色带。mpv 默认已是 `no`，这一项是**防回归**：deband 是逐帧滤波，弱机上白花算力。
     */
    const val DEBAND = "no"

    /** 同上：帧插值默认 `no`，显式写出来防止被任何一层打开（它按倍帧率渲染，弱机直接翻倍负载）。 */
    const val INTERPOLATION = "no"

    /**
     * 软件档的缩放器：`bilinear`（一次采样）而不是默认的 `lanczos`（多抽头）。
     *
     * 4K → 1080p 是 4 倍像素量的下采样，lanczos 在弱 CPU/GPU 上是这一档里最贵的一步。bilinear 便宜
     * 非常多，代价是锐度；软件档本来就跑不满帧率，先保住帧率。`cscale`（色度）与 `dscale`（下采样）
     * 的 mpv 默认已经是 bilinear，这里一并写明是为了让日志里的"这一次到底用了哪个缩放器"能被直接读到。
     */
    const val SCALE = "bilinear"
    const val CSCALE = "bilinear"
    const val DSCALE = "bilinear"

    /**
     * 软件档的 HDR 色调映射：`clip`（直接截断）而不是默认的 `bt.2390` 一族。
     *
     * 弱机软件档上，逐像素色调曲线的代价换不来观感：先出得来、不卡。硬件档不写这一项——那条路上的
     * HDR→SDR 转换是已经验证过的画面，没有测量证明它是瓶颈，就不动。
     */
    const val TONE_MAPPING = "clip"

    /**
     * 不逐帧统计 HDR 峰值（每帧一次直方图）：改用元数据的静态峰值。
     *
     * 与 [TONE_MAPPING] 一起写在软件档。mpv 若是不认这两项（老构建），`setOptionString` 返回非 0，
     * 日志里那行"不接受选项"就是证据，播放照旧。
     */
    const val HDR_COMPUTE_PEAK = "no"

    /**
     * mpv 的网络超时（秒）：mpv 的默认值长到"网络半死"时加载圈能挂很久，参考实现取 10s。
     *
     * 这一项不是画质取舍，与软件/硬件档无关，所以单独一组（[networkOptions]）：[alwaysOptions] 的
     * 分界标准是"只影响起来之后的画质/丢帧策略"，把它混进去会让那条边界失效。
     */
    const val NETWORK_TIMEOUT_SECONDS = "10"

    /** 任何 plan 都写的网络组。mpv 若不认这一项，返回码非 0 会直接出现在日志里，播放照旧。 */
    fun networkOptions(): List<Pair<String, String>> =
        listOf("network-timeout" to NETWORK_TIMEOUT_SECONDS)

    /** 一个真正写进 mpv 的选项与它的返回码（0=接受）。日志要能逐项读出"谁被拒绝了"。 */
    data class Written(val key: String, val value: String, val code: Int)

    /**
     * 任何 plan 都写的一组，顺序即写入顺序（日志与 code 一一对应）。
     *
     * @param threads `vd-lavc-threads` 的取值：硬件档保持 [VD_LAVC_THREADS]（0 = 自动），
     *   软件档由调用方传 [threadsFor]（CPU 核数）—— 见 [VD_LAVC_THREADS] 的说明。
     */
    fun alwaysOptions(threads: String = VD_LAVC_THREADS): List<Pair<String, String>> = listOf(
        "framedrop" to FRAMEDROP,
        "video-sync" to VIDEO_SYNC,
        "vd-lavc-threads" to threads,
        "deband" to DEBAND,
        "interpolation" to INTERPOLATION,
    )

    /**
     * 只在软件解码档（`hwdec=no`）写的一组。
     *
     * `vd-lavc-fast` / `vd-lavc-skiploopfilter` 与缩放器同一组、同一个理由：软件档已经跑不满帧率，
     * 环滤波再省一层算力换帧率（10-bit 片源尤其如此 —— 它连硬解都没有）。硬件档一个字都不写。
     */
    fun softwareOptions(): List<Pair<String, String>> = listOf(
        "scale" to SCALE,
        "cscale" to CSCALE,
        "dscale" to DSCALE,
        "tone-mapping" to TONE_MAPPING,
        "hdr-compute-peak" to HDR_COMPUTE_PEAK,
        "vd-lavc-fast" to VD_LAVC_FAST,
        "vd-lavc-skiploopfilter" to VD_LAVC_SKIPLOOPFILTER,
    )

    /** 这一次该写哪些：软件档 = 两组，硬件档 = 只有 [alwaysOptions]。 */
    fun options(
        softwareDecode: Boolean,
        threads: String = VD_LAVC_THREADS,
    ): List<Pair<String, String>> =
        alwaysOptions(threads) + if (softwareDecode) softwareOptions() else emptyList()

    /** 弱机调优那一行的抬头。 */
    const val TUNING_LABEL = "mpv 弱机调优选项"

    /** 代理选项那一行的抬头：同样是 `key=value(code)`，只是不该被读成"画质调优"。 */
    const val PROXY_LABEL = "mpv 代理选项"

    /** 固定格式：`mpv 弱机调优选项（0=接受）：framedrop=vo(0) video-sync=audio(0) …`。 */
    fun logLine(written: List<Written>, label: String = TUNING_LABEL): String =
        label + "（0=接受）：" + written.joinToString(" ") { item ->
            item.key + "=" + item.value + "(" + item.code + ")"
        }

    // ------------------------------------------------------------------ 代理

    /** 认证两项：mpv 用两个独立选项，值不进任何日志，返回码照旧保留（见 [redactForLog]）。 */
    fun isCredentialOption(key: String): Boolean =
        key == "http-proxy-user" || key == "http-proxy-password"

    /** 日志里替换掉的凭据。 */
    const val REDACTED = "***"

    /** 把认证两项的值换成 [REDACTED]：`key=***(0)` 仍能核对"这一项被不被接受"。 */
    fun redactForLog(written: List<Written>): List<Written> =
        written.map { item -> if (isCredentialOption(item.key)) item.copy(value = REDACTED) else item }

    /**
     * 一次 `loadfile` 的 mpv 代理判定。
     *
     * [proxyUrl] 是"这一条地址真正在用的代理"（null = 直连），[options] 是要写进 mpv 的选项，
     * [logLine] 是给人读的那一句 —— 三者都不含认证信息。
     */
    data class ProxyDecision(
        val proxyUrl: String?,
        val options: List<Pair<String, String>>,
        val logLine: String,
    )

    /**
     * mpv 侧的代理：**按这一次的地址判定**，判定规则与 OkHttp 侧同一个 [proxyUrlFor]（局域网/回环/
     * 仅直连仍直连）。
     *
     * 为什么要按地址、而不是"配了代理就整条走代理"：mpv 的 `http-proxy` 没有 bypass 列表，一旦写死，
     * 用户的局域网 Emby（最常见的那台）也会被塞进代理 —— 而 OkHttp 侧是按地址绕过的，两条栈就会
     * 打架：接口直连、媒体走代理，播放直接打不开。按 loadfile 的地址逐个判定，是唯一既让远端媒体
     * 走代理、又不动局域网直连的做法，代价是每次换地址都要再判一次（日志里写清楚了）。
     *
     * 没有代理可用时写 `http-proxy=`（空，= mpv 的默认值）把上一次可能留下的代理**清掉** —— 调用方
     * 只在"判定真的变了"时才写，所以没配代理的安装一个字都不会写，与改动前完全一致。
     */
    fun proxyDecision(config: ProxyConfig, url: String?): ProxyDecision {
        if (!config.enabled) return clearProxyDecision("mpv 代理：未配置代理（直连）")
        val proxyUrl = proxyUrlFor(config, url)
        if (proxyUrl == null) {
            return clearProxyDecision("mpv 代理：本次地址直连（局域网/回环/仅直连）")
        }
        val options = ArrayList<Pair<String, String>>(3)
        options.add("http-proxy" to proxyUrl)
        val user = config.username.trim()
        if (user.isNotEmpty()) {
            options.add("http-proxy-user" to user)
            options.add("http-proxy-password" to config.password)
        }
        return ProxyDecision(
            proxyUrl = proxyUrl,
            options = options,
            logLine = "mpv 代理：http-proxy 已设置（无 bypass 列表，按本次 loadfile 的远端地址判定）" +
                proxyUrl,
        )
    }

    /** 直连（或没有代理）时的判定：清空 http-proxy，回到 mpv 自己的默认值。 */
    private fun clearProxyDecision(reason: String): ProxyDecision = ProxyDecision(
        proxyUrl = null,
        options = listOf("http-proxy" to ""),
        logLine = reason + "，已清空 http-proxy",
    )
}

/**
 * 稳态播放的那一行诊断：**每 5 秒一条，plan 变了立刻再来一条**，一行里放齐"这次到底谁在出画面"。
 *
 * 需求给的格式（真机上一眼对比优化前后就是 grep 这一行）：
 * ```
 * mpv 播放诊断：plan=gpu-mc hwdec-current=mediacodec vo-configured=yes vo=3840x1604 fps=23.98 丢帧=0/0 缓存=4.2s 归因=解码/渲染
 * ```
 *
 * 字段全部是 mpv 的**读回值**，读不到写 `读回失败`（绝不省略字段、也不补 0——"读不到"与"真的是 0"
 * 是两条不同的结论，见 [DecodeObservability.UNREAD]）。
 */
internal object MpvPlaybackDiagnostics {

    const val PREFIX = "mpv 播放诊断："

    /** 稳态行的间隔。5s 够在 10 分钟的片子里留下上百条证据，又不会把 logcat 淹掉。 */
    const val INTERVAL_MS = 5_000L

    /**
     * 这一拍该不该打：**首次**（`lastEmittedAt <= 0`，每次 loadfile 都会重置）与 **plan 变更**立刻打，
     * 其余按 [INTERVAL_MS] 节流。
     *
     * 首次之所以强制，是因为需求要的"每次播放的第一条 plan"必须早于 5s —— 起播那一秒的 plan 就是这一场
     * 实际在用的那一档，晚 5s 就可能已经被降级换掉了。
     */
    fun due(lastEmittedAt: Long, now: Long, planChanged: Boolean): Boolean =
        planChanged || lastEmittedAt <= 0L || now - lastEmittedAt >= INTERVAL_MS

    /** 固定格式的诊断行（见类型 KDoc 的样例）。 */
    fun line(
        plan: String,
        hwdecCurrent: String?,
        voConfigured: Boolean?,
        outWidth: Int,
        outHeight: Int,
        fps: Double?,
        decoderDrops: Int?,
        voDrops: Int?,
        cacheSeconds: Double?,
        bufferingState: Int?,
    ): String = PREFIX +
        "plan=" + plan +
        " hwdec-current=" + text(hwdecCurrent) +
        " vo-configured=" + flagText(voConfigured) +
        " vo=" + resolution(outWidth, outHeight) +
        " fps=" + fpsText(fps) +
        " 丢帧=" + countText(decoderDrops) + "/" + countText(voDrops) +
        " 缓存=" + MpvStallAttribution.cacheText(cacheSeconds) +
        " 归因=" + MpvStallAttribution.verdict(cacheSeconds, bufferingState)

    /** `1920x1080`；两个数有一个读不到就写 [DecodeObservability.UNREAD]，不猜分辨率。 */
    fun resolution(width: Int, height: Int): String =
        if (width > 0 && height > 0) width.toString() + "x" + height else DecodeObservability.UNREAD

    private fun text(value: String?): String =
        value?.takeIf { it.isNotBlank() } ?: DecodeObservability.UNREAD

    /** mpv 的布尔属性：`yes`/`no`，读不到写 [DecodeObservability.UNREAD]。 */
    private fun flagText(value: Boolean?): String = when (value) {
        true -> "yes"
        false -> "no"
        null -> DecodeObservability.UNREAD
    }

    /** 与 [DecodeObservability.line] 同一个两位小数口径，两条日志的 fps 可以直接对照。 */
    private fun fpsText(value: Double?): String =
        if (value != null && value.isFinite() && value > 0.0) {
            String.format(java.util.Locale.US, "%.2f", value)
        } else {
            DecodeObservability.UNREAD
        }

    private fun countText(value: Int?): String =
        if (value == null) DecodeObservability.UNREAD else value.coerceAtLeast(0).toString()
}

/**
 * 卡顿归因：**解码/渲染** 还是 **网络/缓存**。
 *
 * 判据（需求给的，只用于日志与诊断页，**不改任何缓存参数**）：
 *  - 缓存时长（`demuxer-cache-state` 里的 cache duration，这里用等价的 `demuxer-cache-time` 一次读）
 *    低于 [LOW_CACHE_SECONDS]；或
 *  - `cache-buffering-state` 低于 [LOW_BUFFERING_STATE]（mpv 用它表示"重缓冲中"，100 = 缓冲区已满）。
 *
 * 单次踩线只说明"这一拍没存货"，所以"**长期**"由 [Tracker] 判：连续 [SUSTAINED_SAMPLES] 次诊断采样都
 * 踩线才写 `mpv 卡顿归因=网络/缓存`。诊断行里的 `归因=` 字段是单拍结论，两者别混用。
 */
internal object MpvStallAttribution {

    /** 网络/缓存吃紧（缓存见底）。 */
    const val NETWORK = "网络/缓存"

    /** 解码或渲染跟不上。 */
    const val DECODE = "解码/渲染"

    /** 缓存时长低于这一秒数就算"没存货"。 */
    const val LOW_CACHE_SECONDS = 1.0

    /** `cache-buffering-state` 低于这个值 = mpv 自己在重缓冲（100 = 满）。 */
    const val LOW_BUFFERING_STATE = 100

    /** "长期"= 连续几次诊断采样（5s 一次 → 10s 以上）都踩线。 */
    const val SUSTAINED_SAMPLES = 2

    /** 这一拍是不是网络/缓存吃紧。读不到（null）按"不是"处理：没有证据就不改归因。 */
    fun networkBound(cacheSeconds: Double?, bufferingState: Int?): Boolean =
        lowCache(cacheSeconds) || lowBuffering(bufferingState)

    fun lowCache(cacheSeconds: Double?): Boolean =
        cacheSeconds != null && cacheSeconds.isFinite() && cacheSeconds < LOW_CACHE_SECONDS

    fun lowBuffering(bufferingState: Int?): Boolean =
        bufferingState != null && bufferingState in 0 until LOW_BUFFERING_STATE

    /** 单拍结论：[NETWORK] / [DECODE]。 */
    fun verdict(cacheSeconds: Double?, bufferingState: Int?): String =
        if (networkBound(cacheSeconds, bufferingState)) NETWORK else DECODE

    /** 需求写死的那一行：`mpv 卡顿归因=网络/缓存`。 */
    fun line(verdict: String): String = "mpv 卡顿归因=" + verdict

    /** 持续归因那一行的括号证据：缓存多少、buffering 多少、连续几次。 */
    fun evidence(cacheSeconds: Double?, bufferingState: Int?, streak: Int): String =
        "（连续 " + streak + " 次诊断采样，缓存=" + cacheText(cacheSeconds) +
            " cache-buffering-state=" + bufferingText(bufferingState) + "）"

    /** `4.2s`；读不到写 [DecodeObservability.UNREAD]。 */
    fun cacheText(seconds: Double?): String =
        if (seconds != null && seconds.isFinite() && seconds >= 0.0) {
            String.format(java.util.Locale.US, "%.1fs", seconds)
        } else {
            DecodeObservability.UNREAD
        }

    /** `cache-buffering-state` 原样（0..100）；读不到写 [DecodeObservability.UNREAD]。 */
    fun bufferingText(state: Int?): String =
        if (state != null && state >= 0) state.toString() else DecodeObservability.UNREAD

    /**
     * "长期"计数器：连续几次踩线才算数。抽出来是为了可单测（真机那条链路挂在原生线程与 mpv 句柄上）。
     *
     * 只在诊断行上被喂（每 5s 一次），所以 [streak] 的单位是"次诊断采样"，不是秒。
     */
    class Tracker(private val requiredSamples: Int = SUSTAINED_SAMPLES) {

        var streak: Int = 0
            private set

        fun reset() {
            streak = 0
        }

        /** @return true = 连续 [requiredSamples] 次都是网络/缓存吃紧，够"长期"了。 */
        fun observe(cacheSeconds: Double?, bufferingState: Int?): Boolean {
            if (networkBound(cacheSeconds, bufferingState)) streak++ else streak = 0
            return streak >= requiredSamples
        }
    }
}
/**
 * 高码率（>= 20Mbps）的 mpv **稳态**参数：起播窗口一个数都不动，只把"播放中"的缓存窗口放大。
 *
 * 为什么只动稳态：起播窗口那三个数（cache-secs=5 / readahead=8 / probesize=1.5M）是同一台真机
 * 两次对照量出来的（v13 4707ms vs v14 6404ms），往小改更慢是实测结论；往大改没有数据，而且起播要的是
 * "快出第一帧"而不是"先囤 20 秒"。所以首帧之后才换到这里这套更大的窗口：
 *  - cache-secs 15s -> 20s、demuxer-max-bytes 48MiB -> 96MiB、demuxer-readahead-secs 4 -> 8：
 *    4K 40Mbps 下 48MiB 只有约 9.6 秒存货，一次 WiFi 抖动就见底；
 *  - 软件档再补 vd-lavc-fast=yes + vd-lavc-skiploopfilter=all：既然已经在软解且跑不满帧率，
 *    环滤波再省一层算力换帧率（这两项只在软解档有意义，硬解档一个字都不写）。
 *
 * 96MiB 是刻意选的：它等于起播窗口已经在用的那个值（同一个进程里已经证明可承受），而 128MiB 会让
 * 32 位进程（armeabi-v7a）+ libass 的组合更接近 OOM。
 */
internal object MpvHighBitrate {

    /** 与 ExoPlayer 那一档同一个门槛（需求写的 20Mbps）。 */
    const val HIGH_BITRATE_BPS = 20_000_000L

    /** 稳态窗口（高码率档）：见类型 KDoc 的取值理由。 */
    const val STEADY_CACHE_SECS = "20"
    const val STEADY_DEMUXER_MAX_BYTES = "100663296"
    const val STEADY_DEMUXER_MAX_BACK_BYTES = "33554432"
    const val STEADY_READAHEAD_SECS = "8"

    /** 软件档补的两项。 */
    const val VD_LAVC_FAST = "yes"
    const val VD_LAVC_SKIPLOOPFILTER = "all"

    fun applies(bitrateBitsPerSecond: Long): Boolean = bitrateBitsPerSecond >= HIGH_BITRATE_BPS

    /** 高码率时首帧之后要写的缓存窗口（顺序即写入顺序）。 */
    fun steadyOptions(): List<Pair<String, String>> = listOf(
        "demuxer-max-bytes" to STEADY_DEMUXER_MAX_BYTES,
        "demuxer-max-back-bytes" to STEADY_DEMUXER_MAX_BACK_BYTES,
        "demuxer-readahead-secs" to STEADY_READAHEAD_SECS,
        "cache-secs" to STEADY_CACHE_SECS,
    )

    /** 高码率 + 软件档补的解码侧取舍（硬解档不写）。 */
    fun softwareOptions(): List<Pair<String, String>> = listOf(
        "vd-lavc-fast" to VD_LAVC_FAST,
        "vd-lavc-skiploopfilter" to VD_LAVC_SKIPLOOPFILTER,
    )

    /** 稳态缓冲那一行的后缀：日志里能直接看出这次用的是哪一档。 */
    fun tierText(highBitrate: Boolean): String = if (highBitrate) "码率档=高码率" else "码率档=标准"
}

/**
 * mpv 一侧的稳态卡顿样本（[MpvPlayer] 每 5 秒发布一次，上层拼"播放卡顿"那一行）。
 *
 * 两个计数器与一个推算值是 mpv 能给出的全部：frame-drop-count（VO 丢帧）、
 * decoder-frame-drop-count（解码器丢帧）、estimated-frame-number（当前位置推算的帧号）。
 * mpv **没有**"已解码帧数"与"音频欠载次数"这两个计数器，所以那两项在上层落成"未知"，
 * 不是采集漏了。
 */
internal data class MpvStallStats(
    val voDrops: Int? = null,
    val decoderDrops: Int? = null,
    /** estimated-frame-number：按播放位置推算的帧号（mpv 没有真正的解码帧计数器）。 */
    val decodedFrames: Int? = null,
    val cacheSeconds: Double? = null,
    val bufferingState: Int? = null,
) {

    /** 丢帧合计；两个都读不到才是 null（一个读到、另一个读不到时只算读到的那一个）。 */
    fun droppedTotal(): Int? {
        val vo = voDrops
        val dec = decoderDrops
        if (vo == null && dec == null) return null
        return (vo ?: 0).coerceAtLeast(0) + (dec ?: 0).coerceAtLeast(0)
    }

    /** 丢帧率（%）—— 与 ExoPlayer 那一侧同一个公式。 */
    fun dropRatePercent(): Double? = StallTelemetry.dropRatePercent(droppedTotal(), decodedFrames)
}
