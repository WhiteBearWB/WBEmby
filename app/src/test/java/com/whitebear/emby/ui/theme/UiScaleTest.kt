package com.whitebear.emby.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [UiScale] 的大屏等比缩放契约（用户反馈：4K 上"中"档看起来只有 1080p 的一半，
 * 必须手动调到"很大"才等值）。
 *
 * 两个参照点：
 *  - 1080p：1920x1080 @ 320dpi → 960x540dp（倍率必须**恰好** 1.0，视觉与改动前一致）
 *  - 4K   ：3840x2160 @ 320dpi → 1920x1080dp（倍率 2.0，占屏百分比与 1080p 相同）
 */
class UiScaleTest {

    private val width1080p = 960f
    private val width4k = 1920f

    private fun posterWidthDp(scale: PosterScale, screenWidthDp: Float): Float =
        UiScale.scaledDp(scale.baseWidth.value, screenWidthDp)

    @Test
    fun hd1080pKeepsEveryCalibrationValue() {
        // 1080p 是校准基准：五档必须原样吐出 88 / 104 / 120 / 136 / 152dp。
        assertEquals(1f, UiScale.ratioFor(width1080p), 0f)
        assertEquals(88f, posterWidthDp(PosterScale.XS, width1080p), 0f)
        assertEquals(104f, posterWidthDp(PosterScale.SMALL, width1080p), 0f)
        assertEquals(120f, posterWidthDp(PosterScale.MEDIUM, width1080p), 0f)
        assertEquals(136f, posterWidthDp(PosterScale.LARGE, width1080p), 0f)
        assertEquals(152f, posterWidthDp(PosterScale.XL, width1080p), 0f)
    }

    @Test
    fun uhd4kDoublesEveryCardWidth() {
        // 逻辑宽度翻倍 → 每档 dp 也翻倍。
        assertEquals(2f, UiScale.ratioFor(width4k), 0f)
        assertEquals(176f, posterWidthDp(PosterScale.XS, width4k), 0f)
        assertEquals(208f, posterWidthDp(PosterScale.SMALL, width4k), 0f)
        assertEquals(240f, posterWidthDp(PosterScale.MEDIUM, width4k), 0f)
        assertEquals(272f, posterWidthDp(PosterScale.LARGE, width4k), 0f)
        assertEquals(304f, posterWidthDp(PosterScale.XL, width4k), 0f)
    }

    @Test
    fun sameCardSharesSameScreenWidthPercentageOnBothScreens() {
        // 核心验收：同一档位在两块屏上的占屏百分比相同，用户不必手动跳档。
        // 1080p 的"中" = 120 / 960 = 12.5%；4K 的"中" = 240 / 1920 = 12.5%。
        assertEquals(
            posterWidthDp(PosterScale.MEDIUM, width1080p) / width1080p,
            posterWidthDp(PosterScale.MEDIUM, width4k) / width4k,
            1e-6f,
        )
        // 五档逐一对齐，而不是只有"中"这一档碰巧对上。
        for (scale in PosterScale.entries) {
            assertEquals(
                scale.name,
                posterWidthDp(scale, width1080p) / width1080p,
                posterWidthDp(scale, width4k) / width4k,
                1e-6f,
            )
        }
    }

    @Test
    fun fourKMediumEqualsAboutTwoStepsUpOn1080p() {
        // 用户原话的数值化："4K 上要调到特大才跟 1080p 的中差不多"。
        // 修复前 4K 的 240dp 要调到 XL(152dp) 还不够——现在 4K 的"中"直接就是 240dp。
        assertEquals(240f, posterWidthDp(PosterScale.MEDIUM, width4k), 0f)
        // 修复前 4K 上"中"只有 120/1920 = 6.25%，这正是被迫跳档的根因。
        assertEquals(0.0625f, 120f / width4k, 1e-6f)
    }

