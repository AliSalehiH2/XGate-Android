package com.xgate.android.core

import com.xgate.android.model.ServerNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class MtuProbeResult(
    val mtu: Int,
    val success: Boolean,
    val avgMs: Int?,
    val detail: String
)

data class PingSummary(
    val avgRttMs: Int?,
    val jitterMs: Int?,
    val packetLossPct: Int
)

data class NetworkTuneReport(
    val bestMtu: Int,
    val mtuResults: List<MtuProbeResult>,
    val avgRttMs: Int?,
    val jitterMs: Int?,
    val packetLossPct: Int,
    val bestNode: ServerNode?,
    val recommendedTurbo: Boolean,
    val recommendationReason: String,
    val probeHost: String
)

/**
 * Real Path MTU discovery (ICMP DF via /system/bin/ping with no shell),
 * TCP RTT/jitter/loss probing, and Safe vs Turbo recommendation helper.
 */
object ConnectionTuner {
    const val DEFAULT_MTU = 1280
    const val TURBO_DEFAULT_MTU = 1420
    val CANDIDATE_MTUS = listOf(1500, 1460, 1420, 1360, 1280)

    private val SAFE_HOST_REGEX = Regex("^[A-Za-z0-9.:\\-]{1,253}$")
    private val PING_TIME_REGEX = Regex("time[=<]([0-9]+(?:\\.[0-9]+)?)\\s*ms", RegexOption.IGNORE_CASE)
    private val LOSS_REGEX = Regex("([0-9]+(?:\\.[0-9]+)?)%\\s*(?:packet\\s+)?loss", RegexOption.IGNORE_CASE)

    fun sanitizeMtu(value: Int): Int = value.coerceIn(1280, 1500)

    fun isValidProbeHost(host: String): Boolean {
        val h = host.trim()
        if (h.isEmpty() || h.startsWith("-") || h.startsWith(".") || h.contains("..")) return false
        return SAFE_HOST_REGEX.matches(h)
    }

    fun parsePingStats(output: String): PingSummary {
        val samples = PING_TIME_REGEX.findAll(output)
            .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
            .toList()
        val loss = LOSS_REGEX.find(output)
            ?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()?.coerceIn(0, 100)
            ?: if (samples.isEmpty()) 100 else 0
        if (samples.isEmpty()) return PingSummary(null, null, loss)
        val avg = samples.average().toInt().coerceAtLeast(1)
        val jitter = if (samples.size >= 2) {
            samples.zipWithNext { a, b -> abs(b - a) }.average().toInt()
        } else 0
        return PingSummary(avg, jitter, loss)
    }

    fun recommendProfile(
        bestMtu: Int,
        avgRttMs: Int?,
        jitterMs: Int?,
        packetLossPct: Int
    ): Pair<Boolean, String> {
        val safeMtu = sanitizeMtu(bestMtu)
        val noisy = packetLossPct >= 10 || (jitterMs ?: 0) >= 40 || (avgRttMs ?: 0) >= 250 || safeMtu <= 1360
        return if (noisy) {
            false to "High latency/loss or tight MTU ($safeMtu) detected — Standard Safe Mode gives steadier sessions."
        } else {
            true to "Clean link (MTU $safeMtu, ${avgRttMs ?: "--"} ms, ${packetLossPct}% loss) — Turbo can boost speed, but use with caution for sensitive traffic."
        }
    }

