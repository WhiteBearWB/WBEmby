// Thin adapter that keeps the player code on one stable API while the native side comes from the
// open-source Maven artifact `dev.jdtech.mpv:libmpv` (mpv-android JNI wrapper, Apache-2.0/MPL-2.0
// licensed, published with sources). No third-party binaries are vendored into this project.
package `is`.xyz.mpv

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import java.util.concurrent.CopyOnWriteArrayList

object MPVLib {

    interface EventObserver {
        fun eventProperty(property: String)
        fun eventProperty(property: String, value: Long) = eventProperty(property)
        fun eventProperty(property: String, value: Double) = eventProperty(property)
        fun eventProperty(property: String, value: Boolean) = eventProperty(property)
        fun eventProperty(property: String, value: String) = eventProperty(property)
        fun event(eventId: Int) = Unit
    }

    interface LogObserver {
        fun logMessage(prefix: String, level: Int, text: String)
    }

    object MpvFormat {
        const val MPV_FORMAT_NONE = 0
        const val MPV_FORMAT_STRING = 1
        const val MPV_FORMAT_OSD_STRING = 2
        const val MPV_FORMAT_FLAG = 3
        const val MPV_FORMAT_INT64 = 4
        const val MPV_FORMAT_DOUBLE = 5
        const val MPV_FORMAT_NODE = 6
    }

    object MpvEvent {
        const val MPV_EVENT_NONE = 0
        const val MPV_EVENT_SHUTDOWN = 1
        const val MPV_EVENT_LOG_MESSAGE = 2
        const val MPV_EVENT_END_FILE = 7
        const val MPV_EVENT_FILE_LOADED = 8
    }

    object MpvLogLevel {
        const val MPV_LOG_LEVEL_ERROR = 40
        const val MPV_LOG_LEVEL_WARN = 30
        const val MPV_LOG_LEVEL_INFO = 20
        const val MPV_LOG_LEVEL_DEBUG = 10
    }

    private val eventObservers = CopyOnWriteArrayList<EventObserver>()
    private val logObservers = CopyOnWriteArrayList<LogObserver>()

    @Volatile
    private var handle: dev.jdtech.mpv.MPVLib? = null

    val isAvailable: Boolean get() = handle != null

    /** Set by the player: receives mpv events (file loaded / end file) on the main thread. */
    @Volatile
    var eventListener: ((Int) -> Unit)? = null

    private val events = java.util.concurrent.CopyOnWriteArrayList<Int>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun notifyProperty(property: String) {
        mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property) } } }
    }

    /**
     * Creates the native handle.
     *
     * Returns false when the bundled library could not produce one: without this return value the
     * caller cannot tell a dead handle from a live one, and every later native call becomes a
     * silent no-op (measured: audio-only playback with `vo-configured=false`).
     */
    fun create(context: Context): Boolean {
        if (handle != null) return true
        val created = dev.jdtech.mpv.MPVLib.create(context) ?: return false
        created.addObserver(object : dev.jdtech.mpv.MPVLib.EventObserver {
            override fun eventProperty(property: String) {
                mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property) } } }
            }

            override fun eventProperty(property: String, value: Long) {
                mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property, value) } } }
            }

            override fun eventProperty(property: String, value: Double) {
                mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property, value) } } }
            }

            override fun eventProperty(property: String, value: Boolean) {
                mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property, value) } } }
            }

            override fun eventProperty(property: String, value: String) {
                mainHandler.post { eventObservers.forEach { runCatching { it.eventProperty(property, value) } } }
            }

            override fun event(eventId: Int) {
                events += eventId
                val listener = eventListener
                if (listener != null) mainHandler.post { listener(eventId) }
            }
        })
        runCatching {
            created.addLogObserver(object : dev.jdtech.mpv.MPVLib.LogObserver {
                override fun logMessage(prefix: String, level: Int, text: String) {
                    logObservers.forEach { runCatching { it.logMessage(prefix, level, text) } }
                }
            })
        }
        handle = created
        return true
    }

    fun init() {
        handle?.init()
    }

    fun destroy() {
        val current = handle ?: return
        handle = null
        runCatching { current.destroy() }
    }

    fun attachSurface(surface: Surface) {
        handle?.attachSurface(surface)
    }

    fun detachSurface() {
        handle?.detachSurface()
    }

    fun command(args: Array<String>) {
        handle?.command(args)
    }

    fun setOptionString(name: String, value: String): Int = handle?.setOptionString(name, value) ?: -1

    fun getPropertyInt(name: String): Int? = runCatching { handle?.getPropertyInt(name) }.getOrNull()

    fun getPropertyDouble(name: String): Double? = runCatching { handle?.getPropertyDouble(name) }.getOrNull()

    fun getPropertyBoolean(name: String): Boolean? = runCatching { handle?.getPropertyBoolean(name) }.getOrNull()

    fun getPropertyString(name: String): String? = runCatching { handle?.getPropertyString(name) }.getOrNull()

    fun setPropertyInt(name: String, value: Int) {
        runCatching { handle?.setPropertyInt(name, value) }
    }

    fun setPropertyDouble(name: String, value: Double) {
        runCatching { handle?.setPropertyDouble(name, value) }
    }

    fun setPropertyBoolean(name: String, value: Boolean) {
        runCatching { handle?.setPropertyBoolean(name, value) }
    }

    fun setPropertyString(name: String, value: String) {
        runCatching { handle?.setPropertyString(name, value) }
    }

    fun observeProperty(name: String, format: Int) {
        runCatching { handle?.observeProperty(name, format) }
    }

    fun grabThumbnail(width: Int): Bitmap? = null

    @JvmStatic
    fun addObserver(observer: EventObserver) {
        eventObservers += observer
    }

    @JvmStatic
    fun removeObserver(observer: EventObserver) {
        eventObservers -= observer
    }

    @JvmStatic
    fun addLogObserver(observer: LogObserver) {
        logObservers += observer
    }

    @JvmStatic
    fun removeLogObserver(observer: LogObserver) {
        logObservers -= observer
    }
}