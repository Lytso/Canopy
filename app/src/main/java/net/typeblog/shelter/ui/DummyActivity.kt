package net.typeblog.shelter.ui

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.os.StrictMode
import android.widget.Toast
import androidx.core.content.ContextCompat
import net.typeblog.shelter.R
import net.typeblog.shelter.ShelterApplication
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver
import net.typeblog.shelter.services.FreezeService
import net.typeblog.shelter.services.IAppInstallCallback
import net.typeblog.shelter.services.IFileShuttleService
import net.typeblog.shelter.services.IFileShuttleServiceCallback
import net.typeblog.shelter.util.AuditLogManager
import net.typeblog.shelter.util.AuthenticationUtility
import net.typeblog.shelter.util.CrashHandler
import net.typeblog.shelter.util.FileProviderProxy
import net.typeblog.shelter.util.InstallationProgressListener
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PolicyController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.SplitApkHelper
import net.typeblog.shelter.util.Utility
import java.io.File
import java.io.IOException

class DummyActivity : Activity() {

    private var isProfileOwner = false
    private lateinit var policyManager: DevicePolicyManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        policyManager = getSystemService(DevicePolicyManager::class.java)
        isProfileOwner = policyManager.isProfileOwnerApp(packageName)

        if (isProfileOwner) {
            Utility.enforceWorkProfilePolicies(this)
            SettingsManager.getInstance().applyAll()

            synchronized(DummyActivity::class.java) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasRequestedPermission &&
                    FINALIZE_PROVISION != intent.action
                ) {
                    hasRequestedPermission = true
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(
                            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                            REQUEST_PERMISSION_POST_NOTIFICATIONS
                        )
                        return
                    }
                }
            }
        }
        init()
    }

    private fun init() {
        val intent = intent
        if (!checkSameProcessRequest(intent)) {
            if (!AuthenticationUtility.checkIntent(intent)) {
                if (intent.action !in ACTIONS_ALLOWED_WITHOUT_SIGNATURE) {
                    finish()
                    return
                }
            }
        }

        when (intent.action) {
            START_SERVICE -> actionStartService()
            TRY_START_SERVICE -> {
                setResult(RESULT_OK)
                finish()
            }
            INSTALL_PACKAGE -> actionInstallPackage()
            UNINSTALL_PACKAGE -> actionUninstallPackage()
            FINALIZE_PROVISION -> actionFinalizeProvision()
            UNFREEZE_AND_LAUNCH, PUBLIC_UNFREEZE_AND_LAUNCH -> actionUnfreezeAndLaunch()
            PUBLIC_FREEZE_ALL -> actionPublicFreezeAll()
            FREEZE_ALL_IN_LIST -> actionFreezeAllInList()
            START_FILE_SHUTTLE, START_FILE_SHUTTLE_2 -> actionStartFileShuttle()
            SYNCHRONIZE_PREFERENCE -> actionSynchronizePreference()
            SET_WORK_PASSWORD -> actionSetWorkPassword()
            DELIVER_CLIPBOARD -> actionDeliverClipboard()
            APPLY_POLICIES_NOW -> {
                if (isProfileOwner) PolicyController.enforceAllWorkPolicies(this)
                finish()
            }
            else -> finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == PACKAGEINSTALLER_CALLBACK) {
            val status = intent.extras?.getInt(PackageInstaller.EXTRA_STATUS) ?: PackageInstaller.STATUS_FAILURE
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.extras?.get(Intent.EXTRA_INTENT) as? Intent
                    if (confirm != null) startActivity(confirm) else appInstallFinished(RESULT_CANCELED)
                }
                PackageInstaller.STATUS_SUCCESS -> appInstallFinished(RESULT_OK)
                else -> appInstallFinished(RESULT_CANCELED)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_INSTALL_PACKAGE) {
            appInstallFinished(resultCode)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        when (requestCode) {
            REQUEST_PERMISSION_EXTERNAL_STORAGE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    doStartFileShuttle()
                } else finish()
            }
            REQUEST_PERMISSION_POST_NOTIFICATIONS -> init()
            else -> super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        }
    }

    private fun actionFinalizeProvision() {
        if (isProfileOwner) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                val i = Intent(FINALIZE_PROVISION)
                Utility.transferIntentToProfileUnsigned(this, i)
                startActivity(i)
            }
            finish()
        } else {
            LocalStorageManager.getInstance().setBoolean(LocalStorageManager.PREF_HAS_SETUP, true)
            LocalStorageManager.getInstance().setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, false)
            val i = Intent(SetupWizardActivity.ACTION_PROFILE_PROVISIONED).apply {
                component = ComponentName(this@DummyActivity, SetupWizardActivity::class.java)
            }
            startActivity(i)
            Toast.makeText(this, getString(R.string.provision_finished), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun actionStartService() {
        (application as ShelterApplication).bindShelterService(object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                val data = Intent().apply {
                    putExtra("extra", Bundle().apply { putBinder("service", service) })
                }
                setResult(RESULT_OK, data)
                finish()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }, true)
    }

    @Suppress("DEPRECATION")
    private fun actionInstallPackage() {
        var uri: Uri? = intent.getStringExtra("package")?.let { Uri.fromParts("package", it, null) }
        val fileName = intent.getStringExtra("direct_install_filename")
        val policy = StrictMode.getVmPolicy()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || intent.hasExtra("direct_install_apk")) {
            when {
                intent.hasExtra("apk") -> uri = Uri.fromFile(File(intent.getStringExtra("apk")!!))
                intent.hasExtra("direct_install_apk") -> uri = intent.getParcelableExtra("direct_install_apk")
            }
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        }

        if (uri == null) {
            appInstallFinished(RESULT_CANCELED)
            StrictMode.setVmPolicy(policy)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || SplitApkHelper.isArchiveBundle(fileName)) {
            try {
                if (isProfileOwner) PolicyController.temporarilyUnlockInstall(this)
                actionInstallPackageSession(uri, fileName, intent.getStringArrayExtra("split_apks"))
            } catch (t: Throwable) {
                CrashHandler.showNonFatalError(this, "Clone / Install Error", t)
                appInstallFinished(RESULT_CANCELED)
            }
        } else {
            try {
                if (isProfileOwner) PolicyController.temporarilyUnlockInstall(this)
                val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE, uri).apply {
                    putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, packageName)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(installIntent, REQUEST_INSTALL_PACKAGE)
            } catch (t: Throwable) {
                CrashHandler.showNonFatalError(this, "Install Error", t)
                appInstallFinished(RESULT_CANCELED)
            }
        }
        StrictMode.setVmPolicy(policy)
    }

    private fun actionInstallPackageSession(uri: Uri, fileName: String?, splitApks: Array<String>?) {
        val pi = packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = pi.createSession(params)
        pi.registerSessionCallback(InstallationProgressListener(this, pi, sessionId))
        val session = pi.openSession(sessionId)

        Thread {
            val count = try {
                SplitApkHelper.writeUriToPackageInstallerSession(this, uri, fileName, splitApks, session)
            } catch (_: Exception) {
                0
            }
            runOnUiThread {
                if (count <= 0) {
                    runCatching { session.abandon() }
                    appInstallFinished(RESULT_CANCELED)
                    return@runOnUiThread
                }
                session.setStagingProgress(0.25f)
                val cbIntent = Intent(this, DummyActivity::class.java).apply {
                    action = PACKAGEINSTALLER_CALLBACK
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val piCallback = PendingIntent.getActivity(this, 0, cbIntent, flags)
                session.commit(piCallback.intentSender)
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun actionUninstallPackage() {
        val pkg = intent.getStringExtra("package") ?: run { finish(); return }
        try {
            if (isProfileOwner) PolicyController.temporarilyUnlockUninstall(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pi = packageManager.packageInstaller
                val cbIntent = Intent(this, DummyActivity::class.java).apply {
                    action = PACKAGEINSTALLER_CALLBACK
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pending = PendingIntent.getActivity(this, 0, cbIntent, flags)
                pi.uninstall(pkg, pending.intentSender)
            } else {
                val i = Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", pkg, null)).apply {
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                }
                startActivityForResult(i, REQUEST_INSTALL_PACKAGE)
            }
        } catch (t: Throwable) {
            CrashHandler.showNonFatalError(this, "Uninstall Error ($pkg)", t)
            appInstallFinished(RESULT_CANCELED)
        }
    }

    private fun appInstallFinished(resultCode: Int) {
        FileProviderProxy.clearForwardProxy()
        if (isProfileOwner) {
            PolicyController.enforceUserRestrictions(this)
        }
        if (!intent.hasExtra("callback")) {
            finish()
            return
        }
        val callbackExtra = intent.getBundleExtra("callback")
        val callback = callbackExtra?.getBinder("callback")?.let { IAppInstallCallback.Stub.asInterface(it) }
        try {
            callback?.callback(resultCode)
        } catch (_: RemoteException) {
        }
        finish()
    }

    private fun actionUnfreezeAndLaunch() {
        val pkgName = intent.getStringExtra("packageName") ?: run { finish(); return }
        if (!isProfileOwner) {
            val forward = Intent(UNFREEZE_AND_LAUNCH)
            try {
                Utility.transferIntentToProfile(this, forward)
            } catch (_: Exception) {
                Toast.makeText(this, R.string.work_profile_not_found, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            forward.putExtra("packageName", pkgName)
            forward.putExtra(
                "shouldFreeze",
                SettingsManager.getInstance().autoFreezeServiceEnabled &&
                    LocalStorageManager.getInstance().stringListContains(
                        LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, pkgName
                    )
            )
            if (intent.hasExtra("linkedPackages")) {
                val pkgs = intent.getStringExtra("linkedPackages")!!.split(",").filter { it.isNotBlank() }.toTypedArray()
                val flags = BooleanArray(pkgs.size) { idx ->
                    SettingsManager.getInstance().autoFreezeServiceEnabled &&
                        LocalStorageManager.getInstance().stringListContains(
                            LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, pkgs[idx]
                        )
                }
                forward.putExtra("linkedPackages", pkgs)
                forward.putExtra("linkedPackagesShouldFreeze", flags)
            }
            startActivity(forward)
            finish()
            return
        }

        val admin = ComponentName(this, ShelterDeviceAdminReceiver::class.java)
        if (intent.hasExtra("linkedPackages")) {
            val pkgs = intent.getStringArrayExtra("linkedPackages") ?: emptyArray()
            val shouldFreeze = intent.getBooleanArrayExtra("linkedPackagesShouldFreeze") ?: BooleanArray(pkgs.size)
            pkgs.forEachIndexed { idx, pkg ->
                runCatching { policyManager.setApplicationHidden(admin, pkg, false) }
                PolicyController.setSuspended(this, listOf(pkg), false)
                if (idx < shouldFreeze.size && shouldFreeze[idx]) registerAppToFreeze(pkg)
            }
        }

        runCatching { policyManager.setApplicationHidden(admin, pkgName, false) }
        PolicyController.setSuspended(this, listOf(pkgName), false)

        val launchIntent = packageManager.getLaunchIntentForPackage(pkgName)
        if (launchIntent != null) {
            if (intent.getBooleanExtra("shouldFreeze", false)) {
                registerAppToFreeze(pkgName)
            }
            AuditLogManager.log("LAUNCH", "WORK", pkgName, "Unfrozen & launched")
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, getString(R.string.launch_app_fail, pkgName), Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun registerAppToFreeze(pkg: String) {
        FreezeService.registerAppToFreeze(pkg)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(Intent(this, FreezeService::class.java))
            } else {
                startService(Intent(this, FreezeService::class.java))
            }
        }
    }

    private fun actionPublicFreezeAll() {
        if (!isProfileOwner) {
            val forward = Intent(FREEZE_ALL_IN_LIST)
            try {
                Utility.transferIntentToProfile(this, forward)
            } catch (_: Exception) {
                Toast.makeText(this, R.string.work_profile_not_found, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            val list = LocalStorageManager.getInstance()
                .getStringList(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE)
            forward.putExtra("list", list)
            startActivity(forward)
            finish()
        } else {
            // Fixed upstream RuntimeException crash when triggered from Work Profile
            val list = (FreezeService.getPendingQueue() +
                LocalStorageManager.getInstance().getStringList(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE))
                .distinct()
            freezeWorkPackages(list)
            finish()
        }
    }

    private fun actionFreezeAllInList() {
        if (isProfileOwner) {
            val list = intent.getStringArrayExtra("list")?.toList() ?: emptyList()
            freezeWorkPackages(list)
        }
        finish()
    }

    private fun freezeWorkPackages(list: List<String>) {
        val admin = ComponentName(this, ShelterDeviceAdminReceiver::class.java)
        val useSuspend = SettingsManager.getInstance().autoFreezeUseSuspend
        val burners = LocalStorageManager.getInstance().getStringSet(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST)
        list.filter { it.isNotBlank() }.forEach { pkg ->
            if (pkg in burners) PolicyController.clearAppUserData(this, pkg)
            if (useSuspend) PolicyController.setSuspended(this, listOf(pkg), true)
            else runCatching { policyManager.setApplicationHidden(admin, pkg, true) }
        }
        FreezeService.clearPendingQueue()
        stopService(Intent(this, FreezeService::class.java))
        AuditLogManager.log("FREEZE_ALL", "WORK", "-", "Froze ${list.size} apps (suspend=$useSuspend)")
        Toast.makeText(this, R.string.freeze_all_success, Toast.LENGTH_SHORT).show()
    }

    private fun actionSetWorkPassword() {
        val intent = Intent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD)
        runCatching { startActivity(intent) }
            .onFailure {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
            }
        finish()
    }

    private fun actionDeliverClipboard() {
        val text = intent.getStringExtra("text")
        val clearSec = intent.getIntExtra("clear_sec", 30)
        if (isProfileOwner && !text.isNullOrEmpty()) {
            PolicyController.deliverClipboardOnce(this, text, clearSec)
        }
        finish()
    }

    private fun actionStartFileShuttle() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                doStartFileShuttle()
            } else {
                requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_PERMISSION_EXTERNAL_STORAGE)
            }
        } else {
            // Check both Environment and AppOps so newly-granted permissions take effect immediately
            if (Utility.checkAllFileAccessPermission(this) && Utility.checkSystemAlertPermission(this)) {
                doStartFileShuttle()
            } else {
                // Always wake waiting DocumentsProvider callback instead of letting it hang 5s
                val callback = intent.getBundleExtra("extra")?.getBinder("callback")
                    ?.let { IFileShuttleServiceCallback.Stub.asInterface(it) }
                runCatching { callback?.callback(null) }
                finish()
            }
        }
    }

    private fun doStartFileShuttle() {
        (application as ShelterApplication).bindFileShuttleService(object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                val shuttle = IFileShuttleService.Stub.asInterface(service)
                val callback = intent.getBundleExtra("extra")?.getBinder("callback")
                    ?.let { IFileShuttleServiceCallback.Stub.asInterface(it) }
                try { callback?.callback(shuttle) } catch (_: RemoteException) {}
                finish()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        })
    }

    private fun actionSynchronizePreference() {
        val name = intent.getStringExtra("name")
        if (!name.isNullOrBlank()) {
            val storage = LocalStorageManager.getInstance()
            when {
                intent.hasExtra("boolean") -> storage.setBoolean(name, intent.getBooleanExtra("boolean", false))
                intent.hasExtra("int") -> storage.setInt(name, intent.getIntExtra("int", Int.MIN_VALUE))
                intent.hasExtra("string") -> storage.setString(name, intent.getStringExtra("string"))
            }
            SettingsManager.getInstance().applyAll()
            if (isProfileOwner) {
                PolicyController.enforceAllWorkPolicies(this)
            }
        }
        finish()
    }

    companion object {
        const val FINALIZE_PROVISION = "com.lytso.canopy.action.FINALIZE_PROVISION"
        const val START_SERVICE = "com.lytso.canopy.action.START_SERVICE"
        const val TRY_START_SERVICE = "com.lytso.canopy.action.TRY_START_SERVICE"
        const val INSTALL_PACKAGE = "com.lytso.canopy.action.INSTALL_PACKAGE"
        const val UNINSTALL_PACKAGE = "com.lytso.canopy.action.UNINSTALL_PACKAGE"
        const val UNFREEZE_AND_LAUNCH = "com.lytso.canopy.action.UNFREEZE_AND_LAUNCH"
        const val PUBLIC_UNFREEZE_AND_LAUNCH = "com.lytso.canopy.action.PUBLIC_UNFREEZE_AND_LAUNCH"
        const val PUBLIC_FREEZE_ALL = "com.lytso.canopy.action.PUBLIC_FREEZE_ALL"
        const val FREEZE_ALL_IN_LIST = "com.lytso.canopy.action.FREEZE_ALL_IN_LIST"
        const val START_FILE_SHUTTLE = "com.lytso.canopy.action.START_FILE_SHUTTLE"
        const val START_FILE_SHUTTLE_2 = "com.lytso.canopy.action.START_FILE_SHUTTLE_2"
        const val SYNCHRONIZE_PREFERENCE = "com.lytso.canopy.action.SYNCHRONIZE_PREFERENCE"
        const val PACKAGEINSTALLER_CALLBACK = "com.lytso.canopy.action.PACKAGEINSTALLER_CALLBACK"
        const val SET_WORK_PASSWORD = "com.lytso.canopy.action.SET_WORK_PASSWORD"
        const val DELIVER_CLIPBOARD = "com.lytso.canopy.action.DELIVER_CLIPBOARD"
        const val APPLY_POLICIES_NOW = "com.lytso.canopy.action.APPLY_POLICIES_NOW"

        private val ACTIONS_ALLOWED_WITHOUT_SIGNATURE = setOf(
            FINALIZE_PROVISION,
            PUBLIC_FREEZE_ALL,
            PUBLIC_UNFREEZE_AND_LAUNCH
        )

        private val ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS = setOf(
            INSTALL_PACKAGE,
            UNINSTALL_PACKAGE,
            UNFREEZE_AND_LAUNCH,
            SET_WORK_PASSWORD
        )

        private const val REQUEST_INSTALL_PACKAGE = 1
        private const val REQUEST_PERMISSION_EXTERNAL_STORAGE = 2
        private const val REQUEST_PERMISSION_POST_NOTIFICATIONS = 3

        @Volatile
        private var hasRequestedPermission = false

        @Volatile
        private var lastSameProcessRequest: Long = -1L

        @Synchronized
        fun registerSameProcessRequest(intent: Intent) {
            lastSameProcessRequest = System.currentTimeMillis()
            intent.putExtra("is_same_process", true)
        }

        @Synchronized
        private fun checkSameProcessRequest(intent: Intent): Boolean {
            if (!intent.getBooleanExtra("is_same_process", false)) return false
            if (lastSameProcessRequest == -1L) return false
            val valid = (System.currentTimeMillis() - lastSameProcessRequest) <= 5000L &&
                intent.action in ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS
            if (valid) lastSameProcessRequest = -1L
            return valid
        }
    }
}
