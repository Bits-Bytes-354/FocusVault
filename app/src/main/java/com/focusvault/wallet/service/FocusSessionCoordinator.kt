package com.focusvault.wallet.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface FocusSessionState {
    data object Idle : FocusSessionState

    data class Running(
        val durationMinutes: Int,
        val totalMillis: Long,
        val remainingMillis: Long,
        val endElapsedRealtime: Long,
        val strictAppLock: Boolean,
        val motionDetection: Boolean,
        val motionWarningSecondsLeft: Int? = null
    ) : FocusSessionState

    data class ClaimableCoupon(
        val durationMinutes: Int,
        val baseCredits: Double,
        val bonusPercent: Int,
        val bonusCredits: Double,
        val isDeepWork: Boolean,
        val revealed: Boolean = false
    ) : FocusSessionState

    data class CompletedNoCoupon(
        val durationMinutes: Int,
        val baseCredits: Double,
        val dailyLimitReached: Boolean
    ) : FocusSessionState

    data class Forfeited(
        val reason: String
    ) : FocusSessionState
}

object FocusSessionCoordinator {
    private val _state = MutableStateFlow<FocusSessionState>(FocusSessionState.Idle)
    val state: StateFlow<FocusSessionState> = _state.asStateFlow()

    /** Last external foreground package reported by the Accessibility Service. */
    @Volatile
    var lastForegroundPackage: String? = null

    /** True while AppBlockerAccessibilityService is connected and reporting window changes. */
    @Volatile
    var accessibilityMonitoring: Boolean = false

    /** True while the 5-second Deep Focus grace countdown overlay is active. */
    @Volatile
    var graceWarningActive: Boolean = false

    /** True while MainActivity is in the resumed (foreground) state. */
    @Volatile
    var isMainActivityResumed: Boolean = false

    /** True while LockActivity is intentionally shown (e.g. Pay to Unlock). */
    @Volatile
    var isLockActivityResumed: Boolean = false

    /** True while a Deep Focus session is actively running. */
    fun isSessionActive(): Boolean = state.value is FocusSessionState.Running

    fun updateState(newState: FocusSessionState) {
        _state.value = newState
    }

    fun markCouponRevealed() {
        val current = _state.value
        if (current is FocusSessionState.ClaimableCoupon && !current.revealed) {
            _state.value = current.copy(revealed = true)
        }
    }

    fun resetToIdle() {
        _state.value = FocusSessionState.Idle
    }
}
