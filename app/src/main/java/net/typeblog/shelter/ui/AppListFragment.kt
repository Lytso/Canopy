package net.typeblog.shelter.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IAppInstallCallback
import net.typeblog.shelter.services.IGetAppsCallback
import net.typeblog.shelter.services.ILoadIconCallback
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.services.ShelterService
import net.typeblog.shelter.util.ApplicationInfoWrapper
import net.typeblog.shelter.util.FirewallMode
import net.typeblog.shelter.util.FreezeGroupManager
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.Utility

class AppListFragment : BaseFragment() {

    private var service: IShelterService? = null
    private var isRemote = false
    private var refreshing = false
    private var loadedOnce = false
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshTimeout = Runnable {
        if (refreshing) {
            refreshing = false
            if (::swipeRefresh.isInitialized) swipeRefresh.isRefreshing = false
        }
    }
    private lateinit var defaultIcon: Drawable

    private val crossProfileWidgetProviders = HashSet<String>()
    private val crossProfilePackages = HashSet<String>()

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: AppListAdapter
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private var actionMode: ActionMode? = null

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    private val searchReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            adapter.setSearchQuery(intent.getStringExtra("text"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        defaultIcon = requireActivity().packageManager.defaultActivityIcon
        val binder = requireArguments().getBinder("service")
        service = IShelterService.Stub.asInterface(binder)
        isRemote = requireArguments().getBoolean("is_remote")
    }

    override fun onStart() {
        super.onStart()
        // Preload both Main & Work lists immediately so switching to Work tab is instant
        if (!loadedOnce) {
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        val lbm = LocalBroadcastManager.getInstance(requireContext())
        lbm.registerReceiver(refreshReceiver, IntentFilter(BROADCAST_REFRESH))
        lbm.registerReceiver(searchReceiver, IntentFilter(MainActivity.BROADCAST_SEARCH_FILTER_CHANGED))
        view?.let { updateCapabilityChips(it) }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        val lbm = LocalBroadcastManager.getInstance(requireContext())
        lbm.unregisterReceiver(refreshReceiver)
        lbm.unregisterReceiver(searchReceiver)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        refreshHandler.removeCallbacks(refreshTimeout)
        refreshing = false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_list, container, false)
        recyclerView = view.findViewById(R.id.fragment_list_recycler_view)
        swipeRefresh = view.findViewById(R.id.fragment_swipe_refresh)

        val act = activity as? MainActivity
        if (service == null) service = act?.getService(isRemote)
        adapter = AppListAdapter(service, defaultIcon, isRemote).apply {
            onItemClick = { info, _ -> openAppInspector(info) }
            allowMultiSelect()
            onActionModeStart = { createMultiSelectActionMode() }
            onActionModeCancel = { actionMode?.finish() }
        }

        recyclerView.adapter = adapter
        recyclerView.layoutManager = LinearLayoutManager(requireActivity())
        recyclerView.setHasFixedSize(true)
        swipeRefresh.setOnRefreshListener { refresh() }

        setupFilterChips(view)
        return view
    }

    private fun setupFilterChips(view: View) {
        val chipGroup = view.findViewById<ChipGroup>(R.id.filter_chip_group)
        val sortChip = view.findViewById<Chip>(R.id.chip_sort)

        val chipMapping = listOf(
            R.id.chip_filter_all to AppFilterMode.ALL,
            R.id.chip_filter_running to AppFilterMode.RUNNING,
            R.id.chip_filter_frozen to AppFilterMode.FROZEN,
            R.id.chip_filter_suspended to AppFilterMode.SUSPENDED,
            R.id.chip_filter_autofreeze to AppFilterMode.AUTO_FREEZE,
            R.id.chip_filter_burner to AppFilterMode.BURNER,
            R.id.chip_filter_nonet to AppFilterMode.NO_NET,
            R.id.chip_filter_user to AppFilterMode.USER_ONLY,
            R.id.chip_filter_system to AppFilterMode.SYSTEM_ONLY
        )
        chipMapping.forEach { (id, mode) ->
            view.findViewById<Chip>(id)?.setOnClickListener {
                adapter.setFilterMode(mode)
            }
        }

        updateCapabilityChips(view)

        sortChip?.setOnClickListener {
            val modes = AppSortMode.values()
            val next = modes[(adapter.getSortMode().ordinal + 1) % modes.size]
            adapter.setSortMode(next)
            sortChip.setText(
                when (next) {
                    AppSortMode.NAME_ASC -> R.string.sort_name
                    AppSortMode.STATUS_FIRST -> R.string.sort_status
                    AppSortMode.TARGET_SDK_DESC -> R.string.sort_sdk
                }
            )
        }
    }

    private fun updateCapabilityChips(rootView: View) {
        val hasShell = PrivilegeManager.hasShellAccess()
        val hasRoot = PrivilegeManager.hasRootAccess()
        rootView.findViewById<Chip>(R.id.chip_filter_burner)?.visibility = if (isRemote) View.VISIBLE else View.GONE
        rootView.findViewById<Chip>(R.id.chip_filter_autofreeze)?.visibility = if (isRemote || hasShell) View.VISIBLE else View.GONE
        rootView.findViewById<Chip>(R.id.chip_filter_frozen)?.visibility = if (isRemote || hasShell) View.VISIBLE else View.GONE
        rootView.findViewById<Chip>(R.id.chip_filter_suspended)?.visibility = if (isRemote || hasShell) View.VISIBLE else View.GONE
        rootView.findViewById<Chip>(R.id.chip_filter_nonet)?.visibility = if (isRemote || hasRoot) View.VISIBLE else View.GONE
    }

    private fun updateChipCounts(
        apps: List<ApplicationInfoWrapper>,
        autoSet: Set<String>,
        burnerSet: Set<String>,
        fwRules: Map<Int, FirewallMode>
    ) {
        val root = view ?: return
        val running = apps.count { it.isRunning }
        val frozen = apps.count { it.isHidden || !it.enabled }
        val suspended = apps.count { it.isSuspended }
        val auto = apps.count { it.packageName in autoSet }
        val burner = apps.count { it.packageName in burnerSet }
        val noNet = apps.count {
            it.isMeteredDataDisabled || (fwRules[it.uid] != null && fwRules[it.uid] != FirewallMode.ALLOW)
        }
        val user = apps.count { !it.isSystem }
        val sys = apps.count { it.isSystem }

        fun setCount(id: Int, strRes: Int, count: Int) {
            root.findViewById<Chip>(id)?.text = if (count > 0) "${getString(strRes)} ($count)" else getString(strRes)
        }
        setCount(R.id.chip_filter_all, R.string.chip_all, apps.size)
        setCount(R.id.chip_filter_running, R.string.chip_running, running)
        setCount(R.id.chip_filter_frozen, R.string.chip_frozen, frozen)
        setCount(R.id.chip_filter_suspended, R.string.chip_suspended, suspended)
        setCount(R.id.chip_filter_autofreeze, R.string.chip_autofreeze, auto)
        setCount(R.id.chip_filter_burner, R.string.chip_burner, burner)
        setCount(R.id.chip_filter_nonet, R.string.chip_nonet, noNet)
        setCount(R.id.chip_filter_user, R.string.chip_user, user)
        setCount(R.id.chip_filter_system, R.string.chip_system, sys)
    }

    fun refresh() {
        if (!::adapter.isInitialized || refreshing) return
        if (adapter.isMultiSelectMode()) {
            swipeRefresh.isRefreshing = false
            return
        }
        val act = activity as? MainActivity ?: return
        var svc = service
        if (svc == null || !svc.asBinder().isBinderAlive) {
            svc = act.getService(isRemote)
            service = svc
            adapter.updateService(svc)
        }
        if (svc == null || !svc.asBinder().isBinderAlive) {
            swipeRefresh.isRefreshing = false
            act.ensureServicesAlive()
            return
        }
        refreshing = true
        swipeRefresh.isRefreshing = true
        refreshHandler.removeCallbacks(refreshTimeout)
        refreshHandler.postDelayed(refreshTimeout, 10_000L)

        try {
            svc.getApps(object : IGetAppsCallback.Stub() {
                override fun callback(apps: MutableList<ApplicationInfoWrapper>) {
                    try {
                        if (isRemote) {
                            crossProfileWidgetProviders.clear()
                            crossProfilePackages.clear()
                            runCatching {
                                svc.crossProfileWidgetProviders?.let { crossProfileWidgetProviders.addAll(it) }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    svc.crossProfilePackages?.let { crossProfilePackages.addAll(it) }
                                }
                            }
                            Utility.deleteMissingApps(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, apps)
                        }

                        val storage = LocalStorageManager.getInstance()
                        val autoKey = if (isRemote) LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE
                        else LocalStorageManager.PREF_AUTO_FREEZE_LIST_MAIN_PROFILE
                        val autoSet = storage.getStringSet(autoKey)
                        val burnerSet = storage.getStringSet(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST)
                        val fwRules = if (PrivilegeManager.hasRootAccess()) RootController.getSavedFirewallRules() else emptyMap()

                        refreshHandler.post {
                            refreshHandler.removeCallbacks(refreshTimeout)
                            refreshing = false
                            loadedOnce = true
                            if (::swipeRefresh.isInitialized) swipeRefresh.isRefreshing = false
                            if (::adapter.isInitialized) {
                                adapter.setMetadata(autoSet, burnerSet, crossProfilePackages, fwRules)
                                adapter.setData(apps)
                                updateChipCounts(apps, autoSet, burnerSet, fwRules)
                            }
                        }
                    } catch (_: Exception) {
                        refreshHandler.post {
                            refreshHandler.removeCallbacks(refreshTimeout)
                            refreshing = false
                            if (::swipeRefresh.isInitialized) swipeRefresh.isRefreshing = false
                        }
                    }
                }
            }, act.showAll)
        } catch (_: Exception) {
            refreshHandler.removeCallbacks(refreshTimeout)
            swipeRefresh.isRefreshing = false
            refreshing = false
            act.ensureServicesAlive()
        }
    }

