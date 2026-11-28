package com.uacspoofer.mobile.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide barrier between one engine's teardown and the next engine's start.
 *
 * The service reports DISCONNECTED as soon as its own disconnect job is done, but a stopping
 * instance still releases things after that: onDestroy runs a second cleanup on a background
 * thread (Xray core, packet filter, LAN share and the engines' native parts are process-wide),
 * and a forced teardown leaves reaper threads behind. A connect that starts during that window
 * gets its fresh core or packet filter stopped by the old instance, or runs beside a core that
 * has not exited yet. Every teardown holds a [Ticket] until it has really finished; every
 * connect waits for [awaitIdle] before it starts an engine.
 */
object EngineTeardownGate {
    private val active = MutableStateFlow(0)

    /** Teardowns still running (0 = nothing left of a previous engine). */
    val running: StateFlow<Int> = active.asStateFlow()

    class Ticket internal constructor(private val gate: MutableStateFlow<Int>, val reason: String) {
        private val open = AtomicBoolean(true)

        /** Idempotent: a normal and a forced finish of the same teardown count once. */
        fun end() {
            if (!open.compareAndSet(true, false)) return
            while (true) {
                val now = gate.value
                if (gate.compareAndSet(now, (now - 1).coerceAtLeast(0))) return
            }
        }

        val isOpen: Boolean get() = open.get()
    }

    fun begin(reason: String): Ticket {
        while (true) {
            val now = active.value
            if (active.compareAndSet(now, now + 1)) return Ticket(active, reason)
        }
    }

    fun isIdle(): Boolean = active.value == 0

    /** True when every teardown finished within [timeoutMs]. */
    suspend fun awaitIdle(timeoutMs: Long): Boolean {
        if (active.value == 0) return true
        return withTimeoutOrNull(timeoutMs) { active.first { it == 0 } } != null
    }

    /** Tests only. */
    internal fun resetForTest() {
        active.value = 0
    }
}
