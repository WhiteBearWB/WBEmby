package com.whitebear.emby.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 焦点框（全站唯一的那一圈玻璃边）的数值契约与运动律。
 *
 * 这一层全是纯函数 / token / 可独立驱动的采样器，所以不渲染一帧就能钉死六件事：
 *  1. 参数就是 am_atv 那一套（2.5dp 边 / 4dp 外扩 / 0.7dp 高光内缩 2dp / 四段渐变 alpha /
 *     放大 1.025 / 底色 8%→16%）；
 *  2. **所有入口引用同一组常量**：共享框与单卡框都从 focusFramePaint 取数，绘制图元都由
 *     focusFrameOps 产出；两条路径对同一块控件产出的图元**逐一相等**（逐像素等价）；
 *  3. 运动是**固定参数的解析解弹簧**：位置 430 / 0.88、尺寸与圆角 500 / 0.92，
 *     没有速度上限、也没有按位移距离换档；
 *  4. 1200px 的大跳跃过冲 ≤ 位移的 1%（ζ = 0.88 理论 0.297%），且 190 / 650 / 1200 三档的
 *     过冲比例完全相同 —— 参数里没有「距离」这一项；
 *  5. 重定向不重置时钟也不丢速度；滚动（同一个 key）把弹簧整体平移到新锚点（框贴住卡片）；
 *  6. snap 只有三种触发；不透明度按 0.065s 时间常数指数衰减、0.002 吸附。
 */
class FocusFrameTest {

    /** 3 倍屏（1080p 手机）的密度：0.5dp 的过冲 = 1.5px。 */
    private val density = Density(3f)

    private fun rect(l: Float, t: Float, w: Float, h: Float) = Rect(l, t, l + w, t + h)

    private fun target(
        key: Any,
        bounds: Rect,
        cornerPx: Float = 20f,
        scale: Float = 1f,
    ) = FocusFrameTarget(key, bounds, cornerPx, scale)

    // ---------------------------------------------------------------- 1. 参数

    @Test
    fun glassFrameMetricsAreTwoPointFiveFourAndPointSeven() {
        assertEquals(2.5f, FocusFrameStroke.value, 1e-6f)
        assertEquals(4f, FocusFrameInset.value, 1e-6f)
        assertEquals(0.7f, FocusFrameHighlight.value, 1e-6f)
        assertEquals(2f, FocusFrameHighlightInset.value, 1e-6f)
        // 内侧高光只覆盖上半 65%，起点白 37%。
        assertEquals(0.65f, FOCUS_FRAME_HIGHLIGHT_COVER, 1e-6f)
        assertEquals(0.37f, FOCUS_FRAME_HIGHLIGHT_ALPHA, 1e-6f)
        // 高光必须比玻璃边细一档：它是「内侧那条光」，不是第二条边框。
        assertTrue(FocusFrameHighlight < FocusFrameStroke)
    }

    @Test
    fun glassEdgeIsFourStageLinearGradient() {
        assertEquals(listOf(0.96f, 0.66f, 0.23f, 0.12f), FocusFrameEdgeAlphas)
        // 第二段是冷白 #E0F4FF（「右下冷而安静」的那一笔），其余三段是白。
        assertEquals(Color(0xFFE0F4FF), FocusFrameCoolWhite)
        // 亮部在左上：第一段最亮、最后一段最暗，四段严格递减。
        assertEquals(4, FocusFrameEdgeAlphas.size)
        for (i in 1 until FocusFrameEdgeAlphas.size) {
            assertTrue(
                "第 " + i + " 段必须比上一段暗",
                FocusFrameEdgeAlphas[i] < FocusFrameEdgeAlphas[i - 1],
            )
        }
    }

    @Test
    fun focusedCardIsOnePointZeroTwoFiveWithEightToSixteenPercentFill() {
        // 放大：1.025（上一轮是 1.05，再上一轮是 1.10）。
        assertEquals(1.025f, WbMotion.FocusScaleUp, 1e-6f)
        assertEquals(WbMotion.FocusScaleUp, WB_POSTER_FOCUS_SCALE, 1e-6f)
        assertEquals(WbMotion.FocusScaleUp, WB_LIBRARY_FOCUS_SCALE, 1e-6f)
        // 底色：常态白 8% → 焦点白 16%（= 8% 底 + 8% 提亮）。
        assertEquals(0.08f, WB_CARD_FILL_ALPHA, 1e-6f)
        assertEquals(0.16f, WB_CARD_FILL_ALPHA_FOCUS, 1e-6f)
        assertEquals(0.08f, WB_FOCUS_LIFT_ALPHA, 1e-6f)
        assertEquals(WB_CARD_FILL_ALPHA_FOCUS, WB_CARD_FILL_ALPHA + WB_FOCUS_LIFT_ALPHA, 1e-6f)
        assertEquals(0f, wbFocusLiftAlpha(0f), 0f)
        assertEquals(0.08f, wbFocusLiftAlpha(1f), 1e-6f)
        // 按下两档：焦点卡 0.972、非焦点卡 0.985。
        assertEquals(0.972f, WbMotion.FocusScaleDown, 1e-6f)
        assertEquals(0.985f, WbMotion.FocusScaleDownIdle, 1e-6f)
    }

    @Test
    fun sharedFrameIsOnByDefaultWithItsOwnFixedSpring() {
        assertTrue(FOCUS_FRAME_SHARED)
        // 框有自己的一组固定常数（位置 430 / 0.88），不再借卡片那条 0.82 / 430。
        assertEquals(430f, FOCUS_FRAME_POSITION_STIFFNESS, 1e-6f)
        assertEquals(0.88f, FOCUS_FRAME_POSITION_DAMPING, 1e-6f)
    }

    // ---------------------------------------------------------------- 2. 所有入口同一组常量

    @Test
    fun everyEntryReadsTheSamePaintTokens() {
        // 唯一取值口：dp → px 的换算只发生在 focusFramePaint 里。
        val paint = focusFramePaint(density)
        assertEquals(FocusFrameInset.value * 3f, paint.insetPx, 1e-4f)
        assertEquals(FocusFrameStroke.value * 3f, paint.strokePx, 1e-4f)
        assertEquals(FocusFrameHighlight.value * 3f, paint.highlightPx, 1e-4f)
        assertEquals(FocusFrameHighlightInset.value * 3f, paint.highlightInsetPx, 1e-4f)
        // 换一个密度，四个数一起按同一个比例走 —— 没有任何一个入口自带一套常量。
        val hd = focusFramePaint(Density(1f))
        assertEquals(4f, hd.insetPx, 1e-4f)
        assertEquals(2.5f, hd.strokePx, 1e-4f)
        assertEquals(0.7f, hd.highlightPx, 1e-4f)
        assertEquals(2f, hd.highlightInsetPx, 1e-4f)
    }

