package net.typeblog.shelter.ui

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.CheckBoxPreference
import androidx.preference.DropDownPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import net.typeblog.shelter.BuildConfig
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.DeviceAccessMode
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.PrivilegeManager
import net.typeblog.shelter.util.SettingsManager
import net.typeblog.shelter.util.Utility

class SettingsFragment : PreferenceFragmentCompat(), Preference.OnPreferenceChangeListener {

    private val manager = SettingsManager.getInstance()
    private val storage = LocalStorageManager.getInstance()
    private var serviceWork: IShelterService? = null

    private val autoFreezeDelays = intArrayOf(0, 30, 60, 120, 300, 600)
    private val inactivityOptions = intArrayOf(0, 5, 15, 30, 60)

    private var prefFileChooser: CheckBoxPreference? = null
    private var prefSkipForeground: CheckBoxPreference? = null
    private var prefAutoFreezeDelay: DropDownPreference? = null
    private var prefInactivityTimeout: DropDownPreference? = null
    private var prefDefaultPermPolicy: DropDownPreference? = null

    private val booleanPolicyPrefs = mapOf(
        "settings_block_contacts_searching" to (LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING to false),
        "settings_block_caller_id" to (LocalStorageManager.PREF_BLOCK_CALLER_ID to false),
        "settings_block_bt_contacts" to (LocalStorageManager.PREF_BLOCK_BT_CONTACTS to false),
        "settings_block_clipboard" to (LocalStorageManager.PREF_BLOCK_CLIPBOARD_CROSS_PROFILE to false),
        "settings_block_share_into_work" to (LocalStorageManager.PREF_BLOCK_SHARE_INTO_WORK to false),
        "settings_allow_cross_send" to (LocalStorageManager.PREF_ALLOW_CROSS_SEND_INTENT to true),
        "settings_allow_cross_browser" to (LocalStorageManager.PREF_ALLOW_CROSS_BROWSER_INTENT to true),
        "settings_allow_parent_linking" to (LocalStorageManager.PREF_ALLOW_PARENT_APP_LINKING to true),
        "settings_disable_camera" to (LocalStorageManager.PREF_DISABLE_CAMERA to false),
        "settings_disable_screenshots" to (LocalStorageManager.PREF_DISABLE_SCREEN_CAPTURE to false),
        "settings_mute_audio" to (LocalStorageManager.PREF_MUTE_PROFILE_AUDIO to false),
        "settings_disable_location" to (LocalStorageManager.PREF_DISABLE_LOCATION to false),
        "settings_lock_install" to (LocalStorageManager.PREF_LOCK_INSTALL_APPS to false),
        "settings_lock_uninstall" to (LocalStorageManager.PREF_LOCK_UNINSTALL_APPS to false),
        "settings_lock_unknown_sources" to (LocalStorageManager.PREF_LOCK_UNKNOWN_SOURCES to false),
        "settings_lock_accounts" to (LocalStorageManager.PREF_LOCK_MODIFY_ACCOUNTS to false),
        "settings_lock_debugging" to (LocalStorageManager.PREF_LOCK_DEBUGGING to false),
        "settings_lock_autofill" to (LocalStorageManager.PREF_LOCK_AUTOFILL to false),
        "settings_lock_bluetooth" to (LocalStorageManager.PREF_LOCK_BLUETOOTH to false),
        "settings_lock_usb" to (LocalStorageManager.PREF_LOCK_USB_TRANSFER to false),
        "settings_lock_calls_sms" to (LocalStorageManager.PREF_LOCK_CALLS_SMS to false)
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val rv = view.findViewById<View>(androidx.preference.R.id.recycler_view)
        ViewCompat.setOnApplyWindowInsetsListener(rv) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPaddingRelative(0, 0, 0, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preferences_settings)
        @Suppress("DEPRECATION")
        val extras = requireActivity().intent.getParcelableExtra<Bundle>("extras")
        serviceWork = extras?.getBinder("profile_service")?.let { IShelterService.Stub.asInterface(it) }

        val snap = PrivilegeManager.state.value
        findPreference<Preference>("settings_version")?.summary =
            "${BuildConfig.VERSION_NAME} (Kotlin • Lytso)"
        findPreference<Preference>("settings_root_status")?.apply {
            summary = when (snap.mode) {
                DeviceAccessMode.ROOT -> "Root (${snap.badgeLabel}) · ${snap.suPath.ifBlank { "su" }}"
                DeviceAccessMode.SHIZUKU -> "Shizuku (${snap.badgeLabel}) · ${snap.shizukuStatus.userLabel}"
                DeviceAccessMode.ADB -> "ADB (${snap.badgeLabel})"
                DeviceAccessMode.STANDARD -> "DPM Only (Profile Owner)"
            }
            setOnPreferenceClickListener {
                Toast.makeText(requireContext(), "Switch modes in Control → Access tab", Toast.LENGTH_SHORT).show()
                true
            }
        }

        // Bind all synced boolean DPM policies
        booleanPolicyPrefs.forEach { (prefKey, pair) ->
            findPreference<CheckBoxPreference>(prefKey)?.apply {
                isChecked = manager.getBooleanPolicy(pair.first, pair.second)
                onPreferenceChangeListener = this@SettingsFragment
            }
        }

        // File Shuttle
        prefFileChooser = findPreference<CheckBoxPreference>("settings_cross_profile_file_chooser")?.apply {
            isChecked = manager.crossProfileFileChooserEnabled
            onPreferenceChangeListener = this@SettingsFragment
            val am = requireContext().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || am.isLowRamDevice) {
                isEnabled = false
            }
        }

