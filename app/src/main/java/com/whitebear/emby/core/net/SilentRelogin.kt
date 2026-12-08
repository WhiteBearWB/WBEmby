package com.whitebear.emby.core.net

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long after one silent re-login the next one is refused (spec: at most one per 30s per session). */
internal const val RELOGIN_COOLDOWN_MS = 30_000L

/** Every re-login log line shares this tag, so one grep shows the whole 401 story. */
internal const val RELOGIN_LOG_TAG = "WbNet"

/** What the caller should do after [SilentRelogin.attempt]. */
internal enum class ReloginOutcome {
    /** A re-login just succeeded (ours, or a concurrent one) — replay the original request exactly once. */
    RETRY,

    /** Nothing was attempted, or the attempt failed — the 401 stands and the session is over. */
    FAILED,
}

/**
 * The 401 policy of the whole app: one silent re-login, one replay, a 30s cooldown and a funnel for
 * concurrent 401s.
 *
 * Why a funnel: a screen refresh fires several requests at once, so a stale token produces a *burst* of
 * 401s. Each of them would otherwise run its own `AuthenticateByName`; with the mutex the first one
 * performs it and everybody who was waiting sees the generation advanced and simply replays.
 *
 * Why a cooldown: if the replay 401s again (the server rejects the freshly issued token, or the account
 * was disabled mid-session) the app must not turn that into a login storm. After one attempt, 30s must
 * pass before another is allowed; in between, the 401 is reported as final.
 */
internal class SilentRelogin(
    private val perform: suspend () -> Boolean,
    private val cooldownMs: Long = RELOGIN_COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = { line -> WbLog.warn(RELOGIN_LOG_TAG, line) },
    /**
     * Called once whenever the outcome is [ReloginOutcome.FAILED] — i.e. every time the 401 is final:
     * the session is unusable now, so the owner logs out and sends the user back to the server page.
     * Outside the lock on purpose: this path writes the session store, and it must never block the
     * next request behind a slow disk.
     */
    private val onGiveUp: suspend () -> Unit = {},
) {
    private val lock = Mutex()

    /** Bumped on every successful re-login; a waiter that saw an older value reuses that success. */
    private var generation = 0L

    /** 0 = never attempted. */
    private var lastAttemptAt = 0L

    suspend fun attempt(): ReloginOutcome {
        // Read *before* queueing: a concurrent 401 that is still waiting here must not log in again.
        val seen = generation
        val outcome = lock.withLock {
            if (generation != seen) {
                log("401 重登：合并 冷却=" + cooldownMs + "ms（并发 401 复用同一次重登）")
                return@withLock ReloginOutcome.RETRY
            }
            val now = clock()
            val elapsed = if (lastAttemptAt == 0L) Long.MAX_VALUE else now - lastAttemptAt
            if (elapsed < cooldownMs) {
                log(
                    "401 重登：失败 冷却=" + cooldownMs + "ms（冷却中，还剩 " +
                        (cooldownMs - elapsed).coerceAtLeast(0L) + "ms）",
                )
                return@withLock ReloginOutcome.FAILED
            }
            log("401 重登：开始 冷却=" + cooldownMs + "ms")
            lastAttemptAt = now
            val ok = runCatching { perform() }.getOrDefault(false)
            if (ok) {
                generation++
                log("401 重登：成功 冷却=" + cooldownMs + "ms")
                ReloginOutcome.RETRY
            } else {
                log("401 重登：失败 冷却=" + cooldownMs + "ms")
                ReloginOutcome.FAILED
            }
        }
        if (outcome == ReloginOutcome.FAILED) runCatching { onGiveUp() }
        return outcome
    }
}
