package com.xgate.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.xgate.android.ui.XGateApp
import com.xgate.android.ui.XGateTheme
import com.xgate.android.vpn.XGateVpnService
import com.xgate.android.widget.XGateWidgetUpdater

class MainActivity : ComponentActivity() {
    private var pendingConnectNodeId: String? = null
    private val vpnPermissionDenied = mutableStateOf(false)

    private val vpnPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            vpnPermissionDenied.value = false
            XGateVpnService.start(this, pendingConnectNodeId)
        } else {
            vpnPermissionDenied.value = true
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val prefs = (application as XGateApplication).prefs
        handleWidgetAutoConnect(intent, prefs.selectedNodeId)

        setContent {
            XGateTheme {
                XGateApp(
                    prefs = prefs,
                    onConnectRequest = { nodeId -> requestVpnAndStart(nodeId) },
                    onDisconnectRequest = { XGateVpnService.stop(this) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val prefs = (application as XGateApplication).prefs
        handleWidgetAutoConnect(intent, prefs.selectedNodeId)
    }

    override fun onStart() {
        super.onStart()
        XGateVpnService.setUiForeground(true)
    }

    override fun onStop() {
        XGateVpnService.setUiForeground(false)
        super.onStop()
    }

    private fun handleWidgetAutoConnect(intent: Intent?, nodeId: String?) {
        if (intent?.getBooleanExtra(XGateWidgetUpdater.EXTRA_AUTO_CONNECT, false) == true) {
            intent.removeExtra(XGateWidgetUpdater.EXTRA_AUTO_CONNECT)
            requestVpnAndStart(nodeId)
        }
    }

    private fun requestVpnAndStart(nodeId: String?) {
        pendingConnectNodeId = nodeId
        val intent: Intent? = VpnService.prepare(this)
        if (intent != null) {
            vpnPermLauncher.launch(intent)
        } else {
            XGateVpnService.start(this, nodeId)
        }
    }
}
