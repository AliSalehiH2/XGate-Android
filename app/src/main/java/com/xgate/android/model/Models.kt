package com.xgate.android.model

enum class ProxyProtocol {
    VLESS,
    SHADOWSOCKS,
    TROJAN,
    VMESS
}

enum class VpnRouteMode(val displayName: String, val subtitle: String) {
    BYPASS_IRAN("Bypass Iran", "Iranian apps, sites & IPs go direct • Everything else encrypted"),
    GLOBAL("Global True VPN", "Every packet forced cleanly through the encrypted tunnel")
}

enum class VpnState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

data class ServerNode(
    val id: String,
    val name: String,
    val protocol: ProxyProtocol,
    val host: String,
    val port: Int,
    val rawUri: String,
    val uuidOrPassword: String = "",
    val encryption: String = "none",
    val flow: String = "",
    val alterId: Int = 0,
    val ssMethod: String = "",
    val ssPlugin: String = "",
    val network: String = "tcp",
    val security: String = "none",
    val sni: String = "",
    val fingerprint: String = "chrome",
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val realitySpiderX: String = "/",
    val alpn: String = "",
    val wsHost: String = "",
    val wsPath: String = "/",
    val grpcServiceName: String = "",
    val allowInsecure: Boolean = false,
    val pinnedPeerCertSha256: String = "",
    val verifyPeerCertByName: String = "",
    val latencyMs: Int? = null
) {
    val protocolBadge: String
        get() = when (protocol) {
            ProxyProtocol.VLESS -> if (security.equals("reality", true)) "VLESS · REALITY" else "VLESS"
            ProxyProtocol.SHADOWSOCKS -> if (ssMethod.startsWith("2022-", true)) "SS-2022" else "SHADOWSOCKS"
            ProxyProtocol.TROJAN -> "TROJAN"
            ProxyProtocol.VMESS -> "VMESS"
        }
}

data class SubscriptionInfo(
    val url: String = "",
    val lastSyncedUnix: Long = 0L,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireUnix: Long = 0L,
    val nodes: List<ServerNode> = emptyList(),
    val planName: String = ""
)

data class VpnTelemetry(
    val state: VpnState = VpnState.DISCONNECTED,
    val activeNodeId: String? = null,
    val activeNodeName: String = "Not Connected",
    val routeMode: VpnRouteMode = VpnRouteMode.BYPASS_IRAN,
    val latencyMs: Int? = null,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxBps: Long = 0L,
    val txBps: Long = 0L,
    val uptimeSec: Long = 0L,
    val healthState: String = "Idle",
    val failoverCount: Int = 0,
    val lastError: String? = null,
    val logs: List<String> = emptyList()
)

data class AppPackageInfo(
    val packageName: String,
    val label: String,
    val isIranPreset: Boolean
)
