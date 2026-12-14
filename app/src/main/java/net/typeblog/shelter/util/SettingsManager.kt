package net.typeblog.shelter.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import net.typeblog.shelter.BuildConfig
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.services.PaymentStubService
import net.typeblog.shelter.ui.DummyActivity

class SettingsManager private constructor(private val context: Context) {

    private val storage = LocalStorageManager.getInstance()

    private fun syncBool(name: String, value: Boolean) {
        try {
            val intent = Intent(DummyActivity.SYNCHRONIZE_PREFERENCE).apply {
                putExtra("name", name)
                putExtra("boolean", value)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            Utility.transferIntentToProfile(context, intent)
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun syncInt(name: String, value: Int) {
        try {
            val intent = Intent(DummyActivity.SYNCHRONIZE_PREFERENCE).apply {
                putExtra("name", name)
                putExtra("int", value)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            Utility.transferIntentToProfile(context, intent)
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun syncString(name: String, value: String) {
        try {
            val intent = Intent(DummyActivity.SYNCHRONIZE_PREFERENCE).apply {
                putExtra("name", name)
                putExtra("string", value)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            Utility.transferIntentToProfile(context, intent)
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun syncBooleanPolicy(key: String, value: Boolean) {
        storage.setBoolean(key, value)
        syncBool(key, value)
        AuditLogManager.log("POLICY", "WORK", "-", "$key = $value")
    }

    /**
     * Synchronizes a boolean policy directly through the bound Work Profile Binder service
     * with real confirmation. Falls back to signed cross-profile intent if unbound.
     */
    fun syncBooleanPolicyViaService(serviceWork: IShelterService?, key: String, value: Boolean): Boolean {
        val prev = storage.getBoolean(key, defaultPolicyValue(key))
        if (serviceWork != null && runCatching { serviceWork.asBinder().isBinderAlive }.getOrDefault(false)) {
            val applied = runCatching { serviceWork.syncBooleanPolicy(key, value) }.getOrDefault(false)
            if (applied) {
                storage.setBoolean(key, value)
                AuditLogManager.log("POLICY", "WORK", "-", "$key = $value (verified)")
                return true
            }
            storage.setBoolean(key, prev)
            AuditLogManager.log("POLICY_ERR", "WORK", "-", "$key = $value rejected by Android")
            return false
        }
        syncBooleanPolicy(key, value)
        return true
    }

    /**
     * Pushes all local boolean policies to the Work Profile in one atomic Binder call
     * so Main & Work never drift out of sync (e.g. after reboot or paused Work Profile).
     */
    fun pushAllPoliciesToWork(serviceWork: IShelterService?): Boolean {
        if (serviceWork == null) return false
        val keys = ALL_WORK_BOOLEAN_POLICIES
        val values = BooleanArray(keys.size) { idx ->
            storage.getBoolean(keys[idx], defaultPolicyValue(keys[idx]))
        }
        return runCatching { serviceWork.syncAllBooleanPolicies(keys, values) }.getOrDefault(false)
    }

    fun defaultPolicyValue(key: String): Boolean = when (key) {
        LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT,
        LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT,
        LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING,
        LocalStorageManager.PREF_LOCK_BLUETOOTH -> true
        else -> false
    }

    fun getBooleanPolicy(key: String, default: Boolean = false): Boolean =
        storage.getBoolean(key, default)

    fun syncStringPolicy(key: String, value: String) {
        storage.setString(key, value)
        syncString(key, value)
    }

    fun applyAll() {
        applyCrossProfileFileChooser()
        applyPaymentStub()
    }

    fun applyCrossProfileFileChooser() {
        val enabled = storage.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER)
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, CrossProfileDocumentsProvider::class.java),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        // Force Android DocumentsUI to immediately refresh roots (fixes upstream toggle-10-times bug!)
        runCatching {
            val rootsUri = android.provider.DocumentsContract.buildRootsUri("${BuildConfig.APPLICATION_ID}.documents")
            context.contentResolver.notifyChange(rootsUri, null)
        }
    }

    var crossProfileFileChooserEnabled: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER)
        set(enabled) {
            storage.setBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, enabled)
            applyCrossProfileFileChooser()
            syncBool(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, enabled)
        }

    var blockContactsSearchingEnabled: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING)
        set(enabled) = syncBooleanPolicy(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, enabled)

    var autoFreezeServiceEnabled: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE)
        set(enabled) {
            storage.setBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, enabled)
            syncBool(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, enabled)
        }

    var autoFreezeDelay: Int
        get() {
            val v = storage.getInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY)
            return if (v == Int.MIN_VALUE) 0 else v
        }
        set(seconds) {
            storage.setInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY, seconds)
            syncInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY, seconds)
        }

    var autoFreezeUseSuspend: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_AUTO_FREEZE_USE_SUSPEND, false)
        set(enabled) = syncBooleanPolicy(LocalStorageManager.PREF_AUTO_FREEZE_USE_SUSPEND, enabled)

    var autoFreezeInactivityMinutes: Int
        get() {
            val v = storage.getInt(LocalStorageManager.PREF_AUTO_FREEZE_INACTIVITY_MIN)
            return if (v == Int.MIN_VALUE) 0 else v
        }
        set(minutes) {
            storage.setInt(LocalStorageManager.PREF_AUTO_FREEZE_INACTIVITY_MIN, minutes)
            syncInt(LocalStorageManager.PREF_AUTO_FREEZE_INACTIVITY_MIN, minutes)
        }

    var skipForegroundEnabled: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND)
        set(enabled) = syncBooleanPolicy(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND, enabled)

    var paymentStubEnabled: Boolean
        get() = storage.getBoolean(LocalStorageManager.PREF_PAYMENT_STUB)
        set(enabled) {
            storage.setBoolean(LocalStorageManager.PREF_PAYMENT_STUB, enabled)
            applyPaymentStub()
        }

    fun applyPaymentStub() {
        val enabled = storage.getBoolean(LocalStorageManager.PREF_PAYMENT_STUB)
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, PaymentStubService::class.java),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    fun syncEphemeralListToWork() {
        val joined = storage.getStringList(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST).joinToString(",")
        syncString(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST, joined)
    }

    fun syncAutoFreezeListToWork() {
        val joined = storage.getStringList(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE).joinToString(",")
        syncString(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, joined)
    }

    companion object {
        val ALL_WORK_BOOLEAN_POLICIES = listOf(
            LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING,
            LocalStorageManager.PREF_BLOCK_CALLER_ID,
            LocalStorageManager.PREF_BLOCK_BT_CONTACTS,
            LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE,
            LocalStorageManager.PREF_BLOCK_SHARE_INTO_WORK,
            LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT,
            LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT,
            LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING,
            LocalStorageManager.PREF_DISABLE_CAMERA,
            LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE,
            LocalStorageManager.PREF_MUTE_PROFILE_AUDIO,
            LocalStorageManager.PREF_DISABLE_LOCATION,
            LocalStorageManager.PREF_LOCK_INSTALL_APPS,
            LocalStorageManager.PREF_LOCK_UNINSTALL_APPS,
            LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES,
            LocalStorageManager.PREF_LOCK_MODIFY_ACCOUNTS,
            LocalStorageManager.PREF_LOCK_DEBUGGING,
            LocalStorageManager.PREF_LOCK_AUTOFILL,
            LocalStorageManager.PREF_LOCK_BLUETOOTH,
            LocalStorageManager.PREF_LOCK_CALLS_SMS
        )

        @Volatile
        private var instance: SettingsManager? = null

        fun initialize(context: Context) {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) {
                        instance = SettingsManager(context.applicationContext)
                    }
                }
            }
        }

        fun getInstance(): SettingsManager =
            instance ?: throw IllegalStateException("SettingsManager not initialized")
    }
}
