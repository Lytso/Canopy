package net.typeblog.shelter.util

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class LocalStorageManager private constructor(context: Context) {

    // Always use Device-Encrypted (DE) storage so Canopy NEVER crashes when the Work Profile
    // is locked behind a separate PIN/biometrics (Direct Boot / CE key evicted on Android 11-15).
    private val prefs: SharedPreferences = run {
        val appCtx = context.applicationContext
        val deCtx = appCtx.createDeviceProtectedStorageContext()
        val um = appCtx.getSystemService(android.os.UserManager::class.java)
        if (um?.isUserUnlocked != false) {
            runCatching { deCtx.moveSharedPreferencesFrom(appCtx, "prefs") }
        }
        deCtx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    fun remove(pref: String) {
        prefs.edit().remove(pref).apply()
    }

    fun getBoolean(pref: String, default: Boolean = false): Boolean =
        prefs.getBoolean(pref, default)

    fun setBoolean(pref: String, value: Boolean) {
        prefs.edit().putBoolean(pref, value).apply()
    }

    fun getInt(pref: String, default: Int = Int.MIN_VALUE): Int =
        prefs.getInt(pref, default)

    fun setInt(pref: String, value: Int) {
        prefs.edit().putInt(pref, value).apply()
    }

    fun getLong(pref: String, default: Long = 0L): Long =
        prefs.getLong(pref, default)

    fun setLong(pref: String, value: Long) {
        prefs.edit().putLong(pref, value).apply()
    }

    fun getString(pref: String, default: String? = null): String? =
        prefs.getString(pref, default)

    fun setString(pref: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(pref).apply()
        } else {
            prefs.edit().putString(pref, value).apply()
        }
    }

    /**
     * Clean, bug-free string list storage (fixes upstream "".split(",") empty-element bug).
     */
    fun getStringList(pref: String): Array<String> {
        val raw = prefs.getString(pref, null) ?: return emptyArray()
        if (raw.isBlank()) return emptyArray()
        return raw.split(LIST_DIVIDER)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toTypedArray()
    }

    fun getStringSet(pref: String): MutableSet<String> =
        getStringList(pref).toMutableSet()

    fun setStringList(pref: String, list: Array<String>) {
        val cleaned = list.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit().putString(pref, cleaned.joinToString(LIST_DIVIDER)).apply()
    }

    fun setStringSet(pref: String, set: Collection<String>) {
        setStringList(pref, set.toTypedArray())
    }

    fun stringListContains(pref: String, item: String): Boolean =
        item.isNotEmpty() && getStringList(pref).contains(item)

    fun appendStringList(pref: String, newItem: String) {
        if (newItem.isBlank()) return
        val set = getStringSet(pref)
        if (set.add(newItem.trim())) {
            setStringSet(pref, set)
        }
    }

    fun removeFromStringList(pref: String, item: String) {
        val set = getStringSet(pref)
        if (set.remove(item)) {
            setStringSet(pref, set)
        }
    }

    fun exportAllToJson(): String {
        val root = JSONObject()
        root.put("schema", "lytso-shelter-config-v2")
        root.put("exportedAt", System.currentTimeMillis())
        val data = JSONObject()
        for ((k, v) in prefs.all) {
            if (k == PREF_AUTH_KEY) continue // Never export private IPC HMAC key
            when (v) {
                is Boolean -> data.put(k, v)
                is Int -> data.put(k, v)
                is Long -> data.put(k, v)
                is String -> data.put(k, v)
                is Set<*> -> {
                    val arr = JSONArray()
                    v.forEach { if (it is String) arr.put(it) }
                    data.put(k, arr)
                }
            }
        }
        root.put("preferences", data)
        return root.toString(2)
    }

    fun importAllFromJson(jsonStr: String): Int {
        val root = JSONObject(jsonStr)
        val data = root.optJSONObject("preferences") ?: root
        val editor = prefs.edit()
        var count = 0
        val keys = data.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == PREF_AUTH_KEY || k == PREF_HAS_SETUP || k == PREF_IS_SETTING_UP) continue
            when (val v = data.get(k)) {
                is Boolean -> { editor.putBoolean(k, v); count++ }
                is Int -> { editor.putInt(k, v); count++ }
                is Long -> { editor.putLong(k, v); count++ }
                is String -> { editor.putString(k, v); count++ }
            }
        }
        editor.apply()
        return count
    }

    companion object {
        // Core Shelter setup & auth
        const val PREF_IS_SETTING_UP = "is_setting_up"
        const val PREF_HAS_SETUP = "has_setup"
        const val PREF_AUTH_KEY = "auth_key"
        const val PREF_AUTOMATION_TOKEN = "automation_token"

        // Freeze, Suspend, Ephemeral, Groups
        const val PREF_AUTO_FREEZE_LIST_WORK_PROFILE = "auto_freeze_list_work_profile"
        const val PREF_AUTO_FREEZE_LIST_MAIN_PROFILE = "auto_freeze_list_main_profile"
        const val PREF_EPHEMERAL_BURNER_LIST = "ephemeral_burner_list"
        const val PREF_PENDING_FREEZE_QUEUE = "pending_freeze_queue"
        const val PREF_PANIC_FROZEN_LIST = "panic_frozen_list"
        const val PREF_AUTO_FREEZE_SERVICE = "auto_freeze_service"
        const val PREF_DONT_FREEZE_FOREGROUND = "dont_freeze_foreground"
        const val PREF_AUTO_FREEZE_DELAY = "auto_freeze_delay"
        const val PREF_AUTO_FREEZE_USE_SUSPEND = "auto_freeze_use_suspend"
        const val PREF_AUTO_FREEZE_INACTIVITY_MIN = "auto_freeze_inactivity_min"
        const val PREF_FREEZE_GROUPS_JSON = "freeze_groups_json"

        // Cross-profile interaction & isolation
        const val PREF_CROSS_PROFILE_FILE_CHOOSER = "cross_profile_file_chooser"
        const val PREF_BLOCK_CONTACTS_SEARCHING = "block_contacts_searching"
        const val PREF_BLOCK_CALLER_ID = "block_caller_id"
        const val PREF_BLOCK_BT_CONTACTS = "block_bt_contacts"
        const val PREF_BLOCK_CLIPBOARD_CROSS_PROFILE = "block_clipboard_cross_profile"
        const val PREF_BLOCK_SHARE_INTO_WORK = "block_share_into_work"
        const val PREF_ALLOW_CROSS_SEND_INTENT = "allow_cross_send_intent"
        const val PREF_ALLOW_CROSS_BROWSER_INTENT = "allow_cross_browser_intent"
        const val PREF_ALLOW_PARENT_APP_LINKING = "allow_parent_app_linking"
        const val PREF_PAYMENT_STUB = "payment_stub"

        // Hardware kill-switches
        const val PREF_DISABLE_CAMERA = "disable_camera"
        const val PREF_DISABLE_SCREEN_CAPTURE = "disable_screen_capture"
        const val PREF_MUTE_PROFILE_AUDIO = "mute_profile_audio"
        const val PREF_DISABLE_LOCATION = "disable_location"

        // Granular UserManager lockdown restrictions
        const val PREF_LOCK_INSTALL_APPS = "lock_install_apps"
        const val PREF_LOCK_UNINSTALL_APPS = "lock_uninstall_apps"
        const val PREF_LOCK_UNKNOWN_SOURCES = "lock_unknown_sources"
        const val PREF_LOCK_MODIFY_ACCOUNTS = "lock_modify_accounts"
        const val PREF_LOCK_DEBUGGING = "lock_debugging"
        const val PREF_LOCK_AUTOFILL = "lock_autofill"
        const val PREF_LOCK_BLUETOOTH = "lock_bluetooth"
        const val PREF_LOCK_USB_TRANSFER = "lock_usb_transfer"
        const val PREF_LOCK_CALLS_SMS = "lock_calls_sms"

        // Network, Proxy, Root Firewall
        const val PREF_ROOT_FIREWALL_RULES_JSON = "root_firewall_rules_json"
        const val PREF_WORK_AIRPLANE_MODE = "work_airplane_mode"
        const val PREF_WORK_HTTP_PROXY = "work_http_proxy"
        const val PREF_ROOT_SILENT_INSTALL = "root_silent_install"

        // Profile identity & UI
        const val PREF_PROFILE_NAME = "profile_name"
        const val PREF_ORG_NAME = "org_name"
        const val PREF_ORG_COLOR = "org_color"
        const val PREF_AUDIT_LOG_JSON = "audit_log_json"

        private const val LIST_DIVIDER = ","

        @Volatile
        private var instance: LocalStorageManager? = null

        fun initialize(context: Context) {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) {
                        instance = LocalStorageManager(context)
                    }
                }
            }
        }

        fun getInstance(): LocalStorageManager =
            instance ?: throw IllegalStateException("LocalStorageManager must be initialized at start-up")
    }
}
