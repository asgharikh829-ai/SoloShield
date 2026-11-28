package com.uacspoofer.mobile.simorgh

import android.content.Context
import com.uacspoofer.mobile.engine.EngineMode
import com.uacspoofer.mobile.engine.EngineModeChangeResult
import com.uacspoofer.mobile.engine.EngineModeStore
import com.uacspoofer.mobile.engine.pow.PowEngineSettings
import com.uacspoofer.mobile.engine.pow.PowEngineStore
import com.uacspoofer.mobile.simorgh.auto.AutoEngineStore

/**
 * The rows of the «موتور اتصال» screen, by their real names. Several rows can share one
 * [EngineMode]: the PoW engine runs Cloudflare WARP, Psiphon, or Psiphon over WARP
 * depending on its exit mode, so each of those is its own choice here.
 */
enum class EngineChoice(
    val title: String,
    val subtitleFa: String,
    val mode: EngineMode?,
    val powExit: String? = null,
) {
    AUTO("Auto", "انتخاب خودکار سریع‌ترین موتور سالم", null),
    XRAY("Xray", "VLESS، VMess، Trojan، Reality · کانفیگ و اشتراک خودتان", EngineMode.XRAY_CF),
    WARP("Cloudflare WARP", "WireGuard / MASQUE روی شبکه‌ی کلودفلر", EngineMode.UAC_POW, PowEngineSettings.EXIT_WARP),
    FIREFOX("Firefox VPN", "MASQUE با حساب فایرفاکس خودتان", EngineMode.FOXY_FIREFOX),
    PSIPHON("Psiphon", "بدون کانفیگ، مقاوم در فیلترینگ سنگین", EngineMode.UAC_POW, PowEngineSettings.EXIT_PSIPHON),
    PSIPHON_WARP("Psiphon + WARP", "دو لایه: Psiphon از روی WARP", EngineMode.UAC_POW, PowEngineSettings.EXIT_CHAIN),
    TOR("Tor + WebTunnel", "بیشترین ناشناسی، سرعت کمتر", EngineMode.TOR_WEBTUNNEL),
    WIREGUARD("Windscribe", "حساب رایگان Windscribe خودتان، ضد سانسور ایران", EngineMode.WIREGUARD),
    DIRECT("Direct", "بدون سرور، عبور مستقیم از فیلتر (DPI)", EngineMode.UAC_DIRECT),
    ;

    companion object {
        /** The row that matches what is selected now. */
        fun current(autoOn: Boolean, mode: EngineMode, powExit: String): EngineChoice = when {
            autoOn -> AUTO
            mode == EngineMode.UAC_POW -> when (powExit) {
                PowEngineSettings.EXIT_WARP -> WARP
                PowEngineSettings.EXIT_PSIPHON -> PSIPHON
                else -> PSIPHON_WARP
            }
            else -> entries.firstOrNull { it.mode == mode } ?: XRAY
        }

        /** Switch key of a row (same row = same key, for duplicate-tap detection). */
        fun keyOf(choice: EngineChoice): String = "engine:${choice.name}"

        /** The row connected or connecting right now, or null when nothing runs. */
        fun liveChoice(context: Context): EngineChoice? {
            val app = context.applicationContext
            val state = com.uacspoofer.mobile.core.ConnectionStateStore.state.value
            if (state != com.uacspoofer.mobile.core.ConnectionState.CONNECTED &&
                state != com.uacspoofer.mobile.core.ConnectionState.CONNECTING
            ) return null
            return current(
                AutoEngineStore.get(app).snapshot().enabled,
                EngineModeStore.get(app).snapshot(),
                PowEngineStore.get(app).snapshot().exitMode,
            )
        }

        /**
         * Applies a row. While nothing runs it only selects the engine. While an engine runs
         * or is starting, it is a switch: Auto is cancelled, the running engine is stopped and
         * fully torn down, then the new one is selected and connected ([EngineSwitcher]).
         * The same row tapped again, or twice in a row, does nothing. Always true now; kept
         * Boolean for the callers that showed "disconnect first".
         */
        fun apply(context: Context, choice: EngineChoice): Boolean {
            val app = context.applicationContext
            val state = com.uacspoofer.mobile.core.ConnectionStateStore.state.value
            val idle = state == com.uacspoofer.mobile.core.ConnectionState.DISCONNECTED ||
                state == com.uacspoofer.mobile.core.ConnectionState.ERROR
            // Auto between two attempts and a switch between stop and start both show the
            // service as down for a moment; the user is still connecting there.
            val connecting = !idle || EngineSwitcher.busy() || com.uacspoofer.mobile.simorgh.auto.AutoConnector.running()
            if (!connecting) {
                select(app, choice)
                return true
            }
            EngineSwitcher.switch(
                app,
                key = keyOf(choice),
                liveKey = { liveChoice(app)?.let(::keyOf) },
                apply = { select(app, choice) },
                connect = { EngineSwitcher.startConnect(app, bypassAuto = choice != AUTO) },
            )
            return true
        }

        /** Writes the stores for [choice]. Only called while no engine runs. */
        internal fun select(app: Context, choice: EngineChoice) {
            val auto = AutoEngineStore.get(app)
            if (choice == AUTO) {
                auto.update { it.copy(enabled = true) }
                return
            }
            val mode = choice.mode ?: return
            val pow = PowEngineStore.get(app)
            val engines = EngineModeStore.get(app)
            if (engines.setMode(mode) == EngineModeChangeResult.BLOCKED_WHILE_ACTIVE) {
                // Only reachable when a stop timed out; the switch already waited for teardown.
                engines.setModeForAuto(mode)
            }
            choice.powExit?.let { exit ->
                val now = pow.snapshot()
                if (now.exitMode != exit) pow.save(now.copy(exitMode = exit))
            }
            if (auto.snapshot().enabled) auto.update { it.copy(enabled = false) }
        }
    }
}

/** Real, user-facing name of an engine (never the old Persian codenames). */
fun engineDisplayName(mode: EngineMode, powExit: String = PowEngineSettings.EXIT_CHAIN): String = when (mode) {
    EngineMode.XRAY_CF -> "Xray"
    EngineMode.TOR_WEBTUNNEL -> "Tor + WebTunnel"
    EngineMode.UAC_POW -> when (powExit) {
        PowEngineSettings.EXIT_WARP -> "Cloudflare WARP"
        PowEngineSettings.EXIT_PSIPHON -> "Psiphon"
        else -> "Psiphon + WARP"
    }
    EngineMode.UAC_DIRECT -> "Direct"
    EngineMode.FOXY_FIREFOX -> "Firefox VPN"
    EngineMode.WIREGUARD -> "Windscribe"
}
