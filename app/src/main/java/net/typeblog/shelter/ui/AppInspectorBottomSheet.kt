package net.typeblog.shelter.ui

import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.ApplicationInfoWrapper
import net.typeblog.shelter.util.FirewallMode
import net.typeblog.shelter.util.FreezeGroupManager
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.SplitApkHelper

/**
 * Full surgical App Inspector Bottom Sheet.
 * Replaces the bare legacy context menu with granular DPM + Root controls.
 */
class AppInspectorBottomSheet : BottomSheetDialogFragment() {

    var app: ApplicationInfoWrapper? = null
    var service: IShelterService? = null
    var otherService: IShelterService? = null
    var isRemote: Boolean = false
    var isCrossProfileWidget: Boolean = false
    var isCrossProfilePackage: Boolean = false
    var onActionCompleted: (() -> Unit)? = null
    var onCloneRequested: ((ApplicationInfoWrapper, Boolean) -> Unit)? = null
    var onUninstallRequested: ((ApplicationInfoWrapper) -> Unit)? = null
    var onShortcutRequested: ((ApplicationInfoWrapper) -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.sheet_app_inspector, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val target = app ?: run { dismiss(); return }
        val ctx = requireContext()
        val storage = LocalStorageManager.getInstance()
        val hasRoot = RootController.isRootAvailable()
        val targetUserId = if (isRemote) RootController.getWorkUserId() else 0

        view.findViewById<TextView>(R.id.inspector_title).text = target.label
        val pkgView = view.findViewById<TextView>(R.id.inspector_package)
        pkgView.text = target.packageName
        pkgView.setOnClickListener {
            ctx.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("pkg", target.packageName))
            Toast.makeText(ctx, "Copied ${target.packageName}", Toast.LENGTH_SHORT).show()
        }

        val statusFlags = mutableListOf<String>()
        statusFlags.add(if (isRemote) "WORK (U$targetUserId)" else "MAIN (U0)")
        statusFlags.add("UID ${target.uid}")
        statusFlags.add("SDK ${target.targetSdk}")
        if (target.versionName.isNotBlank()) statusFlags.add("v${target.versionName}")
        if (target.isRunning) statusFlags.add("RUNNING")
        if (target.isHidden || (!isRemote && !target.enabled)) statusFlags.add("FROZEN")
        if (target.isSuspended) statusFlags.add("SUSPENDED")
        view.findViewById<TextView>(R.id.inspector_meta).text = statusFlags.joinToString("  •  ")

        // Quick action buttons
        val btnLaunch = view.findViewById<MaterialButton>(R.id.btn_inspector_launch)
        val btnFreeze = view.findViewById<MaterialButton>(R.id.btn_inspector_freeze)
        val btnSuspend = view.findViewById<MaterialButton>(R.id.btn_inspector_suspend)
        val btnClone = view.findViewById<MaterialButton>(R.id.btn_inspector_clone)
        val btnForceStop = view.findViewById<MaterialButton>(R.id.btn_inspector_force_stop)
        val btnUninstall = view.findViewById<MaterialButton>(R.id.btn_inspector_uninstall)

        val isFrozen = target.isHidden || (!isRemote && !target.enabled)
        btnFreeze.text = if (isFrozen) "Unfreeze" else "Freeze"
        btnSuspend.text = if (target.isSuspended) "Unsuspend" else "Suspend"
        btnClone.text = if (isRemote) "Clone → Main" else "Clone → Work"

