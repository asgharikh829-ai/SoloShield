package com.uacspoofer.mobile.engine.wireguard

import android.content.Context

/**
 * Windscribe with the user's own (free) account.
 *
 * Sign-in happens on windscribe.com inside an in-app WebView: the user types the username and
 * password into Windscribe's own page, the app never reads or stores them; the session lives in
 * the app-private WebView cookie store. WireGuard configs come from the account's WireGuard
 * config generator (the same page, also in the WebView); each generated .conf is imported as a
 * Windscribe tunnel. Windscribe's app API itself is only reachable through its native WSNet
 * library, which this app does not ship.
 */
object Windscribe {
    const val LOGIN_URL = "https://windscribe.com/login"
    const val ACCOUNT_URL = "https://windscribe.com/myaccount"
    const val CONFIG_GENERATOR_URL = "https://windscribe.com/getconfig/wireguard"
    const val SIGN_UP_URL = "https://windscribe.com/signup"
    val HOSTS = listOf("windscribe.com", "windscribe.net")

    /** Windscribe names its files `Windscribe-<City>-<Server>.conf`; the server name holds the city. */
    fun nameFromFile(fileName: String?): String? =
        fileName?.substringAfterLast('/')?.removeSuffix(".conf")?.removePrefix("Windscribe-")?.replace('-', ' ')
            ?.trim()?.takeIf { it.isNotBlank() }?.take(60)

    /** "Used / left" text as the account page shows it, e.g. "3.2 GB / 10 GB" or "6.8 GB Left". */
    fun usageFromPage(text: String): String? {
        val t = text.replace('\u00a0', ' ')
        Regex("(\\d+(?:\\.\\d+)?\\s*(?:GB|MB))\\s*(?:/|of)\\s*(\\d+(?:\\.\\d+)?\\s*GB)", RegexOption.IGNORE_CASE).find(t)?.let {
            return "${it.groupValues[1]} / ${it.groupValues[2]}"
        }
        Regex("(\\d+(?:\\.\\d+)?\\s*(?:GB|MB))\\s*(?:left|remaining)", RegexOption.IGNORE_CASE).find(t)?.let {
            return "${it.groupValues[1]} left"
        }
        return null
    }
}

/** Anti-censorship presets, as named in Windscribe's own app. */
enum class WsPreset(val id: String, val label: String) {
    IRAN_JUNK("iran_junk", "J - Iran Junk Packets"),
    NONE("none", "بدون"),
}

/**
 * Windscribe engine settings. Protocol tweaks + "J - Iran Junk Packets" send AmneziaWG-style
 * junk datagrams (Jc packets of Jmin..Jmax bytes) before the WireGuard handshake; plain
 * WireGuard servers ignore them, filters that fingerprint the first handshake packet miss it.
 */
data class WsSettings(
    val protocolTweaks: Boolean = true,
    val preset: WsPreset = WsPreset.IRAN_JUNK,
    /** Server routing: Auto lets the app pick the reachable endpoint; the only mode offered. */
    val routingAuto: Boolean = true,
    val signedIn: Boolean = false,
    val usage: String = "",
) {
    /** Junk for the handshake, or null when tweaks are off. */
    val junk: WgXrayConfig.Junk? get() = if (protocolTweaks && preset == WsPreset.IRAN_JUNK) WgXrayConfig.Junk.IRAN else null
}

object WsSettingsStore {
    private const val PREFS = "windscribe_engine_v1"

    fun get(context: Context): WsSettings = runCatching {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        WsSettings(
            protocolTweaks = p.getBoolean("tweaks", true),
            preset = WsPreset.entries.firstOrNull { it.id == p.getString("preset", null) } ?: WsPreset.IRAN_JUNK,
            routingAuto = true,
            signedIn = p.getBoolean("signed_in", false),
            usage = p.getString("usage", "").orEmpty(),
        )
    }.getOrDefault(WsSettings())

    fun save(context: Context, s: WsSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("tweaks", s.protocolTweaks)
            .putString("preset", s.preset.id)
            .putBoolean("signed_in", s.signedIn)
            .putString("usage", s.usage)
            .apply()
    }
}
