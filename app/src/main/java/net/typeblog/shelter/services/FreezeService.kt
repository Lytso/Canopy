package net.typeblog.shelter.services

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import net.typeblog.shelter.R
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver
import net.typeblog.shelter.ui.DummyActivity
import net.typeblog.shelter.util.AuditLogManager
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PolicyController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.Utility

/**
 * Resilient Auto-Freeze & Ephemeral Burner Service.
 * - Persists pending freeze list to disk so process death never leaks unfrozen apps.
 * - Supports Hard Freeze (hide) or Soft Suspend mode.
 * - Supports Screen-Off Delay + Inactivity Timeout via UsageStats.
 * - Automatically wipes user data of apps marked as Ephemeral Burners upon freeze.
 */
class FreezeService : Service() {

    private lateinit var alarmManager: AlarmManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var usageStatsSnapshot: Map<String, UsageStats> = emptyMap()
    private var screenLockTime: Long = -1L
    private var unlockReceiverRegistered = false

    private val inactivityChecker = object : Runnable {
        override fun run() {
            val inactivityMin = SettingsManager.getInstance().autoFreezeInactivityMinutes
            if (inactivityMin > 0 && Utility.checkUsageStatsPermission(this@FreezeService)) {
                val now = System.currentTimeMillis()
                val timeoutMs = inactivityMin * 60_000L
                val usm = getSystemService(UsageStatsManager::class.java)
                val stats = usm.queryAndAggregateUsageStats(now - timeoutMs * 2, now)
                val pending = getPendingQueue()
                val toFreezeNow = pending.filter { pkg ->
                    val st = stats[pkg]
                    st == null || (now - st.lastTimeUsed) >= timeoutMs
                }
                if (toFreezeNow.isNotEmpty()) {
                    executeFreezeList(toFreezeNow)
                }
            }
            if (hasPendingAppToFreeze()) {
                mainHandler.postDelayed(this, 60_000L)
            } else {
                stopSelf()
            }
        }
    }

    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenLockTime = System.currentTimeMillis()
            if (SettingsManager.getInstance().skipForegroundEnabled &&
                Utility.checkUsageStatsPermission(this@FreezeService)
            ) {
                val usm = getSystemService(UsageStatsManager::class.java)
                usageStatsSnapshot = usm.queryAndAggregateUsageStats(
                    screenLockTime - APP_INACTIVE_TIMEOUT,
                    screenLockTime
                )
            } else {
                usageStatsSnapshot = emptyMap()
            }

            val delayMs = SettingsManager.getInstance().autoFreezeDelay * 1000L
            alarmManager.set(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + delayMs,
                "shelter_auto_freeze",
                freezeAlarmListener,
                mainHandler
            )
            if (!unlockReceiverRegistered) {
                ContextCompat.registerReceiver(
                    this@FreezeService,
                    unlockReceiver,
                    IntentFilter(Intent.ACTION_SCREEN_ON),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                unlockReceiverRegistered = true
            }
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            alarmManager.cancel(freezeAlarmListener)
        }
    }

    private val freezeAlarmListener: AlarmManager.OnAlarmListener = AlarmManager.OnAlarmListener {
        synchronized(FreezeService::class.java) {
            if (unlockReceiverRegistered) {
                runCatching { unregisterReceiver(unlockReceiver) }
                unlockReceiverRegistered = false
            }
            val pending = getPendingQueue()
            if (pending.isNotEmpty()) {
                val targets = pending.filter { pkg ->
                    val stats = usageStatsSnapshot[pkg]
                    val isForeground = stats != null &&
                        (screenLockTime - stats.lastTimeUsed) <= APP_INACTIVE_TIMEOUT &&
                        stats.totalTimeInForeground >= APP_INACTIVE_TIMEOUT
                    !isForeground
                }
                executeFreezeList(targets)
            }
            if (!hasPendingAppToFreeze()) {
                stopSelf()
            } else {
                updateForegroundNotification()
            }
        }
    }

    private fun executeFreezeList(packages: List<String>) {
        if (packages.isEmpty()) return
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(this, ShelterDeviceAdminReceiver::class.java)
        val useSuspend = SettingsManager.getInstance().autoFreezeUseSuspend
        val burners = LocalStorageManager.getInstance()
            .getStringSet(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST)

        packages.forEach { pkg ->
            if (pkg in burners) {
                PolicyController.clearAppUserData(this, pkg)
            }
            if (useSuspend) {
                PolicyController.setSuspended(this, listOf(pkg), true)
            } else {
                runCatching { dpm.setApplicationHidden(admin, pkg, true) }
            }
            removeAppFromQueue(pkg)
            AuditLogManager.log(
                if (useSuspend) "AUTO_SUSPEND" else "AUTO_FREEZE",
                "WORK",
                pkg,
                if (pkg in burners) "Frozen + Burner wiped" else "Auto-frozen"
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        alarmManager = getSystemService(AlarmManager::class.java)
        ContextCompat.registerReceiver(
            this,
            lockReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        updateForegroundNotification()
        mainHandler.postDelayed(inactivityChecker, 60_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateForegroundNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(inactivityChecker)
        runCatching { unregisterReceiver(lockReceiver) }
        if (unlockReceiverRegistered) {
            runCatching { unregisterReceiver(unlockReceiver) }
            unlockReceiverRegistered = false
        }
        runCatching { alarmManager.cancel(freezeAlarmListener) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateForegroundNotification() {
        val count = getPendingQueue().size
        val desc = "${getString(R.string.service_auto_freeze_desc)} ($count)"
        val notification = Utility.buildNotification(
            this,
            getString(R.string.service_auto_freeze_title),
            getString(R.string.service_auto_freeze_title),
            desc,
            R.drawable.ic_lock_open_white_24dp
        )

        val intentFreeze = Intent(DummyActivity.PUBLIC_FREEZE_ALL)
        runCatching { Utility.transferIntentToProfileUnsigned(this, intentFreeze) }
        val freezePending = PendingIntent.getActivity(
            this, 0, intentFreeze, PendingIntent.FLAG_IMMUTABLE
        )

        notification.actions = arrayOf(
            Notification.Action.Builder(null, getString(R.string.service_auto_freeze_now), freezePending).build()
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            }
        }
    }

    companion object {
        private const val APP_INACTIVE_TIMEOUT = 1000L
        private const val NOTIFICATION_ID = 0xe49c0

        @Synchronized
        fun registerAppToFreeze(pkg: String) {
            if (pkg.isBlank()) return
            LocalStorageManager.getInstance()
                .appendStringList(LocalStorageManager.PREF_PENDING_FREEZE_QUEUE, pkg)
        }

        @Synchronized
        fun removeAppFromQueue(pkg: String) {
            LocalStorageManager.getInstance()
                .removeFromStringList(LocalStorageManager.PREF_PENDING_FREEZE_QUEUE, pkg)
        }

        @Synchronized
        fun clearPendingQueue() {
            LocalStorageManager.getInstance()
                .setStringSet(LocalStorageManager.PREF_PENDING_FREEZE_QUEUE, emptySet())
        }

        @Synchronized
        fun getPendingQueue(): List<String> =
            LocalStorageManager.getInstance()
                .getStringList(LocalStorageManager.PREF_PENDING_FREEZE_QUEUE)
                .toList()

        @Synchronized
        fun hasPendingAppToFreeze(): Boolean = getPendingQueue().isNotEmpty()
    }
}
