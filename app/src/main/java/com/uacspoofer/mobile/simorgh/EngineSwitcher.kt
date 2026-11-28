package com.uacspoofer.mobile.simorgh

import android.content.Context
import com.uacspoofer.mobile.core.ConnectionState
import com.uacspoofer.mobile.core.ConnectionStateStore
import com.uacspoofer.mobile.core.VpnController
import com.uacspoofer.mobile.logging.AppLogRepository
import com.uacspoofer.mobile.logging.LogSource
import com.uacspoofer.mobile.settings.NetworkGuardStore
import com.uacspoofer.mobile.simorgh.auto.AutoConnector
import com.uacspoofer.mobile.vpn.EngineTeardownGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one place the app changes the running engine. Engine rows, server and country picks,
 * Auto-reconnect and "connect with this" all go through [switch], so a second tap, a tap on
 * another engine while one is still starting, or an auto-reconnect racing a manual pick can
 * never leave two engines running or start the wrong one.
 */
object EngineSwitcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var appContext: Context? = null
    @Volatile private var liveKeyProvider: () -> String? = { null }

    private val effects = object : SwitchEffects {
        override fun connection(): ConnectionState = ConnectionStateStore.state.value

        override fun liveKey(): String? = runCatching { liveKeyProvider() }.getOrNull()

        override suspend fun cancelAuto() = AutoConnector.cancelAndJoin()

        override suspend fun stopAndAwaitTeardown(timeoutMs: Long): Boolean {
            val app = appContext ?: return EngineTeardownGate.awaitIdle(timeoutMs)
            val startedAt = System.currentTimeMillis()
            val state = ConnectionStateStore.state.value
            val live = state == ConnectionState.CONNECTING || state == ConnectionState.CONNECTED ||
                state == ConnectionState.DISCONNECTING || NetworkGuardStore.blocking.value
            if (live) {
                if (state == ConnectionState.CONNECTING || state == ConnectionState.CONNECTED) {
                    ConnectionStateStore.tryBeginDisconnect()
                }
                runCatching { VpnController.stop(app) }
            }
            val settled = withTimeoutOrNull(timeoutMs) {
                ConnectionStateStore.state.first { it == ConnectionState.DISCONNECTED || it == ConnectionState.ERROR }
            } != null
            val left = (timeoutMs - (System.currentTimeMillis() - startedAt)).coerceAtLeast(1_000L)
            val drained = EngineTeardownGate.awaitIdle(left)
            return settled && drained
        }

        override fun log(message: String) {
            runCatching { AppLogRepository.info(LogSource.SERVICE, message) }
        }
    }

    private val runner = EngineSwitchRunner(scope, effects)

    val state: StateFlow<SwitchState> get() = runner.state

    /** True while a switch is stopping the old engine or starting the new one. */
    fun busy(): Boolean = runner.busy()

    /**
     * Switch to [key]. [apply] writes the stores once the old engine is gone; [connect] starts
     * the new one (null: only stop and apply). Returns what was done with the request.
     */
    fun switch(context: Context, key: String, liveKey: () -> String?, apply: () -> Unit, connect: (() -> Unit)?): SwitchDecision {
        appContext = context.applicationContext
        liveKeyProvider = liveKey
        return runner.request(SwitchRequest(key, apply, connect))
    }

    /** Power button stop / notification stop: a pending switch must not start an engine afterwards. */
    fun cancelPending() = runner.cancelPending()

    /**
     * Default connect of a switch: open CONNECTING and start the service through the normal
     * path ([VpnController.start] runs Auto when Auto is on). The VPN permission is already
     * granted when a switch replaces a running engine.
     */
    fun startConnect(context: Context, bypassAuto: Boolean) {
        val app = context.applicationContext
        if (!ConnectionStateStore.tryBeginConnect()) ConnectionStateStore.markConnecting()
        if (bypassAuto) AutoConnector.bypassOnce = true
        runCatching { VpnController.start(app) }.onFailure {
            ConnectionStateStore.markErrorNow("سرویس اتصال شروع نشد")
        }
    }
}
