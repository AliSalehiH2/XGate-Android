package com.xgate.android.ui

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xgate.android.BuildConfig
import com.xgate.android.R
import com.xgate.android.core.AvailableUpdate
import com.xgate.android.core.ConnectionTuner
import com.xgate.android.core.LatencyTester
import com.xgate.android.core.LocalStrings
import com.xgate.android.core.MergedNodeEntry
import com.xgate.android.core.MtuProbeResult
import com.xgate.android.core.NetworkTuneReport
import com.xgate.android.core.PrefsStore
import com.xgate.android.core.SafeUpdateChecker
import com.xgate.android.core.SubscriptionParser
import com.xgate.android.core.resolveUiStrings
import com.xgate.android.model.AppPackageInfo
import com.xgate.android.model.ServerNode
import com.xgate.android.model.SubscriptionInfo
import com.xgate.android.model.VpnRouteMode
import com.xgate.android.model.VpnState
import com.xgate.android.vpn.XGateVpnService
import com.xgate.android.widget.XGateCompactWidgetProvider
import com.xgate.android.widget.XGateLargeWidgetProvider
import com.xgate.android.widget.XGateWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class XGateTab(val label: String, val icon: ImageVector) {
    VPN("VPN", Icons.Outlined.Shield),
    NODES("Nodes", Icons.Outlined.Dns),
    APPS("Apps", Icons.Outlined.Apps),
    LOGS("Logs", Icons.Outlined.Terminal)
}

