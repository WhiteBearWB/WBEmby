package com.whitebear.emby.ui.screens.player

/**
 * 面板分段的名字与顺序。
 *
 * 抽成纯对象只为一件事：这个顺序是需求原文，而它一旦被改乱（比如音轨又被挪进设置页、或者"播放微调"
 * 又跑回字幕列表下面），面板照样能编译、能滚、能在真机上打开 —— 错的是"用户找不到那一行"。
 *
 * B 之前的结构是「字幕（全部轨道）→ 音轨（全部轨道）→ 播放微调」，字幕一多，倍速/步长/缩放/延迟就被
 * 推到滚动区底下。现在的结构是**两层**：
 *
 *  主面板（[mainSections]）      播放微调（各项动作）→ 轨道（两行折叠入口）
 *  字幕二级页（[SECTION_SUBTITLE]） 关闭字幕 + 全部字幕轨
 *  音轨二级页（[SECTION_AUDIO]）    全部音轨
 *
 * 于是"一进面板就能到播放微调"不是靠滚动位置凑出来的：播放微调就是主面板的第一段，落点就在它的第一行。
 * 轨道多不多只影响二级页自己的滚动，不再挤占主面板。
 */
internal object TrackPanelLayout {

    const val SECTION_TUNING = "调整项"
    /** 主面板里那一小段：只剩"字幕 / 音轨"两行折叠入口。 */
    const val SECTION_TRACKS = "字幕与音轨"
    const val SECTION_SUBTITLE = "字幕"
    const val SECTION_AUDIO = "音轨"

    /** 字幕二级页里的"关掉字幕"那一行。 */
    const val SUBTITLE_OFF = "关闭字幕"
    /** 没有字幕轨时的说明（不是一行可选项）。 */
    const val NO_SUBTITLE_TRACKS = "无字幕轨"
    const val NO_AUDIO_TRACKS = "无音轨"

    /** 面板顶栏：三段名字并列，改分区就跟着改。 */
    const val TITLE = "播放调整"

    /** 主面板实际画出来的分段标题，按绘制顺序。二级页各自只有一段（字幕页 / 音轨页）。 */
    fun mainSections(): List<String> = listOf(SECTION_TRACKS, SECTION_TUNING)

    /** 二级页的标题：字幕页 / 音轨页各自一段。 */
    fun pageTitle(subtitles: Boolean): String = if (subtitles) SECTION_SUBTITLE else SECTION_AUDIO
}
