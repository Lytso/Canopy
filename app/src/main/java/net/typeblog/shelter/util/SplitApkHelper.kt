package net.typeblog.shelter.util

import android.content.Context
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Supports single .apk as well as Split APK bundles (.apks, .xapk, .apkm, .zip)
 * plus extracting base+split APKs from installed apps.
 */
object SplitApkHelper {

    fun isArchiveBundle(fileName: String?): Boolean {
        val lower = fileName?.lowercase() ?: return false
        return lower.endsWith(".apks") || lower.endsWith(".xapk") ||
            lower.endsWith(".apkm") || lower.endsWith(".zip")
    }

    fun writeUriToPackageInstallerSession(
        context: Context,
        uri: Uri,
        fileName: String?,
        splitApkPaths: Array<String>?,
        session: PackageInstaller.Session
    ): Int {
        var written = 0
        if (isArchiveBundle(fileName)) {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.lowercase().endsWith(".apk")) {
                            val entryName = "${UUID.randomUUID()}.apk"
                            val size = if (entry.size > 0) entry.size else -1L
                            session.openWrite(entryName, 0, size).use { os ->
                                Utility.pipe(zis, os)
                                session.fsync(os)
                            }
                            written++
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        } else {
            val uris = mutableListOf(uri)
            splitApkPaths?.forEach { path ->
                uris.add(Uri.fromFile(File(path)))
            }
            for (u in uris) {
                context.contentResolver.openInputStream(u)?.use { input ->
                    val len = try { input.available().toLong().takeIf { it > 0 } ?: -1L } catch (_: Exception) { -1L }
                    session.openWrite("${UUID.randomUUID()}.apk", 0, len).use { os ->
                        Utility.pipe(input, os)
                        session.fsync(os)
                    }
                    written++
                }
            }
        }
        return written
    }

    fun extractBundleToCache(context: Context, uri: Uri, fileName: String?): List<File> {
        val outDir = File(context.cacheDir, "apk_stage_${System.currentTimeMillis()}").apply { mkdirs() }
        val result = mutableListOf<File>()
        if (isArchiveBundle(fileName)) {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    var idx = 0
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.lowercase().endsWith(".apk")) {
                            val outFile = File(outDir, "split_${idx++}.apk")
                            FileOutputStream(outFile).use { fos -> Utility.pipe(zis, fos) }
                            result.add(outFile)
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        } else {
            val outFile = File(outDir, "base.apk")
            context.contentResolver.openInputStream(uri)?.use { input: InputStream ->
                FileOutputStream(outFile).use { fos -> Utility.pipe(input, fos) }
            }
            if (outFile.length() > 0) result.add(outFile)
        }
        return result
    }

    fun exportInstalledApp(app: ApplicationInfoWrapper): File? {
        return try {
            val exportDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ShelterExports"
            ).apply { mkdirs() }
            val splits = app.splitApks
            val safeName = app.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            if (splits.isNullOrEmpty()) {
                val out = File(exportDir, "$safeName.apk")
                FileInputStream(File(app.sourceDir)).use { fis ->
                    FileOutputStream(out).use { fos -> Utility.pipe(fis, fos) }
                }
                AuditLogManager.log("EXPORT_APK", "LOCAL", app.packageName, "Exported ${out.absolutePath}")
                out
            } else {
                val out = File(exportDir, "$safeName.apks")
                ZipOutputStream(FileOutputStream(out)).use { zos ->
                    val all = listOf(File(app.sourceDir)) + splits.map { File(it) }
                    all.forEach { file ->
                        if (file.exists()) {
                            zos.putNextEntry(ZipEntry(file.name))
                            FileInputStream(file).use { fis -> Utility.pipe(fis, zos) }
                            zos.closeEntry()
                        }
                    }
                }
                AuditLogManager.log("EXPORT_APK", "LOCAL", app.packageName, "Exported bundle ${out.absolutePath}")
                out
            }
        } catch (_: Exception) {
            null
        }
    }
}