@Composable
fun XGateApp(
    prefs: PrefsStore,
    onConnectRequest: (String?) -> Unit,
    onDisconnectRequest: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val telemetry by XGateVpnService.telemetry.collectAsState()

    var currentTab by remember { mutableStateOf(XGateTab.VPN) }
    var subUrl by remember { mutableStateOf(prefs.subscriptionUrl) }
    var subscription by remember { mutableStateOf(prefs.loadSubscription()) }
    var extraSubscriptions by remember { mutableStateOf(prefs.loadExtraSubscriptions()) }
    var customNodes by remember { mutableStateOf(prefs.loadCustomNodes()) }
    val mergedNodes = remember(subscription, extraSubscriptions, customNodes) {
        prefs.loadMergedNodes(subscription, extraSubscriptions, customNodes)
    }
    var selectedNodeId by remember {
        mutableStateOf(prefs.selectedNodeId ?: mergedNodes.firstOrNull()?.node?.id)
    }
    var routeMode by remember { mutableStateOf(prefs.routeMode) }
    var autoFailover by remember { mutableStateOf(prefs.autoFailover) }
    var turboFastMode by remember { mutableStateOf(prefs.turboFastMode) }
    var pendingTurboConfirm by remember { mutableStateOf(false) }
    var pendingInsecureNode by remember { mutableStateOf<ServerNode?>(null) }
    var mtu by remember { mutableStateOf(prefs.mtu) }
    var appLanguage by remember { mutableStateOf(prefs.appLanguage) }
    val strings = remember(appLanguage) { resolveUiStrings(appLanguage) }
    var excludedPkgs by remember { mutableStateOf(prefs.excludedPackages) }

    var isSyncing by remember { mutableStateOf(false) }
    var isAddingSource by remember { mutableStateOf(false) }
    var isPinging by remember { mutableStateOf(false) }
    var pendingPingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var timedOutIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isTuning by remember { mutableStateOf(false) }
    var tuningStage by remember { mutableStateOf("") }
    var tuningMtuResults by remember { mutableStateOf<List<MtuProbeResult>>(emptyList()) }
    var pendingTuneReport by remember { mutableStateOf<NetworkTuneReport?>(null) }
    var syncError by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<AvailableUpdate?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusNote by remember { mutableStateOf<String?>(null) }

    fun applySingleNodeLatency(tested: ServerNode) {
        pendingPingIds = pendingPingIds - tested.id
        timedOutIds = if (tested.latencyMs == null) timedOutIds + tested.id else timedOutIds - tested.id
        subscription?.let { s ->
            if (s.nodes.any { it.id == tested.id }) {
                subscription = s.copy(nodes = s.nodes.map { if (it.id == tested.id) tested else it })
            }
        }
        if (extraSubscriptions.isNotEmpty()) {
            extraSubscriptions = extraSubscriptions.map { s ->
                if (s.nodes.any { it.id == tested.id }) {
                    s.copy(nodes = s.nodes.map { if (it.id == tested.id) tested else it })
                } else s
            }
        }
        if (customNodes.any { it.id == tested.id }) {
            customNodes = customNodes.map { if (it.id == tested.id) tested else it }
        }
    }

    fun persistCurrentNodeLists() {
        subscription?.let { prefs.saveSubscription(it) }
        if (extraSubscriptions.isNotEmpty()) prefs.saveExtraSubscriptions(extraSubscriptions)
        if (customNodes.isNotEmpty()) prefs.saveCustomNodes(customNodes)
    }

    fun resetTuningDefaults() {
        prefs.resetTuningToDefault()
        mtu = ConnectionTuner.DEFAULT_MTU
        turboFastMode = false
        autoFailover = true
        tuningStage = ""
        tuningMtuResults = emptyList()
        pendingTuneReport = null
        Toast.makeText(context, strings.resetDefaultDone, Toast.LENGTH_SHORT).show()
        if (telemetry.state == VpnState.CONNECTED) {
            XGateVpnService.reloadActive(context, selectedNodeId)
        }
    }

    fun startAutoTune() {
        if (isTuning) return
        val allNodes = mergedNodes.map { it.node }
        val activeHost = mergedNodes.firstOrNull { it.node.id == selectedNodeId }?.node?.host
            ?: allNodes.firstOrNull()?.host
            ?: "1.1.1.1"
        scope.launch {
            isTuning = true
            isPinging = allNodes.isNotEmpty()
            pendingPingIds = allNodes.map { it.id }.toSet()
            timedOutIds = emptySet()
            tuningStage = "Starting Path MTU probe..."
            tuningMtuResults = emptyList()
            val report = runCatching {
                ConnectionTuner.runAutoTune(
                    nodes = allNodes,
                    preferredHost = activeHost,
                    onStage = { st -> scope.launch { tuningStage = st } },
                    onMtuResult = { r -> scope.launch { tuningMtuResults = tuningMtuResults + r } },
                    onNodeTested = { tested -> scope.launch { applySingleNodeLatency(tested) } }
                )
            }.onFailure { err ->
                tuningStage = "Tune error: ${err.message}"
                Toast.makeText(context, "Auto-Tune failed: ${err.message}", Toast.LENGTH_SHORT).show()
            }.getOrNull()
            persistCurrentNodeLists()
            pendingPingIds = emptySet()
            isPinging = false
            isTuning = false
            if (report != null) {
                tuningStage = "Done • Best MTU ${report.bestMtu}"
                pendingTuneReport = report
            }
        }
    }

    fun openUrlInBrowser(url: String) {
        if (!url.startsWith("https://", ignoreCase = true)) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show()
        }
    }

    fun checkForUpdates(showToast: Boolean) {
        if (isCheckingUpdate) return
        scope.launch {
            isCheckingUpdate = true
            updateStatusNote = null
            runCatching { SafeUpdateChecker.checkForUpdate() }
                .onSuccess { upd ->
                    availableUpdate = upd
                    updateStatusNote = if (upd != null) {
                        "v${upd.versionName} available"
                    } else {
                        "Up to date (v${BuildConfig.VERSION_NAME})"
                    }
                    if (showToast && upd == null) {
                        Toast.makeText(context, "You have the latest version", Toast.LENGTH_SHORT).show()
                    }
                }
                .onFailure {
                    updateStatusNote = "Check failed"
                    if (showToast) {
                        Toast.makeText(context, "Could not reach update server", Toast.LENGTH_SHORT).show()
                    }
                }
            isCheckingUpdate = false
        }
    }

    // Play-Safe browser-only version check + auto-sync on startup (no APK download or install permissions!)
    LaunchedEffect(Unit) {
        launch {
            runCatching { SafeUpdateChecker.checkForUpdate() }.onSuccess { upd ->
                if (upd != null) {
                    availableUpdate = upd
                    updateStatusNote = "v${upd.versionName} available"
                }
            }
        }
        val cur = subscription
        val nowSec = System.currentTimeMillis() / 1000L
        val needsFullSync = subUrl.isNotBlank() && (cur == null || cur.nodes.isEmpty())
        val needsQuotaRefresh = subUrl.isNotBlank() && cur != null && cur.nodes.isNotEmpty() && (nowSec - cur.lastSyncedUnix) > 6 * 3600L
        if (needsFullSync) {
            isSyncing = true
            runCatching {
                withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(subUrl) }
            }.onSuccess { info ->
                val tested = LatencyTester.pingAllNodes(info.nodes)
                val finalInfo = info.copy(nodes = tested)
                prefs.saveSubscription(finalInfo)
                subscription = finalInfo
                val best = tested.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! } ?: tested.firstOrNull()
                if (best != null) {
                    selectedNodeId = best.id
                    prefs.selectedNodeId = best.id
                }
                XGateVpnService.appendLog("[Sync] Loaded ${finalInfo.nodes.size} nodes from subscription.")
            }.onFailure { err ->
                syncError = err.message
                XGateVpnService.appendLog("[Sync] Auto-sync failed: ${err.message}")
            }
            isSyncing = false
        } else if (needsQuotaRefresh) {
            // Lightweight background quota/expiry refresh (zero node re-pinging!)
            runCatching {
                withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(subUrl) }
            }.onSuccess { fresh ->
                val latMap = cur!!.nodes.associate { it.id to it.latencyMs }
                val merged = fresh.copy(nodes = fresh.nodes.map { n -> n.copy(latencyMs = latMap[n.id]) })
                prefs.saveSubscription(merged)
                subscription = merged
            }
        }
    }

    fun refreshMainSubscription() {
        if (subUrl.isBlank() || isSyncing) return
        scope.launch {
            isSyncing = true
            syncError = null
            prefs.subscriptionUrl = subUrl
            runCatching {
                withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(subUrl) }
            }.onSuccess { info ->
                val oldMap = subscription?.nodes?.associate { it.id to it.latencyMs }.orEmpty()
                val kept = info.copy(nodes = info.nodes.map { n -> n.copy(latencyMs = oldMap[n.id]) })
                prefs.saveSubscription(kept)
                subscription = kept
                Toast.makeText(context, "Plan & nodes updated", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                syncError = err.message
            }
            isSyncing = false
        }
    }

    val selectedNode = remember(mergedNodes, selectedNodeId) {
        mergedNodes.firstOrNull { it.node.id == selectedNodeId }?.node ?: mergedNodes.firstOrNull()?.node
    }

    CompositionLocalProvider(LocalStrings provides strings) {
    Scaffold(
        containerColor = ObsidianColors.BgCanvas,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianColors.BgSidebar)
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "XGATE",
                            fontFamily = FontDisplay,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            letterSpacing = 1.2.sp,
                            color = ObsidianColors.TextPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = ObsidianColors.AccentTeal.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, ObsidianColors.AccentTeal.copy(alpha = 0.35f))
                        ) {
                            Text(
                                "TRUE VPN",
                                fontFamily = FontMono,
                                fontSize = 10.sp,
                                color = ObsidianColors.AccentTeal,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Image(
                            painter = painterResource(R.drawable.iran_flag_lion),
                            contentDescription = "Iran",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .width(26.dp)
                                .height(15.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                    Text(
                        strings.appSubtitle,
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextMuted
                    )
                }

                StatusPill(state = telemetry.state, health = telemetry.healthState)
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = ObsidianColors.BgSidebar,
                tonalElevation = 0.dp
            ) {
                XGateTab.entries.forEach { tab ->
                    val tabLabel = when (tab) {
                        XGateTab.VPN -> strings.tabVpn
                        XGateTab.NODES -> strings.tabNodes
                        XGateTab.APPS -> strings.tabApps
                        XGateTab.LOGS -> strings.tabLogs
                    }
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tabLabel) },
                        label = {
                            Text(
                                tabLabel,
                                fontFamily = FontUi,
                                fontSize = 11.sp,
                                fontWeight = if (currentTab == tab) FontWeight.SemiBold else FontWeight.Normal
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ObsidianColors.AccentTeal,
                            selectedTextColor = ObsidianColors.AccentTeal,
                            indicatorColor = ObsidianColors.AccentTeal.copy(alpha = 0.14f),
                            unselectedIconColor = ObsidianColors.TextMuted,
                            unselectedTextColor = ObsidianColors.TextMuted
                        )
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().background(ObsidianColors.BgCanvas)) {
                when (currentTab) {
                XGateTab.VPN -> VpnDashboardScreen(
                    state = telemetry.state,
                    activeNode = selectedNode,
                    hasSubUrl = subUrl.isNotBlank(),
                    subscription = subscription,
                    isSyncingSub = isSyncing,
                    onRefreshSub = { refreshMainSubscription() },
                    availableUpdate = availableUpdate,
                    onOpenUpdateInBrowser = { upd -> openUrlInBrowser(upd.downloadPageUrl) },
                    rxBps = telemetry.rxBps,
                    txBps = telemetry.txBps,
                    rxBytes = telemetry.rxBytes,
                    txBytes = telemetry.txBytes,
                    latencyMs = telemetry.latencyMs ?: selectedNode?.latencyMs,
                    uptimeSec = telemetry.uptimeSec,
                    failoverCount = telemetry.failoverCount,
                    lastError = telemetry.lastError ?: syncError,
                    routeMode = routeMode,
                    autoFailover = autoFailover,
                    turboFastMode = turboFastMode,
                    onToggleConnect = {
                        when (telemetry.state) {
                            VpnState.CONNECTED, VpnState.CONNECTING, VpnState.RECONNECTING -> onDisconnectRequest()
                            else -> {
                                val target = selectedNode
                                if (target != null && isPlaintextNode(target)) {
                                    pendingInsecureNode = target
                                } else {
                                    onConnectRequest(target?.id)
                                }
                            }
                        }
                    },
                    onRouteModeChange = { mode ->
                        routeMode = mode
                        prefs.routeMode = mode
                        XGateWidgetUpdater.updateAll(context)
                        if (telemetry.state == VpnState.CONNECTED) {
                            onConnectRequest(selectedNode?.id)
                        }
                    },
                    onAutoFailoverChange = { enabled ->
                        autoFailover = enabled
                        prefs.autoFailover = enabled
                    },
                    onTurboFastModeChange = { enabled ->
                        if (enabled && !turboFastMode) {
                            pendingTurboConfirm = true
                        } else {
                            turboFastMode = enabled
                            prefs.turboFastMode = enabled
                            if (telemetry.state == VpnState.CONNECTED) {
                                XGateVpnService.reloadActive(context, selectedNode?.id)
                            }
                        }
                    },
                    mtu = mtu,
                    isTuning = isTuning,
                    tuningStage = tuningStage,
                    tuningMtuResults = tuningMtuResults,
                    onAutoTune = { startAutoTune() },
                    onResetDefault = { resetTuningDefaults() },
                    onGoToNodes = { currentTab = XGateTab.NODES }
                )

                XGateTab.NODES -> NodesScreen(
                    subUrl = subUrl,
                    onSubUrlChange = { subUrl = it },
                    subscription = subscription,
                    extraSubscriptions = extraSubscriptions,
                    mergedNodes = mergedNodes,
                    selectedNodeId = selectedNode?.id,
                    isSyncing = isSyncing,
                    isAddingSource = isAddingSource,
                    isPinging = isPinging,
                    pendingPingIds = pendingPingIds,
                    timedOutIds = timedOutIds,
                    syncError = syncError,
                    onPasteAndSync = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                        if (!clip.isNullOrBlank()) {
                            subUrl = clip
                        }
                    },
                    onSync = {
                        scope.launch {
                            isSyncing = true
                            syncError = null
                            val errs = mutableListOf<String>()
                            if (subUrl.isNotBlank()) {
                                prefs.subscriptionUrl = subUrl
                                runCatching {
                                    withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(subUrl) }
                                }.onSuccess { info ->
                                    prefs.saveSubscription(info)
                                    subscription = info
                                }.onFailure { err ->
                                    errs.add("Main: ${err.message}")
                                }
                            }
                            if (extraSubscriptions.isNotEmpty()) {
                                val updatedExtras = extraSubscriptions.toMutableList()
                                for (idx in updatedExtras.indices) {
                                    val exUrl = updatedExtras[idx].url
                                    runCatching {
                                        withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(exUrl) }
                                    }.onSuccess { info ->
                                        updatedExtras[idx] = info
                                    }.onFailure { err ->
                                        errs.add("Extra: ${err.message}")
                                    }
                                }
                                prefs.saveExtraSubscriptions(updatedExtras)
                                extraSubscriptions = updatedExtras
                            }
                            val all = prefs.loadAllNodes(subscription, extraSubscriptions, customNodes)
                            if (all.isNotEmpty() && all.none { it.id == selectedNodeId }) {
                                selectedNodeId = all.first().id
                                prefs.selectedNodeId = all.first().id
                            }
                            if (errs.isNotEmpty()) {
                                syncError = errs.joinToString(" • ")
                            } else {
                                Toast.makeText(context, "Synced ${all.size} nodes", Toast.LENGTH_SHORT).show()
                            }
                            XGateWidgetUpdater.updateAll(context)
                            isSyncing = false
                        }
                    },
                    onAddSource = { rawInput ->
                        val text = rawInput.trim()
                        if (text.isBlank()) return@NodesScreen
                        val lines = text.split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                        val urlLines = lines.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
                        if (urlLines.isNotEmpty()) {
                            scope.launch {
                                isAddingSource = true
                                syncError = null
                                val updatedExtras = extraSubscriptions.toMutableList()
                                var addedNodes = 0
                                val errs = mutableListOf<String>()
                                for (u in urlLines) {
                                    runCatching {
                                        withContext(Dispatchers.IO) { SubscriptionParser.fetchAndParse(u) }
                                    }.onSuccess { info ->
                                        if (u.equals(subUrl.trim(), ignoreCase = true)) {
                                            prefs.saveSubscription(info)
                                            subscription = info
                                        } else {
                                            updatedExtras.removeAll { it.url.equals(u, ignoreCase = true) }
                                            updatedExtras.add(info)
                                        }
                                        addedNodes += info.nodes.size
                                    }.onFailure { err ->
                                        errs.add(err.message ?: "Failed to fetch $u")
                                    }
                                }
                                prefs.saveExtraSubscriptions(updatedExtras)
                                extraSubscriptions = updatedExtras
                                if (errs.isNotEmpty()) syncError = errs.joinToString(" • ")
                                Toast.makeText(context, "Added $addedNodes node(s)", Toast.LENGTH_SHORT).show()
                                XGateWidgetUpdater.updateAll(context)
                                isAddingSource = false
                            }
                        } else {
                            val parsed = SubscriptionParser.parseSubscriptionText(text)
                            if (parsed.isEmpty()) {
                                syncError = "Paste an http(s):// sub link OR vless://, ss://, trojan://, vmess:// link(s)."
                            } else {
                                syncError = null
                                val updatedCustom = customNodes.toMutableList()
                                for (n in parsed) {
                                    updatedCustom.removeAll { it.id == n.id }
                                    updatedCustom.add(n)
                                }
                                prefs.saveCustomNodes(updatedCustom)
                                customNodes = updatedCustom
                                selectedNodeId = parsed.first().id
                                prefs.selectedNodeId = parsed.first().id
                                XGateWidgetUpdater.updateAll(context)
                                Toast.makeText(context, "Added ${parsed.size} custom link(s)", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onRemoveExtraSub = { url ->
                        val next = extraSubscriptions.filterNot { it.url.equals(url, ignoreCase = true) }
                        prefs.saveExtraSubscriptions(next)
                        extraSubscriptions = next
                        val all = prefs.loadAllNodes(subscription, next, customNodes)
                        if (all.none { it.id == selectedNodeId }) {
                            selectedNodeId = all.firstOrNull()?.id
                            prefs.selectedNodeId = selectedNodeId
                        }
                        XGateWidgetUpdater.updateAll(context)
                    },
                    onRemoveCustomNode = { nodeId ->
                        val next = customNodes.filterNot { it.id == nodeId }
                        prefs.saveCustomNodes(next)
                        customNodes = next
                        if (selectedNodeId == nodeId) {
                            val fallback = prefs.loadAllNodes(subscription, extraSubscriptions, next).firstOrNull()?.id
                            selectedNodeId = fallback
                            prefs.selectedNodeId = fallback
                        }
                        XGateWidgetUpdater.updateAll(context)
                    },
                    onPingAll = {
                        val allNodes = mergedNodes.map { it.node }
                        if (allNodes.isEmpty() || isPinging) return@NodesScreen
                        scope.launch {
                            isPinging = true
                            pendingPingIds = allNodes.map { it.id }.toSet()
                            timedOutIds = emptySet()
                            LatencyTester.pingAllNodes(allNodes) { tested ->
                                scope.launch { applySingleNodeLatency(tested) }
                            }
                            persistCurrentNodeLists()
                            pendingPingIds = emptySet()
                            isPinging = false
                        }
                    },
                    onPickBest = {
                        val allNodes = mergedNodes.map { it.node }
                        val best = allNodes
                            .filter { it.latencyMs != null }
                            .minByOrNull { it.latencyMs!! }
                            ?: allNodes.firstOrNull()
                        if (best != null) {
                            selectedNodeId = best.id
                            prefs.selectedNodeId = best.id
                            XGateWidgetUpdater.updateAll(context)
                            if (telemetry.state == VpnState.CONNECTED) {
                                onConnectRequest(best.id)
                            }
                        }
                    },
                    onSelectNode = { node ->
                        selectedNodeId = node.id
                        prefs.selectedNodeId = node.id
                        XGateWidgetUpdater.updateAll(context)
                        if (telemetry.state == VpnState.CONNECTED) {
                            onConnectRequest(node.id)
                        }
                    }
                )

                XGateTab.APPS -> AppsSplitTunnelScreen(
                    excludedPackages = excludedPkgs,
                    onUpdateExcluded = { newSet ->
                        excludedPkgs = newSet
                        prefs.excludedPackages = newSet
                    }
                )

                XGateTab.LOGS -> LogsAndTuningScreen(
                    mtu = mtu,
                    onMtuChange = { v ->
                        mtu = v
                        prefs.mtu = v
                    },
                    isTuning = isTuning,
                    tuningStage = tuningStage,
                    tuningMtuResults = tuningMtuResults,
                    onAutoTune = { startAutoTune() },
                    onResetDefault = { resetTuningDefaults() },
                    appLanguage = appLanguage,
                    onAppLanguageChange = { lang ->
                        appLanguage = lang
                        prefs.appLanguage = lang
                    },
                    availableUpdate = availableUpdate,
                    isCheckingUpdate = isCheckingUpdate,
                    updateStatusNote = updateStatusNote,
                    onCheckUpdates = { checkForUpdates(showToast = true) },
                    onOpenUpdateInBrowser = { url -> openUrlInBrowser(url) },
                    logs = telemetry.logs,
                    onClearLogs = { XGateVpnService.clearLogs() },
                    onCopyLogs = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("XGate Logs", telemetry.logs.joinToString("\n")))
                        Toast.makeText(context, "Logs copied", Toast.LENGTH_SHORT).show()
                    }
                )
            }
            }
        }
    }

    if (pendingTurboConfirm) {
        AlertDialog(
            onDismissRequest = { pendingTurboConfirm = false },
            containerColor = ObsidianColors.BgCard,
            titleContentColor = ObsidianColors.TextPrimary,
            textContentColor = ObsidianColors.TextSecondary,
            title = { Text(strings.turboWarnTitle, fontWeight = FontWeight.SemiBold) },
            text = { Text(strings.turboWarnBody) },
            confirmButton = {
                TextButton(onClick = {
                    pendingTurboConfirm = false
                    turboFastMode = true
                    prefs.turboFastMode = true
                    if (mtu == ConnectionTuner.DEFAULT_MTU) {
                        mtu = ConnectionTuner.TURBO_DEFAULT_MTU
                        prefs.mtu = mtu
                    }
                    if (telemetry.state == VpnState.CONNECTED) {
                        XGateVpnService.reloadActive(context, selectedNode?.id)
                    }
                }) {
                    Text(strings.turboEnable, color = ObsidianColors.ChampagneGold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTurboConfirm = false }) {
                    Text(strings.turboStayStandard, color = ObsidianColors.TextSecondary)
                }
            }
        )
    }

    pendingTuneReport?.let { report ->
        AlertDialog(
            onDismissRequest = { pendingTuneReport = null },
            containerColor = ObsidianColors.BgCard,
            titleContentColor = ObsidianColors.TextPrimary,
            textContentColor = ObsidianColors.TextSecondary,
            title = { Text(strings.tuningTitle, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Best Path MTU: ${report.bestMtu}  •  RTT: ${report.avgRttMs?.let { "$it ms" } ?: "--"}  •  Jitter: ${report.jitterMs?.let { "$it ms" } ?: "--"}  •  Loss: ${report.packetLossPct}%",
                        fontFamily = FontMono,
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextPrimary
                    )
                    if (report.bestNode != null) {
                        Text(
                            "Fastest server: ${report.bestNode.name} (${report.bestNode.latencyMs ?: "--"} ms)",
                            fontSize = 12.sp,
                            color = ObsidianColors.AccentTeal
                        )
                    }
                    Text(report.recommendationReason, fontSize = 12.sp, color = ObsidianColors.TextSecondary)
                    Text(strings.tuningCaution, fontSize = 11.sp, color = ObsidianColors.StatusAmber)
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        mtu = report.bestMtu
                        prefs.mtu = report.bestMtu
                        turboFastMode = true
                        prefs.turboFastMode = true
                        report.bestNode?.let { best ->
                            selectedNodeId = best.id
                            prefs.selectedNodeId = best.id
                        }
                        pendingTuneReport = null
                        XGateWidgetUpdater.updateAll(context)
                        if (telemetry.state == VpnState.CONNECTED) {
                            XGateVpnService.reloadActive(context, selectedNodeId)
                        }
                    }) {
                        Text(strings.tuningApplyTurbo, color = ObsidianColors.ChampagneGold)
                    }
                    TextButton(onClick = {
                        mtu = report.bestMtu
                        prefs.mtu = report.bestMtu
                        turboFastMode = false
                        prefs.turboFastMode = false
                        report.bestNode?.let { best ->
                            selectedNodeId = best.id
                            prefs.selectedNodeId = best.id
                        }
                        pendingTuneReport = null
                        XGateWidgetUpdater.updateAll(context)
                        if (telemetry.state == VpnState.CONNECTED) {
                            XGateVpnService.reloadActive(context, selectedNodeId)
                        }
                    }) {
                        Text(strings.tuningApplySafe, color = ObsidianColors.AccentTeal)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTuneReport = null }) {
                    Text(strings.unencryptedCancel, color = ObsidianColors.TextSecondary)
                }
            }
        )
    }

    pendingInsecureNode?.let { insecureNode ->
        AlertDialog(
            onDismissRequest = { pendingInsecureNode = null },
            containerColor = ObsidianColors.BgCard,
            titleContentColor = ObsidianColors.TextPrimary,
            textContentColor = ObsidianColors.TextSecondary,
            title = { Text(strings.unencryptedTitle, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "'${insecureNode.name}' uses no transport encryption (${insecureNode.protocolBadge} · security=${insecureNode.security.ifBlank { "none" }})."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val targetId = insecureNode.id
                    pendingInsecureNode = null
                    onConnectRequest(targetId)
                }) {
                    Text(strings.unencryptedConnectAnyway, color = ObsidianColors.StatusAmber)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingInsecureNode = null }) {
                    Text(strings.unencryptedCancel, color = ObsidianColors.TextSecondary)
                }
            }
        )
    }
    }
}

