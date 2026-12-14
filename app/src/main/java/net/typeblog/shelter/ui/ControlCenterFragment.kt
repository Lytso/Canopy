package net.typeblog.shelter.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.DeviceAccessMode
import net.typeblog.shelter.util.FreezeGroupManager
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.PrivilegeSnapshot
import net.typeblog.shelter.util.RootCheckState
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.ShizukuShell
import net.typeblog.shelter.util.Utility
import org.json.JSONObject

class ControlCenterFragment : BaseFragment() {

    private var serviceWork: IShelterService? = null

    private lateinit var panelAccess: View
    private lateinit var panelShield: View
    private lateinit var panelVault: View

    private lateinit var tvAccessPill: TextView
    private lateinit var toggleAccessMode: MaterialButtonToggleGroup
    private lateinit var tvAccessHint: TextView
    private lateinit var cardModeRoot: View
    private lateinit var cardModeShizuku: View
    private lateinit var cardModeAdb: View
    private lateinit var tvRootSuPath: TextView
    private lateinit var swAllowRoot: SwitchMaterial
    private lateinit var tvRootLiveBanner: TextView
    private lateinit var tvRootTestOut: TextView
    private lateinit var tvShizukuSteps: TextView
    private lateinit var btnShizukuOpen: MaterialButton
    private lateinit var btnShizukuGrant: MaterialButton
    private lateinit var btnShizukuTestId: MaterialButton
    private lateinit var tvShizukuTestOut: TextView
    private lateinit var tvAdbDetail: TextView
    private lateinit var tvCapabilitiesMatrix: TextView

    private lateinit var tvStatusBanner: TextView
    private lateinit var tvTelemetryBody: TextView
    private lateinit var btnLiveSockets: MaterialButton
    private lateinit var groupWorkAirplane: View
    private lateinit var swWorkAirplane: SwitchMaterial
    private lateinit var btnWorkProxy: MaterialButton
    private lateinit var btnMultiProfiles: MaterialButton
    private lateinit var tvWorkPowerPill: TextView
    private lateinit var btnWorkProfileToggle: MaterialButton
    private lateinit var tvWorkLockPill: TextView
    private lateinit var btnWorkLockTimeout: MaterialButton
    private lateinit var btnWorkLockNow: MaterialButton

    private val workLockTimeoutsMs = longArrayOf(0L, 15_000L, 30_000L, 60_000L, 120_000L, 300_000L, 900_000L)

    private var updatingModeToggle = false
    private var updatingRootSwitch = false