    private fun openAppInspector(info: ApplicationInfoWrapper) {
        val act = activity as? MainActivity ?: return
        val sheet = AppInspectorBottomSheet().apply {
            app = info
            service = this@AppListFragment.service
            otherService = act.getOtherService(isRemote)
            isRemote = this@AppListFragment.isRemote
            isCrossProfileWidget = info.packageName in crossProfileWidgetProviders
            isCrossProfilePackage = info.packageName in crossProfilePackages
            onActionCompleted = { refresh() }
            onCloneRequested = { target, withData ->
                if (withData) {
                    Thread {
                        val src = if (isRemote) RootController.getWorkUserId() else 0
                        val dst = if (isRemote) 0 else RootController.getWorkUserId()
                        val res = RootController.cloneAppWithData(src, dst, target.packageName)
                        runOnUiThread {
                            Toast.makeText(
                                requireContext(),
                                if (res.ok) "Cloned + Data OK!" else "Failed: ${res.stderr}",
                                Toast.LENGTH_LONG
                            ).show()
                            LocalBroadcastManager.getInstance(requireContext())
                                .sendBroadcast(Intent(BROADCAST_REFRESH))
                        }
                    }.start()
                } else {
                    cloneWithMiuiCheck(target)
                }
            }
            onUninstallRequested = { target -> installOrUninstall(target, false) }
            onShortcutRequested = { target -> loadIconAndAddUnfreezeShortcut(target, null) }
        }
        sheet.show(parentFragmentManager, "app_inspector")
    }

