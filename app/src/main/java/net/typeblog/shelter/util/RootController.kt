package net.typeblog.shelter.util

import net.typeblog.shelter.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.util.concurrent.TimeUnit

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
}

data class UserProfileInfo(
    val userId: Int,
    val name: String,
    val flags: String,
    val running: Boolean
)

data class ComponentItem(
    val type: String, // ACTIVITY, SERVICE, RECEIVER, PROVIDER
    val componentName: String,
    val enabled: Boolean
)

data class LiveSocketInfo(
    val proto: String,
    val uid: Int,
    val localAddr: String,
    val remoteAddr: String,
    val state: String
)

data class LiveProcessInfo(
    val user: String,
    val pid: Int,
    val rssKb: Long,
    val name: String
)

enum class FirewallMode {
    ALLOW,
    BLOCK_ALL,
    BLOCK_WIFI,
    BLOCK_CELLULAR,
    BLOCK_LAN
}

/**
 * Supercharged Root ("God Mode") controller.
 * Unlocks Main Profile control, silent installs, kernel iptables firewall,
 * AppOps/Standby buckets, Component Manager, Data Cloning, Snapshots,
 * Multi-Profiles, and Live Kernel Telemetry when `su` is available.
 */
object RootController {

    private const val FW_CHAIN = "LYTSO_CANOPY_FW"

    fun isRootAvailable(forceRecheck: Boolean = false): Boolean {
        if (forceRecheck && PrivilegeManager.state.value.mode == DeviceAccessMode.ROOT) {
            PrivilegeManager.checkRootSync()
        }
        return PrivilegeManager.hasRootAccess()
    }

    fun isShellAvailable(): Boolean = PrivilegeManager.hasShellAccess()

    fun exec(cmd: String, timeoutSec: Long = 15, requireRoot: Boolean = false): ShellResult =
        PrivilegeManager.exec(cmd, timeoutSec, requireRoot)

    private fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    // ==================== Multi-User / Multi-Profile ====================

    fun listUsers(): List<UserProfileInfo> {
        val res = exec("pm list users")
        if (!res.ok) return emptyList()
        val regex = Regex("""UserInfo\{(\d+):([^:]+):([0-9a-fA-F]+)\}(.*)""")
        return res.stdout.lines().mapNotNull { line ->
            val m = regex.find(line.trim()) ?: return@mapNotNull null
            UserProfileInfo(
                userId = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null,
                name = m.groupValues[2],
                flags = m.groupValues[3],
                running = m.groupValues[4].contains("running", ignoreCase = true)
            )
        }
    }

    fun getWorkUserId(): Int {
        val users = listUsers()
        return users.firstOrNull { it.userId != 0 }?.userId ?: 10
    }

    /**
     * Detects an extra side-by-side Clone Profile user-type supported by this ROM
     * (e.g., motorola.usertype.profile.appclone or android.os.usertype.profile.CLONE).
     */
    fun detectCloneProfileUserType(): String? {
        val res = exec("dumpsys user | grep -E 'profile\\.appclone|profile\\.CLONE'")
        if (!res.ok) return null
        val text = res.stdout
        return when {
            text.contains("motorola.usertype.profile.appclone") -> "motorola.usertype.profile.appclone"
            text.contains("android.os.usertype.profile.CLONE") -> "android.os.usertype.profile.CLONE"
            else -> null
        }
    }

    fun hasManagedWorkProfile(users: List<UserProfileInfo> = listUsers()): Boolean {
        val res = exec("dumpsys user | grep -c 'Type: android.os.usertype.profile.MANAGED'")
        val count = res.stdout.trim().toIntOrNull()
        if (count != null) return count > 0
        return users.any { it.userId != 0 }
    }

    fun createManagedProfile(name: String): ShellResult {
        val safeName = name.ifBlank { "Sandbox" }
        val res = exec("pm create-user --profileOf 0 --managed ${q(safeName)}")
        AuditLogManager.log("MULTI_PROFILE", "SHELL", "-", "Create managed profile '$safeName': ${res.stdout.ifBlank { res.stderr }}")
        return res
    }

    fun createCloneProfile(name: String, userType: String): ShellResult {
        val safeName = name.ifBlank { "CloneSandbox" }
        val res = exec("pm create-user --profileOf 0 --user-type ${q(userType)} ${q(safeName)}")
        AuditLogManager.log("MULTI_PROFILE", "SHELL", "-", "Create clone profile '$safeName' ($userType): ${res.stdout.ifBlank { res.stderr }}")
        return res
    }

    fun createSecondaryUser(name: String): ShellResult {
        val safeName = name.ifBlank { "Sandbox" }
        val res = exec("pm create-user ${q(safeName)}")
        AuditLogManager.log("MULTI_PROFILE", "SHELL", "-", "Create secondary user '$safeName': ${res.stdout.ifBlank { res.stderr }}")
        return res
    }

    fun createGuestUser(name: String): ShellResult {
        val safeName = name.ifBlank { "GuestSandbox" }
        val res = exec("pm create-user --guest ${q(safeName)}")
        AuditLogManager.log("MULTI_PROFILE", "SHELL", "-", "Create guest user '$safeName': ${res.stdout.ifBlank { res.stderr }}")
        return res
    }

    fun switchUser(userId: Int): ShellResult = exec("am switch-user $userId")

    fun startUser(userId: Int): ShellResult = exec("am start-user $userId")

