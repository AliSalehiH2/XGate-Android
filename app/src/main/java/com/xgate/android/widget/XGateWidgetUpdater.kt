package com.xgate.android.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.VpnService
import android.widget.RemoteViews
import com.xgate.android.MainActivity
import com.xgate.android.R
import com.xgate.android.XGateApplication
import com.xgate.android.core.PrefsStore
import com.xgate.android.model.VpnRouteMode
import com.xgate.android.model.VpnState
import com.xgate.android.vpn.XGateVpnService
import java.util.Locale

object XGateWidgetUpdater {
    const val ACTION_TOGGLE_VPN = "com.xgate.android.widget.ACTION_TOGGLE_VPN"
    const val ACTION_TOGGLE_MODE = "com.xgate.android.widget.ACTION_TOGGLE_MODE"
    const val ACTION_NEXT_NODE = "com.xgate.android.widget.ACTION_NEXT_NODE"
    const val EXTRA_AUTO_CONNECT = "com.xgate.android.EXTRA_AUTO_CONNECT"
    const val EXTRA_WIDGET_TOKEN = "com.xgate.android.EXTRA_WIDGET_TOKEN"

    private const val COLOR_TEXT_PRIMARY = 0xFFF4F5F7.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFF9CA3B0.toInt()
    private const val COLOR_TEXT_MUTED = 0xFF646A78.toInt()
    private const val COLOR_DARK_ON_TEAL = 0xFF04140E.toInt()
    private const val COLOR_TEAL = 0xFF10B981.toInt()
    private const val COLOR_AMBER = 0xFFF59E0B.toInt()
    private const val COLOR_RED = 0xFFEF4444.toInt()
    private const val COLOR_RED_SOFT = 0xFFFCA5A5.toInt()

    fun updateAll(context: Context) {
        val appContext = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appContext) ?: return

        val compactIds = mgr.getAppWidgetIds(
            ComponentName(appContext, XGateCompactWidgetProvider::class.java)
        )
        if (compactIds != null && compactIds.isNotEmpty()) {
            val rv = buildCompactViews(appContext)
            mgr.updateAppWidget(compactIds, rv)
        }

