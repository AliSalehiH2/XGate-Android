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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class XGateCoreTest {

    @Test
    fun defaultSubscriptionUrlIsClean() {
        assertEquals("", SubscriptionParser.DEFAULT_SUBSCRIPTION_URL)
    }

    @Test
    fun plainHttpSubscriptionIsBlockedByDefault() {
        var threw = false
        try {
            SubscriptionParser.fetchAndParse("http://example.com/sub/demo")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Plain http:// subscription URL must be rejected by default", threw)
    }

    @Test
    fun rejectsInvalidPortsAcrossAllProtocols() {
        assertNull(SubscriptionParser.tryParseUri("vless://00000000-0000-0000-0000-000000000000@example.com:0?security=tls#bad"))
        assertNull(SubscriptionParser.tryParseUri("vless://00000000-0000-0000-0000-000000000000@example.com:70000?security=tls#bad"))
        assertNull(SubscriptionParser.tryParseUri("trojan://secret@example.com:0#bad"))
        assertNull(SubscriptionParser.tryParseUri("trojan://secret@example.com:65536#bad"))

        val ssUser = Base64.getEncoder().encodeToString("2022-blake3-aes-128-gcm:AAAAAAAAAAAAAAAAAAAAAA==:BBBBBBBBBBBBBBBBBBBBBB==".toByteArray())
        assertNull(SubscriptionParser.tryParseUri("ss://$ssUser@198.51.100.1:0#bad"))
        assertNull(SubscriptionParser.tryParseUri("ss://$ssUser@198.51.100.1:65536#bad"))
        assertNull(SubscriptionParser.tryParseUri("ss://$ssUser@198.51.100.1:-5#bad"))

        val badVmess = Base64.getEncoder().encodeToString(
            """{"v":"2","ps":"bad","add":"198.51.100.1","port":"70000","id":"00000000-0000-0000-0000-000000000000"}""".toByteArray()
        )
        assertNull(SubscriptionParser.tryParseUri("vmess://$badVmess"))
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
    fun httpUpgradeAndXray26TlsPinningAndPluginRejection() {
        val huNode = SubscriptionParser.tryParseUri(
            "vless://00000000-0000-0000-0000-000000000000@198.51.100.2:443?type=httpupgrade&security=tls&sni=cdn.example.com&host=app.example.com&path=%2Fupgrade&allowInsecure=1&pcs=abcdef&vcn=cdn.example.com#HU-Node"
        )
        assertNotNull(huNode)
        val cfg = JSONObject(XrayConfigBuilder.buildJson(huNode!!, VpnRouteMode.GLOBAL))
        val ss = cfg.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings")
        val tls = ss.getJSONObject("tlsSettings")
        assertFalse("Must never emit deprecated allowInsecure", tls.has("allowInsecure"))
        assertEquals("abcdef", tls.getString("pinnedPeerCertSha256"))
        assertEquals("cdn.example.com", tls.getString("verifyPeerCertByName"))
        assertEquals("http/1.1", tls.getJSONArray("alpn").getString(0))
        val hu = ss.getJSONObject("httpupgradeSettings")
        assertEquals("/upgrade", hu.getString("path"))
        assertEquals("app.example.com", hu.getString("host"))

        val ssUser = Base64.getEncoder().encodeToString("aes-128-gcm:secret".toByteArray())
        val pluginNode = SubscriptionParser.tryParseUri("ss://$ssUser@198.51.100.1:2053/?plugin=v2ray-plugin%3Btls#Plugin")
        assertNotNull(pluginNode)
        assertTrue(pluginNode!!.ssPlugin.contains("v2ray-plugin"))
        var pluginRejected = false
        try {
            XrayConfigBuilder.buildJson(pluginNode, VpnRouteMode.GLOBAL)
        } catch (_: IllegalArgumentException) {
            pluginRejected = true
        }
        assertTrue("Unsupported Shadowsocks SIP003 plugin must fail explicitly", pluginRejected)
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

        assertTrue(jsonBypass.contains("\"dns-ir\""))
        assertTrue(jsonBypass.contains("\"expectIPs\""))
        assertTrue(jsonBypass.contains("217.218.155.155"))
        val irDns = obj.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertFalse("dns-ir must allow DoH fallback on mobile carriers", irDns.getBoolean("skipFallback"))
        assertFalse(jsonBypass.contains("\"network\": \"tcp,udp\""))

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

        val sockopt = obj.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("sockopt")
        assertEquals(25, sockopt.getInt("tcpKeepAliveIdle"))
        assertEquals(10, sockopt.getInt("tcpKeepAliveInterval"))
        assertFalse(sockopt.has("tcpNoDelay"))
        assertFalse(sockopt.has("tcpUserTimeout"))

        val jsonGlobal = XrayConfigBuilder.buildJson(node, VpnRouteMode.GLOBAL)
        assertEquals("AsIs", JSONObject(jsonGlobal).getJSONObject("routing").getString("domainStrategy"))
        assertTrue(PrefsStore.CURATED_IRAN_APPS.isNotEmpty())
    }

    @Test
    fun cdnHostFallbackAndTurboModeAndRedirectSafety() {
        // 1. Domain host fallback when wsHost is empty (ws + httpupgrade + xhttp)
        val wsNoHost = SubscriptionParser.tryParseUri(
            "vless://00000000-0000-0000-0000-000000000000@cdn.example.org:80?type=ws&security=none&path=%2Fstream#NoHost"
        )!!
        val wsJson = JSONObject(XrayConfigBuilder.buildJson(wsNoHost, VpnRouteMode.GLOBAL))
        val wsHeader = wsJson.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("wsSettings")
            .getString("host")
        assertEquals("cdn.example.org", wsHeader)

        // 2. Bare IP must NOT emit bogus Host header fallback
        val wsIp = SubscriptionParser.tryParseUri(
            "vless://00000000-0000-0000-0000-000000000000@198.51.100.42:80?type=ws&security=none&path=%2Fstream#IpOnly"
        )!!
        val wsIpSettings = JSONObject(XrayConfigBuilder.buildJson(wsIp, VpnRouteMode.GLOBAL))
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("wsSettings")
        assertFalse(wsIpSettings.has("host"))
        assertFalse(wsIpSettings.has("headers"))

        // 3. Turbo Fast Mode allows QUIC UDP:443 instead of blocking it
        val turboJson = JSONObject(XrayConfigBuilder.buildJson(wsNoHost, VpnRouteMode.GLOBAL, turboFastMode = true))
        val turboRules = turboJson.getJSONObject("routing").getJSONArray("rules")
        var hasQuicBlockInTurbo = false
        for (i in 0 until turboRules.length()) {
            val r = turboRules.getJSONObject(i)
            if (r.optString("network") == "udp" && r.optInt("port") == 443 && r.optString("outboundTag") == "block") {
                hasQuicBlockInTurbo = true
            }
        }
        assertFalse("Turbo Fast Mode should allow QUIC UDP:443", hasQuicBlockInTurbo)

        // 4. Redirect safety blocks HTTPS -> HTTP downgrade
        assertFalse(SubscriptionParser.isSafeRedirect("https://a.example/sub", "http://b.example/sub", allowInsecureHttp = false))
        assertFalse(SubscriptionParser.isSafeRedirect("https://a.example/sub", "ftp://b.example/sub", allowInsecureHttp = false))
        assertTrue(SubscriptionParser.isSafeRedirect("https://a.example/sub", "https://b.example/sub", allowInsecureHttp = false))
        assertFalse(com.xgate.android.core.SafeUpdateChecker.isSafeRedirect("https://api.github.com/a", "http://evil.example/a"))
        assertTrue(com.xgate.android.core.SafeUpdateChecker.isSafeRedirect("https://api.github.com/a", "https://github.com/a"))
        assertEquals(5 * 1024 * 1024, SubscriptionParser.MAX_RESPONSE_BYTES)
        assertEquals(2_000, SubscriptionParser.MAX_NODES)

        // 5. Persian + English localization resolves cleanly
        val fa = com.xgate.android.core.resolveUiStrings("fa")
        assertTrue(fa.isPersian)
        assertEquals("اتصال", fa.tabVpn)
        assertEquals("تنظیم خودکار", fa.autoTune)
        val en = com.xgate.android.core.resolveUiStrings("en")
        assertFalse(en.isPersian)
        assertEquals("VPN", en.tabVpn)
        assertEquals("Auto-Tune", en.autoTune)
    }

    @Test
    fun sanitizeDisplayNameAndConnectionTunerAndNodeCap() {
        val dirty = "Server\u0000\u0007\n\u202E Name  " + "A".repeat(200)
        val clean = SubscriptionParser.sanitizeDisplayName(dirty)
        assertFalse(clean.contains('\u0000'))
        assertFalse(clean.contains('\u202E'))
        assertFalse(clean.contains('\n'))
        assertTrue(clean.length <= 128)

        val persian = SubscriptionParser.sanitizeDisplayName("سرور تست ایران")
        assertEquals("سرور تست ایران", persian)

        val manyLines = (1..2100).joinToString("\n") {
            "vless://00000000-0000-0000-0000-000000000000@198.51.100.1:${1000 + (it % 50000)}?security=tls#N$it"
        }
        assertEquals(SubscriptionParser.MAX_NODES, SubscriptionParser.parseSubscriptionText(manyLines).size)

        assertEquals(1280, com.xgate.android.core.ConnectionTuner.sanitizeMtu(900))
        assertEquals(1500, com.xgate.android.core.ConnectionTuner.sanitizeMtu(9000))
        assertTrue(com.xgate.android.core.ConnectionTuner.isValidProbeHost("1.1.1.1"))
        assertTrue(com.xgate.android.core.ConnectionTuner.isValidProbeHost("cdn.example.com"))
        assertFalse(com.xgate.android.core.ConnectionTuner.isValidProbeHost("-c 1 1.1.1.1"))
        assertFalse(com.xgate.android.core.ConnectionTuner.isValidProbeHost("1.1.1.1;id"))

        val pingOut = """
            64 bytes from 1.1.1.1: icmp_seq=1 ttl=56 time=40.0 ms
            64 bytes from 1.1.1.1: icmp_seq=2 ttl=56 time=50.0 ms
            2 packets transmitted, 2 received, 0% packet loss, time 1001ms
        """.trimIndent()
        val summary = com.xgate.android.core.ConnectionTuner.parsePingStats(pingOut)
        assertEquals(45, summary.avgRttMs)
        assertEquals(10, summary.jitterMs)
        assertEquals(0, summary.packetLossPct)

        assertFalse(com.xgate.android.core.ConnectionTuner.recommendProfile(1280, 300, 60, 15).first)
        assertTrue(com.xgate.android.core.ConnectionTuner.recommendProfile(1460, 45, 5, 0).first)
    }

    @Test
    fun sourceAndManifestSecurityInvariants() {
        val mainDir = File("src/main")
        if (!mainDir.exists()) return

        // 1. Zero trust-all TLS bypasses anywhere in app/src/main
        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files", ktFiles.size >= 10)
        for (f in ktFiles) {
            val txt = f.readText()
            assertFalse("X509TrustManager bypass forbidden in ${f.name}", txt.contains("X509TrustManager"))
            assertFalse("HostnameVerifier bypass forbidden in ${f.name}", txt.contains("HostnameVerifier"))
        }

        // 2. Verify IPv6 TUN route exists in XGateVpnService (prevents dual-stack IPv6 leaks)
        val vpnSrc = File("src/main/java/com/xgate/android/vpn/XGateVpnService.kt").readText()
        assertTrue("VpnService must capture ::/0 IPv6 route", vpnSrc.contains("addRoute(\"::\", 0)"))

        // 3. Play-Safe Manifest invariants (strip XML comments before checking permissions/actions)
        val manifest = File("src/main/AndroidManifest.xml").readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        assertTrue("usesCleartextTraffic must be false", manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("allowBackup must be false", manifest.contains("android:allowBackup=\"false\""))
        assertFalse("REQUEST_INSTALL_PACKAGES forbidden", manifest.contains("REQUEST_INSTALL_PACKAGES"))
        assertFalse("QUERY_ALL_PACKAGES forbidden", manifest.contains("QUERY_ALL_PACKAGES"))
        assertFalse("Custom widget toggle action must not be in exported intent-filter", manifest.contains("ACTION_TOGGLE_VPN"))

        // 4. SafeUpdateChecker hardening
        val updSrc = File("src/main/java/com/xgate/android/core/SafeUpdateChecker.kt").readText()
        assertTrue("SafeUpdateChecker must disable auto-redirects", updSrc.contains("followRedirects(false)"))
        assertTrue("SafeUpdateChecker must bound manifest size", updSrc.contains("MAX_MANIFEST_BYTES"))
    }
}
