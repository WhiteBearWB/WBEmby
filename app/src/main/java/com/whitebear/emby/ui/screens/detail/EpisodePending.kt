package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.MediaSourceDto

/**
 * 「剧集：焦点只移动、按 OK 才选中、再按一次才播放」的**纯状态机**：
 * 没有 Android、没有 Compose、没有仓库调用。
 *
 * 两条规则都收敛在这里：
 *  - **焦点移动只移动焦点**（[episodePendingOnFocus] 原样返回上一次的选中态），
 *    所以在集之间来回挪焦点既不会选中，也不会把下方抽屉切走；
 *  - **按 OK 才选中**（[episodePressOnOk] 第一次 play = false，一个播放请求都不发），
 *    同一集再按一次才开播（play = true）。
 *
 * 于是"焦点移动会不会偷偷选中""第一次 OK 会不会冒出播放请求"都是可以直接断言的布尔值，
 * 不需要真机去数播放器开了几次。
 */

/**
 * 选中的那一集（＝待播：集卡片画选中描边 +「待播」角标，三列抽屉切到这一集的片源）。
 *
 * @param itemId 那一集的 id（抽屉写入选择、开播、日志都用它）。
 * @param seasonId 它属于哪一季 —— 选中态只在自己那一季里成立，换季就清空（需求第 6 条）。
 */
internal data class EpisodePending(
    val itemId: String,
    val seasonId: String?,
)

/**
 * 一次 OK 的结果。
 *
 * @param pending 按键之后的选中态（第一次写进来、第二次保持原样）。
 * @param play **是不是要真的开播**。第一次 OK 一定是 false —— 这就是"选中不等于播放"的证据。
 */
internal data class EpisodePress(
    val pending: EpisodePending,
    val play: Boolean,
)

/**
 * 焦点落到某一集：**只改焦点，不改选中态** —— 原样返回 [previous]。
 *
 * 这是需求第 1 条（焦点移动只改变焦点）的唯一实现点：选中只可能来自 [episodePressOnOk]。
 * 参数 [focusedItemId] 只为把契约写进签名（"焦点落到的是哪一集"），实现上不读它 ——
 * 一旦有人在这里动手脚，单测会立刻看到"焦点变化产生了选中态"。
 */
internal fun episodePendingOnFocus(previous: EpisodePending?, focusedItemId: String?): EpisodePending? = previous

/**
 * 在某一集上按下 OK：
 *
 * - 这一集已经是**选中**的那一集 → 开播（play = true，第二次 OK，与改动前一致）；
 * - 其余情况（第一次按、或按的是别的集）→ 只把它选中（play = false，**一个播放请求都不发**）。
 *
 * 焦点在哪一集不参与判定：焦点移到别的集只是移动焦点，选中的仍然是上一次按 OK 的那一集（需求第 4 条）。
 */
internal fun episodePressOnOk(
    previous: EpisodePending?,
    pressedItemId: String,
    seasonId: String?,
): EpisodePress =
    if (previous != null && previous.itemId == pressedItemId) {
        EpisodePress(previous, play = true)
    } else {
        EpisodePress(EpisodePending(pressedItemId, seasonId), play = false)
    }

/**
 * 换季：选中态只属于它自己那一季 —— 不清掉的话切走再切回来它会自己复活（需求第 6 条）。
 *
 * 换条目由页面按 itemId 重建状态（整份 [EpisodePending] 不会跨条目复用）。
 */
internal fun episodePendingAfterSeasonChange(previous: EpisodePending?, seasonId: String?): EpisodePending? =
    previous?.takeIf { it.seasonId == seasonId }

/**
 * 抽屉当前操作的 itemId —— 选择写到这个 id 上，开播时播放器读的也是这个 id。
 *
 * 有选中集就是它，**不看焦点在哪里**：焦点离开集列表去抽屉或按钮行时，抽屉保持这一集的片源，
 * 不会跳回默认（需求第 5 条）。只有没有选中集时才回落到主按钮的目标条目。
 */
