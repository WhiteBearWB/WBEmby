package com.whitebear.emby.ui.screens.detail

/**
 * 同集（单个剧集条目）的**会话内临时片源覆盖** —— "临时改一集"不再污染整季。
 *
 * 背景：抽屉里改一版原本会立刻写进持久记忆，而记忆键是整季（[com.whitebear.emby.ui.screens.player.TrackMemoryKey]），
 * 所以"只想这一集换成 1080p"会连带把后面每一集都改成 1080p。用户的意图其实是两种：
 *
 *  - **这一次看这一版**（临时）：只写这里，离开详情页就失效（[clear]）；
 *  - **这一季都看这一版**（持久）：C2 之后由"这一季第一次播放"把那一版记进本季记忆
 *    （[com.whitebear.emby.ui.screens.player.SeasonSourceMemory]）；抽屉里再改一版，只有"这一集还没有播放
 *    进度"时才会写成本季记忆（[drawerPickWritesSeasonMemory]），否则仍然只写这里。
 *
 * 为什么放在内存而不是偏好里：它就该随会话消失。落盘会让"上次临时改的那一集"在重启后又活过来，
 * 而用户当时的意图只是"这一次"。键是 itemId（那一集），值是该集的 sourceId —— 与 id 精确命中那一档
 * 完全同义，播放器读走它时和读"详情页这一次的显式选择"是同一条链路。
 *
 * 线程：详情页与播放器在同一个进程里，读写都在主线程；[LinkedHashMap] + @Synchronized 只是兜底
 * （自动连播的 load 也是主线程，但这里不赌这一点）。
 */
internal class SessionSourceOverrides {

    private val byItem = LinkedHashMap<String, String>()

    /** 记下某一集的临时版本；空 itemId / 空 sourceId 一律忽略（不占位、不制造"命中空 id"）。 */
    @Synchronized
    fun put(itemId: String, sourceId: String?): Boolean {
        val item = itemId.trim()
        val source = sourceId?.trim().orEmpty()
        if (item.isEmpty() || source.isEmpty()) return false
        byItem[item] = source
        return true
    }

    /** 这一集的临时版本；没有覆盖时返回 null（调用方回落到持久记忆）。 */
    @Synchronized
    fun get(itemId: String): String? = byItem[itemId.trim()]

    @Synchronized
    fun remove(itemId: String): String? = byItem.remove(itemId.trim())

    /** 会话结束（离开详情页 / 退出播放）：一条覆盖都不该活到下一次。 */
    @Synchronized
    fun clear() {
        byItem.clear()
    }

    @Synchronized
    fun size(): Int = byItem.size

    /** 快照（日志与断言用；外部改不动内部表）。 */
    @Synchronized
    fun snapshot(): Map<String, String> = LinkedHashMap(byItem)
}

/**
 * 进程内的那一份：详情页写、播放器读（[rememberedChoice]）。
 *
 * 单独一个 val 而不是直接塞进 object，是为了让单测能 new 一份干净的 [SessionSourceOverrides]，
 * 用 `clear()` 模拟"离开详情页"，而不必污染全局状态。
 */
internal val episodeSourceOverrides = SessionSourceOverrides()
