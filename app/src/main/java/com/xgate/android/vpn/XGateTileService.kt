package com.xgate.android.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.xgate.android.MainActivity
import com.xgate.android.model.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class XGateTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        collectJob?.cancel()
        collectJob = scope.launch {
            XGateVpnService.telemetry.collect { t ->
                val tile = qsTile ?: return@collect
                tile.state = when (t.state) {
                    VpnState.CONNECTED, VpnState.CONNECTING, VpnState.RECONNECTING -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                tile.subtitle = when (t.state) {
                    VpnState.CONNECTED -> t.activeNodeName
                    VpnState.CONNECTING -> "Connecting..."
                    VpnState.RECONNECTING -> "Recovering..."
                    else -> "Disconnected"
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val state = XGateVpnService.telemetry.value.state
        if (state == VpnState.CONNECTED || state == VpnState.CONNECTING || state == VpnState.RECONNECTING) {
            XGateVpnService.stop(this)
        } else {
            val prep = VpnService.prepare(this)
            if (prep == null) {
                XGateVpnService.start(this)
            } else {
                val launch = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        0,
                        launch,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pi)
                } else {
                    startLegacyTileActivity(launch)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startLegacyTileActivity(launch: Intent) {
        startActivityAndCollapse(launch)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