        findPreference<CheckBoxPreference>("settings_payment_stub")?.apply {
            isChecked = manager.paymentStubEnabled
            onPreferenceChangeListener = this@SettingsFragment
        }

        findPreference<CheckBoxPreference>("settings_root_silent_install")?.apply {
            val hasShell = PrivilegeManager.hasShellAccess()
            isVisible = hasShell
            isChecked = storage.getBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, false)
            title = "Silent Install / Clone / Uninstall (${snap.mode.label})"
            onPreferenceChangeListener = this@SettingsFragment
        }

        // Auto-freeze settings
        findPreference<CheckBoxPreference>("settings_auto_freeze_service")?.apply {
            isChecked = manager.autoFreezeServiceEnabled
            onPreferenceChangeListener = this@SettingsFragment
        }
        findPreference<CheckBoxPreference>("settings_auto_freeze_use_suspend")?.apply {
            isChecked = manager.autoFreezeUseSuspend
            onPreferenceChangeListener = this@SettingsFragment
        }
        prefAutoFreezeDelay = findPreference<DropDownPreference>("settings_auto_freeze_delay")?.apply {
            entries = autoFreezeDelays.map { if (it < 60) "${it}s" else "${it / 60} min" }.toTypedArray()
            entryValues = autoFreezeDelays.map { it.toString() }.toTypedArray()
            value = manager.autoFreezeDelay.toString()
            summary = if (manager.autoFreezeDelay < 60) "${manager.autoFreezeDelay}s" else "${manager.autoFreezeDelay / 60} min"
            onPreferenceChangeListener = this@SettingsFragment
        }
        prefInactivityTimeout = findPreference<DropDownPreference>("settings_inactivity_timeout")?.apply {
            entries = inactivityOptions.map { if (it == 0) "Disabled" else "$it min" }.toTypedArray()
            entryValues = inactivityOptions.map { it.toString() }.toTypedArray()
            value = manager.autoFreezeInactivityMinutes.toString()
            summary = if (manager.autoFreezeInactivityMinutes == 0) "Disabled" else "${manager.autoFreezeInactivityMinutes} min"
            onPreferenceChangeListener = this@SettingsFragment
        }
        prefSkipForeground = findPreference<CheckBoxPreference>("settings_dont_freeze_foreground")?.apply {
            isChecked = manager.skipForegroundEnabled
            onPreferenceChangeListener = this@SettingsFragment
        }

        // Default Runtime Permission Policy
        prefDefaultPermPolicy = findPreference<DropDownPreference>("settings_default_perm_policy")?.apply {
            entries = arrayOf("Prompt User (Default)", "Auto-Deny Everything (Hardened)", "Auto-Grant Everything")
            entryValues = arrayOf(
                DevicePolicyManager.PERMISSION_POLICY_PROMPT.toString(),
                DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY.toString(),
                DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT.toString()
            )
            val current = runCatching { serviceWork?.permissionPolicy }
                .getOrDefault(DevicePolicyManager.PERMISSION_POLICY_PROMPT)
            value = current.toString()
            summary = entries[entryValues.indexOf(value).coerceAtLeast(0)]
            onPreferenceChangeListener = this@SettingsFragment
        }

        // IME & Accessibility Whitelists
        findPreference<Preference>("settings_permitted_ime")?.setOnPreferenceClickListener {
            showPackageWhitelistDialog(
                title = "Permitted Input Methods (IME)",
                current = runCatching { serviceWork?.permittedInputMethods }.getOrNull()
            ) { list ->
                val ok = runCatching { serviceWork?.setPermittedInputMethods(list) == true }.getOrDefault(false)
                Toast.makeText(requireContext(), if (ok) "IME whitelist updated" else "Failed", Toast.LENGTH_SHORT).show()
            }
            true
        }

        findPreference<Preference>("settings_permitted_a11y")?.setOnPreferenceClickListener {
            showPackageWhitelistDialog(
                title = "Permitted Accessibility Services",
                current = runCatching { serviceWork?.permittedAccessibilityServices }.getOrNull()
            ) { list ->
                val ok = runCatching { serviceWork?.setPermittedAccessibilityServices(list) == true }.getOrDefault(false)
                Toast.makeText(requireContext(), if (ok) "Accessibility whitelist updated" else "Failed", Toast.LENGTH_SHORT).show()
            }
            true
        }

        // Profile customization
        findPreference<Preference>("settings_profile_custom")?.setOnPreferenceClickListener {
            showProfileCustomizationDialog()
            true
        }
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any): Boolean {
        val key = preference.key
        booleanPolicyPrefs[key]?.let { (storageKey, _) ->
            manager.syncBooleanPolicy(storageKey, newValue as Boolean)
            return true
        }

        return when (key) {
            "settings_cross_profile_file_chooser" -> handleFileChooserToggle(newValue as Boolean)
            "settings_payment_stub" -> {
                manager.paymentStubEnabled = newValue as Boolean
                true
            }
            "settings_root_silent_install" -> {
                storage.setBoolean(LocalStorageManager.PREF_ROOT_SILENT_INSTALL, newValue as Boolean)
                true
            }
            "settings_auto_freeze_service" -> {
                manager.autoFreezeServiceEnabled = newValue as Boolean
                true
            }
            "settings_auto_freeze_use_suspend" -> {
                manager.autoFreezeUseSuspend = newValue as Boolean
                true
            }
            "settings_auto_freeze_delay" -> {
                val sec = (newValue as String).toInt()
                manager.autoFreezeDelay = sec
                prefAutoFreezeDelay?.summary = if (sec < 60) "${sec}s" else "${sec / 60} min"
                true
            }
            "settings_inactivity_timeout" -> {
                val min = (newValue as String).toInt()
                manager.autoFreezeInactivityMinutes = min
                prefInactivityTimeout?.summary = if (min == 0) "Disabled" else "$min min"
                true
            }
            "settings_dont_freeze_foreground" -> handleSkipForegroundToggle(newValue as Boolean)
            "settings_default_perm_policy" -> {
                val policy = (newValue as String).toInt()
                runCatching { serviceWork?.setPermissionPolicy(policy) }
                prefDefaultPermPolicy?.let { dd ->
                    val idx = dd.entryValues.indexOf(newValue)
                    if (idx >= 0) dd.summary = dd.entries[idx]
                }
                true
            }
            else -> false
        }
    }

    private fun handleFileChooserToggle(enabled: Boolean): Boolean {
        if (!enabled) {
            manager.crossProfileFileChooserEnabled = false
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasFiles = ensureSpecialAccessPermission(
                { runCatching { (serviceWork?.hasAllFileAccessPermission() == true) && Utility.checkAllFileAccessPermission() }.getOrDefault(false) },
                R.string.request_storage_manager,
                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
            )
            if (!hasFiles) return false
            val hasOverlay = ensureSpecialAccessPermission(
                { runCatching { (serviceWork?.hasSystemAlertPermission() == true) && Utility.checkSystemAlertPermission(requireContext()) }.getOrDefault(false) },
                R.string.request_system_alert,
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION
            )
            if (!hasOverlay) return false
        }
        manager.crossProfileFileChooserEnabled = true
        return true
    }

    private fun handleSkipForegroundToggle(enabled: Boolean): Boolean {
        if (!enabled) {
            manager.skipForegroundEnabled = false
            return true
        }
        val ok = ensureSpecialAccessPermission(
            {
                try {
                    (serviceWork?.hasUsageStatsPermission() == true) && Utility.checkUsageStatsPermission(requireContext())
                } catch (_: RemoteException) {
                    false
                }
            },
            R.string.request_usage_stats,
            Settings.ACTION_USAGE_ACCESS_SETTINGS
        )
        if (!ok) return false
        manager.skipForegroundEnabled = true
        return true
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
            hint = "Comma-separated package names (empty = allow ALL)"
            setText(current?.joinToString(", ") ?: "")
        }
        val box = LinearLayout(ctx).apply {
            setPadding(48, 24, 48, 8)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Apply") { _, _ ->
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
            hint = "Profile Name (e.g. Vault)"
            setText(storage.getString(LocalStorageManager.PREF_PROFILE_NAME, "") ?: "")
        }
        val orgInput = EditText(ctx).apply {
            hint = "Organization Label (e.g. Lytso)"
            setText(storage.getString(LocalStorageManager.PREF_ORG_NAME, "") ?: "")
        }
        val colorInput = EditText(ctx).apply {
            hint = "Badge Hex Color (e.g. #00E5B0)"
            setText("#00E5B0")
        }
        layout.addView(nameInput)
        layout.addView(orgInput)
        layout.addView(colorInput)

        AlertDialog.Builder(ctx)
            .setTitle("Customize Work Profile Identity")
            .setView(layout)
            .setPositiveButton("Apply") { _, _ ->
                val color = try { Color.parseColor(colorInput.text.toString().trim()) } catch (_: Exception) { Int.MIN_VALUE }
                runCatching {
                    serviceWork?.setProfileCustomization(
                        nameInput.text.toString().trim(),
                        orgInput.text.toString().trim(),
                        color
                    )
                }
                Toast.makeText(ctx, "Profile identity updated!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
