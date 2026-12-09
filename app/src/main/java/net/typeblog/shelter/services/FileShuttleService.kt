package net.typeblog.shelter.services

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Point
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import net.typeblog.shelter.R
import net.typeblog.shelter.ShelterApplication
import net.typeblog.shelter.util.CrossProfileDocumentsProvider
import net.typeblog.shelter.util.Utility
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.Serializable

class FileShuttleService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val suicideTask = Runnable { suicide() }

    private val stub = object : IFileShuttleService.Stub() {
        override fun ping() {
            resetSuicideTask()
        }

        override fun loadFiles(path: String): MutableList<Map<String, Serializable>> {
            resetSuicideTask()
            val ret = ArrayList<Map<String, Serializable>>()
            val f = File(resolvePath(path))
            f.listFiles()?.forEach { child ->
                ret.add(loadFileMeta(child.path))
            }
            return ret
        }

        override fun loadFileMeta(path: String): MutableMap<String, Serializable> {
            resetSuicideTask()
            val f = File(resolvePath(path))
            val map = HashMap<String, Serializable>()
            map[DocumentsContract.Document.COLUMN_DOCUMENT_ID] = f.absolutePath
            map[DocumentsContract.Document.COLUMN_DISPLAY_NAME] =
                if (f == Environment.getExternalStorageDirectory()) getString(R.string.app_name) else f.name
            map[DocumentsContract.Document.COLUMN_SIZE] = f.length()
            map[DocumentsContract.Document.COLUMN_LAST_MODIFIED] = f.lastModified()

            if (f.isDirectory) {
                map[DocumentsContract.Document.COLUMN_MIME_TYPE] = DocumentsContract.Document.MIME_TYPE_DIR
                map[DocumentsContract.Document.COLUMN_FLAGS] =
                    DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE or DocumentsContract.Document.FLAG_SUPPORTS_DELETE
            } else {
                var mime = Utility.getFileExtension(f.absolutePath)?.let {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
                }
                var flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                    flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL
                }
                if (mime == null) mime = "application/unknown"
                map[DocumentsContract.Document.COLUMN_MIME_TYPE] = mime
                map[DocumentsContract.Document.COLUMN_FLAGS] = flags
            }
            return map
        }

        override fun openFile(path: String, mode: String): ParcelFileDescriptor? {
            resetSuicideTask()
            val f = File(resolvePath(path))
            val numericMode = ParcelFileDescriptor.parseMode(mode)
            return try {
                if ((numericMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0) {
                    ParcelFileDescriptor.open(f, numericMode, handler) {
                        val mime = Utility.getFileExtension(f.absolutePath)?.let {
                            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
                        }
                        notifyMediaScannerIfNecessary(f, mime)
                    }
                } else {
                    ParcelFileDescriptor.open(f, numericMode)
                }
            } catch (_: IOException) {
                null
            }
        }

        override fun openThumbnail(path: String, sizeHint: Point): ParcelFileDescriptor? {
            resetSuicideTask()
            val fullPath = resolvePath(path)
            val mime = Utility.getFileExtension(fullPath)?.let {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
            } ?: return null
            return when {
                mime.startsWith("image/") -> loadImageThumbnail(fullPath, sizeHint)
                mime.startsWith("video/") -> loadVideoThumbnail(fullPath)
                else -> null
            }
        }

        override fun createFile(path: String, mimeType: String?, displayName: String): String? {
            resetSuicideTask()
            var fullPath = "$path/$displayName"
            val isDirectory = DocumentsContract.Document.MIME_TYPE_DIR == mimeType
            val shouldAppend = mimeType != null && !isDirectory && mimeType != "application/octet-stream"
            if (shouldAppend) {
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                if (!ext.isNullOrBlank()) {
                    val extPart = ".$ext"
                    if (!fullPath.endsWith(extPart)) fullPath += extPart
                }
            }
            val f = File(resolvePath(fullPath))
            try {
                if ((isDirectory && !f.mkdir()) || (!isDirectory && !f.createNewFile())) return null
            } catch (_: IOException) {
                return null
            }
            notifyMediaScannerIfNecessary(f, mimeType)
            return f.absolutePath
        }

        override fun deleteFile(path: String): String {
            resetSuicideTask()
            val f = File(resolvePath(path))
            f.delete()
            return f.parentFile?.absolutePath ?: ""
        }

        override fun isChildOf(parent: String, child: String): Boolean {
            val parentFile = File(resolvePath(parent))
            val childFile = File(resolvePath(child))
            var parentPath = parentFile.absolutePath
            if (!parentPath.endsWith("/")) parentPath += "/"
            return parentFile.exists() && parentFile.isDirectory &&
                childFile.exists() && childFile.absolutePath.startsWith(parentPath)
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        resetSuicideTask()
        return stub
    }

    private fun resolvePath(path: String): String =
        if (path.startsWith(CrossProfileDocumentsProvider.DUMMY_ROOT)) {
            path.replaceFirst(
                CrossProfileDocumentsProvider.DUMMY_ROOT,
                Environment.getExternalStorageDirectory().absolutePath
            )
        } else path

    private fun resetSuicideTask() {
        handler.removeCallbacks(suicideTask)
        handler.postDelayed(suicideTask, TIMEOUT)
    }

    private fun suicide() {
        handler.removeCallbacks(suicideTask)
        (application as ShelterApplication).unbindFileShuttleService()
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun loadImageThumbnail(fullPath: String, sizeHint: Point): ParcelFileDescriptor? {
        val id = Utility.getMediaStoreId(this, fullPath)
        if (id == -1) return loadBitmapThumbnail(fullPath, sizeHint)
        var result = MediaStore.Images.Thumbnails.queryMiniThumbnail(
            contentResolver, id.toLong(), MediaStore.Images.Thumbnails.MINI_KIND, null
        )
        if (result == null || result.count == 0) {
            result?.close()
            MediaStore.Images.Thumbnails.getThumbnail(
                contentResolver, id.toLong(), MediaStore.Images.Thumbnails.MINI_KIND, null
            )
            result = MediaStore.Images.Thumbnails.queryMiniThumbnail(
                contentResolver, id.toLong(), MediaStore.Images.Thumbnails.MINI_KIND, null
            )
        }
        return result?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(MediaStore.Images.Thumbnails.DATA)
                if (idx >= 0) {
                    try {
                        contentResolver.openFileDescriptor(Uri.fromFile(File(cursor.getString(idx))), "r")
                    } catch (_: FileNotFoundException) {
                        null
                    }
                } else null
            } else {
                loadBitmapThumbnail(fullPath, sizeHint)
            }
        } ?: loadBitmapThumbnail(fullPath, sizeHint)
    }

    @Suppress("DEPRECATION")
    private fun loadVideoThumbnail(fullPath: String): ParcelFileDescriptor? {
        val bmp = ThumbnailUtils.createVideoThumbnail(fullPath, MediaStore.Video.Thumbnails.MINI_KIND) ?: return null
        return bitmapToFd(bmp)
    }

    private fun loadBitmapThumbnail(path: String, sizeHint: Point): ParcelFileDescriptor? {
        val bmp = Utility.decodeSampledBitmap(path, sizeHint.x, sizeHint.y) ?: return null
        return bitmapToFd(bmp)
    }

    private fun bitmapToFd(bmp: Bitmap): ParcelFileDescriptor? {
        val pair = try {
            ParcelFileDescriptor.createPipe()
        } catch (_: IOException) {
            return null
        }
        Thread {
            try {
                FileOutputStream(pair[1].fileDescriptor).use { os ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                    os.flush()
                }
            } catch (_: IOException) {
            } finally {
                runCatching { pair[1].close() }
                bmp.recycle()
            }
        }.start()
        return pair[0]
    }

    @Suppress("DEPRECATION")
    private fun notifyMediaScannerIfNecessary(f: File, mimeType: String?) {
        if (mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))) {
            sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(f)))
        }
    }

    companion object {
        const val TIMEOUT = 10000L
    }
}
