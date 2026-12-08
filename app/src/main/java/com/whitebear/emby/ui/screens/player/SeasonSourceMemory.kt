package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaSourceDto

/**
 * C2：本季版本记忆的**写入时机** —— 某一季**第一次播放**时，把那一场实际用的片源记下来（纯逻辑，可单测）。
 *
 * 用户的两种意图在这里被彻底分开：
 *  - **单集微调**（抽屉里换一版）：只写 [com.whitebear.emby.ui.screens.detail.SessionSourceOverrides]，
 *    只影响那一次播放，离开详情页就失效；
 *  - **本季偏好**：这一季第一次播放时，把当次真正开播的那一版写进本季的持久记忆
 *    （[TrackMemoryKey] 同季共享，id + 画质 + 分辨率 + 稳定序号 + 标签，见 [SourceMemory]）。
 *
 * 为什么"只写一次、之后不再自动覆盖"：跨集自动连播每一集都会走一遍 load()，如果每场都写，记忆里的
 * id 会被后一集的 id 反复覆盖（每集的 media source id 都不同），记忆就只剩"最后一集"的含义。写一次
 * 之后它代表"这一季第一次播放的那一版"，语义稳定；本季已经有记忆时一律不动 —— 那是用户的偏好。
 *
 * 刻意**不**写的情况：
 *  - 本季已经有版本记忆（[TrackPick.sourceMemory] 非空）—— 自动判定不许覆盖用户的偏好；
 *  - 这一场的版本是"同集临时改"带过来的（[firstPlaybackWrite] 的 `sessionPick`）—— 用户当时的意图是
 *    "只看这一次"，把它写成本季记忆等于把临时改悄悄升级成整季改；
 *  - 没有片源 / 没有记忆键（列表为空、下标越界、条目脏数据）—— 没有可记的东西。
 */
internal object SeasonSourceMemory {

    /** 一次写入：写回后的整串 `trackMemory` + 记下来的那一条（日志与断言用）。 */
    data class Write(val trackMemory: String, val memory: SourceMemory)

    /**
     * 这一场要不要写本季记忆（判定见类注释）。
     *
     * @param raw 当前的 `trackMemory` 整串（写回时在它上面 put 一条，音轨/字幕那些位原样保留）。
     * @param key 记忆键（同一季共享；空白 = 不写）。
     * @param existing 这一季现在这条记忆；null = 没有。
     * @param sources 这一场最终那份 PlaybackInfo 的 mediaSources —— **未换序**，[pickedIndex] 就在这个坐标系里。
     * @param pickedIndex 这一场实际开播的那一版在 [sources] 里的下标。
     * @param sessionPick 这一场的版本是"同集临时改"带过来的（只看这一次，不写持久记忆）。
     * @return null = 不写。
     */
    fun firstPlaybackWrite(
        raw: String?,
        key: String,
        existing: TrackPick?,
        sources: List<MediaSourceDto>,
        pickedIndex: Int,
        sessionPick: Boolean = false,
    ): Write? {
        if (key.isBlank() || sessionPick) return null
        if (existing?.sourceMemory?.isEmpty == false) return null
        val memory = sourceMemoryOf(sources, pickedIndex) ?: return null
        val previous = existing ?: TrackPick()
        val next = previous.withSourceMemory(memory)
        if (next == previous) return null
        return Write(TrackMemoryCodec.put(raw, key, next), memory)
    }

    /** 固定格式：`版本记忆：本季首次播放已记住 key=… 片源=…（之后不再自动覆盖）`。 */
    fun line(key: String, memory: SourceMemory): String =
        "版本记忆：本季首次播放已记住 key=" + key + " 片源=" + memory.describe + "（之后不再自动覆盖）"
}
