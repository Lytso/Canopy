package net.typeblog.shelter.util

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcel
import android.os.Parcelable

class ApplicationInfoWrapper : Parcelable {
    var info: ApplicationInfo
        private set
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
        this.info = info
    }

    @Suppress("DEPRECATION")
    private constructor(source: Parcel) {
        info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            source.readParcelable(ApplicationInfo::class.java.classLoader, ApplicationInfo::class.java)!!
        } else {
            source.readParcelable(ApplicationInfo::class.java.classLoader)!!
        }
        label = source.readString() ?: info.packageName
        isHidden = source.readByte().toInt() != 0
        isSuspended = source.readByte().toInt() != 0
        isUninstallBlocked = source.readByte().toInt() != 0
        isMeteredDataDisabled = source.readByte().toInt() != 0
        isRunning = source.readByte().toInt() != 0
        versionName = source.readString() ?: ""
    }

    fun loadLabel(pm: PackageManager): ApplicationInfoWrapper {
        label = try {
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            info.packageName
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

    val packageName: String get() = info.packageName
    val sourceDir: String get() = info.sourceDir
    val splitApks: Array<String>? get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) info.splitSourceDirs else null
    val enabled: Boolean get() = info.enabled
    val isSystem: Boolean get() = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
    val uid: Int get() = info.uid
    val targetSdk: Int get() = info.targetSdkVersion

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeParcelable(info, flags)
        dest.writeString(label)
        dest.writeByte(if (isHidden) 1 else 0)
        dest.writeByte(if (isSuspended) 1 else 0)
        dest.writeByte(if (isUninstallBlocked) 1 else 0)
        dest.writeByte(if (isMeteredDataDisabled) 1 else 0)
        dest.writeByte(if (isRunning) 1 else 0)
        dest.writeString(versionName)
    }

    override fun describeContents(): Int = info.packageName.hashCode()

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
