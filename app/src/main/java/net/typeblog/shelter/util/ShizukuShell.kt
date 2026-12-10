package net.typeblog.shelter.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.typeblog.shelter.BuildConfig
import rikka.shizuku.Shizuku
import rikka.sui.Sui
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Unified Shizuku & Sui (FolkPatch / Magisk-Sui) bridge for Shelter.
 *
 * IMPORTANT: On Sui (including FolkPatch), Shizuku.getUid() returns the daemon's UID (0)
 * even when the user granted SHELL-only (UID 2000) to Shelter!
 * Therefore we ALWAYS probe the REAL effective UID inside our bound ShelterShellService
 * via TRANSACTION_PING (Process.myUid()), and NEVER assume UID 0 / Root unless confirmed.
 */
object ShizukuShell {
    const val PACKAGE = "moe.shizuku.privileged.api"
    const val FOLKPATCH_PACKAGE = "me.yuki.folk"
    const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"
    private const val PERMISSION_REQUEST = 4321

    data class Status(
        val installed: Boolean = false,
        val shizukuAppInstalled: Boolean = false,
        val folkPatchInstalled: Boolean = false,
        val isSui: Boolean = false,
        val running: Boolean = false,
        val tooOld: Boolean = false,
        val granted: Boolean = false,
        val denied: Boolean = false,
        /** Effective UID inside ShelterShellService: 2000 = shell, 0 = root, -1 = unknown. */
        val uid: Int = -1,
        val uidVerified: Boolean = false,
        val version: Int = 0
    ) {
        val ready: Boolean get() = running && !tooOld && granted
        /** ONLY true when the real UserService process itself confirmed UID 0! */
        val isRootUid: Boolean get() = ready && uidVerified && uid == 0
        val providerLabel: String
            get() = when {
                folkPatchInstalled && (isSui || (running && !shizukuAppInstalled)) -> "FolkPatch (Sui)"
                isSui || (running && !shizukuAppInstalled) -> "Sui"
                shizukuAppInstalled -> "Shizuku"
                folkPatchInstalled -> "FolkPatch"
                else -> "Shizuku / Sui"
            }
        val userLabel: String
            get() = when {
                uidVerified && uid == 0 -> "root (uid 0)"
                uidVerified && uid == 2000 -> "shell (uid 2000)"
                uidVerified && uid >= 0 -> "uid $uid"
                uid == 2000 -> "shell (uid 2000)"
                else -> "shell"
            }
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private lateinit var appContext: Context
    private val bindLock = Any()
    private val probingUid = AtomicBoolean(false)
    @Volatile private var serviceBinder: IBinder? = null
    @Volatile private var verifiedRealUid: Int = -1
    private var connection: ServiceConnection? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        runCatching { Sui.init(appContext.packageName) }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky {
                verifiedRealUid = -1
                refresh()
            }
            Shizuku.addBinderDeadListener {
                serviceBinder = null
                verifiedRealUid = -1
                refresh()
            }
            Shizuku.addRequestPermissionResultListener { requestCode, result ->
                if (requestCode == PERMISSION_REQUEST) {
                    verifiedRealUid = -1
                    refresh(denied = result != PackageManager.PERMISSION_GRANTED)
                }
            }
        }
        refresh()
    }

    fun isPackageInstalled(pkg: String, context: Context = appContext): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    fun isInstalled(context: Context = appContext): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false) ||
            runCatching { Sui.isSui() }.getOrDefault(false) ||
            isPackageInstalled(PACKAGE, context) ||
            isPackageInstalled(FOLKPATCH_PACKAGE, context)

    fun refresh(denied: Boolean? = null, forceReprobeUid: Boolean = false) {
        if (!::appContext.isInitialized) return
        var running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            runCatching { Sui.init(appContext.packageName) }
            running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        }
        val isSui = runCatching { Sui.isSui() }.getOrDefault(false)
        val shizukuApk = isPackageInstalled(PACKAGE)
        val folkPatch = isPackageInstalled(FOLKPATCH_PACKAGE)
        val tooOld = running && runCatching { Shizuku.isPreV11() }.getOrDefault(false)
        val usable = running && !tooOld
        val granted = usable && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!granted || forceReprobeUid) {
            if (forceReprobeUid) {
                // Unbind cached helper so FolkPatch's latest SHELL vs ROOT toggle takes effect immediately
                unbindHelperLocked()
            }
            verifiedRealUid = -1
        }

        val serverUid = if (usable) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        // On Sui / FolkPatch, NEVER treat serverUid==0 as root until verifiedRealUid confirms UID 0!
        val effectiveUid = when {
            verifiedRealUid >= 0 -> verifiedRealUid
            isSui || (running && !shizukuApk) -> 2000
            else -> serverUid
        }

        _status.value = Status(
            installed = running || isSui || shizukuApk || folkPatch,
            shizukuAppInstalled = shizukuApk,
            folkPatchInstalled = folkPatch,
            isSui = isSui,
            running = running,
            tooOld = tooOld,
            granted = granted,
            denied = !granted && (denied ?: _status.value.denied),
            uid = effectiveUid,
            uidVerified = verifiedRealUid >= 0,
            version = if (usable) runCatching { Shizuku.getVersion() }.getOrDefault(0) else 0
        )

        if (granted && verifiedRealUid < 0) {
            probeRealUidAsync()
        }
    }

    /** Probes the real effective UID inside ShelterShellService without blocking the UI thread. */
    fun probeRealUidAsync() {
        if (!probingUid.compareAndSet(false, true)) return
        Thread {
            try {
                val uid = queryHelperUidSync()
                if (uid >= 0) {
                    verifiedRealUid = uid
                    val cur = _status.value
                    _status.value = cur.copy(uid = uid, uidVerified = true)
                    PrivilegeManager.refreshShizukuQuick()
                }
            } catch (_: Exception) {
            } finally {
                probingUid.set(false)
            }
        }.start()
    }

    fun queryHelperUidSync(): Int {
        val binder = ensureHelperBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShelterShellService.DESCRIPTOR)
            binder.transact(ShelterShellService.TRANSACTION_PING, data, reply, 0)
            reply.readException()
            val uid = reply.readInt()
            if (uid >= 0) {
                verifiedRealUid = uid
                _status.value = _status.value.copy(uid = uid, uidVerified = true)
            }
            uid
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun setQuietMode(userId: Int, enableQuiet: Boolean): Boolean {
        return try {
            val binder = ensureHelperBinder()
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(ShelterShellService.DESCRIPTOR)
                data.writeInt(userId)
                data.writeInt(if (enableQuiet) 1 else 0)
                binder.transact(ShelterShellService.TRANSACTION_SET_QUIET_MODE, data, reply, 0)
                reply.readException()
                reply.readInt() != 0
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun unbindHelperLocked() {
        synchronized(bindLock) {
            val conn = connection
            connection = null
            serviceBinder = null
            if (conn != null) {
                runCatching { Shizuku.unbindUserService(serviceArgs(), conn, true) }
            }
        }
    }

    fun requestPermission(): Boolean {
        refresh(denied = false)
        val s = _status.value
        if (!s.running || s.tooOld) return false
        if (s.granted) return true
        return runCatching {
            Shizuku.requestPermission(PERMISSION_REQUEST)
            true
        }.getOrDefault(false)
    }

    fun openShizuku(context: Context) {
        val s = _status.value
        val targetPkg = when {
            s.folkPatchInstalled && (s.isSui || !s.shizukuAppInstalled) -> FOLKPATCH_PACKAGE
            s.shizukuAppInstalled -> PACKAGE
            s.folkPatchInstalled -> FOLKPATCH_PACKAGE
            else -> null
        }
        val launch = targetPkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
        val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun notReadyMessage(): String? {
        val s = _status.value
        return when {
            s.running && s.tooOld -> "Shizuku / Sui v11+ is required."
            s.running && !s.granted -> "Permission not granted yet. Allow Shelter in ${s.providerLabel} or tap Grant below."
            s.running -> null
            s.folkPatchInstalled -> "Sui service in FolkPatch is not running. Open FolkPatch and enable Shizuku/Sui."
            s.shizukuAppInstalled -> "Shizuku is installed but not running. Start it in the Shizuku app."
            else -> "No Shizuku or Sui provider detected."
        }
    }

    private fun serviceArgs(): Shizuku.UserServiceArgs {
        val updated = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShelterShellService::class.java.name)
        )
            .tag("shelter_shell")
            .processNameSuffix("shelter_shell")
            .daemon(false)
            .debuggable(BuildConfig.DEBUG)
            .version(((updated / 1000L) % Int.MAX_VALUE).toInt())
    }

    private fun ensureHelperBinder(): IBinder {
        synchronized(bindLock) {
            serviceBinder?.takeIf { it.pingBinder() }?.let { return it }
            notReadyMessage()?.let { throw IllegalStateException(it) }

            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<IBinder?>(null)
            val errorRef = AtomicReference<Throwable?>(null)

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder != null && binder.pingBinder()) {
                        serviceBinder = binder
                        resultRef.set(binder)
                        latch.countDown()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    serviceBinder = null
                }
            }
            connection = conn

            Handler(Looper.getMainLooper()).post {
                runCatching { Shizuku.bindUserService(serviceArgs(), conn) }
                    .onFailure { e ->
                        errorRef.set(e)
                        latch.countDown()
                    }
            }

            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw IllegalStateException("Shizuku/Sui helper did not respond within 15s")
            }
            errorRef.get()?.let { throw IllegalStateException("Shizuku/Sui bind failed: ${it.message}") }
            return resultRef.get() ?: throw IllegalStateException("Shizuku/Sui helper unavailable")
        }
    }

    fun exec(script: String, timeoutSec: Long = 15): ShellResult {
        return try {
            val binder = ensureHelperBinder()
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            val cmdId: Int
            val fds: Array<ParcelFileDescriptor>
            try {
                data.writeInterfaceToken(ShelterShellService.DESCRIPTOR)
                data.writeString(script)
                binder.transact(ShelterShellService.TRANSACTION_RUN, data, reply, 0)
                reply.readException()
                cmdId = reply.readInt()
                fds = reply.createTypedArray(ParcelFileDescriptor.CREATOR)
                    ?: return ShellResult(-1, "", "No pipes returned by Shizuku/Sui helper")
            } finally {
                data.recycle()
                reply.recycle()
            }

            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(fds[0]).close() }

            val outBytes = ByteArrayOutputStream()
            val outLatch = CountDownLatch(1)
            Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(fds[1]).use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            outBytes.write(buf, 0, n)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    outLatch.countDown()
                }
            }.start()

            val exitCodeRef = AtomicReference(-1)
            val statusLatch = CountDownLatch(1)
            Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(fds[2]).bufferedReader().use { br ->
                        exitCodeRef.set(br.readLine()?.trim()?.toIntOrNull() ?: -1)
                    }
                } catch (_: Exception) {
                } finally {
                    statusLatch.countDown()
                }
            }.start()

            val finished = statusLatch.await(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                killRemote(binder, cmdId)
                return ShellResult(124, outBytes.toString("UTF-8").trim(), "timeout")
            }
            outLatch.await(2, TimeUnit.SECONDS)
            val text = outBytes.toString("UTF-8").trim()
            val code = exitCodeRef.get()
            ShellResult(code, if (code == 0) text else "", if (code == 0) "" else text)
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "shizuku_exec_error")
        }
    }

    private fun killRemote(binder: IBinder, cmdId: Int) {
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        try {
            d.writeInterfaceToken(ShelterShellService.DESCRIPTOR)
            d.writeInt(cmdId)
            binder.transact(ShelterShellService.TRANSACTION_KILL, d, r, 0)
        } catch (_: Exception) {
        } finally {
            d.recycle()
            r.recycle()
        }
    }
}
