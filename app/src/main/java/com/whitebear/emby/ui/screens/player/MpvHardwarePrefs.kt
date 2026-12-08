package com.whitebear.emby.ui.screens.player

import android.content.Context
import android.content.SharedPreferences
import com.whitebear.emby.core.net.WbLog

/**
 * [MpvHardwareMemory] 的落盘位置（一条 String，SharedPreferences）。
 *
 * 为什么不用 DataStore 里的偏好：那需要往 [PlaybackPrefs] 加字段（本单的改动范围只有 ui/screens/player
 * 与 test 目录），而这条记忆的性质也不同 —— 它是**设备测量结论**，不是用户偏好：用户改不了它、
 * 换 mpv 版本 / 换方案表 / 换设备才作废（装新包不作废，见 [MpvHardwareMemory] 的版本戳）、清缓存就该重探。
 * 仓库里同类的"设备级、非用户偏好"状态已经有先例
 * （ui/theme/UiAppearance.kt、ui/screens/detail/PlaybackOptionsState.kt 都用 SharedPreferences）。
 *
 * 版本戳失效与 clear 都在 [MpvHardwareMemory] 里判定，这里只负责读写一条字符串：写入失败只留一行
 * 日志，绝不影响播放。
 */
internal object MpvHardwarePrefs {

    const val FILE = "wb_mpv_hardware"

    const val KEY = "hardware_memory"

    private const val TAG = "Player"

    /** 读原始条目（解析/失效判定都在 [MpvHardwareMemory]，这里不解释内容）。 */
    fun read(context: Context): String? = runCatching {
        store(context).getString(KEY, null)
    }.getOrNull()

    /** 写一条记忆（[MpvHardwareMemory.encode] 的产物）。失败只留一行日志。 */
    fun write(context: Context, encoded: String) {
        runCatching { store(context).edit().putString(KEY, encoded).apply() }.onFailure { throwable ->
            WbLog.warn(TAG, "mpv 硬件档：结论写入失败（" + throwable.javaClass.simpleName + "），本次不影响播放")
        }
    }

    /**
     * 「重新探测」的入口：清掉本机结论，下一次播放重新走硬件探测。
     *
     * 两条通道都会走到这里：换阶梯/换 mpv 版本/换设备（版本戳失效，无需调用 —— 那条是
     * [MpvHardwareMemory.judge] 自动作废；装新包**不在**其中），以及"硬件档这一次真的出画面了"的自愈 /
     * 将来界面上的那个手动开关。
     */
    fun clear(context: Context) {
        runCatching { store(context).edit().remove(KEY).apply() }.onFailure { throwable ->
            WbLog.warn(TAG, "mpv 硬件档：清除结论失败（" + throwable.javaClass.simpleName + "）")
        }
    }

    private fun store(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