@Composable
private fun StatusPill(state: VpnState, health: String) {
    val dotColor = when (state) {
        VpnState.CONNECTED -> ObsidianColors.StatusGreen
        VpnState.CONNECTING, VpnState.RECONNECTING -> ObsidianColors.StatusAmber
        VpnState.ERROR -> ObsidianColors.StatusRed
        VpnState.DISCONNECTED -> ObsidianColors.TextMuted
    }
    Surface(
        color = ObsidianColors.BgCard,
        shape = RoundedCornerShape(999.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(7.dp))
            val s = LocalStrings.current
            Text(
                when (state) {
                    VpnState.CONNECTED -> s.statusConnected
                    VpnState.CONNECTING -> s.statusConnecting
                    VpnState.RECONNECTING -> s.statusReconnecting
                    VpnState.ERROR -> s.statusError
                    VpnState.DISCONNECTED -> s.statusOff
                },
                fontFamily = FontMono,
                fontSize = 11.sp,
                color = ObsidianColors.TextSecondary
            )
        }
    }
}

@Composable
private fun VpnDashboardScreen(
    state: VpnState,
    activeNode: ServerNode?,
    hasSubUrl: Boolean,
    subscription: SubscriptionInfo?,
    isSyncingSub: Boolean,
    onRefreshSub: () -> Unit,
    availableUpdate: AvailableUpdate?,
    onOpenUpdateInBrowser: (AvailableUpdate) -> Unit,
    rxBps: Long,
    txBps: Long,
    rxBytes: Long,
    txBytes: Long,
    latencyMs: Int?,
    uptimeSec: Long,
    failoverCount: Int,
    lastError: String?,
    routeMode: VpnRouteMode,
    autoFailover: Boolean,
    turboFastMode: Boolean,
    onToggleConnect: () -> Unit,
    onRouteModeChange: (VpnRouteMode) -> Unit,
    onAutoFailoverChange: (Boolean) -> Unit,
    onTurboFastModeChange: (Boolean) -> Unit,
    mtu: Int,
    isTuning: Boolean,
    tuningStage: String,
    tuningMtuResults: List<MtuProbeResult>,
    onAutoTune: () -> Unit,
    onResetDefault: () -> Unit,
    onGoToNodes: () -> Unit
) {
    val isActive = state == VpnState.CONNECTED
    val isBusy = state == VpnState.CONNECTING || state == VpnState.RECONNECTING
    val isError = state == VpnState.ERROR

    val tricolourBrush = remember {
        Brush.verticalGradient(
            0.00f to Color(0xFF12B272),
            0.31f to Color(0xFF12B272),
            0.39f to Color(0xFFEAE6DC),
            0.61f to Color(0xFFEAE6DC),
            0.69f to Color(0xFFBC3444),
            1.00f to Color(0xFFBC3444)
        )
    }

    // Smooth GPU RenderNode-only animations (zero BlurEffect, zero shadow allocation)
    val bloomAlpha by animateFloatAsState(if (isBusy) 0.85f else 0f, tween(380), label = "bloomAlpha")
    val astrolabeAlpha by animateFloatAsState(
        targetValue = when {
            isBusy -> 0.78f
            isActive -> 0.20f
            else -> 0f
        },
        animationSpec = tween(420),
        label = "astrolabeAlpha"
    )
    val shamsaAlpha by animateFloatAsState(
        targetValue = when {
            isBusy -> 0.84f
            isActive -> 0.24f
            else -> 0f
        },
        animationSpec = tween(360),
        label = "shamsaAlpha"
    )
    val lionAlpha by animateFloatAsState(if (isBusy) 0.96f else 0f, tween(340), label = "lionAlpha")
    val iconAlpha by animateFloatAsState(if (isBusy) 0f else 1f, tween(220), label = "iconAlpha")
    val innerShineAlpha by animateFloatAsState(if (isBusy) 0.48f else 0f, tween(360), label = "innerShineAlpha")
    val ringAlpha by animateFloatAsState(
        targetValue = when {
            isBusy -> 1f
            isActive -> 0.96f
            else -> 0.46f
        },
        animationSpec = tween(300),
        label = "ringAlpha"
    )

    val inf = rememberInfiniteTransition(label = "shamsaOrb")
    val swordAngle by if (isBusy) inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1550, easing = LinearEasing)),
        label = "swordAngle"
    ) else remember { mutableFloatStateOf(0f) }
    val astrolabeAngle by if (isBusy || isActive) inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(if (isBusy) 26000 else 80000, easing = LinearEasing)),
        label = "astrolabeAngle"
    ) else remember { mutableFloatStateOf(0f) }
    val shamsaAngle by if (isBusy || isActive) inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(if (isBusy) 18000 else 60000, easing = LinearEasing)),
        label = "shamsaAngle"
    ) else remember { mutableFloatStateOf(0f) }
    val pulseScale by if (isBusy) inf.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(1350, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "lionPulse"
    ) else if (isActive) inf.animateFloat(
        initialValue = 1f,
        targetValue = 1.09f,
        animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "connPulse"
    ) else remember { mutableFloatStateOf(1f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
                    // Play-Safe update banner
        AnimatedVisibility(visible = availableUpdate != null) {
            if (availableUpdate != null) {
                Surface(
                    color = ObsidianColors.BgCard,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.5.dp, ObsidianColors.AccentTeal.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                "Update v${availableUpdate.versionName} Available",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.5.sp,
                                color = ObsidianColors.AccentTeal
                            )
                            Text(
                                availableUpdate.changelog.ifBlank { "Tap to open the download page in your browser." },
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = ObsidianColors.TextSecondary
                            )
                        }
                        OutlinedButton(
                            onClick = { onOpenUpdateInBrowser(availableUpdate) },
                            border = BorderStroke(1.dp, ObsidianColors.AccentTeal.copy(alpha = 0.5f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Open", fontSize = 11.5.sp, color = ObsidianColors.AccentTeal)
                        }
                    }
                }
            }
        }

        // 1-Tap Hero Connect Orb (Shamsa Astrolabe + Horizontal Iran Tricolour Bezel + Lion & Sun Reveal)
        // Zero rectangular ripple box on high-DPI phones (indication = null)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(276.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleConnect
                )
        ) {
            if (bloomAlpha > 0.01f) {
                Image(
                    painter = painterResource(R.drawable.orb_bloom),
                    contentDescription = null,
                    modifier = Modifier
                        .size(276.dp)
                        .graphicsLayer { alpha = bloomAlpha }
                )
            }
            if (astrolabeAlpha > 0.01f) {
                Image(
                    painter = painterResource(R.drawable.orb_astrolabe_outer),
                    contentDescription = null,
                    modifier = Modifier
                        .size(230.dp)
                        .graphicsLayer {
                            rotationZ = astrolabeAngle
                            alpha = astrolabeAlpha
                        }
                )
            }
            if (shamsaAlpha > 0.01f) {
                Image(
                    painter = painterResource(R.drawable.orb_shamsa_rosette),
                    contentDescription = null,
                    modifier = Modifier
                        .size(206.dp)
                        .graphicsLayer {
                            rotationZ = shamsaAngle
                            alpha = shamsaAlpha
                        }
                )
            }
            // Subtle breathing tricolour halo when connected
            if (isActive) {
                Canvas(
                    modifier = Modifier
                        .size(172.dp)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                            alpha = 0.34f
                        }
                ) {
                    drawCircle(
                        brush = tricolourBrush,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }
            }
            // Main horizontal Iran tricolour watch-bezel ring (Green top / Ivory mid / Crimson bottom)
            Canvas(
                modifier = Modifier
                    .size(152.dp)
                    .graphicsLayer { alpha = ringAlpha }
            ) {
                drawCircle(
                    color = Color(0xFF11141A)
                )
                drawCircle(
                    brush = if (isError) Brush.verticalGradient(listOf(ObsidianColors.StatusRed, ObsidianColors.StatusRed)) else tricolourBrush,
                    style = Stroke(width = 2.6.dp.toPx())
                )
            }
            // Curved champagne-gold shamshir-blade sweeping arc during Connecting
            // (sweepGradient starts at 3 o'clock / 0.0f clockwise -> stops aligned with startAngle=0f, sweep=108f)
            if (isBusy) {
                Canvas(
                    modifier = Modifier
                        .size(164.dp)
                        .graphicsLayer { rotationZ = swordAngle }
                ) {
                    val strokePx = 2.8.dp.toPx()
                    val inset = (164.dp.toPx() - 152.dp.toPx()) / 2f
                    drawArc(
                        brush = Brush.sweepGradient(
                            0.00f to Color.Transparent,
                            0.14f to Color(0x99E0BE6A),
                            0.29f to Color(0xFFF4DA90),
                            0.31f to Color.Transparent,
                            1.00f to Color.Transparent
                        ),
                        startAngle = 0f,
                        sweepAngle = 108f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2f, size.height - inset * 2f),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                }
            }
            // Clean brushed obsidian inner orb disk
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(128.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(Color(0xFF1F242F), Color(0xFF13171F))
                        )
                    )
                    .border(0.5.dp, Color(0x18FFFFFF), CircleShape)
            ) {
                // Soft golden-ivory inner orb shine during Connecting
                if (innerShineAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = innerShineAlpha }
                            .background(
                                Brush.radialGradient(
                                    0.0f to Color(0xAAEBD28E),
                                    0.55f to Color(0x44D4B05E),
                                    1.0f to Color.Transparent
                                )
                            )
                    )
                }
                // Lion & Sun sized cleanly INSIDE the 128dp circle so CircleShape never clips its halo!
                if (lionAlpha > 0.01f) {
                    Image(
                        painter = painterResource(R.drawable.lion_sun_crest_glow),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .width(114.dp)
                            .height(92.dp)
                            .graphicsLayer {
                                alpha = lionAlpha
                                scaleX = pulseScale
                                scaleY = pulseScale
                            }
                    )
                }
                // Power icon cleanly fades out while Connecting so the Lion & Sun shines unobstructed
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.graphicsLayer { alpha = iconAlpha }
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Outlined.PowerSettingsNew else Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = if (isActive) ObsidianColors.AccentTeal else ObsidianColors.TextPrimary,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    val s = LocalStrings.current
                    Text(
                        text = when (state) {
                            VpnState.CONNECTED -> s.orbConnected
                            VpnState.ERROR -> s.orbRetry
                            else -> s.orbConnect
                        },
                        fontFamily = FontDisplay,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        letterSpacing = 1.sp,
                        color = if (isActive) ObsidianColors.AccentTeal else ObsidianColors.TextPrimary
                    )
                }
            }
        }
        val heroS = LocalStrings.current
        Text(
            text = when (state) {
                VpnState.CONNECTED -> heroS.heroConnected
                VpnState.CONNECTING -> heroS.heroConnecting
                VpnState.RECONNECTING -> heroS.heroReconnecting
                VpnState.ERROR -> heroS.heroError
                VpnState.DISCONNECTED -> heroS.heroDisconnected
            },
            fontFamily = FontDisplay,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            color = ObsidianColors.TextPrimary
        )

        Spacer(Modifier.height(14.dp))

        // Active Node Card
        ObsidianCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onGoToNodes)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "SELECTED ENDPOINT",
                        fontFamily = FontMono,
                        fontSize = 10.sp,
                        color = ObsidianColors.TextMuted
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        activeNode?.name ?: if (!hasSubUrl) "Paste your subscription link in the Nodes tab to connect" else "No node synced yet — tap Nodes",
                        fontFamily = FontUi,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = ObsidianColors.TextPrimary
                    )
                    if (activeNode != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${activeNode.protocolBadge} • ${activeNode.host}:${activeNode.port}",
                            fontFamily = FontMono,
                            fontSize = 11.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                }
                if (latencyMs != null) {
                    LatencyBadge(latencyMs)
                }
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = ObsidianColors.TextMuted)
            }
        }

        Spacer(Modifier.height(12.dp))

        // Subscription Plan Quota & Expiration Card (visible right on the main Dashboard!)
        if (hasSubUrl || subscription != null) {
            SubscriptionQuotaCard(
                subscription = subscription,
                isSyncing = isSyncingSub,
                onRefresh = onRefreshSub,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
        }

        // Live Telemetry Grid
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("DOWN", "${formatBytes(rxBps)}/s", formatBytes(rxBytes), Modifier.weight(1f))
            StatTile("UP", "${formatBytes(txBps)}/s", formatBytes(txBytes), Modifier.weight(1f))
            StatTile("UPTIME", formatDuration(uptimeSec), "Heals: $failoverCount", Modifier.weight(1f))
        }

        if (!lastError.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            Surface(
                color = ObsidianColors.StatusRed.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ObsidianColors.StatusRed.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    lastError,
                    fontSize = 12.sp,
                    color = Color(0xFFFCA5A5),
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Routing Mode Selector + Auto-Tune / Default quick actions
        val rs = LocalStrings.current
        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "${rs.routingEngine} • MTU $mtu",
                    fontFamily = FontMono,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (isTuning) rs.autoTuning else rs.autoTune,
                        fontFamily = FontMono,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.AccentTeal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !isTuning, onClick = onAutoTune)
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                    Text(
                        rs.resetDefault,
                        fontFamily = FontMono,
                        fontSize = 10.5.sp,
                        color = ObsidianColors.TextSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !isTuning, onClick = onResetDefault)
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }
            if (isTuning || tuningMtuResults.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                MtuProbeProgressStrip(stage = tuningStage, results = tuningMtuResults)
            }
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VpnRouteMode.entries.forEach { mode ->
                    val selected = routeMode == mode
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onRouteModeChange(mode) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) ObsidianColors.BgSelected else ObsidianColors.BgElevated,
                        border = BorderStroke(
                            0.5.dp,
                            if (selected) ObsidianColors.AccentTeal.copy(alpha = 0.65f) else ObsidianColors.BorderSubtle
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                if (mode == VpnRouteMode.BYPASS_IRAN) rs.modeBypassIran else rs.modeGlobal,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = if (selected) ObsidianColors.AccentTeal else ObsidianColors.TextPrimary
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (mode == VpnRouteMode.BYPASS_IRAN) rs.modeBypassIranShort else rs.modeGlobalShort,
                                fontSize = 11.sp,
                                color = ObsidianColors.TextMuted
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (routeMode == VpnRouteMode.BYPASS_IRAN) rs.modeBypassIranDesc else rs.modeGlobalDesc,
                fontSize = 11.5.sp,
                color = ObsidianColors.TextSecondary
            )
        }

        Spacer(Modifier.height(12.dp))

        // Stability, Auto-Failover & Opt-In Turbo Fast Mode
        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        rs.turboTitle,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = if (turboFastMode) ObsidianColors.ChampagneGold else ObsidianColors.TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        rs.turboDesc,
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextSecondary
                    )
                }
                Switch(
                    checked = turboFastMode,
                    onCheckedChange = onTurboFastModeChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF04140E),
                        checkedTrackColor = ObsidianColors.ChampagneGold
                    )
                )
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.5.dp, color = Color(0x10FFFFFF))
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        rs.failoverTitle,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = ObsidianColors.TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        rs.failoverDesc,
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextSecondary
                    )
                }
                Switch(
                    checked = autoFailover,
                    onCheckedChange = onAutoFailoverChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF04140E),
                        checkedTrackColor = ObsidianColors.AccentTeal
                    )
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

