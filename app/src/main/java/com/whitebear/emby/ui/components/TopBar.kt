package com.whitebear.emby.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.whitebear.emby.R
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbDimens

/** 顶栏：左 应用名（@string/app_name）· 服务器/用户，右 搜索 / 收藏 / 设置 三个可聚焦按钮。 */
@Composable
fun TopBar(
    serverName: String,
    userName: String,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenFavorites: () -> Unit = {},
    searchFocusRequester: FocusRequester? = null,
    favoritesFocusRequester: FocusRequester? = null,
    settingsFocusRequester: FocusRequester? = null,
) {
    Row(
        modifier = modifier
            .padding(horizontal = WbDimens.ScreenPadH, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WbSoftIconGap),
    ) {
        // 左：品牌名 + "服务器 · 用户"，同一行、同一套字号/颜色。
        Text(stringResource(R.string.app_name), style = WbSoftSectionTitle, color = WbColor.TextPrimary)
        val who = listOfNotNull(
            serverName.takeIf { it.isNotBlank() },
            userName.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        Text(
            who.ifBlank { "未连接" },
            style = WbSoftCaption,
            color = WbColor.TextSecondary,
            maxLines = 1,
        )
        Box(Modifier.weight(1f))
        // 右：三个圆形图标按钮，直径 / 间距 / 图标大小全部取同一组 token。
        WbIconButton(onClick = onOpenSearch, label = "搜索", focusRequester = searchFocusRequester) { tint ->
            SearchGlyph(tint, Modifier.size(WbSoftIconSize))
        }
        WbIconButton(onClick = onOpenFavorites, label = "收藏", focusRequester = favoritesFocusRequester) { tint ->
            HeartGlyph(tint, Modifier.size(WbSoftIconSize))
        }
        WbIconButton(onClick = onOpenSettings, label = "设置", focusRequester = settingsFocusRequester) { tint ->
            SettingsGlyph(tint, Modifier.size(WbSoftIconSize))
        }
    }
}

/** 圆形图标按钮，自绘焦点态。 */
@Composable
fun WbIconButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
    content: @Composable (Color) -> Unit,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = wbSoftSurface(focused)
    Box(
        modifier = modifier
            .size(WbSoftIconButtonSize)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .wbClickable(onClick)
            // 顶栏圆钮也走同一个焦点框（胶囊圆角按控件高度算），挂在缩放图层之前。
            .wbFocusableFrame(focusKey, pill = true, scale = WB_FOCUS_SCALE, focused = focused)
            .wbFocusScale(focused)
            .clip(shape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        content(if (focused) WbColor.TextPrimary else WbColor.TextSecondary)
    }
}
