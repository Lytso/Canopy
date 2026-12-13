package net.typeblog.shelter.util

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import net.typeblog.shelter.BuildConfig
import java.io.FileNotFoundException

class FileProviderProxy : FileProvider() {
    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val path = uri.path
        val proxy = currentProxy
        if (path != null && path.startsWith(FORWARD_PATH_PREFIX) && proxy != null) {
            return proxy.open(mode) ?: throw FileNotFoundException("Forwarded FD unavailable")
        }
        return super.openFile(uri, mode)
    }

    companion object {
        private const val AUTHORITY_NAME = "${BuildConfig.APPLICATION_ID}.files"
        private const val FORWARD_PATH_PREFIX = "/forward/"

        @Volatile
        private var currentProxy: UriForwardProxy? = null

        fun setUriForwardProxy(proxy: UriForwardProxy, suffix: String): Uri {
            currentProxy = proxy
            return Uri.parse("content://$AUTHORITY_NAME${FORWARD_PATH_PREFIX}temp.$suffix")
        }

        fun clearForwardProxy() {
            currentProxy = null
        }
    }
}
