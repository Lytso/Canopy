package net.typeblog.shelter.util

import android.os.Binder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Self-contained Shizuku UserService (Lytso).
 * Runs inside Shizuku's privileged process (UID 2000 shell or UID 0 root)
 * and streams command I/O + exit status across binder pipes.
 */
class ShelterShellService : Binder() {

    private class Running(val process: java.lang.Process) {
        @Volatile var pid: Int = -1
    }

    private val running = ConcurrentHashMap<Int, Running>()
    private val nextId = AtomicInteger(1)

    init {
        attachInterface(null, DESCRIPTOR)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TRANSACTION_DESTROY -> {
                running.values.forEach { kill(it) }
                exitProcess(0)
            }
            TRANSACTION_RUN -> {
                data.enforceInterface(DESCRIPTOR)
                val script = data.readString().orEmpty()
                try {
                    val (id, fds) = start(script)
                    reply?.writeNoException()
                    reply?.writeInt(id)
                    reply?.writeTypedArray(fds, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                } catch (e: Exception) {
                    reply?.writeException(IllegalStateException(e.message ?: e.javaClass.simpleName))
                }
                return true
            }
            TRANSACTION_KILL -> {
                data.enforceInterface(DESCRIPTOR)
                running.remove(data.readInt())?.let { kill(it) }
                reply?.writeNoException()
                return true
            }
            TRANSACTION_PING -> {
                data.enforceInterface(DESCRIPTOR)
                reply?.writeNoException()
                reply?.writeInt(Process.myUid())
                return true
            }
            TRANSACTION_SET_QUIET_MODE -> {
                data.enforceInterface(DESCRIPTOR)
                val userId = data.readInt()
                val enableQuiet = data.readInt() != 0
                val ok = requestQuietModeViaBinder(userId, enableQuiet)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun start(script: String): Pair<Int, Array<ParcelFileDescriptor>> {
        val process = ProcessBuilder("/system/bin/sh", "-c", "echo \$\$\n$script")
            .redirectErrorStream(true)
            .start()
        val run = Running(process)
        val id = nextId.getAndIncrement()
        running[id] = run
        val input = ParcelFileDescriptor.createPipe()
        val output = ParcelFileDescriptor.createPipe()
        val status = ParcelFileDescriptor.createPipe()

        thread(name = "shelter-shizuku-in-$id", isDaemon = true) {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(input[0]).use { it.copyTo(process.outputStream) }
            } catch (_: Exception) {
            } finally {
                runCatching { process.outputStream.close() }
            }
        }

        thread(name = "shelter-shizuku-out-$id", isDaemon = true) {
            val stream = process.inputStream
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output[1]).use { out ->
                    val first = readFirstLine(stream)
                    val pid = first.trim().toIntOrNull()
                    if (pid != null) run.pid = pid
                    else if (first.isNotEmpty()) out.write((first + "\n").toByteArray())
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        out.flush()
                    }
                }
            } catch (_: Exception) {
                kill(run)
            }
            val exit = runCatching { process.waitFor() }.getOrDefault(-1)
            running.remove(id)
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(status[1]).use {
                    it.write("$exit\n".toByteArray())
                }
            }
        }
        return id to arrayOf(input[1], output[0], status[0])
    }

    private fun kill(run: Running) {
        val pid = run.pid
        if (pid > 0) {
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("/system/bin/sh", "-c", "pkill -9 -P $pid; kill -9 $pid"))
                    .waitFor()
            }
        }
        runCatching { run.process.destroy() }
    }

    private fun requestQuietModeViaBinder(userId: Int, enableQuiet: Boolean): Boolean {
        return try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            val userBinder = getService.invoke(null, "user") as? android.os.IBinder ?: return false
            val stub = Class.forName("android.os.IUserManager\$Stub")
            val ium = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, userBinder) ?: return false
            val callingPkg = if (Process.myUid() == 0) "android" else "com.android.shell"
            val methods = ium.javaClass.methods.filter { it.name == "requestQuietModeEnabled" }
            for (m in methods) {
                val p = m.parameterTypes
                val res = when (p.size) {
                    5 -> m.invoke(ium, callingPkg, enableQuiet, userId, null, 0)
                    4 -> m.invoke(ium, callingPkg, enableQuiet, userId, null)
                    else -> continue
                }
                if (res is Boolean) return res
                return true
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val DESCRIPTOR = "net.typeblog.shelter.util.ShelterShellService"
        const val TRANSACTION_DESTROY = 16777115
        const val TRANSACTION_RUN = FIRST_CALL_TRANSACTION + 1
        const val TRANSACTION_KILL = FIRST_CALL_TRANSACTION + 2
        const val TRANSACTION_PING = FIRST_CALL_TRANSACTION + 3
        const val TRANSACTION_SET_QUIET_MODE = FIRST_CALL_TRANSACTION + 4

        fun readFirstLine(stream: InputStream): String {
            val line = ByteArrayOutputStream()
            while (line.size() < 32) {
                val b = stream.read()
                if (b < 0 || b == '\n'.code) break
                line.write(b)
            }
            return String(line.toByteArray(), Charsets.UTF_8)
        }
    }
}
