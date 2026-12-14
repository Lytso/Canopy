package net.typeblog.shelter.util

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver
import net.typeblog.shelter.ui.DummyActivity
import net.typeblog.shelter.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Native DevicePolicyManager (Profile Owner) controller.
 * Unlocks full granular containment inside the Work Profile without requiring root.
 */
object PolicyController {

    fun adminComponent(context: Context): ComponentName =
        ComponentName(context.applicationContext, ShelterDeviceAdminReceiver::class.java)

    fun dpm(context: Context): DevicePolicyManager =
        context.getSystemService(DevicePolicyManager::class.java)

    fun isProfileOwner(context: Context): Boolean =
        dpm(context).isProfileOwnerApp(context.packageName)

    fun enforceAllWorkPolicies(context: Context) {
        if (!isProfileOwner(context)) return
        val manager = dpm(context)
        val admin = adminComponent(context)
        val storage = LocalStorageManager.getInstance()

        // Hide MainActivity inside the work profile
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context.applicationContext, MainActivity::class.java),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )

        // Rebuild cross-profile intent filters cleanly
        manager.clearCrossProfileIntentFilters(admin)

        val managedToParent = listOf(
            DummyActivity.START_SERVICE,
            DummyActivity.TRY_START_SERVICE,
            DummyActivity.UNFREEZE_AND_LAUNCH,
            DummyActivity.FREEZE_ALL_IN_LIST,
            DummyActivity.START_FILE_SHUTTLE,
            DummyActivity.SYNCHRONIZE_PREFERENCE,
            DummyActivity.INSTALL_PACKAGE,
            DummyActivity.UNINSTALL_PACKAGE,
            DummyActivity.SET_WORK_PASSWORD,
            DummyActivity.DELIVER_CLIPBOARD,
            DummyActivity.APPLY_POLICIES_NOW
        )
        managedToParent.forEach { action ->
            manager.addCrossProfileIntentFilter(
                admin,
                IntentFilter(action),
                DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
            )
        }

        val parentToManaged = listOf(
            DummyActivity.PUBLIC_FREEZE_ALL,
            DummyActivity.FINALIZE_PROVISION,
            DummyActivity.START_FILE_SHUTTLE_2
        )
        parentToManaged.forEach { action ->
            manager.addCrossProfileIntentFilter(
                admin,
                IntentFilter(action),
                DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            )
        }

        // Configurable ACTION_SEND / ACTION_SEND_MULTIPLE crossing (default true for compatibility)
        if (storage.getBoolean(LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT, true)) {
            val sendFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SEND)
                addAction(Intent.ACTION_SEND_MULTIPLE)
                try {
                    addDataType("*/*")
                } catch (_: IntentFilter.MalformedMimeTypeException) {
                }
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            manager.addCrossProfileIntentFilter(
                admin,
                sendFilter,
                DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            )
        }

        // Configurable http/https browser crossing (default true)
        if (storage.getBoolean(LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT, true)) {
            val browsable = IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("http")
                addDataScheme("https")
            }
            manager.addCrossProfileIntentFilter(
                admin,
                browsable,
                DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            )
            val browsableDefault = IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("http")
                addDataScheme("https")
            }
            manager.addCrossProfileIntentFilter(
                admin,
                browsableDefault,
                DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            )
        }

        // Contacts, Caller ID, Bluetooth contacts
        safePolicy {
            manager.setCrossProfileContactsSearchDisabled(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, false)
            )
        }
        safePolicy {
            manager.setCrossProfileCallerIdDisabled(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_BLOCK_CALLER_ID, false)
            )
        }
        safePolicy {
            manager.setBluetoothContactSharingDisabled(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_BLOCK_BT_CONTACTS, false)
            )
        }

        // Hardware kill-switches
        safePolicy {
            manager.setCameraDisabled(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_DISABLE_CAMERA, false)
            )
        }
        safePolicy {
            manager.setScreenCaptureDisabled(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE, false)
            )
        }
        safePolicy {
            manager.setMasterVolumeMuted(
                admin,
                storage.getBoolean(LocalStorageManager.PREF_MUTE_PROFILE_AUDIO, false)
            )
        }

        // User restrictions (granular lockdown & isolation)
        enforceUserRestrictions(context)

        // Profile identity customization
        val profileName = storage.getString(LocalStorageManager.PREF_PROFILE_NAME)
        if (!profileName.isNullOrBlank()) {
            safePolicy { manager.setProfileName(admin, profileName) }
        }
        val orgName = storage.getString(LocalStorageManager.PREF_ORG_NAME)
        if (!orgName.isNullOrBlank()) {
            safePolicy { manager.setOrganizationName(admin, orgName) }
        }
        val orgColor = storage.getInt(LocalStorageManager.PREF_ORG_COLOR, Int.MIN_VALUE)
        if (orgColor != Int.MIN_VALUE) {
            safePolicy { manager.setOrganizationColor(admin, orgColor) }
        }

        safePolicy { manager.setProfileEnabled(admin) }
    }

    fun enforceUserRestrictions(context: Context) {
        if (!isProfileOwner(context)) return
        val manager = dpm(context)
        val admin = adminComponent(context)
        val storage = LocalStorageManager.getInstance()

        fun setRestriction(key: String, enabled: Boolean) {
            safePolicy {
                if (enabled) manager.addUserRestriction(admin, key)
                else manager.clearUserRestriction(admin, key)
            }
        }

        setRestriction(UserManager.DISALLOW_INSTALL_APPS, storage.getBoolean(LocalStorageManager.PREF_LOCK_INSTALL_APPS, false))
        setRestriction(UserManager.DISALLOW_UNINSTALL_APPS, storage.getBoolean(LocalStorageManager.PREF_LOCK_UNINSTALL_APPS, false))
        setRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, storage.getBoolean(LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES, false))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            setRestriction(
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
                storage.getBoolean(LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES, false)
            )
        }
        setRestriction(UserManager.DISALLOW_MODIFY_ACCOUNTS, storage.getBoolean(LocalStorageManager.PREF_LOCK_MODIFY_ACCOUNTS, false))
        setRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES, storage.getBoolean(LocalStorageManager.PREF_LOCK_DEBUGGING, false))
        // Note: AOSP forbids Profile Owners from setting DISALLOW_BLUETOOTH or DISALLOW_USB_FILE_TRANSFER.
        // DISALLOW_BLUETOOTH_SHARING IS natively supported by Profile Owners (enabled by default in Work Profile).
        setRestriction(UserManager.DISALLOW_BLUETOOTH_SHARING, storage.getBoolean(LocalStorageManager.PREF_LOCK_BLUETOOTH, true))
        setRestriction(UserManager.DISALLOW_OUTGOING_CALLS, storage.getBoolean(LocalStorageManager.PREF_LOCK_CALLS_SMS, false))
        setRestriction(UserManager.DISALLOW_SMS, storage.getBoolean(LocalStorageManager.PREF_LOCK_CALLS_SMS, false))
        setRestriction(UserManager.DISALLOW_SHARE_LOCATION, storage.getBoolean(LocalStorageManager.PREF_DISABLE_LOCATION, false))
        setRestriction(UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE, storage.getBoolean(LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE, false))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setRestriction(UserManager.DISALLOW_AUTOFILL, storage.getBoolean(LocalStorageManager.PREF_LOCK_AUTOFILL, false))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            setRestriction(UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE, storage.getBoolean(LocalStorageManager.PREF_BLOCK_SHARE_INTO_WORK, false))
        }

        // App linking flag (positive restriction)
        setRestriction(
            UserManager.ALLOW_PARENT_PROFILE_APP_LINKING,
            storage.getBoolean(LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING, true)
        )

        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O &&
            !storage.getBoolean(LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES, false)
        ) {
            safePolicy {
                manager.setSecureSetting(admin, Settings.Secure.INSTALL_NON_MARKET_APPS, "1")
            }
        }
    }

    /**
     * Synchronizes a single boolean policy directly via Binder IPC and verifies that Android
     * accepted the policy call without throwing SecurityException.
     */
    fun applySingleBooleanPolicy(context: Context, key: String, value: Boolean): Boolean {
        if (!isProfileOwner(context)) return false
        val storage = LocalStorageManager.getInstance()
        storage.setBoolean(key, value)
        val manager = dpm(context)
        val admin = adminComponent(context)

        fun setRes(rKey: String, enabled: Boolean) {
            if (enabled) manager.addUserRestriction(admin, rKey)
            else manager.clearUserRestriction(admin, rKey)
        }

        return try {
            when (key) {
                LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING ->
                    manager.setCrossProfileContactsSearchDisabled(admin, value)
                LocalStorageManager.PREF_BLOCK_CALLER_ID ->
                    manager.setCrossProfileCallerIdDisabled(admin, value)
                LocalStorageManager.PREF_BLOCK_BT_CONTACTS ->
                    manager.setBluetoothContactSharingDisabled(admin, value)
                LocalStorageManager.PREF_DISABLE_CAMERA ->
                    manager.setCameraDisabled(admin, value)
                LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE ->
                    manager.setScreenCaptureDisabled(admin, value)
                LocalStorageManager.PREF_MUTE_PROFILE_AUDIO ->
                    manager.setMasterVolumeMuted(admin, value)
                LocalStorageManager.PREF_DISABLE_LOCATION ->
                    setRes(UserManager.DISALLOW_SHARE_LOCATION, value)
                LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE ->
                    setRes(UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE, value)
                LocalStorageManager.PREF_BLOCK_SHARE_INTO_WORK ->
                    setRes(UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE, value)
                LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING ->
                    setRes(UserManager.ALLOW_PARENT_PROFILE_APP_LINKING, value)
                LocalStorageManager.PREF_LOCK_INSTALL_APPS ->
                    setRes(UserManager.DISALLOW_INSTALL_APPS, value)
                LocalStorageManager.PREF_LOCK_UNINSTALL_APPS ->
                    setRes(UserManager.DISALLOW_UNINSTALL_APPS, value)
                LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES -> {
                    setRes(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, value)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        safePolicy { setRes(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, value) }
                    }
                }
                LocalStorageManager.PREF_LOCK_MODIFY_ACCOUNTS ->
                    setRes(UserManager.DISALLOW_MODIFY_ACCOUNTS, value)
                LocalStorageManager.PREF_LOCK_DEBUGGING ->
                    setRes(UserManager.DISALLOW_DEBUGGING_FEATURES, value)
                LocalStorageManager.PREF_LOCK_AUTOFILL ->
                    setRes(UserManager.DISALLOW_AUTOFILL, value)
                LocalStorageManager.PREF_LOCK_BLUETOOTH ->
                    setRes(UserManager.DISALLOW_BLUETOOTH_SHARING, value)
                LocalStorageManager.PREF_LOCK_CALLS_SMS -> {
                    setRes(UserManager.DISALLOW_OUTGOING_CALLS, value)
                    setRes(UserManager.DISALLOW_SMS, value)
                }
                LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT,
                LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT ->
                    enforceAllWorkPolicies(context)
                else -> enforceAllWorkPolicies(context)
            }
            true
        } catch (e: Exception) {
            AuditLogManager.log("POLICY_ERR", "WORK", "-", "$key=$value failed: ${e.message}")
            false
        }
    }

    /**
     * Ensures Shelter itself can run a user-requested Clone / Install session inside the Work Profile
     * even if Android provisioned or previously locked no_install_apps / no_install_unknown_sources.
     */
    fun temporarilyUnlockInstall(context: Context) {
        if (!isProfileOwner(context)) return
        val manager = dpm(context)
        val admin = adminComponent(context)
        safePolicy { manager.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS) }
        safePolicy { manager.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            safePolicy { manager.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) }
        }
    }

    fun temporarilyUnlockUninstall(context: Context) {
        if (!isProfileOwner(context)) return
        val manager = dpm(context)
        val admin = adminComponent(context)
        safePolicy { manager.clearUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS) }
    }

    fun setSuspended(context: Context, packages: List<String>, suspended: Boolean): Array<String> {
        if (!isProfileOwner(context) || packages.isEmpty()) return emptyArray()
        return try {
            dpm(context).setPackagesSuspended(adminComponent(context), packages.toTypedArray(), suspended)
        } catch (_: Exception) {
            emptyArray()
        }
    }

    fun isSuspended(context: Context, packageName: String): Boolean {
        if (!isProfileOwner(context)) return false
        return try {
            dpm(context).isPackageSuspended(adminComponent(context), packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun setUninstallBlocked(context: Context, packageName: String, blocked: Boolean) {
        if (!isProfileOwner(context)) return
        safePolicy { dpm(context).setUninstallBlocked(adminComponent(context), packageName, blocked) }
    }

    fun isUninstallBlocked(context: Context, packageName: String): Boolean {
        if (!isProfileOwner(context)) return false
        return try {
            dpm(context).isUninstallBlocked(adminComponent(context), packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun getMeteredDataDisabledPackages(context: Context): List<String> {
        if (!isProfileOwner(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyList()
        return try {
            dpm(context).getMeteredDataDisabledPackages(adminComponent(context))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setMeteredDataDisabled(context: Context, packageName: String, disabled: Boolean) {
        if (!isProfileOwner(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val current = getMeteredDataDisabledPackages(context).toMutableSet()
        if (disabled) current.add(packageName) else current.remove(packageName)
        safePolicy {
            dpm(context).setMeteredDataDisabledPackages(adminComponent(context), current.toList())
        }
    }

    fun clearAppUserData(context: Context, packageName: String) {
        if (!isProfileOwner(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        safePolicy {
            dpm(context).clearApplicationUserData(
                adminComponent(context),
                packageName,
                context.mainExecutor
            ) { pkg, succeeded ->
                AuditLogManager.log("BURNER", "WORK", pkg, "Wipe user data: $succeeded")
            }
        }
    }

    fun setAlwaysOnVpn(
        context: Context,
        vpnPackage: String?,
        lockdown: Boolean,
        allowlist: List<String>?
    ): Boolean {
        if (!isProfileOwner(context)) return false
        return try {
            val mgr = dpm(context)
            val admin = adminComponent(context)
            val pkg = vpnPackage?.takeIf { it.isNotBlank() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && pkg != null && !allowlist.isNullOrEmpty()) {
                mgr.setAlwaysOnVpnPackage(admin, pkg, lockdown, allowlist.toSet())
            } else {
                mgr.setAlwaysOnVpnPackage(admin, pkg, lockdown)
            }
            AuditLogManager.log("VPN", "WORK", pkg ?: "NONE", "Always-on VPN lockdown=$lockdown")
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getInstalledCaCertSummaries(context: Context): List<String> {
        if (!isProfileOwner(context)) return emptyList()
        return try {
            val certs = dpm(context).getInstalledCaCerts(adminComponent(context))
            val factory = CertificateFactory.getInstance("X.509")
            certs.mapIndexed { idx, bytes ->
                try {
                    val cert = factory.generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
                    "#${idx + 1}: ${cert.subjectDN.name} (exp: ${cert.notAfter})"
                } catch (_: Exception) {
                    "#${idx + 1}: Unknown CA (${bytes.size} bytes)"
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun installCaCert(context: Context, certBytes: ByteArray): Boolean {
        if (!isProfileOwner(context)) return false
        return try {
            val ok = dpm(context).installCaCert(adminComponent(context), certBytes)
            AuditLogManager.log("CA_CERT", "WORK", "-", "Install CA cert (${certBytes.size}B): $ok")
            ok
        } catch (_: Exception) {
            false
        }
    }

    fun uninstallCaCertByIndex(context: Context, index: Int): Boolean {
        if (!isProfileOwner(context)) return false
        return try {
            val certs = dpm(context).getInstalledCaCerts(adminComponent(context))
            if (index !in certs.indices) return false
            dpm(context).uninstallCaCert(adminComponent(context), certs[index])
            AuditLogManager.log("CA_CERT", "WORK", "-", "Removed CA cert #$index")
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getApplicationRestrictionsJson(context: Context, packageName: String): String {
        if (!isProfileOwner(context)) return "{}"
        return try {
            val bundle = dpm(context).getApplicationRestrictions(adminComponent(context), packageName)
            val json = JSONObject()
            for (key in bundle.keySet()) {
                when (val v = bundle.get(key)) {
                    is Boolean -> json.put(key, v)
                    is Int -> json.put(key, v)
                    is String -> json.put(key, v)
                    is Array<*> -> {
                        val arr = JSONArray()
                        v.forEach { if (it is String) arr.put(it) }
                        json.put(key, arr)
                    }
                }
            }
            json.toString(2)
        } catch (_: Exception) {
            "{}"
        }
    }

    fun setApplicationRestrictionsJson(context: Context, packageName: String, jsonStr: String) {
        if (!isProfileOwner(context)) return
        safePolicy {
            val json = JSONObject(jsonStr)
            val bundle = Bundle()
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                when (val v = json.get(k)) {
                    is Boolean -> bundle.putBoolean(k, v)
                    is Int -> bundle.putInt(k, v)
                    is String -> bundle.putString(k, v)
                    is JSONArray -> {
                        val arr = Array(v.length()) { i -> v.optString(i, "") }
                        bundle.putStringArray(k, arr)
                    }
                }
            }
            dpm(context).setApplicationRestrictions(adminComponent(context), packageName, bundle)
            AuditLogManager.log("MANAGED_CFG", "WORK", packageName, "Applied ${bundle.size()} restrictions")
        }
    }

    /**
     * Freezes ALL visible apps inside the Work Profile — including installed user apps AND
     * launchable preinstalled Work apps (Play Store, Chrome, Files, etc.), skipping only
     * Shelter itself and core non-launcher Android framework packages.
     */
    fun freezeAllWorkApps(context: Context): Int {
        if (!isProfileOwner(context)) return 0
        val mgr = dpm(context)
        val admin = adminComponent(context)
        val pm = context.packageManager

        val launchFlags = PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        val launchablePkgs = runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(mainIntent, launchFlags)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        }.getOrDefault(emptySet())

        val allApps = runCatching {
            pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrDefault(emptyList())

        var count = 0
        allApps.forEach { app ->
            val pkg = app.packageName
            if (pkg == context.packageName) return@forEach
            val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            val installed = (app.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED) != 0
            val shouldFreeze = (!isSystem && installed) || (pkg in launchablePkgs)
            if (shouldFreeze) {
                val alreadyHidden = runCatching { mgr.isApplicationHidden(admin, pkg) }.getOrDefault(false)
                if (!alreadyHidden) {
                    safePolicy {
                        if (mgr.setApplicationHidden(admin, pkg, true)) count++
                    }
                }
            }
        }
        AuditLogManager.log("FREEZE_ALL_WORK", "WORK", "-", "Froze $count Work apps (user + launchable)")
        return count
    }

    /**
     * Unfreezes EVERY hidden app inside the Work Profile in one tap.
     */
    fun unfreezeAllWorkApps(context: Context): Int {
        if (!isProfileOwner(context)) return 0
        val mgr = dpm(context)
        val admin = adminComponent(context)
        val pm = context.packageManager

        val allApps = runCatching {
            pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrDefault(emptyList())

        var count = 0
        allApps.forEach { app ->
            val pkg = app.packageName
            if (pkg == context.packageName) return@forEach
            val isHidden = runCatching { mgr.isApplicationHidden(admin, pkg) }.getOrDefault(false)
            if (isHidden) {
                safePolicy {
                    if (mgr.setApplicationHidden(admin, pkg, false)) count++
                }
            }
        }
        AuditLogManager.log("UNFREEZE_ALL_WORK", "WORK", "-", "Unfroze $count Work apps")
        return count
    }

    fun isUsingUnifiedPassword(context: Context): Boolean {
        if (!isProfileOwner(context)) return true
        val mgr = dpm(context)
        val admin = adminComponent(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return mgr.isUsingUnifiedPassword(admin)
            } catch (_: SecurityException) {
                // Fallback for pre-provisioned admins without limit-password policy yet
            } catch (_: Exception) {
            }
        }
        // Fallback: inside the Work Profile user, KeyguardManager.isDeviceSecure() reflects a separate Work Challenge
        val km = context.getSystemService(android.app.KeyguardManager::class.java)
        return if (km != null) !km.isDeviceSecure else true
    }

    fun getMaximumTimeToLock(context: Context): Long {
        if (!isProfileOwner(context)) return 0L
        return runCatching { dpm(context).getMaximumTimeToLock(adminComponent(context)) }.getOrDefault(0L)
    }

    fun setMaximumTimeToLock(context: Context, timeMs: Long) {
        if (!isProfileOwner(context)) return
        safePolicy {
            dpm(context).setMaximumTimeToLock(adminComponent(context), timeMs.coerceAtLeast(0L))
            AuditLogManager.log("WORK_LOCK", "WORK", "-", "Auto-relock timeout=${timeMs / 1000}s")
        }
    }

    fun lockWorkProfileNow(context: Context): Boolean {
        if (!isProfileOwner(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (isUsingUnifiedPassword(context)) return false
        return try {
            dpm(context).lockNow(DevicePolicyManager.FLAG_EVICT_CREDENTIAL_ENCRYPTION_KEY)
            AuditLogManager.log("WORK_LOCK", "WORK", "-", "Locked Work Profile & evicted CE key")
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deliverClipboardOnce(context: Context, text: String, clearAfterSeconds: Int) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("CanopyBridge", text))
        AuditLogManager.log("CLIPBOARD", "WORK", "-", "Delivered 1x clipboard (${text.length} chars)")
        if (clearAfterSeconds > 0) {
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip()
                    } else {
                        cm.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                } catch (_: Exception) {
                }
            }, clearAfterSeconds * 1000L)
        }
    }

    fun getNativeTelemetryJson(context: Context): String {
        val json = JSONObject()
        val pm = context.packageManager
        val mgr = dpm(context)
        val admin = adminComponent(context)
        val isOwner = isProfileOwner(context)
        json.put("isProfileOwner", isOwner)
        val apps = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        var hiddenCount = 0
        var suspendedCount = 0
        var userApps = 0
        apps.forEach { app ->
            if (app.packageName == context.packageName) return@forEach
            val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            val installed = (app.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED) != 0
            if (!isSystem && installed) userApps++
            val isHidden = isOwner && runCatching { mgr.isApplicationHidden(admin, app.packageName) }.getOrDefault(false)
            val isDisabledUser = !isOwner && !isSystem && installed && !app.enabled
            if (isHidden || isDisabledUser) hiddenCount++
            val isSusp = ((app.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED) != 0) ||
                (isOwner && isSuspended(context, app.packageName))
            if (isSusp) suspendedCount++
        }
        val am = context.getSystemService(ActivityManager::class.java)
        val runningProcs = am?.runningAppProcesses ?: emptyList()
        val runningArr = JSONArray()
        runningProcs.forEach { p -> runningArr.put(p.processName) }

        json.put("totalApps", apps.size)
        json.put("userApps", userApps)
        json.put("hiddenCount", hiddenCount)
        json.put("suspendedCount", suspendedCount)
        json.put("runningProcessCount", runningProcs.size)
        json.put("runningProcesses", runningArr)
        if (isOwner) {
            json.put("vpnPackage", runCatching { mgr.getAlwaysOnVpnPackage(admin) }.getOrNull() ?: "")
            json.put(
                "vpnLockdown",
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    runCatching { mgr.isAlwaysOnVpnLockdownEnabled(admin) }.getOrDefault(false)
                else false
            )
            json.put("cameraDisabled", runCatching { mgr.getCameraDisabled(admin) }.getOrDefault(false))
            json.put("screenCaptureDisabled", runCatching { mgr.getScreenCaptureDisabled(admin) }.getOrDefault(false))
            json.put("caCertCount", runCatching { mgr.getInstalledCaCerts(admin).size }.getOrDefault(0))
        }
        return json.toString()
    }

    private inline fun safePolicy(block: () -> Unit) {
        try {
            block()
        } catch (_: SecurityException) {
        } catch (_: UnsupportedOperationException) {
        } catch (_: IllegalArgumentException) {
        } catch (_: Exception) {
        }
    }
}
