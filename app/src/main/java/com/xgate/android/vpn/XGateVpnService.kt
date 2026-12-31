package com.xgate.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xgate.android.MainActivity
import com.xgate.android.R
import com.xgate.android.XGateApplication
import com.xgate.android.core.LatencyTester
import com.xgate.android.core.PrefsStore
import com.xgate.android.core.XrayConfigBuilder
import com.xgate.android.model.ServerNode
import com.xgate.android.model.VpnRouteMode
import com.xgate.android.model.VpnState
import com.xgate.android.model.VpnTelemetry
import com.xgate.android.widget.XGateWidgetUpdater
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class XGateVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reloadMutex = Mutex()
    private lateinit var prefs: PrefsStore

    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var activeNode: ServerNode? = null
    private var currentRouteMode: VpnRouteMode = VpnRouteMode.BYPASS_IRAN
    private var startedAtMs: Long = 0L

    private var statsJob: Job? = null
    private var watchdogJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var screenReceiver: BroadcastReceiver? = null
    @Volatile private var lastNetworkSwitchAt: Long = 0L
    @Volatile private var isStopping: Boolean = false
    @Volatile private var isScreenOn: Boolean = true
    @Volatile private var lastTrafficTotalForWatchdog: Long = 0L
    @Volatile private var lastNotifTitle: String = ""
    @Volatile private var lastNotifText: String = ""
    @Volatile private var lastNotifLatencyMs: Int = -1
    @Volatile private var lastWidgetUpdateAtMs: Long = 0L

    private var prevRxBytes: Long = 0L
    private var prevTxBytes: Long = 0L
    private var lastStatsSampleAtMs: Long = 0L

    private val callbackHandler = object : CoreCallbackHandler {
        override fun startup(): Long {
            appendLog("[Xray] Core started.")
            return 0L
        }

        override fun shutdown(): Long {
            appendLog("[Xray] Core stopped.")
            return 0L
        }

        override fun onEmitStatus(code: Long, msg: String?): Long {
            if (!msg.isNullOrBlank()) appendLog("[Xray] $msg")
            return 0L
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = (application as XGateApplication).prefs
        isScreenOn = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        createNotificationChannel()
        registerScreenStateReceiver()
    }

    private fun registerScreenStateReceiver() {
        if (screenReceiver != null) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenOn = false
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        val wasOff = !isScreenOn
                        isScreenOn = true
                        if (wasOff && !isStopping && startedAtMs > 0L) {
                            sampleTunnelStatsOnce()
                            XGateWidgetUpdater.updateAll(this@XGateVpnService)
                            lastWidgetUpdateAtMs = System.currentTimeMillis()
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            ContextCompat.registerReceiver(this, rx, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiver = rx
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn(userInitiated = true)
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                val nodeId = intent.getStringExtra(EXTRA_NODE_ID) ?: prefs.selectedNodeId
                val node = prefs.loadAllNodes().firstOrNull { it.id == nodeId } ?: prefs.resolveSelectedNode()
                if (node != null && vpnInterface != null && !isStopping) {
                    currentRouteMode = prefs.routeMode
                    activeNode = node
                    prefs.selectedNodeId = node.id
                    scope.launch { hotReloadActiveNode(node) }
                } else {
                    XGateWidgetUpdater.updateAll(this)
                }
            }
            ACTION_START, null -> {
                val nodeId = intent?.getStringExtra(EXTRA_NODE_ID) ?: prefs.selectedNodeId
                prefs.selectedNodeId = nodeId
                isStopping = false
                startForegroundVpn(buildNotification("Connecting...", "Initializing XGate core"))
                scope.launch {
                    startVpnInternal(nodeId)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun startVpnInternal(nodeId: String?) {
        val node = prefs.loadAllNodes().firstOrNull { it.id == nodeId } ?: prefs.resolveSelectedNode()
        if (node == null) {
            updateState(
                VpnState.ERROR,
                health = "No Node",
                error = "Sync your subscription or select a server node first."
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        currentRouteMode = prefs.routeMode
        activeNode = node
        prefs.selectedNodeId = node.id

        updateState(
            state = VpnState.CONNECTING,
            node = node,
            health = "Starting Core"
        )
        appendLog("[XGate] Connecting to ${node.name} (${node.protocolBadge}) [${currentRouteMode.displayName}]...")

        try {
            statsJob?.cancel()
            watchdogJob?.cancel()
            networkCallback?.let { cb ->
                runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
            }
            networkCallback = null
            ensureGeoAssetsExtracted()
            Libv2ray.initCoreEnv(filesDir.absolutePath, "")

            stopCoreAndTunnelOnly()

            val turbo = prefs.turboFastMode
            val mtu = if (turbo) maxOf(prefs.mtu, 1420) else prefs.mtu
            val builder = Builder()
                .setSession("XGate VPN")
                .setMtu(mtu)
                .addAddress("10.10.14.1", 30)
                .addRoute("0.0.0.0", 0)
                // Capture IPv6 default route too so dual-stack mobile/Wi-Fi IPv6 traffic cannot leak outside TUN!
                .addAddress("fdfe:dcba:9876::1", 126)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .setBlocking(false)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            // Always bypass self to guarantee zero routing loops
            runCatching { builder.addDisallowedApplication(packageName) }

            // User-excluded apps (e.g., Iranian banks, Snapp, Digikala)
            val pm = packageManager
            for (pkg in prefs.excludedPackages) {
                val installed = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkg, 0)
                    }
                }.isSuccess
                if (installed) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }

            val tun = builder.establish()
                ?: throw IllegalStateException("Android VpnService permission denied or revoked.")
            vpnInterface = tun

            val xrayConfig = XrayConfigBuilder.buildJson(
                node = node,
                routeMode = currentRouteMode,
                socksPort = XrayConfigBuilder.LOCAL_SOCKS_PORT,
                pretty = true,
                turboFastMode = turbo
            )

            val controller = Libv2ray.newCoreController(callbackHandler)
            coreController = controller
            controller.startLoop(xrayConfig, 0)

            waitForSocksReady(XrayConfigBuilder.LOCAL_SOCKS_PORT)

            val hevYamlFile = File(filesDir, "hev-socks5-tunnel.yaml")
            hevYamlFile.writeText(buildHevYaml(mtu, XrayConfigBuilder.LOCAL_SOCKS_PORT, turbo))
            val started = TProxyService.TProxyStartService(hevYamlFile.absolutePath, tun.fd)
            if (!started) {
                throw IllegalStateException("Failed to start hev-socks5-tunnel packet bridge.")
            }

            startedAtMs = System.currentTimeMillis()
            prevRxBytes = 0L
            prevTxBytes = 0L
            lastStatsSampleAtMs = startedAtMs
            lastTrafficTotalForWatchdog = 0L
            lastNotifTitle = ""
            lastNotifText = ""
            lastNotifLatencyMs = -1
            lastWidgetUpdateAtMs = 0L
            isScreenOn = getSystemService(PowerManager::class.java)?.isInteractive ?: true

            registerNetworkMonitor()
            startStatsLoop()
            startWatchdogLoop()

            val initialDelay = runCatching {
                val d = controller.measureDelay("https://www.gstatic.com/generate_204")
                if (d > 0) d.toInt() else LatencyTester.measureTcpOnce(node.host, node.port)
            }.getOrNull()

            updateState(
                state = VpnState.CONNECTED,
                node = node,
                latencyMs = initialDelay,
                health = "Healthy",
                error = null
            )
            updateNotification("Connected • ${node.name}", "Encrypted tunnel active (${initialDelay ?: "--"} ms)")
            appendLog("[XGate] Tunnel active on ${node.name} (${initialDelay ?: "--"} ms).")
        } catch (t: Throwable) {
            appendLog("[ERROR] Connect failed: ${t.message}")
            stopCoreAndTunnelOnly()
            updateState(
                state = VpnState.ERROR,
                node = node,
                health = "Error",
                error = t.message ?: "Connection failed"
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun waitForSocksReady(port: Int) {
        val deadline = System.currentTimeMillis() + 4000L
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 150)
                    true
                }
            }.getOrDefault(false)
            if (ok) return
            Thread.sleep(60)
        }
    }

    private fun buildHevYaml(mtu: Int, socksPort: Int, turboFastMode: Boolean = false): String = buildString {
        val tcpBuf = if (turboFastMode) 131072 else 65536
        val udpBuf = if (turboFastMode) 1048576 else 524288
        appendLine("tunnel:")
        appendLine("  mtu: $mtu")
        appendLine("  ipv4: 10.10.14.1")
        appendLine("  ipv6: 'fdfe:dcba:9876::1'")
        appendLine("socks5:")
        appendLine("  port: $socksPort")
        appendLine("  address: 127.0.0.1")
        appendLine("  udp: 'udp'")
        appendLine("misc:")
        appendLine("  tcp-buffer-size: $tcpBuf")
        appendLine("  udp-recv-buffer-size: $udpBuf")
        appendLine("  tcp-read-write-timeout: 180000")
        appendLine("  udp-read-write-timeout: 45000")
        appendLine("  log-level: error")
    }

    private fun ensureGeoAssetsExtracted() {
        val forceRefresh = prefs.geoVersion != PrefsStore.BUNDLED_GEO_VERSION
        for (assetName in listOf("geoip.dat", "geosite.dat")) {
            val target = File(filesDir, assetName)
            if (forceRefresh || !target.exists() || target.length() < 1024L) {
                assets.open(assetName).use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                appendLog("[XGate] Extracted $assetName (${target.length() / 1024} KB).")
            }
        }
        if (forceRefresh) {
            prefs.geoVersion = PrefsStore.BUNDLED_GEO_VERSION
            appendLog("[XGate] Iran routing rules updated (${PrefsStore.BUNDLED_GEO_VERSION}).")
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val now = System.currentTimeMillis()
                if (now - lastNetworkSwitchAt > 3000L && startedAtMs > 0L && !isStopping) {
                    lastNetworkSwitchAt = now
                    appendLog("[Net] Underlying network changed — verifying tunnel health...")
                    scope.launch { verifyOrReconnectOnNetworkShift() }
                }
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private suspend fun verifyOrReconnectOnNetworkShift() {
        delay(800)
        if (isStopping) return
        val ctrl = coreController ?: return
        val probe = runCatching { ctrl.measureDelay("https://www.gstatic.com/generate_204") }.getOrElse { -1L }
        if (probe <= 0L) {
            appendLog("[Watchdog] Socket stalled after network switch; refreshing Xray outbound...")
            hotReloadActiveNode(activeNode ?: return)
        } else {
            appendLog("[Net] Tunnel survived handover cleanly (${probe} ms).")
            _telemetry.value = _telemetry.value.copy(latencyMs = probe.toInt(), healthState = "Healthy")
        }
    }

    private fun sampleTunnelStatsOnce() {
        val stats = runCatching { TProxyService.TProxyGetStats() }.getOrNull() ?: return
        if (stats.size < 4) return
        val now = System.currentTimeMillis()
        val elapsedSec = ((now - lastStatsSampleAtMs).coerceAtLeast(1000L)) / 1000.0
        val tx = stats[1].coerceAtLeast(0L)
        val rx = stats[3].coerceAtLeast(0L)
        val rxRate = ((rx - prevRxBytes).coerceAtLeast(0L) / elapsedSec).toLong()
        val txRate = ((tx - prevTxBytes).coerceAtLeast(0L) / elapsedSec).toLong()
        prevRxBytes = rx
        prevTxBytes = tx
        lastStatsSampleAtMs = now
        val uptime = if (startedAtMs > 0L) (now - startedAtMs) / 1000L else 0L
        _telemetry.value = _telemetry.value.copy(
            rxBytes = rx,
            txBytes = tx,
            rxBps = rxRate,
            txBps = txRate,
            uptimeSec = uptime
        )
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive && !isStopping) {
                // Zero polling while screen is off to preserve Android Doze & battery.
                if (!isScreenOn) {
                    delay(5_000)
                    continue
                }
                val fg = isUiForeground
                delay(if (fg) 1_500L else 10_000L)
                if (!isScreenOn || isStopping) continue
                sampleTunnelStatsOnce()
                val now = System.currentTimeMillis()
                // Refresh widgets at most once per minute while screen is on (never every 3s!).
                if (!fg && now - lastWidgetUpdateAtMs >= 60_000L) {
                    XGateWidgetUpdater.updateAll(this@XGateVpnService)
                    lastWidgetUpdateAtMs = now
                }
            }
        }
    }

    private fun startWatchdogLoop() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var consecutiveFails = 0
            while (isActive && !isStopping) {
                // Adaptive interval: screen-on fg=30s, screen-on bg=60s, screen-off=180s.
                // When auto-failover is off, avoid periodic radio wakeups completely.
                val intervalMs = when {
                    !prefs.autoFailover -> 120_000L
                    !isScreenOn -> 180_000L
                    isUiForeground -> 30_000L
                    else -> 60_000L
                }
                delay(intervalMs)
                if (isStopping) break
                val ctrl = coreController
                val node = activeNode ?: continue
                if (ctrl == null || !ctrl.isRunning) {
                    appendLog("[Watchdog] Xray core inactive; recovering...")
                    hotReloadActiveNode(node)
                    consecutiveFails = 0
                    continue
                }
                if (!prefs.autoFailover) {
                    // Only ensure core stays alive; skip HTTPS probes when auto-failover is disabled.
                    continue
                }

                // If real traffic flowed cleanly since the last tick, skip artificial HTTPS probe (saves radio battery!).
                val stats = runCatching { TProxyService.TProxyGetStats() }.getOrNull()
                val totalTraffic = if (stats != null && stats.size >= 4) {
                    stats[1].coerceAtLeast(0L) + stats[3].coerceAtLeast(0L)
                } else {
                    lastTrafficTotalForWatchdog
                }
                val trafficDelta = totalTraffic - lastTrafficTotalForWatchdog
                lastTrafficTotalForWatchdog = totalTraffic
                if (trafficDelta > 4096L && _telemetry.value.state == VpnState.CONNECTED) {
                    consecutiveFails = 0
                    continue
                }

                // Also skip waking cellular radio for idle probes when screen is off unless stale.
                if (!isScreenOn && consecutiveFails == 0) {
                    continue
                }

                val delayMs = runCatching {
                    ctrl.measureDelay("https://www.gstatic.com/generate_204").toInt()
                }.getOrNull()?.takeIf { it in 1..12000 }

                if (delayMs != null) {
                    consecutiveFails = 0
                    val prevLat = lastNotifLatencyMs
                    _telemetry.value = _telemetry.value.copy(
                        state = VpnState.CONNECTED,
                        latencyMs = delayMs,
                        healthState = "Healthy"
                    )
                    // Only push notification/widget IPC when latency shifts meaningfully (>=20ms) or state changes.
                    if (prevLat < 0 || kotlin.math.abs(delayMs - prevLat) >= 20) {
                        updateNotification("Connected • ${node.name}", "Encrypted • ${delayMs} ms", delayMs)
                        if (isScreenOn) {
                            XGateWidgetUpdater.updateAll(this@XGateVpnService)
                            lastWidgetUpdateAtMs = System.currentTimeMillis()
                        }
                    }
                } else {
                    consecutiveFails++
                    appendLog("[Watchdog] Health probe failed ($consecutiveFails/2).")
                    _telemetry.value = _telemetry.value.copy(healthState = "Degraded ($consecutiveFails/2)")
                    if (consecutiveFails >= 2) {
                        consecutiveFails = 0
                        attemptSelfHealOrFailover(node)
                    }
                }
            }
        }
    }

    private suspend fun attemptSelfHealOrFailover(currentNode: ServerNode) {
        _telemetry.value = _telemetry.value.copy(
            state = VpnState.RECONNECTING,
            healthState = "Auto-Healing"
        )
        val candidates = prefs.loadAllNodes()
        var target = currentNode
        if (prefs.autoFailover && candidates.size > 1) {
            appendLog("[Failover] Benchmarking ${candidates.size} nodes to find healthiest route...")
            val tested = LatencyTester.pingAllNodes(candidates)
            val best = tested.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! }
            if (best != null && best.id != currentNode.id) {
                appendLog("[Failover] Switching to faster healthy node: ${best.name} (${best.latencyMs} ms)")
                target = best
                prefs.selectedNodeId = best.id
                activeNode = best
            }
        }
        hotReloadActiveNode(target)
    }

    private suspend fun hotReloadActiveNode(node: ServerNode) = reloadMutex.withLock {
        if (isStopping) return@withLock
        val tun = vpnInterface ?: return@withLock
        runCatching { TProxyService.TProxyStopService() }
        runCatching { coreController?.stopLoop() }
        delay(200)

        try {
            val turbo = prefs.turboFastMode
            val effectiveMtu = if (turbo) maxOf(prefs.mtu, 1420) else prefs.mtu
            val xrayConfig = XrayConfigBuilder.buildJson(
                node = node,
                routeMode = currentRouteMode,
                socksPort = XrayConfigBuilder.LOCAL_SOCKS_PORT,
                pretty = true,
                turboFastMode = turbo
            )
            val controller = Libv2ray.newCoreController(callbackHandler)
            coreController = controller
            controller.startLoop(xrayConfig, 0)
            waitForSocksReady(XrayConfigBuilder.LOCAL_SOCKS_PORT)

            val hevYamlFile = File(filesDir, "hev-socks5-tunnel.yaml")
            hevYamlFile.writeText(buildHevYaml(effectiveMtu, XrayConfigBuilder.LOCAL_SOCKS_PORT, turbo))
            TProxyService.TProxyStartService(hevYamlFile.absolutePath, tun.fd)

            val rtt = runCatching { controller.measureDelay("https://www.gstatic.com/generate_204").toInt() }.getOrNull()
            _telemetry.value = _telemetry.value.copy(
                state = VpnState.CONNECTED,
                activeNodeId = node.id,
                activeNodeName = node.name,
                latencyMs = rtt,
                healthState = "Recovered",
                failoverCount = _telemetry.value.failoverCount + 1,
                lastError = null
            )
            updateNotification("Connected • ${node.name}", "Auto-recovered • ${rtt ?: "--"} ms")
            appendLog("[Watchdog] Reconnected cleanly on ${node.name}.")
            XGateWidgetUpdater.updateAll(this@XGateVpnService)
        } catch (t: Throwable) {
            appendLog("[Watchdog] Reload failed: ${t.message}")
            _telemetry.value = _telemetry.value.copy(
                state = VpnState.ERROR,
                healthState = "Error",
                lastError = t.message
            )
            XGateWidgetUpdater.updateAll(this@XGateVpnService)
        }
    }

    private fun stopCoreAndTunnelOnly() {
        runCatching { TProxyService.TProxyStopService() }
        runCatching { coreController?.stopLoop() }
        coreController = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    private fun stopVpn(userInitiated: Boolean) {
        isStopping = true
        statsJob?.cancel()
        watchdogJob?.cancel()
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        stopCoreAndTunnelOnly()
        startedAtMs = 0L
        if (userInitiated) appendLog("[XGate] Disconnected by user.")
        _telemetry.value = VpnTelemetry(
            state = VpnState.DISCONNECTED,
            routeMode = prefs.routeMode,
            healthState = "Idle",
            logs = _telemetry.value.logs
        )
        XGateWidgetUpdater.updateAll(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        appendLog("[XGate] VPN permission revoked by OS or another VPN.")
        stopVpn(userInitiated = false)
        super.onRevoke()
    }

    override fun onDestroy() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        stopCoreAndTunnelOnly()
        scope.cancel()
        super.onDestroy()
    }

    private fun updateState(
        state: VpnState,
        node: ServerNode? = activeNode,
        latencyMs: Int? = _telemetry.value.latencyMs,
        health: String = _telemetry.value.healthState,
        error: String? = null
    ) {
        _telemetry.value = _telemetry.value.copy(
            state = state,
            activeNodeId = node?.id,
            activeNodeName = node?.name ?: "Not Connected",
            routeMode = currentRouteMode,
            latencyMs = latencyMs,
            healthState = health,
            lastError = error
        )
        XGateWidgetUpdater.updateAll(this)
    }

    private fun startForegroundVpn(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "XGate VPN Tunnel",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent encrypted VPN tunnel status"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, XGateVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_shield)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun updateNotification(title: String, text: String, latencyHintMs: Int = -1) {
        if (title == lastNotifTitle && text == lastNotifText) return
        lastNotifTitle = title
        lastNotifText = text
        if (latencyHintMs >= 0) lastNotifLatencyMs = latencyHintMs
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        mgr.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    companion object {
        const val ACTION_START = "com.xgate.android.START"
        const val ACTION_STOP = "com.xgate.android.STOP"
        const val ACTION_RELOAD = "com.xgate.android.RELOAD"
        const val EXTRA_NODE_ID = "node_id"
        private const val CHANNEL_ID = "xgate_vpn_channel"
        private const val NOTIFICATION_ID = 1001

        private val _telemetry = MutableStateFlow(VpnTelemetry())
        val telemetry: StateFlow<VpnTelemetry> = _telemetry.asStateFlow()

        @Volatile
        private var isUiForeground: Boolean = false

        fun setUiForeground(foreground: Boolean) {
            isUiForeground = foreground
        }

        private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        fun appendLog(msg: String) {
            val line = "[${LocalTime.now().format(timeFmt)}] $msg"
            val updated = (_telemetry.value.logs + line).takeLast(150)
            _telemetry.value = _telemetry.value.copy(logs = updated)
        }

        fun clearLogs() {
            _telemetry.value = _telemetry.value.copy(logs = emptyList())
        }

        fun start(context: Context, nodeId: String? = null) {
            val i = Intent(context, XGateVpnService::class.java).apply {
                action = ACTION_START
                if (nodeId != null) putExtra(EXTRA_NODE_ID, nodeId)
            }
            context.startForegroundService(i)
        }

        fun stop(context: Context) {
            val i = Intent(context, XGateVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(i)
        }

        fun reloadActive(context: Context, nodeId: String? = null) {
            val i = Intent(context, XGateVpnService::class.java).apply {
                action = ACTION_RELOAD
                if (nodeId != null) putExtra(EXTRA_NODE_ID, nodeId)
            }
            context.startService(i)
        }
    }
}