private fun isPlaintextNode(node: ServerNode): Boolean {
    return when (node.protocol) {
        com.xgate.android.model.ProxyProtocol.VLESS,
        com.xgate.android.model.ProxyProtocol.TROJAN -> node.security.equals("none", ignoreCase = true) || node.security.isBlank()
        com.xgate.android.model.ProxyProtocol.VMESS -> node.security.equals("none", ignoreCase = true) && node.encryption.equals("none", ignoreCase = true)
        com.xgate.android.model.ProxyProtocol.SHADOWSOCKS -> node.ssMethod.equals("none", ignoreCase = true) || node.ssMethod.equals("plain", ignoreCase = true)
    }
}

@Composable
private fun NodesScreen(
    subUrl: String,
    onSubUrlChange: (String) -> Unit,
    subscription: SubscriptionInfo?,
    extraSubscriptions: List<SubscriptionInfo>,
    mergedNodes: List<MergedNodeEntry>,
    selectedNodeId: String?,
    isSyncing: Boolean,
    isAddingSource: Boolean,
    isPinging: Boolean,
    pendingPingIds: Set<String>,
    timedOutIds: Set<String>,
    syncError: String?,
    onPasteAndSync: () -> Unit,
    onSync: () -> Unit,
    onAddSource: (String) -> Unit,
    onRemoveExtraSub: (String) -> Unit,
    onRemoveCustomNode: (String) -> Unit,
    onPingAll: () -> Unit,
    onPickBest: () -> Unit,
    onSelectNode: (ServerNode) -> Unit
) {
    val context = LocalContext.current
    var addSourceText by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "SUBSCRIPTION LINK",
                    fontFamily = FontMono,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = subUrl,
                    onValueChange = onSubUrlChange,
                    singleLine = true,
                    placeholder = { Text("https://...", fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianColors.AccentTeal,
                        unfocusedBorderColor = ObsidianColors.BorderSubtle,
                        focusedTextColor = ObsidianColors.TextPrimary,
                        unfocusedTextColor = ObsidianColors.TextPrimary,
                        focusedContainerColor = ObsidianColors.BgElevated,
                        unfocusedContainerColor = ObsidianColors.BgElevated
                    ),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontMono)
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onPasteAndSync,
                        border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.ContentPaste, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste", color = ObsidianColors.TextPrimary)
                    }
                    Button(
                        onClick = onSync,
                        enabled = !isSyncing,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ObsidianColors.AccentTeal,
                            contentColor = Color(0xFF04140E)
                        ),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF04140E))
                        } else {
                            Icon(Icons.Outlined.Sync, null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isSyncing) "Syncing..." else "Sync Nodes", fontWeight = FontWeight.SemiBold)
                    }
                }

                if (subscription != null) {
                    Spacer(Modifier.height(12.dp))
                    SubscriptionQuotaCard(
                        subscription = subscription,
                        isSyncing = isSyncing,
                        onRefresh = onSync,
                        compact = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (!syncError.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(syncError, fontSize = 12.sp, color = Color(0xFFFCA5A5))
                }
            }
        }

        item {
            ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "ADD EXTRA SUBSCRIPTION OR LINK(S)",
                    fontFamily = FontMono,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Paste another http(s):// sub link OR one/multiple vless://, ss://, trojan://, vmess:// links to keep next to your main servers.",
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = addSourceText,
                    onValueChange = { addSourceText = it },
                    maxLines = 3,
                    placeholder = { Text("https://... or vless:// / ss:// ...", fontSize = 11.5.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianColors.AccentTeal,
                        unfocusedBorderColor = ObsidianColors.BorderSubtle,
                        focusedTextColor = ObsidianColors.TextPrimary,
                        unfocusedTextColor = ObsidianColors.TextPrimary,
                        focusedContainerColor = ObsidianColors.BgElevated,
                        unfocusedContainerColor = ObsidianColors.BgElevated
                    ),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontMono)
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                            if (!clip.isNullOrBlank()) addSourceText = clip
                        },
                        border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.ContentPaste, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste", color = ObsidianColors.TextPrimary)
                    }
                    Button(
                        onClick = {
                            val payload = addSourceText
                            addSourceText = ""
                            onAddSource(payload)
                        },
                        enabled = !isAddingSource && addSourceText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ObsidianColors.AccentIndigo,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        if (isAddingSource) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isAddingSource) "Adding..." else "Add Next to List", fontWeight = FontWeight.SemiBold)
                    }
                }

                if (extraSubscriptions.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    extraSubscriptions.forEach { ex ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                            color = ObsidianColors.BgElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "EXTRA",
                                    fontFamily = FontMono,
                                    fontSize = 9.sp,
                                    color = Color(0xFFA5B4FC)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "${ex.url} (${ex.nodes.size})",
                                    fontFamily = FontMono,
                                    fontSize = 10.5.sp,
                                    color = ObsidianColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                val exMeta = formatMiniQuota(ex)
                                if (exMeta != null) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        exMeta,
                                        fontFamily = FontMono,
                                        fontSize = 9.5.sp,
                                        color = ObsidianColors.AccentTeal
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveExtraSub(ex.url) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Remove", tint = ObsidianColors.TextMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPingAll,
                    enabled = !isPinging && mergedNodes.isNotEmpty(),
                    border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isPinging) "Testing..." else "Ping All (${mergedNodes.size})", color = ObsidianColors.TextPrimary)
                }
                Button(
                    onClick = onPickBest,
                    enabled = mergedNodes.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianColors.BgElevated,
                        contentColor = ObsidianColors.AccentTeal
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Pick Fastest")
                }
            }
        }

        items(mergedNodes, key = { it.node.id }) { entry ->
            val node = entry.node
            val selected = node.id == selectedNodeId
            val srcColor = when (entry.sourceTag) {
                "EXTRA" -> Color(0xFFA5B4FC)
                "LINK" -> ObsidianColors.StatusAmber
                else -> ObsidianColors.AccentTeal
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectNode(node) },
                shape = RoundedCornerShape(12.dp),
                color = if (selected) ObsidianColors.BgSelected else ObsidianColors.BgCard,
                border = BorderStroke(
                    1.dp,
                    if (selected) ObsidianColors.AccentTeal else ObsidianColors.BorderSubtle
                )
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            node.name,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = ObsidianColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = srcColor.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(5.dp)
                            ) {
                                Text(
                                    entry.sourceTag,
                                    fontFamily = FontMono,
                                    fontSize = 9.5.sp,
                                    color = srcColor,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.width(5.dp))
                            Surface(
                                color = ObsidianColors.AccentIndigo.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(5.dp)
                            ) {
                                Text(
                                    node.protocolBadge,
                                    fontFamily = FontMono,
                                    fontSize = 10.sp,
                                    color = Color(0xFFA5B4FC),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${node.host}:${node.port}",
                                fontFamily = FontMono,
                                fontSize = 11.sp,
                                color = ObsidianColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val ls = LocalStrings.current
                        when {
                            node.id in pendingPingIds -> Text("…", fontFamily = FontMono, fontSize = 12.sp, color = ObsidianColors.StatusAmber)
                            node.latencyMs != null -> LatencyBadge(node.latencyMs)
                            node.id in timedOutIds -> Text(ls.timeoutLabel, fontFamily = FontMono, fontSize = 11.sp, color = ObsidianColors.StatusRed)
                            else -> Text("--", fontFamily = FontMono, fontSize = 12.sp, color = ObsidianColors.TextMuted)
                        }
                        if (entry.isCustom) {
                            IconButton(
                                onClick = { onRemoveCustomNode(node.id) },
                                modifier = Modifier.size(28.dp).padding(start = 2.dp)
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = "Delete", tint = ObsidianColors.TextMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppsSplitTunnelScreen(
    excludedPackages: Set<String>,
    onUpdateExcluded: (Set<String>) -> Unit
) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppPackageInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            PrefsStore.CURATED_IRAN_APPS.mapNotNull { (pkg, fallbackLabel) ->
                val installed = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkg, 0)
                    }
                }.getOrNull()
                if (installed != null || pkg in excludedPackages) {
                    val label = installed?.applicationInfo?.let {
                        runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
                    } ?: fallbackLabel
                    AppPackageInfo(pkg, label, true)
                } else {
                    null
                }
            }.sortedBy { it.label.lowercase() }
        }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "PER-APP BYPASS (DIRECT ROUTE)",
                fontFamily = FontMono,
                fontSize = 10.5.sp,
                color = ObsidianColors.TextMuted
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Checked apps bypass the VPN completely (direct mobile/Wi-Fi). Ideal for Iranian banking, Snapp, Digikala, and local streaming.",
                fontSize = 12.sp,
                color = ObsidianColors.TextSecondary
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val iranPkgs = apps.filter { it.isIranPreset }.map { it.packageName }.toSet()
                        onUpdateExcluded(excludedPackages + iranPkgs)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianColors.AccentTeal,
                        contentColor = Color(0xFF04140E)
                    )
                ) {
                    Text("Auto-Exclude Iranian Apps", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { onUpdateExcluded(emptySet()) },
                    border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)
                ) {
                    Text("Clear (${excludedPackages.size})", fontSize = 12.sp, color = ObsidianColors.TextPrimary)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            singleLine = true,
            placeholder = { Text("Search apps...") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ObsidianColors.AccentTeal,
                unfocusedBorderColor = ObsidianColors.BorderSubtle,
                focusedContainerColor = ObsidianColors.BgCard,
                unfocusedContainerColor = ObsidianColors.BgCard,
                focusedTextColor = ObsidianColors.TextPrimary,
                unfocusedTextColor = ObsidianColors.TextPrimary
            )
        )

        Spacer(Modifier.height(10.dp))

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ObsidianColors.AccentTeal)
            }
        } else {
            val filtered = apps.filter {
                search.isBlank() ||
                    it.label.contains(search, ignoreCase = true) ||
                    it.packageName.contains(search, ignoreCase = true)
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered, key = { it.packageName }) { app ->
                    val checked = app.packageName in excludedPackages
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = excludedPackages.toMutableSet()
                                if (checked) next.remove(app.packageName) else next.add(app.packageName)
                                onUpdateExcluded(next)
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianColors.BgCard,
                        border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { c ->
                                    val next = excludedPackages.toMutableSet()
                                    if (c) next.add(app.packageName) else next.remove(app.packageName)
                                    onUpdateExcluded(next)
                                },
                                colors = CheckboxDefaults.colors(checkedColor = ObsidianColors.AccentTeal)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ObsidianColors.TextPrimary)
                                Text(app.packageName, fontFamily = FontMono, fontSize = 11.sp, color = ObsidianColors.TextMuted)
                            }
                            if (app.isIranPreset) {
                                Surface(color = ObsidianColors.StatusAmber.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp)) {
                                    Text(
                                        "IR",
                                        fontFamily = FontMono,
                                        fontSize = 10.sp,
                                        color = ObsidianColors.StatusAmber,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsAndTuningScreen(
    mtu: Int,
    onMtuChange: (Int) -> Unit,
    isTuning: Boolean,
    tuningStage: String,
    tuningMtuResults: List<MtuProbeResult>,
    onAutoTune: () -> Unit,
    onResetDefault: () -> Unit,
    appLanguage: String,
    onAppLanguageChange: (String) -> Unit,
    availableUpdate: AvailableUpdate?,
    isCheckingUpdate: Boolean,
    updateStatusNote: String?,
    onCheckUpdates: () -> Unit,
    onOpenUpdateInBrowser: (String) -> Unit,
    logs: List<String>,
    onClearLogs: () -> Unit,
    onCopyLogs: () -> Unit
) {
    val ctx = LocalContext.current
    val ls = LocalStrings.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Text(ls.languageLabel, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("auto" to ls.langAuto, "en" to ls.langEn, "fa" to ls.langFa).forEach { (code, label) ->
                    FilterChip(
                        selected = appLanguage == code,
                        onClick = { onAppLanguageChange(code) },
                        label = { Text(label, fontFamily = FontUi, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ObsidianColors.AccentTeal.copy(alpha = 0.18f),
                            selectedLabelColor = ObsidianColors.AccentTeal
                        )
                    )
                }
            }
        }

        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(ls.appVersionTitle, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.TextMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "XGate v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = ObsidianColors.TextPrimary
                    )
                    Text(
                        updateStatusNote ?: "Play-Safe · IR Geo ${PrefsStore.BUNDLED_GEO_VERSION}",
                        fontFamily = FontMono,
                        fontSize = 10.5.sp,
                        color = if (availableUpdate != null) ObsidianColors.AccentTeal else ObsidianColors.TextMuted
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (availableUpdate != null) {
                                onOpenUpdateInBrowser(availableUpdate.downloadPageUrl)
                            } else {
                                onCheckUpdates()
                            }
                        },
                        enabled = !isCheckingUpdate,
                        border = BorderStroke(
                            1.dp,
                            if (availableUpdate != null) ObsidianColors.AccentTeal else ObsidianColors.BorderSubtle
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            when {
                                isCheckingUpdate -> ls.checkingUpdate
                                availableUpdate != null -> ls.openBrowser
                                else -> ls.checkUpdate
                            },
                            fontSize = 11.5.sp,
                            color = if (availableUpdate != null) ObsidianColors.AccentTeal else ObsidianColors.TextPrimary
                        )
                    }
                    OutlinedButton(
                        onClick = { onOpenUpdateInBrowser(SafeUpdateChecker.DEFAULT_PAGE_URL) },
                        border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Text(ls.site, fontSize = 11.5.sp, color = ObsidianColors.TextSecondary)
                    }
                }
            }
        }

        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Text(ls.widgetsTitle, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.TextMuted)
            Spacer(Modifier.height(4.dp))
            Text(
                ls.widgetsDesc,
                fontSize = 11.5.sp,
                color = ObsidianColors.TextSecondary
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { requestPinWidget(ctx, XGateCompactWidgetProvider::class.java, "Quick Toggle (2×1)") },
                    border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(ls.pinCompact, fontSize = 12.sp, color = ObsidianColors.TextPrimary)
                }
                OutlinedButton(
                    onClick = { requestPinWidget(ctx, XGateLargeWidgetProvider::class.java, "Dashboard (4×2)") },
                    border = BorderStroke(1.dp, ObsidianColors.AccentTeal.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(ls.pinLarge, fontSize = 12.sp, color = ObsidianColors.AccentTeal)
                }
            }
        }

        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
            Text(ls.mtuTitle, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1280, 1360, 1420, 1500).forEach { v ->
                    val sel = mtu == v
                    FilterChip(
                        selected = sel,
                        onClick = { onMtuChange(v) },
                        label = { Text("$v", fontFamily = FontMono) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ObsidianColors.AccentTeal.copy(alpha = 0.18f),
                            selectedLabelColor = ObsidianColors.AccentTeal
                        )
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onAutoTune,
                    enabled = !isTuning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianColors.AccentTeal,
                        contentColor = Color(0xFF04140E)
                    ),
                    modifier = Modifier.weight(1.3f)
                ) {
                    if (isTuning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color(0xFF04140E))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (isTuning) ls.autoTuning else ls.autoTune, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onResetDefault,
                    enabled = !isTuning,
                    border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(ls.resetDefault, fontSize = 12.sp, color = ObsidianColors.TextPrimary)
                }
            }
            if (isTuning || tuningMtuResults.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                MtuProbeProgressStrip(stage = tuningStage, results = tuningMtuResults)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCopyLogs, border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)) {
                Text(ls.copyLogs, color = ObsidianColors.TextPrimary)
            }
            OutlinedButton(onClick = onClearLogs, border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)) {
                Text(ls.clearLogs, color = ObsidianColors.TextSecondary)
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().height(280.dp),
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFF07080A),
            border = BorderStroke(0.5.dp, ObsidianColors.BorderSubtle)
        ) {
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(logs) { line ->
                    Text(
                        line,
                        fontFamily = FontMono,
                        fontSize = 11.sp,
                        color = when {
                            line.contains("ERROR", true) -> Color(0xFFFCA5A5)
                            line.contains("Failover", true) || line.contains("Watchdog", true) -> Color(0xFFFCD34D)
                            line.contains("Tunnel active", true) -> ObsidianColors.AccentTeal
                            else -> ObsidianColors.TextSecondary
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun MtuProbeProgressStrip(stage: String, results: List<MtuProbeResult>) {
    Surface(
        color = ObsidianColors.BgElevated,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, ObsidianColors.AccentTeal.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (stage.isNotBlank()) {
                Text(stage, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.AccentTeal)
            }
            if (results.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    results.forEach { r ->
                        val c = if (r.success) ObsidianColors.StatusGreen else ObsidianColors.StatusRed
                        Surface(
                            color = c.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(5.dp),
                            border = BorderStroke(0.5.dp, c.copy(alpha = 0.45f))
                        ) {
                            Text(
                                "${r.mtu} ${if (r.success) "✓" else "✗"}",
                                fontFamily = FontMono,
                                fontSize = 9.5.sp,
                                color = c,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMiniQuota(sub: SubscriptionInfo): String? {
    val used = sub.uploadBytes + sub.downloadBytes
    val parts = mutableListOf<String>()
    if (sub.totalBytes > 0L) {
        parts.add("${formatBytes(used)}/${formatBytes(sub.totalBytes)}")
    } else if (used > 0L) {
        parts.add(formatBytes(used))
    }
    if (sub.expireUnix > 0L) {
        val diffSec = sub.expireUnix - System.currentTimeMillis() / 1000L
        parts.add(if (diffSec <= 0L) "EXP" else "${(diffSec + 86399L) / 86400L}d")
    }
    return if (parts.isEmpty()) null else parts.joinToString(" • ")
}

@Composable
private fun SubscriptionQuotaCard(
    subscription: SubscriptionInfo?,
    isSyncing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val nowSec = System.currentTimeMillis() / 1000L
    val used = (subscription?.uploadBytes ?: 0L) + (subscription?.downloadBytes ?: 0L)
    val total = subscription?.totalBytes ?: 0L
    val expire = subscription?.expireUnix ?: 0L
    val hasHeaderData = total > 0L || expire > 0L || used > 0L

    val diffSec = if (expire > 0L) expire - nowSec else Long.MAX_VALUE
    val isExpired = expire > 0L && diffSec <= 0L
    val daysLeft = if (expire > 0L && !isExpired) ((diffSec + 86399L) / 86400L).toInt() else 0
    val hoursLeft = if (expire > 0L && !isExpired) (diffSec / 3600L).toInt() else 0
    val ratio = if (total > 0L) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val overLimit = total > 0L && used >= total

    val statusColor = when {
        isExpired || overLimit || (total > 0L && ratio >= 0.95f) -> ObsidianColors.StatusRed
        (expire > 0L && daysLeft <= 4) || (total > 0L && ratio >= 0.80f) -> ObsidianColors.StatusAmber
        hasHeaderData -> ObsidianColors.AccentTeal
        else -> ObsidianColors.TextMuted
    }
    val badgeText = when {
        subscription == null -> "NOT SYNCED"
        isExpired -> "EXPIRED"
        overLimit -> "LIMIT REACHED"
        expire > 0L && hoursLeft < 24 -> "${hoursLeft.coerceAtLeast(1)}H LEFT"
        expire > 0L -> "${daysLeft}D LEFT"
        total > 0L -> "${(ratio * 100).toInt()}% USED"
        hasHeaderData -> "UNLIMITED"
        else -> "TAP SYNC"
    }

    val containerContent: @Composable ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Text(
                    subscription?.planName?.takeIf { it.isNotBlank() }?.uppercase(Locale.US) ?: "PLAN & QUOTA",
                    fontFamily = FontMono,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
                ) {
                    Text(
                        badgeText,
                        fontFamily = FontMono,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            IconButton(
                onClick = onRefresh,
                enabled = !isSyncing,
                modifier = Modifier.size(28.dp)
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = ObsidianColors.AccentTeal)
                } else {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh quota", tint = ObsidianColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
            }
        }

        if (subscription == null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Tap refresh to load your data limit and expiration date.",
                fontSize = 12.sp,
                color = ObsidianColors.TextSecondary
            )
        } else if (!hasHeaderData) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Provider did not report quota/expiry headers yet • Tap refresh to re-check.",
                fontSize = 11.5.sp,
                color = ObsidianColors.TextSecondary
            )
        } else {
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuotaStatColumn("USED", formatBytes(used), ObsidianColors.TextPrimary)
                QuotaStatColumn(
                    "REMAINING",
                    if (total > 0L) formatBytes((total - used).coerceAtLeast(0L)) else "Unlimited",
                    if (overLimit) ObsidianColors.StatusRed else statusColor,
                    align = Alignment.CenterHorizontally
                )
                QuotaStatColumn(
                    "LIMIT",
                    if (total > 0L) formatBytes(total) else "Unlimited",
                    ObsidianColors.TextSecondary,
                    align = Alignment.End
                )
            }

            if (total > 0L) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = statusColor,
                    trackColor = ObsidianColors.BgElevated
                )
            }

            Spacer(Modifier.height(8.dp))
            val expLabel = when {
                expire <= 0L -> "No expiration date"
                isExpired -> "Expired on ${SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(expire * 1000L))}"
                else -> "Expires ${SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(expire * 1000L))} ($daysLeft day${if (daysLeft == 1) "" else "s"} left)"
            }
            val syncAge = if (subscription.lastSyncedUnix > 0L) {
                val mins = ((nowSec - subscription.lastSyncedUnix).coerceAtLeast(0L) / 60L)
                when {
                    mins < 1L -> "Just now"
                    mins < 60L -> "${mins}m ago"
                    mins < 1440L -> "${mins / 60L}h ago"
                    else -> "${mins / 1440L}d ago"
                }
            } else ""
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(expLabel, fontSize = 11.5.sp, color = if (isExpired) ObsidianColors.StatusRed else ObsidianColors.TextSecondary)
                if (syncAge.isNotEmpty()) {
                    Text(syncAge, fontFamily = FontMono, fontSize = 10.sp, color = ObsidianColors.TextMuted)
                }
            }
        }
    }

    if (compact) {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(10.dp),
            color = ObsidianColors.BgElevated,
            border = BorderStroke(0.5.dp, statusColor.copy(alpha = if (isExpired || overLimit) 0.45f else 0.16f))
        ) {
            Column(modifier = Modifier.padding(12.dp), content = containerContent)
        }
    } else {
        ObsidianCard(modifier = modifier, content = containerContent)
    }
}

@Composable
private fun QuotaStatColumn(
    label: String,
    value: String,
    color: Color,
    align: Alignment.Horizontal = Alignment.Start
) {
    Column(horizontalAlignment = align) {
        Text(label, fontFamily = FontMono, fontSize = 9.5.sp, color = ObsidianColors.TextMuted)
        Spacer(Modifier.height(2.dp))
        Text(value, fontFamily = FontMono, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = color)
    }
}

@Composable
private fun ObsidianCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = ObsidianColors.BgCard
    ) {
        Column(modifier = Modifier.padding(14.dp), content = content)
    }
}

