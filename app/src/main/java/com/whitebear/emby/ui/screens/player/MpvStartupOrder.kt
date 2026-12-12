package com.whitebear.emby.ui.screens.player

import java.util.Locale

/**
 * 起播顺序的判据：**init 必须等 Surface**。
 *
 * libmpv 的 `wid` 是一个 *选项*（`mpv_set_option("wid", …)`），init 之后就写不进去了。所以只要 init
 * 跑在一个还没有 wid 的句柄上，音频设备照样打开（用户"有声音"），而 VO 永远等不到输出窗口
 * （`vo-configured=false`、`video-out-params=0x0`、`vid=no`）—— 这就是"有声音、没画面、加载圈不
 * 结束"的全部机制。参考的三个同类客户端（AfuseKt/ChaiChaiEmby 的 MPVLib 链、BaoMiHua 的 VLC）
 * 都把"视频输出先就位"当成起播的前置条件，拿不到就等，而不是"先 init 再补一个 wid"。
 *
 * 抽成纯函数是为了可测：[MpvPlayer] 那条链路挂在真实句柄和 Handler 上，进不了单测，而"这一次能不
 * 能 init"恰恰是最容易改错的一处（顺序一错，日志全绿、用户看到的却是黑屏）。
 */
internal object MpvInitOrder {

    const val SURFACE_READY = "已就绪"
    const val SURFACE_MISSING = "未就绪"

    /** 画面出口的两种来源：TextureView（帧进窗口合成）与 SurfaceView（独立图层）。 */
    const val MODE_TEXTURE = "texture"
    const val MODE_SURFACE = "surface"

    /**
     * init 之前读 `keepaspect` 读不回来（属性要等 init 才建出来），此时报的就是 create 阶段写进去的
     * 那个选项值 —— 一行日志要么是读回值、要么是选项值，不留空。
     */
    const val KEEPASPECT_OPTION = "yes(选项)"

    fun surfaceText(surfaceReady: Boolean): String = if (surfaceReady) SURFACE_READY else SURFACE_MISSING

    fun modeText(texture: Boolean): String = if (texture) MODE_TEXTURE else MODE_SURFACE

    fun sizeText(width: Int, height: Int): String =
        width.coerceAtLeast(0).toString() + "x" + height.coerceAtLeast(0)

    /** `android-surface-size` 的来源：view = 真的量到了窗口，fallback = 退回屏幕尺寸（view 还没量出来）。 */
    const val SIZE_SOURCE_VIEW = "view"
    const val SIZE_SOURCE_FALLBACK = "fallback"

    fun sizeSourceText(fromView: Boolean): String = if (fromView) SIZE_SOURCE_VIEW else SIZE_SOURCE_FALLBACK

    /**
     * attach **与** init 的共同前置条件：Surface 存在，且宽高都 > 0。
     *
     * 只判"Surface 非空"是不够的：回调可能在尺寸还是 0 的时候就到，这时建出来的 VO 是
     * `android-surface-size=0x0` —— 音频设备照样打开（用户"有声音"），画面尺寸是 0（"没画面"），
     * 而且这个选项在 init 之后改不动，后面的 updateSurfaceSize 只是尽力而为。
     */
    fun mayAttach(surfacePresent: Boolean, width: Int, height: Int): Boolean =
        surfacePresent && width > 0 && height > 0

    /** init 的唯一前置条件。false = 这个句柄还不该 init（没有 wid / 窗口是 0 尺寸，init 就是"有声无画"）。 */
    fun mayInit(surfaceReady: Boolean, width: Int, height: Int): Boolean =
        mayAttach(surfaceReady, width, height)

    /**
     * 每次 init 之前一行：回答"init 的那一刻画面出口在不在、窗口多大、是哪一种 Surface、几何选项是
     * 什么、用哪个 vo"。顺序出问题时，这一行就是判据本身。
     */
    fun line(
        surfaceReady: Boolean,
        width: Int,
        height: Int,
        texture: Boolean,
        keepaspect: String?,
        vo: String,
        sizeFromView: Boolean,
    ): String {
        val aspect = keepaspect?.takeIf { it.isNotBlank() } ?: KEEPASPECT_OPTION
        return "mpv 初始化顺序：surface=" + surfaceText(surfaceReady) +
            " size=" + sizeText(width, height) + "(来源=" + sizeSourceText(sizeFromView) + ")" +
            " mode=" + modeText(texture) +
            " keepaspect=" + aspect +
            " vo=" + vo
    }
}

