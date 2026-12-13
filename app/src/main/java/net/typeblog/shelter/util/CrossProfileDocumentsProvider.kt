package net.typeblog.shelter.util

import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import net.typeblog.shelter.BuildConfig
import net.typeblog.shelter.R
import net.typeblog.shelter.services.FileShuttleService
import net.typeblog.shelter.services.IFileShuttleService
import net.typeblog.shelter.services.IFileShuttleServiceCallback
import net.typeblog.shelter.ui.DummyActivity
import java.io.Serializable

class CrossProfileDocumentsProvider : DocumentsProvider() {
    private var service: IFileShuttleService? = null
    private val handler = Handler(Looper.getMainLooper())
    private val releaseServiceTask = Runnable { service = null }
    private val lock = Object()

    private fun doBindService() {
        val ctx = context ?: return
        val intent = Intent(DummyActivity.START_FILE_SHUTTLE).apply {
            val extra = Bundle()
            extra.putBinder("callback", object : IFileShuttleServiceCallback.Stub() {
                override fun callback(s: IFileShuttleService?) {
                    service = s
                    synchronized(lock) { lock.notifyAll() }
                }
            })
            putExtra("extra", extra)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            Utility.transferIntentToProfile(ctx, intent)
        } catch (_: IllegalStateException) {
            intent.action = DummyActivity.START_FILE_SHUTTLE_2
            runCatching { Utility.transferIntentToProfile(ctx, intent) }.onFailure { return }
        }
        runCatching { ctx.startActivity(intent) }.onFailure { return }
        synchronized(lock) {
            try {
                lock.wait(4000)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun ensureServiceBound() {
        val s = service
        if (s == null) {
            doBindService()
            if (service == null) doBindService() // 1 automatic retry if profile just woke up
        } else {
            try {
                s.ping()
                handler.removeCallbacks(releaseServiceTask)
                handler.postDelayed(releaseServiceTask, FileShuttleService.TIMEOUT / 2)
            } catch (_: RemoteException) {
                service = null
                doBindService()
            }
        }
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<String>?): Cursor {
        val ctx = context!!
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(DocumentsContract.Root.COLUMN_ROOT_ID, DUMMY_ROOT)
            add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DUMMY_ROOT)
            add(DocumentsContract.Root.COLUMN_ICON, R.mipmap.ic_launcher_canopy)
            add(
                DocumentsContract.Root.COLUMN_TITLE,
                if (Utility.isProfileOwner(ctx)) ctx.getString(R.string.fragment_profile_main)
                else ctx.getString(R.string.fragment_profile_work)
            )
            add(
                DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                    DocumentsContract.Root.FLAG_LOCAL_ONLY or
                    DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
            )
        }
        return result
    }

    @Suppress("UNCHECKED_CAST")
    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor? {
        ensureServiceBound()
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val fileInfo = try {
            service?.loadFileMeta(documentId) as? Map<String, Serializable>
        } catch (_: RemoteException) {
            null
        } ?: return null
        includeFile(result, fileInfo)
        return result
    }

    @Suppress("UNCHECKED_CAST")
    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?
    ): Cursor? {
        ensureServiceBound()
        val files = try {
            service?.loadFiles(parentDocumentId) as? List<Map<String, Serializable>>
        } catch (_: RemoteException) {
            null
        } ?: return null
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        context?.contentResolver?.let {
            result.setNotificationUri(it, DocumentsContract.buildDocumentUri(AUTHORITY, parentDocumentId))
        }
        files.forEach { includeFile(result, it) }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor? {
        ensureServiceBound()
        return try {
            service?.openFile(documentId, mode)
        } catch (_: RemoteException) {
            null
        }
    }

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point,
        signal: CancellationSignal?
    ): AssetFileDescriptor? {
        ensureServiceBound()
        return try {
            val fd = service?.openThumbnail(documentId, sizeHint) ?: return null
            AssetFileDescriptor(fd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        } catch (_: RemoteException) {
            null
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String? {
        ensureServiceBound()
        return try {
            val ret = service?.createFile(parentDocumentId, mimeType, displayName)
            context?.contentResolver?.notifyChange(
                DocumentsContract.buildDocumentUri(AUTHORITY, parentDocumentId),
                null
            )
            ret
        } catch (_: RemoteException) {
            null
        }
    }

    override fun deleteDocument(documentId: String) {
        ensureServiceBound()
        try {
            val parent = service?.deleteFile(documentId) ?: return
            context?.contentResolver?.notifyChange(
                DocumentsContract.buildDocumentUri(AUTHORITY, parent),
                null
            )
        } catch (_: RemoteException) {
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        ensureServiceBound()
        return try {
            service?.isChildOf(parentDocumentId, documentId) ?: false
        } catch (_: RemoteException) {
            false
        }
    }

    private fun includeFile(cursor: MatrixCursor, fileInfo: Map<String, Serializable>) {
        val row = cursor.newRow()
        DEFAULT_DOCUMENT_PROJECTION.forEach { col -> row.add(col, fileInfo[col]) }
    }

    companion object {
        const val DUMMY_ROOT = "/canopy_storage_root/"
        private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.documents"
        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_FLAGS
        )
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
    }
}
