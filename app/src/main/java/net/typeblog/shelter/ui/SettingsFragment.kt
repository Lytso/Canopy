package net.typeblog.shelter.ui

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import net.typeblog.shelter.BuildConfig
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.DeviceAccessMode
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.RootController
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.Utility

/**
 * Modern Material 3 AMOLED card-based Settings screen.
 * Organized into 3 clear tabs (Automation | Isolation | Lockdown) with zero duplication
 * of hardware kill-switches (which live exclusively in Control → Shield).
 */
class SettingsFragment : Fragment() {

    private val manager = SettingsManager.getInstance()
    private val storage = LocalStorageManager.getInstance()
    private var serviceWork: IShelterService? = null

    private val autoFreezeDelays = intArrayOf(0, 30, 60, 120, 300, 600)
    private val inactivityOptions = intArrayOf(0, 5, 15, 30, 60)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        @Suppress("DEPRECATION")
        val extras = requireActivity().intent.getParcelableExtra<Bundle>("extras")
        serviceWork = extras?.getBinder("profile_service")?.let { IShelterService.Stub.asInterface(it) }

        val scrollRoot = view.findViewById<View>(R.id.settings_scroll_root)
        ViewCompat.setOnApplyWindowInsetsListener(scrollRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPaddingRelative(v.paddingStart, v.paddingTop, v.paddingEnd, bars.bottom + 24)
            WindowInsetsCompat.CONSUMED
        }

