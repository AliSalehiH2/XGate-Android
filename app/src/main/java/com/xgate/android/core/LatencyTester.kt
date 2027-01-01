package com.xgate.android.core

import com.xgate.android.model.ServerNode
import com.xgate.android.model.VpnRouteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.Libv2ray
import java.net.InetSocketAddress
import java.net.Socket

object LatencyTester {

    private const val MAX_CONCURRENT_PROBES = 3

    suspend fun measureRealDelay(node: ServerNode): Int? = withContext(Dispatchers.IO) {
        // First try real Xray core outbound delay (TLS + proxy handshake + HTTP 204)
        val realMs = runCatching {
            val cfg = XrayConfigBuilder.buildJson(
                node = node,
                routeMode = VpnRouteMode.GLOBAL,
                socksPort = 20899,
                pretty = false
            )
            val delay = Libv2ray.measureOutboundDelay(cfg, "https://www.gstatic.com/generate_204")
            if (delay > 0 && delay < 15000) delay.toInt() else null
        }.getOrNull()

        if (realMs != null) return@withContext realMs

        // Fallback to raw TCP handshake ping
        measureTcpOnce(node.host, node.port, 2500)
    }

    fun measureTcpOnce(host: String, port: Int, timeoutMs: Int = 2500): Int? {
        return runCatching {
            Socket().use { sock ->
                val t0 = System.nanoTime()
                sock.connect(InetSocketAddress(host, port), timeoutMs)
                val dt = (System.nanoTime() - t0) / 1_000_000.0
                dt.toInt().coerceAtLeast(1)
            }
        }.getOrNull()
    }

    suspend fun pingAllNodes(
        nodes: List<ServerNode>,
        onNodeTested: ((ServerNode) -> Unit)? = null
    ): List<ServerNode> = coroutineScope {
        val gate = Semaphore(MAX_CONCURRENT_PROBES)
        nodes.map { node ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val rtt = measureRealDelay(node)
                    val updated = node.copy(latencyMs = rtt)
                    onNodeTested?.invoke(updated)
                    updated
                }
            }
        }.awaitAll()
    }
}
