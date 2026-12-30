package com.xgate.android

import com.xgate.android.core.PrefsStore
import com.xgate.android.core.SubscriptionParser
import com.xgate.android.core.XrayConfigBuilder
import com.xgate.android.model.ProxyProtocol
import com.xgate.android.model.VpnRouteMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XGateCoreTest {

    @Test
    fun defaultSubscriptionUrlIsClean() {
        assertEquals("", SubscriptionParser.DEFAULT_SUBSCRIPTION_URL)
    }

    @Test
    fun parsesVlessRealityAndSs2022WithColonInPassword() {
        val raw = """
            vless://00000000-0000-4000-8000-000000000001@198.51.100.10:2083?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=01020304&type=tcp#Sample%20Node
            ss://2022-blake3-aes-128-gcm:AAAAAAAAAAAAAAAAAAAAAA%3D%3D:BBBBBBBBBBBBBBBBBBBBBB%3D%3D@203.0.113.20:443#Sample-SS2022
        """.trimIndent()

        val nodes = SubscriptionParser.parseSubscriptionText(raw)
        assertEquals(2, nodes.size)

        val vless = nodes[0]
        assertEquals(ProxyProtocol.VLESS, vless.protocol)
        assertEquals("Sample Node", vless.name)
        assertEquals("198.51.100.10", vless.host)
        assertEquals(2083, vless.port)
        assertEquals("reality", vless.security)

        val ss = nodes[1]
        assertEquals(ProxyProtocol.SHADOWSOCKS, ss.protocol)
        assertEquals("2022-blake3-aes-128-gcm", ss.ssMethod)
        assertTrue(ss.uuidOrPassword.contains(":"))
        assertEquals("Sample-SS2022", ss.name)
    }

    @Test
    fun buildsHardenedBypassIranAndGlobalConfigs() {
        val node = SubscriptionParser.tryParseUri(
            "ss://2022-blake3-aes-256-gcm:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D:BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB%3D@203.0.113.20:2053#Sample-IR"
        )
        assertNotNull(node)

        val jsonBypass = XrayConfigBuilder.buildJson(node!!, VpnRouteMode.BYPASS_IRAN)
        val obj = JSONObject(jsonBypass)
        assertEquals("UseIPv4", obj.getJSONObject("dns").getString("queryStrategy"))
        assertEquals("IPIfNonMatch", obj.getJSONObject("routing").getString("domainStrategy"))

        // Verify direct IR DNS tag + expectIPs sinkhole rejection + DoH fallback enabled for mobile carriers
        assertTrue(jsonBypass.contains("\"dns-ir\""))
        assertTrue(jsonBypass.contains("\"expectIPs\""))
        assertTrue(jsonBypass.contains("217.218.155.155"))
        val irDns = obj.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertFalse("dns-ir must allow DoH fallback on mobile carriers", irDns.getBoolean("skipFallback"))
        // Verify NO catch-all proxy rule in Bypass IR so IPIfNonMatch reaches geoip:ir!
        assertFalse(jsonBypass.contains("\"network\": \"tcp,udp\""))
        // Verify NO blind geosite:category-ir routing rule (keeps censored Cloudflare sites on proxy)
        val rules = obj.getJSONObject("routing").getJSONArray("rules")
        var hasGeoSiteDirect = false
        var hasQuicBlock = false
        for (i in 0 until rules.length()) {
            val r = rules.getJSONObject(i)
            if (r.has("domain") && r.getJSONArray("domain").toString().contains("category-ir")) {
                hasGeoSiteDirect = true
            }
            if (r.optString("network") == "udp" && r.optInt("port") == 443 && r.optString("outboundTag") == "block") {
                hasQuicBlock = true
            }
        }
        assertFalse("BypassIran must not blindly bypass geosite:category-ir", hasGeoSiteDirect)
        assertTrue("QUIC UDP:443 must be blocked", hasQuicBlock)

        // Verify Xray 26.1.2-compatible TCP keepalive sockopt (no unsupported tcpNoDelay or aggressive tcpUserTimeout)
        val sockopt = obj.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("sockopt")
        assertEquals(25, sockopt.getInt("tcpKeepAliveIdle"))
        assertEquals(10, sockopt.getInt("tcpKeepAliveInterval"))
        assertFalse(sockopt.has("tcpNoDelay"))
        assertFalse(sockopt.has("tcpUserTimeout"))

        // Verify Global mode uses AsIs
        val jsonGlobal = XrayConfigBuilder.buildJson(node, VpnRouteMode.GLOBAL)
        assertEquals("AsIs", JSONObject(jsonGlobal).getJSONObject("routing").getString("domainStrategy"))
        assertTrue(PrefsStore.CURATED_IRAN_APPS.isNotEmpty())
    }
}
