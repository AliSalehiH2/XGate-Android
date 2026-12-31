package com.xgate.android.core

import com.xgate.android.model.ProxyProtocol
import com.xgate.android.model.ServerNode
import com.xgate.android.model.VpnRouteMode
import org.json.JSONArray
import org.json.JSONObject

object XrayConfigBuilder {
    const val LOCAL_SOCKS_PORT = 20808

    fun buildJson(
        node: ServerNode,
        routeMode: VpnRouteMode,
        socksPort: Int = LOCAL_SOCKS_PORT,
        pretty: Boolean = true,
        turboFastMode: Boolean = false
    ): String {
        val proxyOutbound = buildProxyOutbound(node)
        val directOutbound = JSONObject().apply {
            put("tag", "direct")
            put("protocol", "freedom")
            put("streamSettings", JSONObject().apply {
                put("sockopt", JSONObject().apply {
                    put("domainStrategy", "UseIPv4")
                })
            })
        }

        val outbounds = JSONArray().apply {
            put(proxyOutbound)
            put(directOutbound)
            put(JSONObject().apply {
                put("tag", "dns-out")
                put("protocol", "dns")
            })
            put(JSONObject().apply {
                put("tag", "block")
                put("protocol", "blackhole")
            })
        }

        val routingRules = JSONArray().apply {
            // Intercept port 53 UDP/TCP DNS queries from hev-socks5-tunnel -> resolve cleanly via encrypted DoH
            put(JSONObject().apply {
                put("type", "field")
                put("inboundTag", JSONArray().apply { put("socks-in") })
                put("port", 53)
                put("outboundTag", "dns-out")
            })
            if (routeMode == VpnRouteMode.BYPASS_IRAN) {
                // Iran DNS MUST bypass the foreign tunnel directly for true IR GeoDNS edges
                put(JSONObject().apply {
                    put("type", "field")
                    put("inboundTag", JSONArray().apply { put("dns-ir") })
                    put("outboundTag", "direct")
                })
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply { put("217.218.155.155/32") })
                    put("outboundTag", "direct")
                })
            }
            put(JSONObject().apply {
                put("type", "field")
                put("inboundTag", JSONArray().apply { put("dns-remote") })
                put("outboundTag", "proxy")
            })
            put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().apply {
                    put("1.1.1.1/32")
                    put("1.0.0.1/32")
                    put("8.8.8.8/32")
                    put("8.8.4.4/32")
                })
                put("outboundTag", "proxy")
            })
            // Block QUIC (UDP:443) by default so Chrome/Gemini/YouTube stay on reliable TCP inside tunnel;
            // allow HTTP/3 QUIC when opt-in Turbo Fast Mode is enabled.
            if (!turboFastMode) {
                put(JSONObject().apply {
                    put("type", "field")
                    put("inboundTag", JSONArray().apply { put("socks-in") })
                    put("network", "udp")
                    put("port", 443)
                    put("outboundTag", "block")
                })
            }
            put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().apply { put("geoip:private") })
                put("outboundTag", "direct")
            })
        }

        if (routeMode == VpnRouteMode.BYPASS_IRAN) {
            // Strictly IP-based Bypass IR (Chocolate4U geoip:ir covers IR + ArvanCloud, DerakCloud, IranServer, ParsPack).
            // Omitting blind geosite:category-ir + omitting catch-all proxy rule fixes non-.ir Iranian sites
            // AND keeps censored Cloudflare-hosted domains safely inside the VPN (expectIPs discards 10.10.34.x sinkholes).
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().apply { put("geoip:ir") })
                put("outboundTag", "direct")
            })
        } else {
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("network", "tcp,udp")
                put("outboundTag", "proxy")
            })
        }

        val dnsHosts = JSONObject().apply {
            put("cloudflare-dns.com", JSONArray().apply { put("1.1.1.1"); put("1.0.0.1") })
            put("one.one.one.one", JSONArray().apply { put("1.1.1.1"); put("1.0.0.1") })
            put("dns.google", JSONArray().apply { put("8.8.8.8"); put("8.8.4.4") })
        }
        val dnsServers = JSONArray()
        if (routeMode == VpnRouteMode.BYPASS_IRAN) {
            dnsServers.put(JSONObject().apply {
                put("tag", "dns-ir")
                put("address", "217.218.155.155")
                put("port", 53)
                put("domains", JSONArray().apply {
                    put("geosite:category-ir")
                    put("domain:ir")
                })
                put("expectIPs", JSONArray().apply { put("geoip:ir") })
                // Allow fallback to DoH if carrier drops/blocks TIC DNS 217.218.155.155:53
                put("skipFallback", false)
            })
        }
        dnsServers.put("https://1.1.1.1/dns-query")
        dnsServers.put("https://8.8.8.8/dns-query")
        dnsServers.put("1.1.1.1")

        val domainStrategy = if (routeMode == VpnRouteMode.BYPASS_IRAN) "IPIfNonMatch" else "AsIs"

        val root = JSONObject().apply {
            // Keep warning logs so real connection/DNS faults appear in Diagnostics
            put("log", JSONObject().apply { put("loglevel", "warning") })
            put("policy", JSONObject().apply {
                put("levels", JSONObject().apply {
                    put("0", JSONObject().apply {
                        put("handshake", 8)
                        put("connIdle", 300)
                        put("uplinkOnly", 2)
                        put("downlinkOnly", 5)
                    })
                })
            })
            put("dns", JSONObject().apply {
                put("tag", "dns-remote")
                put("hosts", dnsHosts)
                put("servers", dnsServers)
                put("queryStrategy", "UseIPv4")
                put("disableFallback", false)
            })
            put("inbounds", JSONArray().apply {
                put(JSONObject().apply {
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("port", socksPort)
                    put("protocol", "socks")
                    put("settings", JSONObject().apply {
                        put("auth", "noauth")
                        put("udp", true)
                    })
                    put("sniffing", JSONObject().apply {
                        put("enabled", true)
                        put("destOverride", JSONArray().apply {
                            put("http")
                            put("tls")
                            put("quic")
                        })
                        put("routeOnly", true)
                    })
                })
            })
            put("outbounds", outbounds)
            put("routing", JSONObject().apply {
                put("domainStrategy", domainStrategy)
                put("rules", routingRules)
            })
        }

        return if (pretty) root.toString(2) else root.toString()
    }

    private fun buildProxyOutbound(node: ServerNode): JSONObject {
        val ob = JSONObject().apply { put("tag", "proxy") }

        when (node.protocol) {
            ProxyProtocol.VLESS -> {
                ob.put("protocol", "vless")
                val user = JSONObject().apply {
                    put("id", node.uuidOrPassword)
                    put("encryption", node.encryption.ifBlank { "none" })
                    if (node.flow.isNotBlank()) put("flow", node.flow)
                }
                ob.put("settings", JSONObject().apply {
                    put("vnext", JSONArray().apply {
                        put(JSONObject().apply {
                            put("address", node.host)
                            put("port", node.port)
                            put("users", JSONArray().apply { put(user) })
                        })
                    })
                })
            }

            ProxyProtocol.SHADOWSOCKS -> {
                require(node.ssPlugin.isBlank()) {
                    "Shadowsocks SIP003 plugin ('${node.ssPlugin}') is not supported by Xray-core's built-in Shadowsocks outbound."
                }
                ob.put("protocol", "shadowsocks")
                ob.put("settings", JSONObject().apply {
                    put("servers", JSONArray().apply {
                        put(JSONObject().apply {
                            put("address", node.host)
                            put("port", node.port)
                            put("method", node.ssMethod)
                            put("password", node.uuidOrPassword)
                        })
                    })
                })
            }

            ProxyProtocol.TROJAN -> {
                ob.put("protocol", "trojan")
                ob.put("settings", JSONObject().apply {
                    put("servers", JSONArray().apply {
                        put(JSONObject().apply {
                            put("address", node.host)
                            put("port", node.port)
                            put("password", node.uuidOrPassword)
                        })
                    })
                })
            }

            ProxyProtocol.VMESS -> {
                ob.put("protocol", "vmess")
                ob.put("settings", JSONObject().apply {
                    put("vnext", JSONArray().apply {
                        put(JSONObject().apply {
                            put("address", node.host)
                            put("port", node.port)
                            put("users", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("id", node.uuidOrPassword)
                                    put("alterId", node.alterId)
                                    put("security", node.encryption.ifBlank { "auto" })
                                })
                            })
                        })
                    })
                })
            }
        }

        ob.put("streamSettings", buildStreamSettings(node))
        return ob
    }

    private fun buildStreamSettings(node: ServerNode): JSONObject {
        val net = node.network.ifBlank { "tcp" }
        val sec = node.security.ifBlank { "none" }
        val ss = JSONObject().apply {
            put("network", net)
            put("security", sec)
            put("sockopt", JSONObject().apply {
                put("domainStrategy", "UseIPv4")
                put("tcpKeepAliveIdle", 25)
                put("tcpKeepAliveInterval", 10)
            })
        }

        if (sec == "reality") {
            ss.put("realitySettings", JSONObject().apply {
                put("serverName", node.sni.ifBlank { "www.microsoft.com" })
                put("fingerprint", node.fingerprint.ifBlank { "chrome" })
                put("publicKey", node.realityPublicKey)
                put("shortId", node.realityShortId)
                put("spiderX", node.realitySpiderX.ifBlank { "/" })
            })
        } else if (sec == "tls") {
            // NOTE: Xray-core 26.x removed legacy "allowInsecure": true.
            // Enforce strict TLS by default and support Xray 26+ pinnedPeerCertSha256 (pcs) / verifyPeerCertByName (vcn).
            ss.put("tlsSettings", JSONObject().apply {
                put("serverName", node.sni.ifBlank { node.host })
                put("fingerprint", node.fingerprint.ifBlank { "chrome" })
                if (node.pinnedPeerCertSha256.isNotBlank()) {
                    put("pinnedPeerCertSha256", node.pinnedPeerCertSha256)
                }
                if (node.verifyPeerCertByName.isNotBlank()) {
                    put("verifyPeerCertByName", node.verifyPeerCertByName)
                }
                if (node.alpn.isNotBlank()) {
                    val alpnArr = JSONArray()
                    node.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { alpnArr.put(it) }
                    put("alpn", alpnArr)
                } else if (net == "ws" || net == "httpupgrade") {
                    put("alpn", JSONArray().apply { put("http/1.1") })
                }
            })
        }

        val effectiveHttpHost = resolveHttpHostHeader(node)
        when (net) {
            "ws" -> {
                ss.put("wsSettings", JSONObject().apply {
                    put("path", node.wsPath.ifBlank { "/" })
                    if (effectiveHttpHost.isNotBlank()) {
                        put("headers", JSONObject().apply { put("Host", effectiveHttpHost) })
                    }
                })
            }
            "httpupgrade" -> {
                ss.put("httpupgradeSettings", JSONObject().apply {
                    put("path", node.wsPath.ifBlank { "/" })
                    if (effectiveHttpHost.isNotBlank()) put("host", effectiveHttpHost)
                })
            }
            "grpc" -> {
                ss.put("grpcSettings", JSONObject().apply {
                    put("serviceName", node.grpcServiceName)
                })
            }
            "xhttp", "splithttp" -> {
                ss.put("xhttpSettings", JSONObject().apply {
                    put("path", node.wsPath.ifBlank { "/" })
                    if (effectiveHttpHost.isNotBlank()) put("host", effectiveHttpHost)
                })
            }
        }

        return ss
    }

    private fun resolveHttpHostHeader(node: ServerNode): String {
        if (node.wsHost.isNotBlank()) return node.wsHost
        if (node.sni.isNotBlank() && !isIpLiteral(node.sni)) return node.sni
        if (node.host.isNotBlank() && !isIpLiteral(node.host)) return node.host
        return ""
    }

    private fun isIpLiteral(value: String): Boolean {
        val v = value.trim().trim('[', ']')
        if (v.isEmpty()) return false
        if (v.contains(':')) return true
        val parts = v.split('.')
        return parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }
}
