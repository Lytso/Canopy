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

/**
 * LytsoCoder-inspired 3-tab Command Center:
 *  - Access: Unified Device Access Mode (DPM / ADB / Shizuku / Root) with didactic guided setup,
 *            0ms Root toggle, Shizuku 3-step checklist, live Test(id), and Capabilities Matrix.
 *  - Shield: Live Sandbox Telemetry, Hardware Kill-Switches, Clipboard Firewall & Bridge,
 *            Always-On VPN, Private CA Certs, plus Shell/Root-gated Proxy & Kernel Airplane Mode.
 *  - Vault:  Freeze Groups, Shell-gated Multi-Profile Manager, Panic Lock & Nuke.
 *
 * Strictly hides every Shell-only or Root-only control unless actually available & active.
 */
class ControlCenterFragment : BaseFragment() {

    private var serviceWork: IShelterService? = null

    private lateinit var panelAccess: View
    private lateinit var panelShield: View
    private lateinit var panelVault: View

    // Access panel views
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
    private lateinit var btnShizukuGrant: MaterialButton
    private lateinit var btnShizukuTestId: MaterialButton
    private lateinit var tvShizukuTestOut: TextView
    private lateinit var tvAdbDetail: TextView
    private lateinit var tvCapabilitiesMatrix: TextView