        val largeIds = mgr.getAppWidgetIds(
            ComponentName(appContext, XGateLargeWidgetProvider::class.java)
        )
        if (largeIds != null && largeIds.isNotEmpty()) {
            val rv = buildLargeViews(appContext)
            mgr.updateAppWidget(largeIds, rv)
        }
    }

    fun handleAction(context: Context, intent: Intent): Boolean {
        val action = intent.action
        if (action !in setOf(ACTION_TOGGLE_VPN, ACTION_TOGGLE_MODE, ACTION_NEXT_NODE)) {
            return false
        }
        val appContext = context.applicationContext
        val prefs = (appContext as? XGateApplication)?.prefs ?: PrefsStore(appContext)
        // Verify private per-install SecureRandom token so third-party apps cannot spoof exported AppWidgetProvider broadcasts
        val suppliedToken = intent.getStringExtra(EXTRA_WIDGET_TOKEN) ?: ""
        val expectedToken = prefs.widgetActionToken
        if (suppliedToken.length != expectedToken.length ||
            !java.security.MessageDigest.isEqual(suppliedToken.toByteArray(), expectedToken.toByteArray())
        ) {
            return true // Swallow unauthorized external broadcast silently
        }
        val telemetry = XGateVpnService.telemetry.value

        return when (action) {
            ACTION_TOGGLE_VPN -> {
                if (telemetry.state == VpnState.CONNECTED ||
                    telemetry.state == VpnState.CONNECTING ||
                    telemetry.state == VpnState.RECONNECTING
                ) {
                    XGateVpnService.stop(appContext)
                } else {
                    val sub = prefs.loadSubscription()
                    val selected = prefs.resolveSelectedNode(sub)
                    if (selected == null) {
                        openApp(appContext, autoConnect = false)
                    } else {
                        val prep = VpnService.prepare(appContext)
                        if (prep == null) {
                            XGateVpnService.start(appContext, selected.id)
                        } else {
                            openApp(appContext, autoConnect = true)
                        }
                    }
                }
                updateAll(appContext)
                true
            }

            ACTION_TOGGLE_MODE -> {
                val nextMode = if (prefs.routeMode == VpnRouteMode.BYPASS_IRAN) {
                    VpnRouteMode.GLOBAL
                } else {
                    VpnRouteMode.BYPASS_IRAN
                }
                prefs.routeMode = nextMode
                XGateVpnService.appendLog("[Widget] Switched routing mode to ${nextMode.displayName}.")
                if (telemetry.state == VpnState.CONNECTED) {
                    val prep = VpnService.prepare(appContext)
                    if (prep == null) {
                        XGateVpnService.reloadActive(appContext, prefs.selectedNodeId)
                    }
                }
                updateAll(appContext)
                true
            }

            ACTION_NEXT_NODE -> {
                val nodes = prefs.loadAllNodes()
                if (nodes.isEmpty()) {
                    openApp(appContext, autoConnect = false)
                    return true
                }
                val currentId = prefs.selectedNodeId ?: telemetry.activeNodeId
                val curIdx = nodes.indexOfFirst { it.id == currentId }
                val nextNode = nodes[(curIdx + 1).mod(nodes.size)]
                prefs.selectedNodeId = nextNode.id
                XGateVpnService.appendLog("[Widget] Selected node: ${nextNode.name}")
                if (telemetry.state == VpnState.CONNECTED || telemetry.state == VpnState.RECONNECTING) {
                    val prep = VpnService.prepare(appContext)
                    if (prep == null) {
                        XGateVpnService.reloadActive(appContext, nextNode.id)
                    }
                }
                updateAll(appContext)
                true
            }

            else -> false
        }
    }

    private fun openApp(context: Context, autoConnect: Boolean) {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (autoConnect) putExtra(EXTRA_AUTO_CONNECT, true)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun buildCompactViews(context: Context): RemoteViews {
        val prefs = (context.applicationContext as? XGateApplication)?.prefs ?: PrefsStore(context)
        val t = XGateVpnService.telemetry.value
        val selectedNode = prefs.resolveSelectedNode()
        val latency = t.latencyMs ?: selectedNode?.latencyMs

        val rv = RemoteViews(context.packageName, R.layout.widget_xgate_compact)

        when (t.state) {
            VpnState.CONNECTED -> {
                rv.setInt(R.id.widget_compact_root, "setBackgroundResource", R.drawable.widget_bg_card_connected)
                rv.setInt(R.id.widget_compact_icon_bg, "setBackgroundResource", R.drawable.widget_icon_circle_on)
                rv.setInt(R.id.widget_compact_icon, "setColorFilter", COLOR_TEAL)
                rv.setImageViewResource(R.id.widget_compact_dot, R.drawable.ic_widget_dot_on)
                rv.setTextViewText(R.id.widget_compact_status, t.activeNodeName.ifBlank { "Connected" })
                rv.setTextColor(R.id.widget_compact_status, COLOR_TEAL)
                rv.setInt(R.id.widget_compact_ping, "setBackgroundResource", R.drawable.widget_pill_on)
                rv.setTextViewText(R.id.widget_compact_ping, if (latency != null) "${latency}ms" else "ON")
                rv.setTextColor(R.id.widget_compact_ping, COLOR_TEAL)
            }

            VpnState.CONNECTING, VpnState.RECONNECTING -> {
                rv.setInt(R.id.widget_compact_root, "setBackgroundResource", R.drawable.widget_bg_card_connecting)
                rv.setInt(R.id.widget_compact_icon_bg, "setBackgroundResource", R.drawable.widget_icon_circle_pending)
                rv.setInt(R.id.widget_compact_icon, "setColorFilter", COLOR_AMBER)
                rv.setImageViewResource(R.id.widget_compact_dot, R.drawable.ic_widget_dot_pending)
                val label = if (t.state == VpnState.RECONNECTING) "Healing..." else "Connecting..."
                rv.setTextViewText(R.id.widget_compact_status, label)
                rv.setTextColor(R.id.widget_compact_status, COLOR_AMBER)
                rv.setInt(R.id.widget_compact_ping, "setBackgroundResource", R.drawable.widget_pill_pending)
                rv.setTextViewText(R.id.widget_compact_ping, "...")
                rv.setTextColor(R.id.widget_compact_ping, COLOR_AMBER)
            }

            VpnState.ERROR -> {
                rv.setInt(R.id.widget_compact_root, "setBackgroundResource", R.drawable.widget_bg_card_error)
                rv.setInt(R.id.widget_compact_icon_bg, "setBackgroundResource", R.drawable.widget_icon_circle_error)
                rv.setInt(R.id.widget_compact_icon, "setColorFilter", COLOR_RED)
                rv.setImageViewResource(R.id.widget_compact_dot, R.drawable.ic_widget_dot_error)
                rv.setTextViewText(R.id.widget_compact_status, "Tap to retry")
                rv.setTextColor(R.id.widget_compact_status, COLOR_RED_SOFT)
                rv.setInt(R.id.widget_compact_ping, "setBackgroundResource", R.drawable.widget_pill_error)
                rv.setTextViewText(R.id.widget_compact_ping, "ERR")
                rv.setTextColor(R.id.widget_compact_ping, COLOR_RED_SOFT)
            }

            VpnState.DISCONNECTED -> {
                rv.setInt(R.id.widget_compact_root, "setBackgroundResource", R.drawable.widget_bg_card)
                rv.setInt(R.id.widget_compact_icon_bg, "setBackgroundResource", R.drawable.widget_icon_circle_off)
                rv.setInt(R.id.widget_compact_icon, "setColorFilter", COLOR_TEXT_SECONDARY)
                rv.setImageViewResource(R.id.widget_compact_dot, R.drawable.ic_widget_dot_off)
                rv.setTextViewText(
                    R.id.widget_compact_status,
                    selectedNode?.name ?: "Tap to connect"
                )
                rv.setTextColor(R.id.widget_compact_status, COLOR_TEXT_SECONDARY)
                rv.setInt(R.id.widget_compact_ping, "setBackgroundResource", R.drawable.widget_pill_off)
                rv.setTextViewText(R.id.widget_compact_ping, "OFF")
                rv.setTextColor(R.id.widget_compact_ping, COLOR_TEXT_SECONDARY)
            }
        }

        rv.setOnClickPendingIntent(
            R.id.widget_compact_root,
            actionPendingIntent(context, ACTION_TOGGLE_VPN, 101, XGateCompactWidgetProvider::class.java)
        )
        return rv
    }

    private fun buildLargeViews(context: Context): RemoteViews {
        val prefs = (context.applicationContext as? XGateApplication)?.prefs ?: PrefsStore(context)
        val t = XGateVpnService.telemetry.value
        val selectedNode = prefs.resolveSelectedNode()
        val displayNodeName = when {
            t.state == VpnState.CONNECTED || t.state == VpnState.CONNECTING || t.state == VpnState.RECONNECTING ->
                t.activeNodeName.ifBlank { selectedNode?.name ?: "Not Connected" }
            else -> selectedNode?.name ?: "No node — open app to sync"
        }
        val mode = prefs.routeMode
        val latency = t.latencyMs ?: selectedNode?.latencyMs
        val isGlobal = mode == VpnRouteMode.GLOBAL

        val rv = RemoteViews(context.packageName, R.layout.widget_xgate_large)

        rv.setTextViewText(R.id.widget_large_node_name, displayNodeName)
        rv.setTextViewText(R.id.widget_large_node_proto, selectedNode?.protocolBadge ?: "READY")

        rv.setTextViewText(R.id.widget_large_mode_btn, if (isGlobal) "GLOBAL" else "BYPASS IR")
        rv.setTextColor(R.id.widget_large_mode_btn, if (isGlobal) COLOR_TEAL else COLOR_TEXT_SECONDARY)
        rv.setInt(
            R.id.widget_large_mode_btn,
            "setBackgroundResource",
            if (isGlobal) R.drawable.widget_pill_on else R.drawable.widget_pill_off
        )

        val pingColor = when {
            latency == null -> COLOR_TEXT_SECONDARY
            latency < 160 -> COLOR_TEAL
            latency < 320 -> COLOR_AMBER
            else -> COLOR_RED_SOFT
        }
        rv.setTextViewText(R.id.widget_large_ping, if (latency != null) "$latency ms" else "-- ms")
        rv.setTextColor(R.id.widget_large_ping, pingColor)

        val speedText = if (t.state == VpnState.CONNECTED) {
            "↓ ${formatBytesCompact(t.rxBps)}/s"
        } else {
            "0 B/s"
        }
        rv.setTextViewText(R.id.widget_large_speed, speedText)
        rv.setTextColor(
            R.id.widget_large_speed,
            if (t.state == VpnState.CONNECTED) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED
        )

        rv.setTextViewText(
            R.id.widget_large_uptime,
            if (t.state == VpnState.CONNECTED) formatDuration(t.uptimeSec) else "00:00:00"
        )
        rv.setTextColor(
            R.id.widget_large_uptime,
            if (t.state == VpnState.CONNECTED) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED
        )

        when (t.state) {
            VpnState.CONNECTED -> {
                rv.setInt(R.id.widget_large_root, "setBackgroundResource", R.drawable.widget_bg_card_connected)
                rv.setInt(R.id.widget_large_logo, "setColorFilter", COLOR_TEAL)
                rv.setInt(R.id.widget_large_status_pill, "setBackgroundResource", R.drawable.widget_pill_on)
                rv.setImageViewResource(R.id.widget_large_status_dot, R.drawable.ic_widget_dot_on)
                rv.setTextViewText(R.id.widget_large_status_text, "PROTECTED")
                rv.setTextColor(R.id.widget_large_status_text, COLOR_TEAL)

                rv.setInt(R.id.widget_large_toggle_btn, "setBackgroundResource", R.drawable.widget_btn_disconnect)
                rv.setInt(R.id.widget_large_toggle_icon, "setColorFilter", COLOR_RED_SOFT)
                rv.setTextViewText(R.id.widget_large_toggle_text, "DISCONNECT")
                rv.setTextColor(R.id.widget_large_toggle_text, COLOR_RED_SOFT)
            }

            VpnState.CONNECTING, VpnState.RECONNECTING -> {
                rv.setInt(R.id.widget_large_root, "setBackgroundResource", R.drawable.widget_bg_card_connecting)
                rv.setInt(R.id.widget_large_logo, "setColorFilter", COLOR_AMBER)
                rv.setInt(R.id.widget_large_status_pill, "setBackgroundResource", R.drawable.widget_pill_pending)
                rv.setImageViewResource(R.id.widget_large_status_dot, R.drawable.ic_widget_dot_pending)
                rv.setTextViewText(
                    R.id.widget_large_status_text,
                    if (t.state == VpnState.RECONNECTING) "HEALING" else "CONNECTING"
                )
                rv.setTextColor(R.id.widget_large_status_text, COLOR_AMBER)

                rv.setInt(R.id.widget_large_toggle_btn, "setBackgroundResource", R.drawable.widget_btn_disconnect)
                rv.setInt(R.id.widget_large_toggle_icon, "setColorFilter", COLOR_AMBER)
                rv.setTextViewText(R.id.widget_large_toggle_text, "CANCEL")
                rv.setTextColor(R.id.widget_large_toggle_text, COLOR_AMBER)
            }

            VpnState.ERROR -> {
                rv.setInt(R.id.widget_large_root, "setBackgroundResource", R.drawable.widget_bg_card_error)
                rv.setInt(R.id.widget_large_logo, "setColorFilter", COLOR_RED)
                rv.setInt(R.id.widget_large_status_pill, "setBackgroundResource", R.drawable.widget_pill_error)
                rv.setImageViewResource(R.id.widget_large_status_dot, R.drawable.ic_widget_dot_error)
                rv.setTextViewText(R.id.widget_large_status_text, "ERROR")
                rv.setTextColor(R.id.widget_large_status_text, COLOR_RED_SOFT)

                rv.setInt(R.id.widget_large_toggle_btn, "setBackgroundResource", R.drawable.widget_btn_connect)
                rv.setInt(R.id.widget_large_toggle_icon, "setColorFilter", COLOR_DARK_ON_TEAL)
                rv.setTextViewText(R.id.widget_large_toggle_text, "RETRY CONNECT")
                rv.setTextColor(R.id.widget_large_toggle_text, COLOR_DARK_ON_TEAL)
            }

            VpnState.DISCONNECTED -> {
                rv.setInt(R.id.widget_large_root, "setBackgroundResource", R.drawable.widget_bg_card)
                rv.setInt(R.id.widget_large_logo, "setColorFilter", COLOR_TEXT_SECONDARY)
                rv.setInt(R.id.widget_large_status_pill, "setBackgroundResource", R.drawable.widget_pill_off)
                rv.setImageViewResource(R.id.widget_large_status_dot, R.drawable.ic_widget_dot_off)
                rv.setTextViewText(R.id.widget_large_status_text, "OFFLINE")
                rv.setTextColor(R.id.widget_large_status_text, COLOR_TEXT_SECONDARY)

                rv.setInt(R.id.widget_large_toggle_btn, "setBackgroundResource", R.drawable.widget_btn_connect)
                rv.setInt(R.id.widget_large_toggle_icon, "setColorFilter", COLOR_DARK_ON_TEAL)
                rv.setTextViewText(R.id.widget_large_toggle_text, "CONNECT")
                rv.setTextColor(R.id.widget_large_toggle_text, COLOR_DARK_ON_TEAL)
            }
        }

        val openPi = PendingIntent.getActivity(
            context,
            200,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        rv.setOnClickPendingIntent(R.id.widget_large_open_btn, openPi)
        rv.setOnClickPendingIntent(R.id.widget_large_node_row, openPi)
        rv.setOnClickPendingIntent(
            R.id.widget_large_toggle_btn,
            actionPendingIntent(context, ACTION_TOGGLE_VPN, 201, XGateLargeWidgetProvider::class.java)
        )
        rv.setOnClickPendingIntent(
            R.id.widget_large_mode_btn,
            actionPendingIntent(context, ACTION_TOGGLE_MODE, 202, XGateLargeWidgetProvider::class.java)
        )
        rv.setOnClickPendingIntent(
            R.id.widget_large_next_btn,
            actionPendingIntent(context, ACTION_NEXT_NODE, 203, XGateLargeWidgetProvider::class.java)
        )

        return rv
    }

    private fun actionPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
        target: Class<*>
    ): PendingIntent {
        val prefs = (context.applicationContext as? XGateApplication)?.prefs ?: PrefsStore(context.applicationContext)
        val intent = Intent(context, target).apply {
            this.action = action
            putExtra(EXTRA_WIDGET_TOKEN, prefs.widgetActionToken)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    internal fun formatBytesCompact(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    internal fun formatDuration(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }
}
