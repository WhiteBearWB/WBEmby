package com.whitebear.emby.ui.screens.home

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.whitebear.emby.ui.components.verticalRevealDelta

/**
 * 首页纵向滚动容器的 bring-into-view 规范：焦点项的**顶边钉在视口 30%** 处（ChaiChai 的做法，
 * du.java:23-30），而且**整段位移只由这里的 spring 演一次**。
 *
 * 为什么是"替换规范"而不是"事后补滚"：焦点系统的 bring-into-view 只有一条滚动通道，谁最后动
 * 谁说了算。旧实现是"让系统先按默认规范挪一小段（刚好露出）→ 等 isScrollInProgress 结束 →
 * 再按当前真实位置补一次 30% 落点"，用户看到的就是先挪一小段、停一下、再补一段（两段式顿挫）。
 * 把规范本身换掉之后，系统那一次询问拿到的就是 30% 落点，位移只有一条动画。
 *
 * 规范只在**焦点项没有被完整看见**时才会被问（ContentInViewNode 的 bringChildIntoView 在项已
 * 完整可见时直接返回），所以：
 *  - 行内左右换卡（换卡不改变纵向位置、卡片本来就在视口里）不会触发纵向滚动；
 *  - 首行 / 末行够不到时，位移由滚动容器自己的可滚范围夹取；
 *  - 首次落焦不额外滚动由 [isArmed] 保证（见下）。
 *
 * [isArmed] = "这一段落焦已经过了第一次"：本次落地的第一次落焦只登记、不参与 30% 对齐
 * （静置位置仍是初始滚动量决定的基线），那一问原样交回系统默认行为（刚好露出）；
 * 从第二次换行起才由本规范一段滚到位。
 *
 * 落点数学不在这里：直接复用 [homeRowLeadScrollDistance]（与纯函数 [homeRowLeadDelta] 同一份）。
 */
@OptIn(ExperimentalFoundationApi::class)
internal class HomeRowLeadBringIntoViewSpec(
    private val isArmed: () -> Boolean,
    private val isAnimated: () -> Boolean = { true },
    private val onLead: (distancePx: Float) -> Unit = {},
    private val leadFraction: Float = HOME_ROW_LEAD_FRACTION,
) : BringIntoViewSpec {

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // 未武装（本次落地的第一次落焦）= 系统默认行为：只做到"刚好露出"，已完整可见时是 0，
        // 一个像素的 30% 对齐都不做。用仓库里已有的纯函数（[verticalRevealDelta]）而不是
        // 复制一份默认规范：口径与详情页纵向贴合完全一致，也有单测钉着。
        if (!isArmed()) return verticalRevealDelta(offset, size, 0f, containerSize)
        val distance = homeRowLeadScrollDistance(
            offset = offset,
            size = size,
            containerSize = containerSize,
            leadFraction = leadFraction,
        )
        if (distance != 0f) onLead(distance)
        return distance
    }

    /**
     * 一段到位：阻尼 1（不过冲）+ 刚度 200，与 ChaiChai 的 spring(1, 200) 同参。
     *
     * 设置里关掉动画（[com.whitebear.emby.ui.theme.LocalUiAnimations] = false）时用 0ms 曲线：
     * 与横向行同一份判据——关掉动画就一次到位，一像素都不插值。
     */
    override val scrollAnimationSpec: AnimationSpec<Float>
        get() = if (isAnimated()) HomeLeadSpring else TweenInstant
}

/** 阻尼比 1 = 临界阻尼，不会冲过头再弹回来；刚度 200 是 ChaiChai 实测那一档。 */
private val HomeLeadSpring: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 200f)

/** 动画关掉时的那一段：0ms 曲线（Compose 的动画语义里这就是"直接给出终值"）。 */
private val TweenInstant: AnimationSpec<Float> = tween(durationMillis = 0)

/**
 * 给首页纵向滚动层提供 [HomeRowLeadBringIntoViewSpec]——**只包 verticalScroll 那一层**。
 *
 * [LocalBringIntoViewSpec] 只影响包在它里面的滚动容器自己的 bring-into-view：行内的 LazyRow
 * 各自有横向规范（com.whitebear.emby.ui.components.ProvideSpringRowScroll），不会被这里覆盖。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ProvideHomeRowLeadSpec(
    isArmed: () -> Boolean,
    isAnimated: () -> Boolean,
    onLead: (distancePx: Float) -> Unit,
    content: @Composable () -> Unit,
) {
    // 开关与回调都可能随重组变化（返回首页后重新武装 / 设置里改动画）：按最新值读，实例不重建。
    val armed = rememberUpdatedState(isArmed)
    val animated = rememberUpdatedState(isAnimated)
    val lead = rememberUpdatedState(onLead)
    val spec = remember {
        HomeRowLeadBringIntoViewSpec(
            isArmed = { armed.value() },
            isAnimated = { animated.value() },
            onLead = { lead.value(it) },
        )
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        content()
    }
}