/**
 * 起播等待 Surface 的预算与超时动作。
 *
 * 为什么需要超时：Surface 是异步回调来的，正常情况下几十毫秒就到，但如果它一直不来，"等 Surface"
 * 这个正确的顺序就变成了"永远不起播"——用户看到的就是加载圈不动。所以等 `TIMEOUT_MS` 之后必须
 * **放弃这个句柄**（而不是 init 一个没有 wid 的内核），走既有回退通道。
 */
internal object SurfaceWaitPolicy {

    const val TIMEOUT_MS = 1_500L

    /** 还有下一个 VO 方案，且 Surface 已经在（换 plan 需要它才能重建内核）。 */
    const val ACTION_NEXT_PLAN = "切下一个 VO 方案"

    /** 没有 Surface 可绑定（或 plan 用尽）：只能交给上层静默回退 ExoPlayer。 */
    const val ACTION_FALLBACK = "静默回退 ExoPlayer"

    fun action(plansLeft: Boolean, surfaceReady: Boolean): String =
        if (plansLeft && surfaceReady) ACTION_NEXT_PLAN else ACTION_FALLBACK

    fun timeoutLine(elapsedMs: Long, action: String): String =
        "起播等待 surface 超时=" + elapsedMs.coerceAtLeast(0L) + "ms，动作=" + action

    /** init 之后才拿到的 Surface：mpv 不接受运行期改写 wid，只能重建内核（位置一起带过去）。 */
    fun lateSurfaceLine(positionMs: Long): String =
        "surface 晚到，重建内核：位置=" + positionMs.coerceAtLeast(0L) + "ms"

    /**
     * 每次 attach 一行：证明"交给 mpv 的到底是多大的窗口"。
     *
     * 下一轮只要看到 `size=0x0 valid=true`，就说明 VO 是拿 0 尺寸建的 —— 那一行本身就是结论，
     * 不用再猜。
     */
    fun attachLine(width: Int, height: Int, valid: Boolean): String =
        "attachSurface：size=" + MpvInitOrder.sizeText(width, height) + " valid=" + valid

    /** 尺寸还在 0：不 attach、不 init，进既有等待（超时就是既有升 plan/回退）。 */
    fun sizeWaitLine(width: Int, height: Int): String =
        "等待 surface 尺寸：当前=" + MpvInitOrder.sizeText(width, height)

    /** 尺寸变了才打一行（每次调用都打会刷屏），来源固定是量出来的 view。 */
    fun sizeChangeLine(oldWidth: Int, oldHeight: Int, newWidth: Int, newHeight: Int, source: String): String =
        "surface 尺寸变更：old=" + MpvInitOrder.sizeText(oldWidth, oldHeight) +
            " new=" + MpvInitOrder.sizeText(newWidth, newHeight) +
            " 来源=" + source
}

/**
 * [MpvPlayer.attachSurface] 的三种结果。
 *
 * 布尔值不够用：`false` 现在同时可能是"绑不上"（该回退 ExoPlayer）和"窗口还是 0 尺寸"（该继续等，
 * 等到了再用同一个 Surface 重试）。混在一起就会把"差一个尺寸回调"误判成"这台设备出不了画面"。
 */
internal enum class SurfaceAttachResult {

    /** 已绑定（必要时含 init），本次起播继续。 */
    BOUND,

    /** Surface 在，但宽高还有 0：不 attach、不 init，等尺寸回调后用同一个 Surface 重试。 */
    WAITING_SIZE,

    /** Surface has not become valid yet; retain it and wait for the next lifecycle callback. */
    WAITING_SURFACE,

    /** 真的绑不上（无效 Surface / 句柄建不出来 / init 失败）：走既有回退。 */
    FAILED,
}

/**
 * "有声无画"的判据：**音频在走** 与 **没有画面** 必须同时成立，再加 3 个连续采样与
 * `time-pos` 前进 > 1s 两道门槛。
 *
 * 只按"没画面"判会把正常的起播空窗（audio 设备先开、第一帧晚到 0.5s）误判成故障，进而把本来能出
 * 画面的 plan 判死、把用户永远推到 ExoPlayer —— 这比黑屏更难查。所以这里的每一次成立都必须有
 * "音频确实在走"的证据：`audio-out-params` 已就绪或 `ao` 已有输出，**并且**播放时钟真的前进了。
 */
