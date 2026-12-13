package net.typeblog.shelter.util

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import net.typeblog.shelter.BuildConfig
import net.typeblog.shelter.ui.CrashActivity
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

/**
 * Global Crash Catcher & Diagnostic Reporter (Lytso).
 * Captures uncaught crashes and non-fatal operational failures, persists the full
 * stacktrace to disk, and opens CrashActivity with 1-tap full log copy.
 */
object CrashHandler {

    private const val CRASH_FILE_NAME = "last_crash.log"

    @Volatile
    private var installed = false
    private var defaultHandler: Thread.UncaughtExceptionHandler? = null

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val report = buildReport(appCtx, "Uncaught Crash (${thread.name})", throwable)
                saveReport(appCtx, report)
                AuditLogManager.log(
                    "CRASH",
                    if (runCatching { Utility.isProfileOwner(appCtx) }.getOrDefault(false)) "WORK" else "MAIN",
                    thread.name,
                    "${throwable.javaClass.simpleName}: ${throwable.message ?: ""}"
                )
                launchCrashActivity(
                    appCtx,
                    title = "${throwable.javaClass.simpleName}",
                    summary = rootCauseSummary(throwable),
                    fullReport = report
                )
            } catch (_: Throwable) {
                defaultHandler?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            // Terminate the crashed process cleanly so Android doesn't hang
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }

    fun showNonFatalError(context: Context, title: String, throwable: Throwable) {
        val report = buildReport(context, title, throwable)
        saveReport(context, report)
        AuditLogManager.log("ERROR", "APP", title, rootCauseSummary(throwable))
        launchCrashActivity(
            context,
            title = title,
            summary = rootCauseSummary(throwable),
            fullReport = report
        )
    }

    fun launchCrashActivity(context: Context, title: String, summary: String, fullReport: String) {
        val intent = Intent(context.applicationContext, CrashActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(CrashActivity.EXTRA_TITLE, title)
            putExtra(CrashActivity.EXTRA_SUMMARY, summary)
            putExtra(CrashActivity.EXTRA_REPORT, fullReport)
        }
        context.applicationContext.startActivity(intent)
    }

    private fun crashFile(context: Context): File {
        val deDir = runCatching {
            context.applicationContext.createDeviceProtectedStorageContext().filesDir
        }.getOrElse { context.applicationContext.filesDir }
        return File(deDir, CRASH_FILE_NAME)
    }

    fun getLastCrashReport(context: Context): String? {
        val f = crashFile(context)
        return if (f.isFile && f.length() > 0) runCatching { f.readText() }.getOrNull() else null
    }

    fun clearLastCrashReport(context: Context) {
        runCatching { crashFile(context).delete() }
    }

    private fun saveReport(context: Context, report: String) {
        runCatching {
            crashFile(context).writeText(report)
        }
    }

    private fun rootCauseSummary(t: Throwable): String {
        var cur: Throwable = t
        while (cur.cause != null && cur.cause !== cur) {
            cur = cur.cause!!
        }
        return "${cur.javaClass.simpleName}: ${cur.message ?: "(no message)"}"
    }

    fun buildReport(context: Context, title: String, throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val isOwner = runCatching { Utility.isProfileOwner(context) }.getOrDefault(false)
        val priv = runCatching { PrivilegeManager.state.value }.getOrNull()
        val locales = context.resources.configuration.locales.toLanguageTags()

        return buildString {
            append("=== CANOPY (LYTSO) DIAGNOSTIC REPORT ===\n")
            append("Timestamp : $ts\n")
            append("Event     : $title\n")
            append("Root Cause: ${rootCauseSummary(throwable)}\n")
            append("Version   : ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
            append("Android   : ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
            append("Device    : ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})\n")
            append("Locales   : $locales\n")
            append("Profile   : ${if (isOwner) "Work Profile (Profile Owner)" else "Main Profile"}\n")
            if (priv != null) {
                append("Access    : ${priv.mode.label} (${priv.badgeLabel}) | shell=${priv.hasShellAccess} root=${priv.hasRootAccess}\n")
            }
            append("\n--- STACKTRACE ---\n")
            append(sw.toString())
        }
    }
}