internal fun drawerOwnerItemId(pending: EpisodePending?, fallbackItemId: String?): String? =
    pending?.itemId ?: fallbackItemId

/** 待播集的数据还在路上时片源列显示这一行（不是"暂无片源"：那会读成"这一集没有片源"）。 */
internal const val DRAWER_SOURCE_LOADING = "读取中…"

/** 集卡片上的待播角标文案。 */
internal const val EPISODE_PENDING_BADGE = "待播"

/**
 * 抽屉片源列此刻的展示决策。
 *
 * @param itemId 这一份数据属于哪一条（= [drawerOwnerItemId] 的结果）。
 * @param sourceCount 已知的片源数量；PlaybackInfo 还没到手 = 0。
 * @param label 片源列的列头文案。
 * @param pending 这一份数据是不是待播集的（false = 跟当前条目一致）。
 */
internal data class DrawerSourceView(
    val itemId: String?,
    val sourceCount: Int,
    val label: String,
    val pending: Boolean,
)

/**
 * 给定（抽屉操作的条目、待播集、有没有 PlaybackInfo、抽屉当前选择）→ 片源列该显示什么。
 *
 * @param sources null = 这一条的 PlaybackInfo 还没取到（列头写"读取中…"，而不是空列表式的"暂无片源"）。
 * @param selection 抽屉当前选择：[DrawerSelection.source] 是哪一版。
 */
internal fun drawerSourceView(
    ownerItemId: String?,
    pendingItemId: String?,
    sources: List<MediaSourceDto>?,
    selection: DrawerSelection,
): DrawerSourceView {
    val pending = ownerItemId != null && ownerItemId == pendingItemId
    if (ownerItemId == null) return DrawerSourceView(null, 0, DRAWER_NO_SOURCE, pending = false)
    if (sources == null) return DrawerSourceView(ownerItemId, 0, DRAWER_SOURCE_LOADING, pending)
    return DrawerSourceView(
        itemId = ownerItemId,
        sourceCount = sources.size,
        label = sources.getOrNull(selection.source)?.let { sourceLabel(it) } ?: DRAWER_NO_SOURCE,
        pending = pending,
    )
}

/** 这一集是不是待播集（集卡片的选中描边 / 待播角标只看这一个判定）。 */
internal fun isEpisodePending(itemId: String, pending: EpisodePending?): Boolean =
    pending?.itemId == itemId

/**
 * 有「待播集」时大按钮的文案：直接点名会播哪一集，用户不必再猜按钮到底认谁。
 * 集号缺失（服务器没给 indexNumber）就退回中性的「播放」。
 */
internal fun pendingPlayButtonLabel(indexNumber: Int?): String {
    val number = indexNumber ?: 0
    return if (number > 0) "播放第 " + number + " 集" else "播放"
}

/** 开播日志里的 片源=… ：知道名字写名字，只知道 id 写 id，什么都不知道写"默认"。 */
internal fun playSourceLabel(name: String?, id: String?): String {
    val label = name?.takeIf { it.isNotBlank() && it != DRAWER_NO_SOURCE && it != DRAWER_SOURCE_LOADING }
    if (label != null) return label
    return id?.takeIf { it.isNotBlank() } ?: "默认"
}

/**
 * 剧集待播：itemId=… sources=N 片源=<当前> 来源=选中|抽屉
 *
 * 来源=选中：用户刚按 OK 选中这一集（抽屉刚切到它的数据）；来源=抽屉：用户在这一集的片源列里改了一版。
 */
internal fun episodePendingLogLine(
    itemId: String,
    sourceCount: Int,
    sourceLabel: String,
    origin: String,
): String = "剧集待播：itemId=" + itemId + " sources=" + sourceCount + " 片源=" + sourceLabel + " 来源=" + origin

/** 剧集开播：itemId=… 片源=… */
internal fun episodePlayLogLine(itemId: String, sourceLabel: String): String =
    "剧集开播：itemId=" + itemId + " 片源=" + sourceLabel