    @Test
    fun narrowScreensNeverShrinkBelowCalibration() {
        // 手机竖屏 ~411dp：倍率封在 1.0，绝对尺寸退回校准值，不会缩成邮票。
        assertEquals(1f, UiScale.ratioFor(411f), 0f)
        assertEquals(120f, posterWidthDp(PosterScale.MEDIUM, 411f), 0f)
        // 720p 电视（1280x720 @320dpi → 640dp）同理。
        assertEquals(1f, UiScale.ratioFor(640f), 0f)
        assertEquals(120f, posterWidthDp(PosterScale.MEDIUM, 640f), 0f)
    }

    @Test
    fun rotationAndPipDoNotChangeStableWidth() {
        // 旋转只换宽高的先后：取大值 → 倍率不抖。
        assertEquals(1920, UiScale.stableWidthDp(1920, 1080))
        assertEquals(1920, UiScale.stableWidthDp(1080, 1920))
        assertEquals(960, UiScale.stableWidthDp(960, 540))
        assertEquals(960, UiScale.stableWidthDp(540, 960))
        // PiP 把窗口压到 480x270 时，取大值仍落在手机档上，倍率不会掉到 1 以下再弹回来。
        assertEquals(1f, UiScale.ratioFor(UiScale.stableWidthDp(480, 270).toFloat()), 0f)
    }

    @Test
    fun scaleIsCappedAndInvalidInputFallsBackToBaseline() {
        assertEquals(UiScale.MaxScale, UiScale.ratioFor(100_000f), 0f)
        assertEquals(1f, UiScale.ratioFor(0f), 0f)
        assertEquals(1f, UiScale.ratioFor(-1f), 0f)
        assertEquals(1f, UiScale.ratioFor(Float.NaN), 0f)
    }

    // ---------------------------------------------------------------- 字号 / 其它固定 dp

    /**
     * [com.whitebear.emby.ui.theme.WbType] 的 1080p 设计字号（sp）：36 / 28 / 19 / 16 / 13 / 13 / 15。
     * 与 Theme.kt 里的取值一一对应；这里写成字面量是为了让单测不依赖 Compose 的 TextStyle 类
     * （逐字段核对见 DesignTokensTest）。
     */
    private val wbTypeDesignSp = listOf(
        "Display" to 36f,
        "Title" to 28f,
        "Section" to 19f,
        "Body" to 16f,
        "BodySmall" to 13f,
        "Caption" to 13f,
        "Button" to 15f,
    )

    /** 详情页 / 播放器控制条的 1080p 设计 dp（对应各文件里的 design 常量）。 */
    private val fixedDesignDp = listOf(
        // 内容左右边距 56dp：横向滚动贴边规范用的是同一个常量，留白与规范不会分成两套。
        "ScreenPadH" to 56f,
        "SimilarCardWidth" to 124f,
        "DetailWideCardWidth" to 232f,
        "DetailSkeletonCardWidth" to 190f,
        "SeasonCardWidth" to 104f,
        "PersonChipWidth" to 84f,
        "PersonAvatarSize" to 72f,
        "PlayerIconButtonSize" to 44f,
        "PlayerIconSize" to 20f,
        "PlayerProgressBarHeight" to 6f,
        "PlayerChoicePanelWidth" to 640f,
        // 顶栏两颗状态胶囊（时间 / 网速）共用这一组几何：高度 / 最小宽度 / 水平内边距。
        "PlayerStatusPillHeight" to 28f,
        "PlayerStatusPillMinWidth" to 72f,
        "PlayerStatusPillPadH" to 14f,
        "PlayerPlayStateGlyphSize" to 16f,
        "PlayerLoadingRingSize" to 44f,
        "PlayerSeekHintGlyphSize" to 48f,
    )

    @Test
    fun everyTypeTokenKeepsItsDesignSpOn1080p() {
        // 1080p 是校准基准：字号必须一分不差（26sp 还是 26sp）。
        for ((name, designSp) in wbTypeDesignSp) {
            assertEquals(name, designSp, UiScale.scaledSp(designSp, width1080p), 0f)
        }
    }

    @Test
    fun everyTypeTokenDoublesOn4k() {
        for ((name, designSp) in wbTypeDesignSp) {
            assertEquals(name, designSp * 2f, UiScale.scaledSp(designSp, width4k), 0f)
        }
    }

