package dev.clawd.companion

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

internal data class InstalledVersion(val name: String, val code: Long, val debuggable: Boolean)

internal fun installedVersion(context: Context): InstalledVersion? = readInstalledVersion {
    val manager = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= 33) {
        manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        manager.getPackageInfo(context.packageName, 0)
    }
    val code = if (Build.VERSION.SDK_INT >= 28) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
    val flags = checkNotNull(info.applicationInfo).flags
    InstalledVersion(checkNotNull(info.versionName), code, flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
}

internal fun readInstalledVersion(read: () -> InstalledVersion): InstalledVersion? = try {
    read().takeIf { it.name.isNotBlank() && it.code >= 0 }
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (_: RuntimeException) {
    null
}