    // Shield & Vault capability-gated views
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvTelemetryBody: TextView
    private lateinit var btnLiveSockets: MaterialButton
    private lateinit var swWorkAirplane: SwitchMaterial
    private lateinit var btnWorkProxy: MaterialButton
    private lateinit var btnMultiProfiles: MaterialButton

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
                    if (ok) "CA Certificate installed in Work Profile!" else "Invalid certificate or rejected",
                    Toast.LENGTH_LONG
                ).show()
                refreshTelemetry()
            }
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Error: ${e.message}", Toast.LENGTH_LONG).show()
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

        // Top 3-segment tabs
        panelAccess = view.findViewById(R.id.panel_access)
        panelShield = view.findViewById(R.id.panel_shield)
        panelVault = view.findViewById(R.id.panel_vault)

        val sectionToggle = view.findViewById<MaterialButtonToggleGroup>(R.id.toggle_control_section)
        sectionToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            panelAccess.visibility = if (checkedId == R.id.seg_tab_access) View.VISIBLE else View.GONE
            panelShield.visibility = if (checkedId == R.id.seg_tab_shield) View.VISIBLE else View.GONE
            panelVault.visibility = if (checkedId == R.id.seg_tab_vault) View.VISIBLE else View.GONE
            if (checkedId == R.id.seg_tab_shield) refreshTelemetry()
        }

        // Access tab bindings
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
            } else if (mode == DeviceAccessMode.ADB) {
                runRecheckAsync()
            }
        }

        // Root controls
        swAllowRoot.setOnCheckedChangeListener { _, checked ->
            if (updatingRootSwitch) return@setOnCheckedChangeListener
            PrivilegeManager.setRootEnabled(checked)
            renderAccessUi()
            Toast.makeText(
                ctx,
                if (checked) "Root access enabled" else "Root locked out (0ms instant guard)",
                Toast.LENGTH_SHORT
            ).show()
        }
        view.findViewById<MaterialButton>(R.id.btn_root_recheck).setOnClickListener { runRecheckAsync() }
        view.findViewById<MaterialButton>(R.id.btn_root_test_id).setOnClickListener {
            runTestId(tvRootTestOut)
        }

        // Shizuku controls
        view.findViewById<MaterialButton>(R.id.btn_shizuku_open).setOnClickListener {
            ShizukuShell.openShizuku(ctx)
        }
        btnShizukuGrant.setOnClickListener {
            val asked = ShizukuShell.requestPermission()
            if (!asked) {
                Toast.makeText(ctx, ShizukuShell.notReadyMessage() ?: "Start Shizuku first", Toast.LENGTH_LONG).show()
            }
            view.postDelayed({ renderAccessUi() }, 1000)
        }
        view.findViewById<MaterialButton>(R.id.btn_shizuku_recheck).setOnClickListener { runRecheckAsync() }
        btnShizukuTestId.setOnClickListener { runTestId(tvShizukuTestOut) }

        // ADB controls
        view.findViewById<MaterialButton>(R.id.btn_adb_copy).setOnClickListener {
            val cmd = "adb shell pm grant net.typeblog.shelter android.permission.WRITE_SECURE_SETTINGS && " +
                "adb shell appops set net.typeblog.shelter GET_USAGE_STATS allow"
            ctx.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("adb_grant", cmd))
            Toast.makeText(ctx, "Copied ADB grant commands", Toast.LENGTH_SHORT).show()
        }
        view.findViewById<MaterialButton>(R.id.btn_adb_dev_opts).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { Toast.makeText(ctx, "Enable Developer Options in Settings", Toast.LENGTH_SHORT).show() }
        }
        view.findViewById<MaterialButton>(R.id.btn_adb_recheck).setOnClickListener { runRecheckAsync() }

        // Shield & Vault views
        tvStatusBanner = view.findViewById(R.id.tv_control_status_banner)
        tvTelemetryBody = view.findViewById(R.id.tv_control_telemetry)
        btnLiveSockets = view.findViewById(R.id.btn_live_sockets)
        swWorkAirplane = view.findViewById(R.id.sw_work_airplane)
        btnWorkProxy = view.findViewById(R.id.btn_work_proxy)
        btnMultiProfiles = view.findViewById(R.id.btn_multi_profiles)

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
                    Toast.makeText(ctx, if (r.ok) "Work Airplane=$checked" else r.stderr, Toast.LENGTH_SHORT).show()
                }
            }.start()
        }

        view.findViewById<MaterialButton>(R.id.btn_clipboard_bridge).setOnClickListener {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (text.isNullOrEmpty()) {
                Toast.makeText(ctx, "Main clipboard is empty", Toast.LENGTH_SHORT).show()
            } else {
                runCatching { serviceWork?.deliverClipboardOnce(text, 30) }
                Toast.makeText(ctx, "Sent to Work clipboard (auto-clears in 30s)", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_vpn_lockdown).setOnClickListener { showVpnLockdownDialog() }
        view.findViewById<MaterialButton>(R.id.btn_ca_certs).setOnClickListener { showCaCertManagerDialog() }
        btnWorkProxy.setOnClickListener { showWorkProxyDialog() }
        view.findViewById<MaterialButton>(R.id.btn_freeze_groups).setOnClickListener { showFreezeGroupsDialog() }
        btnLiveSockets.setOnClickListener { showLiveTelemetryDialog() }
        btnMultiProfiles.setOnClickListener { showMultiProfileDialog() }

        view.findViewById<MaterialButton>(R.id.btn_panic_lock).setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle("PANIC LOCK + EVICT KEY")
                .setMessage("Freezes all Auto-Freeze apps, wipes Burner apps, locks Work Profile and evicts encryption key from RAM.")
                .setPositiveButton("TRIGGER NOW") { _, _ ->
                    runCatching { serviceWork?.panicLockAndEvictKey() }
                    Toast.makeText(ctx, "Panic Lock executed", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        view.findViewById<MaterialButton>(R.id.btn_nuke_sandbox).setOnClickListener {
            val confirmInput = EditText(ctx).apply { hint = "Type NUKE to confirm" }
            val box = LinearLayout(ctx).apply {
                setPadding(48, 24, 48, 8)
                addView(confirmInput)
            }
            AlertDialog.Builder(ctx)
                .setTitle("DESTROY WORK PROFILE")
                .setMessage("IRREVERSIBLE! Permanently wipes every app and file inside the Work Profile.")
                .setView(box)
                .setPositiveButton("NUKE") { _, _ ->
                    if (confirmInput.text.toString().trim() == "NUKE") {
                        runCatching { serviceWork?.nukeWorkProfile() }
                    } else {
                        Toast.makeText(ctx, "Confirmation text mismatch", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        renderAccessUi()
        refreshTelemetry()
    }

    override fun onResume() {
        super.onResume()
        PrivilegeManager.refreshShizukuQuick()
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
        outputView.text = "$ id\nrunning..."
        Thread {
            val res = PrivilegeManager.testIdentity()
            runOnUiThread {
                outputView.text = if (res.ok) "$ id\n${res.stdout}"
                else "$ id\n[ERR ${res.exitCode}] ${res.stderr}"
                renderAccessUi()
            }
        }.start()
    }

    private fun renderAccessUi() {
        if (!::tvAccessPill.isInitialized) return
        val ctx = context ?: return
        PrivilegeManager.refreshShizukuQuick()
        val snap: PrivilegeSnapshot = PrivilegeManager.state.value

        // Select active mode button without triggering recursive listener
        updatingModeToggle = true
        val targetBtnId = when (snap.mode) {
            DeviceAccessMode.STANDARD -> R.id.btn_mode_dpm
            DeviceAccessMode.ADB -> R.id.btn_mode_adb
            DeviceAccessMode.SHIZUKU -> R.id.btn_mode_shizuku
            DeviceAccessMode.ROOT -> R.id.btn_mode_root
        }
        if (toggleAccessMode.checkedButtonId != targetBtnId) {
            toggleAccessMode.check(targetBtnId)
        }
        updatingModeToggle = false

        // Hero status pill
        tvAccessPill.text = snap.badgeLabel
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

        // Mode explanation
        tvAccessHint.text = when (snap.mode) {
            DeviceAccessMode.STANDARD ->
                "Native Profile Owner (DPM) only. Zero root or Shizuku needed — hides all shell/root tools for a clean, minimal experience."
            DeviceAccessMode.ADB ->
                "Uses granted ADB permissions or local Wireless ADB bridge for shell-level app controls without rooting."
            DeviceAccessMode.SHIZUKU ->
                "Connects to Shizuku with zero pairing. Unlocks Main Profile Freeze/Suspend, Silent Install, AppOps, Components, Proxy & Multi-Profiles."
            DeviceAccessMode.ROOT ->
                "Runs as UID 0 via su (Magisk / KernelSU / APatch) with instant 0ms lockout toggle. Unlocks Kernel Firewall, Data Clone, Snapshots & Live Sockets."
        }

        // Strictly contextual mode cards — only ONE visible!
        cardModeRoot.visibility = if (snap.mode == DeviceAccessMode.ROOT) View.VISIBLE else View.GONE
        cardModeShizuku.visibility = if (snap.mode == DeviceAccessMode.SHIZUKU) View.VISIBLE else View.GONE
        cardModeAdb.visibility = if (snap.mode == DeviceAccessMode.ADB) View.VISIBLE else View.GONE

        // Populate Root card
        updatingRootSwitch = true
        swAllowRoot.isChecked = snap.rootEnabled
        updatingRootSwitch = false

        tvRootSuPath.text = when (snap.rootCheck) {
            RootCheckState.GRANTED -> "Verified · ${snap.suPath.ifBlank { "su" }}"
            RootCheckState.CHECKING -> "Checking su binary..."
            RootCheckState.DENIED -> "Denied · ${snap.rootMessage}"
            RootCheckState.NO_SU -> "su not found (device not rooted or hidden)"
            RootCheckState.UNKNOWN -> "Tap Re-check to verify su"
        }
        when {
            snap.hasRootAccess -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_green)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorSuccess))
                tvRootLiveBanner.text = "● su active (uid 0) — kernel firewall, snapshots & data clone armed"
            }
            snap.rootCheck == RootCheckState.GRANTED && !snap.rootEnabled -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_amber)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorWarning))
                tvRootLiveBanner.text = "● Root locked out (0ms guard) — root menus hidden across the app"
            }
            else -> {
                tvRootLiveBanner.setBackgroundResource(R.drawable.bg_pill_red)
                tvRootLiveBanner.setTextColor(ContextCompat.getColor(ctx, R.color.colorDanger))
                tvRootLiveBanner.text = "● Root not active — tap Re-check to prompt Magisk / KernelSU / APatch"
            }
        }

        // Populate Shizuku card
        val sh = snap.shizukuStatus
        tvShizukuSteps.text = buildString {
            append(if (sh.installed) "[✓] 1. Shizuku installed\n" else "[ ] 1. Install Shizuku app\n")
            append(if (sh.running) "[✓] 2. Service running (v${sh.version}, ${sh.userLabel})\n" else "[ ] 2. Start Shizuku service\n")
            append(if (sh.granted) "[✓] 3. Permission granted to Shelter" else "[ ] 3. Tap Grant Shizuku below")
            if (sh.denied) append("\n    (!) Denied — tap Grant again or allow inside Shizuku")
        }
        btnShizukuGrant.visibility = if (sh.granted) View.GONE else View.VISIBLE
        btnShizukuGrant.isEnabled = sh.running && !sh.tooOld
        btnShizukuTestId.visibility = if (sh.ready) View.VISIBLE else View.GONE

        // Populate ADB card
        tvAdbDetail.text = snap.adbDetail.ifBlank {
            "Connect Wireless Debugging or run the adb grant commands below, then tap Check."
        }

        // Unlocked capabilities matrix
        val hasShell = snap.hasShellAccess
        val hasRoot = snap.hasRootAccess
        tvCapabilitiesMatrix.text = buildString {
            append("[✓] DPM Core: Freeze, Suspend, VPN Lockdown, CA Certs, Hardware Kills, Permissions, Burners, Panic Lock\n")
            append(
                if (hasShell) "[✓] Shell Layer (${snap.mode.label}): Main Profile Freeze/Suspend, Silent Install, AppOps, Component Manager, Proxy, Multi-Profiles\n"
                else "[—] Shell Layer: Locked (connect Shizuku, ADB, or Root to unlock)\n"
            )
            append(
                if (hasRoot) "[✓] Kernel Root (UID 0): iptables Firewall, Work Airplane Cut, Clone + Data, Snapshots, Live Sockets"
                else "[—] Kernel Root: Locked (requires Root su or Shizuku-as-Root)"
            )
        }

        // STRICT CAPABILITY GATING ON SHIELD & VAULT TABS (hide what isn't accessible!)
        btnLiveSockets.visibility = if (hasShell || hasRoot) View.VISIBLE else View.GONE
        btnLiveSockets.text = if (hasRoot) "Live Sockets & Procs" else "Live Processes"
        swWorkAirplane.visibility = if (hasRoot) View.VISIBLE else View.GONE
        btnWorkProxy.visibility = if (hasShell) View.VISIBLE else View.GONE
        btnMultiProfiles.visibility = if (hasShell) View.VISIBLE else View.GONE
    }

    private fun bindPolicySwitch(view: View, id: Int, prefKey: String, settings: SettingsManager) {
        val sw = view.findViewById<SwitchMaterial>(id)
        sw.isChecked = settings.getBooleanPolicy(prefKey, false)
        sw.setOnCheckedChangeListener { _, checked ->
            settings.syncBooleanPolicy(prefKey, checked)
        }
    }

    private fun refreshTelemetry() {
        Thread {
            val snap = PrivilegeManager.state.value
            val hasShell = snap.hasShellAccess
            val hasRoot = snap.hasRootAccess
            val workUid = if (hasShell) RootController.getWorkUserId() else 10
            val nativeJson = runCatching { serviceWork?.profileTelemetryJson }.getOrNull()
            val procs = if (hasShell) RootController.getRunningProcessesForUser(workUid) else emptyList()
            val sockets = if (hasRoot) RootController.getActiveSocketsForUser(workUid) else emptyList()

            val sb = StringBuilder()
            if (nativeJson != null) {
                runCatching {
                    val j = JSONObject(nativeJson)
                    sb.append("Apps: ").append(j.optInt("userApps")).append(" user / ")
                        .append(j.optInt("totalApps")).append(" total\n")
                    sb.append("Frozen: ").append(j.optInt("hiddenCount"))
                        .append("  •  Suspended: ").append(j.optInt("suspendedCount")).append("\n")
                    val vpn = j.optString("vpnPackage", "").ifBlank { "None" }
                    sb.append("Always-On VPN: ").append(vpn)
                        .append(if (j.optBoolean("vpnLockdown")) " [LOCKDOWN]" else "").append("\n")
                    sb.append("Private CA Certs: ").append(j.optInt("caCertCount")).append("\n")
                }
            }
            if (hasShell) {
                val ramMb = procs.sumOf { it.rssKb } / 1024L
                sb.append("Work User U$workUid: ${procs.size} active procs (~${ramMb} MB RAM)")
                if (hasRoot) {
                    sb.append("\nOpen Sockets: ${sockets.size} (${sockets.count { it.proto.startsWith("TCP") }} TCP / ${sockets.count { it.proto.startsWith("UDP") }} UDP)")
                }
            }

            val banner = "MODE: ${snap.mode.label.uppercase()} (${snap.badgeLabel})"

            runOnUiThread {
                if (::tvStatusBanner.isInitialized) {
                    tvStatusBanner.text = banner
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
            hint = "VPN package (e.g. com.wireguard.android) — blank to clear"
            setText(currentVpn)
        }
        val allowInput = EditText(ctx).apply {
            hint = "Allowlist packages (comma-separated, Android 11+)"
        }
        val lockdownSw = SwitchMaterial(ctx).apply {
            text = "Enforce Kill-Switch Lockdown (block all non-VPN traffic)"
            isChecked = currentLockdown
        }
        layout.addView(pkgInput)
        layout.addView(allowInput)
        layout.addView(lockdownSw)

        AlertDialog.Builder(ctx)
            .setTitle("Work Profile Always-On VPN")
            .setView(layout)
            .setPositiveButton("Apply") { _, _ ->
                val pkg = pkgInput.text.toString().trim()
                val allow = allowInput.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val ok = runCatching {
                    serviceWork?.setAlwaysOnVpn(pkg.ifBlank { null }, lockdownSw.isChecked, allow) == true
                }.getOrDefault(false)
                Toast.makeText(ctx, if (ok) "VPN policy applied" else "VPN package must be installed in Work Profile", Toast.LENGTH_LONG).show()
                refreshTelemetry()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCaCertManagerDialog() {
        val ctx = requireContext()
        val certs = runCatching { serviceWork?.installedCaCertSummaries }.getOrNull().orEmpty()
        val items = (listOf("+ Install Private CA Cert (.crt/.pem/.der)") + certs).toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Work Profile Private CA Certs (${certs.size})")
            .setItems(items) { _, idx ->
                if (idx == 0) {
                    pickCaCert.launch(arrayOf("*/*"))
                } else {
                    AlertDialog.Builder(ctx)
                        .setTitle("Uninstall CA Certificate?")
                        .setMessage(certs[idx - 1])
                        .setPositiveButton("Remove") { _, _ ->
                            val ok = runCatching { serviceWork?.uninstallCaCertByIndex(idx - 1) == true }.getOrDefault(false)
                            Toast.makeText(ctx, if (ok) "Removed CA cert" else "Failed", Toast.LENGTH_SHORT).show()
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
            hint = "host:port (e.g. 127.0.0.1:8080) — blank to clear"
            setText(current)
        }
        val box = LinearLayout(ctx).apply {
            setPadding(48, 24, 48, 8)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Work Profile HTTP Proxy")
            .setView(box)
            .setPositiveButton("Set") { _, _ ->
                Thread {
                    val uid = RootController.getWorkUserId()
                    val res = RootController.setWorkProfileProxy(uid, input.text.toString())
                    runOnUiThread {
                        Toast.makeText(ctx, if (res.ok) "Proxy updated" else res.stderr, Toast.LENGTH_SHORT).show()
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
            Toast.makeText(ctx, "No groups yet — long-press apps in Work list to save a group!", Toast.LENGTH_LONG).show()
            return
        }
        val names = groups.map { "${it.name} (${it.packages.size} apps)" }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Freeze Groups / Presets")
            .setItems(names) { _, idx ->
                val grp = groups[idx]
                AlertDialog.Builder(ctx)
                    .setTitle(grp.name)
                    .setItems(arrayOf("Freeze All in Group", "Unfreeze All in Group", "Suspend All in Group", "Pin Wake Shortcut", "Delete Group")) { _, act ->
                        when (act) {
                            0 -> {
                                runCatching { serviceWork?.freezePackages(grp.packages) }
                                Toast.makeText(ctx, "Froze '${grp.name}'", Toast.LENGTH_SHORT).show()
                            }
                            1 -> {
                                runCatching { serviceWork?.unfreezePackages(grp.packages) }
                                Toast.makeText(ctx, "Unfroze '${grp.name}'", Toast.LENGTH_SHORT).show()
                            }
                            2 -> {
                                runCatching { serviceWork?.suspendPackages(grp.packages, true) }
                                Toast.makeText(ctx, "Suspended '${grp.name}'", Toast.LENGTH_SHORT).show()
                            }
                            3 -> {
                                if (grp.packages.isNotEmpty()) {
                                    val i = Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH).apply {
                                        component = ComponentName(ctx, DummyActivity::class.java)
                                        putExtra("packageName", grp.packages.first())
                                        if (grp.packages.size > 1) {
                                            putExtra("linkedPackages", grp.packages.drop(1).joinToString(","))
                                        }
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    Utility.createLauncherShortcut(
                                        ctx, i,
                                        Icon.createWithResource(ctx, R.mipmap.ic_launcher_egg),
                                        "shelter-grp-${grp.id}", grp.name
                                    )
                                }
                            }
                            4 -> {
                                FreezeGroupManager.deleteGroup(grp.id)
                                Toast.makeText(ctx, "Deleted '${grp.name}'", Toast.LENGTH_SHORT).show()
                            }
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
                    append("=== ACTIVE SOCKETS (U$uid) [${socks.size}] ===\n")
                    if (socks.isEmpty()) append("(none)\n")
                    socks.take(40).forEach { s ->
                        append("${s.proto} [UID ${s.uid}] ${s.localAddr} -> ${s.remoteAddr} (${s.state})\n")
                    }
                    append("\n")
                }
                append("=== RUNNING PROCESSES (U$uid) [${procs.size}] ===\n")
                procs.take(35).forEach { p ->
                    append("PID ${p.pid}  ${p.rssKb / 1024}MB  ${p.name}\n")
                }
            }
            runOnUiThread {
                AlertDialog.Builder(ctx)
                    .setTitle(if (hasRoot) "Live Sockets & Processes" else "Live Processes")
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
            runOnUiThread {
                val items = (listOf("+ Create New Managed Profile") + users.map {
                    "User ${it.userId}: ${it.name} [${if (it.running) "RUNNING" else "STOPPED"}]"
                }).toTypedArray()
                AlertDialog.Builder(ctx)
                    .setTitle("Android Users / Multi-Sandboxes")
                    .setItems(items) { _, idx ->
                        if (idx == 0) {
                            val input = EditText(ctx).apply { hint = "Sandbox Name (e.g. LabRE)" }
                            AlertDialog.Builder(ctx)
                                .setTitle("Create Secondary Profile")
                                .setView(input)
                                .setPositiveButton("Create") { _, _ ->
                                    Thread {
                                        val r = RootController.createManagedProfile(input.text.toString())
                                        runOnUiThread {
                                            Toast.makeText(ctx, if (r.ok) r.stdout else r.stderr, Toast.LENGTH_LONG).show()
                                        }
                                    }.start()
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        } else {
                            val u = users[idx - 1]
                            if (u.userId == 0) {
                                Toast.makeText(ctx, "Primary User 0 cannot be stopped/removed", Toast.LENGTH_SHORT).show()
                                return@setItems
                            }
                            AlertDialog.Builder(ctx)
                                .setTitle("User ${u.userId}: ${u.name}")
                                .setItems(arrayOf("Start User", "Force Stop User", "DELETE User")) { _, act ->
                                    Thread {
                                        val r = when (act) {
                                            0 -> RootController.startUser(u.userId)
                                            1 -> RootController.stopUser(u.userId)
                                            else -> RootController.removeUser(u.userId)
                                        }
                                        runOnUiThread {
                                            Toast.makeText(ctx, if (r.ok) "Done" else r.stderr, Toast.LENGTH_SHORT).show()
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

    companion object {
        fun newInstance(serviceWork: IShelterService): ControlCenterFragment =
            ControlCenterFragment().apply {
                arguments = Bundle().apply {
                    putBinder("service_work", serviceWork.asBinder())
                }
            }
    }
}
