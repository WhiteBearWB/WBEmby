package com.whitebear.emby.ui.screens.player

/**
 * 播放页控制条 / 中央图标的**数值契约**：全是纯数据与纯函数，JVM 单测直接钉住。
 *
 * 放在这里而不是散在 [PlayerControls] 里的理由和详情页的暗角参数一样：这些都是"用户量得出来的
 * 那几个数"（4dp 细条、30% 缓冲、200ms 一起淡出），一旦有人顺手改一个，单测要先红。
 */

/**
 * 细进度条高度：4dp（1080p 校准值，4K 上按播放页倍率放大）。
 *
 * 从 6dp 收到 4dp 是这一轮"更细、不加拇指"的唯一手段：轨道本身没有描边、没有圆点，
 * 分段就是三条同几何的纯色条。
 */
internal const val PROGRESS_BAR_HEIGHT_DP = 4f

/** 轨道（未缓冲段）：白 18%，焦点态 28%。焦点靠提亮轨道表达，不画框。 */
internal const val PROGRESS_TRACK_ALPHA = 0.18f
internal const val PROGRESS_TRACK_ALPHA_FOCUSED = 0.28f

/** 已缓冲段：白 **30%**（细条上再亮就分不清"缓冲"和"已播"）。 */
internal const val PROGRESS_BUFFERED_ALPHA = 0.30f

/** 播放段：白 **100%**。 */
internal const val PROGRESS_PLAYED_ALPHA = 1f

/**
 * 中央「播放 / 暂停」大图标的淡出时长（毫秒）：**和上 / 下控制条同时消失**，所以写 200ms，
 * 比控制条自己的面板过渡（WbMotion.panelMillis = 420ms）短一截——图标是"内容"，
 * 控制条是"家具"，收得比家具快一点才不会觉得它拖在最后一位。
 */
internal const val CHROME_GLYPH_FADE_MS = 200

/** 中央图标直径：1080p 上 64dp（10 尺观看下"一眼就知道现在是停着的"）。 */
internal const val CHROME_GLYPH_SIZE_DP = 64f

/** 中央图标的不透明度：90%，压住底下的亮画面又不至于变成一块实心白。 */
internal const val CHROME_GLYPH_ALPHA = 0.90f

/** 图标背后那圈圆盘：黑 28%，让白色图案在任何画面上都读得清。 */
internal const val CHROME_GLYPH_DISC_ALPHA = 0.28f

/**
 * 暂停时那层模糊画面的暗压：[fraction] 是半径比例（0 = 中心，1 = 最外沿），[alpha] 是该处的暗度。
 *
 * 和详情页的暗角同一套形状（径向、中心透气、外沿收暗），只是数值更轻：画面外侧本来就只有
 * 上下两条黑边，压太狠会和纯黑没区别。
 */
internal data class AmbienceStop(val fraction: Float, val alpha: Float)

/** 暂停暗角的三档参数（纯数据，单测钉住"单调递增且不至于全黑"）。 */
internal fun pauseAmbienceStops(): List<AmbienceStop> = listOf(
    AmbienceStop(0.00f, 0.20f),
    AmbienceStop(0.55f, 0.42f),
    AmbienceStop(1.00f, 0.72f),
)

/** 暂停暗角的半径（相对短边）：> 1 才不会有可见的圆边。 */
internal const val PAUSE_AMBIENCE_RADIUS_FRACTION = 1.05f

/** 暂停模糊画面的整体不透明度：留 6% 给底下纯黑，避免整层是一片死白的"雾"。 */
internal const val PAUSE_AMBIENCE_ALPHA = 0.94f

/**
 * 进度条两段的比例（[PlayerProgressBar] 与单测共用的唯一实现）。
 *
 * 三条契约：两段都夹在 [0,1]；缓冲段**永远不短于**播放段（服务器回读顺序错乱时也不会出现
 * "已播的比已缓冲的还长"这种前后矛盾的画面）；片长未知时调用方给 0，这里就返回全 0。
 */
internal data class ProgressSegments(val played: Float, val buffered: Float)

internal fun progressSegments(playedFraction: Float, bufferedFraction: Float): ProgressSegments {
    val played = playedFraction.coerceIn(0f, 1f)
    val buffered = bufferedFraction.coerceIn(0f, 1f).coerceAtLeast(played)
    return ProgressSegments(played = played, buffered = buffered)
}

/**
 * 中央图标出不出现：控制条可见 + 没有模态层 + 中间没有在用加载圈（[busy]）。
 *
 * 拆成纯函数是因为"控制条隐藏时图标要一起淡出"这条要求只能靠一个判据保证——
 * 两处各写一遍"控制条可见且没有模态"迟早会出现"图标还在、控制条没了"。
 * [busy] 单独一档：起播 / 拖动后重新缓冲时画面正中是加载圈，大图标压上去就是两个图案叠在一起。
 */
internal fun chromeGlyphVisible(controlsVisible: Boolean, modalOpen: Boolean, busy: Boolean): Boolean =
    controlsVisible && !modalOpen && !busy

/**
 * 暂停模糊画面出不出现：**播放中一律纯黑**（[playing] = true → false），加载中也不铺
 * （那段时间屏幕上已经有起播背景层，两层半透明图叠在一起会闪）。
 */
internal fun pauseAmbienceVisible(playing: Boolean, loading: Boolean): Boolean = !playing && !loading