    fun stopUser(userId: Int): ShellResult = exec("am stop-user -f $userId")

    fun isWorkProfileRunning(): Boolean {
        val workId = getWorkUserId()
        val u = listUsers().firstOrNull { it.userId == workId } ?: return false
        return u.running
    }

    /**
     * Truly pauses or resumes the Work Profile using Android's official Quiet Mode
     * (`UserManager.requestQuietModeEnabled`, the exact same switch as the launcher/Settings).
     *
     * Never fakes a pause with `am stop-user`!
     * Requires `android.permission.MODIFY_QUIET_MODE` (auto-granted via Shizuku/ADB/Root on ROMs
     * where MODIFY_QUIET_MODE has `development` protection flag) or Root (`uid 0`) Binder call.
     */
    fun setWorkProfilePaused(context: android.content.Context, paused: Boolean): ShellResult {
        val perm = "android.permission.MODIFY_QUIET_MODE"
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            return ShellResult(-1, "", "Quiet Mode API requires Android 9+")
        }
        val workHandle = Utility.getWorkProfileHandle(context)
            ?: return ShellResult(-1, "", "Work Profile handle not found")
        val um = context.getSystemService(android.os.UserManager::class.java)
            ?: return ShellResult(-1, "", "UserManager unavailable")

        // 1. Auto-grant MODIFY_QUIET_MODE via Shizuku / ADB / Root if not yet granted
        if (context.checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (PrivilegeManager.hasShellAccess()) {
                exec("pm grant --user 0 ${q(context.packageName)} $perm")
            }
        }

        // 2. Call Android's real public Quiet Mode API
        if (context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return try {
                val ok = um.requestQuietModeEnabled(paused, workHandle)
                AuditLogManager.log("WORK_MODE", "WORK", "-", "Real QuietMode=$paused (ok=$ok)")
                if (ok) ShellResult(0, "quiet_mode=$paused", "")
                else ShellResult(-1, "", "Android declined Quiet Mode (check Work lock challenge)")
            } catch (e: Exception) {
                ShellResult(-1, "", e.message ?: "requestQuietModeEnabled failed")
            }
        }

        // 3. Fallback ONLY if running as true Root (uid 0) via Shizuku Binder
        if (PrivilegeManager.hasRootAccess() &&
            PrivilegeManager.state.value.mode == DeviceAccessMode.SHIZUKU &&
            ShizukuShell.status.value.ready
        ) {
            val workUid = getWorkUserId()
            if (ShizukuShell.setQuietMode(workUid, paused)) {
                AuditLogManager.log("WORK_MODE", "U$workUid", "-", "Real QuietMode=$paused (Root Binder)")
                return ShellResult(0, "quiet_mode=$paused", "")
            }
        }

