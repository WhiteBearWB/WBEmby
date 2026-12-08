package com.whitebear.emby.core.net

/** Logging that degrades to stderr instead of throwing when the Android logger is absent (JVM tests). */
internal object WbLog {
    fun warn(tag: String, message: String, error: Throwable? = null) {
        try {
            android.util.Log.w(tag, message, error)
        } catch (t: Throwable) {
            System.err.println("[$tag] $message" + (error?.let { " -> ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
        }
    }
}
