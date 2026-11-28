package com.uacspoofer.mobile.simorgh

import com.uacspoofer.mobile.core.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One engine switch the user (or the app) asked for. [key] identifies the target (engine row,
 * country, config) so duplicate taps can be told apart from a real change. [apply] writes the
 * stores (engine mode, exit, country) and runs only while nothing is running; [connect] starts
 * the new engine, or is null when the switch should only stop the old one and apply.
 */
class SwitchRequest(
    val key: String,
    val apply: () -> Unit,
    val connect: (() -> Unit)?,
)

enum class SwitchPhase { IDLE, STOPPING, STARTING }

data class SwitchState(
    val phase: SwitchPhase = SwitchPhase.IDLE,
    /** Target of the switch in progress (latest request wins). */
    val target: String? = null,
    /** Target the last finished switch started. */
    val started: String? = null,
)

enum class SwitchDecision {
    /** Nothing is running: apply and connect right away (still serialized). */
    START,
    /** Something is running or starting: stop it, wait for full teardown, then start. */
    SWITCH,
    /** A switch is already in progress; this request replaces its target. */
    SUPERSEDE,
    /** Same target as the switch in progress or a tap a moment ago. */
    IGNORE_DUPLICATE,
    /** Same target as what is already connected or connecting. */
    IGNORE_ACTIVE,
}

/**
 * Pure decision part of engine switching: duplicate taps, latest-wins, what a request does in
 * a given connection state. No Android, no coroutines; [EngineSwitchRunner] drives it.
 */
class EngineSwitchMachine(
    private val debounceMs: Long = DEBOUNCE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastKey: String? = null
    private var lastAtMs: Long = Long.MIN_VALUE / 2
    private var seq = 0L
    private var inFlightKey: String? = null
    private var inFlightSeq = 0L

    /**
     * [liveKey] is the target that is connected or connecting right now, however it was started
     * (power button, widget, Auto, an earlier switch); null when nothing is.
     */
    @Synchronized
    fun offer(key: String, connection: ConnectionState, liveKey: String? = null): Pair<SwitchDecision, Long> {
        val now = clock()
        val busy = inFlightKey != null
        val decision = when {
            busy && key == inFlightKey -> SwitchDecision.IGNORE_DUPLICATE
            key == lastKey && now - lastAtMs < debounceMs -> SwitchDecision.IGNORE_DUPLICATE
            busy -> SwitchDecision.SUPERSEDE
            key == liveKey && (connection == ConnectionState.CONNECTED || connection == ConnectionState.CONNECTING) ->
                SwitchDecision.IGNORE_ACTIVE
            connection == ConnectionState.DISCONNECTED || connection == ConnectionState.ERROR -> SwitchDecision.START
            else -> SwitchDecision.SWITCH
        }
        if (decision == SwitchDecision.IGNORE_DUPLICATE || decision == SwitchDecision.IGNORE_ACTIVE) {
            return decision to inFlightSeq
        }
        lastKey = key
        lastAtMs = now
        seq += 1
        inFlightKey = key
        inFlightSeq = seq
        return decision to seq
    }

    /** Is [requestSeq] still the newest request? A superseded switch must not start its engine. */
    @Synchronized
    fun isCurrent(requestSeq: Long): Boolean = requestSeq == inFlightSeq && inFlightKey != null

    /** The switch [requestSeq] finished (started its engine, or only applied). */
    @Synchronized
    fun finished(requestSeq: Long) {
        if (requestSeq != inFlightSeq) return
        inFlightKey = null
    }

    /** User pressed stop: forget the pending switch so it cannot start an engine. */
    @Synchronized
    fun cancelAll() {
        inFlightKey = null
        inFlightSeq = ++seq
        lastKey = null
    }

    @Synchronized
    fun inFlight(): String? = inFlightKey

    companion object {
        /** Taps on the same row closer than this are one tap. */
        const val DEBOUNCE_MS = 900L
    }
}

/** What a switch needs from the app; faked in tests. */
interface SwitchEffects {
    fun connection(): ConnectionState
    /** Target key of what is connected or connecting now (see [EngineSwitchMachine.offer]). */
    fun liveKey(): String? = null
    /** Cancel any Auto walk and wait until its loop has stopped. */
    suspend fun cancelAuto()
    /**
     * Stop whatever engine runs or starts and wait until it is fully gone: service state
     * settled AND every teardown released (tun closed, processes and ports freed).
     * Returns false on timeout.
     */
    suspend fun stopAndAwaitTeardown(timeoutMs: Long): Boolean
    fun log(message: String) {}
}

/**
 * Serializes every engine switch in the app: one at a time behind one mutex, latest request
 * wins, and the next engine never starts before the previous one is torn down.
 */
class EngineSwitchRunner(
    private val scope: CoroutineScope,
    private val effects: SwitchEffects,
    val machine: EngineSwitchMachine = EngineSwitchMachine(),
    private val teardownTimeoutMs: Long = TEARDOWN_TIMEOUT_MS,
) {
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(SwitchState())
    val state: StateFlow<SwitchState> = mutable.asStateFlow()
    @Volatile private var latest: SwitchRequest? = null
    @Volatile private var worker: Job? = null

    fun request(request: SwitchRequest): SwitchDecision {
        val (decision, seq) = machine.offer(request.key, effects.connection(), effects.liveKey())
        if (decision == SwitchDecision.IGNORE_DUPLICATE || decision == SwitchDecision.IGNORE_ACTIVE) {
            effects.log("Engine switch to ${request.key} ignored ($decision)")
            return decision
        }
        latest = request
        mutable.value = mutable.value.copy(phase = SwitchPhase.STOPPING, target = request.key)
        effects.log("Engine switch to ${request.key}: $decision")
        worker = scope.launch { run(seq) }
        return decision
    }

    /** The user stopped the connection: drop a pending switch so it cannot start an engine. */
    fun cancelPending() {
        machine.cancelAll()
        latest = null
        mutable.value = SwitchState()
    }

    fun busy(): Boolean = machine.inFlight() != null

    private suspend fun run(seq: Long) {
        mutex.withLock {
            // A newer request arrived while an older switch held the lock: only the newest runs.
            if (!machine.isCurrent(seq)) return
            val request = latest ?: return
            var started = false
            try {
                effects.cancelAuto()
                val live = effects.connection() != ConnectionState.DISCONNECTED
                // Always ask for teardown when something may be up, and always wait for the
                // barrier: a previous engine's cleanup may still run after DISCONNECTED.
                val clean = effects.stopAndAwaitTeardown(teardownTimeoutMs)
                if (!clean) effects.log("Engine switch: previous engine did not finish stopping in ${teardownTimeoutMs / 1000}s")
                if (!machine.isCurrent(seq)) return
                mutable.value = mutable.value.copy(phase = SwitchPhase.STARTING)
                request.apply()
                val connect = request.connect
                if (connect != null && machine.isCurrent(seq)) {
                    connect()
                    started = true
                }
                effects.log("Engine switch to ${request.key} done (was live: $live, started: $started)")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                effects.log("Engine switch to ${request.key} failed: ${error.message}")
            } finally {
                machine.finished(seq)
                if (machine.inFlight() == null) {
                    mutable.value = SwitchState(started = if (started) request.key else mutable.value.started)
                }
            }
        }
    }

    /** Tests: wait for the current worker. */
    internal suspend fun join() {
        worker?.join()
        mutex.withLock { }
    }

    companion object {
        const val TEARDOWN_TIMEOUT_MS = 20_000L
    }
}
