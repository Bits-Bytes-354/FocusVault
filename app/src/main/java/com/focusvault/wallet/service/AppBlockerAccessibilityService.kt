package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.domain.DeepFocusAllowlist
import com.focusvault.wallet.ui.lock.LockActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class AppBlockerAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val blockedAppsCache = ConcurrentHashMap<String, BlockedAppEntity>()

    @Volatile
    private var currentForegroundPackage: String? = null

    @Volatile
    private var homePackages: Set<String> = emptySet()

    @Volatile
    private var imePackages: Set<String> = emptySet()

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
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        FocusSessionCoordinator.lastForegroundPackage = pkg
        enforceDeepFocusOnForeground(pkg)

        if (shouldIgnorePackage(pkg)) {
            if (pkg in homePackages) {
                currentForegroundPackage = pkg
                expirationJob?.cancel()
            }
            return
        }

        currentForegroundPackage = pkg
        val blocked = blockedAppsCache[pkg]
        if (blocked == null) {
            expirationJob?.cancel()
            MediaStopper.releaseBlockedPackage(this, pkg)
            return
        }

        handleBlockedAppForeground(blocked)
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
        dismissPictureInPictureIfNeeded(packageName)
        val intent = Intent(this, LockActivity::class.java).apply {
            putExtra(LockActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(LockActivity.EXTRA_TARGETED_MEDIA_HANDLED, targetedHandled)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
    }

    private fun dismissPictureInPictureIfNeeded(packageName: String) {
        val allWindows = try { windows } catch (_: Throwable) { null } ?: return
        try {
            val pipWindow = allWindows.firstOrNull { window ->
                try {
                    if (!window.isInPictureInPictureMode) return@firstOrNull false
                    val root = window.root ?: return@firstOrNull false
                    val matches = try { root.packageName?.toString() == packageName } finally {
                        root.recycleSafely()
                    }
                    matches
                } catch (_: Throwable) {
                    false
                }
            } ?: return

            try {
                val root = pipWindow.root ?: return
                try {
                    val closeNode = findCloseOrDismissNode(root)
                    if (closeNode != null) {
                        try {
                            if (closeNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                            var parent = closeNode.parent
                            while (parent != null) {
                                try {
                                    if (parent.isClickable &&
                                        parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                    ) return
                                } catch (_: Throwable) {
                                    // Continue up the hierarchy.
                                }
                                val next = parent.parent
                                parent.recycleSafely()
                                parent = next
                            }
                        } finally {
                            closeNode.recycleSafely()
                        }
                    }
                    swipeOffNearestEdge(pipWindow)
                } finally {
                    root.recycleSafely()
                }
            } finally {
                pipWindow.recycleSafely()
            }
        } catch (_: Throwable) {
            // PiP dismissal must never crash the blocker on any Android version.
        } finally {
            allWindows.forEach { it.recycleSafely() }
        }
    }

    private fun findCloseOrDismissNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val obtained = mutableListOf<AccessibilityNodeInfo>()
        var found: AccessibilityNodeInfo? = null
        return try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            obtained.add(root)
            val visited = HashSet<Int>()

            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (!visited.add(System.identityHashCode(node))) {
                    node.recycleSafely()
                    continue
                }
                if (isCloseOrDismissNode(node) && node.isClickable) {
                    found = node
                    break
                }
                val parent = try { node.parent } catch (_: Throwable) { null }
                if (parent != null) {
                    obtained.add(parent)
                    if (isCloseOrDismissNode(parent) && parent.isClickable) {
                        found = parent
                        break
                    }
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
            found
        } finally {
            obtained.forEach { if (it !== found) it.recycleSafely() }
        }
    }

    private fun isCloseOrDismissNode(node: AccessibilityNodeInfo): Boolean {
        val text = listOf(
            try { node.contentDescription?.toString() } catch (_: Throwable) { null },
            try { node.text?.toString() } catch (_: Throwable) { null }
        ).filterNotNull().joinToString(" ").lowercase()
        return text.contains("close") || text.contains("dismiss")
    }

    private fun swipeOffNearestEdge(window: AccessibilityWindowInfo) {
        val bounds = Rect()
        try {
            @Suppress("DEPRECATION")
            window.getBoundsInScreen(bounds)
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

    private fun AccessibilityNodeInfo?.recycleSafely() {
        try { @Suppress("DEPRECATION") this?.recycle() } catch (_: Throwable) { }
    }

    private fun AccessibilityWindowInfo?.recycleSafely() {
        try { @Suppress("DEPRECATION") this?.recycle() } catch (_: Throwable) { }
    }

    private fun enforceDeepFocusOnForeground(pkg: String) {
        val running = FocusSessionCoordinator.state.value as? FocusSessionState.Running ?: return
        if (!running.strictAppLock) return
        if (!DeepFocusAllowlist.isAllowlistEnabled(this@AppBlockerAccessibilityService)) return
        if (DeepFocusAllowlist.isAllowedDuringDeepFocus(this@AppBlockerAccessibilityService, pkg)) return

        FocusForegroundService.forfeitStrict(
            this@AppBlockerAccessibilityService,
            "Strict App Lock triggered: switched to a non-allowed app during Deep Focus."
        )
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

    override fun onInterrupt() {
        expirationJob?.cancel()
    }

    override fun onDestroy() {
        FocusSessionCoordinator.accessibilityMonitoring = false
        expirationJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
