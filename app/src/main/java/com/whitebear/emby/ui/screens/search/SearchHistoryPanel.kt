package com.whitebear.emby.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whitebear.emby.ui.components.WB_SOFT_FOCUS_SCALE
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.components.WbSoftTint
import com.whitebear.emby.ui.components.wbClickable
import com.whitebear.emby.ui.components.wbFocusScale
import com.whitebear.emby.ui.components.wbFocusableFrame
import com.whitebear.emby.ui.components.wbSoftSurface
import com.whitebear.emby.ui.theme.WbColor

/** 历史行高 / 行间留白 / 圆角：跟搜索页左栏的键盘按键同档（34dp 键面上的小控件）。 */
private val HistoryRowHeight = 30.dp
private val HistoryGap = 4.dp
private val HistoryCorner = 8.dp

/**
 * 搜索历史（C3）：贴在搜索框**下方**，只在输入框为空时出现。
 *
 * 一行一条：左侧整块点一下就搜（[onPick]），右侧「✕」只删这一条（[onDelete]），表头右侧「清空」
 * 一次删光（[onClear]）。最多 [com.whitebear.emby.core.data.SEARCH_HISTORY_MAX] 条、最新的在最前，
 * 排序与去重由 core/data 的 pushSearchHistory 负责，这里只按传进来的顺序画。
 *
 * 高度由调用方给的槽位决定（见 SearchScreen 里的 weight(1f, fill = false)）：20 条放不下时这块自己
 * 纵向滚动，绝不把下面的键盘挤出面板 —— 键盘是这一页唯一的输入手段。
 */
@Composable
fun SearchHistoryPanel(
    terms: List<String>,
    onPick: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(HistoryRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("最近搜索", style = WbSoftCaption, color = WbColor.TextTertiary)
            Spacer(Modifier.weight(1f))
            HistoryChip(label = "清空", onClick = onClear, strong = true)
        }
        Spacer(Modifier.height(HistoryGap))
        // 这一列是面板里最后一个子项：父级给的是"键盘之外剩下的高度"，超出就滚动。
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(HistoryGap),
        ) {
            terms.forEach { term ->
                HistoryRow(term = term, onPick = onPick, onDelete = onDelete)
            }
        }
    }
}

/** 一条历史：左半区点击即搜，右半区「✕」删掉这一条。 */
@Composable
private fun HistoryRow(term: String, onPick: (String) -> Unit, onDelete: (String) -> Unit) {
    val shape = RoundedCornerShape(HistoryCorner)
    var focused by remember(term) { mutableStateOf(false) }
    val focusKey = remember { Any() }
    Row(
        Modifier.fillMaxWidth().height(HistoryRowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .onFocusChanged { focused = it.isFocused }
                .wbClickable { onPick(term) }
                // 统一焦点框（与其它页面同一圈玻璃边），排在缩放图层之前。
                .wbFocusableFrame(focusKey, HistoryCorner, WB_SOFT_FOCUS_SCALE, focused)
                .wbFocusScale(focused, scale = WB_SOFT_FOCUS_SCALE)
                .clip(shape)
                // 未选中是透明的（历史整块已经压在白色 8% 的分栏底上，再叠一层会糊成一片）。
                .background(wbSoftSurface(focused, idle = Color.Transparent))
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                term,
                style = WbSoftCaption,
                color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        HistoryChip(label = "✕", onClick = { onDelete(term) })
    }
}

/** 历史行里的小方按钮（「清空」/「✕」），焦点视觉与左栏键盘按键同一套。 */
@Composable
private fun HistoryChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    strong: Boolean = false,
) {
    val shape = RoundedCornerShape(HistoryCorner)
    var focused by remember { mutableStateOf(false) }
    val focusKey = remember { Any() }
    val bg = wbSoftSurface(focused, idle = if (strong) WbSoftTint else Color.Transparent)
    Box(
        modifier
            .height(HistoryRowHeight)
            .onFocusChanged { focused = it.isFocused }
            .wbClickable(onClick)
            // 同上面那条历史记录：框排在缩放图层之前（测量节点要在缩放层外面）。
            .wbFocusableFrame(focusKey, HistoryCorner, WB_SOFT_FOCUS_SCALE, focused)
            .wbFocusScale(focused, scale = WB_SOFT_FOCUS_SCALE)
            .clip(shape)
            .background(bg)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = WbSoftCaption,
            color = if (focused) WbColor.TextPrimary else WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}