internal object AudioNoVideoPolicy {

    /** 连续多少个采样同时满足"音频在走 + 无画面"才动 plan。 */
    const val REQUIRED_SAMPLES = 3

    /** `time-pos` 至少前进这么多秒：0.5s 的空窗是正常起播，1s 之后时钟还在走才叫"音频在走"。 */
    const val MIN_PROGRESS_SECONDS = 1.0

    /** 没有下一个 plan 可换时，日志里 `plan=` 的取值（下一步就是既有的静默回退）。 */
    const val NEXT_PLAN_NONE = "无（回退 ExoPlayer）"

    /** 播放时钟相对探测起点的前进量；读不到就是 0，绝不当成"在走"。 */
    fun progressSeconds(timePosSeconds: Double?, startSeconds: Double?): Double {
        if (timePosSeconds == null || startSeconds == null) return 0.0
        if (!timePosSeconds.isFinite() || !startSeconds.isFinite()) return 0.0
        return (timePosSeconds - startSeconds).coerceAtLeast(0.0)
    }

    /** 画面成立：VO 已配置、输出尺寸非 0、视频轨被选中（与探测命中判据同一套）。 */
    fun picturePresent(voConfigured: Boolean, outWidth: Int, outHeight: Int, vidSelected: Boolean): Boolean =
        voConfigured && outWidth > 0 && outHeight > 0 && vidSelected

    /** 音频在走：输出参数/AO 有输出，**并且**播放时钟前进超过 [MIN_PROGRESS_SECONDS]。 */
    fun audioFlowing(audioOutParams: Boolean, aoActive: Boolean, progressSeconds: Double): Boolean =
        (audioOutParams || aoActive) && progressSeconds > MIN_PROGRESS_SECONDS

    /** 连续计数：只有"音频在走且无画面"才累加，其它任何情况归零（画面出来了、或音频没在走）。 */
    fun streakAfter(current: Int, audioFlowing: Boolean, picturePresent: Boolean): Int =
        if (audioFlowing && !picturePresent) current.coerceAtLeast(0) + 1 else 0

    fun verdict(streak: Int): Boolean = streak >= REQUIRED_SAMPLES

    /**
     * 固定格式：`有声无画判定：time-pos=… vo-configured=… video-out-params=… vid=… → 换 plan（plan=…）`。
     * 一行同时给出"音频确实在走（time-pos）""VO 没配置""输出尺寸为 0""没有选中视频轨"和下一步去哪。
     */
    fun line(
        timePosSeconds: Double?,
        voConfigured: Boolean?,
        outWidth: Int,
        outHeight: Int,
        vid: String?,
        nextPlan: String?,
    ): String {
        val position = if (timePosSeconds != null && timePosSeconds.isFinite()) {
            String.format(Locale.US, "%.3f", timePosSeconds)
        } else {
            "null"
        }
        val vidText = vid?.takeIf { it.isNotBlank() } ?: "null"
        return "有声无画判定：time-pos=" + position +
            " vo-configured=" + (voConfigured?.toString() ?: "null") +
            " video-out-params=" + outWidth.coerceAtLeast(0) + "x" + outHeight.coerceAtLeast(0) +
            " vid=" + vidText +
            " → 换 plan（plan=" + (nextPlan?.takeIf { it.isNotBlank() } ?: NEXT_PLAN_NONE) + "）"
    }
}

/**
 * 机制 B：**音频已经在走、画面还没到** 时先把加载层收掉。
 *
 * 用户看到的是"卡在加载界面十几秒"，而播放其实已经开始——加载层挡住的正是那块还没出画面的黑底。
 * 判据用播放时钟：time-pos 相对起播位置前进超过 [MIN_PROGRESS_SECONDS]，说明音频真的在走
 * （0.8s 之内是正常起播空窗，这时收掉加载层会闪一下）。
 *
 * 两条边界必须守住：画面已经成立（vo-configured + 输出尺寸 > 0）时不需要这层兜底，按正常就绪走；
 * 失败提示优先——error / stalled 期间绝不收加载层，否则"加载失败：…"和那个转圈就永远不出现。
 *
 * 它只隐藏加载层，不改 loading 本身：就绪判据仍然是画面，失败路径仍然能显示加载圈。
 */