        return ShellResult(
            -1,
            "",
            "MODIFY_QUIET_MODE permission not granted (grant via Shizuku/ADB/Root or use Android's native switch)"
        )
    }

    fun removeUser(userId: Int): ShellResult {
        if (userId == 0) return ShellResult(-1, "", "Refusing to remove primary user 0")
        val res = exec("pm remove-user $userId")
        AuditLogManager.log("MULTI_PROFILE", "SHELL", "-", "Remove profile $userId: ${res.ok}")
        return res
    }

    // ==================== App Lifecycle (Any User, Including Main User 0) ====================

    fun setAppDisabled(userId: Int, pkg: String, disabled: Boolean): ShellResult {
        val cmd = if (disabled) "pm disable-user --user $userId ${q(pkg)}"
        else "pm enable --user $userId ${q(pkg)}"
        val res = exec(cmd)
        AuditLogManager.log(if (disabled) "FREEZE" else "UNFREEZE", "U$userId", pkg, "Root disable=$disabled (${res.ok})")
        return res
    }

    fun setAppHidden(userId: Int, pkg: String, hidden: Boolean): ShellResult {
        val cmd = if (hidden) "pm hide --user $userId ${q(pkg)}"
        else "pm unhide --user $userId ${q(pkg)}"
        return exec(cmd)
    }

    fun setAppSuspended(userId: Int, pkg: String, suspended: Boolean): ShellResult {
        val cmd = if (suspended) "pm suspend --user $userId ${q(pkg)}"
        else "pm unsuspend --user $userId ${q(pkg)}"
        val res = exec(cmd)
        AuditLogManager.log(if (suspended) "SUSPEND" else "UNSUSPEND", "U$userId", pkg, "Root suspend=$suspended (${res.ok})")
        return res
    }

    fun forceStop(userId: Int, pkg: String): ShellResult {
        val res = exec("am force-stop --user $userId ${q(pkg)}")
        AuditLogManager.log("FORCE_STOP", "U$userId", pkg, "Force-stopped (${res.ok})")
        return res
    }

    fun clearAppData(userId: Int, pkg: String): ShellResult {
        val res = exec("pm clear --user $userId ${q(pkg)}")
        AuditLogManager.log("WIPE", "U$userId", pkg, "Cleared data (${res.ok})")
        return res
    }

    fun clearAppCache(userId: Int, pkg: String): ShellResult {
        val dir = "/data/user/$userId/$pkg"
        return exec("rm -rf ${q("$dir/cache")} ${q("$dir/code_cache")} /sdcard/Android/data/${q(pkg)}/cache")
    }

    fun installExistingToUser(targetUserId: Int, pkg: String): ShellResult {
        val res = exec("pm install-existing --user $targetUserId ${q(pkg)}")
        AuditLogManager.log("CLONE", "U$targetUserId", pkg, "Silent install-existing (${res.ok})")
        return res
    }

    fun silentUninstall(userId: Int, pkg: String): ShellResult {
        val res = exec("pm uninstall --user $userId ${q(pkg)}")
        AuditLogManager.log("UNINSTALL", "U$userId", pkg, "Silent uninstall (${res.ok})")
        return res
    }

    fun silentInstallApks(userId: Int, apkFiles: List<File>): ShellResult {
        if (apkFiles.isEmpty()) return ShellResult(-1, "", "No APK files")
        val totalBytes = apkFiles.sumOf { it.length() }
        val create = exec("pm install-create --user $userId -r -t -S $totalBytes")
        if (!create.ok) return create
        val sessionId = Regex("""\[(\d+)]""").find(create.stdout)?.groupValues?.get(1)
            ?: return ShellResult(-1, create.stdout, "Could not parse sessionId")
        apkFiles.forEachIndexed { idx, file ->
            val writeRes = exec("cat ${q(file.absolutePath)} | pm install-write -S ${file.length()} $sessionId base_$idx.apk -", timeoutSec = 60)
            if (!writeRes.ok) {
                exec("pm install-abandon $sessionId")
                return writeRes
            }
        }
        val commit = exec("pm install-commit $sessionId", timeoutSec = 60)
        AuditLogManager.log("INSTALL", "U$userId", apkFiles.first().name, "Silent split install (${commit.ok})")
        return commit
    }

    // ==================== Data Cloning & Snapshots (Time-Travel) ====================

    fun resolveAppUid(userId: Int, pkg: String): Int? {
        val res = exec("dumpsys package ${q(pkg)} | grep -m1 'userId='")
        val appId = Regex("""userId=(\d+)""").find(res.stdout)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return userId * 100000 + appId
    }

    fun cloneAppWithData(srcUserId: Int, dstUserId: Int, pkg: String): ShellResult {
        // 1. Ensure package exists in destination user
        val installRes = installExistingToUser(dstUserId, pkg)
        if (!installRes.ok) return installRes

        // 2. Stop both instances so SQLite WAL/SHM is consistent
        forceStop(srcUserId, pkg)
        forceStop(dstUserId, pkg)

        val dstUid = resolveAppUid(dstUserId, pkg)
            ?: return ShellResult(-1, "", "Could not resolve UID for $pkg in user $dstUserId")

        val srcDir = "/data/user/$srcUserId/$pkg"
        val dstDir = "/data/user/$dstUserId/$pkg"
        val cmd = """
            if [ -d ${q(srcDir)} ] && [ -d ${q(dstDir)} ]; then
                rm -rf ${q(dstDir)}/* &&
                cp -a ${q(srcDir)}/. ${q(dstDir)}/ &&
                chown -R $dstUid:$dstUid ${q(dstDir)} &&
                restorecon -R ${q(dstDir)}
            else
                echo "missing_data_dir" >&2; exit 2
            fi
        """.trimIndent()
        val res = exec(cmd, timeoutSec = 60, requireRoot = true)
        AuditLogManager.log("CLONE_DATA", "U$srcUserId->U$dstUserId", pkg, "Data cloned: ${res.ok}")
        return res
    }

    // ==================== Kernel Firewall (Atomic iptables-restore / ip6tables-restore) ====================

    private val firewallLock = Any()
    private const val BOOT_SCRIPT_PATH = "/data/adb/service.d/canopy_firewall.sh"

    private val WIFI_IFACES = listOf("wlan+", "swlan+", "ap+", "p2p+")
    private val CELL_IFACES = listOf(
        "rmnet+", "r_rmnet+", "v4-rmnet+",
        "ccmni+", "v4-ccmni+", "clat+",
        "pdp+", "ppp+", "wwan+", "seth_lte+"
    )
    private val LAN_CIDRS_V4 = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16")
    private val LAN_CIDRS_V6 = listOf("fc00::/7", "fe80::/10")

    data class FirewallRuleRecord(
        val key: String, // "userId:packageName" or legacy numeric UID string
        val userId: Int,
        val packageName: String,
        val mode: FirewallMode,
        val lastUid: Int
    )

    private fun readFirewallRecords(): MutableMap<String, FirewallRuleRecord> {
        val out = LinkedHashMap<String, FirewallRuleRecord>()
        val raw = LocalStorageManager.getInstance().getString(LocalStorageManager.PREF_ROOT_FIREWALL_RULES_JSON)
        if (raw.isNullOrBlank()) return out
        return try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                when (v) {
                    is JSONObject -> {
                        val mode = runCatching { FirewallMode.valueOf(v.optString("mode")) }.getOrNull() ?: continue
                        if (mode == FirewallMode.ALLOW) continue
                        val uid = v.optInt("uid", -1)
                        val parts = k.split(":", limit = 2)
                        val userId = parts.getOrNull(0)?.toIntOrNull() ?: (if (uid >= 0) uid / 100000 else 0)
                        val pkg = parts.getOrNull(1).orEmpty()
                        out[k] = FirewallRuleRecord(k, userId, pkg, mode, uid)
                    }
                    is String -> {
                        val mode = runCatching { FirewallMode.valueOf(v) }.getOrNull() ?: continue
                        if (mode == FirewallMode.ALLOW) continue
                        val uid = k.toIntOrNull() ?: continue
                        out[k] = FirewallRuleRecord(k, uid / 100000, "", mode, uid)
                    }
                }
            }
            out
        } catch (_: Exception) {
            out
        }
    }

    private fun saveFirewallRecords(records: Map<String, FirewallRuleRecord>) {
        val json = JSONObject()
        records.values.forEach { r ->
            if (r.mode == FirewallMode.ALLOW) return@forEach
            if (r.packageName.isNotBlank()) {
                val item = JSONObject()
                item.put("mode", r.mode.name)
                item.put("uid", r.lastUid)
                json.put("${r.userId}:${r.packageName}", item)
            } else if (r.lastUid >= 0) {
                json.put(r.lastUid.toString(), r.mode.name)
            }
        }
        LocalStorageManager.getInstance().setString(LocalStorageManager.PREF_ROOT_FIREWALL_RULES_JSON, json.toString())
    }

    fun getSavedFirewallRules(): MutableMap<Int, FirewallMode> {
        val out = mutableMapOf<Int, FirewallMode>()
        readFirewallRecords().values.forEach { r ->
            if (r.lastUid >= 0 && r.mode != FirewallMode.ALLOW) {
                out[r.lastUid] = r.mode
            }
        }
        return out
    }

    fun setUidFirewallMode(uid: Int, pkg: String, mode: FirewallMode): ShellResult {
        synchronized(firewallLock) {
            val userId = if (uid >= 0) uid / 100000 else 0
            val records = readFirewallRecords()
            // Remove any legacy UID-only entry or previous entry for this userId:pkg
            records.remove(uid.toString())
            val key = if (pkg.isNotBlank()) "$userId:$pkg" else uid.toString()
            if (mode == FirewallMode.ALLOW) {
                records.remove(key)
            } else {
                records[key] = FirewallRuleRecord(key, userId, pkg, mode, uid)
            }
            saveFirewallRecords(records)
            val res = applyAllFirewallRules()
            AuditLogManager.log("FIREWALL", "UID$uid", pkg.ifBlank { "-" }, "Mode=$mode (verified=${res.ok})")
            return res
        }
    }

    fun setWorkProfileAirplaneMode(enabled: Boolean): ShellResult {
        synchronized(firewallLock) {
            LocalStorageManager.getInstance().setBoolean(LocalStorageManager.PREF_WORK_AIRPLANE_MODE, enabled)
            val res = applyAllFirewallRules()
            AuditLogManager.log("FIREWALL", "WORK", "-", "Profile Airplane Mode=$enabled (verified=${res.ok})")
            return res
        }
    }

    private fun loadPackageAppIds(): Map<String, Int> {
        val map = HashMap<String, Int>()
        val res = exec("cat /data/system/packages.list 2>/dev/null || true", timeoutSec = 10, requireRoot = true)
        if (!res.ok) return map
        res.stdout.lines().forEach { line ->
            val parts = line.trim().split(' ')
            if (parts.size >= 2) {
                val appId = parts[1].toIntOrNull()
                if (appId != null) map[parts[0]] = appId
            }
        }
        return map
    }

    private fun buildRestoreRules(
        isV6: Boolean,
        workAirplane: Boolean,
        workUserId: Int,
        resolvedRules: List<Pair<Int, FirewallMode>>
    ): String {
        val icmpReject = if (isV6) "icmp6-port-unreachable" else "icmp-port-unreachable"
        val sb = StringBuilder()
        sb.append("*filter\n")
        sb.append(":$FW_CHAIN - [0:0]\n")
        sb.append("-F $FW_CHAIN\n")

        fun appendReject(spec: String) {
            sb.append("-A $FW_CHAIN -p tcp $spec -j REJECT --reject-with tcp-reset\n")
            sb.append("-A $FW_CHAIN $spec -j REJECT --reject-with $icmpReject\n")
        }

        if (workAirplane && workUserId > 0) {
            val uidStart = workUserId * 100000
            val uidEnd = uidStart + 99999
            appendReject("-m owner --uid-owner $uidStart-$uidEnd")
        }

        resolvedRules.forEach { (uid, mode) ->
            when (mode) {
                FirewallMode.BLOCK_ALL -> {
                    appendReject("-m owner --uid-owner $uid")
                }
                FirewallMode.BLOCK_WIFI -> {
                    WIFI_IFACES.forEach { iface ->
                        appendReject("-o $iface -m owner --uid-owner $uid")
                    }
                }
                FirewallMode.BLOCK_CELLULAR -> {
                    CELL_IFACES.forEach { iface ->
                        appendReject("-o $iface -m owner --uid-owner $uid")
                    }
                }
                FirewallMode.BLOCK_LAN -> {
                    val cidrs = if (isV6) LAN_CIDRS_V6 else LAN_CIDRS_V4
                    cidrs.forEach { cidr ->
                        appendReject("-d $cidr -m owner --uid-owner $uid")
                    }
                }
                FirewallMode.ALLOW -> Unit
            }
        }
        sb.append("COMMIT\n")
        return sb.toString()
    }

    private fun buildBootPersistenceScript(
        workAirplane: Boolean,
        workUserId: Int,
        records: Collection<FirewallRuleRecord>
    ): String {
        val sb = StringBuilder()
        sb.append("#!/system/bin/sh\n")
        sb.append("# Canopy Kernel Firewall — Auto-generated by Lytso Canopy\n")
        sb.append("# Reapplies atomic IPv4 + IPv6 netfilter rules at boot with live UID resolution.\n\n")
        sb.append("CHAIN=$FW_CHAIN\n")
        sb.append("for _i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do\n")
        sb.append("  iptables -w 5 -S OUTPUT >/dev/null 2>&1 && break\n")
        sb.append("  sleep 2\n")
        sb.append("done\n\n")
        sb.append("resolve_uid() {\n")
        sb.append("  local u=\"\$1\" pkg=\"\$2\" fb=\"\$3\"\n")
        sb.append("  if [ -n \"\$pkg\" ] && [ -r /data/system/packages.list ]; then\n")
        sb.append("    local base=\$(grep -m1 \"^\${pkg} \" /data/system/packages.list | cut -d' ' -f2)\n")
        sb.append("    if [ -n \"\$base\" ]; then\n")
        sb.append("      echo \$((u * 100000 + base))\n")
        sb.append("      return\n")
        sb.append("    fi\n")
        sb.append("  fi\n")
        sb.append("  echo \"\$fb\"\n")
        sb.append("}\n\n")
        sb.append("emit_rules() {\n")
        sb.append("  local v6=\"\$1\" icmp=\"\$2\"\n")
        sb.append("  echo '*filter'\n")
        sb.append("  echo \":\$CHAIN - [0:0]\"\n")
        sb.append("  echo \"-F \$CHAIN\"\n")
        if (workAirplane && workUserId > 0) {
            val uidStart = workUserId * 100000
            val uidEnd = uidStart + 99999
            sb.append("  echo \"-A \$CHAIN -p tcp -m owner --uid-owner $uidStart-$uidEnd -j REJECT --reject-with tcp-reset\"\n")
            sb.append("  echo \"-A \$CHAIN -m owner --uid-owner $uidStart-$uidEnd -j REJECT --reject-with \$icmp\"\n")
        }
        records.forEach { r ->
            sb.append("  UID_NOW=\$(resolve_uid ${r.userId} ${q(r.packageName)} ${r.lastUid})\n")
            sb.append("  if [ -n \"\$UID_NOW\" ] && [ \"\$UID_NOW\" -ge 0 ] 2>/dev/null; then\n")
            when (r.mode) {
                FirewallMode.BLOCK_ALL -> {
                    sb.append("    echo \"-A \$CHAIN -p tcp -m owner --uid-owner \$UID_NOW -j REJECT --reject-with tcp-reset\"\n")
                    sb.append("    echo \"-A \$CHAIN -m owner --uid-owner \$UID_NOW -j REJECT --reject-with \$icmp\"\n")
                }
                FirewallMode.BLOCK_WIFI -> {
                    WIFI_IFACES.forEach { iface ->
                        sb.append("    echo \"-A \$CHAIN -p tcp -o $iface -m owner --uid-owner \$UID_NOW -j REJECT --reject-with tcp-reset\"\n")
                        sb.append("    echo \"-A \$CHAIN -o $iface -m owner --uid-owner \$UID_NOW -j REJECT --reject-with \$icmp\"\n")
                    }
                }
                FirewallMode.BLOCK_CELLULAR -> {
                    CELL_IFACES.forEach { iface ->
                        sb.append("    echo \"-A \$CHAIN -p tcp -o $iface -m owner --uid-owner \$UID_NOW -j REJECT --reject-with tcp-reset\"\n")
                        sb.append("    echo \"-A \$CHAIN -o $iface -m owner --uid-owner \$UID_NOW -j REJECT --reject-with \$icmp\"\n")
                    }
                }
                FirewallMode.BLOCK_LAN -> {
                    sb.append("    if [ \"\$v6\" = \"1\" ]; then\n")
                    LAN_CIDRS_V6.forEach { cidr ->
                        sb.append("      echo \"-A \$CHAIN -p tcp -d $cidr -m owner --uid-owner \$UID_NOW -j REJECT --reject-with tcp-reset\"\n")
                        sb.append("      echo \"-A \$CHAIN -d $cidr -m owner --uid-owner \$UID_NOW -j REJECT --reject-with \$icmp\"\n")
                    }
                    sb.append("    else\n")
                    LAN_CIDRS_V4.forEach { cidr ->
                        sb.append("      echo \"-A \$CHAIN -p tcp -d $cidr -m owner --uid-owner \$UID_NOW -j REJECT --reject-with tcp-reset\"\n")
                        sb.append("      echo \"-A \$CHAIN -d $cidr -m owner --uid-owner \$UID_NOW -j REJECT --reject-with \$icmp\"\n")
                    }
                    sb.append("    fi\n")
                }
                FirewallMode.ALLOW -> Unit
            }
            sb.append("  fi\n")
        }
        sb.append("  echo 'COMMIT'\n")
        sb.append("}\n\n")
        sb.append("emit_rules 0 icmp-port-unreachable | iptables-restore --noflush -w 5\n")
        sb.append("while iptables -w 5 -D OUTPUT -j \$CHAIN 2>/dev/null; do :; done\n")
        sb.append("iptables -w 5 -I OUTPUT 1 -j \$CHAIN\n")
        sb.append("emit_rules 1 icmp6-port-unreachable | ip6tables-restore --noflush -w 5 2>/dev/null || true\n")
        sb.append("while ip6tables -w 5 -D OUTPUT -j \$CHAIN 2>/dev/null; do :; done\n")
        sb.append("ip6tables -w 5 -I OUTPUT 1 -j \$CHAIN 2>/dev/null || true\n")
        return sb.toString()
    }

    fun applyAllFirewallRules(): ShellResult = synchronized(firewallLock) {
        if (!isRootAvailable()) return@synchronized ShellResult(-1, "", "Root unavailable")

        val records = readFirewallRecords()
        val workAirplane = LocalStorageManager.getInstance().getBoolean(LocalStorageManager.PREF_WORK_AIRPLANE_MODE, false)
        val workUserId = getWorkUserId()

        // Resolve live UIDs from /data/system/packages.list so app reinstalls never stale-out rules
        val appIds = if (records.values.any { it.packageName.isNotBlank() }) loadPackageAppIds() else emptyMap()
        var recordsChanged = false
        val resolvedRules = mutableListOf<Pair<Int, FirewallMode>>()
        records.entries.toList().forEach { (k, rec) ->
            val liveUid = if (rec.packageName.isNotBlank() && appIds.containsKey(rec.packageName)) {
                rec.userId * 100000 + appIds[rec.packageName]!!
            } else {
                rec.lastUid
            }
            if (liveUid >= 0) {
                if (liveUid != rec.lastUid) {
                    records[k] = rec.copy(lastUid = liveUid)
                    recordsChanged = true
                }
                resolvedRules.add(liveUid to rec.mode)
            }
        }
        if (recordsChanged) {
            saveFirewallRecords(records)
        }

        val hasActiveRules = workAirplane || resolvedRules.isNotEmpty()
        val v4Restore = buildRestoreRules(false, workAirplane, workUserId, resolvedRules)
        val v6Restore = buildRestoreRules(true, workAirplane, workUserId, resolvedRules)

        val applyScript = buildString {
            append("set -e\n")
            // Atomic IPv4 restore with xtables wait lock (-w 5)
            append("iptables-restore --noflush -w 5 <<'CANOPY_V4_EOF'\n")
            append(v4Restore)
            append("CANOPY_V4_EOF\n")
            append("while iptables -w 5 -D OUTPUT -j $FW_CHAIN 2>/dev/null; do :; done\n")
            if (hasActiveRules) {
                append("iptables -w 5 -I OUTPUT 1 -j $FW_CHAIN\n")
            }

            // Atomic IPv6 restore (non-fatal if kernel disables ip6tables)
            append("if command -v ip6tables-restore >/dev/null 2>&1; then\n")
            append("  ip6tables-restore --noflush -w 5 <<'CANOPY_V6_EOF' || true\n")
            append(v6Restore)
            append("CANOPY_V6_EOF\n")
            append("  while ip6tables -w 5 -D OUTPUT -j $FW_CHAIN 2>/dev/null; do :; done\n")
            if (hasActiveRules) {
                append("  ip6tables -w 5 -I OUTPUT 1 -j $FW_CHAIN || true\n")
            }
            append("fi\n")

            // Persist early-boot script for Magisk / KernelSU / APatch / FolkPatch
            append("if [ -d /data/adb/service.d ]; then\n")
            if (hasActiveRules) {
                append("  cat <<'CANOPY_BOOT_EOF' > $BOOT_SCRIPT_PATH\n")
                append(buildBootPersistenceScript(workAirplane, workUserId, records.values))
                append("CANOPY_BOOT_EOF\n")
                append("  chmod 755 $BOOT_SCRIPT_PATH\n")
            } else {
                append("  rm -f $BOOT_SCRIPT_PATH\n")
            }
            append("fi\n")
        }

        val applyRes = exec(applyScript, timeoutSec = 25, requireRoot = true)
        if (!applyRes.ok) {
            return@synchronized ShellResult(
                applyRes.exitCode,
                applyRes.stdout,
                "Atomic iptables-restore failed: ${applyRes.stderr.ifBlank { applyRes.stdout }}"
            )
        }

        // Kernel readback verification: prove OUTPUT jumps to LYTSO_CANOPY_FW and every UID is in the kernel
        val verifyRes = exec(
            "iptables -w 5 -S OUTPUT | head -n 5; echo '---CHAIN---'; iptables -w 5 -S $FW_CHAIN",
            timeoutSec = 10,
            requireRoot = true
        )
        if (!verifyRes.ok) {
            return@synchronized ShellResult(1, verifyRes.stdout, "Firewall readback failed: ${verifyRes.stderr}")
        }
        val parts = verifyRes.stdout.split("---CHAIN---", limit = 2)
        val outHead = parts.getOrNull(0).orEmpty()
        val chainDump = parts.getOrNull(1).orEmpty()

        if (hasActiveRules) {
            if (!outHead.contains("-A OUTPUT -j $FW_CHAIN")) {
                return@synchronized ShellResult(1, verifyRes.stdout, "Verification failed: OUTPUT does not jump to $FW_CHAIN")
            }
            val missingUids = resolvedRules.map { it.first }.distinct().filter { uid ->
                !chainDump.contains("--uid-owner $uid ")
            }
            if (missingUids.isNotEmpty()) {
                return@synchronized ShellResult(1, verifyRes.stdout, "Verification failed: missing UID rules $missingUids")
            }
        }
        return@synchronized ShellResult(0, "verified (${resolvedRules.size} rules, airplane=$workAirplane)", "")
    }

    /**
     * Reads real blocked packet counters per UID directly from IPv4 + IPv6 kernel netfilter chains.
     */
    fun getFirewallBlockedPackets(): Map<Int, Long> {
        if (!isRootAvailable()) return emptyMap()
        val res = exec(
            "iptables -w 5 -L $FW_CHAIN -v -n -x 2>/dev/null; ip6tables -w 5 -L $FW_CHAIN -v -n -x 2>/dev/null",
            timeoutSec = 10,
            requireRoot = true
        )
        if (!res.ok && res.stdout.isBlank()) return emptyMap()
        val totals = HashMap<Int, Long>()
        val uidRegex = Regex("""owner UID match (\d+)\b""")
        res.stdout.lines().forEach { line ->
            val trimmed = line.trim()
            val m = uidRegex.find(trimmed) ?: return@forEach
            val uid = m.groupValues[1].toIntOrNull() ?: return@forEach
            val pkts = trimmed.split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: return@forEach
            totals[uid] = (totals[uid] ?: 0L) + pkts
        }
        return totals
    }

    // ==================== AppOps & Standby Buckets ====================

    val KEY_APP_OPS = listOf(
        "RUN_IN_BACKGROUND",
        "RUN_ANY_IN_BACKGROUND",
        "READ_CLIPBOARD",
        "WRITE_CLIPBOARD",
        "WAKE_LOCK",
        "START_FOREGROUND",
        "CAMERA",
        "RECORD_AUDIO",
        "COARSE_LOCATION",
        "FINE_LOCATION",
        "SYSTEM_ALERT_WINDOW",
        "BOOT_COMPLETED"
    )

    fun getAppOps(userId: Int, pkg: String): Map<String, String> {
        val res = exec("cmd appops get --user $userId ${q(pkg)}")
        val map = LinkedHashMap<String, String>()
        KEY_APP_OPS.forEach { map[it] = "default" }
        if (!res.ok) return map
        res.stdout.lines().forEach { line ->
            val trimmed = line.trim()
            val idx = trimmed.indexOf(':')
            if (idx > 0) {
                val op = trimmed.substring(0, idx).trim()
                val rest = trimmed.substring(idx + 1).trim().split(";")[0].trim()
                if (op in map) {
                    map[op] = rest
                }
            }
        }
        return map
    }

    fun setAppOp(userId: Int, pkg: String, op: String, mode: String): ShellResult {
        val res = exec("cmd appops set --user $userId ${q(pkg)} ${q(op)} ${q(mode)}")
        AuditLogManager.log("APPOPS", "U$userId", pkg, "$op -> $mode (${res.ok})")
        return res
    }

    /**
     * Grants both MANAGE_EXTERNAL_STORAGE and SYSTEM_ALERT_WINDOW to Shelter
     * in BOTH User 0 (Main) and the Work Profile user in one shot via Shizuku / ADB / Root.
     */
    fun grantFileShuttlePermissions(pkg: String = BuildConfig.APPLICATION_ID): ShellResult {
        val workUid = getWorkUserId()
        val cmd = buildString {
            append("appops set --user 0 ${q(pkg)} MANAGE_EXTERNAL_STORAGE allow; ")
            append("appops set --user 0 ${q(pkg)} SYSTEM_ALERT_WINDOW allow; ")
            append("appops set --user $workUid ${q(pkg)} MANAGE_EXTERNAL_STORAGE allow; ")
            append("appops set --user $workUid ${q(pkg)} SYSTEM_ALERT_WINDOW allow")
        }
        val res = exec(cmd)
        AuditLogManager.log("FILE_SHUTTLE", "U0+U$workUid", pkg, "Auto-granted File Shuttle AppOps (${res.ok})")
        return res
    }

    fun setStandbyBucket(userId: Int, pkg: String, bucket: String): ShellResult {
        val res = exec("am set-standby-bucket --user $userId ${q(pkg)} ${q(bucket)}")
        AuditLogManager.log("STANDBY", "U$userId", pkg, "Bucket -> $bucket (${res.ok})")
        return res
    }

    // ==================== Component Manager ====================

    fun listComponents(userId: Int, pkg: String): List<ComponentItem> {
        val res = exec("dumpsys package ${q(pkg)}", timeoutSec = 20)
        if (!res.ok) return emptyList()
        val disabledSet = mutableSetOf<String>()
        val comps = LinkedHashMap<String, ComponentItem>()

        var inUserBlock = false
        var section = ""
        val compRegex = Regex("""([a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+)""")

        res.stdout.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.startsWith("User $userId:")) {
                inUserBlock = true
            } else if (line.startsWith("User ") && !line.startsWith("User $userId:")) {
                inUserBlock = false
            }

            if (inUserBlock && line.startsWith("disabledComponents:")) {
                section = "DISABLED"
                return@forEach
            } else if (inUserBlock && section == "DISABLED") {
                if (line.contains(":") || line.isEmpty()) {
                    section = ""
                } else {
                    val full = if (line.contains("/")) line else "$pkg/$line"
                    disabledSet.add(full)
                }
            }

            when {
                line.startsWith("Activity Resolver Table:") -> section = "ACTIVITY"
                line.startsWith("Receiver Resolver Table:") -> section = "RECEIVER"
                line.startsWith("Service Resolver Table:") -> section = "SERVICE"
                line.startsWith("Registered ContentProviders:") -> section = "PROVIDER"
                line.startsWith("Permissions:") || line.startsWith("Packages:") -> section = ""
            }

            if (section in listOf("ACTIVITY", "RECEIVER", "SERVICE", "PROVIDER")) {
                val m = compRegex.find(line)
                if (m != null) {
                    val fullName = m.groupValues[1]
                    if (fullName.startsWith("$pkg/")) {
                        comps[fullName] = ComponentItem(section, fullName, true)
                    }
                }
            }
        }

        return comps.values.map { item ->
            val shortName = item.componentName.removePrefix("$pkg/")
            val isDisabled = disabledSet.contains(item.componentName) ||
                disabledSet.contains("$pkg/$shortName") ||
                disabledSet.contains(shortName)
            item.copy(enabled = !isDisabled)
        }.sortedWith(compareBy({ it.type }, { it.componentName }))
    }

    fun setComponentEnabled(userId: Int, componentName: String, enabled: Boolean): ShellResult {
        val cmd = if (enabled) "pm enable --user $userId ${q(componentName)}"
        else "pm disable --user $userId ${q(componentName)}"
        val res = exec(cmd)
        AuditLogManager.log("COMPONENT", "U$userId", componentName, "enabled=$enabled (${res.ok})")
        return res
    }

    // ==================== HTTP Proxy per Profile ====================

    fun setWorkProfileProxy(userId: Int, hostPort: String): ShellResult {
        val value = hostPort.trim().ifBlank { ":0" }
        LocalStorageManager.getInstance().setString(LocalStorageManager.PREF_WORK_HTTP_PROXY, if (value == ":0") "" else value)
        val res = exec("settings put --user $userId global http_proxy ${q(value)}")
        AuditLogManager.log("PROXY", "U$userId", "-", "http_proxy=$value (${res.ok})")
        return res
    }

    // ==================== Live Kernel Telemetry ====================

    fun getRunningProcessesForUser(userId: Int): List<LiveProcessInfo> {
        val prefix = "u${userId}_"
        val res = exec("ps -A -o USER,PID,RSS,NAME")
        if (!res.ok) return emptyList()
        val out = mutableListOf<LiveProcessInfo>()
        res.stdout.lines().drop(1).forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 4 && parts[0].startsWith(prefix)) {
                out.add(
                    LiveProcessInfo(
                        user = parts[0],
                        pid = parts[1].toIntOrNull() ?: 0,
                        rssKb = parts[2].toLongOrNull() ?: 0L,
                        name = parts[3]
                    )
                )
            }
        }
        return out.sortedByDescending { it.rssKb }
    }

    fun getActiveSocketsForUser(userId: Int): List<LiveSocketInfo> {
        val uidMin = userId * 100000
        val uidMax = uidMin + 99999
        val out = mutableListOf<LiveSocketInfo>()
        val files = listOf(
            "TCP" to "/proc/net/tcp",
            "TCP6" to "/proc/net/tcp6",
            "UDP" to "/proc/net/udp",
            "UDP6" to "/proc/net/udp6"
        )
        files.forEach { (proto, path) ->
            val res = exec("cat $path 2>/dev/null || true")
            res.stdout.lines().drop(1).forEach { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 8) {
                    val uid = parts[7].toIntOrNull() ?: return@forEach
                    if (uid in uidMin..uidMax) {
                        val stateCode = parts[3]
                        val state = tcpStateName(stateCode)
                        if (proto.startsWith("TCP") && state == "LISTEN") return@forEach
                        out.add(
                            LiveSocketInfo(
                                proto = proto,
                                uid = uid,
                                localAddr = decodeHexSocket(parts[1], proto.endsWith("6")),
                                remoteAddr = decodeHexSocket(parts[2], proto.endsWith("6")),
                                state = state
                            )
                        )
                    }
                }
            }
        }
        return out
    }

    private fun tcpStateName(hex: String): String = when (hex.uppercase()) {
        "01" -> "ESTABLISHED"
        "02" -> "SYN_SENT"
        "03" -> "SYN_RECV"
        "04" -> "FIN_WAIT1"
        "05" -> "FIN_WAIT2"
        "06" -> "TIME_WAIT"
        "07" -> "CLOSE"
        "08" -> "CLOSE_WAIT"
        "0A" -> "LISTEN"
        else -> hex
    }

    private fun decodeHexSocket(hexAddrPort: String, isV6: Boolean): String {
        return try {
            val parts = hexAddrPort.split(":")
            if (parts.size != 2) return hexAddrPort
            val hexIp = parts[0]
            val port = parts[1].toInt(16)
            if (!isV6 && hexIp.length == 8) {
                val b = ByteArray(4)
                for (i in 0..3) {
                    b[3 - i] = hexIp.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
                "${InetAddress.getByAddress(b).hostAddress}:$port"
            } else if (isV6 && hexIp.length == 32) {
                val b = ByteArray(16)
                for (w in 0..3) {
                    val word = hexIp.substring(w * 8, w * 8 + 8)
                    for (i in 0..3) {
                        b[w * 4 + (3 - i)] = word.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                    }
                }
                "[${InetAddress.getByAddress(b).hostAddress}]:$port"
            } else {
                "$hexIp:$port"
            }
        } catch (_: Exception) {
            hexAddrPort
        }
    }
}
