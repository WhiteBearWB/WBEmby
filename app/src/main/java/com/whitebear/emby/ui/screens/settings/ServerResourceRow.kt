package com.whitebear.emby.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.net.ServerCounts
import com.whitebear.emby.core.net.ServerCountsCache
import com.whitebear.emby.ui.components.WbSoftCardCorner
import com.whitebear.emby.ui.components.WbSoftFill
import com.whitebear.emby.ui.components.WbSoftRowGap
import com.whitebear.emby.ui.theme.WbColor
import com.whitebear.emby.ui.theme.WbType
import java.util.Locale

/** 拿不到数字时的那一笔：一个破折号，不是错误提示（用户要的是"这里现在没有数"，不是一条报错）。 */
private const val DASH = "—"

/** 数值字号上限 = [WbType.Title] 的 26sp：位数没超过三位时就是它，第一位起才往下缩。 */
private const val VALUE_SP_MAX = 26

/** 位数 ≥ 这个值时不再继续缩：15sp 已经能让 `12,345,678` 这类 8 位数落在块内。 */
private const val VALUE_SP_MIN = 15

/**
 * 「服务器」子页里的资源区：三个并排的等宽块（电影 / 剧集 / 总条目）。
 *
 * 四条约束写在这里，改的时候别把它们改掉：
 *  1. **不参与焦点**：三块都没有 focusRequester、没有 clickable，遥控器上下键会从上面那张服务器
 *     信息卡直接跳到下面的「切换服务器」；
 *  2. **只问一次**：进服务器子页时 [LaunchedEffect] 发一次 `GET /emby/Items/Counts`，60s 内的重复
 *     进入（包括"切到别的子页再回来"）由 [ServerCountsCache] 吃掉；
 *  3. **失败不报错**：[ServerCountsCache] 失败回 null，三块同时显示 [DASH]，不弹 toast、不抛异常、
 *     不留空块 —— 三块永远都在，只是数字暂时是那一横；
 *  4. **数字按位数让位**：位数一多就换小一号的 sp（[resourceValueFontSp]），六位数 `123,456` 用 17sp
 *     完整显示，不再被省略号砍掉。缩的只有 `fontSize`：`lineHeight` 仍是 [WbType.Title] 的 32sp、
 *     `letterSpacing` 仍是原样式里的值（未覆盖 = 0），所以三块的**数值行高度**一个像素都没变，
 *     "等宽同高"不依赖这一条也仍然成立。
 *
 * 等宽靠 Row + 每块 `weight(1f)`；同高靠 `height(IntrinsicSize.Min)` + 每块 `fillMaxHeight()`，
 * 有了它「剧集 · N 集」比「电影」那行小字高的时候三块也不会一高一低。块间距与卡片一致
 * （[WbSoftRowGap]），填充 / 圆角复用 [WbSoftFill] / [WbSoftCardCorner]。
 */
@Composable
internal fun ServerResourceRow(session: Session?, modifier: Modifier = Modifier) {
    var counts by remember(session?.apiBase, session?.userId) { mutableStateOf<ServerCounts?>(null) }

    // 进子页时问一次。键带上 apiBase / userId / token：换了服务器或账号就重新问，
    // 同一台服务器 60s 内再进来则由缓存直接回，不再发请求。
    LaunchedEffect(session?.apiBase, session?.userId, session?.token) {
        val live = session ?: return@LaunchedEffect
        counts = ServerCountsCache.counts(
            apiBase = live.apiBase,
            token = live.token,
            userId = live.userId,
            deviceId = live.deviceId,
        )
    }

    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(WbSoftRowGap),
    ) {
        ResourceBlock(
            value = counts?.let { format(it.movieCount) } ?: DASH,
            label = "电影",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        // 顺序即用户口径：电影 → 电视剧（剧的部数）→ 剧集（集的条数）。
        ResourceBlock(
            value = counts?.let { format(it.seriesCount) } ?: DASH,
            label = "电视剧",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        ResourceBlock(
            value = counts?.let { format(it.episodeCount) } ?: DASH,
            label = "剧集",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
    }
}

/** 千分位：一万集和一千集一眼能分出来。 */
private fun format(value: Int): String = String.format(Locale.US, "%,d", value)

/**
 * 位数 = **数字字符数**，千分位逗号不算：`123,456` 是 6 位，不是 7 位。
 * 破折号占位（[DASH]）是 0 位，落在「≤3 位」那一档，用最大字号。
 */
internal fun resourceValueDigits(value: String): Int = value.count { it.isDigit() }

/**
 * 位数 → 数值那一行的字号（sp）。
 *
 * ≤3 位 [VALUE_SP_MAX]（= [WbType.Title] 的 26sp）；4 位 22、5 位 19、6 位 17、≥7 位 [VALUE_SP_MIN]。
 *
 * 为什么是手写阶梯而不是 `autoSize`：块内可用宽度是固定的（面板 46% 屏宽 − 两侧留白 − 三块
 * 间距后每块约 95dp 的文字宽），不同位数需要的字号是**可算的**；阶梯写死之后字号只跟内容有关、
 * 不跟测量时机有关，同一组数字在任何一档卡片尺寸（字号档）/ 屏宽倍率下都是同一个比例关系，也不会出现
 * 三块各自缩到不同字号（三块的字号都由各自位数决定，边界规则同步）。
 */
internal fun resourceValueFontSp(digits: Int): Int = when {
    digits <= 3 -> VALUE_SP_MAX
    digits == 4 -> 22
    digits == 5 -> 19
    digits == 6 -> 17
    else -> VALUE_SP_MIN
}

/** 一块：数值大字在上、标签小字在下；没有焦点与点击，只是画出来的三块之一。 */
@Composable
private fun ResourceBlock(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(WbSoftCardCorner))
            .background(WbSoftFill)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            value,
            // 只改 fontSize：lineHeight / fontWeight / letterSpacing 全按 WbType.Title 走，
            // 所以换档只影响横向占位，纵向高度三块仍然一模一样。
            style = WbType.Title.copy(fontSize = resourceValueFontSp(resourceValueDigits(value)).sp),
            color = WbColor.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            label,
            style = WbType.BodySmall,
            color = WbColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
