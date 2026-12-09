package net.typeblog.shelter.util

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

enum class DeviceAccessMode(val key: String, val label: String) {
    STANDARD("standard", "DPM"),
    ADB("adb", "ADB"),
    SHIZUKU("shizuku", "Shizuku"),
    ROOT("root", "Root");

    companion object {
        fun of(key: String?): DeviceAccessMode =
            values().firstOrNull { it.key == key } ?: STANDARD
    }
}

enum class RootCheckState {
    UNKNOWN, CHECKING, GRANTED, DENIED, NO_SU
}

data class PrivilegeSnapshot(
    val mode: DeviceAccessMode = DeviceAccessMode.STANDARD,
    val rootEnabled: Boolean = true,
    val rootCheck: RootCheckState = RootCheckState.UNKNOWN,
    val suPath: String = "",
    val rootMessage: String = "",
    val adbReady: Boolean = false,
    val adbDetail: String = "",
    val shizukuStatus: ShizukuShell.Status = ShizukuShell.Status()
) {
    val hasRootAccess: Boolean
        get() = when (mode) {
            DeviceAccessMode.ROOT -> rootEnabled && rootCheck == RootCheckState.GRANTED
            DeviceAccessMode.SHIZUKU -> shizukuStatus.isRootUid
            else -> false
        }

    val hasShellAccess: Boolean
        get() = when (mode) {
            DeviceAccessMode.ROOT -> rootEnabled && rootCheck == RootCheckState.GRANTED
            DeviceAccessMode.SHIZUKU -> shizukuStatus.ready
            DeviceAccessMode.ADB -> adbReady
            DeviceAccessMode.STANDARD -> false
        }

    val badgeLabel: String
        get() = when (mode) {
            DeviceAccessMode.STANDARD -> "DPM Active"
            DeviceAccessMode.ADB -> if (adbReady) "Connected" else "Setup needed"
            DeviceAccessMode.SHIZUKU -> when {
                shizukuStatus.ready -> if (shizukuStatus.isRootUid) "Active (Root)" else "Ready (Shell)"
                shizukuStatus.running -> "Grant needed"
                else -> "Setup needed"
            }
            DeviceAccessMode.ROOT -> when {
                rootCheck == RootCheckState.GRANTED && rootEnabled -> "Active"
                rootCheck == RootCheckState.GRANTED -> "Locked out"
                rootCheck == RootCheckState.CHECKING -> "Checking..."
                else -> "Not granted"
            }
        }

    val isModeHealthy: Boolean
        get() = when (mode) {
            DeviceAccessMode.STANDARD -> true
            DeviceAccessMode.ADB -> adbReady
            DeviceAccessMode.SHIZUKU -> shizukuStatus.ready
            DeviceAccessMode.ROOT -> rootEnabled && rootCheck == RootCheckState.GRANTED
        }
}

/**
 * Unified Device Access & Privilege Manager (modeled after LytsoCoder).
 * Routes privileged commands cleanly across Root (su), Shizuku, or ADB,
 * and exposes exact capability flags so the UI ONLY shows tools the user can actually run.
 */
object PrivilegeManager {

    private const val PREF_MODE = "device_access_mode"
    private const val PREF_ALLOW_ROOT = "device_access_allow_root"
    private const val PREF_ROOT_GRANTED = "device_access_root_granted"
    private const val PREF_SU_PATH = "device_access_su_path"

    private val SU_CANDIDATES = listOf(
        "/debug_ramdisk/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su"
    )

    private val _state = MutableStateFlow(PrivilegeSnapshot())
    val state: StateFlow<PrivilegeSnapshot> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        ShizukuShell.init(ctx)

        val storage = LocalStorageManager.getInstance()
        val savedModeStr = storage.getString(PREF_MODE)
        val allowRoot = storage.getBoolean(PREF_ALLOW_ROOT, true)
        val savedRootGranted = storage.getBoolean(PREF_ROOT_GRANTED, false)
        val savedSuPath = storage.getString(PREF_SU_PATH, "") ?: ""

        // Smart initial default: never claim Root unless explicitly granted.
        // Prefer active Shizuku/Sui first, then saved granted Root, else Standard DPM.
        val initialMode = if (savedModeStr != null) {
            DeviceAccessMode.of(savedModeStr)
        } else {
            when {
                ShizukuShell.status.value.running || ShizukuShell.isInstalled(ctx) -> DeviceAccessMode.SHIZUKU
                savedRootGranted -> DeviceAccessMode.ROOT
                else -> DeviceAccessMode.STANDARD
            }
        }

