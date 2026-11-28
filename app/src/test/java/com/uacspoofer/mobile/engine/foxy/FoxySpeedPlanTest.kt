package com.uacspoofer.mobile.engine.foxy

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

class FoxySpeedPlanTest {
    @Test fun autoOrderStartsWithLastGoodThenH2H3H1() {
        assertEquals(listOf(2, 3, 1), FoxyLastGood.versionOrder(FoxyProtocol.AUTO, null))
        assertEquals(listOf(3, 2, 1), FoxyLastGood.versionOrder(FoxyProtocol.AUTO, 3))
        assertEquals(listOf(1, 2, 3), FoxyLastGood.versionOrder(FoxyProtocol.AUTO, 1))
        assertEquals(listOf(FoxyProtocol.entries.first { it != FoxyProtocol.AUTO }.version),
            FoxyLastGood.versionOrder(FoxyProtocol.entries.first { it != FoxyProtocol.AUTO }, 3))
    }

    @Test fun passIsReusedUntilShortlyBeforeExpiry() {
        val now = 1_000_000_000_000L
        FoxyPassCache.put("a@b", ProxyPass("t", expiresAtEpochSeconds = now / 1000 + 3600))
        assertNotNull(FoxyPassCache.fresh("a@b", now))
        assertNull(FoxyPassCache.fresh("other@b", now))
        assertNull(FoxyPassCache.fresh("a@b", now + 3600_000L - 60_000L))
        FoxyPassCache.clear()
        assertNull(FoxyPassCache.fresh("a@b", now))
    }

    @Test fun rankStopsAfterThreeReachableEdges() = runBlocking {
        val candidates = (1..10).map { ProxyCandidate("h$it.example", 443, "DE", "Germany") }
        var probed = 0
        val ranked = FoxyPing.rank(candidates, parallel = 1, enoughReachable = 3) { c ->
            probed++
            if (c.host == "h10.example") delay(60_000)
            FoxyPingResult(c.host, c.port, "1.1.1.1", 10, 20)
        }
        assertEquals(3, ranked.count { it.second.reachable })
        assertTrue(probed <= 4)
    }

    private fun config(version: Int) = JSONObject(FoxyBoxConfig.build(
        candidate = ProxyCandidate("x.m1.fastly-masque.net", 2499, "DE", "Germany"),
        edgeAddress = null, version = version, proxyPass = "p", listenPort = 1080, paused = false, directDomains = emptyList(),
    ))

    @Test fun http1HasNoStreamOptionsAndRejectsQuic() {
        val c = config(1)
        val out = c.getJSONArray("outbounds").getJSONObject(0)
        assertTrue(!out.has("keep_alive_period") && !out.has("idle_timeout") && !out.has("stream_receive_window"))
        assertTrue(c.getJSONObject("route").getJSONArray("rules").toString().contains("\"action\":\"reject\""))
    }

    @Test fun http3GetsQuicOptionsAndKeepsUdp() {
        val c = config(3)
        val out = c.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("10s", out.getString("keep_alive_period"))
        assertTrue(out.has("idle_timeout"))
        assertTrue(!c.getJSONObject("route").getJSONArray("rules").toString().contains("reject"))
        assertTrue(config(2).getJSONObject("route").getJSONArray("rules").toString().contains("reject"))
    }
}
