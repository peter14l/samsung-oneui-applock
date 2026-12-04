package com.samsung.oneui.applock.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

class SystemPackageFilter(private val context: Context) {

    private val packageManager: PackageManager = context.packageManager
    @Volatile
    private var cachedLauncherPackages: Set<String> = emptySet()

    @Volatile
    private var lastQueryTime = 0L

    @Synchronized
    fun getLauncherPackages(): Set<String> {
        val now = System.currentTimeMillis()
        if (cachedLauncherPackages.isNotEmpty() && (now - lastQueryTime < 60_000)) {
            return cachedLauncherPackages
        }

        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }

        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }

        val updated = HashSet<String>(resolveInfos.size + 5)
        for (info in resolveInfos) {
            info.activityInfo?.packageName?.let { updated.add(it) }
        }

        // Add common OEM launchers (Samsung, Motorola, AOSP, Pixel)
        updated.add("com.sec.android.app.launcher")
        updated.add("com.motorola.launcher3")
        updated.add("com.motorola.launcherconfig")
        updated.add("com.android.launcher3")
        updated.add("com.google.android.apps.nexuslauncher")

        cachedLauncherPackages = updated
        lastQueryTime = now
        return updated
    }

    /**
     * Transient system overlays (notification shade, volume slider, biometric sheet,
     * permission dialogs, share sheets, in-call UI) that should NOT trigger immediate relock
     * of the currently active app.
     */
    fun isTransientSystemUi(packageName: String): Boolean {
        if (packageName == context.packageName) return true
        if (packageName == "com.android.systemui") return true
        if (packageName == "android") return true
        if (packageName.startsWith("com.samsung.android.biometrics")) return true
        if (packageName.startsWith("com.samsung.android.app.cocktailbarservice")) return true
        if (packageName.startsWith("com.android.permissioncontroller") ||
            packageName.startsWith("com.google.android.permissioncontroller")) return true
        if (packageName == "com.android.documentsui") return true
        if (packageName == "com.google.android.providers.media.module") return true
        if (packageName.startsWith("com.sec.android.app.myfiles")) return true
        if (packageName == "com.android.intentresolver") return true
        if (packageName == "com.android.incallui" ||
            packageName == "com.samsung.android.incallui" ||
            packageName == "com.google.android.dialer") return true
        return false
    }

    fun isSystemOrIgnored(packageName: String): Boolean {
        if (isTransientSystemUi(packageName)) return true
        return getLauncherPackages().contains(packageName)
    }
}
