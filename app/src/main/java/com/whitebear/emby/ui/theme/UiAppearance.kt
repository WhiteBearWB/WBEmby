package com.whitebear.emby.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 一组"背景层"色阶：**只有背景与卡片底四级**。
 *
 * 刻意不含强调色（[WbColor.Accent] / [WbColor.Progress]）、文字三级、焦点环与
 * 白底黑字选中面 —— 那些是**冻结**的全站配色契约，主题预设一个都不许碰。
 */
data class WbPalette(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
)

/**
 * 主题预设：只把背景与卡片底的色阶换成另一个色相，明暗关系（bg < surface < surface2 < surface3）
 * 与改动前完全一致，所以"白字压在深底上"的对比、焦点环 65% 白、白底黑字选中态全部原样生效。
 *
 * 枚举名同时是落盘值，不要改（见 [UiAppearanceStore.THEME_PRESET]）。
 */
enum class ThemePreset(val label: String, val palette: WbPalette) {
    /** 改动前的色阶，逐位相同：没切过主题的安装看到的每一个像素都不变。 */
    DARK(
        "默认深色",
        WbPalette(
            bg = Color(0xFF07090C),
            surface = Color(0xFF12161C),
            surface2 = Color(0xFF1B2129),
            surface3 = Color(0xFF222A35),
        ),
    ),

    /** 冷黑：背景压得更暗、偏蓝，卡片底带一点冷灰。 */
    COOL(
        "冷黑",
        WbPalette(
            bg = Color(0xFF04070E),
            surface = Color(0xFF0E1622),
            surface2 = Color(0xFF16202D),
            surface3 = Color(0xFF1D2836),
        ),
    ),

    /** 暖黑：背景偏棕，卡片底带一点暖褐，久看不刺眼。 */
    WARM(
        "暖黑",
        WbPalette(
            bg = Color(0xFF0B0806),
            surface = Color(0xFF1A1411),
            surface2 = Color(0xFF241D18),
            surface3 = Color(0xFF2E261F),
        ),
    ),
    ;

    companion object {
        /** 持久化字符串 → 预设；认识不出的值退回 [DARK]，坏数据不会把界面钉在一个不存在的色阶上。 */
        fun from(value: String?): ThemePreset = entries.firstOrNull { it.name == value } ?: DARK
    }
}

/**
 * 界面外观偏好：主题预设 / 播放器状态显示（时间、网速）。默认全部是"和改动前一样"。
 *
 * 这里**没有字号**：字号没有独立设置项，直接由「卡片尺寸」档推导
 * （[PosterScale.fontMultiplier] → [UiScale.scaledFontScale]），卡片做大字跟着做大。
 */
data class UiAppearance(
    val themePreset: ThemePreset = ThemePreset.DARK,
    /** 播放器右上角显示当前时间（HH:mm）。默认关。 */
    val showClock: Boolean = true,
    /** 播放器右上角显示实时码率。默认关。 */
    val showSpeed: Boolean = true,
)

/**
 * 界面外观偏好的落盘与广播。
 *
 * 为什么单独一个文件而不是塞进 [com.whitebear.emby.core.data.PlaybackPrefs]：那一层是播放/网络
 * 的偏好契约（键名与默认值被设备日志和单测钉住），而这一批是**纯界面**偏好 —— 主题、播放器
 * 上画不画信息。两者生命周期不同（外观改完当场生效，播放偏好多数"下一场播放生效"），分开存也保证了
 * 新增外观键一个都不会改动既有 prefs 的读写路径。
 *
 * 存储用 SharedPreferences 而不是 DataStore：外观要在 [WhiteBearTheme] 的**第一帧之前**就位，
 * 同步读一次比再起一条协程链简单；写是 `apply()`，不阻塞主线程。
 */
object UiAppearanceStore {
    /** 落盘键：主题预设（[ThemePreset] 的枚举名）。 */
    const val THEME_PRESET = "appearance.theme_preset"

    /** 落盘键：播放器右上角显示时间。 */
    const val SHOW_CLOCK = "player.show_clock"

    /** 落盘键：播放器右上角显示网速。 */
    const val SHOW_SPEED = "player.show_speed"

    private const val FILE = "wb_ui_appearance"

    private val state = MutableStateFlow(UiAppearance())

    /** null = 还没绑定过 Context（单测 / Preview）：此时只改内存，不落盘。 */
    @Volatile
    private var prefs: SharedPreferences? = null

    val appearance: StateFlow<UiAppearance> = state

    /** 幂等：同一个进程里第一个用到外观的组合把它绑上，之后每次调用都是纯读。 */
    fun bind(context: Context): StateFlow<UiAppearance> {
        if (prefs == null) {
            val store = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            prefs = store
            state.value = decode(store)
        }
        return state
    }

    /** 改一项并立即落盘；值没变就一个字节都不写。 */
    fun update(transform: (UiAppearance) -> UiAppearance) {
        val before = state.value
        val next = transform(before)
        if (next == before) return
        state.value = next
        val store = prefs ?: return
        store.edit()
            .putString(THEME_PRESET, next.themePreset.name)
            .putBoolean(SHOW_CLOCK, next.showClock)
            .putBoolean(SHOW_SPEED, next.showSpeed)
            .apply()
    }

    /** 缺键（老安装 / 首次启动）一律落到 [UiAppearance] 的默认值，即改动前的界面。 */
    fun decode(store: SharedPreferences): UiAppearance = UiAppearance(
        themePreset = ThemePreset.from(store.getString(THEME_PRESET, null)),
        showClock = store.getBoolean(SHOW_CLOCK, true),
        showSpeed = store.getBoolean(SHOW_SPEED, true),
    )
}

/**
 * 当前界面外观偏好。ServiceLocator 那一路之外**唯一**的外观读取入口，
 * 所以主题、设置页、播放器读到的永远是同一份。
 */
@Composable
fun rememberUiAppearance(): UiAppearance {
    val context = LocalContext.current
    val flow = remember(context) { UiAppearanceStore.bind(context) }
    return flow.collectAsState().value
}
