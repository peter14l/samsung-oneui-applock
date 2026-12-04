package com.samsung.oneui.applock.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.samsung.oneui.applock.data.model.InterceptionEngine
import com.samsung.oneui.applock.data.model.LockDesignStyle
import com.samsung.oneui.applock.data.model.RelockPolicy
import com.samsung.oneui.applock.data.pref.EncryptedPreferencesManager
import com.samsung.oneui.applock.ui.lock.LockOverlayActivity
import com.samsung.oneui.applock.util.AppMetadataCache
import com.samsung.oneui.applock.util.SystemPackageFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AppLockAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var prefsManager: EncryptedPreferencesManager
    private lateinit var systemPackageFilter: SystemPackageFilter

    // Local cached in-memory set for O(1) instant lookup
    @Volatile
    private var lockedPackagesSnapshot: Set<String> = emptySet()

    @Volatile
    private var masterLockEnabled: Boolean = true

    @Volatile
    private var currentEngine: InterceptionEngine = InterceptionEngine.ACCESSIBILITY

    @Volatile
    private var relockPolicy: RelockPolicy = RelockPolicy.SCREEN_OFF

    @Volatile
    private var lockDesignStyle: LockDesignStyle = LockDesignStyle.DYNAMIC_THUMB

    private var lastForegroundPackage: String? = null
    private var lastInterceptedPackage: String? = null
    private var lastInterceptedElapsedMs: Long = 0L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                Log.d(TAG, "Screen off detected: Clearing session unlocks")
                prefsManager.clearAllUnlockedSessions()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "AppLockAccessibilityService onCreate")
        instance = this
        prefsManager = EncryptedPreferencesManager.getInstance(this)
        systemPackageFilter = SystemPackageFilter(this)

        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // Sync locked packages via Flow and pre-warm icon/label cache off the main thread
        serviceScope.launch {
            prefsManager.lockedPackagesFlow.collectLatest { set ->
                lockedPackagesSnapshot = set
                updateDynamicPackageNames(set)
                AppMetadataCache.prewarmPackages(this@AppLockAccessibilityService, set)
            }
        }

        // Sync settings via Flow
        serviceScope.launch {
            prefsManager.settingsFlow.collectLatest { settings ->
                masterLockEnabled = settings.masterLockEnabled
                currentEngine = settings.interceptionEngine
                relockPolicy = settings.relockPolicy
                lockDesignStyle = settings.lockDesignStyle
                updateDynamicPackageNames(lockedPackagesSnapshot)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        updateDynamicPackageNames(lockedPackagesSnapshot)
    }

    private fun updateDynamicPackageNames(lockedPackages: Set<String>) {
        try {
            val info = serviceInfo ?: return
            // If master lock is disabled or engine is not ACCESSIBILITY or no apps are locked, scope strictly to our own package.
            // This ensures banking and payment apps are NEVER monitored by the accessibility service.
            val targets = if (!masterLockEnabled || currentEngine != InterceptionEngine.ACCESSIBILITY || lockedPackages.isEmpty()) {
                arrayOf(packageName)
            } else {
                // Include locked apps, our own package, and home launchers for immediate exit detection
                val launchers = systemPackageFilter.getLauncherPackages()
                (lockedPackages + packageName + launchers).toTypedArray()
            }
            info.packageNames = targets
            serviceInfo = info
            Log.d(TAG, "Accessibility serviceInfo.packageNames scoped to ${targets.size} targets (banking apps excluded)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update packageNames scope", e)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }

        val eventPackage = event.packageName?.toString() ?: return

        // Do not relock active foreground app on transient system UI (notification shade, volume, biometrics)
        if (systemPackageFilter.isTransientSystemUi(eventPackage)) {
            return
        }

        // Ignore launchers / other ignored packages, but relock previous app if IMMEDIATE policy is active
        if (systemPackageFilter.isSystemOrIgnored(eventPackage)) {
            if (relockPolicy == RelockPolicy.IMMEDIATE && lastForegroundPackage != null && lastForegroundPackage != eventPackage) {
                prefsManager.lockPackageSession(lastForegroundPackage!!)
            }
            lastForegroundPackage = eventPackage
            return
        }

        // If relock policy is IMMEDIATE and package changed to another app
        if (relockPolicy == RelockPolicy.IMMEDIATE && lastForegroundPackage != null && lastForegroundPackage != eventPackage) {
            prefsManager.lockPackageSession(lastForegroundPackage!!)
        }

        lastForegroundPackage = eventPackage

        if (!masterLockEnabled || currentEngine != InterceptionEngine.ACCESSIBILITY) {
            return
        }

        // O(1) instant lookup
        if (lockedPackagesSnapshot.contains(eventPackage)) {
            // Check if already authenticated for current session
            if (prefsManager.isSessionUnlocked(eventPackage)) {
                return
            }

            // Debounce rapid duplicate window events for the same package
            val now = SystemClock.elapsedRealtime()
            if (LockOverlayActivity.isActiveFor(eventPackage) ||
                (eventPackage == lastInterceptedPackage && (now - lastInterceptedElapsedMs) < INTERCEPT_DEBOUNCE_MS)
            ) {
                return
            }
            lastInterceptedPackage = eventPackage
            lastInterceptedElapsedMs = now

            InstantShieldOverlay.show(this, lockDesignStyle)
            launchLockOverlay(eventPackage)
        }
    }

    private fun launchLockOverlay(targetPackage: String) {
        try {
            val intent = Intent(this, LockOverlayActivity::class.java).apply {
                putExtra(LockOverlayActivity.EXTRA_TARGET_PACKAGE, targetPackage)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            }
            val options = android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()
            startActivity(intent, options)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch LockOverlayActivity for $targetPackage", e)
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "AppLockAccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (e: Exception) {
            // Ignored if receiver wasn't registered
        }
        serviceScope.cancel()
        Log.i(TAG, "AppLockAccessibilityService onDestroy")
    }

    companion object {
        private const val TAG = "AppLockA11yService"
        private const val INTERCEPT_DEBOUNCE_MS = 350L

        @Volatile
        var instance: AppLockAccessibilityService? = null
            private set

        /**
         * Disables the accessibility service from running in Android OS.
         * Once called, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES no longer lists this service,
         * allowing banking apps to work without any interference.
         */
        fun disableService(): Boolean {
            val inst = instance ?: return false
            return try {
                inst.disableSelf()
                instance = null
                Log.i(TAG, "Accessibility service disabled via disableSelf()")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to disableSelf", e)
                false
            }
        }
    }
}