    suspend fun probePathMtu(
        host: String,
        onProgress: ((MtuProbeResult) -> Unit)? = null
    ): List<MtuProbeResult> = withContext(Dispatchers.IO) {
        val target = host.trim()
        val pingBin = listOf("/system/bin/ping", "/system/xbin/ping").firstOrNull { File(it).canExecute() }
        if (!isValidProbeHost(target) || target.contains(":") || pingBin == null) {
            val fallback = MtuProbeResult(
                mtu = DEFAULT_MTU,
                success = true,
                avgMs = null,
                detail = if (pingBin == null) "ICMP ping unavailable on device; using safe baseline" else "Using safe baseline MTU"
            )
            onProgress?.invoke(fallback)
            return@withContext listOf(fallback)
        }

        val results = mutableListOf<MtuProbeResult>()
        for (mtu in CANDIDATE_MTUS) {
            val payload = (mtu - 28).coerceAtLeast(1200)
            val res = runCatching {
                val proc = ProcessBuilder(
                    pingBin, "-c", "1", "-W", "1", "-M", "do", "-s", payload.toString(), target
                )
                    .redirectErrorStream(true)
                    .start()
                val finished = proc.waitFor(2200, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    return@runCatching MtuProbeResult(mtu, false, null, "Timed out")
                }
                val text = proc.inputStream.bufferedReader().use { it.readText().take(2048) }
                val summary = parsePingStats(text)
                if (proc.exitValue() == 0 && summary.avgRttMs != null) {
                    MtuProbeResult(mtu, true, summary.avgRttMs, "${summary.avgRttMs} ms")
                } else if (text.contains("frag", true) || text.contains("message too long", true)) {
                    MtuProbeResult(mtu, false, null, "Fragmented")
                } else {
                    MtuProbeResult(mtu, false, null, "Dropped")
                }
            }.getOrElse {
                MtuProbeResult(mtu, false, null, "Blocked")
            }
            results.add(res)
            onProgress?.invoke(res)
        }
        results
    }

    suspend fun probeTcpLatencyAndJitter(
        host: String,
        port: Int,
        samples: Int = 5
    ): PingSummary = withContext(Dispatchers.IO) {
        val rtts = mutableListOf<Int>()
        repeat(samples) {
            val ms = LatencyTester.measureTcpOnce(host, port, 1800)
            if (ms != null) rtts.add(ms)
        }
        if (rtts.isEmpty()) return@withContext PingSummary(null, null, 100)
        val loss = (((samples - rtts.size) * 100.0) / samples).toInt().coerceIn(0, 100)
        val avg = rtts.average().toInt().coerceAtLeast(1)
        val jitter = if (rtts.size >= 2) {
            rtts.zipWithNext { a, b -> abs(b - a) }.average().toInt()
        } else 0
        PingSummary(avg, jitter, loss)
    }

    suspend fun runAutoTune(
        nodes: List<ServerNode>,
        preferredHost: String = "1.1.1.1",
        onStage: ((String) -> Unit)? = null,
        onMtuResult: ((MtuProbeResult) -> Unit)? = null,
        onNodeTested: ((ServerNode) -> Unit)? = null
    ): NetworkTuneReport {
        val probeTarget = preferredHost.trim().takeIf { isValidProbeHost(it) && !it.contains(":") } ?: "1.1.1.1"
        onStage?.invoke("Testing Path MTU ($probeTarget)...")
        val mtuResults = probePathMtu(probeTarget, onMtuResult)
        val passedMtu = mtuResults.filter { it.success }.maxOfOrNull { it.mtu } ?: DEFAULT_MTU

        var bestNode: ServerNode? = null
        if (nodes.isNotEmpty()) {
            onStage?.invoke("Benchmarking ${nodes.size} server(s) live...")
            val tested = LatencyTester.pingAllNodes(nodes, onNodeTested)
            bestNode = tested.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! }
        }

        val probeSummary = if (bestNode != null) {
            onStage?.invoke("Measuring jitter & loss on ${bestNode.name}...")
            probeTcpLatencyAndJitter(bestNode.host, bestNode.port, samples = 5)
        } else {
            PingSummary(null, null, 0)
        }

        val (recTurbo, reason) = recommendProfile(
            bestMtu = passedMtu,
            avgRttMs = probeSummary.avgRttMs ?: bestNode?.latencyMs,
            jitterMs = probeSummary.jitterMs,
            packetLossPct = probeSummary.packetLossPct
        )
        return NetworkTuneReport(
            bestMtu = sanitizeMtu(passedMtu),
            mtuResults = mtuResults,
            avgRttMs = probeSummary.avgRttMs ?: bestNode?.latencyMs,
            jitterMs = probeSummary.jitterMs,
            packetLossPct = probeSummary.packetLossPct,
            bestNode = bestNode,
            recommendedTurbo = recTurbo,
            recommendationReason = reason,
            probeHost = probeTarget
        )
    }
}
