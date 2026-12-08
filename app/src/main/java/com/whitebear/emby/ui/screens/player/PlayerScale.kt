package com.whitebear.emby.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.whitebear.emby.ui.theme.LocalUiScale
import com.whitebear.emby.ui.theme.UiScale

/**
 * 播放页自己的尺寸倍率：在全站屏宽倍率 [UiScale.ratioFor] 之上再封一个顶 —— 只作用于播放页。
 *
 * 为什么播放页要单独封顶：全站倍率是按"占屏百分比不变"设计的（1080p = 1.0，4K = 2.0），
 * 对首页海报墙、详情页那一类躺在大片留白里的内容成立；播放页不一样，控制条/面板是**压在画面上**的
 * 叠加层，10 尺观看时它已经在 1080p 校准到"够看清且不挡画面"，4K 再翻一倍就成了喧宾夺主
 * （用户实测："4K 上控制条、按钮、文字、面板都过大"）。所以这里把播放页的倍率收进
 * [MaxRatio]：4K 上控件比 1080p 大约一半，而不是整整两倍。
 *
 * 1080p 必须**逐像素不变**：960dp 宽的屏幕上 [UiScale.ratioFor] 恰好 1.0，封顶对 1.0 是恒等
 * （1.0 不大于 [MaxRatio]），于是 [playerScale] 原样返回 1.0，[PlayerScaleScope] 也因此不换
 * LocalDensity、所有 uiDp(设计值) 仍然等于设计值。
 *
 * 不改任何全局东西：首页/详情页/设置页继续吃 [UiScale]，[UiScale.ratioFor] 一行没动。
 */
object PlayerScale {

    /**
     * 播放页倍率上限：4K（逻辑宽 1920dp，全局倍率 2.0）落在 1.5，控件只涨 50%。
     *
     * 当前取值 = **1.0：播放页完全不吃屏宽倍率**（用户实测 1.5 仍觉偏大，要求 4K 与 1080p 的控件尺寸一致）。
 * 于是 4K 上控制条 / 面板 / 字号与 1080p 逐像素相同；画面内容（字幕）仍按 [overlayRatio] 跟画幅放大。
 *
 * 历史取值依据（1.5 当时的口径，保留备查）：
     *  - 顶栏高 = 图标按钮 44dp + 上下内边距 20dp × 2 = 84dp；封顶后 4K 上是 126dp
     *    （不封顶是 168dp）。84dp 在 540dp 高的 1080p 上占 15.6%，126dp 在 1080dp 高的 4K 上
     *    占 11.7% —— 比 1080p 略大一号又不压画面，正落在需求要的 40%~60% 区间里。
     *  - 底栏高约等于 上下内边距 26dp × 2 + 进度条 6dp + 间距 12dp + 一行小字 ≈ 89dp，同样只涨 50%；
     *    底栏 26dp → 39dp 的边距在 4K 电视的 overscan（约 3% 屏高 ≈ 32dp）之内，字幕和进度条
     *    不会被裁掉。
     *  - 最宽的定宽控件是居中选项面板 640dp：1.5 后 960dp，只占 1920dp 逻辑宽的一半，不会溢出；
     *    顶栏一排固定元素（4 个 44dp 按钮 + 108dp 速率胶囊 + 间距）在 4K 上约 474dp，
     *    只占屏宽的四分之一，标题仍有富余。
     *
     * 1.4 会显得"没缩小多少"（面板与小字的变化肉眼难辨），1.6 又接近"还是太大"，
     * 1.5 是这段区间里两端都不擦边的值，也是 40%~60% 的中间点。
     */
    const val MaxRatio = 1.0f

    /**
     * 全站倍率 → 播放页倍率。纯函数，无副作用，便于钉住 1.0 / 1.5 / 2.0 / 3.0 各档契约。
     *
     * 非法输入（NaN / Infinity / 0 / 负数）一律按 [UiScale.MinScale] 处理：宁可保持 1080p 的
     * 校准尺寸，也不要算出 0dp 的控制条让它整条消失。
     */
    fun playerScale(ratio: Float): Float = when {
        !ratio.isFinite() || ratio <= UiScale.MinScale -> UiScale.MinScale
        else -> ratio.coerceAtMost(MaxRatio)
    }

    /**
     * 画面内容（字幕）的倍率：**跟画幅走，不吃 [MaxRatio] 封顶**。
     *
     * 字幕不是控制条上的控件，它是画进画面的文字：4K 上一帧画面是 1080p 的四倍像素，字幕必须按
     * 全局倍率（2.0）放大才维持"占画幅高度百分比与 1080p 相同"；封到 1.5 会让 4K 字幕比 1080p
     * 反而小 25%，10 尺观看立刻变吃力。libass 与 Media3 两条字幕路径都从这里取倍率，
     * 于是"播放页有没有直接读 ratioFor"这件事只剩这一个出口。
     */
    fun overlayRatio(widthDp: Int, heightDp: Int): Float =
        UiScale.ratioFor(UiScale.stableWidthDp(widthDp, heightDp).toFloat())

    /** 画面内容的 sp（同上，不吃封顶）：1080p 原样 26sp，4K 52sp。 */
    fun overlaySp(designSp: Float, widthDp: Int, heightDp: Int): Float =
        UiScale.scaledSp(designSp, UiScale.stableWidthDp(widthDp, heightDp).toFloat())
}

/**
 * 给播放页整页套上 [PlayerScale]：**唯一**的生效点。
 *
 * 做两件事，都只影响这棵子树：
 *  - [LocalUiScale] 换成封顶倍率 —— uiDp(设计值) 以及所有读它的共享组件（顶栏圆按钮、焦点环、
 *    面板内边距……）从此按播放页倍率换算；
 *  - [LocalDensity] 的 fontScale 按同一比例改掉 —— WbType 的 sp 也一起收进播放页倍率，
 *    否则"dp 缩了、字号还翻倍"就是一半缩放一半不缩放。
 *
 * 1080p 上 [PlayerScale.playerScale] 恒等于传入的 1.0，这里原样复用当前的 [Density] 实例
 * （不新建、不改 fontScale），所以那一档与改动前逐像素一致。
 */
@Composable
internal fun PlayerScaleScope(content: @Composable () -> Unit) {
    val globalRatio = LocalUiScale.current
    val playerRatio = PlayerScale.playerScale(globalRatio)
    // 真机核对用：一行说清全站倍率、播放页倍率、字号倍率各是多少（只在倍率变化时打一次）。
    androidx.compose.runtime.LaunchedEffect(globalRatio, playerRatio) {
        android.util.Log.d(
            "Player",
            "播放页缩放：全站倍率=" + globalRatio + " 播放页倍率=" + playerRatio +
                " 字号倍率=" + (playerRatio / globalRatio),
        )
    }
    val density = LocalDensity.current
    // 字号：全局 fontScale 已经含了"系统字号 × 全站倍率 × 用户档位"，这里只把其中全站倍率那一段
    // 换成播放页倍率（player/global），用户的字号档位与系统设置都保留。
    val playerDensity =
        if (playerRatio == globalRatio) {
            density
        } else {
            Density(
                density = density.density,
                fontScale = density.fontScale * (playerRatio / globalRatio),
            )
        }
    CompositionLocalProvider(
        LocalUiScale provides playerRatio,
        LocalDensity provides playerDensity,
        content = content,
    )
}
