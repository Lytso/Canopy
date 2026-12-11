package net.typeblog.shelter.tiles

import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import net.typeblog.shelter.ui.DummyActivity
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.Utility

private fun TileService.launchOverlayActivity(intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startActivityAndCollapse(pi)
    } else {
        @Suppress("DEPRECATION")
        startActivityAndCollapse(intent)
    }
}

class FreezeAllTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        val intent = Intent(DummyActivity.PUBLIC_FREEZE_ALL).apply {
            component = ComponentName(this@FreezeAllTileService, DummyActivity::class.java)
        }
        launchOverlayActivity(intent)
    }
}

class WorkModeTileService : TileService() {
    override fun onStartListening() {
        val paused = Utility.isWorkProfileQuietMode(this)
        qsTile?.apply {
            state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        val currentlyPaused = Utility.isWorkProfileQuietMode(this)
        val targetPaused = !currentlyPaused
        val hasPerm = checkSelfPermission("android.permission.MODIFY_QUIET_MODE") ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (hasPerm || RootController.isShellAvailable()) {
            Thread {
                val res = RootController.setWorkProfilePaused(this, targetPaused)
                mainExecutor.execute {
                    qsTile?.apply {
                        state = if (targetPaused && res.ok) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
                        updateTile()
                    }
                    Toast.makeText(
                        this,
                        if (res.ok) {
                            if (targetPaused) "Work Profile paused" else "Work Profile turned ON"
                        } else res.stderr.ifBlank { "MODIFY_QUIET_MODE required" },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.start()
        } else {
            Utility.openWorkProfileSettings(this)
        }
    }
}

class ClipboardBridgeTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        val cm = getSystemService(ClipboardManager::class.java)
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, "Clipboard empty", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(DummyActivity.DELIVER_CLIPBOARD).apply {
            putExtra("text", text)
            putExtra("clear_sec", 30)
        }
        try {
            Utility.transferIntentToProfile(this, intent)
            launchOverlayActivity(intent)
            Toast.makeText(this, "Clipboard bridged to Work (30s)", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Work Profile unavailable", Toast.LENGTH_SHORT).show()
        }
    }
}

class WorkAirplaneTileService : TileService() {
    override fun onStartListening() {
        val active = net.typeblog.shelter.util.LocalStorageManager.getInstance()
            .getBoolean(net.typeblog.shelter.util.LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        val storage = net.typeblog.shelter.util.LocalStorageManager.getInstance()
        val next = !storage.getBoolean(net.typeblog.shelter.util.LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
        Thread {
            if (RootController.isRootAvailable()) {
                RootController.setWorkProfileAirplaneMode(next)
                mainExecutor.execute {
                    qsTile?.apply {
                        state = if (next) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                        updateTile()
                    }
                    Toast.makeText(
                        this,
                        if (next) "Work Network CUT (Firewall)" else "Work Network RESTORED",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                mainExecutor.execute {
                    Toast.makeText(this, "Root required for kernel firewall", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