        // Top 3-segment tabs
        val panelAuto = view.findViewById<View>(R.id.panel_set_auto)
        val panelIso = view.findViewById<View>(R.id.panel_set_isolation)
        val panelLock = view.findViewById<View>(R.id.panel_set_lockdown)
        view.findViewById<MaterialButtonToggleGroup>(R.id.toggle_settings_tab)
            .addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                panelAuto.visibility = if (checkedId == R.id.seg_set_auto) View.VISIBLE else View.GONE
                panelIso.visibility = if (checkedId == R.id.seg_set_isolation) View.VISIBLE else View.GONE
                panelLock.visibility = if (checkedId == R.id.seg_set_lockdown) View.VISIBLE else View.GONE
            }

        // ================= TAB 0: AUTOMATION =================
        val langToggle = view.findViewById<MaterialButtonToggleGroup>(R.id.toggle_language)
        val currentLocales = AppCompatDelegate.getApplicationLocales()
        val currentTags = currentLocales.toLanguageTags()
        val initialLangBtn = when {
            currentTags.startsWith("en") -> R.id.btn_lang_en
            currentTags.startsWith("pt") -> R.id.btn_lang_pt
            currentTags.startsWith("es") -> R.id.btn_lang_es
            else -> R.id.btn_lang_auto
        }
        langToggle.check(initialLangBtn)
        langToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val targetTag = when (checkedId) {
                R.id.btn_lang_en -> "en"
                R.id.btn_lang_pt -> "pt-BR"
                R.id.btn_lang_es -> "es"
                else -> ""
            }
            if (AppCompatDelegate.getApplicationLocales().toLanguageTags() != targetTag) {
                val locales = if (targetTag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(targetTag)
                AppCompatDelegate.setApplicationLocales(locales)
            }
        }

        val swAfEnable = view.findViewById<SwitchMaterial>(R.id.sw_set_af_enable)
        val groupAfOptions = view.findViewById<View>(R.id.group_af_options)
        val swAfSuspend = view.findViewById<SwitchMaterial>(R.id.sw_set_af_suspend)
        val swAfSkipFg = view.findViewById<SwitchMaterial>(R.id.sw_set_af_skip_fg)
        val btnAfDelay = view.findViewById<MaterialButton>(R.id.btn_set_af_delay)
        val btnAfInactivity = view.findViewById<MaterialButton>(R.id.btn_set_af_inactivity)

        swAfEnable.isChecked = manager.autoFreezeServiceEnabled
        groupAfOptions.visibility = if (swAfEnable.isChecked) View.VISIBLE else View.GONE
        swAfEnable.setOnCheckedChangeListener { _, checked ->
            manager.autoFreezeServiceEnabled = checked
            groupAfOptions.visibility = if (checked) View.VISIBLE else View.GONE
        }

        swAfSuspend.isChecked = manager.autoFreezeUseSuspend
        swAfSuspend.setOnCheckedChangeListener { _, checked ->
            manager.autoFreezeUseSuspend = checked
        }

        swAfSkipFg.isChecked = manager.skipForegroundEnabled
        swAfSkipFg.setOnCheckedChangeListener { btn, checked ->
            if (!checked) {
                manager.skipForegroundEnabled = false
                return@setOnCheckedChangeListener
            }
            val ok = ensureSpecialAccessPermission(
                {
                    try {
                        (serviceWork?.hasUsageStatsPermission() == true) && Utility.checkUsageStatsPermission(ctx)
                    } catch (_: RemoteException) {
                        false
                    }
                },
                R.string.request_usage_stats,
                Settings.ACTION_USAGE_ACCESS_SETTINGS
            )
            if (ok) manager.skipForegroundEnabled = true else btn.isChecked = false
        }

        fun formatDelay(sec: Int): String = if (sec < 60) "${sec}s" else "${sec / 60} min"
        fun updateDelayLabel() {
            btnAfDelay.text = "${getString(R.string.set_af_delay)}: ${formatDelay(manager.autoFreezeDelay)}"
        }
        updateDelayLabel()
        btnAfDelay.setOnClickListener {
            val labels = autoFreezeDelays.map { formatDelay(it) }.toTypedArray()
            AlertDialog.Builder(ctx)
                .setTitle(R.string.set_af_delay)
                .setItems(labels) { _, idx ->
                    manager.autoFreezeDelay = autoFreezeDelays[idx]
                    updateDelayLabel()
                }
                .show()
        }

        fun formatInactivity(min: Int): String = if (min == 0) getString(R.string.set_disabled) else "$min min"
        fun updateInactivityLabel() {
            btnAfInactivity.text = "${getString(R.string.set_af_inactivity)}: ${formatInactivity(manager.autoFreezeInactivityMinutes)}"
        }
        updateInactivityLabel()
        btnAfInactivity.setOnClickListener {
            val labels = inactivityOptions.map { formatInactivity(it) }.toTypedArray()
            AlertDialog.Builder(ctx)
                .setTitle(R.string.set_af_inactivity)
                .setItems(labels) { _, idx ->
                    manager.autoFreezeInactivityMinutes = inactivityOptions[idx]
                    updateInactivityLabel()
                }
                .show()
        }

        // Shell Acceleration Card (ONLY shown if Shell/Shizuku/Root active)
        PrivilegeManager.refreshShizukuQuick()
        val snap = PrivilegeManager.state.value
        val cardShell = view.findViewById<View>(R.id.card_set_shell)
        if (snap.hasShellAccess) {
            cardShell.visibility = View.VISIBLE
            view.findViewById<TextView>(R.id.tv_set_shell_header).text =
                getString(R.string.set_cat_shell, snap.mode.label.uppercase())
            view.findViewById<TextView>(R.id.tv_set_silent_desc).text =
                getString(R.string.set_silent_install_desc, snap.mode.label)
            view.findViewById<SwitchMaterial>(R.id.sw_set_silent_install).apply {
                isChecked = storage.getBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, false)
                setOnCheckedChangeListener { _, checked ->
                    storage.setBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, checked)
                }
            }
        } else {
            cardShell.visibility = View.GONE
        }

        // About & Access Status
        view.findViewById<TextView>(R.id.tv_set_about_version).text =
            "${getString(R.string.settings_version)}: ${BuildConfig.VERSION_NAME} (Kotlin • Lytso)"
        val modeSummary = when (snap.mode) {
            DeviceAccessMode.ROOT -> "Root (${snap.suPath.ifBlank { "su" }})"
            DeviceAccessMode.SHIZUKU -> "Shizuku (${snap.shizukuStatus.userLabel})"
            DeviceAccessMode.ADB -> "ADB"
            DeviceAccessMode.STANDARD -> getString(R.string.access_badge_dpm)
        }
        view.findViewById<TextView>(R.id.tv_set_about_access).text =
            "${getString(R.string.access_title)}: $modeSummary"

        // ================= TAB 1: ISOLATION =================
        val swFileShuttle = view.findViewById<SwitchMaterial>(R.id.sw_set_file_shuttle)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        swFileShuttle.isChecked = manager.crossProfileFileChooserEnabled
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || am.isLowRamDevice) {
            swFileShuttle.visibility = View.GONE
        }
        var updatingFileShuttle = false
        swFileShuttle.setOnCheckedChangeListener { btn, checked ->
            if (updatingFileShuttle) return@setOnCheckedChangeListener
            if (!checked) {
                manager.crossProfileFileChooserEnabled = false
                return@setOnCheckedChangeListener
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                manager.crossProfileFileChooserEnabled = true
                Toast.makeText(ctx, R.string.toast_file_shuttle_ready, Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }

            fun evaluateAndPrompt(): Boolean {
                val mainFiles = Utility.checkAllFileAccessPermission(ctx)
                val workFiles = runCatching { serviceWork?.hasAllFileAccessPermission() == true }.getOrDefault(false)
                val mainOverlay = Utility.checkSystemAlertPermission(ctx)
                val workOverlay = runCatching { serviceWork?.hasSystemAlertPermission() == true }.getOrDefault(false)

                if (mainFiles && workFiles && mainOverlay && workOverlay) {
                    manager.crossProfileFileChooserEnabled = true
                    Toast.makeText(ctx, R.string.toast_file_shuttle_ready, Toast.LENGTH_SHORT).show()
                    return true
                }

                if (!mainFiles || !workFiles) {
                    val statusLine = getString(
                        R.string.file_shuttle_perm_status,
                        if (mainFiles) "OK" else "X",
                        if (workFiles) "OK" else "X"
                    )
                    AlertDialog.Builder(ctx)
                        .setMessage("${getString(R.string.request_storage_manager)}\n\n$statusLine")
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val targetIntent = if (!mainFiles) {
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                            } else {
                                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            }
                            runCatching { startActivity(targetIntent) }
                                .onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    val statusLine = getString(
                        R.string.file_shuttle_perm_status,
                        if (mainOverlay) "OK" else "X",
                        if (workOverlay) "OK" else "X"
                    )
                    AlertDialog.Builder(ctx)
                        .setMessage("${getString(R.string.request_system_alert)}\n\n$statusLine")
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val targetIntent = if (!mainOverlay) {
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                            } else {
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            }
                            runCatching { startActivity(targetIntent) }
                                .onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) } }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                return false
            }

            // Fast path: already have all 4 permissions across Main + Work
            val alreadyFiles = Utility.checkAllFileAccessPermission(ctx) &&
                runCatching { serviceWork?.hasAllFileAccessPermission() == true }.getOrDefault(false)
            val alreadyOverlay = Utility.checkSystemAlertPermission(ctx) &&
                runCatching { serviceWork?.hasSystemAlertPermission() == true }.getOrDefault(false)
            if (alreadyFiles && alreadyOverlay) {
                manager.crossProfileFileChooserEnabled = true
                Toast.makeText(ctx, R.string.toast_file_shuttle_ready, Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }

            // Privileged fast-grant path: if Shizuku / ADB / Root is active, auto-grant all 4 AppOps in one shot
            if (PrivilegeManager.hasShellAccess()) {
                btn.isEnabled = false
                Thread {
                    RootController.grantFileShuttlePermissions(ctx.packageName)
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        btn.isEnabled = true
                        if (!evaluateAndPrompt()) {
                            updatingFileShuttle = true
                            btn.isChecked = false
                            updatingFileShuttle = false
                        }
                    }
                }.start()
            } else {
                if (!evaluateAndPrompt()) {
                    updatingFileShuttle = true
                    btn.isChecked = false
                    updatingFileShuttle = false
                }
            }
        }

        bindPolicySwitch(view, R.id.sw_set_block_share_work, LocalStorageManager.PREF_BLOCK_SHARE_INTO_WORK, false)
        bindPolicySwitch(view, R.id.sw_set_allow_send, LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT, true)
        bindPolicySwitch(view, R.id.sw_set_allow_browser, LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT, true)
        bindPolicySwitch(view, R.id.sw_set_allow_applink, LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING, true)
        bindPolicySwitch(view, R.id.sw_set_block_contacts, LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, false)
        bindPolicySwitch(view, R.id.sw_set_block_caller_id, LocalStorageManager.PREF_BLOCK_CALLER_ID, false)
        bindPolicySwitch(view, R.id.sw_set_block_bt_contacts, LocalStorageManager.PREF_BLOCK_BT_CONTACTS, false)

        view.findViewById<SwitchMaterial>(R.id.sw_set_payment_stub).apply {
            isChecked = manager.paymentStubEnabled
            setOnCheckedChangeListener { _, checked -> manager.paymentStubEnabled = checked }
        }

        // ================= TAB 2: LOCKDOWN & IDENTITY =================
        val btnDefaultPerm = view.findViewById<MaterialButton>(R.id.btn_set_default_perm)
        val policyValues = intArrayOf(
            DevicePolicyManager.PERMISSION_POLICY_PROMPT,
            DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY,
            DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
        )
        val policyLabels = arrayOf(
            getString(R.string.perm_policy_prompt),
            getString(R.string.perm_policy_deny),
            getString(R.string.perm_policy_grant)
        )
        fun updatePermPolicyLabel() {
            val cur = runCatching { serviceWork?.permissionPolicy }.getOrNull()
                ?: DevicePolicyManager.PERMISSION_POLICY_PROMPT
            val idx = policyValues.indexOf(cur).coerceAtLeast(0)
            btnDefaultPerm.text = "${getString(R.string.set_default_perm)}: ${policyLabels[idx]}"
        }
        updatePermPolicyLabel()
        btnDefaultPerm.setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.set_default_perm)
                .setItems(policyLabels) { _, idx ->
                    runCatching { serviceWork?.setPermissionPolicy(policyValues[idx]) }
                    updatePermPolicyLabel()
                }
                .show()
        }

        view.findViewById<MaterialButton>(R.id.btn_set_ime).setOnClickListener {
            showPackageWhitelistDialog(
                getString(R.string.set_btn_ime),
                runCatching { serviceWork?.permittedInputMethods }.getOrNull()
            ) { list ->
                val ok = runCatching { serviceWork?.setPermittedInputMethods(list) == true }.getOrDefault(false)
                Toast.makeText(ctx, if (ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, "IME"), Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_set_a11y).setOnClickListener {
            showPackageWhitelistDialog(
                getString(R.string.set_btn_a11y),
                runCatching { serviceWork?.permittedAccessibilityServices }.getOrNull()
            ) { list ->
                val ok = runCatching { serviceWork?.setPermittedAccessibilityServices(list) == true }.getOrDefault(false)
                Toast.makeText(ctx, if (ok) getString(R.string.toast_updated) else getString(R.string.toast_failed, "A11y"), Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_set_identity).setOnClickListener {
            showProfileCustomizationDialog()
        }

        bindPolicySwitch(view, R.id.sw_lock_install, LocalStorageManager.PREF_LOCK_INSTALL_APPS, false)
        bindPolicySwitch(view, R.id.sw_lock_uninstall, LocalStorageManager.PREF_LOCK_UNINSTALL_APPS, false)
        bindPolicySwitch(view, R.id.sw_lock_unknown, LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES, false)
        bindPolicySwitch(view, R.id.sw_lock_accounts, LocalStorageManager.PREF_LOCK_MODIFY_ACCOUNTS, false)
        bindPolicySwitch(view, R.id.sw_lock_autofill, LocalStorageManager.PREF_LOCK_AUTOFILL, false)
        bindPolicySwitch(view, R.id.sw_lock_bt, LocalStorageManager.PREF_LOCK_BLUETOOTH, true)
        bindPolicySwitch(view, R.id.sw_lock_debug, LocalStorageManager.PREF_LOCK_DEBUGGING, false)
        bindPolicySwitch(view, R.id.sw_lock_calls, LocalStorageManager.PREF_LOCK_CALLS_SMS, false)
    }

    private fun bindPolicySwitch(view: View, id: Int, prefKey: String, default: Boolean) {
        view.findViewById<SwitchMaterial>(id).apply {
            var reverting = false
            isChecked = manager.getBooleanPolicy(prefKey, default)
            setOnCheckedChangeListener { btn, checked ->
                if (reverting) return@setOnCheckedChangeListener
                val ok = manager.syncBooleanPolicyViaService(serviceWork, prefKey, checked)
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
    }

    private fun ensureSpecialAccessPermission(check: () -> Boolean, msgRes: Int, action: String): Boolean {
        if (check()) return true
        AlertDialog.Builder(requireContext())
            .setMessage(msgRes)
            .setPositiveButton(android.R.string.ok) { _, _ -> startActivity(Intent(action)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return false
    }

    private fun showPackageWhitelistDialog(
        title: String,
        current: List<String>?,
        onSave: (List<String>?) -> Unit
    ) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            hint = "pkg1, pkg2 (vazio = todos)"
            setText(current?.joinToString(", ") ?: "")
        }
        val box = LinearLayout(ctx).apply {
            setPadding(48, 24, 48, 8)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.dialog_apply) { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) onSave(null)
                else onSave(raw.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showProfileCustomizationDialog() {
        val ctx = requireContext()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val nameInput = EditText(ctx).apply {
            hint = "Nome (ex: Cofre)"
            setText(storage.getString(LocalStorageManager.PREF_PROFILE_NAME, "") ?: "")
        }
        val orgInput = EditText(ctx).apply {
            hint = "Organização (ex: Lytso)"
            setText(storage.getString(LocalStorageManager.PREF_ORG_NAME, "") ?: "")
        }
        val colorInput = EditText(ctx).apply {
            hint = "Cor Hex (ex: #00E5B0)"
            setText("#00E5B0")
        }
        layout.addView(nameInput)
        layout.addView(orgInput)
        layout.addView(colorInput)

        AlertDialog.Builder(ctx)
            .setTitle(R.string.set_btn_identity)
            .setView(layout)
            .setPositiveButton(R.string.dialog_apply) { _, _ ->
                val color = try { Color.parseColor(colorInput.text.toString().trim()) } catch (_: Exception) { Int.MIN_VALUE }
                runCatching {
                    serviceWork?.setProfileCustomization(
                        nameInput.text.toString().trim(),
                        orgInput.text.toString().trim(),
                        color
                    )
                }
                Toast.makeText(ctx, R.string.toast_updated, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
