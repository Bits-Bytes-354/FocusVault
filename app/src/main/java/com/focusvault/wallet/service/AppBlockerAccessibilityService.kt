package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.MainActivity
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.domain.DeepFocusAllowlist
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState
import com.focusvault.wallet.domain.TamperProtection
import com.focusvault.wallet.ui.lock.LockActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

private data class FloatingTarget(
    val window: AccessibilityWindowInfo,
    val packageName: String,
    val bounds: Rect
)

/**
 * Single ground-truth window view for blocker, grace warning, and tamper checks.
 * [allWindows] owns every AccessibilityWindowInfo obtained during inspection;
 * callers MUST call [release] in a finally block (recycles each window once).
 */
private data class WindowSnapshot(
    val topAppPackage: String?,
    val topSettingsPackage: String?,
    val blockedFloatingWindows: List<FloatingTarget>,
    val isEmergencyOrLockscreen: Boolean,
    val homePackages: Set<String>,
    val settingsPackages: Set<String>,
    val allWindows: List<AccessibilityWindowInfo>
) {
    fun release() {
        val seen = HashSet<Int>()
        for (window in allWindows) {
            if (seen.add(System.identityHashCode(window))) {
                try { @Suppress("DEPRECATION") window.recycle() } catch (_: Exception) { }
            }
        }
    }
}

private data class TamperTrigger(val reason: String)

class AppBlockerAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val blockedAppsCache = ConcurrentHashMap<String, BlockedAppEntity>()
    private val overlayController = BlockerOverlayController(this)

    private val shieldHandler = Handler(Looper.getMainLooper())
    private val graceHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var currentForegroundPackage: String? = null

    @Volatile
    private var homePackages: Set<String> = emptySet()

    @Volatile
    private var settingsPackages: Set<String> = emptySet()

    @Volatile
    private var emergencyPackages: Set<String> = emptySet()

    @Volatile
    private var imePackages: Set<String> = emptySet()

    @Volatile
    private var latestSettingsLockState: SettingsLockState = SettingsLockState()

    @Volatile
    private var graceActive: Boolean = false

    @Volatile
    private var graceDeadlineElapsedMs: Long = 0L

    @Volatile
    private var graceOffendingPackage: String? = null

    @Volatile
    private var graceLastShownSeconds: Int = -1

    @Volatile
    private var shieldSuppressedUntil: Long = 0L

    @Volatile
    private var shieldCloseInProgress: Boolean = false

    @Volatile
    private var lastWindowScanMillis: Long = 0L

    @Volatile
    private var lastTamperBackMillis: Long = 0L

    @Volatile
    private var lastTamperTriggerMillis: Long = 0L

    @Volatile
    private var lastAutoCloseMillis: Long = 0L

    @Volatile
    private var graceWatchdogRunning: Boolean = false

    @Volatile
    private var shieldWatchdogRunning: Boolean = false

    private var autoCloseAttemptedForAppearance: Boolean = false
    private var autoCloseFailedForAppearance: Boolean = false
    private var shieldCloseButtonText: String = "Close Window"
    private var tamperTriggerCount: Int = 0
    private var overlayMode: Int = OVERLAY_NONE
    private var shieldPackage: String? = null
    private var expirationJob: Job? = null

    private val shieldWatchdogTick = object : Runnable {
        override fun run() {
            if (!shieldWatchdogRunning || overlayMode != OVERLAY_SHIELD) {
                shieldWatchdogRunning = false
                return
            }
            val snapshot = inspectWindowSnapshot()
            try {
                val pkg = shieldPackage
                val floating = snapshot.blockedFloatingWindows
                val target = floating.firstOrNull()
                val screenOff = isScreenOff()
                val appUnlocked = pkg != null &&
                    (blockedAppsCache[pkg]?.let { SystemClock.elapsedRealtime() < it.unlockedUntilElapsedRealtime } == true)
                if (floating.isEmpty() || snapshot.isEmergencyOrLockscreen || screenOff ||
                    appUnlocked || (pkg != null && !blockedAppsCache.containsKey(pkg))
                ) {
                    QaDebugLog.log(
                        "shield watchdog dismiss empty=${floating.isEmpty()} " +
                            "emergency=${snapshot.isEmergencyOrLockscreen} screenOff=$screenOff unlocked=$appUnlocked"
                    )
                    autoCloseAttemptedForAppearance = false
                    autoCloseFailedForAppearance = false
                    shieldCloseButtonText = "Close Window"
                    dismissOverlay()
                    return
                }
                if (target != null) {
                    MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, target.packageName)
                    maybeAutoCloseFloating(target, SystemClock.elapsedRealtime())
                    if (!overlayController.isShowing() &&
                        SystemClock.elapsedRealtime() >= shieldSuppressedUntil
                    ) {
                        maybeShowShield(snapshot, target, SystemClock.elapsedRealtime())
                    }
                }
            } finally {
                snapshot.release()
            }
            if (shieldWatchdogRunning) shieldHandler.postDelayed(this, 750L)
        }
    }

    private val graceWatchdogTick = object : Runnable {
        override fun run() {
            if (!isGraceWatchdogNeeded()) {
                stopGraceWatchdog()
                cancelGraceWarning()
                return
            }
            val snapshot = inspectWindowSnapshot()
            try {
                evaluateDeepFocusSnapshot(snapshot, SystemClock.elapsedRealtime())
            } finally {
                snapshot.release()
            }
            if (graceWatchdogRunning) graceHandler.postDelayed(this, 500L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as FocusVaultApp
        homePackages = resolveHomePackages()
        settingsPackages = resolveSettingsPackages()
        emergencyPackages = resolveEmergencyPackages()
        imePackages = loadImePackages()
        FocusSessionCoordinator.accessibilityMonitoring = true
        QaDebugLog.log("service connected home=${homePackages.size} settings=${settingsPackages.size}")

        serviceScope.launch {
            app.walletRepository.blockedAppsFlow.collect { list ->
                val packageNames = list.map { it.packageName }.toSet()
                val stalePackages = blockedAppsCache.keys.filter { it !in packageNames }
                blockedAppsCache.clear()
                list.forEach { blockedAppsCache[it.packageName] = it }
                stalePackages.forEach { MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, it) }
                if (packageNames.isEmpty()) autoCloseAttemptedForAppearance = false

                val activePkg = currentForegroundPackage
                if (activePkg != null) {
                    val blocked = blockedAppsCache[activePkg]
                    if (blocked != null) {
                        handleBlockedAppForeground(blocked)
                    } else {
                        shieldSuppressedUntil = 0L
                    }
                }
            }
        }

        serviceScope.launch {
            latestSettingsLockState = app.walletRepository.getSettingsLockState()
            app.walletRepository.settingsLockFlow.collect { state ->
                latestSettingsLockState = state
            }
        }

        serviceScope.launch {
            FocusSessionCoordinator.state.collect { state ->
                if (state !is FocusSessionState.Running) {
                    cancelGraceWarning()
                }
                syncGraceWatchdog()
            }
        }
        syncGraceWatchdog()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && now - lastWindowScanMillis < 150L) {
            return
        }
        lastWindowScanMillis = now

        val snapshot = inspectWindowSnapshot()
        try {
            handleSnapshot(snapshot, event, type, now)
        } finally {
            snapshot.release()
        }
    }

    private fun handleSnapshot(
        snapshot: WindowSnapshot,
        event: AccessibilityEvent,
        eventType: Int,
        now: Long
    ) {
        val top = snapshot.topAppPackage
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            FocusSessionCoordinator.lastForegroundPackage = top
            currentForegroundPackage = top
            if (top == packageName) {
                expirationJob?.cancel()
                shieldSuppressedUntil = 0L
            } else if (top != null) {
                val blocked = blockedAppsCache[top]
                if (blocked == null) {
                    expirationJob?.cancel()
                    // Cancel any 10s/6s shield suppression early once back on an unlocked app.
                    shieldSuppressedUntil = 0L
                    MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, top)
                } else {
                    handleBlockedAppForeground(blocked)
                }
            }
        }

        val floating = snapshot.blockedFloatingWindows
        if (floating.isNotEmpty() && !snapshot.isEmergencyOrLockscreen) {
            floating.forEach { target ->
                MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, target.packageName)
            }
            val target = floating.first()
            maybeShowShield(snapshot, target, now)
            maybeAutoCloseFloating(target, now)
            startShieldWatchdog()
        } else {
            autoCloseAttemptedForAppearance = false
            autoCloseFailedForAppearance = false
            shieldCloseButtonText = "Close Window"
            if (overlayMode == OVERLAY_SHIELD && !shieldCloseInProgress) {
                dismissOverlay()
            }
        }

        evaluateDeepFocusSnapshot(snapshot, now)
        checkTamperProtection(snapshot, event, now)
    }

    /** ONE shared ground-truth window analyzer for every enforcement path. */
    private fun inspectWindowSnapshot(): WindowSnapshot {
        val allWindows = obtainAllWindows()
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels.toFloat()
        val screenHeight = metrics.heightPixels.toFloat()
        val minFullWidth = screenWidth * 0.92f
        val minFullHeight = screenHeight * 0.88f
        val lockedPackages = blockedAppsCache.filterValues {
            SystemClock.elapsedRealtime() >= it.unlockedUntilElapsedRealtime
        }.keys

        var topAppPackage: String? = null
        var topAppLayer = Int.MIN_VALUE
        var topAppActive = false
        var topSettingsPackage: String? = null
        var topSettingsLayer = Int.MIN_VALUE
        var topSettingsActive = false
        val floating = mutableListOf<FloatingTarget>()
        try {
            for (window in allWindows) {
                try {
                    val type = try { window.type } catch (_: Throwable) { -1 }
                    // Explicitly ignore our own TYPE_ACCESSIBILITY_OVERLAY (self-cancellation bug).
                    if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                    if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue

                    val root = try { window.root } catch (_: Throwable) { null } ?: continue
                    val pkg = try {
                        root.packageName?.toString()
                    } finally {
                        root.recycleSafely()
                    } ?: continue
                    if (pkg == "com.android.systemui" || pkg in imePackages) continue
                    if (pkg.contains("notification", ignoreCase = true) ||
                        pkg.contains("volume", ignoreCase = true)
                    ) {
                        continue
                    }

                    val layer = try { window.layer } catch (_: Throwable) { Int.MIN_VALUE }
                    val active = try { window.isActive } catch (_: Throwable) { false }

                    // Track the highest-layer settings/installer window (TYPE_APPLICATION or
                    // TYPE_SYSTEM) so tamper checks work during dialog/split transitions.
                    if ((type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                            type == AccessibilityWindowInfo.TYPE_SYSTEM) &&
                        pkg in settingsPackages &&
                        (layer > topSettingsLayer ||
                            (layer == topSettingsLayer && active && !topSettingsActive))
                    ) {
                        topSettingsPackage = pkg
                        topSettingsLayer = layer
                        topSettingsActive = active
                    }

                    // Only real TYPE_APPLICATION windows count for top app / floating detection.
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue

                    val bounds = Rect()
                    try {
                        @Suppress("DEPRECATION")
                        window.getBoundsInScreen(bounds)
                    } catch (_: Throwable) {
                        continue
                    }
                    if (bounds.isEmpty || bounds.width() < 120 || bounds.height() < 120) continue

                    val isPip = try { window.isInPictureInPictureMode } catch (_: Throwable) { false }
                    val isFullscreen = !isPip &&
                        bounds.width() >= minFullWidth && bounds.height() >= minFullHeight

                    // getWindows() is descending-layer (topmost first); never overwrite the
                    // top app with a lower-layer window. Prefer isActive on layer ties.
                    if (isFullscreen &&
                        (layer > topAppLayer || (layer == topAppLayer && active && !topAppActive))
                    ) {
                        topAppPackage = pkg
                        topAppLayer = layer
                        topAppActive = active
                    }
                    if (pkg in lockedPackages &&
                        (isPip || !isFullscreen)
                    ) {
                        floating.add(FloatingTarget(window, pkg, bounds))
                    }
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }
        } catch (_: Throwable) {
            // Never crash the accessibility service on a broken window list.
        }

        val keyguardLocked = try {
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
        } catch (_: Throwable) {
            false
        }
        val screenOff = isScreenOff()
        val isEmergency = keyguardLocked || screenOff || topAppPackage in emergencyPackages
        QaDebugLog.log(
            "snapshot top=$topAppPackage topSettings=$topSettingsPackage " +
                "floating=${floating.map { it.packageName }} " +
                "emergency=$isEmergency keyguard=$keyguardLocked screenOff=$screenOff"
        )
        return WindowSnapshot(
            topAppPackage = topAppPackage,
            topSettingsPackage = topSettingsPackage,
            blockedFloatingWindows = floating,
            isEmergencyOrLockscreen = isEmergency,
            homePackages = homePackages,
            settingsPackages = settingsPackages,
            allWindows = allWindows
        )
    }

    private fun obtainAllWindows(): List<AccessibilityWindowInfo> {
        return try {
            val currentWindows = windows
            if (!currentWindows.isNullOrEmpty()) {
                currentWindows
            } else {
                val root = rootInActiveWindow
                val fallbackWindow = try { root?.window } finally { root.recycleSafely() }
                if (fallbackWindow != null) listOf(fallbackWindow) else emptyList()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isScreenOff(): Boolean {
        return try {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == false
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveHomePackages(): Set<String> {
        val resolved = try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) }
            packageManager.queryIntentActivities(homeIntent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        } catch (_: Throwable) {
            emptySet()
        }
        return resolved.ifEmpty {
            try {
                (application as FocusVaultApp).installedAppsRepository.getHomeLauncherPackages()
            } catch (_: Throwable) {
                emptySet()
            }
        }
    }

    private fun resolveSettingsPackages(): Set<String> {
        val resolved = mutableSetOf<String>()
        val intents = listOf(
            Intent(Settings.ACTION_SETTINGS),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            Intent("android.intent.action.MANAGE_APP_PERMISSIONS", Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$packageName"))
        )
        for (intent in intents) {
            try {
                packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
                    ?.let { resolved.add(it) }
            } catch (_: Throwable) {
                // Ignore unresolvable settings actions on OEM ROMs.
            }
        }
        resolved.addAll(
            setOf(
                "com.android.settings",
                "com.oplus.securitypermission",
                "com.coloros.safecenter",
                "com.oplus.safecenter",
                "com.oplus.wirelesssettings",
                "com.google.android.packageinstaller",
                "com.android.packageinstaller",
                "com.google.android.permissioncontroller",
                "com.android.permissioncontroller",
                "com.miui.securitycenter",
                "com.samsung.android.lool"
            )
        )
        return resolved
    }

    private fun resolveEmergencyPackages(): Set<String> {
        val resolved = mutableSetOf(
            "com.android.incallui",
            "com.google.android.dialer",
            "com.android.server.telecom",
            "com.oplus.dialer",
            "com.coloros.dialer",
            "com.samsung.android.incallui"
        )
        try {
            (getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage
                ?.let { resolved.add(it) }
        } catch (_: Throwable) {
            // Some OEMs restrict defaultDialerPackage.
        }
        try {
            packageManager.resolveActivity(Intent(Intent.ACTION_DIAL), 0)
                ?.activityInfo?.packageName?.let { resolved.add(it) }
        } catch (_: Throwable) {
            // Ignore.
        }
        return resolved
    }

    private fun isBlockLockActive(): Boolean {
        return SettingsLockPolicy.isLockActive(
            latestSettingsLockState,
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime(),
            readBootCount()
        )
    }

    private fun readBootCount(): Int {
        return try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Throwable) {
            0
        }
    }

    private fun handleBlockedAppForeground(blocked: BlockedAppEntity) {
        val now = SystemClock.elapsedRealtime()
        if (now < blocked.unlockedUntilElapsedRealtime) {
            MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, blocked.packageName)
            scheduleExpirationLock(blocked.packageName, blocked.unlockedUntilElapsedRealtime)
        } else {
            expirationJob?.cancel()
            MediaStopper.guardBlockedPackage(this@AppBlockerAccessibilityService, blocked.packageName)
            if (blocked.unlockedUntilElapsedRealtime > 0L) {
                serviceScope.launch {
                    (application as FocusVaultApp).walletRepository
                        .clearExpiredUnlockIfNeeded(blocked.packageName, now)
                }
            }
            launchLockScreen(blocked.packageName)
        }
    }

    private fun scheduleExpirationLock(packageName: String, unlockedUntilElapsedRealtime: Long) {
        expirationJob?.cancel()
        val delayMs = (unlockedUntilElapsedRealtime - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        expirationJob = serviceScope.launch {
            delay(delayMs)
            val now = SystemClock.elapsedRealtime()
            val latest = blockedAppsCache[packageName]
            if (currentForegroundPackage == packageName &&
                latest != null &&
                now >= latest.unlockedUntilElapsedRealtime
            ) {
                (application as FocusVaultApp).walletRepository
                    .clearExpiredUnlockIfNeeded(packageName, now)
                launchLockScreen(packageName)
            }
        }
    }

    private fun launchLockScreen(packageName: String) {
        val targetedHandled = MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
        val intent = Intent(this@AppBlockerAccessibilityService, LockActivity::class.java).apply {
            putExtra(LockActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(LockActivity.EXTRA_TARGETED_MEDIA_HANDLED, targetedHandled)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
    }

    // ------------------------------------------------------------------
    // Floating-window shield (OnePlus Flexible Window / Samsung Pop-up / PiP)
    // ------------------------------------------------------------------

    private fun maybeShowShield(snapshot: WindowSnapshot, target: FloatingTarget, now: Long) {
        if (overlayMode == OVERLAY_GRACE) return
        if (now < shieldSuppressedUntil) return
        if (overlayMode == OVERLAY_SHIELD && shieldPackage == target.packageName &&
            overlayController.isShowing()
        ) {
            overlayController.updateShieldCloseButton(shieldCloseButtonText)
            return
        }
        dismissOverlay()

        val entity = blockedAppsCache[target.packageName]
        val appLabel = appLabelFor(target.packageName, entity?.appName)
        val ratePerMin = entity?.costPerMinute ?: 1.0
        overlayMode = OVERLAY_SHIELD
        shieldPackage = target.packageName
        QaDebugLog.log("shield show pkg=${target.packageName} bounds=${target.bounds}")
        overlayController.showFloatingWindowShield(
            blockedPackage = target.packageName,
            appLabel = appLabel,
            ratePerMin = ratePerMin,
            closeButtonText = shieldCloseButtonText,
            onClose = {
                QaDebugLog.log("shield Close Window clicked pkg=${target.packageName}")
                runCloseAttempt(target.packageName, alsoHomeIfStillFloating = true, onFinished = {})
            },
            onUnlock = {
                QaDebugLog.log("shield Pay to Unlock clicked pkg=${target.packageName}")
                payToUnlockFloating(target.packageName)
            },
            onShown = { attached ->
                QaDebugLog.log("shield attach=$attached pkg=${target.packageName}")
                if (!attached && overlayMode == OVERLAY_SHIELD && !snapshot.isEmergencyOrLockscreen) {
                    dismissOverlay()
                    launchLockScreen(target.packageName)
                }
            }
        )
        startShieldWatchdog()
    }

    /**
     * Pay to Unlock NEVER deadlocks: best-effort close first, then always suppress the
     * shield for 10s (canceled early when returning to an unlocked app), dismiss the
     * shield immediately, and launch LockActivity. MediaStopper keeps blocking audio muted.
     */
    private fun payToUnlockFloating(packageName: String) {
        MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
        MediaStopper.guardBlockedPackage(this@AppBlockerAccessibilityService, packageName)
        val snapshot = inspectWindowSnapshot()
        try {
            val targets = snapshot.blockedFloatingWindows.filter { it.packageName == packageName }
            for (target in targets) {
                attemptCloseFloatingTarget(target, snapshot.allWindows)
            }
        } finally {
            snapshot.release()
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        shieldCloseInProgress = false
        shieldSuppressedUntil = SystemClock.elapsedRealtime() + 10_000L
        dismissOverlay()
        QaDebugLog.log("shield Pay to Unlock -> LockActivity pkg=$packageName suppress=10s")
        launchLockScreen(packageName)
    }

    private fun startShieldWatchdog() {
        if (shieldWatchdogRunning) return
        shieldWatchdogRunning = true
        shieldHandler.removeCallbacks(shieldWatchdogTick)
        shieldHandler.postDelayed(shieldWatchdogTick, 750L)
    }

    private fun stopShieldWatchdog() {
        shieldWatchdogRunning = false
        shieldHandler.removeCallbacks(shieldWatchdogTick)
    }

    private fun maybeAutoCloseFloating(target: FloatingTarget, now: Long) {
        if (autoCloseAttemptedForAppearance) return
        if (now - lastAutoCloseMillis < 1500L) return
        autoCloseAttemptedForAppearance = true
        lastAutoCloseMillis = now
        QaDebugLog.log("shield auto close attempt pkg=${target.packageName}")
        runCloseAttempt(target.packageName, alsoHomeIfStillFloating = true, onFinished = {})
    }

    /**
     * First attempt: node click -> single top-right tap -> HOME. If the OEM floating window
     * is still open after 250ms, suppress the shield for 6s (with a Toast and MediaStopper
     * muting) instead of trapping the user; re-show with "Hide 6s to Tap ×" afterwards.
     */
    private fun runCloseAttempt(
        packageName: String,
        alsoHomeIfStillFloating: Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        shieldCloseInProgress = true
        if (overlayMode == OVERLAY_SHIELD && shieldPackage == packageName) {
            overlayController.dismiss()
        }
        shieldSuppressedUntil = SystemClock.elapsedRealtime() + 120L
        MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
        MediaStopper.guardBlockedPackage(this@AppBlockerAccessibilityService, packageName)
        shieldHandler.postDelayed({
            val snapshot = inspectWindowSnapshot()
            val targets: List<FloatingTarget>
            val immediateStillOpen: Boolean
            var attempted = false
            try {
                targets = snapshot.blockedFloatingWindows.filter { it.packageName == packageName }
                for (target in targets) {
                    if (attemptCloseFloatingTarget(target, snapshot.allWindows)) attempted = true
                }
                immediateStillOpen = snapshot.blockedFloatingWindows.any { it.packageName == packageName }
            } finally {
                snapshot.release()
            }
            QaDebugLog.log(
                "shield close attempt pkg=$packageName targets=${targets.size} " +
                    "attempted=$attempted stillOpen=$immediateStillOpen"
            )
            if ((alsoHomeIfStillFloating || autoCloseAttemptedForAppearance) && immediateStillOpen) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            shieldHandler.postDelayed({
                val recheck = inspectWindowSnapshot()
                val stillOpen = recheck.blockedFloatingWindows.any { it.packageName == packageName }
                val emergency = recheck.isEmergencyOrLockscreen
                recheck.release()
                shieldCloseInProgress = false
                QaDebugLog.log("shield close recheck pkg=$packageName stillOpen=$stillOpen emergency=$emergency")
                if (stillOpen && !emergency) {
                    // Guaranteed non-trapping path: let the user tap × for 6 seconds.
                    shieldSuppressedUntil = SystemClock.elapsedRealtime() + 6_000L
                    autoCloseFailedForAppearance = true
                    shieldCloseButtonText = "Hide 6s to Tap ×"
                    dismissOverlay()
                    Toast.makeText(
                        this@AppBlockerAccessibilityService,
                        "Tap × on the floating window (shield returns in 6s)",
                        Toast.LENGTH_SHORT
                    ).show()
                    shieldHandler.postDelayed({
                        val after = inspectWindowSnapshot()
                        val restoreTarget = after.blockedFloatingWindows.firstOrNull()
                        val afterEmergency = after.isEmergencyOrLockscreen
                        after.release()
                        if (restoreTarget != null && !afterEmergency &&
                            overlayMode == OVERLAY_NONE &&
                            SystemClock.elapsedRealtime() >= shieldSuppressedUntil
                        ) {
                            maybeShowShield(after, restoreTarget, SystemClock.elapsedRealtime())
                            startShieldWatchdog()
                        }
                    }, 6_000L)
                } else {
                    shieldSuppressedUntil = 0L
                    if (overlayMode == OVERLAY_SHIELD) dismissOverlay()
                }
                onFinished(stillOpen && !emergency)
            }, 250L)
        }, 120L)
    }

    private fun attemptCloseFloatingTarget(
        target: FloatingTarget,
        allWindows: List<AccessibilityWindowInfo>
    ): Boolean {
        var handled = false
        val density = resources.displayMetrics.density
        val corner = Rect(
            (target.bounds.right - 80f * density).toInt(),
            (target.bounds.top - 16f * density).toInt(),
            (target.bounds.right + 16f * density).toInt(),
            (target.bounds.top + 80f * density).toInt()
        )
        // 1. Click close/dismiss node across ALL windows overlapping the top-right corner.
        for (window in allWindows) {
            try {
                val type = window.type
                if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                    type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                ) {
                    continue
                }
                val windowBounds = Rect()
                @Suppress("DEPRECATION")
                window.getBoundsInScreen(windowBounds)
                if (!Rect.intersects(windowBounds, corner)) continue
                val root = try { window.root } catch (_: Throwable) { null } ?: continue
                try {
                    if (findAndClickCloseNode(root, target.bounds)) {
                        handled = true
                        break
                    }
                } finally {
                    root.recycleSafely()
                }
            } catch (_: Throwable) {
                // Ignore individual window failures.
            }
        }

        // 2. Best-effort single top-right tap gesture, only after re-verifying the window exists.
        val gesturesEnabled = ((serviceInfo?.capabilities ?: 0) and
            AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        if (!handled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && gesturesEnabled) {
            val recheck = inspectWindowSnapshot()
            val stillExists = recheck.blockedFloatingWindows.any { it.packageName == target.packageName }
            recheck.release()
            if (stillExists) {
                val x = (target.bounds.right - 22f * density).coerceAtLeast(0f)
                val y = (target.bounds.top + 20f * density).coerceAtLeast(0f)
                val path = Path().apply { moveTo(x, y) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
                    .build()
                shieldHandler.post {
                    try { dispatchGesture(gesture, null, null) } catch (_: Throwable) { }
                }
                handled = true
                QaDebugLog.log("shield top-right tap dispatched pkg=${target.packageName} at ($x,$y)")
            }
        }
        return handled
    }

    private fun findAndClickCloseNode(root: AccessibilityNodeInfo, windowBounds: Rect): Boolean {
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val visited = HashSet<Int>()
            queue.add(root)
            visited.add(System.identityHashCode(root))
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (isCloseOrDismissNode(node, windowBounds) &&
                    tryClickNodeOrParent(node, root, obtained)
                ) {
                    return true
                }
                val childCount = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until childCount) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                    obtained.add(child)
                    if (visited.add(System.identityHashCode(child))) queue.add(child)
                }
            }
            return false
        } finally {
            val recycled = HashSet<Int>()
            obtained.forEach { node ->
                if (recycled.add(System.identityHashCode(node))) node.recycleSafely()
            }
        }
    }

    private fun tryClickNodeOrParent(
        node: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo,
        obtained: MutableList<AccessibilityNodeInfo>
    ): Boolean {
        var current: AccessibilityNodeInfo? = node
        val visited = HashSet<Int>()
        while (current != null && visited.add(System.identityHashCode(current))) {
            try {
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            } catch (_: Throwable) {
                // Try parent.
            }
            val parent = try { current.parent } catch (_: Throwable) { null }
            if (current !== root && current !== node) obtained.add(current)
            current = parent
        }
        return false
    }

    private fun isCloseOrDismissNode(node: AccessibilityNodeInfo, windowBounds: Rect): Boolean {
        val text = listOf(
            try { node.contentDescription?.toString() } catch (_: Throwable) { null },
            try { node.text?.toString() } catch (_: Throwable) { null }
        ).filterNotNull().joinToString(" ").lowercase()
        if (text.contains("close") || text.contains("dismiss")) return true
        return isTopRightSmallClickable(node, windowBounds)
    }

    /** Catches unlabeled OEM "×" buttons anchored in the top-right corner. */
    private fun isTopRightSmallClickable(node: AccessibilityNodeInfo, windowBounds: Rect): Boolean {
        if (windowBounds.isEmpty) return false
        val isClickable = try { node.isClickable } catch (_: Throwable) { false }
        if (!isClickable) return false
        val bounds = Rect()
        try {
            @Suppress("DEPRECATION")
            node.getBoundsInScreen(bounds)
        } catch (_: Throwable) {
            return false
        }
        if (bounds.isEmpty) return false
        val maxButton = (72f * resources.displayMetrics.density).toInt().coerceAtLeast(48)
        if (bounds.width() > maxButton || bounds.height() > maxButton) return false
        return bounds.centerX() >= windowBounds.centerX() &&
            bounds.centerY() <= windowBounds.centerY() &&
            bounds.right >= windowBounds.right - maxButton &&
            bounds.top <= windowBounds.top + maxButton
    }

    // ------------------------------------------------------------------
    // Deep Focus 5-second grace warning (state-based 500ms watchdog)
    // ------------------------------------------------------------------

    private fun isGraceWatchdogNeeded(): Boolean {
        val running = FocusSessionCoordinator.state.value as? FocusSessionState.Running ?: return false
        return running.strictAppLock &&
            DeepFocusAllowlist.isAllowlistEnabled(this@AppBlockerAccessibilityService)
    }

    private fun syncGraceWatchdog() {
        if (isGraceWatchdogNeeded()) {
            if (!graceWatchdogRunning) {
                graceWatchdogRunning = true
                graceHandler.removeCallbacks(graceWatchdogTick)
                graceHandler.post(graceWatchdogTick)
            }
        } else {
            stopGraceWatchdog()
            cancelGraceWarning()
        }
    }

    private fun stopGraceWatchdog() {
        graceWatchdogRunning = false
        graceHandler.removeCallbacks(graceWatchdogTick)
    }

    private fun evaluateDeepFocusSnapshot(snapshot: WindowSnapshot, now: Long) {
        if (!isGraceWatchdogNeeded()) {
            cancelGraceWarning()
            return
        }
        val top = snapshot.topAppPackage
        if (snapshot.isEmergencyOrLockscreen || top == null) {
            if (graceActive) {
                QaDebugLog.log("grace paused emergency=${snapshot.isEmergencyOrLockscreen} top=$top")
            }
            cancelGraceWarning()
            return
        }
        val allowed = top == packageName ||
            top in snapshot.homePackages ||
            DeepFocusAllowlist.isAllowedDuringDeepFocus(this@AppBlockerAccessibilityService, top)
        if (allowed) {
            if (graceActive) QaDebugLog.log("grace cancelled returned=$top")
            cancelGraceWarning()
            return
        }

        if (!graceActive) {
            startGraceWarning(top, now)
            return
        }

        // Countdown is deadline-based: systemui / IME / overlay events never reset it.
        if (top != graceOffendingPackage) {
            graceOffendingPackage = top
            QaDebugLog.log("grace offending switched to $top (deadline preserved)")
            overlayController.updateGraceAppLabel(appLabelFor(top))
        }
        val remainingMs = graceDeadlineElapsedMs - now
        val remainingSeconds = ceil(remainingMs / 1000.0).toInt().coerceIn(1, 5)
        if (remainingSeconds != graceLastShownSeconds) {
            graceLastShownSeconds = remainingSeconds
            overlayController.updateGraceWarning(remainingSeconds)
            QaDebugLog.log("grace tick ${remainingSeconds}s top=$top")
        }
        if (remainingMs <= 0L) {
            // Fresh ground-truth re-read at 0s before any forfeit.
            val fresh = inspectWindowSnapshot()
            val finalTop = fresh.topAppPackage
            val stillUnallowed = !fresh.isEmergencyOrLockscreen &&
                finalTop != null &&
                finalTop != packageName &&
                finalTop !in fresh.homePackages &&
                !DeepFocusAllowlist.isAllowedDuringDeepFocus(this@AppBlockerAccessibilityService, finalTop)
            fresh.release()
            cancelGraceWarning()
            if (stillUnallowed) {
                QaDebugLog.log("grace forfeit top=$finalTop")
                FocusForegroundService.forfeitStrict(
                    this@AppBlockerAccessibilityService,
                    GRACE_FORFEIT_REASON
                )
            } else {
                QaDebugLog.log("grace expired but top now allowed/emergency=$finalTop")
            }
        }
    }

    private fun startGraceWarning(topPackage: String, now: Long) {
        graceActive = true
        graceDeadlineElapsedMs = now + 5000L
        graceLastShownSeconds = 5
        graceOffendingPackage = topPackage
        FocusSessionCoordinator.graceWarningActive = true
        QaDebugLog.log("grace start top=$topPackage 5s")
        if (overlayMode == OVERLAY_SHIELD) return

        overlayMode = OVERLAY_GRACE
        overlayController.showGraceWarning(
            appLabel = appLabelFor(topPackage),
            seconds = 5,
            onGoBack = {
                cancelGraceWarning()
                val intent = Intent(this@AppBlockerAccessibilityService, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_START_TAB, MainActivity.TAB_FOCUS)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            },
            onForfeit = {
                cancelGraceWarning()
                FocusForegroundService.forfeitStrict(this@AppBlockerAccessibilityService, GRACE_FORFEIT_REASON)
            },
            onShown = { attached ->
                QaDebugLog.log("grace overlay attached=$attached")
                if (!attached) {
                    Toast.makeText(
                        this@AppBlockerAccessibilityService,
                        "Return to FocusVault — Deep Focus warning could not be displayed.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun cancelGraceWarning() {
        graceActive = false
        graceDeadlineElapsedMs = 0L
        graceLastShownSeconds = -1
        graceOffendingPackage = null
        FocusSessionCoordinator.graceWarningActive = false
        if (overlayMode == OVERLAY_GRACE) {
            dismissOverlay()
        }
    }

    private fun dismissOverlay() {
        overlayMode = OVERLAY_NONE
        shieldPackage = null
        graceActive = false
        graceDeadlineElapsedMs = 0L
        graceLastShownSeconds = -1
        graceOffendingPackage = null
        FocusSessionCoordinator.graceWarningActive = false
        stopShieldWatchdog()
        overlayController.dismiss()
    }

    // ------------------------------------------------------------------
    // Always-on Tamper Protection when enabled
    // ------------------------------------------------------------------

    private fun checkTamperProtection(
        snapshot: WindowSnapshot,
        event: AccessibilityEvent,
        now: Long
    ) {
        val top = snapshot.topAppPackage ?: return
        if (top !in snapshot.settingsPackages && snapshot.topSettingsPackage == null) {
            QaDebugLog.log("tamper skip non-settings top=$top settings=${snapshot.topSettingsPackage}")
            return
        }
        if (snapshot.isEmergencyOrLockscreen) {
            QaDebugLog.log("tamper skip emergency top=$top")
            return
        }
        if (!TamperProtection.isEnabled(this@AppBlockerAccessibilityService)) {
            QaDebugLog.log("tamper skip disabled")
            return
        }
        if (now - lastTamperBackMillis < 1000L) {
            QaDebugLog.log("tamper skip 1s throttle")
            return
        }

        val trigger = findTamperTrigger(snapshot.allWindows, event) ?: return
        lastTamperBackMillis = now
        tamperTriggerCount = if (now - lastTamperTriggerMillis <= 3000L) {
            tamperTriggerCount + 1
        } else {
            1
        }
        lastTamperTriggerMillis = now
        val action = if (tamperTriggerCount >= 2) {
            tamperTriggerCount = 0
            GLOBAL_ACTION_HOME
        } else {
            GLOBAL_ACTION_BACK
        }
        performGlobalAction(action)

        val isBlockLock = isBlockLockActive()
        val isFocus = isGraceWatchdogNeeded()
        val toast = if (isBlockLock || isFocus) {
            "Can't change FocusVault settings while Block Lock or Deep Focus is active."
        } else {
            "Turn off Tamper Protection in FocusVault Settings first."
        }
        QaDebugLog.log(
            "tamper trigger top=$top reason=${trigger.reason} " +
                "action=${if (action == GLOBAL_ACTION_HOME) "HOME" else "BACK"} " +
                "blockLock=$isBlockLock focus=$isFocus"
        )
        Toast.makeText(this@AppBlockerAccessibilityService, toast, Toast.LENGTH_SHORT).show()
    }

    private fun findTamperTrigger(
        allWindows: List<AccessibilityWindowInfo>,
        event: AccessibilityEvent
    ): TamperTrigger? {
        val eventClass = try { event.className?.toString().orEmpty().lowercase() } catch (_: Throwable) { "" }
        val texts = mutableListOf<String>()
        for (window in allWindows) {
            try {
                val type = window.type
                if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                    type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                ) {
                    continue
                }
                if (type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                    type != AccessibilityWindowInfo.TYPE_SYSTEM
                ) {
                    continue
                }
                val root = try { window.root } catch (_: Throwable) { null } ?: continue
                try {
                    collectVisibleText(root, texts)
                } finally {
                    root.recycleSafely()
                }
            } catch (_: Throwable) {
                // Ignore individual window failures.
            }
        }
        val visibleText = (texts + eventClass).joinToString(" ").lowercase()
        if (!visibleText.contains("focusvault") && !visibleText.contains(packageName.lowercase())) {
            QaDebugLog.log("tamper skip no focusvault text")
            return null
        }
        // Never block the first-time "Activate" Device Admin confirmation.
        // Word boundary prevents "activated" / "deactivate" from tripping this bypass.
        if (ACTIVATE_WORD.containsMatchIn(visibleText) && "deactivate" !in visibleText) {
            QaDebugLog.log("tamper skip first-time Activate")
            return null
        }

        // Shared multi-app list only when a list header matches AND multiple unrelated apps
        // are present AND no FocusVault destructive dialog is open.
        val mentionsSharedList = listOf(
            "downloaded apps", "device admin apps", "all apps", "select an app",
            "choose an app", "app list", "installed apps"
        ).any { visibleText.contains(it) }
        val unrelatedPackages = PACKAGE_TOKEN_REGEX.findAll(visibleText)
            .map { it.value }
            .filter {
                !it.contains("focusvault") &&
                    !it.startsWith("com.android.") &&
                    !it.startsWith("com.google.android.")
            }
            .toSet()
        val hasDestructiveDialog = eventClass.contains("DeviceAdminAdd", ignoreCase = true) ||
            "force stop" in visibleText || "uninstall" in visibleText ||
            "clear data" in visibleText || "clear storage" in visibleText ||
            "deactivate" in visibleText || "is active" in visibleText ||
            "this admin app" in visibleText
        if (mentionsSharedList && unrelatedPackages.size >= 2 && !hasDestructiveDialog) {
            QaDebugLog.log("tamper skip shared app list")
            return null
        }

        val deviceAdminDeactivate = eventClass.contains("DeviceAdminAdd", ignoreCase = true) &&
            listOf("deactivate", "is active", "this admin app").any { visibleText.contains(it) }
        val destructiveToken = TAMPER_STOP_TOKENS.firstOrNull { visibleText.contains(it) }
        if (!deviceAdminDeactivate && destructiveToken == null) {
            QaDebugLog.log("tamper skip no destructive tokens")
        }
        return when {
            deviceAdminDeactivate -> TamperTrigger("device_admin_deactivate")
            destructiveToken != null -> TamperTrigger(destructiveToken)
            else -> null
        }
    }

    private fun collectVisibleText(root: AccessibilityNodeInfo, output: MutableList<String>) {
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val visited = HashSet<Int>()
            queue.add(root)
            visited.add(System.identityHashCode(root))
            var checked = 0
            while (queue.isNotEmpty() && checked < 400) {
                val node = queue.removeFirst()
                if (!visited.add(System.identityHashCode(node))) continue
                checked++
                val text = listOf(
                    try { node.text?.toString() } catch (_: Throwable) { null },
                    try { node.contentDescription?.toString() } catch (_: Throwable) { null }
                ).filterNotNull()
                output.addAll(text)
                val childCount = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until childCount) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                    obtained.add(child)
                    queue.add(child)
                }
            }
        } finally {
            val recycled = HashSet<Int>()
            obtained.forEach { node ->
                if (recycled.add(System.identityHashCode(node))) node.recycleSafely()
            }
        }
    }

    private fun appLabelFor(packageName: String, cachedLabel: String? = null): String {
        if (!cachedLabel.isNullOrBlank()) return cachedLabel
        return try {
            packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            packageName
        }
    }

    private fun loadImePackages(): Set<String> {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return emptySet()
        return imm.enabledInputMethodList.mapNotNull { it.packageName }.toSet()
    }

    private fun AccessibilityNodeInfo?.recycleSafely() {
        try { @Suppress("DEPRECATION") this?.recycle() } catch (_: Throwable) { }
    }

    private fun AccessibilityWindowInfo?.recycleSafely() {
        try { @Suppress("DEPRECATION") this?.recycle() } catch (_: Throwable) { }
    }

    override fun onInterrupt() {
        stopGraceWatchdog()
        stopShieldWatchdog()
        expirationJob?.cancel()
        dismissOverlay()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopGraceWatchdog()
        stopShieldWatchdog()
        expirationJob?.cancel()
        dismissOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        FocusSessionCoordinator.accessibilityMonitoring = false
        stopGraceWatchdog()
        stopShieldWatchdog()
        expirationJob?.cancel()
        dismissOverlay()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val OVERLAY_NONE = 0
        const val OVERLAY_SHIELD = 1
        const val OVERLAY_GRACE = 2

        const val GRACE_FORFEIT_REASON =
            "Strict App Lock triggered: stayed on a non-allowed app during Deep Focus."

        val ACTIVATE_WORD = Regex("\\bactivate\\b")
        val PACKAGE_TOKEN_REGEX = Regex("[a-z0-9_]+(?:\\.[a-z0-9_]+){1,}")

        val TAMPER_STOP_TOKENS = listOf(
            "tapping stop",
            "stop focusvault",
            "about this function",
            "shortcut",
            "force stop",
            "clear storage",
            "clear data",
            "storage usage",
            "uninstall",
            "deactivate",
            "disable",
            "revoke",
            "allow restricted",
            "display over other apps",
            "notification access",
            "app info",
            "modify system",
            "background activity",
            "auto-launch"
        )
    }
}
