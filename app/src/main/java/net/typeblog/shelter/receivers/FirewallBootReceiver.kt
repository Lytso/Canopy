package net.typeblog.shelter.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.RootController

/**
 * Layer-2 boot fallback receiver that reapplies atomic Kernel Firewall rules on boot
 * if the root manager does not run /data/adb/service.d scripts.
 */
class FirewallBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED && action != Intent.ACTION_BOOT_COMPLETED) return

        val pending = goAsync()
        Thread {
            try {
                LocalStorageManager.initialize(context.applicationContext)
                runCatching { PrivilegeManager.init(context.applicationContext) }
                val hasRules = RootController.getSavedFirewallRules().isNotEmpty() ||
                    LocalStorageManager.getInstance().getBoolean(LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
                if (hasRules && PrivilegeManager.state.value.rootEnabled) {
                    PrivilegeManager.checkRootSync()
                    if (PrivilegeManager.hasRootAccess()) {
                        RootController.applyAllFirewallRules()
                    }
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
