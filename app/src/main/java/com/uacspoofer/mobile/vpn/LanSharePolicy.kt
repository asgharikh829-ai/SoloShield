package com.uacspoofer.mobile.vpn

import com.uacspoofer.mobile.profiles.PhoneImportLan
import com.uacspoofer.mobile.settings.LanShareMode

object LanSharePolicy {
    const val PORT = 18_080
    const val MAX_STREAMS = 128
    const val PORT_UNAVAILABLE = "port unavailable"

    fun isValidPort(port: Int): Boolean = port in 1..65535

    fun acceptClient(hostAddress: String?): Boolean {
        val ip = hostAddress?.substringBefore('%')?.trim().orEmpty()
        if (ip.isBlank()) return false
        if (ip == "127.0.0.1" || ip.startsWith("127.")) return true
        if (PhoneImportLan.isReachableLanIpv4(ip)) return true
        val parts = ip.split('.')
        if (parts.size == 4) {
            val first = parts[0].toIntOrNull()
            val second = parts[1].toIntOrNull()
            val third = parts[2].toIntOrNull()
            val fourth = parts[3].toIntOrNull()
            if (first != null && second != null && third != null && fourth != null &&
                first in 0..255 && second in 0..255 && third in 0..255 && fourth in 0..255
            ) {
                if (first == 10) return true
                if (first == 192 && second == 168) return true
                if (first == 172 && second in 16..31) return true
                if (first == 169 && second == 254) return true
            }
        }
        return false
    }

    fun endpoint(ip: String?, port: Int = PORT): String? {
        val host = ip?.trim().orEmpty()
        if (host.isBlank() || !isValidPort(port)) return null
        return "$host:$port"
    }
}

data class LanShareEndpoint(
    val listening: Boolean = false,
    val address: String? = null,
    val port: Int = LanSharePolicy.PORT,
    val detail: String = "",
    val mode: LanShareMode = LanShareMode.SOCKS5,
) {
    val label: String? = if (listening) LanSharePolicy.endpoint(address, port) else null
}
