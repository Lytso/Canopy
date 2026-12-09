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
import java.util.concurrent.atomic.AtomicReference

/**
 * Unified Shizuku & Sui (FolkPatch / Magisk-Sui) bridge for Shelter.
 * Works natively both with the standalone Shizuku app AND with built-in Sui providers
 * like FolkPatch (me.yuki.folk) where moe.shizuku.privileged.api is NOT installed.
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
        val uid: Int = -1,
        val version: Int = 0
    ) {
        val ready: Boolean get() = running && !tooOld && granted
        val isRootUid: Boolean get() = ready && uid == 0
        val providerLabel: String
            get() = when {
                folkPatchInstalled && (isSui || (running && !shizukuAppInstalled)) -> "FolkPatch (Sui)"
                isSui || (running && !shizukuAppInstalled) -> "Sui"
                shizukuAppInstalled -> "Shizuku"
                folkPatchInstalled -> "FolkPatch"
                else -> "Shizuku / Sui"
            }
        val userLabel: String
            get() = when (uid) {
                0 -> "root (uid 0)"
                2000 -> "shell (uid 2000)"
                -1 -> "unknown"
                else -> "uid $uid"
            }
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private lateinit var appContext: Context
    private val bindLock = Any()
    @Volatile private var serviceBinder: IBinder? = null
    private var connection: ServiceConnection? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        // Proactively handshake with built-in Sui (FolkPatch / Magisk-Sui) before checking Shizuku
        runCatching { Sui.init(appContext.packageName) }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky { refresh() }
            Shizuku.addBinderDeadListener {
                serviceBinder = null
                refresh()
            }
            Shizuku.addRequestPermissionResultListener { requestCode, result ->
                if (requestCode == PERMISSION_REQUEST) {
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

    fun refresh(denied: Boolean? = null) {
        if (!::appContext.isInitialized) return
        // Retry Sui handshake if binder isn't live yet (e.g. user just toggled Sui in FolkPatch)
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

        _status.value = Status(
            installed = running || isSui || shizukuApk || folkPatch,
            shizukuAppInstalled = shizukuApk,
            folkPatchInstalled = folkPatch,
            isSui = isSui,
            running = running,
            tooOld = tooOld,
            granted = granted,
            denied = !granted && (denied ?: _status.value.denied),
            uid = if (usable) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1,
            version = if (usable) runCatching { Shizuku.getVersion() }.getOrDefault(0) else 0
        )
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

    /**
     * Checks live binder FIRST so built-in Sui providers (FolkPatch / Magisk-Sui)
     * NEVER fail with "Shizuku is not installed" when the standalone APK isn't present.
     */
    fun notReadyMessage(): String? {
        refresh()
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
