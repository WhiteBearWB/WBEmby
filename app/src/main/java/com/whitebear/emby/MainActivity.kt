package com.whitebear.emby

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.ui.nav.AppNav
import com.whitebear.emby.ui.nav.Routes
import com.whitebear.emby.ui.theme.WhiteBearTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (BuildConfig.DEBUG && (handleDebugLogin(intent) || handleDebugSurface(intent))) return
        val debugPlayRoute = if (BuildConfig.DEBUG) debugPlayerRoute(intent) else null
        setContent {
            WhiteBearTheme {
                AppNav(initialRoute = debugPlayRoute)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG && (handleDebugLogin(intent) || handleDebugSurface(intent))) return
        if (BuildConfig.DEBUG && isDebugPlayLink(intent)) {
            // launchMode="singleTask": an already running task receives the link here, so re-enter
            // through onCreate to start the nav graph on the requested player destination.
            setIntent(intent)
            recreate()
        }
    }

    /**
     * Debug-only helper used by the automated device acceptance run:
     * `adb shell am start -a android.intent.action.VIEW -d "whitebear://login?server=...&user=...&pass=..."`
     * It only exists in debug builds (see app/src/debug/AndroidManifest.xml) and performs a real login,
     * then relaunches so the persisted session drives the normal navigation.
     */
    /** Debug-only: `whitebear://surface?mode=texture` switches how libmpv's surface is composited. */
    private fun handleDebugSurface(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (data.scheme != "whitebear" || data.host != "surface") return false
        val mode = data.getQueryParameter("mode") ?: return false
        lifecycleScope.launch {
            runCatching { ServiceLocator.prefsStore.update { it.copy(mpvSurfaceMode = mode) } }
            android.util.Log.w("WBEmby", "debug: mpvSurfaceMode=" + mode)
        }
        return true
    }

    /** Debug-only: is this a `whitebear://play?...` link? (no parsing, no logging) */
    private fun isDebugPlayLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        return data.scheme == "whitebear" && data.host == "play"
    }

    /**
     * Debug-only helper used by the automated device run:
     * `adb shell am start -a android.intent.action.VIEW -d "whitebear://play?item=...&resume=...&title=..."`
     * It maps the link onto the existing player route so the app opens the player directly instead of
     * depending on remote-control timing. Returns null when this is not a play link.
     */
    private fun debugPlayerRoute(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme != "whitebear" || data.host != "play") return null
        val item = data.getQueryParameter("item")
        if (item.isNullOrBlank()) {
            android.util.Log.w("Player", "debug deep link：忽略 play（缺少 item 参数）")
            return null
        }
        val seconds = data.getQueryParameter("resume")?.toDoubleOrNull() ?: 0.0
        val title = data.getQueryParameter("title")
        val ticks = (seconds * 10_000_000L).toLong()
        android.util.Log.i(
            "Player",
            "debug deep link：直接播放 item=" + item + " resume=" + seconds + "s" +
                if (title.isNullOrBlank()) "" else " title=" + title,
        )
        return Routes.player(item, ticks)
    }

    private fun handleDebugLogin(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (data.scheme != "whitebear" || data.host != "login") return false
        val server = data.getQueryParameter("server") ?: return false
        val user = data.getQueryParameter("user") ?: return false
        val pass = data.getQueryParameter("pass") ?: return false
        lifecycleScope.launch {
            runCatching { ServiceLocator.repository.login(server, user, pass) }
            startActivity(
                Intent(this@MainActivity, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
                }
            )
            finish()
        }
        return true
    }
}