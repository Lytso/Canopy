package net.typeblog.shelter.util

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcel
import android.os.Parcelable

/**
 * Compact Parcelable app descriptor (~180 bytes per app instead of ~6 KB for full ApplicationInfo).
 * Eliminates Binder TransactionTooLargeException when listing 250+ Work Profile apps.
 */
class ApplicationInfoWrapper : Parcelable {
    val packageName: String
    val sourceDir: String
    val splitApks: Array<String>?
    val flags: Int
    val enabled: Boolean
    val uid: Int
    val targetSdk: Int

    var label: String = ""
        private set
    var isHidden: Boolean = false
        private set
    var isSuspended: Boolean = false
        private set
    var isUninstallBlocked: Boolean = false
        private set
    var isMeteredDataDisabled: Boolean = false
        private set
    var isRunning: Boolean = false
        private set
    var versionName: String = ""
        private set

    constructor(info: ApplicationInfo) {
        packageName = info.packageName
        sourceDir = info.sourceDir ?: ""
        splitApks = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) info.splitSourceDirs else null
        flags = info.flags
        enabled = info.enabled
        uid = info.uid
        targetSdk = info.targetSdkVersion
    }

    private constructor(source: Parcel) {
        packageName = source.readString() ?: ""
        sourceDir = source.readString() ?: ""
        splitApks = source.createStringArray()
        flags = source.readInt()
        enabled = source.readByte().toInt() != 0
        uid = source.readInt()
        targetSdk = source.readInt()
        label = source.readString() ?: packageName
        isHidden = source.readByte().toInt() != 0
        isSuspended = source.readByte().toInt() != 0
        isUninstallBlocked = source.readByte().toInt() != 0
        isMeteredDataDisabled = source.readByte().toInt() != 0
        isRunning = source.readByte().toInt() != 0
        versionName = source.readString() ?: ""
    }

    fun loadLabel(pm: PackageManager, appInfo: ApplicationInfo): ApplicationInfoWrapper {
        label = try {
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            packageName
        }
        return this
    }

    fun setHidden(hidden: Boolean): ApplicationInfoWrapper {
        isHidden = hidden
        return this
    }

    fun setSuspended(suspended: Boolean): ApplicationInfoWrapper {
        isSuspended = suspended
        return this
    }

    fun setUninstallBlocked(blocked: Boolean): ApplicationInfoWrapper {
        isUninstallBlocked = blocked
        return this
    }

    fun setMeteredDataDisabled(disabled: Boolean): ApplicationInfoWrapper {
        isMeteredDataDisabled = disabled
        return this
    }

    fun setRunning(running: Boolean): ApplicationInfoWrapper {
        isRunning = running
        return this
    }

    fun setVersionName(ver: String): ApplicationInfoWrapper {
        versionName = ver
        return this
    }

    val isSystem: Boolean get() = (flags and ApplicationInfo.FLAG_SYSTEM) != 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(packageName)
        dest.writeString(sourceDir)
        dest.writeStringArray(splitApks)
        dest.writeInt(this.flags)
        dest.writeByte(if (enabled) 1 else 0)
        dest.writeInt(uid)
        dest.writeInt(targetSdk)
        dest.writeString(label)
        dest.writeByte(if (isHidden) 1 else 0)
        dest.writeByte(if (isSuspended) 1 else 0)
        dest.writeByte(if (isUninstallBlocked) 1 else 0)
        dest.writeByte(if (isMeteredDataDisabled) 1 else 0)
        dest.writeByte(if (isRunning) 1 else 0)
        dest.writeString(versionName)
    }

    override fun describeContents(): Int = packageName.hashCode()

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<ApplicationInfoWrapper> =
            object : Parcelable.Creator<ApplicationInfoWrapper> {
                override fun createFromParcel(source: Parcel): ApplicationInfoWrapper =
                    ApplicationInfoWrapper(source)

                override fun newArray(size: Int): Array<ApplicationInfoWrapper?> =
                    arrayOfNulls(size)
            }
    }
}
