package com.focusvault.wallet.domain

/**
 * Pure Kotlin policy rules for the global, tightening-only Settings Lock.
 * Credits use the repository's Double representation (e.g., 25.0 == 25.00 CR).
 */
data class SettingsLockState(
    val isEnabled: Boolean = false,
    val lockedUntilWallMs: Long = 0L,
    val lockedUntilElapsedMs: Long = 0L,
    val bootCount: Int = 0,
    val lastSeenWallMs: Long = 0L,
    val allowEarlyUnlock: Boolean = true,
    val earlyUnlockFee: Double = SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE
)

sealed interface PolicyCheckResult {
    data object Allowed : PolicyCheckResult
    data class Denied(val reason: String) : PolicyCheckResult
}

object SettingsLockPolicy {
    const val MAX_LOCK_DURATION_HOURS: Long = 240L
    const val MAX_LOCK_DURATION_MS: Long = MAX_LOCK_DURATION_HOURS * 60L * 60L * 1000L // 10 days
    const val MIN_EARLY_UNLOCK_FEE: Double = 25.0
    const val MAX_APP_COST_PER_MINUTE: Double = 10.0

    /**
     * Determines whether the settings lock is currently active.
     *
     * - Same boot (`currentBootCount == state.bootCount`): monotonic `nowElapsedMs` is
     *   authoritative so jumping the system wall clock forward cannot unlock early.
     * - Different boot (`currentBootCount != state.bootCount`): falls back to wall clock,
     *   ignoring suspicious backward wall-clock jumps (`nowWallMs < state.lastSeenWallMs`).
     */
    fun isLockActive(
        state: SettingsLockState,
        nowWallMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int
    ): Boolean {
        if (!state.isEnabled) return false

        return if (currentBootCount == state.bootCount) {
            nowElapsedMs < state.lockedUntilElapsedMs
        } else {
            // After reboot, monotonic time reset. Ignore backward wall-clock jumps.
            val effectiveWallMs = maxOf(nowWallMs, state.lastSeenWallMs)
            effectiveWallMs < state.lockedUntilWallMs
        }
    }

    /**
     * Returns remaining lock duration in milliseconds, or 0L if inactive/expired.
     */
    fun remainingMillis(
        state: SettingsLockState,
        nowWallMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int
    ): Long {
        if (!isLockActive(state, nowWallMs, nowElapsedMs, currentBootCount)) return 0L

        return if (currentBootCount == state.bootCount) {
            (state.lockedUntilElapsedMs - nowElapsedMs).coerceAtLeast(0L)
        } else {
            val effectiveWallMs = maxOf(nowWallMs, state.lastSeenWallMs)
            (state.lockedUntilWallMs - effectiveWallMs).coerceAtLeast(0L)
        }
    }

    /**
     * Adding new blocked apps is always allowed (tightening or neutral).
     */
    fun validateAddBlockedApp(): PolicyCheckResult = PolicyCheckResult.Allowed

    /**
     * Removing blocked apps is blocked while Settings Lock is active.
     */
    fun validateRemoveBlockedApp(
        state: SettingsLockState,
        nowWallMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int
    ): PolicyCheckResult {
        return if (isLockActive(state, nowWallMs, nowElapsedMs, currentBootCount)) {
            PolicyCheckResult.Denied("Settings Lock is active: removing blocked apps is not allowed.")
        } else {
            PolicyCheckResult.Allowed
        }
    }

    /**
     * While active, an app's cost per minute may only be raised (or kept equal),
     * capped at [MAX_APP_COST_PER_MINUTE] (10.00 CR/min).
     */
    fun validateRateChange(
        state: SettingsLockState,
        currentRate: Double,
        newRate: Double,
        nowWallMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int
    ): PolicyCheckResult {
        if (newRate > MAX_APP_COST_PER_MINUTE) {
            return PolicyCheckResult.Denied(
                "App rate cannot exceed ${EconomyCalculator.formatCredits(MAX_APP_COST_PER_MINUTE)}/min."
            )
        }
        if (isLockActive(state, nowWallMs, nowElapsedMs, currentBootCount) && newRate < currentRate) {
            return PolicyCheckResult.Denied(
                "Settings Lock is active: app rate can only be raised (${EconomyCalculator.formatCredits(currentRate)}/min or higher)."
            )
        }
        return PolicyCheckResult.Allowed
    }

    /**
     * Validates enabling a new lock or tightening an existing active lock.
     *
     * Rules:
     * - Duration cannot exceed 10 days (240 hours) from `nowWallMs`.
     * - Early unlock fee must be at least 25.00 CR (no upper cap).
     * - While active:
     *   - Lock end time cannot be shortened.
     *   - Early unlock fee cannot be lowered.
     *   - `allowEarlyUnlock` cannot change from `false` to `true`.
     */
    fun validateLockUpdate(
        current: SettingsLockState,
        proposedUntilWallMs: Long,
        proposedAllowEarlyUnlock: Boolean,
        proposedEarlyUnlockFee: Double,
        nowWallMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Int
    ): PolicyCheckResult {
        if (proposedUntilWallMs <= nowWallMs) {
            return PolicyCheckResult.Denied("Lock end time must be in the future.")
        }
        val maxAllowedWallMs = nowWallMs + MAX_LOCK_DURATION_MS
        if (proposedUntilWallMs > maxAllowedWallMs) {
            return PolicyCheckResult.Denied(
                "Settings Lock duration cannot exceed $MAX_LOCK_DURATION_HOURS hours (10 days)."
            )
        }
        if (proposedEarlyUnlockFee < MIN_EARLY_UNLOCK_FEE) {
            return PolicyCheckResult.Denied(
                "Early unlock fee must be at least ${EconomyCalculator.formatCredits(MIN_EARLY_UNLOCK_FEE)}."
            )
        }

        if (isLockActive(current, nowWallMs, nowElapsedMs, currentBootCount)) {
            if (proposedUntilWallMs < current.lockedUntilWallMs) {
                return PolicyCheckResult.Denied(
                    "Settings Lock is active: lock end time cannot be shortened."
                )
            }
            if (proposedEarlyUnlockFee < current.earlyUnlockFee) {
                return PolicyCheckResult.Denied(
                    "Settings Lock is active: early unlock fee cannot be lowered."
                )
            }
            if (!current.allowEarlyUnlock && proposedAllowEarlyUnlock) {
                return PolicyCheckResult.Denied(
                    "Settings Lock is active: early unlock cannot be re-enabled once disabled."
                )
            }
        }

        return PolicyCheckResult.Allowed
    }
}