    /**
     * 退化路径与共享路径的**逐像素等价**：同一块控件、同一个圆角、scale = 1 时，
     * 两条路径产出的图元列表完全相等（同一个绘制函数吃同一份图元）。
     */
    @Test
    fun singleCardPlanIsPixelIdenticalToTheSharedPlan() {
        val paint = focusFramePaint(density)
        val itemCornerPx = 14f * 3f
        val size = Size(190f * 3f, 285f * 3f)
        val single = singleCardFocusPlan(size, itemCornerPx, paint)
        val shared = sharedFocusPlan(Rect(0f, 0f, size.width, size.height), 1f, itemCornerPx, paint)
        // 矩形一致（都是外扩 4dp）、圆角一致（都是项圆角 + 4dp）。
        assertEquals(shared.rect, single.rect)
        assertEquals(shared.cornerPx, single.cornerPx, 1e-6f)
        // 图元（玻璃边 + 内侧高光）逐一相等 = 观看上就是同一圈框。
        assertEquals(focusFrameOps(shared), focusFrameOps(single))
        // 两条路径拿到的是同一个 paint 实例（不是「各自算一遍凑巧相等」）。
        assertSame(shared.paint, paint)
        assertSame(single.paint, paint)
    }

    @Test
    fun opsOnlyUseTheTwoTokenWidthsAndTheHighlightCover() {
        val paint = focusFramePaint(density)
        val ops = focusFrameOps(sharedFocusPlan(rect(0f, 0f, 300f, 200f), 1f, 20f, paint))
        assertEquals(2, ops.size)
        assertEquals(FocusFrameOpKind.EDGE, ops[0].kind)
        assertEquals(paint.strokePx, ops[0].strokePx, 1e-6f)
        assertEquals(FocusFrameOpKind.HIGHLIGHT, ops[1].kind)
        assertEquals(paint.highlightPx, ops[1].strokePx, 1e-6f)
        // 高光内缩 2dp：图元原点在这里，尺寸两端各让出 2dp（相对**框**，不是相对控件）。
        assertEquals(paint.highlightInsetPx, ops[1].topLeft.x, 1e-6f)
        assertEquals(ops[0].size.width - paint.highlightInsetPx * 2f, ops[1].size.width, 1e-4f)
        // 玻璃边的图元永远从框的局部原点起画；外扩是由计划里的矩形位置 + withTransform 平移给的。
        assertEquals(0f, ops[0].topLeft.x, 0f)
        assertEquals(paint.insetPx, -singleCardFocusPlan(Size(300f, 200f), 16f, paint).rect.left, 1e-6f)
        // 退化路径用同一个函数产出图元：不传 size 也一样的两条图元。
        assertEquals(2, focusFrameOps(singleCardFocusPlan(Size(300f, 200f), 16f, paint)).size)
    }

    @Test
    fun aDegenerateRectDrawsNothingInsteadOfANegativeHighlight() {
        val paint = focusFramePaint(density)
        // 还没布局（宽 0）时一个图元都不产出：不会画出负尺寸的高光，也不会画出一条线。
        assertEquals(0, focusFrameOps(FocusFrameDrawPlan(Rect(0f, 0f, 0f, 10f), 0f, paint)).size)
        assertEquals(0, focusFrameOps(FocusFrameDrawPlan(Rect(0f, 0f, 10f, 0f), 0f, paint)).size)
        // 极小的控件（4dp 角标）照样两条图元，只是高光很细 —— 仍然只走这一条绘制路径。
        assertEquals(2, focusFrameOps(singleCardFocusPlan(Size(12f, 12f), 6f, paint)).size)
    }

    // ---------------------------------------------------------------- 3. 运动：固定参数的解析解

    @Test
    fun motionParametersAreTheReferenceConstants() {
        // 位置（left / top）一组，尺寸（width / height）与圆角（radius）一组，都是固定值。
        assertEquals(430f, FOCUS_FRAME_POSITION_STIFFNESS, 1e-6f)
        assertEquals(0.88f, FOCUS_FRAME_POSITION_DAMPING, 1e-6f)
        assertEquals(500f, FOCUS_FRAME_SIZE_STIFFNESS, 1e-6f)
        assertEquals(0.92f, FOCUS_FRAME_SIZE_DAMPING, 1e-6f)
        // 收敛阈值：0.05px / 0.5px·s⁻¹；不透明度：65ms 时间常数 + 0.002 吸附。
        assertEquals(0.05f, FOCUS_FRAME_SETTLE_DISTANCE_PX, 1e-7f)
        assertEquals(0.5f, FOCUS_FRAME_SETTLE_VELOCITY_PX_PER_S, 1e-7f)
        assertEquals(0.065f, FOCUS_FRAME_OPACITY_SECONDS, 1e-7f)
        assertEquals(0.002f, FOCUS_FRAME_OPACITY_EPSILON, 1e-9f)
        // 通道映射：前两条走位置档，后三条走尺寸档。
        assertEquals(430f, channelStiffness(FocusFrameChannel.LEFT), 1e-6f)
        assertEquals(430f, channelStiffness(FocusFrameChannel.TOP), 1e-6f)
        assertEquals(0.88f, channelDamping(FocusFrameChannel.LEFT), 1e-6f)
        assertEquals(0.88f, channelDamping(FocusFrameChannel.TOP), 1e-6f)
        for (channel in listOf(FocusFrameChannel.WIDTH, FocusFrameChannel.HEIGHT, FocusFrameChannel.RADIUS)) {
            assertEquals(500f, channelStiffness(channel), 1e-6f)
            assertEquals(0.92f, channelDamping(channel), 1e-6f)
        }
    }