    @Test
    fun everyFixedDpKeepsCalibrationOn1080pAndDoublesOn4k() {
        for ((name, designDp) in fixedDesignDp) {
            assertEquals(name, designDp, UiScale.scaledDp(designDp, width1080p), 0f)
            assertEquals(name, designDp * 2f, UiScale.scaledDp(designDp, width4k), 0f)
        }
    }

    @Test
    fun subtitleSpScalesLikeEveryOtherSize() {
        // Exo 字幕的 26sp：1080p 原样、4K 52sp；与同一块屏上的 26dp 走完全相同的倍率。
        assertEquals(26f, UiScale.scaledSp(26f, width1080p), 0f)
        assertEquals(52f, UiScale.scaledSp(26f, width4k), 0f)
        assertEquals(
            UiScale.scaledDp(26f, width4k),
            UiScale.scaledSp(26f, width4k),
            0f,
        )
    }

    @Test
    fun fontScaleCarriesTheRatioAndKeepsTheUserSetting() {
        // 字号走密度：1080p 上原样（用户设的 1.15 还是 1.15），4K 上再乘 2，与卡片同一套倍率。
        // 不传档位时（默认 1.0）与加档位之前的返回值逐位相同 —— 老调用点不受影响。
        assertEquals(1f, UiScale.scaledFontScale(1f, width1080p), 0f)
        assertEquals(2f, UiScale.scaledFontScale(1f, width4k), 0f)
        assertEquals(1.15f, UiScale.scaledFontScale(1.15f, width1080p), 0f)
        assertEquals(2.3f, UiScale.scaledFontScale(1.15f, width4k), 1e-6f)
        // 与 scaledSp / scaledDp 同源：同一块屏上不会出现三套比例。
        assertEquals(
            UiScale.scaledFontScale(1f, width4k),
            UiScale.ratioFor(width4k),
            0f,
        )
    }

    // ------------------------------------------------------------------ 字号跟着卡片尺寸

    /**
     * 档位映射表（钉住的就是这张表）：
     *
     * | 卡片尺寸 | 很小 XS | 小 SMALL | 中 MEDIUM | 大 LARGE | 很大 XL |
     * | 字号倍率 |  0.88   |   0.94   |   1.00    |   1.06   |  1.12   |
     *
     * 以"中"为 1.00、每档 ±0.06 线性展开：**默认档就是"中"**，乘数必须恰好 1.0，
     * 否则老安装一升级字号就变了。
     */
    @Test
    fun fontScaleFollowsTheCardSizeLadder() {
        assertEquals(0.88f, PosterScale.XS.fontMultiplier, 1e-6f)
        assertEquals(0.94f, PosterScale.SMALL.fontMultiplier, 1e-6f)
        assertEquals(1f, PosterScale.MEDIUM.fontMultiplier, 1e-6f)
        assertEquals(1.06f, PosterScale.LARGE.fontMultiplier, 1e-6f)
        assertEquals(1.12f, PosterScale.XL.fontMultiplier, 1e-6f)
        // 逐档递增、步长恒为 0.06：卡片大一号，字也就大一号，不会出现"大档字反而更小"。
        val ladder = PosterScale.entries.map { it.fontMultiplier }
        for (i in 1 until ladder.size) assertEquals(0.06f, ladder[i] - ladder[i - 1], 1e-6f)
    }

    @Test
    fun defaultCardSizeKeepsTheFontScaleBitForBit() {
        // 默认 = "中"（缺键 / 坏值都落回它），字号倍率 1.0 → 输出与加这个倍率之前逐位相同。
        assertEquals(PosterScale.MEDIUM, PosterScale.from(null))
        assertEquals(PosterScale.MEDIUM, PosterScale.from("NOPE"))
        assertEquals(1f, PosterScale.MEDIUM.fontMultiplier, 0f)
        val tier = PosterScale.MEDIUM.fontMultiplier
        assertEquals(1f, UiScale.scaledFontScale(1f, width1080p, tier), 0f)
        assertEquals(2f, UiScale.scaledFontScale(1f, width4k, tier), 0f)
        assertEquals(1.15f, UiScale.scaledFontScale(1.15f, width1080p, tier), 0f)
        assertEquals(2.3f, UiScale.scaledFontScale(1.15f, width4k, tier), 1e-6f)
        // 与"完全不传档位"的老调用点逐位一致。
        assertEquals(
            UiScale.scaledFontScale(1.15f, width4k),
            UiScale.scaledFontScale(1.15f, width4k, tier),
            0f,
        )
    }