internal object AudioFirstPolicy {

    const val MIN_PROGRESS_SECONDS = 0.8

    fun progressSeconds(timePosSeconds: Double?, startSeconds: Double?): Double =
        AudioNoVideoPolicy.progressSeconds(timePosSeconds, startSeconds)

    fun hideLoading(progressSeconds: Double, picturePresent: Boolean, failureVisible: Boolean): Boolean {
        if (failureVisible || picturePresent) return false
        if (!progressSeconds.isFinite()) return false
        return progressSeconds > MIN_PROGRESS_SECONDS
    }

    /** 固定格式：音频先起、画面未就绪 → 隐藏加载层（time-pos=…）。 */
    fun line(timePosSeconds: Double?): String {
        val position = if (timePosSeconds != null && timePosSeconds.isFinite()) {
            String.format(Locale.US, "%.3f", timePosSeconds)
        } else {
            "null"
        }
        return "音频先起、画面未就绪 → 隐藏加载层（time-pos=" + position + "）"
    }
}

/**
 * 探测采样里那一行 **VO 初始化状态**：只放 mpv 的**读回值**，不放我们写进去的选项。
 *
 * 真机机制：`vo/gpu/opengl: Initializing GPU context 'android'` + `EGL_VERSION=1.5` 之后就没有下文，
 * 而日志配额恰好在这里截断 —— 于是"EGL 之后到底有没有建出 GL context、有没有真正输出"这个唯一待定
 * 的问题没有任何证据。所以每次（降噪后的）采样都把这几项一起打出来：读回值自然回答"VO 自己认为
 * 它配置好了没有"。
 *
 * 读回失败与读回为空必须分开报（[UNREAD]/[EMPTY]）：前者是这个构建没有这个属性，后者是设了没生效，
 * 两者的下一步完全不同。
 */
internal object VoProbeState {

    const val UNREAD = "读回失败"
    const val EMPTY = "空"

    fun valueOrUnread(value: String?): String = when {
        value == null -> UNREAD
        value.isBlank() -> EMPTY
        else -> value
    }

    /**
     * 固定格式：
     * `vo-configured=… vo=… gpu-context=… gpu-api=… hwdec=… hwdec-current=… video-out-params=WxH vid=…`
     *
     * `vo-configured` 是"VO 真的建立了输出"的唯一直接证据；`hwdec-current` 回答"硬件解码到底用上了
     * 没有"（`hwdec=auto-safe` 被静默降级成软解时只有它能看出来）；`video-out-params` 是 0x0 就说
     * 明帧一张都没送到 Surface。
     */
    fun fields(
        voConfigured: Boolean?,
        vo: String?,
        gpuContext: String?,
        gpuApi: String?,
        hwdec: String?,
        hwdecCurrent: String?,
        outWidth: Int,
        outHeight: Int,
        vid: String?,
    ): String = "vo-configured=" + (voConfigured?.toString() ?: "null") +
        " vo=" + valueOrUnread(vo) +
        " gpu-context=" + valueOrUnread(gpuContext) +
        " gpu-api=" + valueOrUnread(gpuApi) +
        " hwdec=" + valueOrUnread(hwdec) +
        " hwdec-current=" + valueOrUnread(hwdecCurrent) +
        " video-out-params=" + outWidth.coerceAtLeast(0) + "x" + outHeight.coerceAtLeast(0) +
        " vid=" + (vid?.takeIf { it.isNotBlank() } ?: "null")
}

/** [MpvPlayer.videoOutputFailure] 的取值：这一次 `onVideoOutputFailed` 到底是哪一种失败。 */
internal enum class VideoOutputFailure {

    /** 还没有失败过（或这一代已经重新开始）。 */
    NONE,

    /**
     * 全程没有 Surface：等 Surface 超时。这不是"这台设备出不了画面"的证据，所以上层不记
     * `mpvVideoSupported=false`，只这一次静默换 ExoPlayer。
     */
    NO_SURFACE,

    /** Surface 在，但 plan 试完都没出画面：这才是画面能力的结论。 */
    NO_PICTURE,
}
