package com.uacspoofer.mobile.engine.wireguard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindscribeTest {
    private val tunnel = WgConfigParser.parseIni(
        """
        [Interface]
        PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
        Address = 100.64.0.2/32
        DNS = 10.255.255.1
        [Peer]
        PublicKey = xTIBA5rboUvnH4htodjb6e697QjLERt1NAB4mZqp8Dg=
        AllowedIPs = 0.0.0.0/0
        Endpoint = 1.2.3.4:443
        """.trimIndent(),
        WgSource.WINDSCRIBE,
    )

    @Test fun iranPresetSendsJunkBeforeTheHandshake() {
        val json = JSONObject(WgXrayConfig.build(tunnel, WgXrayConfig.Options(socksPort = 1080, junk = WsSettings().junk)))
        val outs = json.getJSONArray("outbounds")
        val wg = (0 until outs.length()).map { outs.getJSONObject(it) }.first { it.getString("protocol") == "wireguard" }
        assertEquals("wg-junk", wg.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        val junk = (0 until outs.length()).map { outs.getJSONObject(it) }.first { it.optString("tag") == "wg-junk" }
        val noises = junk.getJSONObject("settings").getJSONArray("noises")
        assertEquals(4, noises.length())
        assertEquals("40-70", noises.getJSONObject(0).getString("packet"))
    }

    @Test fun tweaksOffIsPlainWireGuard() {
        assertNull(WsSettings(protocolTweaks = false).junk)
        assertNull(WsSettings(preset = WsPreset.NONE).junk)
        val json = WgXrayConfig.build(tunnel, WgXrayConfig.Options(socksPort = 1080))
        assertTrue("wg-junk" !in json)
    }

    @Test fun usageFromAccountPage() {
        assertEquals("3.2 GB / 10 GB", Windscribe.usageFromPage("Usage 3.2 GB / 10 GB this month"))
        assertEquals("6.8 GB left", Windscribe.usageFromPage("You have 6.8 GB Left"))
        assertNull(Windscribe.usageFromPage("Pro plan"))
    }
}
