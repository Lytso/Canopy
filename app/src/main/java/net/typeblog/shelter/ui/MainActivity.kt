package net.typeblog.shelter.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.database.Cursor
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.provider.OpenableColumns
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.Fragment
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomnavigation.BottomNavigationView
import net.typeblog.shelter.R
import net.typeblog.shelter.ShelterApplication
import net.typeblog.shelter.services.IAppInstallCallback
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.services.IStartActivityProxy
import net.typeblog.shelter.services.KillerService
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.SplitApkHelper
import net.typeblog.shelter.util.UriForwardProxy
import net.typeblog.shelter.util.Utility

class MainActivity : AppCompatActivity() {

    private val startSetup =
        registerForActivityResult(SetupWizardActivity.SetupWizardContract()) { setupWizardCb(it) }
    private val resumeSetup =
        registerForActivityResult(SetupWizardActivity.ResumeSetupContract()) { setupWizardCb(it) }
    private val selectApk = registerForActivityResult(
        Utility.ActivityResultContractInputWrapper(
            ActivityResultContracts.OpenDocument(),
            arrayOf(
                "application/vnd.android.package-archive",
                "application/zip",
                "application/octet-stream",
                "*/*"
            )
        )
    ) { onApkSelected(it) }

    private val tryStartWorkService =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { tryStartWorkServiceCb(it) }
    private val bindWorkServiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { bindWorkServiceCb(it) }

