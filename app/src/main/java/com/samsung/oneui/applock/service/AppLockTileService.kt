package com.samsung.oneui.applock.service

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.samsung.oneui.applock.R
import com.samsung.oneui.applock.data.model.InterceptionEngine
import com.samsung.oneui.applock.data.pref.EncryptedPreferencesManager
import com.samsung.oneui.applock.ui.main.MainActivity
import com.samsung.oneui.applock.util.PermissionHelper

/**
 * Samsung One UI Quick Panel Tile for App Lock.
 * Allows instant 1-tap pause/resume of App Lock directly from the status bar quick settings.
 */
class AppLockTileService : TileService() {

    private lateinit var prefsManager: EncryptedPreferencesManager

    override fun onCreate() {
        super.onCreate()
        prefsManager = EncryptedPreferencesManager.getInstance(this)
    }

    override fun onStartListening() {
        super.onStartListening()
        val isMasterLock = prefsManager.settingsFlow.value.masterLockEnabled
        updateTileState(isMasterLock)
    }

    override fun onClick() {
        super.onClick()
        val settings = prefsManager.settingsFlow.value
        val currentEnabled = settings.masterLockEnabled

        // Require authentication via MainActivity before pausing protection when Self-Lock is active
        if (currentEnabled && settings.isSelfLockEnabled) {
            val authIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            launchActivityAndCollapse(authIntent)
            Log.i(TAG, "Quick Settings Tile pause blocked by Self-Lock: opening authentication")
            return
        }

        val newEnabled = !currentEnabled
        prefsManager.setMasterLockEnabled(newEnabled)

        if (settings.interceptionEngine == InterceptionEngine.USAGE_ACCESS) {
            if (newEnabled) {
                AppLockUsageService.start(this)
            } else {
                AppLockUsageService.stop(this)
            }
        } else {
            // Accessibility Engine
            if (!newEnabled) {
                // Turning OFF: Check if ADB WRITE_SECURE_SETTINGS is present or call disableSelf
                if (PermissionHelper.hasWriteSecureSettings(this)) {
                    PermissionHelper.setAccessibilityServiceViaSecureSettings(this, false)
                } else {
                    AppLockAccessibilityService.disableService()
                }
            } else {
                // Turning ON: If ADB WRITE_SECURE_SETTINGS is present, re-enable
                if (PermissionHelper.hasWriteSecureSettings(this)) {
                    PermissionHelper.setAccessibilityServiceViaSecureSettings(this, true)
                } else if (!PermissionHelper.isAccessibilityServiceEnabled(this)) {
                    launchActivityAndCollapse(PermissionHelper.getAccessibilitySettingsIntent())
                }
            }
        }

        updateTileState(newEnabled)
        Log.i(TAG, "Quick Settings Tile clicked: Master lock set to $newEnabled (Engine: ${settings.interceptionEngine})")
    }

    private fun launchActivityAndCollapse(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    intent.component?.className?.hashCode() ?: 0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTileState(isActive: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_lock_badge)
        tile.label = getString(R.string.quick_tile_label)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (isActive) getString(R.string.quick_tile_active) else getString(R.string.quick_tile_paused)
        }
        tile.updateTile()
    }

    companion object {
        private const val TAG = "AppLockTileService"
    }
}
