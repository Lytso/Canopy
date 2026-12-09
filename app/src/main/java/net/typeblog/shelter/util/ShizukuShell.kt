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
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shizuku bridge for Shelter (adapted from LytsoCoder).
 * Runs privileged commands via Shizuku UserService as shell (UID 2000) or root (UID 0).
 */
object ShizukuShell {
    const val PACKAGE = "moe.shizuku.privileged.api"
    const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"
    private const val PERMISSION_REQUEST = 4321

    data class Status(
        val installed: Boolean = false,
        val running: Boolean = false,
        val tooOld: Boolean = false,
        val granted: Boolean = false,
        val denied: Boolean = false,
        val uid: Int = -1,
        val version: Int = 0
    ) {
        val ready: Boolean get() = running && !tooOld && granted
        val isRootUid: Boolean get() = ready && uid == 0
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

    fun isInstalled(context: Context = appContext): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    fun refresh(denied: Boolean? = null) {
        if (!::appContext.isInitialized) return
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val tooOld = running && runCatching { Shizuku.isPreV11() }.getOrDefault(false)
        val usable = running && !tooOld
        val granted = usable && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        _status.value = Status(
            installed = isInstalled(),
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
        val launch = context.packageManager.getLaunchIntentForPackage(PACKAGE)
        val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun notReadyMessage(): String? {
        refresh()
        val s = _status.value
        return when {
            !s.installed -> "Shizuku is not installed."
            !s.running -> "Shizuku is installed but not running. Start it in the Shizuku app."
            s.tooOld -> "Shizuku v11+ is required."
            !s.granted -> "Permission not granted yet. Tap Grant Shizuku below."
            else -> null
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
                throw IllegalStateException("Shizuku helper did not respond within 15s")
            }
            errorRef.get()?.let { throw IllegalStateException("Shizuku bind failed: ${it.message}") }
            return resultRef.get() ?: throw IllegalStateException("Shizuku helper unavailable")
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
                    ?: return ShellResult(-1, "", "No pipes returned by Shizuku helper")
            } finally {
                data.recycle()
                reply.recycle()
            }

            // Close stdin immediately for non-interactive command
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(fds[0]).close() }

            val outBytes = ByteArrayOutputStream()
            val outLatch = CountDownLatch(1)
            val readerThread = Thread {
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
            }
            readerThread.start()

            val exitCodeRef = AtomicReference(-1)
            val statusLatch = CountDownLatch(1)
            val statusThread = Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(fds[2]).bufferedReader().use { br ->
                        exitCodeRef.set(br.readLine()?.trim()?.toIntOrNull() ?: -1)
                    }
                } catch (_: Exception) {
                } finally {
                    statusLatch.countDown()
                }
            }
            statusThread.start()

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
