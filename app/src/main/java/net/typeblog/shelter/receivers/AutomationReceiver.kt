package net.typeblog.shelter.receivers

import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import net.typeblog.shelter.ui.DummyActivity
import net.typeblog.shelter.util.AuditLogManager
import net.typeblog.shelter.util.AuthenticationUtility
import net.typeblog.shelter.util.FreezeGroupManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.Utility

/**
 * Authenticated Automation API Receiver for Termux / Tasker / ADB scripts.
 * Example:
 *   am broadcast -n net.typeblog.shelter/.receivers.AutomationReceiver \
 *     -a net.typeblog.shelter.automation.FREEZE_ALL --es token "<YOUR_TOKEN>"
 */
class AutomationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val token = intent.getStringExtra("token")
        if (!AuthenticationUtility.verifyAutomationToken(token)) {
            AuditLogManager.log("AUTO_API", "MAIN", "-", "Rejected unauthorized $action")
            return
        }

        val pkg = intent.getStringExtra("package")
        val groupName = intent.getStringExtra("group")
        AuditLogManager.log("AUTO_API", "MAIN", pkg ?: groupName ?: "-", "Executed $action")

        when (action) {
            ACTION_FREEZE_ALL -> {
                val i = Intent(DummyActivity.PUBLIC_FREEZE_ALL).apply {
                    component = ComponentName(context, DummyActivity::class.java)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
            }
            ACTION_PANIC_LOCK -> {
                val i = Intent(DummyActivity.PANIC_LOCK_NOW).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    Utility.transferIntentToProfile(context, i)
                    context.startActivity(i)
                }
            }
            ACTION_CLIPBOARD_BRIDGE -> {
                val text = intent.getStringExtra("text") ?: run {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                }
                if (!text.isNullOrEmpty()) {
                    val i = Intent(DummyActivity.DELIVER_CLIPBOARD).apply {
                        putExtra("text", text)
                        putExtra("clear_sec", intent.getIntExtra("clear_sec", 30))
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching {
                        Utility.transferIntentToProfile(context, i)
                        context.startActivity(i)
                    }
                }
            }
            ACTION_UNFREEZE_LAUNCH -> {
                if (!pkg.isNullOrBlank()) {
                    val i = Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH).apply {
                        component = ComponentName(context, DummyActivity::class.java)
                        putExtra("packageName", pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(i)
                }
            }
            ACTION_FREEZE_GROUP -> {
                val grp = groupName?.let { FreezeGroupManager.findByName(it) } ?: return
                val i = Intent(DummyActivity.FREEZE_ALL_IN_LIST).apply {
                    putExtra("list", grp.packages.toTypedArray())
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    Utility.transferIntentToProfile(context, i)
                    context.startActivity(i)
                }
            }
            ACTION_WAKE_GROUP -> {
                val grp = groupName?.let { FreezeGroupManager.findByName(it) } ?: return
                if (grp.packages.isEmpty()) return
                val i = Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH).apply {
                    component = ComponentName(context, DummyActivity::class.java)
                    putExtra("packageName", grp.packages.first())
                    if (grp.packages.size > 1) {
                        putExtra("linkedPackages", grp.packages.drop(1).joinToString(","))
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
            }
            ACTION_FREEZE -> {
                if (!pkg.isNullOrBlank()) {
                    val i = Intent(DummyActivity.FREEZE_ALL_IN_LIST).apply {
                        putExtra("list", arrayOf(pkg))
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching {
                        Utility.transferIntentToProfile(context, i)
                        context.startActivity(i)
                    }
                }
            }
            ACTION_ROOT_AIRPLANE -> {
                val enabled = intent.getBooleanExtra("enabled", true)
                Thread {
                    if (RootController.isRootAvailable()) {
                        RootController.setWorkProfileAirplaneMode(enabled)
                    }
                }.start()
            }
        }
    }

    companion object {
        const val ACTION_FREEZE = "net.typeblog.shelter.automation.FREEZE"
        const val ACTION_UNFREEZE_LAUNCH = "net.typeblog.shelter.automation.UNFREEZE_LAUNCH"
        const val ACTION_FREEZE_ALL = "net.typeblog.shelter.automation.FREEZE_ALL"
        const val ACTION_FREEZE_GROUP = "net.typeblog.shelter.automation.FREEZE_GROUP"
        const val ACTION_WAKE_GROUP = "net.typeblog.shelter.automation.WAKE_GROUP"
        const val ACTION_PANIC_LOCK = "net.typeblog.shelter.automation.PANIC_LOCK"
        const val ACTION_CLIPBOARD_BRIDGE = "net.typeblog.shelter.automation.CLIPBOARD_BRIDGE"
        const val ACTION_ROOT_AIRPLANE = "net.typeblog.shelter.automation.WORK_AIRPLANE"
    }
}
