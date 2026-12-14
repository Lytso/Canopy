package net.typeblog.shelter.services

import android.app.Activity
import android.app.ActivityManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import androidx.core.app.ServiceCompat
import net.typeblog.shelter.R
import net.typeblog.shelter.ShelterApplication
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver
import net.typeblog.shelter.ui.DummyActivity
import net.typeblog.shelter.util.ApplicationInfoWrapper
import net.typeblog.shelter.util.AuditLogManager
import net.typeblog.shelter.util.FileProviderProxy
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PolicyController
import net.typeblog.shelter.util.UriForwardProxy
import net.typeblog.shelter.util.Utility
import java.util.concurrent.Executors

class ShelterService : Service() {

    private lateinit var policyManager: DevicePolicyManager
    private lateinit var packageManagerRef: PackageManager
    private lateinit var adminComponent: ComponentName
    private var isProfileOwner = false
    private var startActivityProxy: IStartActivityProxy? = null
    private val ioExecutor = Executors.newCachedThreadPool()

    private val binder = object : IShelterService.Stub() {
        override fun ping() = Unit

        override fun stopShelterService(kill: Boolean) {
            ioExecutor.execute {
                try { Thread.sleep(10) } catch (_: Exception) {}
                (application as ShelterApplication).unbindShelterService()
                if (kill && !(isProfileOwner && FreezeService.hasPendingAppToFreeze())) {
                    System.exit(0)
                }
            }
        }

        override fun getApps(callback: IGetAppsCallback, showAll: Boolean) {
            ioExecutor.execute {
                try {
                    val pmFlags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
                    val meteredBlocked = if (isProfileOwner) {
                        PolicyController.getMeteredDataDisabledPackages(this@ShelterService).toSet()
                    } else emptySet()

                    val runningPkgs = try {
                        getSystemService(ActivityManager::class.java)
                            ?.runningAppProcesses
                            ?.flatMap { it.pkgList?.toList() ?: emptyList() }
                            ?.toSet() ?: emptySet()
                    } catch (_: Exception) {
                        emptySet()
                    }

                    // Pre-fetch launcher packages in ONE single query instead of 250 per-app IPCs!
                    val launchFlags = PackageManager.MATCH_DISABLED_COMPONENTS or
                        PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
                    val launchablePkgs = try {
                        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        packageManagerRef.queryIntentActivities(mainIntent, launchFlags)
                            .mapNotNull { it.activityInfo?.packageName }
                            .toSet()
                    } catch (_: Exception) {
                        emptySet()
                    }

                    // Build versionName lookup map in one batch
                    val versionMap = try {
                        @Suppress("DEPRECATION")
                        packageManagerRef.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES)
                            .associate { it.packageName to (it.versionName ?: "") }
                    } catch (_: Exception) {
                        emptyMap()
                    }

                    val rawApps = packageManagerRef.getInstalledApplications(pmFlags)
                        .filter { it.packageName != packageName }

                    // Fast filter before expensive label/DPM calls
                    val filtered = rawApps.mapNotNull { app ->
                        val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        val installed = (app.flags and ApplicationInfo.FLAG_INSTALLED) != 0
                        val suspendedFlag = (app.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
                        val canLaunch = app.packageName in launchablePkgs
                        val hidden = if (isProfileOwner) isHidden(app.packageName) else false

                        val include = showAll || (!isSystem && installed) || hidden || suspendedFlag || canLaunch
                        if (include) app to hidden else null
                    }

                    // Parallel label + DPM flag enrichment (4x faster on Work Profile!)
                    val list = filtered.parallelStream()
                        .map { (app, hidden) ->
                            val isSuspended = ((app.flags and ApplicationInfo.FLAG_SUSPENDED) != 0) ||
                                (isProfileOwner && PolicyController.isSuspended(this@ShelterService, app.packageName))
                            ApplicationInfoWrapper(app)
                                .loadLabel(packageManagerRef, app)
                                .setHidden(hidden)
                                .setSuspended(isSuspended)
                                .setUninstallBlocked(isProfileOwner && PolicyController.isUninstallBlocked(this@ShelterService, app.packageName))
                                .setMeteredDataDisabled(app.packageName in meteredBlocked)
                                .setRunning(app.packageName in runningPkgs)
                                .setVersionName(versionMap[app.packageName] ?: "")
                        }
                        .collect(java.util.stream.Collectors.toList())
                        .sortedWith(compareBy<ApplicationInfoWrapper> { it.isHidden || (!isProfileOwner && !it.enabled) }.thenBy { it.label.lowercase() })

                    callback.callback(list)
                } catch (_: Exception) {
                    try { callback.callback(emptyList()) } catch (_: Exception) {}
                }
            }
        }

        override fun loadIcon(info: ApplicationInfoWrapper, callback: ILoadIconCallback) {
            ioExecutor.execute {
                try {
                    val pmFlags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
                    val appInfo = packageManagerRef.getApplicationInfo(info.packageName, pmFlags)
                    val icon = Utility.drawableToBitmap(appInfo.loadUnbadgedIcon(packageManagerRef))
                    callback.callback(icon)
                } catch (_: Exception) {
                }
            }
        }

        override fun installApp(app: ApplicationInfoWrapper, callback: IAppInstallCallback) {
            if (!app.isSystem) {
                val intent = Intent(DummyActivity.INSTALL_PACKAGE).apply {
                    component = ComponentName(this@ShelterService, DummyActivity::class.java)
                    putExtra("package", app.packageName)
                    putExtra("apk", app.sourceDir)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        putExtra("split_apks", app.splitApks)
                    }
                    putExtra("callback", Bundle().apply { putBinder("callback", callback.asBinder()) })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                DummyActivity.registerSameProcessRequest(intent)
                startActivityProxy?.startActivity(intent)
            } else if (isProfileOwner) {
                policyManager.enableSystemApp(adminComponent, app.packageName)
                policyManager.setApplicationHidden(adminComponent, app.packageName, false)
                AuditLogManager.log("CLONE", "WORK", app.packageName, "Enabled system app")
                callback.callback(Activity.RESULT_OK)
            } else {
                callback.callback(RESULT_CANNOT_INSTALL_SYSTEM_APP)
            }
        }

        override fun installApk(uriForwarder: UriForwardProxy, callback: IAppInstallCallback) {
            installSplitApk(uriForwarder, "package.apk", callback)
        }

        override fun installSplitApk(
            uriForwarder: UriForwardProxy,
            fileName: String?,
            callback: IAppInstallCallback
        ) {
            val suffix = fileName?.substringAfterLast('.', "apk")?.ifBlank { "apk" } ?: "apk"
            val uri = FileProviderProxy.setUriForwardProxy(uriForwarder, suffix)
            val intent = Intent(DummyActivity.INSTALL_PACKAGE).apply {
                component = ComponentName(this@ShelterService, DummyActivity::class.java)
                putExtra("direct_install_apk", uri)
                putExtra("direct_install_filename", fileName ?: "package.apk")
                putExtra("callback", Bundle().apply { putBinder("callback", callback.asBinder()) })
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            DummyActivity.registerSameProcessRequest(intent)
            startActivityProxy?.startActivity(intent)
        }

        override fun uninstallApp(app: ApplicationInfoWrapper, callback: IAppInstallCallback) {
            if (!app.isSystem) {
                val intent = Intent(DummyActivity.UNINSTALL_PACKAGE).apply {
                    component = ComponentName(this@ShelterService, DummyActivity::class.java)
                    putExtra("package", app.packageName)
                    putExtra("callback", Bundle().apply { putBinder("callback", callback.asBinder()) })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                DummyActivity.registerSameProcessRequest(intent)
                startActivityProxy?.startActivity(intent)
            } else if (isProfileOwner) {
                policyManager.setApplicationHidden(adminComponent, app.packageName, true)
                callback.callback(Activity.RESULT_OK)
            } else {
                callback.callback(RESULT_CANNOT_INSTALL_SYSTEM_APP)
            }
        }

        override fun freezeApp(app: ApplicationInfoWrapper) {
            requireProfileOwner()
            policyManager.setApplicationHidden(adminComponent, app.packageName, true)
            AuditLogManager.log("FREEZE", "WORK", app.packageName, "Hidden via DPM")
        }

        override fun unfreezeApp(app: ApplicationInfoWrapper) {
            requireProfileOwner()
            policyManager.setApplicationHidden(adminComponent, app.packageName, false)
            AuditLogManager.log("UNFREEZE", "WORK", app.packageName, "Unhidden via DPM")
        }

        override fun suspendApp(pkgName: String, suspended: Boolean) {
            requireProfileOwner()
            PolicyController.setSuspended(this@ShelterService, listOf(pkgName), suspended)
            AuditLogManager.log(if (suspended) "SUSPEND" else "UNSUSPEND", "WORK", pkgName, "DPM suspend=$suspended")
        }

        override fun freezePackages(packages: List<String>?) {
            requireProfileOwner()
            val list = packages ?: return
            list.forEach { pkg ->
                runCatching { policyManager.setApplicationHidden(adminComponent, pkg, true) }
            }
            AuditLogManager.log("BATCH_FREEZE", "WORK", "-", "Froze ${list.size} apps")
        }

        override fun unfreezePackages(packages: List<String>?) {
            requireProfileOwner()
            val list = packages ?: return
            list.forEach { pkg ->
                runCatching { policyManager.setApplicationHidden(adminComponent, pkg, false) }
            }
            AuditLogManager.log("BATCH_UNFREEZE", "WORK", "-", "Unfroze ${list.size} apps")
        }

        override fun suspendPackages(packages: List<String>?, suspended: Boolean) {
            requireProfileOwner()
            val list = packages ?: return
            PolicyController.setSuspended(this@ShelterService, list, suspended)
            AuditLogManager.log("BATCH_SUSPEND", "WORK", "-", "Suspended=$suspended for ${list.size} apps")
        }

        override fun setUninstallBlocked(pkgName: String, blocked: Boolean) {
            requireProfileOwner()
            PolicyController.setUninstallBlocked(this@ShelterService, pkgName, blocked)
            AuditLogManager.log("PROTECT", "WORK", pkgName, "Uninstall blocked=$blocked")
        }

        override fun isUninstallBlocked(pkgName: String): Boolean =
            isProfileOwner && PolicyController.isUninstallBlocked(this@ShelterService, pkgName)

        override fun setMeteredDataDisabled(pkgName: String, disabled: Boolean) {
            requireProfileOwner()
            PolicyController.setMeteredDataDisabled(this@ShelterService, pkgName, disabled)
            AuditLogManager.log("NET_DPM", "WORK", pkgName, "Metered data disabled=$disabled")
        }

        override fun getMeteredDataDisabledPackages(): List<String> =
            if (isProfileOwner) PolicyController.getMeteredDataDisabledPackages(this@ShelterService) else emptyList()

        override fun clearAppUserData(pkgName: String) {
            requireProfileOwner()
            PolicyController.clearAppUserData(this@ShelterService, pkgName)
        }

        override fun getPermissionPolicy(): Int {
            if (!isProfileOwner) return DevicePolicyManager.PERMISSION_POLICY_PROMPT
            return runCatching { policyManager.getPermissionPolicy(adminComponent) }
                .getOrDefault(DevicePolicyManager.PERMISSION_POLICY_PROMPT)
        }

        override fun setPermissionPolicy(policy: Int) {
            requireProfileOwner()
            runCatching { policyManager.setPermissionPolicy(adminComponent, policy) }
            AuditLogManager.log("PERM_POLICY", "WORK", "-", "Default permission policy=$policy")
        }

        override fun getAppRequestedPermissions(pkgName: String): List<String> {
            return try {
                @Suppress("DEPRECATION")
                val info = packageManagerRef.getPackageInfo(pkgName, PackageManager.GET_PERMISSIONS)
                info.requestedPermissions?.toList() ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }

        override fun getAppPermissionGrantState(pkgName: String, permission: String): Int {
            if (!isProfileOwner) return DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
            return runCatching {
                policyManager.getPermissionGrantState(adminComponent, pkgName, permission)
            }.getOrDefault(DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
        }

        override fun setAppPermissionGrantState(pkgName: String, permission: String, state: Int): Boolean {
            requireProfileOwner()
            val ok = runCatching {
                policyManager.setPermissionGrantState(adminComponent, pkgName, permission, state)
            }.getOrDefault(false)
            AuditLogManager.log("PERM", "WORK", pkgName, "$permission -> $state ($ok)")
            return ok
        }

        override fun getApplicationRestrictionsJson(pkgName: String): String =
            PolicyController.getApplicationRestrictionsJson(this@ShelterService, pkgName)

        override fun setApplicationRestrictionsJson(pkgName: String, json: String) {
            requireProfileOwner()
            PolicyController.setApplicationRestrictionsJson(this@ShelterService, pkgName, json)
        }

        override fun hasUsageStatsPermission(): Boolean = Utility.checkUsageStatsPermission(this@ShelterService)
        override fun hasSystemAlertPermission(): Boolean = Utility.checkSystemAlertPermission(this@ShelterService)
        override fun hasAllFileAccessPermission(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Utility.checkAllFileAccessPermission(this@ShelterService) else true

        override fun getCrossProfileWidgetProviders(): List<String> {
            requireProfileOwner()
            return policyManager.getCrossProfileWidgetProviders(adminComponent)
        }

        override fun setCrossProfileWidgetProviderEnabled(pkgName: String, enabled: Boolean): Boolean {
            requireProfileOwner()
            return if (enabled) policyManager.addCrossProfileWidgetProvider(adminComponent, pkgName)
            else policyManager.removeCrossProfileWidgetProvider(adminComponent, pkgName)
        }

        override fun setStartActivityProxy(proxy: IStartActivityProxy?) {
            startActivityProxy = proxy
        }

        override fun getCrossProfilePackages(): List<String> {
            requireProfileOwner()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
            return ArrayList(policyManager.getCrossProfilePackages(adminComponent))
        }

        override fun setCrossProfilePackages(packages: List<String>?) {
            requireProfileOwner()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                policyManager.setCrossProfilePackages(adminComponent, (packages ?: emptyList()).toSet())
            }
        }

        override fun getAlwaysOnVpnPackage(): String? {
            if (!isProfileOwner) return null
            return runCatching { policyManager.getAlwaysOnVpnPackage(adminComponent) }.getOrNull()
        }

        override fun isAlwaysOnVpnLockdown(): Boolean {
            if (!isProfileOwner || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
            return runCatching { policyManager.isAlwaysOnVpnLockdownEnabled(adminComponent) }.getOrDefault(false)
        }

        override fun setAlwaysOnVpn(vpnPackage: String?, lockdown: Boolean, allowlist: List<String>?): Boolean {
            requireProfileOwner()
            return PolicyController.setAlwaysOnVpn(this@ShelterService, vpnPackage, lockdown, allowlist)
        }

        override fun getInstalledCaCertSummaries(): List<String> =
            PolicyController.getInstalledCaCertSummaries(this@ShelterService)

        override fun installCaCert(certBytes: ByteArray): Boolean {
            requireProfileOwner()
            return PolicyController.installCaCert(this@ShelterService, certBytes)
        }

        override fun uninstallCaCertByIndex(index: Int): Boolean {
            requireProfileOwner()
            return PolicyController.uninstallCaCertByIndex(this@ShelterService, index)
        }

        override fun getPermittedInputMethods(): List<String>? {
            if (!isProfileOwner) return null
            return runCatching { policyManager.getPermittedInputMethods(adminComponent) }.getOrNull()
        }

        override fun setPermittedInputMethods(packages: List<String>?): Boolean {
            requireProfileOwner()
            return runCatching { policyManager.setPermittedInputMethods(adminComponent, packages) }.getOrDefault(false)
        }

        override fun getPermittedAccessibilityServices(): List<String>? {
            if (!isProfileOwner) return null
            return runCatching { policyManager.getPermittedAccessibilityServices(adminComponent) }.getOrNull()
        }

        override fun setPermittedAccessibilityServices(packages: List<String>?): Boolean {
            requireProfileOwner()
            return runCatching { policyManager.setPermittedAccessibilityServices(adminComponent, packages) }.getOrDefault(false)
        }

        override fun applyPoliciesNow() {
            if (isProfileOwner) {
                PolicyController.enforceAllWorkPolicies(this@ShelterService)
            }
        }

        override fun syncBooleanPolicy(key: String, value: Boolean): Boolean {
            if (!isProfileOwner) return false
            return PolicyController.applySingleBooleanPolicy(this@ShelterService, key, value)
        }

        override fun syncAllBooleanPolicies(keys: List<String>, values: BooleanArray): Boolean {
            if (!isProfileOwner) return false
            val storage = LocalStorageManager.getInstance()
            val count = minOf(keys.size, values.size)
            for (i in 0 until count) {
                storage.setBoolean(keys[i], values[i])
            }
            PolicyController.enforceAllWorkPolicies(this@ShelterService)
            return true
        }

        override fun freezeAllWorkApps(): Int {
            requireProfileOwner()
            return PolicyController.freezeAllWorkApps(this@ShelterService)
        }

        override fun unfreezeAllWorkApps(): Int {
            requireProfileOwner()
            return PolicyController.unfreezeAllWorkApps(this@ShelterService)
        }

        override fun isUsingUnifiedPassword(): Boolean =
            PolicyController.isUsingUnifiedPassword(this@ShelterService)

        override fun getMaximumTimeToLock(): Long =
            PolicyController.getMaximumTimeToLock(this@ShelterService)

        override fun setMaximumTimeToLock(timeMs: Long) {
            requireProfileOwner()
            PolicyController.setMaximumTimeToLock(this@ShelterService, timeMs)
        }

        override fun openWorkPasswordSetup() {
            requireProfileOwner()
            val intent = Intent(DummyActivity.SET_WORK_PASSWORD).apply {
                component = ComponentName(this@ShelterService, DummyActivity::class.java)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            DummyActivity.registerSameProcessRequest(intent)
            startActivityProxy?.startActivity(intent)
        }

        override fun lockWorkProfileNow(): Boolean {
            requireProfileOwner()
            return PolicyController.lockWorkProfileNow(this@ShelterService)
        }

        override fun deliverClipboardOnce(text: String, clearAfterSeconds: Int) {
            PolicyController.deliverClipboardOnce(this@ShelterService, text, clearAfterSeconds)
        }

        override fun setProfileCustomization(profileName: String?, orgName: String?, colorArgb: Int) {
            requireProfileOwner()
            val storage = LocalStorageManager.getInstance()
            if (!profileName.isNullOrBlank()) storage.setString(LocalStorageManager.PREF_PROFILE_NAME, profileName)
            if (!orgName.isNullOrBlank()) storage.setString(LocalStorageManager.PREF_ORG_NAME, orgName)
            if (colorArgb != Int.MIN_VALUE) storage.setInt(LocalStorageManager.PREF_ORG_COLOR, colorArgb)
            PolicyController.enforceAllWorkPolicies(this@ShelterService)
        }

        override fun getProfileTelemetryJson(): String =
            PolicyController.getNativeTelemetryJson(this@ShelterService)
    }

    private fun requireProfileOwner() {
        if (!isProfileOwner) {
            throw IllegalStateException("Operation requires Profile Owner context")
        }
    }

    override fun onCreate() {
        super.onCreate()
        policyManager = getSystemService(DevicePolicyManager::class.java)
        packageManagerRef = packageManager
        isProfileOwner = policyManager.isProfileOwnerApp(packageName)
        adminComponent = ComponentName(applicationContext, ShelterDeviceAdminReceiver::class.java)
    }

    override fun onBind(intent: Intent): IBinder {
        if (intent.getBooleanExtra("foreground", false)) {
            setForeground()
        }
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        @Suppress("DEPRECATION")
        stopForeground(true)
        return false
    }

    private fun isHidden(pkg: String): Boolean =
        isProfileOwner && runCatching { policyManager.isApplicationHidden(adminComponent, pkg) }.getOrDefault(false)

    private fun setForeground() {
        val notif = Utility.buildNotification(
            this,
            getString(R.string.app_name),
            getString(R.string.service_title),
            getString(R.string.service_desc),
            R.drawable.ic_notification_white_24dp
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (isProfileOwner) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgsType)
        } catch (_: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            }
        }
    }

    companion object {
        const val RESULT_CANNOT_INSTALL_SYSTEM_APP = 100001
        private const val NOTIFICATION_ID = 0x49a11
    }
}
