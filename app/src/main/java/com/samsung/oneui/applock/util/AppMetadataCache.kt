package com.samsung.oneui.applock.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cache for app labels and pre-rasterized ImageBitmaps so LockOverlayActivity
 * can render its first frame immediately without main-thread PackageManager IPC or
 * Drawable.toBitmap() rasterization stalls.
 */
object AppMetadataCache {

    data class CachedAppMetadata(
        val appName: String,
        val iconBitmap: ImageBitmap?
    )

    private val cache = ConcurrentHashMap<String, CachedAppMetadata>()

    @Volatile
    private var cachedBiometricLabel: String? = null

    @Volatile
    private var lastBiometricCheckMs: Long = 0L

    private const val BIOMETRIC_CACHE_TTL_MS = 30_000L

    fun get(packageName: String): CachedAppMetadata? = cache[packageName]

    fun put(packageName: String, appName: String, iconBitmap: ImageBitmap?) {
        cache[packageName] = CachedAppMetadata(appName, iconBitmap)
    }

    suspend fun getOrLoad(context: Context, packageName: String): CachedAppMetadata {
        cache[packageName]?.let { return it }
        return withContext(Dispatchers.IO) {
            cache[packageName]?.let { return@withContext it }
            loadFromPackageManager(context.applicationContext, packageName).also {
                cache[packageName] = it
            }
        }
    }

    suspend fun prewarmPackages(context: Context, packages: Set<String>) {
        if (packages.isEmpty()) return
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            for (pkg in packages) {
                if (!cache.containsKey(pkg)) {
                    cache[pkg] = loadFromPackageManager(appContext, pkg)
                }
            }
        }
    }

    fun getCachedBiometricStatus(context: Context): String {
        val now = System.currentTimeMillis()
        val existing = cachedBiometricLabel
        if (existing != null && (now - lastBiometricCheckMs) < BIOMETRIC_CACHE_TTL_MS) {
            return existing
        }
        return PermissionHelper.getBiometricStatusLabel(context).also {
            cachedBiometricLabel = it
            lastBiometricCheckMs = now
        }
    }

    suspend fun refreshBiometricStatusAsync(context: Context): String {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            PermissionHelper.getBiometricStatusLabel(appContext).also {
                cachedBiometricLabel = it
                lastBiometricCheckMs = System.currentTimeMillis()
            }
        }
    }

    private fun loadFromPackageManager(context: Context, pkg: String): CachedAppMetadata {
        return try {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            val label = pm.getApplicationLabel(appInfo).toString()
            val iconBitmap = try {
                pm.getApplicationIcon(appInfo).toBitmap(width = 160, height = 160).asImageBitmap()
            } catch (e: Exception) {
                null
            }
            CachedAppMetadata(label, iconBitmap)
        } catch (e: Exception) {
            CachedAppMetadata(pkg, null)
        }
    }
}