        _state.value = PrivilegeSnapshot(
            mode = initialMode,
            rootEnabled = allowRoot,
            rootCheck = if (savedRootGranted) RootCheckState.GRANTED else RootCheckState.UNKNOWN,
            suPath = savedSuPath,
            shizukuStatus = ShizukuShell.status.value
        )
    }

    fun setMode(mode: DeviceAccessMode) {
        LocalStorageManager.getInstance().setString(PREF_MODE, mode.key)
        ShizukuShell.refresh()
        _state.value = _state.value.copy(
            mode = mode,
            shizukuStatus = ShizukuShell.status.value
        )
        AuditLogManager.log("ACCESS", "SYS", "-", "Access mode -> ${mode.label}")
    }

    fun setRootEnabled(enabled: Boolean) {
        LocalStorageManager.getInstance().setBoolean(PREF_ALLOW_ROOT, enabled)
        _state.value = _state.value.copy(rootEnabled = enabled)
        AuditLogManager.log("ACCESS", "SYS", "-", "Allow Root (su) = $enabled")
    }

    fun hasRootAccess(): Boolean {
        refreshShizukuQuick()
        return _state.value.hasRootAccess
    }

    fun hasShellAccess(): Boolean {
        refreshShizukuQuick()
        return _state.value.hasShellAccess
    }

    fun refreshShizukuQuick() {
        ShizukuShell.refresh()
        val sh = ShizukuShell.status.value
        if (sh != _state.value.shizukuStatus) {
            _state.value = _state.value.copy(shizukuStatus = sh)
        }
    }

    fun findSuCandidates(): List<String> =
        SU_CANDIDATES.filter { path ->
            val f = File(path)
            f.exists() && !f.isDirectory
        }

    fun resolveSuBinary(): String {
        val current = _state.value.suPath
        if (current.isNotBlank() && File(current).let { it.exists() && !it.isDirectory }) return current
        return findSuCandidates().firstOrNull() ?: "su"
    }

    fun checkRootSync(): RootCheckState {
        _state.value = _state.value.copy(rootCheck = RootCheckState.CHECKING)
        val candidates = findSuCandidates().ifEmpty { listOf("su") }
        var finalCheck = RootCheckState.NO_SU
        var finalPath = ""
        var finalMsg = "su binary not found (Magisk / KernelSU / APatch)"

        for (suBin in candidates) {
            try {
                val proc = ProcessBuilder(suBin, "-c", "id -u").redirectErrorStream(true).start()
                proc.outputStream.close()
                val ok = proc.waitFor(20, TimeUnit.SECONDS)
                val out = proc.inputStream.bufferedReader().readText().trim()
                if (!ok) {
                    proc.destroyForcibly()
                    finalCheck = RootCheckState.DENIED
                    finalPath = suBin
                    finalMsg = "Timed out waiting for root manager prompt"
                } else if (proc.exitValue() == 0 && out.lines().lastOrNull()?.trim() == "0") {
                    finalCheck = RootCheckState.GRANTED
                    finalPath = suBin
                    finalMsg = "Verified root (uid=0)"
                    break
                } else {
                    finalCheck = RootCheckState.DENIED
                    finalPath = suBin
                    finalMsg = out.ifBlank { "Root denied (exit ${proc.exitValue()})" }.take(200)
                }
            } catch (_: Exception) {
                finalCheck = RootCheckState.NO_SU
            }
        }

        val storage = LocalStorageManager.getInstance()
        storage.setBoolean(PREF_ROOT_GRANTED, finalCheck == RootCheckState.GRANTED)
        storage.setString(PREF_SU_PATH, finalPath)

        _state.value = _state.value.copy(
            rootCheck = finalCheck,
            suPath = finalPath,
            rootMessage = finalMsg
        )
        return finalCheck
    }

    fun checkAdbSync(): Boolean {
        // Check if local adb binary is connected OR WRITE_SECURE_SETTINGS was granted via ADB
        val ctx = appContext
        val hasSecureSettings = ctx != null &&
            ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

        val adbRes = execDirect(listOf("adb", "shell", "id"), timeoutSec = 5)
        val adbConnected = adbRes.ok && adbRes.stdout.contains("uid=")

        val detail = when {
            adbConnected -> "ADB shell active (${adbRes.stdout.lines().firstOrNull()?.take(48) ?: "connected"})"
            hasSecureSettings -> "ADB WRITE_SECURE_SETTINGS granted (connect Wireless ADB or Shizuku for shell)"
            else -> "No active local ADB session. Pair via Wireless Debugging or switch to Shizuku / Root."
        }
        _state.value = _state.value.copy(
            adbReady = adbConnected,
            adbDetail = detail
        )
        return adbConnected
    }

    fun recheckCurrentMode(): PrivilegeSnapshot {
        refreshShizukuQuick()
        when (_state.value.mode) {
            DeviceAccessMode.ROOT -> checkRootSync()
            DeviceAccessMode.SHIZUKU -> {
                ShizukuShell.refresh(forceReprobeUid = true)
                if (ShizukuShell.status.value.ready) {
                    runCatching { ShizukuShell.queryHelperUidSync() }
                }
                refreshShizukuQuick()
            }
            DeviceAccessMode.ADB -> checkAdbSync()
            DeviceAccessMode.STANDARD -> Unit
        }
        return _state.value
    }

    fun testIdentity(): ShellResult = when (_state.value.mode) {
        DeviceAccessMode.STANDARD -> ShellResult(0, "DPM Profile Owner (no shell required)", "")
        DeviceAccessMode.ROOT -> {
            if (!_state.value.rootEnabled) ShellResult(-1, "", "Root toggle is OFF (0ms lockout active)")
            else execRootRaw("id", timeoutSec = 10)
        }
        DeviceAccessMode.SHIZUKU -> ShizukuShell.exec("id", timeoutSec = 10)
        DeviceAccessMode.ADB -> execDirect(listOf("adb", "shell", "id"), timeoutSec = 10)
    }

    /**
     * Executes a shell command through the currently active privilege mode:
     * - ROOT -> verified `su -c` (only when `rootEnabled == true`)
     * - SHIZUKU -> Shizuku UserService (UID 2000 shell or UID 0 root)
     * - ADB -> `adb shell`
     * - STANDARD -> denied cleanly (never silently pops su!)
     */
    fun exec(cmd: String, timeoutSec: Long = 15, requireRoot: Boolean = false): ShellResult {
        val snap = _state.value
        if (requireRoot && !snap.hasRootAccess) {
            return ShellResult(-1, "", "Requires Root (UID 0)")
        }
        return when (snap.mode) {
            DeviceAccessMode.ROOT -> {
                if (!snap.rootEnabled || snap.rootCheck != RootCheckState.GRANTED) {
                    ShellResult(-1, "", "Root is disabled or not granted")
                } else {
                    execRootRaw(cmd, timeoutSec)
                }
            }
            DeviceAccessMode.SHIZUKU -> {
                ShizukuShell.refresh()
                if (!ShizukuShell.status.value.ready) {
                    ShellResult(-1, "", ShizukuShell.notReadyMessage() ?: "Shizuku not ready")
                } else {
                    ShizukuShell.exec(cmd, timeoutSec)
                }
            }
            DeviceAccessMode.ADB -> {
                if (!snap.adbReady) ShellResult(-1, "", "ADB shell not connected")
                else execDirect(listOf("adb", "shell", cmd), timeoutSec)
            }
            DeviceAccessMode.STANDARD -> ShellResult(-1, "", "Standard DPM mode (no shell access)")
        }
    }

    private fun execRootRaw(cmd: String, timeoutSec: Long): ShellResult =
        execDirect(listOf(resolveSuBinary(), "-c", cmd), timeoutSec)

    private fun execDirect(argv: List<String>, timeoutSec: Long): ShellResult {
        return try {
            val proc = ProcessBuilder(argv).start()
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val outThread = Thread {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { stdout.append(it).append('\n') }
                }
            }
            val errThread = Thread {
                BufferedReader(InputStreamReader(proc.errorStream)).useLines { lines ->
                    lines.forEach { stderr.append(it).append('\n') }
                }
            }
            outThread.start()
            errThread.start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return ShellResult(124, stdout.toString().trim(), "timeout")
            }
            outThread.join(1000)
            errThread.join(1000)
            ShellResult(proc.exitValue(), stdout.toString().trim(), stderr.toString().trim())
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "exec_error")
        }
    }
}