    @Test
    fun theClosedFormMatchesTheReferenceFormula() {
        // d = 100、v = 0、ζ = 0.88、ω = √430、t = 0.1s：与参考实现同一组闭式公式。
        val stiffness = 430.0
        val damping = 0.88
        val seconds = 0.1
        val displacement = 100.0
        val velocity = 0.0
        val frequency = sqrt(stiffness)
        val decay = damping * frequency
        val damped = frequency * sqrt(1.0 - damping * damping)
        val envelope = exp(-decay * seconds)
        val c = cos(damped * seconds)
        val s = sin(damped * seconds)
        val expectedValue = envelope *
            (displacement * c + (velocity + decay * displacement) / damped * s)
        val expectedVelocity = envelope *
            (velocity * c - (decay * velocity + stiffness * displacement) / damped * s)
        val sample = springSample(displacement.toFloat(), velocity.toFloat(), 430f, 0.88f, seconds)
        assertEquals(expectedValue.toFloat(), sample.value, 1e-3f)
        assertEquals(expectedVelocity.toFloat(), sample.velocity, 1e-3f)
        // 速度非零的通用情形也一样（不是只在 v = 0 时对）：ζ = 0.92、k = 500、t = 0.05s。
        val f2 = sqrt(500.0)
        val decay2 = 0.92 * f2
        val damped2 = f2 * sqrt(1.0 - 0.92 * 0.92)
        val env2 = exp(-decay2 * 0.05)
        val c2 = cos(damped2 * 0.05)
        val s2 = sin(damped2 * 0.05)
        val sample2 = springSample(-40f, 900f, 500f, 0.92f, 0.05)
        assertEquals((env2 * (-40.0 * c2 + (900.0 + decay2 * -40.0) / damped2 * s2)).toFloat(), sample2.value, 1e-3f)
        assertEquals((env2 * (900.0 * c2 - (decay2 * 900.0 + 500.0 * -40.0) / damped2 * s2)).toFloat(), sample2.velocity, 1e-3f)
    }

    @Test
    fun theSameCurveIsProducedAtAnyFrameRate() {
        // 解析解：6 帧 × 16.67ms 与 12 帧 × 8.33ms 落在同一个点上（欧拉积分做不到）。
        val slow = FocusFrameMotion()
        val fast = FocusFrameMotion()
        val from = target(Any(), rect(100f, 100f, 200f, 300f))
        slow.advance(0L, from, 8f)
        fast.advance(0L, from, 8f)
        val to = target(Any(), rect(900f, 500f, 200f, 300f))
        repeat(6) { slow.advance(16_666_667L, to, 8f) }
        repeat(12) { fast.advance(8_333_333L, to, 8f) }
        // 总时间都是 100ms：位置与速度都必须重合（差的是 float 舍入的量级）。
        assertEquals(slow.value(FocusFrameChannel.LEFT), fast.value(FocusFrameChannel.LEFT), 5e-2f)
        assertEquals(slow.value(FocusFrameChannel.TOP), fast.value(FocusFrameChannel.TOP), 5e-2f)
        assertEquals(slow.value(FocusFrameChannel.WIDTH), fast.value(FocusFrameChannel.WIDTH), 5e-2f)
        assertEquals(slow.velocity(FocusFrameChannel.LEFT), fast.velocity(FocusFrameChannel.LEFT), 5f)
    }

    @Test
    fun aSingleHugeStepDoesNotDiverge() {
        // 解析解对任意步长稳定：一步 0.25s 之后仍在目标附近，不会冲出去几个屏幕。
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        val jump = target(Any(), rect(100f, 1300f, 200f, 300f))
        motion.advance(250_000_000L, jump, 8f)
        val top = motion.value(FocusFrameChannel.TOP)
        assertTrue("一步 0.25s 必须仍在 [起点, 目标] 附近：$top", top > 92f && top < 1292f * 1.2f)
        // 超长帧被夹到 0.25s：连续两步 1s 与一步 0.25s 的结果一致（时间被夹，不是被积分）。
        val clamped = FocusFrameMotion()
        val reference = FocusFrameMotion()
        clamped.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        reference.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        clamped.advance(1_000_000_000L, jump, 8f)
        reference.advance(250_000_000L, jump, 8f)
        assertEquals(reference.value(FocusFrameChannel.TOP), clamped.value(FocusFrameChannel.TOP), 1e-3f)
    }

    // ---------------------------------------------------------------- 4. 过冲 / 重定向 / 无速度上限

    /** 一次换 key 的跳跃：返回「最大过冲 / 位移」（60fps 帧采样）。 */
    private fun overshootRatio(displacement: Float): Float {
        val motion = FocusFrameMotion()
        val startTop = 100f
        motion.advance(0L, target(Any(), rect(100f, startTop, 300f, 400f)), 8f)
        val goalTop = startTop + displacement - 8f
        val jump = target(Any(), rect(100f, startTop + displacement, 300f, 400f))
        var overshoot = 0f
        var frames = 0
        while (frames++ < 600) {
            val moving = motion.advance(16_666_667L, jump, 8f)
            overshoot = maxOf(overshoot, motion.value(FocusFrameChannel.TOP) - goalTop)
            if (!moving) break
        }
        return overshoot / displacement
    }

    @Test
    fun aTwelveHundredPixelJumpOvershootsLessThanOnePercent() {
        val ratio = overshootRatio(1200f)
        assertTrue("过冲必须 ≤ 位移的 1%：实际 " + (ratio * 100f) + "%", ratio <= 0.01f)
    }

    @Test
    fun theOvershootFractionDoesNotDependOnTheDisplacement() {
        // 参数里没有「距离」这一项：190px 与 1200px 用的是同一组 430 / 0.88，过冲比例逐位相同。
        val small = overshootRatio(190f)
        val middle = overshootRatio(650f)
        val big = overshootRatio(1200f)
        assertEquals(small, middle, 1e-4f)
        assertEquals(small, big, 1e-4f)
        // ζ = 0.88 的理论首次过冲 e^(-πζ/√(1-ζ²)) = 0.297%。
        assertEquals(0.00297f, big, 5e-5f)
    }

