package com.buberlo.astraagent.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RemoteAccessInfoTest {
    @Test fun parsesAddressesAndMasksToken() {
        val info = AstraJsonParser.parseRemoteInfo(JSONObject("""
            {"enabled":true,"host":"0.0.0.0","port":8766,"token":"secret",
             "urls":["http://lan","http://lan",null],"tailscale_urls":["http://vpn"],
             "openai_base_urls":["http://lan/v1","http://vpn/v1"]}
        """))
        assertTrue(info.enabled)
        assertEquals("0.0.0.0", info.host)
        assertEquals(8766, info.port)
        assertEquals(listOf("http://lan"), info.urls)
        assertEquals(listOf("http://vpn"), info.tailscaleUrls)
        assertEquals(listOf("http://lan/v1", "http://vpn/v1"), info.openaiBaseUrls)
        assertEquals("secret", info.displayedToken(true))
        assertFalse(info.displayedToken(false).contains("secret"))
        assertFalse(info.toString().contains("secret"))
    }

    @Test fun missingTokenAndAddresses() {
        val info = AstraJsonParser.parseRemoteInfo(JSONObject())
        assertFalse(info.enabled)
        assertTrue(info.urls.isEmpty())
        assertTrue(info.tailscaleUrls.isEmpty())
        assertEquals("", info.displayedToken(false))
    }
}
