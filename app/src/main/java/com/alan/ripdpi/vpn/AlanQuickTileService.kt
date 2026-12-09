package com.alan.ripdpi.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.alan.ripdpi.MainActivity
import com.alan.ripdpi.core.AlanAutoPilotEngine

@RequiresApi(Build.VERSION_CODES.N)
class AlanQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileVisual()
    }

    override fun onClick() {
        super.onClick()
        val engine = AlanAutoPilotEngine.activeInstance
        if (engine != null) {
            val (isConn, isConnecting, _) = engine.getQuickTileState()
            if (isConn || isConnecting) {
                engine.triggerQuickTileToggle()
                updateTile(Tile.STATE_INACTIVE, "Alan-RIP-Dpi", "قطع")
                return
            }
            val prep = try { VpnService.prepare(this) } catch (_: Throwable) { null }
            if (prep == null) {
                updateTile(Tile.STATE_ACTIVE, "Alan-RIP-Dpi", "در حال اتصال...")
                engine.triggerQuickTileToggle()
                return
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_QUICK_TILE_TOGGLE, true)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    4102,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launchIntent)
            }
        } catch (_: Throwable) {
            try { startActivity(launchIntent) } catch (_: Throwable) {}
        }
    }

    private fun syncTileVisual() {
        val engine = AlanAutoPilotEngine.activeInstance
        if (engine == null) {
            updateTile(Tile.STATE_INACTIVE, "Alan-RIP-Dpi", "قطع")
            return
        }
        val (isConn, isConnecting, ping) = engine.getQuickTileState()
        when {
            isConn -> {
                val sub = if (ping > 0) "متصل (${ping}ms)" else "متصل"
                updateTile(Tile.STATE_ACTIVE, "Alan-RIP-Dpi", sub)
            }
            isConnecting -> {
                updateTile(Tile.STATE_ACTIVE, "Alan-RIP-Dpi", "در حال اتصال...")
            }
            else -> {
                updateTile(Tile.STATE_INACTIVE, "Alan-RIP-Dpi", "قطع")
            }
        }
    }

    private fun updateTile(state: Int, label: String, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = state
        tile.label = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        try { tile.updateTile() } catch (_: Throwable) {}
    }

    companion object {
        const val EXTRA_QUICK_TILE_TOGGLE = "alan_quick_tile_toggle"

        fun requestTileSync(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestListeningState(
                        context.applicationContext,
                        ComponentName(context.applicationContext, AlanQuickTileService::class.java)
                    )
                } catch (_: Throwable) {
                }
            }
        }
    }
}
