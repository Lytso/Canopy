package net.typeblog.shelter.ui

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.FreezeGroupManager
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.Utility
import org.json.JSONObject

/**
 * Command & Telemetry Center Tab:
 * - Live Sandbox Telemetry (DPM stats + Root Processes/RAM/Active TCP-UDP Sockets)
 * - Hardware Kill-Switches (Camera, Screenshots, Mute Audio, GPS)
 * - Clipboard Firewall + 1x Bridge
 * - VPN Always-On + Lockdown + Work Airplane Firewall + HTTP Proxy
 * - Private Work Profile CA Certificate Manager
 * - Freeze Groups / Presets
 * - Multi-Profile Sandbox Manager (Root)
 * - Panic Lock (Evict CE Key) & Controlled Sandbox Nuke
 */
class ControlCenterFragment : BaseFragment() {

    private var serviceWork: IShelterService? = null
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvTelemetryBody: TextView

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

        tvStatusBanner = view.findViewById(R.id.tv_control_status_banner)
        tvTelemetryBody = view.findViewById(R.id.tv_control_telemetry)

        view.findViewById<MaterialButton>(R.id.btn_refresh_telemetry).setOnClickListener {
            refreshTelemetry()
        }

        // Hardware kill-switches
        bindPolicySwitch(view, R.id.sw_hw_camera, LocalStorageManager.PREF_DISABLE_CAMERA, settings)
        bindPolicySwitch(view, R.id.sw_hw_screenshot, LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE, settings)
        bindPolicySwitch(view, R.id.sw_hw_mute, LocalStorageManager.PREF_MUTE_PROFILE_AUDIO, settings)
        bindPolicySwitch(view, R.id.sw_hw_location, LocalStorageManager.PREF_DISABLE_LOCATION, settings)
        bindPolicySwitch(view, R.id.sw_hw_clipboard_fw, LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE, settings)

        // Work Profile Airplane Mode (Root kernel firewall)
        val swAirplane = view.findViewById<SwitchMaterial>(R.id.sw_work_airplane)
        swAirplane.isChecked = storage.getBoolean(LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
        swAirplane.setOnCheckedChangeListener { _, checked ->
            Thread {
                if (RootController.isRootAvailable()) {
                    val r = RootController.setWorkProfileAirplaneMode(checked)
                    runOnUiThread {
                        Toast.makeText(ctx, if (r.ok) "Work Airplane=$checked" else r.stderr, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    runOnUiThread {
                        swAirplane.isChecked = false
                        Toast.makeText(ctx, "Requires Root (su)", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        // Clipboard Bridge 1x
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

        // VPN Lockdown
        view.findViewById<MaterialButton>(R.id.btn_vpn_lockdown).setOnClickListener {
            showVpnLockdownDialog()
        }

        // Private CA Certs
        view.findViewById<MaterialButton>(R.id.btn_ca_certs).setOnClickListener {
            showCaCertManagerDialog()
        }

        // HTTP Proxy (Root)
        view.findViewById<MaterialButton>(R.id.btn_work_proxy).setOnClickListener {
            showWorkProxyDialog()
        }

        // Freeze Groups / Presets
        view.findViewById<MaterialButton>(R.id.btn_freeze_groups).setOnClickListener {
            showFreezeGroupsDialog()
        }

        // Live Sockets / Processes Inspector (Root)
        view.findViewById<MaterialButton>(R.id.btn_live_sockets).setOnClickListener {
            showLiveSocketsDialog()
        }

        // Multi-Profile Manager (Root)
        view.findViewById<MaterialButton>(R.id.btn_multi_profiles).setOnClickListener {
            showMultiProfileDialog()
        }

        // Panic Lock (Evict CE Key)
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

        // Nuke Sandbox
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

        refreshTelemetry()
    }

    override fun onResume() {
        super.onResume()
        refreshTelemetry()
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
            val rootOk = RootController.isRootAvailable()
            val workUid = if (rootOk) RootController.getWorkUserId() else 10
            val nativeJson = runCatching { serviceWork?.profileTelemetryJson }.getOrNull()
            val procs = if (rootOk) RootController.getRunningProcessesForUser(workUid) else emptyList()
            val sockets = if (rootOk) RootController.getActiveSocketsForUser(workUid) else emptyList()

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
            if (rootOk) {
                val ramMb = procs.sumOf { it.rssKb } / 1024L
                sb.append("Work User U$workUid: ${procs.size} active procs (~${ramMb} MB RAM)\n")
                sb.append("Open Network Sockets: ${sockets.size} (${sockets.count { it.proto.startsWith("TCP") }} TCP / ${sockets.count { it.proto.startsWith("UDP") }} UDP)")
            } else {
                sb.append("Root God Mode: Inactive (Native DPM Mode Active)")
            }

            val banner = if (rootOk) {
                "DPM PROFILE OWNER: ACTIVE  •  ROOT GOD MODE: ARMED (U$workUid)"
            } else {
                "DPM PROFILE OWNER: ACTIVE  •  ROOT: NOT DETECTED"
            }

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
        if (!RootController.isRootAvailable()) {
            Toast.makeText(ctx, "Root required for per-profile HTTP proxy", Toast.LENGTH_SHORT).show()
            return
        }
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
            Toast.makeText(ctx, "No groups yet — multi-select apps to save a group!", Toast.LENGTH_LONG).show()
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

    private fun showLiveSocketsDialog() {
        val ctx = requireContext()
        if (!RootController.isRootAvailable()) {
            Toast.makeText(ctx, "Root required for live socket & process telemetry", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val uid = RootController.getWorkUserId()
            val procs = RootController.getRunningProcessesForUser(uid)
            val socks = RootController.getActiveSocketsForUser(uid)
            val text = buildString {
                append("=== ACTIVE SOCKETS (U$uid) [${socks.size}] ===\n")
                if (socks.isEmpty()) append("(none)\n")
                socks.take(40).forEach { s ->
                    append("${s.proto} [UID ${s.uid}] ${s.localAddr} -> ${s.remoteAddr} (${s.state})\n")
                }
                append("\n=== RUNNING PROCESSES [${procs.size}] ===\n")
                procs.take(30).forEach { p ->
                    append("PID ${p.pid}  ${p.rssKb / 1024}MB  ${p.name}\n")
                }
            }
            runOnUiThread {
                AlertDialog.Builder(ctx)
                    .setTitle("Live Sandbox Telemetry")
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }.start()
    }

    private fun showMultiProfileDialog() {
        val ctx = requireContext()
        if (!RootController.isRootAvailable()) {
            Toast.makeText(ctx, "Root required for Multi-Profile management", Toast.LENGTH_SHORT).show()
            return
        }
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
