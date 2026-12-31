package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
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

private data class FloatingWindowInfo(
    val window: AccessibilityWindowInfo,
    val packageName: String,
    val bounds: Rect
)

class AppBlockerAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
    private var shieldSuppressedUntil: Long = 0L

    @Volatile
    private var lastFloatingDismissMillis: Long = 0L

    @Volatile
    private var lastFloatingScanMillis: Long = 0L

    @Volatile
    private var lastTamperBackMillis: Long = 0L

    private var tamperTriggerCount: Int = 0
    private var overlayMode: Int = OVERLAY_NONE
    private var shieldPackage: String? = null
    private var expirationJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as FocusVaultApp
        homePackages = app.installedAppsRepository.getHomeLauncherPackages()
        imePackages = loadImePackages()
        FocusSessionCoordinator.accessibilityMonitoring = true

        serviceScope.launch {
            app.walletRepository.blockedAppsFlow.collect { list ->
                val stalePackages = blockedAppsCache.keys.filter { it !in list.map { app -> app.packageName }.toSet() }
                blockedAppsCache.clear()
                list.forEach { blockedAppsCache[it.packageName] = it }
                stalePackages.forEach { MediaStopper.releaseBlockedPackage(this@AppBlockerAccessibilityService, it) }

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
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val now = SystemClock.elapsedRealtime()

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            FocusSessionCoordinator.lastForegroundPackage = pkg
            enforceDeepFocusOnForeground(pkg)

            if (shouldIgnorePackage(pkg)) {
                if (pkg in homePackages) {
                    currentForegroundPackage = pkg
                    expirationJob?.cancel()
                    shieldSuppressedUntil = 0L
                }
            } else {
                currentForegroundPackage = pkg
                val blocked = blockedAppsCache[pkg]
                if (blocked == null) {
                    expirationJob?.cancel()
                    MediaStopper.releaseBlockedPackage(this, pkg)
                } else {
                    handleBlockedAppForeground(blocked)
                }
            }
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                now - lastFloatingScanMillis >= 300L)
        ) {
            lastFloatingScanMillis = now
            handleWindowScan()
        }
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
            MediaStopper.releaseBlockedPackage(this, blocked.packageName)
            scheduleExpirationLock(blocked.packageName, blocked.unlockedUntilElapsedRealtime)
        } else {
            expirationJob?.cancel()
            MediaStopper.guardBlockedPackage(this, blocked.packageName)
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
        val targetedHandled = MediaStopper.stopTargetedMedia(this, packageName)
        dismissFloatingWindowIfNeeded(packageName)
        val intent = Intent(this, LockActivity::class.java).apply {
            putExtra(LockActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(LockActivity.EXTRA_TARGETED_MEDIA_HANDLED, targetedHandled)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
    }

    private fun handleWindowScan() {
        val blockedPackages = blockedAppsCache.keys.toSet()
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
                val now = SystemClock.elapsedRealtime()
                if (now - lastFloatingDismissMillis >= 600L) {
                    lastFloatingDismissMillis = now
                    attemptDismissFloatingWindow(floating)
                }
            } finally {
                floating.window.recycleSafely()
            }
            floatingStillVisible = hasBlockedFloatingWindow(blockedPackages)
        }

        if (floatingStillVisible && floatingPkg != null) {
            maybeShowShield(floatingPkg)
        } else if (overlayMode == OVERLAY_SHIELD) {
            dismissOverlay()
        }

        val foreground = currentForegroundPackage ?: FocusSessionCoordinator.lastForegroundPackage
        if (foreground != null) {
            checkTamperProtection(foreground)
        }
    }

    private fun dismissFloatingWindowIfNeeded(packageName: String) {
        val windowInfo = findBlockedFloatingWindow(setOf(packageName)) ?: return
        try {
            MediaStopper.stopTargetedMedia(this@AppBlockerAccessibilityService, packageName)
            attemptDismissFloatingWindow(windowInfo)
        } finally {
            windowInfo.window.recycleSafely()
        }
    }

    /**
     * Detects PiP or ANY smaller-than-screen application window (OnePlus Flexible Window,
     * Samsung Pop-up View, Xiaomi Floating Window) owned by a blocked package.
     * Caller owns [FloatingWindowInfo.window] and must recycle it in finally.
     */
    private fun findBlockedFloatingWindow(blockedPackages: Set<String>): FloatingWindowInfo? {
        if (blockedPackages.isEmpty()) return null
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return null
        var result: FloatingWindowInfo? = null
        try {
            val metrics = resources.displayMetrics
            val minWidth = metrics.widthPixels * 0.92f
            val minHeight = metrics.heightPixels * 0.92f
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
                    if (isPip || isSmallerThanScreen) {
                        result = FloatingWindowInfo(window, pkg, bounds)
                        break
                    }
                } catch (_: Throwable) {
                    // Ignore individual window read failures.
                }
            }
        } finally {
            allWindows.forEach { window -> if (window !== result?.window) window.recycleSafely() }
        }
        return result
    }

    private fun hasBlockedFloatingWindow(blockedPackages: Set<String>): Boolean {
        val floating = findBlockedFloatingWindow(blockedPackages) ?: return false
        return try {
            true
        } finally {
            floating.window.recycleSafely()
        }
    }

    private fun attemptDismissFloatingWindow(info: FloatingWindowInfo): Boolean {
        val root = try { info.window.root } catch (_: Throwable) { null } ?: return false
        var closeNode: AccessibilityNodeInfo? = null
        var handled = false
        try {
            closeNode = findCloseOrDismissNode(root, info.bounds)
            if (closeNode != null) {
                handled = try {
                    closeNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Throwable) {
                    false
                }
                if (!handled) {
                    var parent = try { closeNode.parent } catch (_: Throwable) { null }
                    while (parent != null) {
                        try {
                            if (parent.isClickable &&
                                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            ) {
                                handled = true
                                break
                            }
                        } catch (_: Throwable) {
                            // Continue up the hierarchy.
                        }
                        val next = try { parent.parent } catch (_: Throwable) { null }
                        parent.recycleSafely()
                        parent = next
                    }
                }
            }
            if (!handled) {
                swipeOffNearestEdge(info.window, info.bounds)
            }
            return handled
        } finally {
            root.recycleSafely()
            if (closeNode != null && closeNode !== root) closeNode.recycleSafely()
        }
    }

    private fun findCloseOrDismissNode(
        root: AccessibilityNodeInfo,
        windowBounds: Rect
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
                if (isCloseOrDismissNode(node, windowBounds) && node.isClickable) {
                    found = node
                    break
                }
                val parent = try { node.parent } catch (_: Throwable) { null }
                if (parent != null) {
                    obtained.add(parent)
                    if (visited.add(System.identityHashCode(parent)) &&
                        isCloseOrDismissNode(parent, windowBounds) &&
                        parent.isClickable
                    ) {
                        found = parent
                        break
                    }
                }
                val count = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null }
                    if (child != null) {
                        obtained.add(child)
                        if (visited.add(System.identityHashCode(child))) {
                            queue.add(child)
                        }
                    }
                }
            }
            found
        } finally {
            obtained.forEach { node ->
                if (node !== found && node !== root) node.recycleSafely()
            }
        }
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

    private fun swipeOffNearestEdge(window: AccessibilityWindowInfo, bounds: Rect) {
        try {
            if (bounds.isEmpty) return
            val metrics = resources.displayMetrics
            val leftDist = bounds.left
            val rightDist = metrics.widthPixels - bounds.right
            val topDist = bounds.top
            val bottomDist = metrics.heightPixels - bounds.bottom
            val path = Path()
            val cy = bounds.centerY().toFloat()
            val cx = bounds.centerX().toFloat()
            when (minOf(leftDist, rightDist, topDist, bottomDist)) {
                leftDist -> {
                    path.moveTo((bounds.left + 16).toFloat(), cy)
                    path.lineTo(-60f, cy)
                }
                rightDist -> {
                    path.moveTo((bounds.right - 16).toFloat(), cy)
                    path.lineTo((metrics.widthPixels + 60).toFloat(), cy)
                }
                topDist -> {
                    path.moveTo(cx, (bounds.top + 16).toFloat())
                    path.lineTo(cx, -60f)
                }
                else -> {
                    path.moveTo(cx, (bounds.bottom - 16).toFloat())
                    path.lineTo(cx, (metrics.heightPixels + 60).toFloat())
                }
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 250L))
                .build()
            Handler(Looper.getMainLooper()).post {
                try { dispatchGesture(gesture, null, null) } catch (_: Throwable) { }
            }
        } catch (_: Throwable) {
            // Ignore gesture failures.
        }
    }

    private fun maybeShowShield(packageName: String) {
        if (overlayMode == OVERLAY_GRACE) return
        if (SystemClock.elapsedRealtime() < shieldSuppressedUntil) return
        if (overlayMode == OVERLAY_SHIELD && shieldPackage == packageName) return
        dismissOverlay()

        val entity = blockedAppsCache[packageName]
        val appLabel = entity?.appName ?: try {
            packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            packageName
        }
        val ratePerMin = entity?.costPerMinute ?: 1.0
        overlayMode = OVERLAY_SHIELD
        shieldPackage = packageName
        overlayController.showFloatingWindowShield(
            blockedPackage = packageName,
            appLabel = appLabel,
            ratePerMin = ratePerMin,
            onClose = {
                dismissOverlay()
                performGlobalAction(GLOBAL_ACTION_HOME)
            },
            onUnlock = {
                shieldSuppressedUntil = SystemClock.elapsedRealtime() + 2500L
                dismissOverlay()
                launchLockScreen(packageName)
            },
            onShown = { attached ->
                if (!attached && overlayMode == OVERLAY_SHIELD) {
                    dismissOverlay()
                    launchLockScreen(packageName)
                }
            }
        )
    }

    private fun enforceDeepFocusOnForeground(pkg: String) {
        val running = FocusSessionCoordinator.state.value as? FocusSessionState.Running
        if (running == null || !running.strictAppLock ||
            !DeepFocusAllowlist.isAllowlistEnabled(this@AppBlockerAccessibilityService) ||
            DeepFocusAllowlist.isAllowedDuringDeepFocus(this@AppBlockerAccessibilityService, pkg)
        ) {
            cancelGraceWarning()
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

    private fun cancelGraceWarning() {
        graceOffendingPackage = null
        if (overlayMode == OVERLAY_GRACE) {
            dismissOverlay()
        } else {
            graceActive = false
            FocusSessionCoordinator.graceWarningActive = false
        }
    }

    private fun dismissOverlay() {
        overlayMode = OVERLAY_NONE
        shieldPackage = null
        graceActive = false
        graceOffendingPackage = null
        FocusSessionCoordinator.graceWarningActive = false
        overlayController.dismiss()
    }

    private fun checkTamperProtection(foregroundPkg: String) {
        if (foregroundPkg !in TAMPER_SETTINGS_PACKAGES) return
        if (!TamperProtection.isEnabled(this@AppBlockerAccessibilityService)) return
        val running = FocusSessionCoordinator.state.value as? FocusSessionState.Running
        if (!isBlockLockActive() && running?.strictAppLock != true) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastTamperBackMillis < 1000L) return
        val appLabel = try {
            applicationInfo.loadLabel(packageManager).toString()
        } catch (_: Throwable) {
            "FocusVault"
        }
        if (!hasTamperPageText(appLabel)) return

        lastTamperBackMillis = now
        tamperTriggerCount++
        if (tamperTriggerCount >= 2) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            tamperTriggerCount = 0
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        Toast.makeText(
            this@AppBlockerAccessibilityService,
            "Tamper Protection active — locked until Block Lock expires.",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun hasTamperPageText(appLabel: String): Boolean {
        val windows = try { windows } catch (_: Throwable) { null } ?: return false
        var matched = false
        try {
            for (window in windows) {
                val root = try { window.root } catch (_: Throwable) { null } ?: continue
                try {
                    if (containsTamperText(root, appLabel)) {
                        matched = true
                        break
                    }
                } finally {
                    root.recycleSafely()
                }
            }
        } finally {
            windows.forEach { it.recycleSafely() }
        }
        return matched
    }

    private fun containsTamperText(root: AccessibilityNodeInfo, appLabel: String): Boolean {
        val label = appLabel.lowercase()
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        return try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            val visited = HashSet<Int>()
            var checked = 0
            var hasAppLabel = false
            var hasKeyword = false
            while (queue.isNotEmpty() && checked < 400) {
                val node = queue.removeFirst()
                if (!visited.add(System.identityHashCode(node))) continue
                checked++
                val text = listOf(
                    try { node.text?.toString() } catch (_: Throwable) { null },
                    try { node.contentDescription?.toString() } catch (_: Throwable) { null }
                ).filterNotNull().joinToString(" ").lowercase()
                if (text.isNotBlank()) {
                    if (text.contains(label)) hasAppLabel = true
                    if (TAMPER_KEYWORDS.any { text.contains(it) }) hasKeyword = true
                    if (hasAppLabel && hasKeyword) return true
                }
                val count = try { node.childCount } catch (_: Throwable) { 0 }
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: Throwable) { null }
                    if (child != null) {
                        obtained.add(child)
                        queue.add(child)
                    }
                }
            }
            false
        } finally {
            obtained.forEach { it.recycleSafely() }
        }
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
        dismissOverlay()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        expirationJob?.cancel()
        dismissOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        FocusSessionCoordinator.accessibilityMonitoring = false
        expirationJob?.cancel()
        dismissOverlay()
        serviceScope.cancel()
        super.onDestroy()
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

        val TAMPER_KEYWORDS = listOf(
            "force stop",
            "clear storage",
            "clear data",
            "uninstall",
            "deactivate",
            "device admin",
            "accessibility",
            "notification access",
            "display over other apps",
            "allow restricted",
            "app info",
            "storage usage"
        )
    }
}