@Composable
private fun StatTile(label: String, value: String, sub: String, modifier: Modifier = Modifier) {
    ObsidianCard(modifier = modifier) {
        Text(label, fontFamily = FontMono, fontSize = 10.sp, color = ObsidianColors.TextMuted)
        Spacer(Modifier.height(4.dp))
        Text(value, fontFamily = FontMono, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = ObsidianColors.TextPrimary)
        Spacer(Modifier.height(2.dp))
        Text(sub, fontFamily = FontMono, fontSize = 10.5.sp, color = ObsidianColors.TextSecondary)
    }
}

@Composable
private fun LatencyBadge(ms: Int) {
    val c = when {
        ms < 160 -> ObsidianColors.StatusGreen
        ms < 320 -> ObsidianColors.StatusAmber
        else -> ObsidianColors.StatusRed
    }
    Surface(
        color = c.copy(alpha = 0.14f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, c.copy(alpha = 0.4f))
    ) {
        Text(
            "${ms} ms",
            fontFamily = FontMono,
            fontSize = 11.sp,
            color = c,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun requestPinWidget(context: Context, providerClass: Class<*>, label: String) {
    val mgr = AppWidgetManager.getInstance(context)
    val provider = ComponentName(context, providerClass)
    if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
        val ok = mgr.requestPinAppWidget(provider, null, null)
        if (!ok) {
            Toast.makeText(context, "Long-press your home screen to add XGate $label.", Toast.LENGTH_LONG).show()
        }
    } else {
        Toast.makeText(context, "Long-press your home screen to add XGate $label.", Toast.LENGTH_LONG).show()
    }
}

private fun formatDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}
