package net.typeblog.shelter.util

import android.app.Activity
import android.content.pm.PackageInstaller
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import net.typeblog.shelter.R

class InstallationProgressListener(
    private val activity: Activity,
    private val packageInstaller: PackageInstaller,
    private val targetSessionId: Int
) : PackageInstaller.SessionCallback() {

    private val dialog: AlertDialog
    private val progressBar: ProgressBar

    init {
        val layout = LayoutInflater.from(activity)
            .inflate(R.layout.progress_dialog, activity.window.decorView as ViewGroup, false)
        progressBar = layout.findViewById(R.id.progress)
        dialog = AlertDialog.Builder(activity)
            .setCancelable(false)
            .setTitle(R.string.app_installing)
            .setView(layout)
            .create()
        if (!activity.isFinishing && !activity.isDestroyed) {
            dialog.show()
        }
    }

    override fun onCreated(sessionId: Int) = Unit
    override fun onBadgingChanged(sessionId: Int) = Unit
    override fun onActiveChanged(sessionId: Int, active: Boolean) = Unit

    override fun onProgressChanged(sessionId: Int, progress: Float) {
        if (sessionId == targetSessionId) {
            progressBar.progress = (progress * 100).toInt().coerceIn(0, 100)
        }
    }

    override fun onFinished(sessionId: Int, success: Boolean) {
        if (sessionId != targetSessionId) return
        try {
            if (dialog.isShowing && !activity.isDestroyed) {
                dialog.dismiss()
            }
        } catch (_: Exception) {
        }
        try {
            packageInstaller.unregisterSessionCallback(this)
        } catch (_: Exception) {
        }
    }
}
