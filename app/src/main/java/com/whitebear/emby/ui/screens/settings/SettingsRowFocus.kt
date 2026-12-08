package com.whitebear.emby.ui.screens.settings

/**
 * 设置页行内边距与标题间距的数值契约。
 *
 * 设置行的**焦点视觉**已经不再自成一套：它走全站唯一的焦点框入口
 * [com.whitebear.emby.ui.components.wbFocusableFrame]（FocusFrame.kt 的玻璃边），
 * 也就是与卡片 / 按钮 / 抽屉逐像素同一个框 —— 这个文件因此只剩"间距与内边距"这些版面 token。
 */

/**
 * 分节标题（顶部标题栏 / ‹ 返回）到第一行之间的间距：**16dp**。
 *
 * 与行间距同一个值（[com.whitebear.emby.ui.components.WbSoftRowGap]），所以"标题 → 第一行 "
 * 和"行 → 行"在设置页里是同一个节奏，不会出现标题下面空一大块、行与行之间却挤在一起。
 */
internal const val SETTINGS_HEADER_ROW_GAP_DP = 16f

/** 行内左右 / 上下内边距（1080p 校准值）：22 / 16，与 ui/components 的行 token 同值。 */
internal const val SETTINGS_ROW_PAD_H_DP = 22f
internal const val SETTINGS_ROW_PAD_V_DP = 16f