    private lateinit var storage: LocalStorageManager
    private var restarting = false
    private var viewBuilt = false
    private var serviceMain: IShelterService? = null
    private var serviceWork: IShelterService? = null
    var showAll = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.main_toolbar))
        storage = LocalStorageManager.getInstance()

        if (getSystemService(DevicePolicyManager::class.java).isProfileOwnerApp(packageName)) {
            finish()
        } else {
            init()
        }
    }

    private fun init() {
        when {
            storage.getBoolean(LocalStorageManager.PREF_IS_SETTING_UP) && !Utility.isWorkProfileAvailable(this) -> {
                resumeSetup.launch(null)
            }
            !storage.getBoolean(LocalStorageManager.PREF_HAS_SETUP) -> {
                startSetup.launch(null)
            }
            else -> {
                SettingsManager.getInstance().applyAll()
                // Warm up selected privilege backend without unwanted su prompts
                Thread {
                    PrivilegeManager.recheckCurrentMode()
                    if (PrivilegeManager.hasRootAccess()) {
                        RootController.applyAllFirewallRules()
                    }
                }.start()
                bindServices()
            }
        }
    }

    private fun setupWizardCb(result: Boolean) {
        if (result) init() else finish()
    }

    private fun bindServices() {
        (application as ShelterApplication).bindShelterService(object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                serviceMain = IShelterService.Stub.asInterface(service)
                if (serviceWork != null && serviceWork?.asBinder()?.isBinderAlive == true) {
                    finalizeServiceBinding()
                } else {
                    tryStartWork()
                }
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }, false)
    }

    private fun finalizeServiceBinding() {
        val main = serviceMain ?: return
        val work = serviceWork ?: return
        if (viewBuilt) return
        viewBuilt = true
        registerStartActivityProxies()
        startKiller(main, work)
        buildView(main, work)
    }

    private fun tryStartWork() {
        val intent = Intent(DummyActivity.TRY_START_SERVICE).apply {
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        try {
            Utility.transferIntentToProfile(this, intent)
        } catch (_: IllegalStateException) {
            storage.setBoolean(LocalStorageManager.PREF_HAS_SETUP, false)
            Toast.makeText(this, getString(R.string.work_profile_not_found), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        tryStartWorkService.launch(intent)
    }

    private fun tryStartWorkServiceCb(result: ActivityResult) {
        if (result.resultCode == RESULT_OK) {
            bindWork()
        } else {
            showWorkProfilePausedDialog()
        }
    }

    private fun showWorkProfilePausedDialog() {
        val hasPerm = checkSelfPermission("android.permission.MODIFY_QUIET_MODE") ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val canToggleDirectly = hasPerm || PrivilegeManager.hasShellAccess()
        AlertDialog.Builder(this)
            .setTitle(R.string.work_paused_dialog_title)
            .setMessage(R.string.work_paused_dialog_msg)
            .setCancelable(false)
            .setPositiveButton(R.string.btn_work_profile_resume) { _, _ ->
                if (canToggleDirectly) {
                    Toast.makeText(this, R.string.toast_work_resuming, Toast.LENGTH_SHORT).show()
                    Thread {
                        val res = RootController.setWorkProfilePaused(this, false)
                        if (res.ok) {
                            try { Thread.sleep(1200) } catch (_: Exception) {}
                            runOnUiThread { if (!isFinishing) tryStartWork() }
                        } else {
                            runOnUiThread {
                                Toast.makeText(this, getString(R.string.toast_failed, res.stderr), Toast.LENGTH_LONG).show()
                                Utility.openWorkProfileSettings(this)
                                finish()
                            }
                        }
                    }.start()
                } else {
                    Utility.openWorkProfileSettings(this)
                    finish()
                }
            }
            .setNeutralButton(R.string.btn_open_android_work_settings) { _, _ ->
                Utility.openWorkProfileSettings(this)
                finish()
            }
            .setNegativeButton(R.string.crash_btn_close) { _, _ -> finish() }
            .show()
    }

    private fun bindWork() {
        val intent = Intent(DummyActivity.START_SERVICE).apply {
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        Utility.transferIntentToProfile(this, intent)
        bindWorkServiceLauncher.launch(intent)
    }

    private fun bindWorkServiceCb(result: ActivityResult) {
        if (result.resultCode == RESULT_OK && result.data != null) {
            val extra = result.data?.getBundleExtra("extra")
            val binder = extra?.getBinder("service")
            if (binder != null) {
                serviceWork = IShelterService.Stub.asInterface(binder)
                if (serviceMain != null && serviceMain?.asBinder()?.isBinderAlive == true) {
                    finalizeServiceBinding()
                } else {
                    // Activity was recreated while DummyActivity was running — rebind serviceMain first
                    bindServices()
                }
            }
        }
    }

    private fun startKiller(main: IShelterService, work: IShelterService) {
        val intent = Intent(this, KillerService::class.java).apply {
            putExtra("extra", Bundle().apply {
                putBinder("main", main.asBinder())
                putBinder("work", work.asBinder())
            })
        }
        startService(intent)
    }

    private fun buildView(main: IShelterService, work: IShelterService) {
        val pager = findViewById<ViewPager2>(R.id.main_pager)
        val nav = findViewById<BottomNavigationView>(R.id.main_bottom_navigation)
        pager.offscreenPageLimit = 3

        pager.adapter = object : FragmentStateAdapter(this) {
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> AppListFragment.newInstance(main, false)
                1 -> AppListFragment.newInstance(work, true)
                2 -> ControlCenterFragment.newInstance(work)
                3 -> AuditLogFragment()
                else -> throw IllegalStateException("Unexpected tab $position")
            }

            override fun getItemCount(): Int = 4
        }

        val menuIds = intArrayOf(
            R.id.bottom_navigation_main,
            R.id.bottom_navigation_work,
            R.id.bottom_navigation_control,
            R.id.bottom_navigation_audit
        )
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (position in menuIds.indices) {
                    nav.selectedItemId = menuIds[position]
                }
            }
        })
        nav.setOnItemSelectedListener { item ->
            val idx = menuIds.indexOf(item.itemId)
            if (idx >= 0) pager.currentItem = idx
            true
        }
    }

    fun getService(isRemote: Boolean): IShelterService? =
        if (isRemote) serviceWork else serviceMain

    fun getOtherService(isRemote: Boolean): IShelterService? =
        if (isRemote) serviceMain else serviceWork

    private fun servicesAlive(): Boolean {
        return try {
            serviceMain?.ping()
            serviceWork?.ping()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun registerStartActivityProxies() {
        try {
            serviceMain?.setStartActivityProxy(object : IStartActivityProxy.Stub() {
                override fun startActivity(intent: Intent) {
                    this@MainActivity.startActivity(intent)
                }
            })
            serviceWork?.setStartActivityProxy(object : IStartActivityProxy.Stub() {
                override fun startActivity(intent: Intent) {
                    val dummy = Intent(intent.action)
                    Utility.transferIntentToProfileUnsigned(this@MainActivity, dummy)
                    intent.component = dummy.component
                    this@MainActivity.startActivity(intent)
                }
            })
        } catch (e: RemoteException) {
            throw RuntimeException(e)
        }
    }

    fun ensureServicesAlive() {
        if (restarting) return
        if (serviceMain != null && serviceWork != null && !servicesAlive()) {
            doOnDestroy()
            restarting = true
            val i = intent
            finish()
            startActivity(i)
        }
    }

    override fun onResume() {
        super.onResume()
        ensureServicesAlive()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!restarting) doOnDestroy()
    }

    private fun doOnDestroy() {
        stopService(Intent(this, KillerService::class.java))
        Utility.killShelterServices(serviceMain, serviceWork)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_activity_menu, menu)
        val searchView = menu.findItem(R.id.main_menu_search).actionView as SearchView
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false
            override fun onQueryTextChange(newText: String?): Boolean {
                val i = Intent(BROADCAST_SEARCH_FILTER_CHANGED).apply {
                    putExtra("text", (newText ?: "").lowercase().trim())
                }
                LocalBroadcastManager.getInstance(this@MainActivity).sendBroadcast(i)
                return true
            }
        })
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.main_menu_freeze_all -> {
                showQuickFreezeMenu()
                true
            }
            R.id.main_menu_settings -> {
                val work = serviceWork ?: return true
                val i = Intent(this, SettingsActivity::class.java).apply {
                    putExtra("extras", Bundle().apply { putBinder("profile_service", work.asBinder()) })
                }
                startActivity(i)
                true
            }
            R.id.main_menu_create_freeze_all_shortcut -> {
                val launch = Intent(DummyActivity.PUBLIC_FREEZE_ALL).apply {
                    component = ComponentName(this@MainActivity, DummyActivity::class.java)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
                Utility.createLauncherShortcut(
                    this, launch,
                    Icon.createWithResource(this, R.mipmap.ic_freeze),
                    "shelter-freeze-all",
                    getString(R.string.freeze_all_shortcut)
                )
                true
            }
            R.id.main_menu_install_app_to_profile -> {
                selectApk.launch(null)
                true
            }
            R.id.main_menu_show_all -> {
                val update = {
                    showAll = !item.isChecked
                    item.isChecked = showAll
                    LocalBroadcastManager.getInstance(this)
                        .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                }
                if (!item.isChecked) {
                    AlertDialog.Builder(this)
                        .setMessage(R.string.show_all_warning)
                        .setPositiveButton(R.string.first_run_alert_continue) { _, _ -> update() }
                        .setNegativeButton(R.string.first_run_alert_cancel, null)
                        .show()
                } else {
                    update()
                }
                true
            }
            R.id.main_menu_documents_ui -> {
                val i = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(null, "vnd.android.document/root")
                }
                runCatching { startActivity(i) }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showQuickFreezeMenu() {
        val autoCount = storage.getStringList(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE).size
        val options = arrayOf(
            getString(R.string.quick_freeze_auto_list, autoCount),
            getString(R.string.quick_freeze_all_work),
            getString(R.string.quick_unfreeze_all_work),
            getString(R.string.btn_work_profile_pause)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.quick_freeze_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val i = Intent(DummyActivity.PUBLIC_FREEZE_ALL).apply {
                            component = ComponentName(this@MainActivity, DummyActivity::class.java)
                        }
                        startActivity(i)
                    }
                    1 -> {
                        Thread {
                            val count = runCatching { serviceWork?.freezeAllWorkApps() ?: 0 }.getOrDefault(0)
                            runOnUiThread {
                                Toast.makeText(this, getString(R.string.toast_froze_work_apps, count), Toast.LENGTH_LONG).show()
                                LocalBroadcastManager.getInstance(this)
                                    .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                            }
                        }.start()
                    }
                    2 -> {
                        Thread {
                            val count = runCatching { serviceWork?.unfreezeAllWorkApps() ?: 0 }.getOrDefault(0)
                            runOnUiThread {
                                Toast.makeText(this, getString(R.string.toast_unfroze_work_apps, count), Toast.LENGTH_LONG).show()
                                LocalBroadcastManager.getInstance(this)
                                    .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                            }
                        }.start()
                    }
                    3 -> {
                        val hasPerm = checkSelfPermission("android.permission.MODIFY_QUIET_MODE") ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (hasPerm || PrivilegeManager.hasShellAccess()) {
                            Thread {
                                val res = RootController.setWorkProfilePaused(this, true)
                                runOnUiThread {
                                    Toast.makeText(
                                        this,
                                        if (res.ok) getString(R.string.toast_work_paused) else getString(R.string.toast_failed, res.stderr),
                                        Toast.LENGTH_LONG
                                    ).show()
                                    if (res.ok) finish()
                                }
                            }.start()
                        } else {
                            Utility.openWorkProfileSettings(this)
                        }
                    }
                }
            }
            .show()
    }

    private fun resolveDisplayName(uri: Uri): String {
        var name = "package.apk"
        val cursor: Cursor? = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = it.getString(idx) ?: name
            }
        }
        return name
    }

    private fun onApkSelected(uri: Uri?) {
        if (uri == null) return
        val fileName = resolveDisplayName(uri)
        val silentShell = storage.getBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, false) &&
            PrivilegeManager.hasShellAccess()

        if (silentShell) {
            val label = PrivilegeManager.state.value.mode.label
            Toast.makeText(this, "Installing $fileName silently ($label)...", Toast.LENGTH_SHORT).show()
            Thread {
                val staged = SplitApkHelper.extractBundleToCache(this, uri, fileName)
                val workId = RootController.getWorkUserId()
                val res = RootController.silentInstallApks(workId, staged)
                staged.forEach { runCatching { it.delete() } }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (res.ok) getString(R.string.install_app_to_profile_success) else "Failed: ${res.stderr}",
                        Toast.LENGTH_LONG
                    ).show()
                    LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                }
            }.start()
            return
        }

        val proxy = UriForwardProxy(applicationContext, uri)
        try {
            serviceWork?.installSplitApk(proxy, fileName, object : IAppInstallCallback.Stub() {
                override fun callback(result: Int) {
                    runOnUiThread {
                        if (result == RESULT_OK) {
                            Toast.makeText(this@MainActivity, R.string.install_app_to_profile_success, Toast.LENGTH_LONG).show()
                            LocalBroadcastManager.getInstance(this@MainActivity)
                                .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                        }
                    }
                }
            })
        } catch (_: RemoteException) {
        }
    }

    companion object {
        const val BROADCAST_SEARCH_FILTER_CHANGED = "net.typeblog.shelter.broadcast.SEARCH_FILTER_CHANGED"
    }
}