    private val pickCaCert = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val bytes = requireContext().contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null && bytes.isNotEmpty()) {
                val ok = serviceWork?.installCaCert(bytes) ?: false
                Toast.makeText(
                    requireContext(),
                    if (ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, "CA"),
                    Toast.LENGTH_LONG
                ).show()
                refreshTelemetry()
            }
        } catch (e: Exception) {
            Toast.makeText(requireContext(), getString(R.string.toast_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        serviceWork = arguments?.getBinder("service_work")?.let { IShelterService.Stub.asInterface(it) }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_control_center, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val settings = SettingsManager.getInstance()
        val storage = LocalStorageManager.getInstance()

        panelAccess = view.findViewById(R.id.panel_access)
        panelShield = view.findViewById(R.id.panel_shield)
        panelVault = view.findViewById(R.id.panel_vault)

        view.findViewById<MaterialButtonToggleGroup>(R.id.toggle_control_section)
            .addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                panelAccess.visibility = if (checkedId == R.id.seg_tab_access) View.VISIBLE else View.GONE
                panelShield.visibility = if (checkedId == R.id.seg_tab_shield) View.VISIBLE else View.GONE
                panelVault.visibility = if (checkedId == R.id.seg_tab_vault) View.VISIBLE else View.GONE
                if (checkedId == R.id.seg_tab_shield) refreshTelemetry()
            }

        tvAccessPill = view.findViewById(R.id.tv_access_status_pill)
        toggleAccessMode = view.findViewById(R.id.toggle_access_mode)
        tvAccessHint = view.findViewById(R.id.tv_access_mode_hint)
        cardModeRoot = view.findViewById(R.id.card_mode_root)
        cardModeShizuku = view.findViewById(R.id.card_mode_shizuku)
        cardModeAdb = view.findViewById(R.id.card_mode_adb)
        tvRootSuPath = view.findViewById(R.id.tv_root_su_path)
        swAllowRoot = view.findViewById(R.id.sw_allow_root)
        tvRootLiveBanner = view.findViewById(R.id.tv_root_live_banner)
        tvRootTestOut = view.findViewById(R.id.tv_root_test_out)
        tvShizukuSteps = view.findViewById(R.id.tv_shizuku_steps)
        btnShizukuOpen = view.findViewById(R.id.btn_shizuku_open)
        btnShizukuGrant = view.findViewById(R.id.btn_shizuku_grant)
        btnShizukuTestId = view.findViewById(R.id.btn_shizuku_test_id)
        tvShizukuTestOut = view.findViewById(R.id.tv_shizuku_test_out)
        tvAdbDetail = view.findViewById(R.id.tv_adb_detail)
        tvCapabilitiesMatrix = view.findViewById(R.id.tv_capabilities_matrix)

        toggleAccessMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || updatingModeToggle) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.btn_mode_dpm -> DeviceAccessMode.STANDARD
                R.id.btn_mode_adb -> DeviceAccessMode.ADB
                R.id.btn_mode_shizuku -> DeviceAccessMode.SHIZUKU
                R.id.btn_mode_root -> DeviceAccessMode.ROOT
                else -> DeviceAccessMode.STANDARD
            }
            PrivilegeManager.setMode(mode)
            renderAccessUi()
            if (mode == DeviceAccessMode.ROOT && PrivilegeManager.state.value.rootCheck == RootCheckState.UNKNOWN) {
                runRecheckAsync()
            } else if (mode == DeviceAccessMode.ADB || mode == DeviceAccessMode.SHIZUKU) {
                runRecheckAsync()
            }
        }

        swAllowRoot.setOnCheckedChangeListener { _, checked ->
            if (updatingRootSwitch) return@setOnCheckedChangeListener
            PrivilegeManager.setRootEnabled(checked)
            renderAccessUi()
            Toast.makeText(
                ctx,
                if (checked) R.string.toast_root_enabled else R.string.toast_root_locked,
                Toast.LENGTH_SHORT
            ).show()
        }
        view.findViewById<MaterialButton>(R.id.btn_root_recheck).setOnClickListener { runRecheckAsync() }
        view.findViewById<MaterialButton>(R.id.btn_root_test_id).setOnClickListener { runTestId(tvRootTestOut) }

        btnShizukuOpen.setOnClickListener {
            ShizukuShell.openShizuku(ctx)
        }
        btnShizukuGrant.setOnClickListener {
            val asked = ShizukuShell.requestPermission()
            if (!asked) {
                Toast.makeText(ctx, ShizukuShell.notReadyMessage() ?: getString(R.string.access_badge_setup_needed), Toast.LENGTH_LONG).show()
            }
            view.postDelayed({ renderAccessUi() }, 1000)
        }
        view.findViewById<MaterialButton>(R.id.btn_shizuku_recheck).setOnClickListener { runRecheckAsync() }
        btnShizukuTestId.setOnClickListener { runTestId(tvShizukuTestOut) }

        view.findViewById<MaterialButton>(R.id.btn_adb_copy).setOnClickListener {
            val pkg = ctx.packageName
            val cmd = "adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS && " +
                "adb shell pm grant $pkg android.permission.MODIFY_QUIET_MODE && " +
                "adb shell appops set $pkg GET_USAGE_STATS allow"
            ctx.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("adb_grant", cmd))
            Toast.makeText(ctx, R.string.toast_cmd_copied, Toast.LENGTH_SHORT).show()
        }
        view.findViewById<MaterialButton>(R.id.btn_adb_dev_opts).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        }
        view.findViewById<MaterialButton>(R.id.btn_adb_recheck).setOnClickListener { runRecheckAsync() }

        tvStatusBanner = view.findViewById(R.id.tv_control_status_banner)
        tvTelemetryBody = view.findViewById(R.id.tv_control_telemetry)
        btnLiveSockets = view.findViewById(R.id.btn_live_sockets)
        groupWorkAirplane = view.findViewById(R.id.group_work_airplane)
        swWorkAirplane = view.findViewById(R.id.sw_work_airplane)
        btnWorkProxy = view.findViewById(R.id.btn_work_proxy)
        btnMultiProfiles = view.findViewById(R.id.btn_multi_profiles)
        tvWorkPowerPill = view.findViewById(R.id.tv_work_power_pill)
        btnWorkProfileToggle = view.findViewById(R.id.btn_work_profile_toggle)
        tvWorkLockPill = view.findViewById(R.id.tv_work_lock_pill)
        btnWorkLockTimeout = view.findViewById(R.id.btn_work_lock_timeout)
        btnWorkLockNow = view.findViewById(R.id.btn_work_lock_now)

        view.findViewById<MaterialButton>(R.id.btn_refresh_telemetry).setOnClickListener { refreshTelemetry() }

        bindPolicySwitch(view, R.id.sw_hw_camera, LocalStorageManager.PREF_DISABLE_CAMERA, settings)
        bindPolicySwitch(view, R.id.sw_hw_screenshot, LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE, settings)
        bindPolicySwitch(view, R.id.sw_hw_mute, LocalStorageManager.PREF_MUTE_PROFILE_AUDIO, settings)
        bindPolicySwitch(view, R.id.sw_hw_location, LocalStorageManager.PREF_DISABLE_LOCATION, settings)
        bindPolicySwitch(view, R.id.sw_hw_clipboard_fw, LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE, settings)

        swWorkAirplane.isChecked = storage.getBoolean(LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
        swWorkAirplane.setOnCheckedChangeListener { _, checked ->
            Thread {
                val r = RootController.setWorkProfileAirplaneMode(checked)
                runOnUiThread {
                    Toast.makeText(ctx, if (r.ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, r.stderr), Toast.LENGTH_SHORT).show()
                }
            }.start()
        }

        view.findViewById<MaterialButton>(R.id.btn_clipboard_bridge).setOnClickListener {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (text.isNullOrEmpty()) {
                Toast.makeText(ctx, R.string.toast_clipboard_empty, Toast.LENGTH_SHORT).show()
            } else {
                runCatching { serviceWork?.deliverClipboardOnce(text, 30) }
                Toast.makeText(ctx, R.string.toast_clipboard_sent, Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_vpn_lockdown).setOnClickListener { showVpnLockdownDialog() }
        view.findViewById<MaterialButton>(R.id.btn_ca_certs).setOnClickListener { showCaCertManagerDialog() }
        btnWorkProxy.setOnClickListener { showWorkProxyDialog() }
        view.findViewById<MaterialButton>(R.id.btn_freeze_groups).setOnClickListener { showFreezeGroupsDialog() }
        btnLiveSockets.setOnClickListener { showLiveTelemetryDialog() }
        btnMultiProfiles.setOnClickListener { showMultiProfileDialog() }

        btnWorkProfileToggle.setOnClickListener {
            val currentlyPaused = Utility.isWorkProfileQuietMode(ctx)
            val targetPause = !currentlyPaused
            val hasPerm = ctx.checkSelfPermission("android.permission.MODIFY_QUIET_MODE") ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (hasPerm || PrivilegeManager.hasShellAccess()) {
                btnWorkProfileToggle.isEnabled = false
                Thread {
                    val res = RootController.setWorkProfilePaused(ctx, targetPause)
                    runOnUiThread {
                        btnWorkProfileToggle.isEnabled = true
                        if (res.ok) {
                            Toast.makeText(
                                ctx,
                                if (targetPause) R.string.toast_work_paused else R.string.toast_work_resumed,
                                Toast.LENGTH_LONG
                            ).show()
                            updateWorkPowerUi()
                            if (targetPause) activity?.finish()
                        } else {
                            Toast.makeText(ctx, getString(R.string.toast_failed, res.stderr.ifBlank { res.stdout }), Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            } else {
                Utility.openWorkProfileSettings(ctx)
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_work_profile_android_settings).setOnClickListener {
            Utility.openWorkProfileSettings(ctx)
        }

        view.findViewById<MaterialButton>(R.id.btn_work_challenge_setup).setOnClickListener {
            runCatching { serviceWork?.openWorkPasswordSetup() }
                .onFailure { Toast.makeText(ctx, getString(R.string.toast_failed, it.message ?: ""), Toast.LENGTH_SHORT).show() }
        }

        btnWorkLockTimeout.setOnClickListener {
            val labels = workLockTimeoutsMs.map { formatWorkTimeout(it) }.toTypedArray()
            AlertDialog.Builder(ctx)
                .setTitle(R.string.btn_work_lock_timeout)
                .setItems(labels) { _, idx ->
                    runCatching { serviceWork?.setMaximumTimeToLock(workLockTimeoutsMs[idx]) }
                    updateWorkLockUi()
                    Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        btnWorkLockNow.setOnClickListener {
            val ok = runCatching { serviceWork?.lockWorkProfileNow() == true }.getOrDefault(false)
            Toast.makeText(
                ctx,
                if (ok) getString(R.string.toast_work_locked) else getString(R.string.toast_work_lock_needs_separate),
                Toast.LENGTH_LONG
            ).show()
        }

        view.findViewById<MaterialButton>(R.id.btn_freeze_all_work).setOnClickListener {
            Thread {
                val count = runCatching { serviceWork?.freezeAllWorkApps() ?: 0 }.getOrDefault(0)
                runOnUiThread {
                    Toast.makeText(ctx, getString(R.string.toast_froze_work_apps, count), Toast.LENGTH_LONG).show()
                    androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(ctx)
                        .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                    refreshTelemetry()
                }
            }.start()
        }

        view.findViewById<MaterialButton>(R.id.btn_unfreeze_all_work).setOnClickListener {
            Thread {
                val count = runCatching { serviceWork?.unfreezeAllWorkApps() ?: 0 }.getOrDefault(0)
                runOnUiThread {
                    Toast.makeText(ctx, getString(R.string.toast_unfroze_work_apps, count), Toast.LENGTH_LONG).show()
                    androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(ctx)
                        .sendBroadcast(Intent(AppListFragment.BROADCAST_REFRESH))
                    refreshTelemetry()
                }
            }.start()
        }

        updateWorkPowerUi()
        updateWorkLockUi()
        renderAccessUi()
        refreshTelemetry()
    }

    private fun formatWorkTimeout(ms: Long): String = when {
        ms <= 0L -> getString(R.string.work_lock_timeout_default)
        ms < 60_000L -> "${ms / 1000L}s"
        else -> "${ms / 60_000L} min"
    }

    private fun updateWorkLockUi() {
        val ctx = context ?: return
        if (!::tvWorkLockPill.isInitialized) return
        val unified = runCatching { serviceWork?.isUsingUnifiedPassword() ?: true }.getOrDefault(true)
        val timeoutMs = runCatching { serviceWork?.maximumTimeToLock ?: 0L }.getOrDefault(0L)
        if (!unified) {
            tvWorkLockPill.setText(R.string.work_lock_separate)
            tvWorkLockPill.setBackgroundResource(R.drawable.bg_pill_green)
            tvWorkLockPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorSuccess))
            btnWorkLockNow.visibility = View.VISIBLE
        } else {
            tvWorkLockPill.setText(R.string.work_lock_unified)
            tvWorkLockPill.setBackgroundResource(R.drawable.bg_pill_amber)
            tvWorkLockPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorWarning))
            btnWorkLockNow.visibility = View.GONE
        }
        btnWorkLockTimeout.text = "${getString(R.string.btn_work_lock_timeout)}: ${formatWorkTimeout(timeoutMs)}"
    }

    private fun updateWorkPowerUi() {
        val ctx = context ?: return
        if (!::tvWorkPowerPill.isInitialized) return
        val paused = Utility.isWorkProfileQuietMode(ctx)
        if (paused) {
            tvWorkPowerPill.setText(R.string.work_power_off)
            tvWorkPowerPill.setBackgroundResource(R.drawable.bg_pill_amber)
            tvWorkPowerPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorWarning))
            btnWorkProfileToggle.setText(R.string.btn_work_profile_resume)
        } else {
            tvWorkPowerPill.setText(R.string.work_power_on)
            tvWorkPowerPill.setBackgroundResource(R.drawable.bg_pill_green)
            tvWorkPowerPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorSuccess))
            btnWorkProfileToggle.setText(R.string.btn_work_profile_pause)
        }
    }

    override fun onResume() {
        super.onResume()
        PrivilegeManager.refreshShizukuQuick()
        updateWorkPowerUi()
        updateWorkLockUi()
        view?.postDelayed({ if (isAdded) updateWorkLockUi() }, 400L)
        renderAccessUi()
        refreshTelemetry()
    }

    private fun runRecheckAsync() {
        Thread {
            PrivilegeManager.recheckCurrentMode()
            runOnUiThread {
                renderAccessUi()
                refreshTelemetry()
            }
        }.start()
    }

    private fun runTestId(outputView: TextView) {
        outputView.visibility = View.VISIBLE
        outputView.text = "$ id\n..."
        Thread {
            val res = PrivilegeManager.testIdentity()
            runOnUiThread {
                outputView.text = if (res.ok) "$ id\n${res.stdout}"
                else "$ id\n[ERR ${res.exitCode}] ${res.stderr}"
                renderAccessUi()
            }
        }.start()
    }

    private fun localizedBadge(snap: PrivilegeSnapshot): String = when (snap.mode) {
        DeviceAccessMode.STANDARD -> getString(R.string.access_badge_dpm)
        DeviceAccessMode.ADB -> if (snap.adbReady) getString(R.string.access_badge_connected) else getString(R.string.access_badge_setup_needed)
        DeviceAccessMode.SHIZUKU -> when {
            snap.shizukuStatus.ready -> if (snap.shizukuStatus.isRootUid) getString(R.string.access_badge_ready_root) else getString(R.string.access_badge_ready_shell)
            snap.shizukuStatus.running -> getString(R.string.access_badge_grant_needed)
            else -> getString(R.string.access_badge_setup_needed)
        }
        DeviceAccessMode.ROOT -> when {
            snap.rootCheck == RootCheckState.GRANTED && snap.rootEnabled -> getString(R.string.access_badge_active)
            snap.rootCheck == RootCheckState.GRANTED -> getString(R.string.access_badge_locked_out)
            snap.rootCheck == RootCheckState.CHECKING -> getString(R.string.access_badge_checking)
            else -> getString(R.string.access_badge_not_granted)
        }
    }

    private fun renderAccessUi() {
        if (!::tvAccessPill.isInitialized) return
        val ctx = context ?: return
        PrivilegeManager.refreshShizukuQuick()
        val snap = PrivilegeManager.state.value

        updatingModeToggle = true
        val targetBtnId = when (snap.mode) {
            DeviceAccessMode.STANDARD -> R.id.btn_mode_dpm
            DeviceAccessMode.ADB -> R.id.btn_mode_adb
            DeviceAccessMode.SHIZUKU -> R.id.btn_mode_shizuku
            DeviceAccessMode.ROOT -> R.id.btn_mode_root
        }
        if (toggleAccessMode.checkedButtonId != targetBtnId) toggleAccessMode.check(targetBtnId)
        updatingModeToggle = false

        tvAccessPill.text = localizedBadge(snap)
        when {
            snap.isModeHealthy -> {
                tvAccessPill.setBackgroundResource(R.drawable.bg_pill_green)
                tvAccessPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorSuccess))
            }
            snap.mode == DeviceAccessMode.ROOT && snap.rootCheck == RootCheckState.DENIED -> {
                tvAccessPill.setBackgroundResource(R.drawable.bg_pill_red)
                tvAccessPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorDanger))
            }
            else -> {
                tvAccessPill.setBackgroundResource(R.drawable.bg_pill_amber)
                tvAccessPill.setTextColor(ContextCompat.getColor(ctx, R.color.colorWarning))
            }
        }

        tvAccessHint.setText(
            when (snap.mode) {
                DeviceAccessMode.STANDARD -> R.string.access_hint_dpm
                DeviceAccessMode.ADB -> R.string.access_hint_adb
                DeviceAccessMode.SHIZUKU -> R.string.access_hint_shizuku
                DeviceAccessMode.ROOT -> R.string.access_hint_root
            }
        )

        cardModeRoot.visibility = if (snap.mode == DeviceAccessMode.ROOT) View.VISIBLE else View.GONE
        cardModeShizuku.visibility = if (snap.mode == DeviceAccessMode.SHIZUKU) View.VISIBLE else View.GONE
        cardModeAdb.visibility = if (snap.mode == DeviceAccessMode.ADB) View.VISIBLE else View.GONE

        updatingRootSwitch = true
        swAllowRoot.isChecked = snap.rootEnabled
        updatingRootSwitch = false

        tvRootSuPath.text = when (snap.rootCheck) {
            RootCheckState.GRANTED -> getString(R.string.root_verified_path, snap.suPath.ifBlank { "su" })
            RootCheckState.CHECKING -> getString(R.string.root_checking)
            RootCheckState.DENIED -> snap.rootMessage
            RootCheckState.NO_SU -> getString(R.string.root_not_found)
            RootCheckState.UNKNOWN -> getString(R.string.root_tap_recheck)
        }
        when {
            snap.hasRootAccess -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_green)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorSuccess))
                tvRootLiveBanner.setText(R.string.root_banner_active)
            }
            snap.rootCheck == RootCheckState.GRANTED && !snap.rootEnabled -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_amber)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorWarning))
                tvRootLiveBanner.setText(R.string.root_banner_locked)
            }
            else -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_red)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorDanger))
                tvRootLiveBanner.setText(R.string.root_banner_inactive)
            }
        }

        val sh = snap.shizukuStatus
        val step1Text = when {
            sh.isSui || (sh.running && !sh.shizukuAppInstalled) ->
                getString(R.string.shizuku_step_1_provider_ok, sh.providerLabel)
            sh.installed -> getString(R.string.shizuku_step_1_provider_ok, sh.providerLabel)
            else -> getString(R.string.shizuku_step_1_todo)
        }
        tvShizukuSteps.text = buildString {
            append(step1Text).append("\n")
            append(
                if (sh.running) getString(R.string.shizuku_step_2_ok, sh.version, sh.userLabel)
                else getString(R.string.shizuku_step_2_todo)
            ).append("\n")
            append(getString(if (sh.granted) R.string.shizuku_step_3_ok else R.string.shizuku_step_3_todo))
            if (sh.denied) append("\n").append(getString(R.string.shizuku_denied_note))
        }
        btnShizukuOpen.text = if (sh.folkPatchInstalled && (sh.isSui || !sh.shizukuAppInstalled)) {
            getString(R.string.btn_open_provider, "FolkPatch")
        } else {
            getString(R.string.btn_open_shizuku)
        }
        btnShizukuGrant.visibility = if (sh.granted) View.GONE else View.VISIBLE
        btnShizukuGrant.isEnabled = sh.running && !sh.tooOld
        btnShizukuTestId.visibility = if (sh.ready) View.VISIBLE else View.GONE

        tvAdbDetail.text = snap.adbDetail.ifBlank { getString(R.string.adb_default_detail) }

        val hasShell = snap.hasShellAccess
        val hasRoot = snap.hasRootAccess
        tvCapabilitiesMatrix.text = buildString {
            append(getString(R.string.cap_dpm_ok)).append("\n")
            append(
                if (hasShell) getString(R.string.cap_shell_ok, snap.mode.label)
                else getString(R.string.cap_shell_locked)
            ).append("\n")
            append(getString(if (hasRoot) R.string.cap_root_ok else R.string.cap_root_locked))
        }

        btnLiveSockets.visibility = if (hasShell || hasRoot) View.VISIBLE else View.GONE
        btnLiveSockets.setText(if (hasRoot) R.string.btn_live_sockets else R.string.btn_live_procs)
        groupWorkAirplane.visibility = if (hasRoot) View.VISIBLE else View.GONE
        btnWorkProxy.visibility = if (hasShell) View.VISIBLE else View.GONE
        btnMultiProfiles.visibility = if (hasShell) View.VISIBLE else View.GONE
    }

    private fun bindPolicySwitch(view: View, id: Int, prefKey: String, settings: SettingsManager) {
        val sw = view.findViewById<SwitchMaterial>(id)
        var reverting = false
        sw.isChecked = settings.getBooleanPolicy(prefKey, false)
        sw.setOnCheckedChangeListener { btn, checked ->
            if (reverting) return@setOnCheckedChangeListener
            val svcWork = (activity as? MainActivity)?.getService(true)
            val ok = settings.syncBooleanPolicyViaService(svcWork, prefKey, checked)
            if (!ok) {
                reverting = true
                btn.isChecked = !checked
                reverting = false
                Toast.makeText(
                    requireContext(),
                    getString(R.string.toast_failed, "Android DPM"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun refreshTelemetry() {
        Thread {
            val snap = PrivilegeManager.state.value
            val hasShell = snap.hasShellAccess
            val hasRoot = snap.hasRootAccess
            val workUid = if (hasShell) RootController.getWorkUserId() else 10
            val serviceMain = (activity as? MainActivity)?.getService(false)
            val workJson = runCatching { serviceWork?.profileTelemetryJson }.getOrNull()
            val mainJson = runCatching { serviceMain?.profileTelemetryJson }.getOrNull()
            val procs = if (hasShell) RootController.getRunningProcessesForUser(workUid) else emptyList()
            val sockets = if (hasRoot) RootController.getActiveSocketsForUser(workUid) else emptyList()

            val sb = StringBuilder()
            if (workJson != null) {
                runCatching {
                    val j = JSONObject(workJson)
                    sb.append("[${getString(R.string.fragment_profile_work)} U$workUid]  ")
                        .append(j.optInt("userApps")).append(" apps\n")
                    sb.append("  ${getString(R.string.chip_frozen)}: ").append(j.optInt("hiddenCount"))
                        .append("  •  ${getString(R.string.chip_suspended)}: ").append(j.optInt("suspendedCount")).append("\n")
                    val vpn = j.optString("vpnPackage", "").ifBlank { "—" }
                    sb.append("  VPN: ").append(vpn)
                        .append(if (j.optBoolean("vpnLockdown")) " [LOCKDOWN]" else "")
                        .append("  •  CA: ").append(j.optInt("caCertCount")).append("\n")
                }
            }
            if (mainJson != null) {
                runCatching {
                    val j = JSONObject(mainJson)
                    sb.append("[${getString(R.string.fragment_profile_main)} U0]  ")
                        .append(j.optInt("userApps")).append(" apps\n")
                    sb.append("  ${getString(R.string.chip_frozen)}: ").append(j.optInt("hiddenCount"))
                        .append("  •  ${getString(R.string.chip_suspended)}: ").append(j.optInt("suspendedCount")).append("\n")
                }
            }
            if (hasShell) {
                val ramMb = procs.sumOf { it.rssKb } / 1024L
                sb.append("U$workUid: ${procs.size} procs (~${ramMb} MB RAM)")
                if (hasRoot) {
                    sb.append("\nSockets: ${sockets.size} (${sockets.count { it.proto.startsWith("TCP") }} TCP / ${sockets.count { it.proto.startsWith("UDP") }} UDP)")
                }
            }

            runOnUiThread {
                if (::tvStatusBanner.isInitialized) {
                    tvStatusBanner.text = "${getString(R.string.telemetry_title)}  •  ${snap.mode.label.uppercase()} (${localizedBadge(snap)})"
                    tvTelemetryBody.text = sb.toString().trim()
                }
            }
        }.start()
    }

    private fun showVpnLockdownDialog() {
        val ctx = requireContext()
        val currentVpn = runCatching { serviceWork?.alwaysOnVpnPackage }.getOrNull() ?: ""
        val currentLockdown = runCatching { serviceWork?.isAlwaysOnVpnLockdown == true }.getOrDefault(false)

        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val pkgInput = EditText(ctx).apply {
            hint = "com.wireguard.android"
            setText(currentVpn)
        }
        val allowInput = EditText(ctx).apply { hint = "Allowlist (pkg1, pkg2)" }
        val lockdownSw = SwitchMaterial(ctx).apply {
            text = "Kill-Switch Lockdown"
            isChecked = currentLockdown
        }
        layout.addView(pkgInput)
        layout.addView(allowInput)
        layout.addView(lockdownSw)

        AlertDialog.Builder(ctx)
            .setTitle(R.string.btn_vpn_lockdown)
            .setView(layout)
            .setPositiveButton(R.string.dialog_apply) { _, _ ->
                val pkg = pkgInput.text.toString().trim()
                val allow = allowInput.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val ok = runCatching {
                    serviceWork?.setAlwaysOnVpn(pkg.ifBlank { null }, lockdownSw.isChecked, allow) == true
                }.getOrDefault(false)
                Toast.makeText(ctx, if (ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, "VPN"), Toast.LENGTH_LONG).show()
                refreshTelemetry()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCaCertManagerDialog() {
        val ctx = requireContext()
        val certs = runCatching { serviceWork?.installedCaCertSummaries }.getOrNull().orEmpty()
        val items = (listOf("+ .crt / .pem / .der") + certs).toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("${getString(R.string.btn_ca_certs)} (${certs.size})")
            .setItems(items) { _, idx ->
                if (idx == 0) {
                    pickCaCert.launch(arrayOf("*/*"))
                } else {
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.dialog_remove)
                        .setMessage(certs[idx - 1])
                        .setPositiveButton(R.string.dialog_remove) { _, _ ->
                            val ok = runCatching { serviceWork?.uninstallCaCertByIndex(idx - 1) == true }.getOrDefault(false)
                            Toast.makeText(ctx, if (ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, "CA"), Toast.LENGTH_SHORT).show()
                            refreshTelemetry()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    private fun showWorkProxyDialog() {
        val ctx = requireContext()
        val current = LocalStorageManager.getInstance().getString(LocalStorageManager.PREF_WORK_HTTP_PROXY, "") ?: ""
        val input = EditText(ctx).apply {
            hint = "127.0.0.1:8080"
            setText(current)
        }
        val box = LinearLayout(ctx).apply {
            setPadding(48, 24, 48, 8)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.btn_work_proxy)
            .setView(box)
            .setPositiveButton(R.string.dialog_apply) { _, _ ->
                Thread {
                    val uid = RootController.getWorkUserId()
                    val res = RootController.setWorkProfileProxy(uid, input.text.toString())
                    runOnUiThread {
                        Toast.makeText(ctx, if (res.ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, res.stderr), Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFreezeGroupsDialog() {
        val ctx = requireContext()
        val groups = FreezeGroupManager.getGroups()
        if (groups.isEmpty()) {
            Toast.makeText(ctx, R.string.vault_groups_hint, Toast.LENGTH_LONG).show()
            return
        }
        val names = groups.map { "${it.name} (${it.packages.size})" }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle(R.string.btn_manage_groups)
            .setItems(names) { _, idx ->
                val grp = groups[idx]
                AlertDialog.Builder(ctx)
                    .setTitle(grp.name)
                    .setItems(
                        arrayOf(
                            getString(R.string.batch_freeze),
                            getString(R.string.batch_unfreeze),
                            getString(R.string.batch_suspend),
                            getString(R.string.insp_btn_shortcut),
                            getString(R.string.dialog_remove)
                        )
                    ) { _, act ->
                        when (act) {
                            0 -> { runCatching { serviceWork?.freezePackages(grp.packages) }; Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show() }
                            1 -> { runCatching { serviceWork?.unfreezePackages(grp.packages) }; Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show() }
                            2 -> { runCatching { serviceWork?.suspendPackages(grp.packages, true) }; Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show() }
                            3 -> {
                                if (grp.packages.isNotEmpty()) {
                                    val i = Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH).apply {
                                        component = ComponentName(ctx, DummyActivity::class.java)
                                        putExtra("packageName", grp.packages.first())
                                        if (grp.packages.size > 1) putExtra("linkedPackages", grp.packages.drop(1).joinToString(","))
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    Utility.createLauncherShortcut(ctx, i, Icon.createWithResource(ctx, R.mipmap.ic_launcher_canopy), "canopy-grp-${grp.id}", grp.name)
                                }
                            }
                            4 -> { FreezeGroupManager.deleteGroup(grp.id); Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show() }
                        }
                    }
                    .show()
            }
            .show()
    }

    private fun showLiveTelemetryDialog() {
        val ctx = requireContext()
        val hasRoot = PrivilegeManager.hasRootAccess()
        Thread {
            val uid = RootController.getWorkUserId()
            val procs = RootController.getRunningProcessesForUser(uid)
            val socks = if (hasRoot) RootController.getActiveSocketsForUser(uid) else emptyList()
            val text = buildString {
                if (hasRoot) {
                    append("=== SOCKETS (U$uid) [${socks.size}] ===\n")
                    if (socks.isEmpty()) append("—\n")
                    socks.take(40).forEach { s ->
                        append("${s.proto} [UID ${s.uid}] ${s.localAddr} -> ${s.remoteAddr} (${s.state})\n")
                    }
                    append("\n")
                }
                append("=== PROCESSES (U$uid) [${procs.size}] ===\n")
                procs.take(35).forEach { p ->
                    append("PID ${p.pid}  ${p.rssKb / 1024}MB  ${p.name}\n")
                }
            }
            runOnUiThread {
                AlertDialog.Builder(ctx)
                    .setTitle(if (hasRoot) R.string.btn_live_sockets else R.string.btn_live_procs)
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }.start()
    }

    private fun showMultiProfileDialog() {
        val ctx = requireContext()
        Thread {
            val users = RootController.listUsers()
            val cloneType = RootController.detectCloneProfileUserType()
            val hasManaged = RootController.hasManagedWorkProfile(users)
            runOnUiThread {
                val items = (listOf("+ ${getString(R.string.dialog_create)}") + users.map {
                    "User ${it.userId}: ${it.name} [${if (it.running) "ON" else "OFF"}]"
                }).toTypedArray()
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.btn_multi_profiles)
                    .setItems(items) { _, idx ->
                        if (idx == 0) {
                            showCreateSandboxDialog(cloneType, hasManaged)
                        } else {
                            val u = users[idx - 1]
                            if (u.userId == 0) return@setItems
                            AlertDialog.Builder(ctx)
                                .setTitle("User ${u.userId}: ${u.name}")
                                .setItems(
                                    arrayOf(
                                        getString(R.string.mp_action_start),
                                        getString(R.string.mp_action_stop),
                                        getString(R.string.mp_action_switch),
                                        getString(R.string.dialog_remove)
                                    )
                                ) { _, act ->
                                    Thread {
                                        val r = when (act) {
                                            0 -> RootController.startUser(u.userId)
                                            1 -> RootController.stopUser(u.userId)
                                            2 -> RootController.switchUser(u.userId)
                                            else -> RootController.removeUser(u.userId)
                                        }
                                        runOnUiThread {
                                            Toast.makeText(
                                                ctx,
                                                if (r.ok) getString(R.string.toast_updated) else r.stderr.ifBlank { r.stdout },
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }.start()
                                }
                                .show()
                        }
                    }
                    .show()
            }
        }.start()
    }

    private fun showCreateSandboxDialog(cloneType: String?, hasManaged: Boolean) {
        val ctx = requireContext()
        val options = mutableListOf<Pair<String, String>>()
        if (cloneType != null) {
            options.add("CLONE" to getString(R.string.mp_type_clone))
        }
        options.add("SECONDARY" to getString(R.string.mp_type_secondary))
        options.add("GUEST" to getString(R.string.mp_type_guest))
        if (!hasManaged) {
            options.add("MANAGED" to getString(R.string.mp_type_managed))
        }

        val labels = options.map { it.second }.toTypedArray()
        val builder = AlertDialog.Builder(ctx)
            .setTitle(R.string.mp_choose_type_title)
            .setItems(labels) { _, which ->
                val kind = options[which].first
                val input = EditText(ctx).apply { hint = "Sandbox" }
                val box = LinearLayout(ctx).apply {
                    setPadding(48, 24, 48, 8)
                    addView(input)
                }
                AlertDialog.Builder(ctx)
                    .setTitle(options[which].second)
                    .setView(box)
                    .setPositiveButton(R.string.dialog_create) { _, _ ->
                        val name = input.text.toString().trim()
                        Thread {
                            val r = when (kind) {
                                "CLONE" -> RootController.createCloneProfile(name, cloneType!!)
                                "SECONDARY" -> RootController.createSecondaryUser(name)
                                "GUEST" -> RootController.createGuestUser(name)
                                else -> RootController.createManagedProfile(name)
                            }
                            runOnUiThread {
                                Toast.makeText(
                                    ctx,
                                    if (r.ok) r.stdout.ifBlank { getString(R.string.toast_updated) } else r.stderr.ifBlank { r.stdout },
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }.start()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        if (hasManaged) {
            builder.setNeutralButton(R.string.mp_why_one_work) { _, _ ->
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.mp_why_one_work)
                    .setMessage(R.string.mp_one_work_explain)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
        builder.show()
    }

    companion object {
        fun newInstance(serviceWork: IShelterService): ControlCenterFragment =
            ControlCenterFragment().apply {
                arguments = Bundle().apply {
                    putBinder("service_work", serviceWork.asBinder())
                }
            }
    }
}
