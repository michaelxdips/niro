package com.niro.chat.localmodels

import android.content.Context
import android.os.Build
import com.niro.chat.ui.settings.LocalRuntimeAvailability
import com.niro.provider.local.NativeLibraryLoader
import com.niro.provider.local.SystemNativeLibraryLoader
import java.io.File
import java.util.zip.ZipFile

/** Checking for a file while off does not prove that the library can load. */
class LocalRuntimeDetector(
    private val libraryPresent: () -> Boolean,
    private val loader: NativeLibraryLoader = SystemNativeLibraryLoader,
) {
    fun detect(enabled: Boolean): LocalRuntimeAvailability = if (enabled) {
        try {
            if (loader.load()) LocalRuntimeAvailability.BUILT_RUNTIME_READY
            else LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT
        } catch (_: LinkageError) {
            LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT
        } catch (_: SecurityException) {
            LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT
        }
    } else {
        try {
            if (libraryPresent()) LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED
            else LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT
        } catch (_: Exception) {
            LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED
        }
    }
}

/** Inspects installed files and APK entries only; this function never loads native code. */
fun installedLocalLibraryPresent(context: Context): Boolean {
    val app = context.applicationInfo
    if (!app.nativeLibraryDir.isNullOrBlank() && File(app.nativeLibraryDir, "libniro_llama.so").isFile) return true
    val apks = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
    if (apks.isEmpty()) throw java.io.IOException("Installed APK paths are unavailable")
    return apks.any { apk ->
        ZipFile(apk).use { zip ->
            Build.SUPPORTED_ABIS.any { abi -> zip.getEntry("lib/$abi/libniro_llama.so") != null }
        }
    }
}
