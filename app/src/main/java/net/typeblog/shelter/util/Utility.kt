package net.typeblog.shelter.util

import android.annotation.TargetApi
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import net.typeblog.shelter.R
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.ui.DummyActivity
import java.io.BufferedReader
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream

object Utility {
    private const val NOTIFICATION_CHANNEL_ID = "ShelterService"
    private const val NOTIFICATION_CHANNEL_IMPORTANT = "ShelterService-Important"

    fun isProfileOwner(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)
            .isProfileOwnerApp(context.packageName)

    fun transferIntentToProfile(context: Context, intent: Intent) {
        transferIntentToProfileUnsigned(context, intent)
        AuthenticationUtility.signIntent(intent)
    }

    fun transferIntentToProfileUnsigned(context: Context, intent: Intent) {
        val pm = context.packageManager
        val info = pm.queryIntentActivities(intent, 0)
        val match = info.firstOrNull { it.activityInfo.packageName != context.packageName }
            ?: throw IllegalStateException("Cannot find an intent in other profile")
        intent.component = ComponentName(match.activityInfo.packageName, match.activityInfo.name)
    }

    fun isWorkProfileAvailable(context: Context): Boolean {
        val storage = LocalStorageManager.getInstance()
        val intent = Intent(DummyActivity.TRY_START_SERVICE)
        return try {
            transferIntentToProfileUnsigned(context, intent)
            storage.setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, false)
            storage.setBoolean(LocalStorageManager.PREF_HAS_SETUP, true)
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    fun getWorkProfileHandle(context: Context): android.os.UserHandle? {
        val um = context.getSystemService(android.os.UserManager::class.java) ?: return null
        val myHandle = Process.myUserHandle()
        return um.userProfiles.firstOrNull { it != myHandle }
    }

    fun isWorkProfileQuietMode(context: Context): Boolean {
        val um = context.getSystemService(android.os.UserManager::class.java) ?: return false
        val work = getWorkProfileHandle(context) ?: return false
        return runCatching { um.isQuietModeEnabled(work) }.getOrDefault(false)
    }

    /**
     * Opens Android's native Work Profile control screen (where the system's Pause / Resume Work Apps toggle lives).
     */
    fun openWorkProfileSettings(context: Context): Boolean {
        val intents = listOf(
            Intent().apply {
                component = ComponentName("com.android.settings", "com.android.settings.Settings\$ManagedProfileSettingsActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(android.provider.Settings.ACTION_SYNC_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(android.provider.Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (i in intents) {
            if (runCatching { context.startActivity(i); true }.getOrDefault(false)) return true
        }
        return false
    }

    fun enforceWorkProfilePolicies(context: Context) {
        PolicyController.enforceAllWorkPolicies(context)
    }

    fun enforceUserRestrictions(context: Context) {
        PolicyController.enforceUserRestrictions(context)
    }

    fun isMIUI(): Boolean {
        return try {
            val proc = Runtime.getRuntime().exec("getprop ro.miui.ui.version.name")
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                val line = reader.readLine()?.trim() ?: ""
                line.isNotEmpty()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val width = drawable.intrinsicWidth.coerceAtLeast(1)
        val height = drawable.intrinsicHeight.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    fun killShelterServices(serviceMain: IShelterService?, serviceWork: IShelterService?) {
        try { serviceWork?.stopShelterService(true) } catch (_: Exception) {}
        try { serviceMain?.stopShelterService(false) } catch (_: Exception) {}
    }

    fun deleteMissingApps(pref: String, apps: List<ApplicationInfoWrapper>) {
        val existing = apps.map { it.packageName }.toSet()
        val kept = LocalStorageManager.getInstance().getStringList(pref).filter { it in existing }
        LocalStorageManager.getInstance().setStringSet(pref, kept)
    }

    @Suppress("DEPRECATION")
    fun createLauncherShortcut(
        context: Context,
        launchIntent: Intent,
        icon: Icon,
        id: String,
        label: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val shortcutManager = context.getSystemService(ShortcutManager::class.java)
            if (shortcutManager.isRequestPinShortcutSupported) {
                val info = ShortcutInfo.Builder(context, id)
                    .setIntent(launchIntent)
                    .setIcon(icon)
                    .setShortLabel(label)
                    .setLongLabel(label)
                    .build()
                val addIntent = shortcutManager.createShortcutResultIntent(info)
                shortcutManager.requestPinShortcut(
                    info,
                    PendingIntent.getBroadcast(context, 0, addIntent, PendingIntent.FLAG_IMMUTABLE).intentSender
                )
            } else {
                Toast.makeText(context, context.getString(R.string.unsupported_launcher), Toast.LENGTH_LONG).show()
            }
        } else {
            val shortcutIntent = Intent("com.android.launcher.action.INSTALL_SHORTCUT").apply {
                putExtra(Intent.EXTRA_SHORTCUT_INTENT, launchIntent)
                putExtra(Intent.EXTRA_SHORTCUT_NAME, label)
                putExtra(Intent.EXTRA_SHORTCUT_ICON, drawableToBitmap(icon.loadDrawable(context)!!))
            }
            context.sendBroadcast(shortcutIntent)
            Toast.makeText(context, R.string.shortcut_create_success, Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    fun getMediaStoreId(context: Context, path: String): Int {
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} LIKE ? ",
            arrayOf(path),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                if (idx >= 0) return cursor.getInt(idx)
            }
        }
        return -1
    }

    fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    fun decodeSampledBitmap(filePath: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, options)
        options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(filePath, options)
    }

    fun decodeSampledBitmap(fd: FileDescriptor, reqWidth: Int, reqHeight: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, options)
        options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFileDescriptor(fd, null, options)
    }

    fun getFileExtension(filePath: String): String? {
        val idx = filePath.lastIndexOf('.')
        return if (idx > 0) filePath.substring(idx + 1) else null
    }

    fun checkUsageStatsPermission(context: Context): Boolean =
        checkSpecialAccessPermission(context, AppOpsManager.OPSTR_GET_USAGE_STATS)

    fun checkSystemAlertPermission(context: Context): Boolean =
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && android.provider.Settings.canDrawOverlays(context)) ||
            checkSpecialAccessPermission(context, AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW)

    @TargetApi(Build.VERSION_CODES.R)
    fun checkAllFileAccessPermission(context: Context? = null): Boolean {
        if (Environment.isExternalStorageManager()) return true
        // Android 11 Work Profile fallback: Environment.isExternalStorageManager() can lag behind AppOps right after grant
        if (context != null) {
            return runCatching {
                checkSpecialAccessPermission(context, "android:manage_external_storage")
            }.getOrDefault(false)
        }
        return false
    }

    @Suppress("DEPRECATION")
    fun checkSpecialAccessPermission(context: Context, name: String): Boolean {
        val appops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appops.unsafeCheckOpNoThrow(name, Process.myUid(), context.packageName)
        } else {
            appops.checkOpNoThrow(name, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    @Throws(IOException::class)
    fun pipe(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n <= -1) break
            output.write(buffer, 0, n)
        }
    }

    fun buildNotification(
        context: Context,
        ticker: String,
        title: String,
        desc: String,
        icon: Int,
        important: Boolean = false
    ): Notification {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val id = if (important) NOTIFICATION_CHANNEL_IMPORTANT else NOTIFICATION_CHANNEL_ID
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(id) == null) {
                val chan = NotificationChannel(
                    id,
                    if (important) context.getString(R.string.notifications_important) else context.getString(R.string.app_name),
                    if (important) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_MIN
                )
                nm.createNotificationChannel(chan)
            }
            Notification.Builder(context, id)
                .setTicker(ticker)
                .setContentTitle(title)
                .setContentText(desc)
                .setSmallIcon(icon)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
                .setTicker(ticker)
                .setContentTitle(title)
                .setContentText(desc)
                .setSmallIcon(icon)
                .setPriority(if (important) Notification.PRIORITY_MAX else Notification.PRIORITY_MIN)
                .build()
        }
    }

    class ActivityResultContractInputWrapper<I, O, T : ActivityResultContract<I, O>>(
        private val inner: T,
        private val input: I
    ) : ActivityResultContract<Void?, O>() {
        override fun createIntent(context: Context, input: Void?): Intent =
            inner.createIntent(context, this.input)

        override fun parseResult(resultCode: Int, intent: Intent?): O =
            inner.parseResult(resultCode, intent)
    }
}