    @Test
    fun cardTierMultipliesOnTopOfTheScreenRatio() {
        // 顺序是**先屏宽倍率、再乘卡片档**：4K + "很大" = 2 × 1.12 = 2.24，不是被档位覆盖成 1.12。
        assertEquals(1.12f, UiScale.scaledFontScale(1f, width1080p, PosterScale.XL.fontMultiplier), 1e-6f)
        assertEquals(2.24f, UiScale.scaledFontScale(1f, width4k, PosterScale.XL.fontMultiplier), 1e-6f)
        assertEquals(1.76f, UiScale.scaledFontScale(1f, width4k, PosterScale.XS.fontMultiplier), 1e-6f)
        assertEquals(1.88f, UiScale.scaledFontScale(1f, width4k, PosterScale.SMALL.fontMultiplier), 1e-6f)
        assertEquals(2.12f, UiScale.scaledFontScale(1f, width4k, PosterScale.LARGE.fontMultiplier), 1e-6f)
        // 系统无障碍字号（1.15）一路留着：屏宽 × 系统字号 × 卡片档三层相乘。
        assertEquals(
            1.15f * 2f * 1.12f,
            UiScale.scaledFontScale(1.15f, width4k, PosterScale.XL.fontMultiplier),
            1e-6f,
        )
    }

    @Test
    fun cardTierOnlyMovesTextNotTheCard() {
        // 同一块屏上，档位只影响字形缩放：卡宽仍然只由 baseWidth × 屏宽倍率决定。
        for (tier in PosterScale.entries) {
            assertEquals(120f, posterWidthDp(PosterScale.MEDIUM, width1080p), 0f)
            assertEquals(240f, posterWidthDp(PosterScale.MEDIUM, width4k), 0f)
            assertEquals(tier.name, 1f, UiScale.ratioFor(width1080p), 0f)
        }
    }

    @Test
    fun cardFontScaleIsSanitisedIntoTheAllowedRange() {
        // 非有限值 / 非正数一律按 1.0：字号倍率一旦是 NaN，整棵树都排不出来。
        assertEquals(1f, UiScale.sanitizeCardScale(Float.NaN), 0f)
        assertEquals(1f, UiScale.sanitizeCardScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, UiScale.sanitizeCardScale(0f), 0f)
        assertEquals(1f, UiScale.sanitizeCardScale(-2f), 0f)
        // 上下界只做防呆：笔误或以后加档不能把全站文字放大到溢出、也不能缩到看不见。
        assertEquals(UiScale.MaxCardFontScale, UiScale.sanitizeCardScale(9f), 0f)
        assertEquals(UiScale.MinCardFontScale, UiScale.sanitizeCardScale(0.1f), 0f)
        // 现在的五档全部落在区间内，一个都不被夹 —— 映射表就是最终生效的字号倍率。
        for (scale in PosterScale.entries) {
            assertEquals(scale.name, scale.fontMultiplier, UiScale.sanitizeCardScale(scale.fontMultiplier), 0f)
        }
    }

    @Test
    fun scaledSpRoundsToTenthOfSp() {
        assertEquals(19f, UiScale.scaledSp(13f, 1400f), 0f) // 13 × 1.4583 = 18.96 → 19.0
        assertEquals(26.9f, UiScale.scaledSp(19f, 1360f), 0f) // 19 × 1.41666 = 26.916 → 26.9
    }

    @Test
    fun nonIntegerRatiosRoundToTenthOfDp() {
        // 1360dp（1360x765 @160dpi 的 4K 笔记本）→ 1.41666x，四舍五入到 0.1dp，
        // 不吐出 192.66666 这种长尾小数。
        assertEquals(192.7f, UiScale.scaledDp(136f, 1360f), 0f)
        assertEquals(170f, UiScale.scaledDp(120f, 1360f), 0f)
    }
}
