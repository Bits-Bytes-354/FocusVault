package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.MainActivity
import com.focusvault.wallet.R
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.domain.DeepFocusAllowlist
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.domain.PermissionChecker
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState
import com.focusvault.wallet.domain.TamperProtection
import com.focusvault.wallet.ui.lock.BiometricConfirmActivity
import com.focusvault.wallet.ui.lock.LockActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private data class FloatingWindowInfo(
    val window: AccessibilityWindowInfo,
    val packageName: String,
    val bounds: Rect
)

private enum class ForceStopAfterAction { HOME, FOCUS }

private data class PendingForceStop(
    val targetPackage: String,
    val afterAction: ForceStopAfterAction,
    val expiresAtMs: Long,
    var ignoreHomeUntilMs: Long = 0L,
    var launchedAppInfo: Boolean = false,
    var clickedForceStop: Boolean = false,
    var clickedConfirm: Boolean = false
)

class AppBlockerAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val blockedAppsCache = ConcurrentHashMap<String, BlockedAppEntity>()
    private val overlayController = BlockerOverlayController(this)

    @Volatile
    private var currentForegroundPackage: String? = null

    @Volatile
    private var homePackages: Set<String> = emptySet()

    @Volatile
    private var imePackages: Set<String> = emptySet()

    @Volatile
    private var latestSettingsLockState: SettingsLockState = SettingsLockState()

    @Volatile
    private var graceActive: Boolean = false

    @Volatile
    private var graceOffendingPackage: String? = null

    @Volatile
    private var lastWindowsChangedMillis: Long = 0L

    @Volatile
    private var lastFloatingScanMillis: Long = 0L

    @Volatile
    private var lastTamperBackMillis: Long = 0L

    @Volatile
    private var lastAccessibilityEnabled: Boolean = false

    @Volatile
    private var accessibilityEnabledSinceMs: Long = 0L

    @Volatile
    private var pendingForceStop: PendingForceStop? = null

    @Volatile
    private var overlayCheckoutOpen: Boolean = false

    @Volatile
    private var overlayCheckoutPackage: String? = null

    @Volatile
    private var selectedCheckoutMinutes: Int = 15

    @Volatile
    private var selectedCheckoutCardId: Int = 0

    @Volatile
    private var checkoutErrorMessage: String? = null

    @Volatile
    private var checkoutSubmitting: Boolean = false

    @Volatile
    private var candidateFloatingPackage: String? = null

    @Volatile
    private var candidateFloatingSinceMs: Long = 0L

    @Volatile
    private var floatingCandidatePending: Boolean = false

    @Volatile
    private var latestWalletCredits: Double = 0.0

    @Volatile
    private var latestCards: List<OverlayCardInfo> = emptyList()

    @Volatile
    private var lockActivityOpenForPackage: String? = null

    @Volatile
    private var floatingOnlyPackage: String? = null

    @Volatile
    private var lastLockLaunchPackage: String? = null

    @Volatile
    private var lastLockLaunchMillis: Long = 0L

    @Volatile
    private var forceStopCooldownPackage: String? = null

    @Volatile
    private var forceStopCooldownUntilMs: Long = 0L

    private val restrictedSettingsSetupUntilMs =
        SystemClock.elapsedRealtime() + 120_000L

    private val paymentResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pkg = intent?.getStringExtra(BiometricConfirmActivity.EXTRA_PACKAGE_NAME)
            when (intent?.action) {
                BiometricConfirmActivity.ACTION_PAYMENT_SUCCEEDED -> {
                    checkoutSubmitting = false
                    if (pkg != null) {
                        val unlockedUntil = intent.getLongExtra(BiometricConfirmActivity.EXTRA_UNLOCKED_UNTIL, 0L)
                        blockedAppsCache[pkg]?.let { entity ->
                            blockedAppsCache[pkg] = entity.copy(unlockedUntilElapsedRealtime = unlockedUntil)
                        }
                    }
                    if (pkg == null || pkg == overlayCheckoutPackage || pkg == shieldPackage) {
                        overlayCheckoutOpen = false
                        overlayCheckoutPackage = null
                        checkoutErrorMessage = null
                        floatingOnlyPackage = null
                        dismissOverlay()
                        if (pkg != null) MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, pkg)
                    }
                }
                BiometricConfirmActivity.ACTION_PAYMENT_FAILED,
                BiometricConfirmActivity.ACTION_PAYMENT_CANCELLED -> {
                    checkoutSubmitting = false
                    if (overlayCheckoutOpen) {
                        checkoutErrorMessage = if (intent?.action == BiometricConfirmActivity.ACTION_PAYMENT_FAILED) {
                            "Payment failed. App remains blocked."
                        } else {
                            null
                        }
                        refreshOverlayCheckout()
                    }
                }
            }
        }
    }

    private var forceStopTimeoutRunnable: Runnable? = null
    private var forceStopPollRunnable: Runnable? = null
    private var forceStopLaunchRunnable: Runnable? = null
    private var classificationRunnable: Runnable? = null
    private var floatingSettleRunnable: Runnable? = null
    private var shieldVerifyRunnable: Runnable? = null
    private var tamperTriggerCount: Int = 0
    private var overlayMode: Int = OVERLAY_NONE
    private var shieldPackage: String? = null
    private var expirationJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as FocusVaultApp
        homePackages = app.installedAppsRepository.getHomeLauncherPackages()
        imePackages = loadImePackages()
        lastAccessibilityEnabled = PermissionChecker.isAccessibilityEnabled(this@AppBlockerAccessibilityService)
        accessibilityEnabledSinceMs = 0L
        FocusSessionCoordinator.accessibilityMonitoring = true
        val receiverFilter = IntentFilter().apply {
            addAction(BiometricConfirmActivity.ACTION_PAYMENT_SUCCEEDED)
            addAction(BiometricConfirmActivity.ACTION_PAYMENT_FAILED)
            addAction(BiometricConfirmActivity.ACTION_PAYMENT_CANCELLED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(paymentResultReceiver, receiverFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(paymentResultReceiver, receiverFilter)
            }
        } catch (_: Throwable) {
            // Ignore duplicate registration.
        }

        serviceScope.launch {
            app.walletRepository.walletFlow.collect { wallet ->
                latestWalletCredits = wallet.availableCredits
                if (overlayCheckoutOpen) refreshOverlayCheckout()
            }
        }
        serviceScope.launch {
            app.walletRepository.cardsFlow.collect { cards ->
                latestCards = cards.map {
                    OverlayCardInfo(it.id, it.cardName, it.last4, it.rateMultiplier)
                }
                if (overlayCheckoutOpen) refreshOverlayCheckout()
            }
        }

        serviceScope.launch {
            app.walletRepository.blockedAppsFlow.collect { list ->
                val stalePackages = blockedAppsCache.keys.filter { it !in list.map { app -> app.packageName }.toSet() }
                blockedAppsCache.clear()
                list.forEach { blockedAppsCache[it.packageName] = it }
                stalePackages.forEach { MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, it) }

                // Immediately clear any overlay/paywall for now-unlocked or removed packages.
                val nowElapsed = SystemClock.elapsedRealtime()
                val visiblePkgs = setOfNotNull(shieldPackage, overlayCheckoutPackage, floatingOnlyPackage)
                visiblePkgs.forEach { pkg ->
                    val entity = blockedAppsCache[pkg]
                    if (entity == null || nowElapsed < entity.unlockedUntilElapsedRealtime) {
                        MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, pkg)
                        overlayCheckoutOpen = false
                        overlayCheckoutPackage = null
                        checkoutSubmitting = false
                        candidateFloatingPackage = null
                        dismissOverlay()
                        finishStrandedLockActivity(pkg)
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
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        val now = SystemClock.elapsedRealtime()

        // Adding TYPE_ACCESSIBILITY_OVERLAY emits a window event with our own package.
        // Ignore self-events unless MainActivity itself is resumed (user returned).
        if (pkg == packageName) {
            if (FocusSessionCoordinator.isMainActivityResumed) {
                cancelGraceWarning()
            }
            return
        }

        // Ignore transient screenshot / systemui / IME / toast windows so they cannot
        // restart the grace countdown or dismiss an active floating-window shield.
        if (pkg.isNotEmpty() && isTransientSystemPackage(pkg)) return
        if (graceActive && (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
        ) {
            return
        }

        // Our Home-first App Info Force Stop flow owns all events until it completes.
        val stopping = pendingForceStop
        if (stopping != null) {
            if (pkg in homePackages && now < stopping.ignoreHomeUntilMs) return
            if (pkg in TAMPER_SETTINGS_PACKAGES) {
                handlePendingForceStop()
            }
            return
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            FocusSessionCoordinator.lastForegroundPackage = pkg
            enforceDeepFocusOnForeground(pkg)

            if (shouldIgnorePackage(pkg)) {
                if (pkg in homePackages) {
                    currentForegroundPackage = pkg
                    expirationJob?.cancel()
                }
            } else {
                currentForegroundPackage = pkg
                val blocked = blockedAppsCache[pkg]
                if (blocked == null) {
                    expirationJob?.cancel()
                    MediaStopper.releaseBlockedPackage(this, pkg)
                } else {
                    // Debounce 180ms so OxygenOS icon-zoom launch animation settles
                    // before deciding floating vs fullscreen.
                    scheduleWindowClassification(pkg)
                }
            }
        }

        val shouldScan = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
                now - lastWindowsChangedMillis >= 150L
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> true
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                now - lastFloatingScanMillis >= 300L
            else -> false
        }
        if (shouldScan) {
            lastWindowsChangedMillis = now
            lastFloatingScanMillis = now
            handleWindowScan()
        }
    }

    /** Waits for launch/floating animation to settle before classifying a blocked window. */
    private fun scheduleWindowClassification(packageName: String) {
        classificationRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (pendingForceStop == null) classifyBlockedWindow(packageName)
        }
        classificationRunnable = runnable
        mainHandler.postDelayed(runnable, 180L)
    }

    private fun classifyBlockedWindow(packageName: String) {
        if (pendingForceStop != null) return
        val blocked = blockedAppsCache[packageName] ?: return
        val now = SystemClock.elapsedRealtime()
        if (now < blocked.unlockedUntilElapsedRealtime) {
            MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, packageName)
            dismissOverlayIfForPackage(packageName)
            scheduleExpirationLock(packageName, blocked.unlockedUntilElapsedRealtime)
            return
        }
        expirationJob?.cancel()
        MediaStopper.guardBlockedPackage(this@AppBlockerAccessibilityService, packageName)
        if (isFullscreenApplicationWindow(packageName)) {
            // Confirmed normal fullscreen launch: LockActivity only, no floating overlay.
            if (overlayMode == OVERLAY_SHIELD) dismissOverlay()
            overlayCheckoutOpen = false
            overlayCheckoutPackage = null
            floatingOnlyPackage = null
            floatingCandidatePending = false
            candidateFloatingPackage = null
            launchLockScreen(packageName, bypassCooldown = true)
            return
        }
        val floating = findBlockedFloatingWindow(setOf(packageName))
        val hasFloating = if (floating != null) {
            try { true } finally { floating.window.recycleSafely() }
        } else {
            false
        }
        if (hasFloating) {
            MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
            finishStrandedLockActivity(packageName)
            maybeShowShield(packageName)
        } else if (floatingCandidatePending) {
            scheduleFloatingSettleRetry(packageName, 1)
        }
    }

    /** Guarantees a delayed re-check even if OxygenOS emits no further window events. */
    private fun scheduleFloatingSettleRetry(packageName: String, attempt: Int) {
        if (attempt > 3 || pendingForceStop != null || overlayMode == OVERLAY_SHIELD) return
        floatingSettleRunnable?.let { mainHandler.removeCallbacks(it) }
        val retry = Runnable {
            floatingSettleRunnable = null
            if (pendingForceStop != null || overlayMode == OVERLAY_SHIELD) return@Runnable
            if (!isCurrentlyLocked(packageName)) return@Runnable
            val floating = findBlockedFloatingWindow(setOf(packageName))
            val found = if (floating != null) {
                try { true } finally { floating.window.recycleSafely() }
            } else {
                false
            }
            if (found) {
                MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
                finishStrandedLockActivity(packageName)
                maybeShowShield(packageName)
            } else if (floatingCandidatePending) {
                scheduleFloatingSettleRetry(packageName, attempt + 1)
            }
        }
        floatingSettleRunnable = retry
        mainHandler.postDelayed(retry, 400L)
    }

    /** Only packages that are blocked AND not currently inside a paid unlock window. */
    private fun currentlyLockedPackages(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        return blockedAppsCache.entries
            .filter { it.value.unlockedUntilElapsedRealtime <= now }
            .map { it.key }
            .toSet()
    }

    private fun isCurrentlyLocked(packageName: String): Boolean {
        val entity = blockedAppsCache[packageName] ?: return false
        return entity.unlockedUntilElapsedRealtime <= SystemClock.elapsedRealtime()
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
        if (blocked.unlockedUntilElapsedRealtime > 0L) {
            serviceScope.launch {
                (application as FocusVaultApp).walletRepository
                    .clearExpiredUnlockIfNeeded(blocked.packageName, SystemClock.elapsedRealtime())
            }
        }
        scheduleWindowClassification(blocked.packageName)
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
                now >= latest.unlockedUntilElapsedRealtime &&
                pendingForceStop == null
            ) {
                (application as FocusVaultApp).walletRepository
                    .clearExpiredUnlockIfNeeded(packageName, now)
                launchLockScreen(packageName)
            }
        }
    }

    private fun launchLockScreen(
        packageName: String,
        bypassCooldown: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()
        if (!bypassCooldown &&
            packageName == lastLockLaunchPackage &&
            now - lastLockLaunchMillis < 1200L
        ) {
            return
        }
        lastLockLaunchPackage = packageName
        lastLockLaunchMillis = now
        lockActivityOpenForPackage = packageName
        val targetedHandled = MediaStopper.stopTargetedMedia(this, packageName)
        val intent = Intent(this, LockActivity::class.java).apply {
            putExtra(LockActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(LockActivity.EXTRA_TARGETED_MEDIA_HANDLED, targetedHandled)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            lockActivityOpenForPackage = null
        }
    }

    private fun finishStrandedLockActivity(expectedPackage: String? = null) {
        val openPkg = lockActivityOpenForPackage ?: return
        if (expectedPackage != null && expectedPackage != openPkg) return
        lockActivityOpenForPackage = null
        val intent = Intent(LockActivity.ACTION_FINISH_PAYWALL)
            .setPackage(packageName)
            .putExtra(LockActivity.EXTRA_PACKAGE_NAME, openPkg)
        try { sendBroadcast(intent) } catch (_: Throwable) { }
    }

    private fun handleWindowScan() {
        if (pendingForceStop != null) return
        val blockedPackages = currentlyLockedPackages()

        val shieldedPkg = shieldPackage
        if (shieldedPkg != null && shieldedPkg !in blockedPackages) {
            dismissOverlayIfForPackage(shieldedPkg)
            return
        }
        if (overlayCheckoutPackage != null && overlayCheckoutPackage !in blockedPackages) {
            dismissOverlayIfForPackage(overlayCheckoutPackage!!)
            return
        }

        // Floating -> Maximized fullscreen transition: switch cleanly to LockActivity.
        if (overlayMode == OVERLAY_SHIELD && shieldedPkg != null &&
            shieldedPkg in blockedPackages &&
            !(shieldedPkg == overlayCheckoutPackage && overlayCheckoutOpen) &&
            isFullscreenApplicationWindow(shieldedPkg)
        ) {
            overlayCheckoutOpen = false
            overlayCheckoutPackage = null
            dismissOverlay()
            launchLockScreen(shieldedPkg, bypassCooldown = true)
            return
        }

        val floating = if (blockedPackages.isEmpty()) {
            null
        } else {
            findBlockedFloatingWindow(blockedPackages)
        }

        var floatingStillVisible = false
        var floatingPkg: String? = null
        if (floating != null) {
            try {
                floatingPkg = floating.packageName
                MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, floating.packageName)
                floatingStillVisible = true
            } finally {
                floating.window.recycleSafely()
            }
        }

        if (floatingStillVisible && floatingPkg != null) {
            maybeShowShield(floatingPkg)
            scheduleShieldVerify()
        } else {
            floatingOnlyPackage = null
            if (floatingCandidatePending) {
                val candidate = candidateFloatingPackage ?: blockedPackages.firstOrNull()
                if (candidate != null) scheduleFloatingSettleRetry(candidate, 1)
            }
            if (overlayMode == OVERLAY_SHIELD && !overlayCheckoutOpen && !hasTransientSystemWindow()) {
                // Instant dismissal once service.windows has no floating/PiP window.
                dismissOverlay()
            } else if (overlayMode == OVERLAY_SHIELD) {
                scheduleShieldVerify()
            }
            val openPaywallPkg = lockActivityOpenForPackage
            if (openPaywallPkg != null &&
                (openPaywallPkg !in blockedPackages || !isFullscreenApplicationWindow(openPaywallPkg))
            ) {
                finishStrandedLockActivity(openPaywallPkg)
            }
        }

        val foreground = currentForegroundPackage ?: FocusSessionCoordinator.lastForegroundPackage
        if (foreground != null) {
            checkTamperProtection(foreground)
        }
    }

    /** Delayed follow-up check so OxygenOS TYPE_WINDOWS_CHANGED closes never strand the overlay. */
    private fun scheduleShieldVerify() {
        if (pendingForceStop != null || overlayMode != OVERLAY_SHIELD) return
        shieldVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        val check = Runnable {
            shieldVerifyRunnable = null
            if (pendingForceStop != null || overlayMode != OVERLAY_SHIELD) return@Runnable
            val pkg = shieldPackage
            if (pkg == null) {
                if (!hasTransientSystemWindow()) dismissOverlay()
                return@Runnable
            }
            if (overlayCheckoutOpen) return@Runnable
            val floating = findBlockedFloatingWindow(setOf(pkg))
            val stillFloating = if (floating != null) {
                try { true } finally { floating.window.recycleSafely() }
            } else {
                false
            }
            if (!stillFloating && !hasTransientSystemWindow()) {
                floatingOnlyPackage = null
                dismissOverlay()
            }
        }
        shieldVerifyRunnable = check
        mainHandler.postDelayed(check, 250L)
    }

    /**
     * Detects PiP or ANY smaller-than-screen application window (OnePlus Flexible Window,
     * Samsung Pop-up View, Xiaomi Floating Window) owned by a blocked package.
     * Caller owns [FloatingWindowInfo.window] and must recycle it in finally.
     *
     * No automated clicks, gestures, or interaction with the blocked app's window:
     * ghost clicks shrank / expanded floating windows on OnePlus.
     */
    private fun findBlockedFloatingWindow(blockedPackages: Set<String>): FloatingWindowInfo? {
        if (blockedPackages.isEmpty()) return null
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return null
        var result: FloatingWindowInfo? = null
        var candidatePkg: String? = null
        try {
            val metrics = resources.displayMetrics
            val minWidth = metrics.widthPixels * 0.92f
            val minHeight = metrics.heightPixels * 0.92f
            val now = SystemClock.elapsedRealtime()

            // Launcher Overview / Recents or an active Home gesture shows a focused
            // launcher window above shrinking app cards; never treat those as floating.
            var launcherOverviewActive = false
            for (window in allWindows) {
                try {
                    val root = window.root ?: continue
                    val wPkg = try {
                        root.packageName?.toString()
                    } finally {
                        root.recycleSafely()
                    } ?: continue
                    // Only a *focused* launcher window means Recents/Overview.
                    // OxygenOS often leaves the launcher isActive=true behind a freeform window.
                    if (wPkg in homePackages &&
                        (try { window.isFocused } catch (_: Throwable) { false })
                    ) {
                        launcherOverviewActive = true
                        break
                    }
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }

            for (window in allWindows) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        window.type != AccessibilityWindowInfo.TYPE_APPLICATION
                    ) {
                        continue
                    }
                    val root = window.root ?: continue
                    val pkg = try {
                        root.packageName?.toString()
                    } finally {
                        root.recycleSafely()
                    } ?: continue
                    if (pkg !in blockedPackages) continue
                    val bounds = Rect()
                    @Suppress("DEPRECATION")
                    window.getBoundsInScreen(bounds)
                    val isSmallerThanScreen = !bounds.isEmpty() &&
                        (bounds.width() < minWidth || bounds.height() < minHeight)
                    val isPip = try {
                        window.isInPictureInPictureMode
                    } catch (_: Throwable) {
                        false
                    }
                    if (!isPip && !isSmallerThanScreen) continue
                    if (!isPip) {
                        if (launcherOverviewActive && !(try { window.isFocused } catch (_: Throwable) { false })) {
                            continue
                        }
                        // Require a stable ~350ms non-PiP small window so Home/Recents
                        // shrink animations cannot be mistaken for a real floating window.
                        // Never reset the start timestamp on repeated scans, or continuous
                        // TYPE_WINDOWS_CHANGED events would starve stability forever.
                        if (candidateFloatingPackage != pkg) {
                            candidateFloatingSinceMs = now
                            candidatePkg = pkg
                            continue
                        }
                        if (now - candidateFloatingSinceMs < 350L) {
                            candidatePkg = pkg
                            continue
                        }
                    }
                    result = FloatingWindowInfo(window, pkg, bounds)
                    break
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }
        } finally {
            allWindows.forEach { window -> if (window !== result?.window) window.recycleSafely() }
        }
        if (candidatePkg == null && result == null) {
            candidateFloatingPackage = null
            candidateFloatingSinceMs = 0L
            floatingCandidatePending = false
        } else {
            candidateFloatingPackage = candidatePkg
            floatingCandidatePending = result == null && candidatePkg != null
        }
        return result
    }

    private fun maybeShowShield(packageName: String) {
        if (!isCurrentlyLocked(packageName)) return
        if (overlayMode == OVERLAY_GRACE) return
        if (overlayCheckoutOpen) return
        if (packageName == forceStopCooldownPackage &&
            SystemClock.elapsedRealtime() < forceStopCooldownUntilMs
        ) {
            return
        }
        if (overlayMode == OVERLAY_SHIELD && shieldPackage == packageName) return
        dismissOverlay()
        finishStrandedLockActivity(packageName)

        val entity = blockedAppsCache[packageName]
        val appLabel = entity?.appName ?: try {
            packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            packageName
        }
        val ratePerMin = entity?.costPerMinute ?: 1.0
        overlayMode = OVERLAY_SHIELD
        shieldPackage = packageName
        floatingOnlyPackage = packageName
        overlayController.showFloatingWindowShield(
            blockedPackage = packageName,
            appLabel = appLabel,
            ratePerMin = ratePerMin,
            onUnlock = { openOverlayCheckout(packageName) },
            onStartFocus = {
                startFloatingWindowCloseFlow(packageName, ForceStopAfterAction.FOCUS)
            },
            onBackHome = {
                startFloatingWindowCloseFlow(packageName, ForceStopAfterAction.HOME)
            },
            onDismissOverlay = {
                floatingOnlyPackage = null
                dismissOverlay()
            },
            onShown = { attached ->
                if (!attached && overlayMode == OVERLAY_SHIELD) {
                    dismissOverlay()
                    launchLockScreen(packageName)
                }
            }
        )
    }

    private fun openOverlayCheckout(packageName: String) {
        overlayCheckoutOpen = true
        overlayCheckoutPackage = packageName
        selectedCheckoutMinutes = 15
        checkoutErrorMessage = null
        refreshOverlayCheckout()
    }

    private fun selectedOverlayCard(): OverlayCardInfo {
        return latestCards.firstOrNull { it.id == selectedCheckoutCardId }
            ?: latestCards.firstOrNull()
            ?: OverlayCardInfo(1, "Focus Debit", "4092", 1.0)
    }

    private fun refreshOverlayCheckout() {
        val pkg = overlayCheckoutPackage ?: return
        val entity = blockedAppsCache[pkg]
        val appLabel = entity?.appName ?: pkg
        val ratePerMin = entity?.costPerMinute ?: 1.0
        overlayController.showCheckoutState(
            appLabel = appLabel,
            ratePerMin = ratePerMin,
            availableCredits = latestWalletCredits,
            cards = latestCards,
            selectedCardId = selectedOverlayCard().id,
            selectedMinutes = selectedCheckoutMinutes,
            errorMessage = checkoutErrorMessage,
            onSelectMinutes = { mins ->
                selectedCheckoutMinutes = mins
                refreshOverlayCheckout()
            },
            onSelectCard = { currentId ->
                if (latestCards.isEmpty()) {
                    selectedCheckoutCardId = 1
                    refreshOverlayCheckout()
                } else {
                    val idx = latestCards.indexOfFirst { it.id == currentId }
                    val next = latestCards[(idx + 1) % latestCards.size]
                    selectedCheckoutCardId = next.id
                    serviceScope.launch {
                        (application as FocusVaultApp).walletRepository.selectCard(next.id)
                    }
                    refreshOverlayCheckout()
                }
            },
            onPay = { requestOverlayPayment(pkg, appLabel, ratePerMin) },
            onBack = {
                overlayCheckoutOpen = false
                overlayCheckoutPackage = null
                checkoutErrorMessage = null
                checkoutSubmitting = false
                sendCancelBiometric()
                // Force a clean transition back to the App Blocked panel.
                overlayMode = OVERLAY_NONE
                shieldPackage = null
                maybeShowShield(pkg)
            },
            onDismissOverlay = {
                overlayCheckoutOpen = false
                overlayCheckoutPackage = null
                checkoutSubmitting = false
                floatingOnlyPackage = null
                sendCancelBiometric()
                dismissOverlay()
            }
        )
    }

    private fun requestOverlayPayment(
        packageName: String,
        appLabel: String,
        ratePerMin: Double
    ) {
        val card = selectedOverlayCard()
        val totalCost = EconomyCalculator.calculateUnlockCost(
            durationMinutes = selectedCheckoutMinutes,
            costPerMinute = ratePerMin,
            cardRateMultiplier = card.rateMultiplier
        )
        if (latestWalletCredits < totalCost) {
            checkoutErrorMessage = "Insufficient credits."
            refreshOverlayCheckout()
            return
        }
        checkoutErrorMessage = null
        checkoutSubmitting = true
        sendCancelBiometric()
        // Overlay stays visible; BiometricConfirmActivity is translucent above it.
        val intent = Intent(this@AppBlockerAccessibilityService, BiometricConfirmActivity::class.java).apply {
            putExtra(BiometricConfirmActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(BiometricConfirmActivity.EXTRA_MINUTES, selectedCheckoutMinutes)
            putExtra(BiometricConfirmActivity.EXTRA_TOTAL_COST, totalCost)
            putExtra(BiometricConfirmActivity.EXTRA_APP_LABEL, appLabel)
            putExtra(BiometricConfirmActivity.EXTRA_CARD_LAST4, card.last4)
            putExtra(BiometricConfirmActivity.EXTRA_CARD_MULTIPLIER, card.rateMultiplier)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            checkoutSubmitting = false
            checkoutErrorMessage = "Could not open confirmation."
            refreshOverlayCheckout()
        }
    }

    private fun sendCancelBiometric() {
        val intent = Intent(BiometricConfirmActivity.ACTION_CANCEL_BIOMETRIC)
            .setPackage(packageName)
        try { sendBroadcast(intent) } catch (_: Throwable) { }
    }

    /**
     * Safe half-screen test flow.
     * HOOK (upcoming fullscreen Step 2): bind KEYCODE_BACK on the fullscreen overlay to
     * call startFloatingWindowCloseFlow(blockedPackage, ForceStopAfterAction.HOME).
     * Keep FLAG_NOT_FOCUSABLE during this test and whenever pendingForceStop is running
     * so Settings' App Info / Force Stop dialogs remain interactive behind the overlay.
     */
    private fun startFloatingWindowCloseFlow(
        blockedPackage: String,
        afterAction: ForceStopAfterAction
    ) {
        MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, blockedPackage)
        val now = SystemClock.elapsedRealtime()
        val pending = PendingForceStop(
            targetPackage = blockedPackage,
            afterAction = afterAction,
            expiresAtMs = now + 4000L,
            ignoreHomeUntilMs = now + 1200L
        )
        pendingForceStop = pending
        overlayCheckoutOpen = false
        overlayCheckoutPackage = null
        checkoutSubmitting = false
        floatingOnlyPackage = null
        sendCancelBiometric()
        finishStrandedLockActivity(blockedPackage)
        val appLabel = blockedAppsCache[blockedPackage]?.appName ?: blockedPackage
        overlayController.showClosingState(
            appLabel = appLabel,
            onDismissOverlay = {
                cancelPendingForceStop()
                dismissOverlay()
            }
        )
        clearForceStopHandlers()

        // Step 1: Home first to shrink OEM centered floating windows into a corner mini-box.
        mainHandler.post {
            if (pendingForceStop !== pending) return@post
            pending.ignoreHomeUntilMs = SystemClock.elapsedRealtime() + 1200L
            try { performGlobalAction(GLOBAL_ACTION_HOME) } catch (_: Throwable) { }
            // Step 2: after ~350ms, open App Info with the center unobstructed.
            val launch = Runnable { launchAppInfoIfPending(pending) }
            forceStopLaunchRunnable = launch
            mainHandler.postDelayed(launch, 350L)
            // Retry Force Stop + confirmation every 200ms up to the 4s fail-safe.
            val poll = object : Runnable {
                override fun run() {
                    if (pendingForceStop !== pending) return
                    handlePendingForceStop()
                    if (pendingForceStop === pending) {
                        forceStopPollRunnable = this
                        mainHandler.postDelayed(this, 200L)
                    }
                }
            }
            forceStopPollRunnable = poll
            mainHandler.postDelayed(poll, 450L)
            val timeout = Runnable {
                if (pendingForceStop === pending) failPendingForceStop(pending)
            }
            forceStopTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, 4200L)
        }
    }

    private fun launchAppInfoIfPending(pending: PendingForceStop) {
        if (pendingForceStop !== pending || pending.launchedAppInfo) return
        pending.launchedAppInfo = true
        val appInfo = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", pending.targetPackage, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        try {
            startActivity(appInfo)
        } catch (_: Throwable) {
            failPendingForceStop(pending)
        }
    }

    private fun handlePendingForceStop() {
        val pending = pendingForceStop ?: return
        if (SystemClock.elapsedRealtime() > pending.expiresAtMs) {
            failPendingForceStop(pending)
            return
        }
        // rootInActiveWindow can point to our own TYPE_ACCESSIBILITY_OVERLAY while it is
        // visible, so search every Settings window (App Info + separate alert dialog) from
        // service.windows instead.
        withSettingsWindowRoots { root ->
            var target: AccessibilityNodeInfo? = null
            try {
                if (!pending.clickedForceStop) {
                    target = findEnabledClickableNode(root, "force stop", excludeCancel = false)
                    if (target != null) {
                        val enabled = try { target.isEnabled } catch (_: Throwable) { false }
                        val clicked = if (enabled) {
                            try { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Throwable) { false }
                        } else {
                            false
                        }
                        if (clicked) {
                            pending.clickedForceStop = true
                        } else if (!enabled || nodeText(target).contains("force stop")) {
                            // Already stopped (disabled Force Stop button) — skip confirmation.
                            pending.clickedForceStop = true
                            pending.clickedConfirm = true
                        }
                    }
                } else if (!pending.clickedConfirm) {
                    target = findEnabledClickableNode(root, "force stop", "ok", excludeCancel = true)
                    if (target != null) {
                        val clicked = try {
                            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        } catch (_: Throwable) {
                            false
                        }
                        if (clicked) pending.clickedConfirm = true
                    }
                }
                if (pending.clickedConfirm) {
                    completePendingForceStop()
                    return@withSettingsWindowRoots true
                }
                false
            } finally {
                if (target != null && target !== root) target.recycleSafely()
            }
        }
    }

    private fun failPendingForceStop(pending: PendingForceStop) {
        if (pendingForceStop !== pending) return
        val now = SystemClock.elapsedRealtime()
        forceStopCooldownPackage = pending.targetPackage
        forceStopCooldownUntilMs = now + 4000L
        cancelPendingForceStop()
        dismissOverlay()
        val appLabel = blockedAppsCache[pending.targetPackage]?.appName ?: pending.targetPackage
        Toast.makeText(
            this@AppBlockerAccessibilityService,
            "Could not auto-close $appLabel — tap Force stop manually.",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun completePendingForceStop() {
        val pending = pendingForceStop ?: return
        cancelPendingForceStop()
        dismissOverlay()
        when (pending.afterAction) {
            ForceStopAfterAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            ForceStopAfterAction.FOCUS -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_START_TAB, MainActivity.TAB_FOCUS)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            }
        }
    }

    private fun findEnabledClickableNode(
        root: AccessibilityNodeInfo,
        vararg keywords: String,
        excludeCancel: Boolean
    ): AccessibilityNodeInfo? {
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        var found: AccessibilityNodeInfo? = null
        return try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val visited = HashSet<Int>()
            visited.add(System.identityHashCode(root))
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                val text = nodeText(node)
                val matches = keywords.any { text.contains(it) } &&
                    (!excludeCancel || !text.contains("cancel"))
                val clickable = try { node.isClickable } catch (_: Throwable) { false }
                val enabled = try { node.isEnabled } catch (_: Throwable) { false }
                if (matches && clickable) {
                    found = node
                    break
                }
                val parent = try { node.parent } catch (_: Throwable) { null }
                if (parent != null) {
                    obtained.add(parent)
                    val parentText = nodeText(parent)
                    val parentMatches = keywords.any { parentText.contains(it) } &&
                        (!excludeCancel || !parentText.contains("cancel"))
                    val parentClickable = try { parent.isClickable } catch (_: Throwable) { false }
                    val parentEnabled = try { parent.isEnabled } catch (_: Throwable) { false }
                    if (visited.add(System.identityHashCode(parent))) {
                        if (parentMatches && parentClickable) {
                            found = parent
                            break
                        }
                    }
                }
                if (matches && !enabled) {
                    // Disabled button (e.g. Force Stop greyed out) is still useful as a signal.
                    found = node
                    break
                }
                val count = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null }
                    if (child != null) {
                        obtained.add(child)
                        if (visited.add(System.identityHashCode(child))) queue.add(child)
                    }
                }
            }
            found
        } finally {
            obtained.forEach { node -> if (node !== found && node !== root) node.recycleSafely() }
        }
    }

    private fun enforceDeepFocusOnForeground(pkg: String) {
        val running = FocusSessionCoordinator.state.value as? FocusSessionState.Running
        if (running == null || !running.strictAppLock ||
            !DeepFocusAllowlist.isAllowlistEnabled(this@AppBlockerAccessibilityService)
        ) {
            cancelGraceWarning()
            return
        }
        if (DeepFocusAllowlist.isAllowedDuringDeepFocus(this@AppBlockerAccessibilityService, pkg)) {
            if (graceActive) {
                if (FocusSessionCoordinator.isMainActivityResumed ||
                    isFullscreenApplicationWindow(pkg)
                ) {
                    cancelGraceWarning()
                }
            }
            return
        }

        if (graceActive && graceOffendingPackage == pkg) return
        cancelGraceWarning()
        graceActive = true
        graceOffendingPackage = pkg
        FocusSessionCoordinator.graceWarningActive = true
        overlayMode = OVERLAY_GRACE
        val reason = "Strict App Lock triggered: stayed on a non-allowed app during Deep Focus."

        overlayController.showGraceWarning(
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
                FocusForegroundService.forfeitStrict(this@AppBlockerAccessibilityService, reason)
            },
            onShown = { attached ->
                if (!attached && graceActive && graceOffendingPackage == pkg) {
                    cancelGraceWarning()
                    FocusForegroundService.forfeitStrict(this@AppBlockerAccessibilityService, reason)
                }
            }
        )
    }

    private fun isFullscreenApplicationWindow(pkg: String): Boolean {
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return false
        var matched = false
        try {
            val metrics = resources.displayMetrics
            for (window in allWindows) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        window.type != AccessibilityWindowInfo.TYPE_APPLICATION
                    ) {
                        continue
                    }
                    val root = window.root ?: continue
                    val rootPkg = try {
                        root.packageName?.toString()
                    } finally {
                        root.recycleSafely()
                    } ?: continue
                    if (rootPkg != pkg) continue
                    val bounds = Rect()
                    @Suppress("DEPRECATION")
                    window.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty() &&
                        bounds.width() >= metrics.widthPixels * 0.92f &&
                        bounds.height() >= metrics.heightPixels * 0.92f
                    ) {
                        matched = true
                        break
                    }
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }
        } finally {
            allWindows.forEach { it.recycleSafely() }
        }
        return matched
    }

    private fun cancelGraceWarning() {
        graceOffendingPackage = null
        if (overlayMode == OVERLAY_GRACE) {
            dismissOverlay()
        } else {
            graceActive = false
            FocusSessionCoordinator.graceWarningActive = false
        }
    }

    private fun dismissOverlayIfForPackage(packageName: String) {
        if (shieldPackage == packageName || overlayCheckoutPackage == packageName || floatingOnlyPackage == packageName) {
            overlayCheckoutOpen = false
            overlayCheckoutPackage = null
            checkoutSubmitting = false
            dismissOverlay()
            finishStrandedLockActivity(packageName)
        }
    }

    private fun dismissOverlay() {
        overlayMode = OVERLAY_NONE
        shieldPackage = null
        floatingOnlyPackage = null
        overlayCheckoutOpen = false
        overlayCheckoutPackage = null
        checkoutErrorMessage = null
        checkoutSubmitting = false
        graceActive = false
        graceOffendingPackage = null
        FocusSessionCoordinator.graceWarningActive = false
        sendCancelBiometric()
        overlayController.dismiss()
    }

    private fun checkTamperProtection(foregroundPkg: String) {
        if (foregroundPkg !in TAMPER_SETTINGS_PACKAGES) return
        if (!TamperProtection.isEnabled(this@AppBlockerAccessibilityService)) return

        val now = SystemClock.elapsedRealtime()
        val accessibilityNow = PermissionChecker.isAccessibilityEnabled(this@AppBlockerAccessibilityService)
        if (accessibilityNow && !lastAccessibilityEnabled) {
            accessibilityEnabledSinceMs = now
        }
        lastAccessibilityEnabled = accessibilityNow
        if (now - lastTamperBackMillis < 1000L) return

        val runtimeLabel = try {
            applicationInfo.loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            "FocusVault"
        }
        // QA uses "FocusVault QA" as the app label while Accessibility displays the
        // service label "FocusVault App Blocker"; match the core brand and both labels.
        val brandTokens = listOf(
            "focusvault",
            runtimeLabel.lowercase(),
            getString(R.string.accessibility_service_label).lowercase(),
            getString(R.string.device_admin_label).lowercase()
        ).distinct()
        val pageText = collectTamperPageText(brandTokens) ?: return
        if (!isTamperingAction(pageText, now)) return

        lastTamperBackMillis = now
        tamperTriggerCount++
        if (tamperTriggerCount >= 2) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            tamperTriggerCount = 0
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        val hardLock = isBlockLockActive() ||
            FocusSessionCoordinator.state.value is FocusSessionState.Running
        Toast.makeText(
            this@AppBlockerAccessibilityService,
            if (hardLock) {
                "Locked while Block Lock or Deep Focus is active."
            } else {
                "Turn off Tamper Protection in FocusVault Settings first."
            },
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * Returns combined lowercase window text only when this app's own detail/toggle
     * screen is visible in a Settings window. The "Downloaded apps" list itself is
     * explicitly excluded so other apps remain configurable.
     */
    private fun collectTamperPageText(brandTokens: List<String>): String? {
        val windows = try { windows } catch (_: Throwable) { null } ?: return null
        var combined: String? = null
        try {
            for (window in windows) {
                val root = try { window.root } catch (_: Throwable) { null } ?: continue
                try {
                    val text = collectNodeText(root).lowercase()
                    if (brandTokens.none { text.contains(it) }) continue
                    val isDownloadedAppsList = text.contains("downloaded apps") &&
                        !text.contains("about this function") &&
                        !text.contains("after accessibility features") &&
                        !text.contains("force stop") &&
                        !text.contains("uninstall")
                    if (isDownloadedAppsList) continue
                    combined = listOfNotNull(combined, text).joinToString(" ")
                    break
                } finally {
                    root.recycleSafely()
                }
            }
        } finally {
            windows.forEach { it.recycleSafely() }
        }
        return combined
    }

    private fun collectNodeText(root: AccessibilityNodeInfo): String {
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        return try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            val visited = HashSet<Int>()
            val parts = mutableListOf<String>()
            var checked = 0
            while (queue.isNotEmpty() && checked < 400) {
                val node = queue.removeFirst()
                if (!visited.add(System.identityHashCode(node))) continue
                checked++
                val text = nodeText(node)
                if (text.isNotBlank()) parts.add(text)
                val count = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null }
                    if (child != null) {
                        obtained.add(child)
                        queue.add(child)
                    }
                }
            }
            parts.joinToString(" ")
        } finally {
            obtained.forEach { it.recycleSafely() }
        }
    }

    /** True only for revocation / teardown of THIS app's own permissions or app data. */
    private fun isTamperingAction(pageText: String, nowElapsedMs: Long): Boolean {
        fun mentions(vararg keywords: String) = keywords.any { pageText.contains(it) }

        val restrictedSetupWindow = nowElapsedMs < restrictedSettingsSetupUntilMs &&
            (!PermissionChecker.isAccessibilityEnabled(this) ||
                !PermissionChecker.hasNotificationAccess(this))

        if (mentions("device admin", "activate", "deactivate")) {
            if (!PermissionChecker.isDeviceAdminActive(this)) return false
            return true
        }
        if (mentions("accessibility", "about this function", "after accessibility features", "shortcut")) {
            if (!PermissionChecker.isAccessibilityEnabled(this)) return false
            // Briefly allow setup right after the user toggles Accessibility ON.
            return nowElapsedMs - accessibilityEnabledSinceMs >= 2500L
        }
        if (mentions("notification access", "device & app notifications")) {
            return PermissionChecker.hasNotificationAccess(this)
        }
        if (mentions("display over other apps")) {
            return Settings.canDrawOverlays(this)
        }
        if (mentions("battery optimization", "ignore battery")) {
            return PermissionChecker.isBatteryOptimizationIgnored(this)
        }
        if (mentions("force stop", "clear storage", "clear data", "uninstall", "app info", "storage usage")) {
            return !restrictedSetupWindow
        }
        return false
    }

    /** Visits each Settings window root from service.windows; stops when consumer returns true. */
    private fun withSettingsWindowRoots(consumer: (AccessibilityNodeInfo) -> Boolean) {
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return
        try {
            for (window in allWindows) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        window.type != AccessibilityWindowInfo.TYPE_APPLICATION
                    ) {
                        continue
                    }
                    val probe = try { window.root } catch (_: Throwable) { null } ?: continue
                    val pkg = try {
                        probe.packageName?.toString()
                    } finally {
                        probe.recycleSafely()
                    }
                    if (pkg !in TAMPER_SETTINGS_PACKAGES) continue
                    val root = try { window.root } catch (_: Throwable) { null } ?: continue
                    try {
                        if (consumer(root)) break
                    } finally {
                        root.recycleSafely()
                    }
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }
        } finally {
            allWindows.forEach { it.recycleSafely() }
        }
    }

    private fun hasTransientSystemWindow(): Boolean {
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return false
        var found = false
        try {
            for (window in allWindows) {
                val root = try { window.root } catch (_: Throwable) { null } ?: continue
                val pkg = try {
                    root.packageName?.toString()
                } finally {
                    root.recycleSafely()
                }
                if (pkg != null && isTransientSystemPackage(pkg)) {
                    found = true
                    break
                }
            }
        } finally {
            allWindows.forEach { it.recycleSafely() }
        }
        return found
    }

    private fun isTransientSystemPackage(pkg: String): Boolean {
        return pkg == "com.android.systemui" ||
            pkg in imePackages ||
            pkg.contains("screenshot", ignoreCase = true) ||
            pkg.contains("screenshoot", ignoreCase = true)
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        return listOf(
            try { node.text?.toString() } catch (_: Throwable) { null },
            try { node.contentDescription?.toString() } catch (_: Throwable) { null }
        ).filterNotNull().joinToString(" ").lowercase()
    }

    private fun shouldIgnorePackage(pkg: String): Boolean {
        if (pkg == packageName) return true
        if (pkg == "com.android.systemui") return true
        if (pkg in homePackages) return true
        if (pkg in imePackages) return true
        return false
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
        expirationJob?.cancel()
        clearClassificationHandlers()
        cancelPendingForceStop()
        dismissOverlay()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        expirationJob?.cancel()
        clearClassificationHandlers()
        cancelPendingForceStop()
        dismissOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        FocusSessionCoordinator.accessibilityMonitoring = false
        expirationJob?.cancel()
        clearClassificationHandlers()
        cancelPendingForceStop()
        dismissOverlay()
        try { unregisterReceiver(paymentResultReceiver) } catch (_: Throwable) { }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun clearClassificationHandlers() {
        classificationRunnable?.let { mainHandler.removeCallbacks(it) }
        floatingSettleRunnable?.let { mainHandler.removeCallbacks(it) }
        shieldVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        classificationRunnable = null
        floatingSettleRunnable = null
        shieldVerifyRunnable = null
        floatingCandidatePending = false
        candidateFloatingPackage = null
        candidateFloatingSinceMs = 0L
    }

    private fun clearForceStopHandlers() {
        forceStopTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        forceStopPollRunnable?.let { mainHandler.removeCallbacks(it) }
        forceStopLaunchRunnable?.let { mainHandler.removeCallbacks(it) }
        forceStopTimeoutRunnable = null
        forceStopPollRunnable = null
        forceStopLaunchRunnable = null
    }

    private fun cancelPendingForceStop() {
        pendingForceStop = null
        clearForceStopHandlers()
    }

    private companion object {
        const val OVERLAY_NONE = 0
        const val OVERLAY_SHIELD = 1
        const val OVERLAY_GRACE = 2

        val TAMPER_SETTINGS_PACKAGES = setOf(
            "com.android.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.oplus.safecenter",
            "com.coloros.safecenter",
            "com.miui.securitycenter",
            "com.samsung.android.lool"
        )
    }
}
