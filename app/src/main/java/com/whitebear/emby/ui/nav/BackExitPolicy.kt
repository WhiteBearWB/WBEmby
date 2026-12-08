package com.whitebear.emby.ui.nav

/**
 * 首页「再按一次返回退出」的判定窗口（毫秒）：第一次按返回只弹提示，这段时间内**再按一次**才真退出。
 *
 * 2 秒是需求里给的档：用户从"看到提示"到"手回到返回键"要一个来回，比它短会出现"明明确认了却没退"，
 * 比它长则提示已经消失、用户以为要重新按；同时它和首页既有 toast 的 TOAST_MS（2200ms，
 * `ui/screens/home/HomeScreen.kt`）几乎同长，所以"提示亮着 == 还可以退出"这句话在屏幕上读得出来。
 *
 * 区间取**左闭右开**：恰好在第 2000ms 这一刻按下算超时（= 重新只弹提示），因为"2 秒内"就是这个意思，
 * 也让 [stateAfter] 的边界只有一种解释（见 BackExitPolicyTest 里 1999 / 2000 那两条）。
 */
internal const val BackExitWindowMs = 2_000L

/** 提示文案：只有一个按钮能按——再按一次返回。 */
internal const val BackExitHint = "再按一次返回退出"

/**
 * 一次返回按下的判定结果。
 *
 * @property showHint 这一次要弹提示（并且**不退出**）。
 * @property exit 这一次要真的退出应用。
 * @property nextFirstPressAtMs 下一次判定要回填的"第一次按下时刻"：弹提示时记下这一次的 `nowMs`，
 *   退出时清空——所以调用方只需要**一个** `Long?` 变量，状态不会出现"提示亮着但窗口已过期"这种
 *   两个变量各说一套的中间态。
 */
internal data class BackExitState(
    val showHint: Boolean,
    val exit: Boolean,
    val nextFirstPressAtMs: Long?,
)

/**
 * 首页返回二次确认的**唯一判定**：纯函数，不碰 Compose、不碰导航库、不碰时钟（时间由调用方传入）。
 *
 * 三条规则，正好是需求里的三句话：
 *
 *  1. 没有上一拍（`firstPressAtMs == null`）→ 这一次是**首次**：弹提示，记下时刻；
 *  2. 上一拍在窗口内（`nowMs - firstPressAtMs ∈ [0, BackExitWindowMs)`）→ **2 秒内第二次**：退出，
 *     并把状态清空（"退出时不要留提示状态"）；
 *  3. 上一拍已过期（或时间倒退，见下）→ 当作**新的首次**：只弹提示，不退出。
 *
 * 时间倒退（`nowMs < firstPressAtMs`，换时钟 / 时基被改写）落进第 3 条而不是第 2 条：宁可多弹一次
 * 提示，也不能因为一个负数差值把应用退掉。
 */
internal object BackExitPolicy {

    fun stateAfter(nowMs: Long, firstPressAtMs: Long? = null): BackExitState {
        val withinWindow = firstPressAtMs != null &&
            nowMs - firstPressAtMs in 0L until BackExitWindowMs
        return if (withinWindow) {
            BackExitState(showHint = false, exit = true, nextFirstPressAtMs = null)
        } else {
            BackExitState(showHint = true, exit = false, nextFirstPressAtMs = nowMs)
        }
    }
}