    private fun cloneWithMiuiCheck(target: ApplicationInfoWrapper) {
        if (Utility.isMIUI() && !target.isSystem) {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.miui_cannot_clone)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(R.string.continue_anyway) { _, _ -> installOrUninstall(target, true) }
                .show()
        } else {
            installOrUninstall(target, true)
        }
    }

    private fun createMultiSelectActionMode(): Boolean {
        val hasShell = PrivilegeManager.hasShellAccess()
        val hasRoot = PrivilegeManager.hasRootAccess()
        val modeLabel = PrivilegeManager.state.value.mode.label
        actionMode = (requireActivity() as AppCompatActivity).startSupportActionMode(object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                if (isRemote || hasShell) {
                    menu.add(Menu.NONE, BATCH_FREEZE, 1, R.string.batch_freeze)
                    menu.add(Menu.NONE, BATCH_UNFREEZE, 2, R.string.batch_unfreeze)
                    menu.add(Menu.NONE, BATCH_SUSPEND, 3, R.string.batch_suspend)
                    menu.add(Menu.NONE, BATCH_UNSUSPEND, 4, R.string.batch_unsuspend)
                    menu.add(Menu.NONE, BATCH_TOGGLE_AUTOFREEZE, 5, R.string.batch_toggle_autofreeze)
                }
                if (isRemote) {
                    menu.add(Menu.NONE, BATCH_ADD_GROUP, 6, R.string.batch_save_group)
                    menu.add(Menu.NONE, BATCH_SHORTCUT, 7, R.string.create_unfreeze_shortcut)
                }
                if (hasShell) {
                    menu.add(Menu.NONE, BATCH_FORCE_STOP, 8, getString(R.string.batch_force_stop, modeLabel))
                    menu.add(Menu.NONE, BATCH_CLONE_SILENT, 10, getString(R.string.batch_silent_clone, modeLabel))
                    menu.add(Menu.NONE, BATCH_UNINSTALL_SILENT, 11, getString(R.string.batch_silent_uninstall, modeLabel))
                }
                if (hasRoot) {
                    menu.add(Menu.NONE, BATCH_BLOCK_NET, 9, R.string.batch_block_net)
                }
                return menu.size() > 0
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                mode.setTitle(R.string.batch_operation)
                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val list = adapter.getSelectedItems()
                if (list.isEmpty()) return false
                val pkgs = list.map { it.packageName }
                val userId = if (isRemote) RootController.getWorkUserId() else 0

                when (item.itemId) {
                    BATCH_FREEZE -> {
                        if (isRemote) runCatching { service?.freezePackages(pkgs) }
                        else Thread { pkgs.forEach { RootController.setAppDisabled(0, it, true) }; runOnUiThread { refresh() } }.start()
                        Toast.makeText(requireContext(), "Froze ${pkgs.size} apps", Toast.LENGTH_SHORT).show()
                        mode.finish(); refresh(); return true
                    }
                    BATCH_UNFREEZE -> {
                        if (isRemote) runCatching { service?.unfreezePackages(pkgs) }
                        else Thread { pkgs.forEach { RootController.setAppDisabled(0, it, false) }; runOnUiThread { refresh() } }.start()
                        Toast.makeText(requireContext(), "Unfroze ${pkgs.size} apps", Toast.LENGTH_SHORT).show()
                        mode.finish(); refresh(); return true
                    }
                    BATCH_SUSPEND -> {
                        if (isRemote) runCatching { service?.suspendPackages(pkgs, true) }
                        else Thread { pkgs.forEach { RootController.setAppSuspended(0, it, true) }; runOnUiThread { refresh() } }.start()
                        mode.finish(); refresh(); return true
                    }
                    BATCH_UNSUSPEND -> {
                        if (isRemote) runCatching { service?.suspendPackages(pkgs, false) }
                        else Thread { pkgs.forEach { RootController.setAppSuspended(0, it, false) }; runOnUiThread { refresh() } }.start()
                        mode.finish(); refresh(); return true
                    }
                    BATCH_TOGGLE_AUTOFREEZE -> {
                        val key = if (isRemote) LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE
                        else LocalStorageManager.PREF_AUTO_FREEZE_LIST_MAIN_PROFILE
                        val storage = LocalStorageManager.getInstance()
                        pkgs.forEach { p ->
                            if (storage.stringListContains(key, p)) storage.removeFromStringList(key, p)
                            else storage.appendStringList(key, p)
                        }
                        if (isRemote) SettingsManager.getInstance().syncAutoFreezeListToWork()
                        mode.finish(); refresh(); return true
                    }
                    BATCH_ADD_GROUP -> {
                        val input = EditText(requireContext()).apply { hint = "Group name" }
                        AlertDialog.Builder(requireContext())
                            .setTitle("Save ${pkgs.size} apps as Group")
                            .setView(input)
                            .setPositiveButton("Save") { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    FreezeGroupManager.upsertGroup(name, pkgs)
                                    Toast.makeText(requireContext(), "Saved '$name'", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                        mode.finish(); return true
                    }
                    BATCH_SHORTCUT -> {
                        loadIconAndAddUnfreezeShortcut(list.first(), list)
                        mode.finish(); return true
                    }
                    BATCH_FORCE_STOP -> {
                        Thread {
                            pkgs.forEach { RootController.forceStop(userId, it) }
                            runOnUiThread {
                                Toast.makeText(requireContext(), "Force-stopped ${pkgs.size} apps", Toast.LENGTH_SHORT).show()
                                refresh()
                            }
                        }.start()
                        mode.finish(); return true
                    }
                    BATCH_BLOCK_NET -> {
                        Thread {
                            list.forEach { RootController.setUidFirewallMode(it.uid, it.packageName, FirewallMode.BLOCK_ALL) }
                            runOnUiThread {
                                Toast.makeText(requireContext(), "Blocked network for ${list.size} apps", Toast.LENGTH_SHORT).show()
                                refresh()
                            }
                        }.start()
                        mode.finish(); return true
                    }
                    BATCH_CLONE_SILENT -> {
                        Thread {
                            val dst = if (isRemote) 0 else RootController.getWorkUserId()
                            pkgs.forEach { RootController.installExistingToUser(dst, it) }
                            runOnUiThread {
                                Toast.makeText(requireContext(), "Silent cloned ${pkgs.size} apps", Toast.LENGTH_SHORT).show()
                                LocalBroadcastManager.getInstance(requireContext()).sendBroadcast(Intent(BROADCAST_REFRESH))
                            }
                        }.start()
                        mode.finish(); return true
                    }
                    BATCH_UNINSTALL_SILENT -> {
                        Thread {
                            pkgs.forEach { RootController.silentUninstall(userId, it) }
                            runOnUiThread {
                                Toast.makeText(requireContext(), "Silent uninstalled ${pkgs.size} apps", Toast.LENGTH_SHORT).show()
                                refresh()
                            }
                        }.start()
                        mode.finish(); return true
                    }
                }
                return false
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                actionMode = null
                adapter.cancelMultiSelectMode()
            }
        })
        return actionMode != null
    }

    private fun installOrUninstall(app: ApplicationInfoWrapper, isInstall: Boolean) {
        val storage = LocalStorageManager.getInstance()
        val silentShell = storage.getBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, false) &&
            PrivilegeManager.hasShellAccess()
        if (silentShell && !app.isSystem) {
            Thread {
                val res = if (isInstall) {
                    val dst = if (isRemote) 0 else RootController.getWorkUserId()
                    RootController.installExistingToUser(dst, app.packageName)
                } else {
                    val uid = if (isRemote) RootController.getWorkUserId() else 0
                    RootController.silentUninstall(uid, app.packageName)
                }
                runOnUiThread {
                    Toast.makeText(
                        requireContext(),
                        if (res.ok) "${if (isInstall) "Cloned" else "Uninstalled"} ${app.label}" else res.stderr,
                        Toast.LENGTH_SHORT
                    ).show()
                    LocalBroadcastManager.getInstance(requireContext()).sendBroadcast(Intent(BROADCAST_REFRESH))
                }
            }.start()
            return
        }

        val callback = object : IAppInstallCallback.Stub() {
            override fun callback(result: Int) {
                runOnUiThread { installAppCallback(result, app, isInstall) }
            }
        }
        try {
            if (isInstall) {
                (requireActivity() as MainActivity).getOtherService(isRemote)?.installApp(app, callback)
            } else {
                service?.uninstallApp(app, callback)
            }
        } catch (_: RemoteException) {
        }
    }

    private fun installAppCallback(result: Int, app: ApplicationInfoWrapper, isInstall: Boolean) {
        val ctx = context ?: return
        if (result == Activity.RESULT_OK) {
            val msg = getString(if (isInstall) R.string.clone_success else R.string.uninstall_success, app.label)
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            LocalBroadcastManager.getInstance(ctx).sendBroadcast(Intent(BROADCAST_REFRESH))
        } else if (result == ShelterService.RESULT_CANNOT_INSTALL_SYSTEM_APP) {
            Toast.makeText(
                ctx,
                getString(if (isInstall) R.string.clone_fail_system_app else R.string.uninstall_fail_system_app),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun loadIconAndAddUnfreezeShortcut(
        app: ApplicationInfoWrapper,
        linkedApps: List<ApplicationInfoWrapper>?
    ) {
        try {
            service?.loadIcon(app, object : ILoadIconCallback.Stub() {
                override fun callback(icon: Bitmap?) {
                    if (icon != null) {
                        runOnUiThread { addUnfreezeShortcut(app, linkedApps, icon) }
                    }
                }
            })
        } catch (_: RemoteException) {
        }
    }

    private fun addUnfreezeShortcut(
        app: ApplicationInfoWrapper,
        linkedApps: List<ApplicationInfoWrapper>?,
        icon: Bitmap
    ) {
        val ctx = context ?: return
        var id = "shelter-${app.packageName}"
        val launchIntent = Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH).apply {
            component = ComponentName(ctx, DummyActivity::class.java)
            putExtra("packageName", app.packageName)
            if (linkedApps != null) {
                val joined = linkedApps.joinToString(",") { it.packageName }
                id += joined.hashCode()
                putExtra("linkedPackages", joined)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        Utility.createLauncherShortcut(ctx, launchIntent, Icon.createWithBitmap(icon), id, app.label)
    }

    companion object {
        const val BROADCAST_REFRESH = "net.typeblog.shelter.broadcast.REFRESH"

        private const val BATCH_FREEZE = 20001
        private const val BATCH_UNFREEZE = 20002
        private const val BATCH_SUSPEND = 20003
        private const val BATCH_UNSUSPEND = 20004
        private const val BATCH_TOGGLE_AUTOFREEZE = 20005
        private const val BATCH_ADD_GROUP = 20006
        private const val BATCH_SHORTCUT = 20007
        private const val BATCH_FORCE_STOP = 20008
        private const val BATCH_BLOCK_NET = 20009
        private const val BATCH_CLONE_SILENT = 20010
        private const val BATCH_UNINSTALL_SILENT = 20011

        fun newInstance(service: IShelterService, isRemote: Boolean): AppListFragment =
            AppListFragment().apply {
                arguments = Bundle().apply {
                    putBinder("service", service.asBinder())
                    putBoolean("is_remote", isRemote)
                }
            }
    }
}