        btnLaunch.setOnClickListener {
            if (isRemote) {
                val i = Intent(DummyActivity.UNFREEZE_AND_LAUNCH).apply {
                    component = ComponentName(ctx, DummyActivity::class.java)
                    putExtra("packageName", target.packageName)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                DummyActivity.registerSameProcessRequest(i)
                startActivity(i)
            } else {
                val launch = ctx.packageManager.getLaunchIntentForPackage(target.packageName)
                if (launch != null) startActivity(launch)
                else Toast.makeText(ctx, "No launcher activity", Toast.LENGTH_SHORT).show()
            }
            dismiss()
        }

        btnFreeze.isEnabled = isRemote || hasRoot
        btnFreeze.setOnClickListener {
            if (isRemote) {
                runCatching {
                    if (isFrozen) service?.unfreezeApp(target) else service?.freezeApp(target)
                }
                Toast.makeText(ctx, if (isFrozen) "Unfrozen" else "Frozen", Toast.LENGTH_SHORT).show()
                onActionCompleted?.invoke()
                dismiss()
            } else if (hasRoot) {
                Thread {
                    val res = RootController.setAppDisabled(0, target.packageName, !isFrozen)
                    activity?.runOnUiThread {
                        Toast.makeText(ctx, if (res.ok) "Updated (Root)" else "Failed: ${res.stderr}", Toast.LENGTH_SHORT).show()
                        onActionCompleted?.invoke()
                        dismiss()
                    }
                }.start()
            }
        }

        btnSuspend.isEnabled = isRemote || hasRoot
        btnSuspend.setOnClickListener {
            if (isRemote) {
                runCatching { service?.suspendApp(target.packageName, !target.isSuspended) }
                Toast.makeText(ctx, if (target.isSuspended) "Unsuspended" else "Suspended", Toast.LENGTH_SHORT).show()
                onActionCompleted?.invoke()
                dismiss()
            } else if (hasRoot) {
                Thread {
                    val res = RootController.setAppSuspended(0, target.packageName, !target.isSuspended)
                    activity?.runOnUiThread {
                        Toast.makeText(ctx, if (res.ok) "Suspended=${!target.isSuspended}" else res.stderr, Toast.LENGTH_SHORT).show()
                        onActionCompleted?.invoke()
                        dismiss()
                    }
                }.start()
            }
        }

        btnClone.setOnClickListener {
            if (hasRoot && !target.isSystem) {
                AlertDialog.Builder(ctx)
                    .setTitle("Clone ${target.label}")
                    .setItems(arrayOf("Clone APK only", "Clone APK + App Data (Root)", "Silent Clone APK (Root)")) { _, which ->
                        when (which) {
                            0 -> onCloneRequested?.invoke(target, false)
                            1 -> onCloneRequested?.invoke(target, true)
                            2 -> {
                                Thread {
                                    val dst = if (isRemote) 0 else RootController.getWorkUserId()
                                    val r = RootController.installExistingToUser(dst, target.packageName)
                                    activity?.runOnUiThread {
                                        Toast.makeText(ctx, if (r.ok) "Silent clone OK" else r.stderr, Toast.LENGTH_SHORT).show()
                                        onActionCompleted?.invoke()
                                    }
                                }.start()
                            }
                        }
                        dismiss()
                    }
                    .show()
            } else {
                onCloneRequested?.invoke(target, false)
                dismiss()
            }
        }

        btnForceStop.isEnabled = hasRoot
        btnForceStop.setOnClickListener {
            Thread {
                val res = RootController.forceStop(targetUserId, target.packageName)
                activity?.runOnUiThread {
                    Toast.makeText(ctx, if (res.ok) "Force stopped" else res.stderr, Toast.LENGTH_SHORT).show()
                    onActionCompleted?.invoke()
                }
            }.start()
        }

        btnUninstall.isEnabled = !target.isSystem || isRemote
        btnUninstall.setOnClickListener {
            onUninstallRequested?.invoke(target)
            dismiss()
        }

        // Granular switches
        val swAutoFreeze = view.findViewById<SwitchMaterial>(R.id.sw_inspector_autofreeze)
        val swBurner = view.findViewById<SwitchMaterial>(R.id.sw_inspector_burner)
        val swUninstallBlock = view.findViewById<SwitchMaterial>(R.id.sw_inspector_uninstall_block)
        val swMeteredBlock = view.findViewById<SwitchMaterial>(R.id.sw_inspector_metered_block)
        val swCrossWidget = view.findViewById<SwitchMaterial>(R.id.sw_inspector_cross_widget)
        val swCrossInteract = view.findViewById<SwitchMaterial>(R.id.sw_inspector_cross_interact)

        val autoFreezeKey = if (isRemote) LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE
        else LocalStorageManager.PREF_AUTO_FREEZE_LIST_MAIN_PROFILE
        swAutoFreeze.isChecked = storage.stringListContains(autoFreezeKey, target.packageName)
        swAutoFreeze.setOnCheckedChangeListener { _, checked ->
            if (checked) storage.appendStringList(autoFreezeKey, target.packageName)
            else storage.removeFromStringList(autoFreezeKey, target.packageName)
            if (isRemote) SettingsManager.getInstance().syncAutoFreezeListToWork()
            onActionCompleted?.invoke()
        }

        swBurner.isEnabled = isRemote
        swBurner.isChecked = storage.stringListContains(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST, target.packageName)
        swBurner.setOnCheckedChangeListener { _, checked ->
            if (checked) storage.appendStringList(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST, target.packageName)
            else storage.removeFromStringList(LocalStorageManager.PREF_EPHEMERAL_BURNER_LIST, target.packageName)
            SettingsManager.getInstance().syncEphemeralListToWork()
            onActionCompleted?.invoke()
        }

        swUninstallBlock.isEnabled = isRemote
        swUninstallBlock.isChecked = target.isUninstallBlocked
        swUninstallBlock.setOnCheckedChangeListener { _, checked ->
            runCatching { service?.setUninstallBlocked(target.packageName, checked) }
            onActionCompleted?.invoke()
        }

        swMeteredBlock.isEnabled = isRemote && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        swMeteredBlock.isChecked = target.isMeteredDataDisabled
        swMeteredBlock.setOnCheckedChangeListener { _, checked ->
            runCatching { service?.setMeteredDataDisabled(target.packageName, checked) }
            onActionCompleted?.invoke()
        }

        swCrossWidget.isEnabled = isRemote
        swCrossWidget.isChecked = isCrossProfileWidget
        swCrossWidget.setOnCheckedChangeListener { _, checked ->
            runCatching { service?.setCrossProfileWidgetProviderEnabled(target.packageName, checked) }
            onActionCompleted?.invoke()
        }

        swCrossInteract.isEnabled = isRemote && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        swCrossInteract.isChecked = isCrossProfilePackage
        swCrossInteract.setOnCheckedChangeListener { _, checked ->
            runCatching {
                val current = service?.crossProfilePackages?.toMutableSet() ?: mutableSetOf()
                if (checked) current.add(target.packageName) else current.remove(target.packageName)
                service?.setCrossProfilePackages(current.toList())
            }
            onActionCompleted?.invoke()
        }

        // Deep inspection tools
        view.findViewById<MaterialButton>(R.id.btn_tool_firewall).apply {
            val rules = RootController.getSavedFirewallRules()
            val cur = rules[target.uid] ?: FirewallMode.ALLOW
            text = "Firewall: ${cur.name}"
            isEnabled = hasRoot
            setOnClickListener { showFirewallDialog(target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_permissions).apply {
            isEnabled = isRemote
            setOnClickListener { showPermissionsMatrixDialog(target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_appops).apply {
            isEnabled = hasRoot
            setOnClickListener { showAppOpsDialog(targetUserId, target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_components).apply {
            isEnabled = hasRoot
            setOnClickListener { showComponentsDialog(targetUserId, target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_managed_cfg).apply {
            isEnabled = isRemote
            setOnClickListener { showManagedConfigDialog(target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_snapshots).apply {
            isEnabled = hasRoot
            setOnClickListener { showSnapshotsDialog(targetUserId, target) }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_add_group).setOnClickListener {
            showAddToGroupDialog(target)
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_export_apk).setOnClickListener {
            Thread {
                val out = SplitApkHelper.exportInstalledApp(target)
                activity?.runOnUiThread {
                    Toast.makeText(
                        ctx,
                        if (out != null) "Exported: ${out.name}" else "Export failed",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_wipe_data).setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle("Clear Data / Cache")
                .setItems(arrayOf("Clear Cache (Root)", "WIPE ALL APP DATA")) { _, which ->
                    if (which == 0 && hasRoot) {
                        Thread {
                            val r = RootController.clearAppCache(targetUserId, target.packageName)
                            activity?.runOnUiThread {
                                Toast.makeText(ctx, if (r.ok) "Cache cleared" else r.stderr, Toast.LENGTH_SHORT).show()
                            }
                        }.start()
                    } else if (which == 1) {
                        if (isRemote) {
                            runCatching { service?.clearAppUserData(target.packageName) }
                            Toast.makeText(ctx, "Data wipe requested via DPM", Toast.LENGTH_SHORT).show()
                        } else if (hasRoot) {
                            Thread {
                                val r = RootController.clearAppData(0, target.packageName)
                                activity?.runOnUiThread {
                                    Toast.makeText(ctx, if (r.ok) "Data wiped" else r.stderr, Toast.LENGTH_SHORT).show()
                                }
                            }.start()
                        }
                    }
                }
                .show()
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_shortcut).apply {
            isEnabled = isRemote
            setOnClickListener {
                onShortcutRequested?.invoke(target)
                dismiss()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_tool_app_info).setOnClickListener {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", target.packageName, null)
            }
            runCatching { startActivity(i) }
        }
    }

    private fun showFirewallDialog(target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        val modes = FirewallMode.values()
        val labels = modes.map { it.name }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Kernel Firewall (UID ${target.uid})")
            .setItems(labels) { _, idx ->
                val chosen = modes[idx]
                Thread {
                    val res = RootController.setUidFirewallMode(target.uid, target.packageName, chosen)
                    activity?.runOnUiThread {
                        Toast.makeText(ctx, if (res.ok) "Firewall -> ${chosen.name}" else res.stderr, Toast.LENGTH_SHORT).show()
                        onActionCompleted?.invoke()
                    }
                }.start()
            }
            .show()
    }

    private fun showPermissionsMatrixDialog(target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        val svc = service ?: return
        val perms = runCatching { svc.getAppRequestedPermissions(target.packageName) }.getOrNull().orEmpty()
            .filter { it.startsWith("android.permission.") }
        if (perms.isEmpty()) {
            Toast.makeText(ctx, "No runtime permissions declared", Toast.LENGTH_SHORT).show()
            return
        }
        val items = perms.map { p ->
            val st = runCatching { svc.getAppPermissionGrantState(target.packageName, p) }
                .getOrDefault(DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
            val tag = when (st) {
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> "[GRANTED]"
                DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED -> "[DENIED]"
                else -> "[DEFAULT]"
            }
            "$tag ${p.removePrefix("android.permission.")}"
        }.toTypedArray()

        AlertDialog.Builder(ctx)
            .setTitle("Runtime Permissions (${target.label})")
            .setItems(items) { _, which ->
                val perm = perms[which]
                AlertDialog.Builder(ctx)
                    .setTitle(perm.removePrefix("android.permission."))
                    .setItems(arrayOf("GRANT", "DENY", "DEFAULT (Prompt)")) { _, stateIdx ->
                        val state = when (stateIdx) {
                            0 -> DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                            1 -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                            else -> DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
                        }
                        val ok = runCatching { svc.setAppPermissionGrantState(target.packageName, perm, state) }.getOrDefault(false)
                        Toast.makeText(ctx, if (ok) "Permission updated" else "Unsupported / non-runtime perm", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
            .show()
    }

    private fun showAppOpsDialog(userId: Int, target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        Toast.makeText(ctx, "Loading AppOps...", Toast.LENGTH_SHORT).show()
        Thread {
            val ops = RootController.getAppOps(userId, target.packageName)
            val keys = ops.keys.toList()
            val labels = keys.map { "$it  [${ops[it]}]" }.toTypedArray()
            activity?.runOnUiThread {
                AlertDialog.Builder(ctx)
                    .setTitle("AppOps & Standby (${target.label})")
                    .setItems(labels) { _, which ->
                        val op = keys[which]
                        AlertDialog.Builder(ctx)
                            .setTitle(op)
                            .setItems(arrayOf("allow", "ignore", "deny", "default")) { _, modeIdx ->
                                val mode = arrayOf("allow", "ignore", "deny", "default")[modeIdx]
                                Thread {
                                    val r = RootController.setAppOp(userId, target.packageName, op, mode)
                                    activity?.runOnUiThread {
                                        Toast.makeText(ctx, if (r.ok) "$op -> $mode" else r.stderr, Toast.LENGTH_SHORT).show()
                                    }
                                }.start()
                            }
                            .show()
                    }
                    .setNeutralButton("Standby Bucket") { _, _ ->
                        val buckets = arrayOf("active", "working_set", "frequent", "rare", "restricted")
                        AlertDialog.Builder(ctx)
                            .setTitle("Set Standby Bucket")
                            .setItems(buckets) { _, bIdx ->
                                Thread {
                                    val r = RootController.setStandbyBucket(userId, target.packageName, buckets[bIdx])
                                    activity?.runOnUiThread {
                                        Toast.makeText(ctx, if (r.ok) "Bucket -> ${buckets[bIdx]}" else r.stderr, Toast.LENGTH_SHORT).show()
                                    }
                                }.start()
                            }
                            .show()
                    }
                    .show()
            }
        }.start()
    }

    private fun showComponentsDialog(userId: Int, target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        Toast.makeText(ctx, "Inspecting components...", Toast.LENGTH_SHORT).show()
        Thread {
            val comps = RootController.listComponents(userId, target.packageName)
            activity?.runOnUiThread {
                if (comps.isEmpty()) {
                    Toast.makeText(ctx, "No components parsed", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = comps.map { c ->
                    val short = c.componentName.removePrefix("${target.packageName}/")
                    "${if (c.enabled) "[ON]" else "[OFF]"} [${c.type.take(3)}] $short"
                }.toTypedArray()
                AlertDialog.Builder(ctx)
                    .setTitle("Components (${comps.size})")
                    .setItems(labels) { _, idx ->
                        val item = comps[idx]
                        Thread {
                            val r = RootController.setComponentEnabled(userId, item.componentName, !item.enabled)
                            activity?.runOnUiThread {
                                Toast.makeText(ctx, if (r.ok) "Toggled ${!item.enabled}" else r.stderr, Toast.LENGTH_SHORT).show()
                            }
                        }.start()
                    }
                    .show()
            }
        }.start()
    }

    private fun showManagedConfigDialog(target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        val svc = service ?: return
        val currentJson = runCatching { svc.getApplicationRestrictionsJson(target.packageName) }.getOrDefault("{}")
        val edit = EditText(ctx).apply {
            setText(currentJson)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
        }
        AlertDialog.Builder(ctx)
            .setTitle("Managed Config JSON")
            .setView(edit)
            .setPositiveButton("Apply") { _, _ ->
                runCatching { svc.setApplicationRestrictionsJson(target.packageName, edit.text.toString()) }
                Toast.makeText(ctx, "Managed config applied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSnapshotsDialog(userId: Int, target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        Thread {
            val snaps = RootController.listSnapshots(target.packageName)
            activity?.runOnUiThread {
                val options = mutableListOf("+ Create New Snapshot Now")
                options.addAll(snaps.map { it.substringAfterLast('/') })
                AlertDialog.Builder(ctx)
                    .setTitle("Snapshots (${target.label})")
                    .setItems(options.toTypedArray()) { _, idx ->
                        if (idx == 0) {
                            Thread {
                                val r = RootController.createSnapshot(userId, target.packageName)
                                activity?.runOnUiThread {
                                    Toast.makeText(ctx, if (r.ok) "Saved: ${r.stdout.substringAfterLast('/')}" else r.stderr, Toast.LENGTH_LONG).show()
                                }
                            }.start()
                        } else {
                            val path = snaps[idx - 1]
                            AlertDialog.Builder(ctx)
                                .setTitle("Restore Snapshot?")
                                .setMessage("This will overwrite current data of ${target.label} with:\n${path.substringAfterLast('/')}")
                                .setPositiveButton("Restore") { _, _ ->
                                    Thread {
                                        val r = RootController.restoreSnapshot(userId, target.packageName, path)
                                        activity?.runOnUiThread {
                                            Toast.makeText(ctx, if (r.ok) "Restored!" else r.stderr, Toast.LENGTH_LONG).show()
                                        }
                                    }.start()
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                    }
                    .show()
            }
        }.start()
    }

    private fun showAddToGroupDialog(target: ApplicationInfoWrapper) {
        val ctx = requireContext()
        val groups = FreezeGroupManager.getGroups()
        val names = (groups.map { "${it.name} (${it.packages.size})" } + "+ New Group...").toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Add to Freeze Group")
            .setItems(names) { _, idx ->
                if (idx < groups.size) {
                    FreezeGroupManager.upsertGroup(groups[idx].name, listOf(target.packageName))
                    Toast.makeText(ctx, "Added to ${groups[idx].name}", Toast.LENGTH_SHORT).show()
                } else {
                    val input = EditText(ctx).apply { hint = "Group name (e.g. Banks)" }
                    val container = LinearLayout(ctx).apply {
                        setPadding(48, 24, 48, 8)
                        addView(input)
                    }
                    AlertDialog.Builder(ctx)
                        .setTitle("New Freeze Group")
                        .setView(container)
                        .setPositiveButton("Create") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                FreezeGroupManager.upsertGroup(name, listOf(target.packageName))
                                Toast.makeText(ctx, "Created '$name'", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }
}
