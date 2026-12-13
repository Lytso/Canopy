package net.typeblog.shelter.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import net.typeblog.shelter.BuildConfig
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
