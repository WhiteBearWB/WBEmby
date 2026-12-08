package com.whitebear.emby.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whitebear.emby.R
import com.whitebear.emby.ui.components.WbSoftCaption
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType

/** 两张码之间的间距。 */
private val DonateQrGap = 32.dp

/** 每张码的边长占"可用宽 - 间距"的比例（需求：各占可用宽度的约 40%）。 */
private const val DONATE_QR_SIDE_FRACTION = 0.4f

/** 码与它下面那行标签之间的间距。 */
private val DonateQrCaptionGap = 10.dp

/** 顶部文案与码之间的间距。 */
private val DonateTitleGap = 24.dp

/** 取不到有界宽度时的兜底边长（正常走 BoxWithConstraints 的实测宽度）。 */
private val DonateQrSideFallback = 140.dp

/**
 * 「打赏作者」子页：一行文案 + 两张并排的收款码，左边支付宝、右边微信。
 *
 * 严格只有这些内容：没有按钮、没有输入框、**没有任何可聚焦节点**（[Image] 与 [Text] 本身不可聚焦）。
 * 所以整页唯一的焦点落点是标题栏那颗「返回」胶囊；关闭方式（返回胶囊 / BACK 键）全部沿用设置面板
 * 既有的子页机制，见 [SettingsScreen]。
 *
 * 码本身用 [painterResource] 原样画：资源里已经是「码 + 24px 白边」，因此这里不再加白卡、不加边框、
 * 也不做任何模糊或着色 —— ContentScale.Fit 等比缩放，码不会被拉伸。
 */
@Composable
internal fun DonatePage(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "请作者喝杨枝甘露，助力软件更新~",
            style = WbType.Body,
            color = WbColor.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .wbStaggerIn(0),
        )
        Spacer(Modifier.height(DonateTitleGap))

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 边长由实测可用宽度推出来：面板宽度、UI 缩放、字号档位怎么变，两张码都不会溢出。
            // maxWidth 在无界约束下是 Infinity（外面若再套一层可滚动容器就会这样），那就用兜底值。
            val available = if (maxWidth.value.isFinite()) maxWidth else DonateQrSideFallback * 2 + DonateQrGap
            val side = (available - DonateQrGap).coerceAtLeast(0.dp) * DONATE_QR_SIDE_FRACTION
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DonateQrGap, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.Top,
            ) {
                DonateQr(
                    drawableId = R.drawable.ic_donate_alipay,
                    label = "支付宝",
                    side = side,
                    modifier = Modifier.wbStaggerIn(1),
                )
                DonateQr(
                    drawableId = R.drawable.ic_donate_wechat,
                    label = "微信",
                    side = side,
                    modifier = Modifier.wbStaggerIn(2),
                )
            }
        }
    }
}

/** 一张码 + 它下面那行 13sp 次要色标签；两者都不可聚焦。 */
@Composable
private fun DonateQr(
    drawableId: Int,
    label: String,
    side: Dp,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painter = painterResource(drawableId),
            contentDescription = label + " 收款码",
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(side),
        )
        Spacer(Modifier.height(DonateQrCaptionGap))
        Text(
            text = label,
            style = WbSoftCaption,
            color = WbColor.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}
