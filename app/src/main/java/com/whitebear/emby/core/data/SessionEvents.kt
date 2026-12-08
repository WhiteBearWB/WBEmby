package com.whitebear.emby.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * App-wide "the session is gone, go pick a server again" signal.
 *
 * Raised by the 401 path (D2) when the silent re-login gives up: the session has already been cleared
 * when this ticks, so the navigation host only has to send the user back to the server page. A counter
 * rather than a flag, so a second expiry after a new login is still a new event.
 */
object SessionEvents {
    private val expired = MutableStateFlow(0)

    /** Number of expiries since launch; collectors treat every increment as one event. */
    val sessionExpired: StateFlow<Int> = expired

    fun notifyExpired() {
        expired.value = expired.value + 1
    }
}