    @Test
    fun thereIsNoVelocityClamp() {
        // 参考实现没有速度上限：1200px 的解析解峰值 ~9900px/s，远高于旧实现的 1900 夹子。
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 300f, 400f)), 8f)
        val jump = target(Any(), rect(100f, 1300f, 300f, 400f))
        var peak = 0f
        var frames = 0
        while (frames++ < 300) {
            val moving = motion.advance(16_666_667L, jump, 8f)
            peak = maxOf(peak, abs(motion.velocity(FocusFrameChannel.TOP)))
            if (!moving) break
        }
        assertTrue("速度必须没有被夹住：峰值 " + peak + "px/s", peak > 3000f)
    }

    @Test
    fun retargetingKeepsTheClockAndTheVelocity() {
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        val first = target(Any(), rect(900f, 100f, 200f, 300f))
        repeat(4) { motion.advance(16_666_667L, first, 8f) }
        val valueBefore = motion.value(FocusFrameChannel.LEFT)
        val velocityBefore = motion.velocity(FocusFrameChannel.LEFT)
        // 改到**同方向更远**的目标：下一帧必须正好是「用改目标前的位移与速度接着算」的结果。
        val goal = 1400f - 8f
        val expected = springSample(valueBefore - goal, velocityBefore, 430f, 0.88f, 0.016666667)
        motion.advance(16_666_667L, target(Any(), rect(1400f, 100f, 200f, 300f)), 8f)
        assertEquals(goal + expected.value, motion.value(FocusFrameChannel.LEFT), 2e-3f)
        assertEquals(expected.velocity, motion.velocity(FocusFrameChannel.LEFT), 5e-2f)
        // 朝更远的目标走：速度只增不减（重置弹簧会让它掉到 0 附近）。
        assertTrue(
            "改目标必须保留速度：改前 " + velocityBefore + "，改后 " + motion.velocity(FocusFrameChannel.LEFT),
            motion.velocity(FocusFrameChannel.LEFT) > velocityBefore,
        )
        // 反方向再改一次：速度被强减速，但同样不许瞬跳 —— 下一帧仍由同一条公式给出。
        val valueTurn = motion.value(FocusFrameChannel.LEFT)
        val velocityTurn = motion.velocity(FocusFrameChannel.LEFT)
        val backGoal = 300f - 8f
        val expectedTurn = springSample(valueTurn - backGoal, velocityTurn, 430f, 0.88f, 0.016666667)
        motion.advance(16_666_667L, target(Any(), rect(300f, 100f, 200f, 300f)), 8f)
        assertEquals(backGoal + expectedTurn.value, motion.value(FocusFrameChannel.LEFT), 2e-3f)
        assertEquals(expectedTurn.velocity, motion.velocity(FocusFrameChannel.LEFT), 5e-2f)
    }

    @Test
    fun chainedRetargetsOnlyChaseTheLatestTarget() {
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        // 快速连按：A → B → C，中间不给停稳的机会。
        val b = target(Any(), rect(900f, 100f, 200f, 300f))
        repeat(3) { motion.advance(16_666_667L, b, 8f) }
        val c = target(Any(), rect(300f, 100f, 200f, 300f))
        repeat(3) { motion.advance(16_666_667L, c, 8f) }
        var frames = 0
        while (frames++ < 600) {
            if (!motion.advance(16_666_667L, c, 8f)) break
        }
        // 只追最新目标：停在 C 上，不会先跑完 B。
        assertEquals(292f, motion.value(FocusFrameChannel.LEFT), 1e-2f)
        assertFalse(motion.moving)
    }

    // ---------------------------------------------------------------- 5. snap 三条件 / 不透明度 / 滚动

    @Test
    fun snapHappensOnTheThreeReferenceConditions() {
        // ① 第一次出现：当帧到位（不从 (0,0) 滑进来）。
        val first = FocusFrameMotion()
        first.advance(16_666_667L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        assertEquals(92f, first.value(FocusFrameChannel.LEFT), 1e-4f)
        assertEquals(92f, first.value(FocusFrameChannel.TOP), 1e-4f)
        assertEquals(1f, first.opacity.floatValue, 1e-6f)
        // 换 key 但不满足 snap 条件：必须走弹簧（既没停在原地，也没瞬切）。
        val springing = FocusFrameMotion()
        springing.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        springing.advance(16_666_667L, target(Any(), rect(700f, 100f, 200f, 300f)), 8f)
        val after = springing.value(FocusFrameChannel.LEFT)
        assertTrue("换 key 必须走弹簧：实际 " + after, after > 92f && after < 692f)
        // ② followImmediately：宿主明说「跟紧」时当帧到位。
        val following = FocusFrameMotion()
        following.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        following.advance(16_666_667L, target(Any(), rect(700f, 100f, 200f, 300f)), 8f, followImmediately = true)
        assertEquals(692f, following.value(FocusFrameChannel.LEFT), 1e-4f)
        assertEquals(0f, following.velocity(FocusFrameChannel.LEFT), 0f)
        // ③ 目标可见但不透明度是 0：框刚从淡出里回来，当帧落到新位置。
        val revived = FocusFrameMotion()
        revived.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        repeat(4) { revived.advance(250_000_000L, null, 8f) }
        assertEquals(0f, revived.opacity.floatValue, 0f)
        revived.advance(16_666_667L, target(Any(), rect(700f, 100f, 200f, 300f)), 8f)
        assertEquals(692f, revived.value(FocusFrameChannel.LEFT), 1e-4f)
        assertEquals(1f, revived.opacity.floatValue, 1e-6f)
    }

    @Test
    fun opacityDecaysWithASixtyFiveMillisecondTimeConstant() {
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        assertEquals(1f, motion.opacity.floatValue, 1e-6f)
        // 一个 65ms 的步长剩 e^-1 ≈ 36.8%（线性淡入会剩 0）。
        motion.advance(65_000_000L, null, 8f)
        assertEquals(0.3679f, motion.opacity.floatValue, 2e-3f)
        motion.advance(65_000_000L, null, 8f)
        assertEquals(0.1353f, motion.opacity.floatValue, 2e-3f)
        // 0.002 阈值吸附：差不到 0.002 就直接落到 0。
        var steps = 0
        while (steps++ < 40 && motion.opacity.floatValue != 0f) motion.advance(65_000_000L, null, 8f)
        assertEquals(0f, motion.opacity.floatValue, 0f)
        assertTrue("不透明度必须真的收敛到 0（步数 " + steps + "）", steps < 40)
        assertFalse(motion.moving)
    }

    @Test
    fun clearingTheTargetKeepsThePositionAndOnlyFadesOut() {
        val motion = FocusFrameMotion()
        motion.advance(16_666_667L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f)
        // moving 是上一帧末尾算出来的：目标消失后要先喂一帧 null，淡出才真正开始。
        motion.advance(16_666_667L, null, 8f)
        var guard = 0
        while (motion.moving && guard++ < 400) motion.advance(16_666_667L, null, 8f)
        assertEquals(0f, motion.opacity.floatValue, 0f)
        // 位置留在原地（框在原地淡掉），不从别处滑回来。
        assertEquals(92f, motion.value(FocusFrameChannel.LEFT), 1e-3f)
        assertEquals(92f, motion.value(FocusFrameChannel.TOP), 1e-3f)
        assertFalse(motion.moving)
    }

    @Test
    fun aSameKeyLayoutShiftIsTransportedInsteadOfReanimated() {
        val motion = FocusFrameMotion()
        val key = Any()
        motion.advance(0L, target(key, rect(100f, 100f, 200f, 300f)), 8f)
        assertEquals(92f, motion.value(FocusFrameChannel.TOP), 1e-4f)
        // 行把它滚上来 40px（同一个 key）：框一像素不差地跟着走，不重启、不留拖尾。
        motion.advance(16_666_667L, target(key, rect(100f, 60f, 200f, 300f)), 8f)
        assertEquals(52f, motion.value(FocusFrameChannel.TOP), 1e-4f)
        assertEquals(0f, motion.velocity(FocusFrameChannel.TOP), 0f)
        assertFalse(motion.moving)
    }

    @Test
    fun scrollingPreservesAnInFlightGlideExactly() {
        // 参考实现的行为：滚动不打断正在滑行的弹簧（框贴住卡片，位移与速度原样带走）。
        val still = FocusFrameMotion()
        val scrolling = FocusFrameMotion()
        val startKey = Any()
        val movingKey = Any()
        for (motion in listOf(still, scrolling)) {
            motion.advance(0L, target(startKey, rect(300f, 200f, 200f, 300f)), 8f)
            motion.advance(16_666_667L, target(movingKey, rect(900f, 200f, 200f, 300f)), 8f)
        }
        var scroll = 0f
        repeat(10) {
            scroll += 30f
            still.advance(16_666_667L, target(movingKey, rect(900f, 200f, 200f, 300f)), 8f)
            scrolling.advance(16_666_667L, target(movingKey, rect(900f, 200f - scroll, 200f, 300f)), 8f)
            assertEquals(
                still.value(FocusFrameChannel.TOP) - scroll,
                scrolling.value(FocusFrameChannel.TOP),
                1e-3f,
            )
            assertEquals(
                still.value(FocusFrameChannel.LEFT),
                scrolling.value(FocusFrameChannel.LEFT),
                1e-4f,
            )
        }
    }


    @Test
    fun animationsOffSnapEveryChannelImmediately() {
        val motion = FocusFrameMotion()
        motion.advance(0L, target(Any(), rect(100f, 100f, 200f, 300f)), 8f, animate = false)
        motion.advance(16_666_667L, target(Any(), rect(800f, 100f, 200f, 300f)), 8f, animate = false)
        assertEquals(792f, motion.value(FocusFrameChannel.LEFT), 1e-4f)
        assertEquals(1f, motion.opacity.floatValue, 1e-6f)
        assertFalse(motion.moving)
    }

    // ---------------------------------------------------------------- 6. 几何 / 控制器

    @Test
    fun insetIsFourDpInPixels() {
        assertEquals(4f, frameInsetPx(density = Density(1f)), 1e-4f)
        assertEquals(8f, frameInsetPx(density = Density(2f)), 1e-4f)
        assertEquals(7f, frameInsetPx(7.dp, Density(1f)), 1e-4f)
    }

    @Test
    fun targetRectInflatesByTheFrameInsetAndTheCardScale() {
        val bounds = rect(0f, 0f, 100f, 100f)
        assertEquals(rect(-4f, -4f, 108f, 108f), frameTargetRect(bounds, 1f, 4f))
        val scaled = frameTargetRect(bounds, 1.025f, 4f)
        assertEquals(-5.25f, scaled.left, 1e-3f)
        assertEquals(-5.25f, scaled.top, 1e-3f)
        assertEquals(105.25f, scaled.right, 1e-3f)
        assertEquals(105.25f, scaled.bottom, 1e-3f)
        assertEquals(100f * 1.025f + 8f, scaled.width, 1e-3f)
        assertEquals(100f * 1.025f, frameVisualBounds(bounds, 1.025f).width, 1e-3f)
        assertSame(bounds, frameVisualBounds(bounds, 1f))
    }

    @Test
    fun switchingTargetNeverPassesThroughNull() {
        val controller = FocusFrameController()
        val keyA = Any()
        val keyB = Any()
        controller.report(keyA, rect(10f, 10f, 100f, 150f), 20f, 1.025f)
        assertSame(keyA, controller.state?.key)
        // A → B 是一次**替换**，中间没有 null：框在同一帧里从 A 的矩形接着变成 B 的矩形。
        controller.report(keyB, rect(400f, 10f, 100f, 150f), 20f, 1.025f)
        assertSame(keyB, controller.state?.key)
        // A 的延迟 clear 不能把 B 的框抹掉。
        controller.clear(keyA)
        assertSame(keyB, controller.state?.key)
        controller.clear(keyB)
        assertNull(controller.state)
    }

    @Test
    fun reportingTheSameGeometryDoesNotRewriteState() {
        val controller = FocusFrameController()
        val key = Any()
        controller.report(key, rect(10f, 10f, 100f, 150f), 20f, 1.025f)
        val first = controller.state
        controller.report(key, rect(10.2f, 10.2f, 100.2f, 150.2f), 20f, 1.025f)
        assertSame(first, controller.state)
        controller.report(key, rect(40f, 10f, 100f, 150f), 20f, 1.025f)
        assertFalse(first === controller.state)
        // 零尺寸的上报直接忽略（还没布局的控件不该把框压成一条线）。
        controller.report(key, rect(0f, 0f, 0f, 0f), 20f, 1.025f)
        assertEquals(40f, controller.state!!.bounds.left, 1e-4f)
    }

    // ---------------------------------------------------------------- 7. 退化路径

    @Test
    fun sharedPathNeedsBothTheSwitchAndAController() {
        assertEquals(FOCUS_FRAME_SHARED, focusFrameUsesShared(hasController = true))
        assertFalse(focusFrameUsesShared(hasController = false))
        assertTrue(focusFrameUsesShared(true) == FOCUS_FRAME_SHARED)
    }

    @Test
    fun logLineNamesTheTargetAndTheMoveTime() {
        assertEquals("焦点框：共享=是 目标=card#12 移动=142ms", focusFrameLogLine(true, "card#12", 142L))
        assertEquals("焦点框：共享=否 目标=card#7 移动=90ms", focusFrameLogLine(false, "card#7", 90L))
        assertEquals("card#12", focusFrameLabel(12))
        assertEquals("card#x", focusFrameLabel("card#x"))
        val anonymous = Any()
        assertEquals("card#" + (System.identityHashCode(anonymous) and 0xFFFF), focusFrameLabel(anonymous))
        assertEquals(24, focusFrameLabel("0123456789012345678901234567890").length)
    }

    // ---------------------------------------------------------------- 8. 对齐自检（"框没对准"的成因）

    /**
     * 真实几何：海报卡 190dp × 285dp、圆角 20dp、4dp 外扩、焦点缩放 1.0 / 1.025（3 倍屏）。
     *
     * 框 = 卡片按缩放撑开后再四边各外扩 4dp，所以四边内缩量必须严格相等：
     * 左右 = 卡宽 × (scale − 1) / 2 + 4dp，上下 = 卡高 × (scale − 1) / 2 + 4dp。
     * 真机自检日志断言的就是这一条（差 ≤ 0.5dp）；这里用 JVM 单测把它钉死。
     */
    @Test
    fun frameInsetsAreSymmetricForARealFocusedPosterCard() {
        val paint = focusFramePaint(density)
        val cornerPx = 20f * 3f
        val size = Size(190f * 3f, 285f * 3f)
        for (scale in listOf(1f, 1.025f)) {
            val bounds = Rect(0f, 0f, size.width, size.height)
            val plan = sharedFocusPlan(bounds, scale, cornerPx, paint)
            val insets = frameInsets(bounds, plan.rect)
            val expectedX = size.width * (scale - 1f) / 2f + paint.insetPx
            val expectedY = size.height * (scale - 1f) / 2f + paint.insetPx
            assertEquals("scale=${scale} 左边", expectedX, insets.left, 1e-3f)
            assertEquals("scale=${scale} 右边", expectedX, insets.right, 1e-3f)
            assertEquals("scale=${scale} 上边", expectedY, insets.top, 1e-3f)
            assertEquals("scale=${scale} 下边", expectedY, insets.bottom, 1e-3f)
            // 0.5dp 的容差在 3 倍屏上 = 1.5px：实际偏差是 0（同一个 frameTargetRect 算出来的）。
            assertTrue(insets.isSymmetric(frameSymmetryTolerancePx(density)))
            assertEquals(0f, insets.horizontalSkew, 1e-4f)
            assertEquals(0f, insets.verticalSkew, 1e-4f)
            // 圆角同样只长"缩放 + 外扩"一次。
            assertEquals(cornerPx * scale + paint.insetPx, plan.cornerPx, 1e-3f)
        }
        assertEquals(1.5f, frameSymmetryTolerancePx(density), 1e-6f)
    }

    /** 视觉矩形：缩放只改尺寸、不改中心，四边扩张量严格相等。 */
    @Test
    fun visualBoundsExpandsAllFourSidesByTheSameAmount() {
        val bounds = rect(120f, 340f, 570f, 855f)
        for (scale in listOf(1f, 1.01f, 1.025f, 1.05f)) {
            val visual = frameVisualBounds(bounds, scale)
            val expandX = bounds.width * (scale - 1f) / 2f
            val expandY = bounds.height * (scale - 1f) / 2f
            assertEquals(expandX, bounds.left - visual.left, 1e-3f)
            assertEquals(expandX, visual.right - bounds.right, 1e-3f)
            assertEquals(expandY, bounds.top - visual.top, 1e-3f)
            assertEquals(expandY, visual.bottom - bounds.bottom, 1e-3f)
            assertEquals(bounds.center.x, visual.center.x, 1e-3f)
            assertEquals(bounds.center.y, visual.center.y, 1e-3f)
        }
        // 4dp 外扩是**四边**各加一份，不是只加右下。
        val paint = focusFramePaint(density)
        val inflated = frameTargetRect(bounds, 1f, paint.insetPx)
        assertEquals(paint.insetPx, bounds.left - inflated.left, 1e-4f)
        assertEquals(paint.insetPx, inflated.right - bounds.right, 1e-4f)
        assertEquals(paint.insetPx, bounds.top - inflated.top, 1e-4f)
        assertEquals(paint.insetPx, inflated.bottom - bounds.bottom, 1e-4f)
    }

    /**
     * 「框没对准」的**成因回归**：把缩放过的 positionInRoot 与未缩放的 size 拼成一个矩形上报
     * （= 挂载点落在缩放层里的老写法），框相对真正的视觉矩形立刻变成
     * 「左边和上边空的、右边和下边贴着的」；按中心反解回布局矩形之后四边重新相等。
     */
    @Test
    fun scaledOriginWithUnscaledSizeIsExactlyTheFieldBug() {
        val paint = focusFramePaint(density)
        val scale = 1.025f
        val layout = rect(0f, 0f, 190f * 3f, 285f * 3f)
        val visual = frameVisualBounds(layout, scale)
        // 老写法上报的矩形：左上取缩放后的位置，宽高仍是布局尺寸。
        val legacyBounds = Rect(visual.left, visual.top, visual.left + layout.width, visual.top + layout.height)
        val brokenInsets = frameInsets(visual, frameTargetRect(legacyBounds, scale, paint.insetPx))
        assertFalse("老写法必须被判成不对称", brokenInsets.isSymmetric(frameSymmetryTolerancePx(density)))
        assertTrue("左边空出去：${brokenInsets.left} vs ${brokenInsets.right}", brokenInsets.left > brokenInsets.right)
        assertTrue("上边空出去：${brokenInsets.top} vs ${brokenInsets.bottom}", brokenInsets.top > brokenInsets.bottom)
        // 偏差量级 = (scale − 1) × 边长：左边多出去一份、右边同时少一份，所以左右差是它的两倍。
        // 3 倍屏的 190dp 海报卡上是 14.25px（≈ 4.75dp），肉眼一眼就看得出来。
        val skewPx = layout.width * (scale - 1f)
        assertEquals(skewPx, brokenInsets.horizontalSkew, 0.5f)
        assertEquals(layout.height * (scale - 1f), brokenInsets.verticalSkew, 0.5f)

        // 反解：同一组测量值（缩放后的左上 + 缩放后的尺寸）还原出布局矩形。
        val recovered = frameLayoutBounds(visual, layout.size)
        assertEquals(layout.left, recovered.left, 1e-3f)
        assertEquals(layout.top, recovered.top, 1e-3f)
        assertEquals(layout.width, recovered.width, 1e-3f)
        assertEquals(layout.height, recovered.height, 1e-3f)
        // 反解之后再算框：四边严格相等（这就是真机上修好后的样子）。
        val fixedInsets = frameInsets(visual, frameTargetRect(recovered, scale, paint.insetPx))
        assertTrue(fixedInsets.isSymmetric(0.01f))
    }

    /** 测量节点本来就在缩放层外面时，反解必须是恒等变换（不能改动任何既有数值）。 */
    @Test
    fun layoutBoundsInversionIsIdentityOutsideTheScaleLayer() {
        val bounds = rect(120f, 340f, 570f, 855f)
        assertEquals(bounds, frameLayoutBounds(bounds, bounds.size))
    }

    /** 回归：同一张卡，共享框与单卡框算出来的矩形 / 圆角 / 图元逐字段相等（scale 1 与 1.025 都是）。 */
    @Test
    fun sharedAndSingleCardPlansAgreeForTheSameCardAtAnyScale() {
        val paint = focusFramePaint(density)
        val itemCornerPx = 20f * 3f
        val size = Size(190f * 3f, 285f * 3f)
        for (scale in listOf(1f, 1.025f)) {
            val single = singleCardFocusPlan(size, itemCornerPx, paint, scale)
            val shared = sharedFocusPlan(Rect(0f, 0f, size.width, size.height), scale, itemCornerPx, paint)
            assertEquals(shared.rect, single.rect)
            assertEquals(shared.cornerPx, single.cornerPx, 1e-6f)
            assertEquals(focusFrameOps(shared), focusFrameOps(single))
        }
    }

    // ---------------------------------------------------------------- 9. 两角点测量（框只包图片）

    /**
     * 两角点测量：布局矩形 (0,0,190,285)、祖先 scale 1.025、祖先平移 (100,200)
     * → 视觉矩形 (97.6, 196.4, 194.75, 292.1)。容差 1e-2。
     *
     * 这两个点就是 [Modifier.wbFocusableFrame] 在图片节点上取的 localToRoot(0,0) 与
     * localToRoot(w,h)：它们各过一次变换，所以差出来的宽高是**视觉**尺寸，不是布局尺寸。
     */
    @Test
    fun twoCornerMeasurementGivesThePicturesVisualRect() {
        val layout = rect(0f, 0f, 190f, 285f)
        val scale = 1.025f
        val ancestorTranslation = Offset(100f, 200f)
        // 祖先 graphicsLayer 绕卡片中心缩放：图片的视觉矩形是"绕自身中心撑开"再被祖先平移。
        val visual = frameVisualBounds(layout, scale)
        val measured = frameMeasuredRect(
            topLeftInRoot = visual.topLeft + ancestorTranslation,
            bottomRightInRoot = visual.bottomRight + ancestorTranslation,
        )
        assertEquals(97.63f, measured.left, 1e-2f)
        assertEquals(196.44f, measured.top, 1e-2f)
        assertEquals(194.75f, measured.width, 1e-2f)
        assertEquals(292.13f, measured.height, 1e-2f)
        // 实测比 = 视觉尺寸 ÷ 布局尺寸 = 祖先缩放本身（不是 1，也不是平方）。
        assertEquals(scale, frameVisualScale(measured, layout.size), 1e-4f)
    }

    /** 圆角按实测比放大：20dp × 1.025 = 20.5dp（3 倍屏上是 60px → 61.5px）。 */
    @Test
    fun theCornerIsScaledByTheMeasuredRatio() {
        assertEquals(20.5f, frameVisualCorner(20f, 1.025f), 1e-4f)
        assertEquals(20f, frameVisualCorner(20f, 1f), 1e-4f)
        assertEquals(61.5f, frameVisualCorner(60f, 1.025f), 1e-4f)
    }

    /**
     * 共享 / 单卡两条路径对**同一张图片**逐字段一致：
     * 共享路径从一次测量出发（[measuredFocusTarget] → [measuredFocusPlan]），
     * 单卡路径从同一块控件自身的绘制尺寸出发（[singleCardFocusPlan]）—— 外扩与圆角语义必须是同一套。
     */
    @Test
    fun sharedAndSingleCardPlansAgreeForTheSamePicture() {
        val paint = focusFramePaint(density)
        val itemCornerPx = 20f * 3f
        val layoutSize = Size(190f * 3f, 285f * 3f)
        val layout = Rect(0f, 0f, layoutSize.width, layoutSize.height)
        for (scale in listOf(1f, 1.025f)) {
            val measured = frameVisualBounds(layout, scale)
            val target = measuredFocusTarget(
                key = Any(),
                measured = measured,
                visualScale = frameVisualScale(measured, layoutSize),
                itemCornerPx = itemCornerPx,
                focusScale = scale,
            )
            val shared = measuredFocusPlan(target, paint)
            val single = singleCardFocusPlan(layoutSize, itemCornerPx, paint, scale)
            assertEquals("scale=$scale 左边", single.rect.left, shared.rect.left, 1e-3f)
            assertEquals("scale=$scale 上边", single.rect.top, shared.rect.top, 1e-3f)
            assertEquals("scale=$scale 宽", single.rect.width, shared.rect.width, 1e-3f)
            assertEquals("scale=$scale 高", single.rect.height, shared.rect.height, 1e-3f)
            assertEquals("scale=$scale 圆角", single.cornerPx, shared.cornerPx, 1e-3f)
            // 圆角 = 图片圆角 × 实测比 × 剩余比 + 4dp 外扩，与"图片圆角 × 焦点缩放 + 4dp"同一值。
            assertEquals(itemCornerPx * scale + paint.insetPx, shared.cornerPx, 1e-3f)
            assertSame(paint, shared.paint)
            val sharedOps = focusFrameOps(shared)
            val singleOps = focusFrameOps(single)
            assertEquals(sharedOps.size, singleOps.size)
            for (index in sharedOps.indices) {
                assertEquals(sharedOps[index].kind, singleOps[index].kind)
                assertEquals(sharedOps[index].size.width, singleOps[index].size.width, 1e-3f)
                assertEquals(sharedOps[index].size.height, singleOps[index].size.height, 1e-3f)
                assertEquals(sharedOps[index].cornerPx, singleOps[index].cornerPx, 1e-3f)
            }
        }
    }

    /** 弹簧跑到一半量到的矩形，算出来的落点仍是停稳后的那个矩形（与测量时刻无关）。 */
    @Test
    fun theFrameTargetDoesNotDependOnWhenThePictureWasMeasured() {
        val paint = focusFramePaint(density)
        val itemCornerPx = 60f
        val layoutSize = Size(570f, 855f)
        val layout = Rect(0f, 0f, layoutSize.width, layoutSize.height)
        val settled = frameVisualBounds(layout, 1.025f)
        val midway = frameVisualBounds(layout, 1.013f)
        val settledPlan = measuredFocusPlan(
            measuredFocusTarget(Any(), settled, frameVisualScale(settled, layoutSize), itemCornerPx, 1.025f),
            paint,
        )
        val midwayPlan = measuredFocusPlan(
            measuredFocusTarget(Any(), midway, frameVisualScale(midway, layoutSize), itemCornerPx, 1.025f),
            paint,
        )
        assertEquals(settledPlan.rect.left, midwayPlan.rect.left, 1e-2f)
        assertEquals(settledPlan.rect.top, midwayPlan.rect.top, 1e-2f)
        assertEquals(settledPlan.rect.width, midwayPlan.rect.width, 1e-2f)
        assertEquals(settledPlan.rect.height, midwayPlan.rect.height, 1e-2f)
        assertEquals(settledPlan.cornerPx, midwayPlan.cornerPx, 1e-2f)
    }

    /**
     * 回归：上一轮把框挂在**整列**（图片 + 两行字）上。那个矩形**不等于**图片的视觉矩形 ——
     * 这一条断言就是防止以后又挂错到整列（框一挂回整列，它立刻红）。
     */
    @Test
    fun aWholeColumnRectIsNeverThePictureRect() {
        val paint = focusFramePaint(density)
        val scale = 1.025f
        val itemCornerPx = 60f
        // 3 倍屏：海报 190dp × 285dp；整列还要加 8dp 间隔 + 两行字（7dp + 14dp 行高左右）。
        val picture = Rect(0f, 0f, 570f, 855f)
        val column = Rect(0f, 0f, 570f, 855f + 24f + 63f + 54f)
        val picturePlan = measuredFocusPlan(
            measuredFocusTarget(Any(), frameVisualBounds(picture, scale), scale, itemCornerPx, scale),
            paint,
        )
        val columnPlan = measuredFocusPlan(
            measuredFocusTarget(Any(), frameVisualBounds(column, scale), scale, itemCornerPx, scale),
            paint,
        )
        assertNotEquals(picturePlan.rect, columnPlan.rect)
        // 差的正是那两行字的高度：整列框比图片框高出一大截（不是浮点噪声）。
        assertTrue(
            "整列框必须比图片框高出两行字：${columnPlan.rect.height - picturePlan.rect.height}",
            columnPlan.rect.height - picturePlan.rect.height > 100f,
        )
        // 而且两者并不同心：整列更高 → 绕更低的中心撑开，整列框的上边还要再往上跑一截。
        // 这正是"框没贴住图片"的观感来源：上边多出去、下边还被文字撑长。
        assertTrue(
            "整列框的上边必须比图片框更靠上：" + columnPlan.rect.top + " vs " + picturePlan.rect.top,
            columnPlan.rect.top < picturePlan.rect.top - 1f,
        )
        assertTrue(
            "整列框的下边必须比图片框低出两行字：" + columnPlan.rect.bottom + " vs " + picturePlan.rect.bottom,
            columnPlan.rect.bottom > picturePlan.rect.bottom + 100f,
        )
    }

    /** 自检的结论：四边各 4dp（等量）、实测比就是焦点缩放、反解与实测同心。 */
    @Test
    fun theSelfCheckReportsFourEqualSidesAndTheFocusScale() {
        val paint = focusFramePaint(density)
        val tolerancePx = frameSymmetryTolerancePx(density)
        val layoutSize = Size(570f, 855f)
        val layout = Rect(0f, 0f, layoutSize.width, layoutSize.height)
        val settled = frameSelfCheck(
            measured = frameVisualBounds(layout, 1.025f),
            layoutSize = layoutSize,
            focusScale = 1.025f,
            insetPx = paint.insetPx,
            tolerancePx = tolerancePx,
        )
        assertTrue(settled.symmetric)
        assertTrue(settled.scaleOk)
        assertTrue(settled.concentric)
        // 四边各 4dp（3 倍屏 = 12px）：框贴着图片的视觉矩形。
        assertEquals(paint.insetPx, settled.insets.left, 1e-3f)
        assertEquals(paint.insetPx, settled.insets.top, 1e-3f)
        assertEquals(paint.insetPx, settled.insets.right, 1e-3f)
        assertEquals(paint.insetPx, settled.insets.bottom, 1e-3f)
        // 测量点在缩放层外面（实测比 1）：撑开由框自己做，同样四边等量、不比 WARN。
        val outside = frameSelfCheck(layout, layoutSize, 1.025f, paint.insetPx, tolerancePx)
        assertTrue(outside.symmetric)
        assertTrue(outside.scaleOk)
        // 弹簧跑到一半（1.013）：目标仍然是停稳后的矩形，四边仍等量。
        val midway = frameSelfCheck(frameVisualBounds(layout, 1.013f), layoutSize, 1.025f, paint.insetPx, tolerancePx)
        assertTrue(midway.symmetric)
        assertTrue(midway.scaleOk)
        // 量错了（例如又被祖先缩放了一次 = 1.025²）必须被打成 WARN。
        val doubled = frameSelfCheck(
            frameVisualBounds(layout, 1.025f * 1.025f),
            layoutSize,
            1.025f,
            paint.insetPx,
            tolerancePx,
        )
        assertFalse(doubled.scaleOk)
    }

    /** 自检日志的格式（设备上照这一行读图片矩形 / 布局 / 缩放 / 四边）。 */
    @Test
    fun selfCheckLogLineCarriesThePictureRectAndTheScale() {
        val check = FrameSelfCheck(
            insets = FrameInsets(8f, 8f, 8f, 8f),
            symmetric = true,
            scaleOk = true,
            concentric = true,
        )
        assertEquals(
            "焦点框自检：目标=card#12 图片矩形=(97.6,196.4,194.8,292.1) 布局=(190.0,285.0)" +
                " 缩放=1.025 四边=(8.0,8.0,8.0,8.0) 对称=是",
            focusFrameSelfCheckLine(
                target = "card#12",
                imageRect = Rect(97.63f, 196.44f, 292.38f, 488.56f),
                layoutSize = Size(190f, 285f),
                check = check,
            ),
        )
        assertTrue(
            focusFrameSelfCheckLine(
                target = "card#12",
                imageRect = Rect(97.63f, 196.44f, 292.38f, 488.56f),
                layoutSize = Size(190f, 285f),
                check = FrameSelfCheck(
                    insets = FrameInsets(19.125f, 22.6875f, 4.875f, 1.3125f),
                    symmetric = false,
                    scaleOk = true,
                    concentric = true,
                ),
            ).endsWith(" 对称=否"),
        )
    }
}
