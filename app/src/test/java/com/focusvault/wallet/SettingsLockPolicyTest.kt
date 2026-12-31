package com.focusvault.wallet

import com.focusvault.wallet.domain.PolicyCheckResult
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLockPolicyTest {

    private val hourMs = 60L * 60L * 1000L
    private val dayMs = 24L * hourMs

    private fun activeLock(
        nowWallMs: Long = 1_000_000L,
        nowElapsedMs: Long = 100_000L,
        durationMs: Long = 2 * dayMs,
        bootCount: Int = 5,
        allowEarlyUnlock: Boolean = true,
        earlyUnlockFee: Double = 25.0
    ) = SettingsLockState(
        isEnabled = true,
        lockedUntilWallMs = nowWallMs + durationMs,
        lockedUntilElapsedMs = nowElapsedMs + durationMs,
        bootCount = bootCount,
        lastSeenWallMs = nowWallMs,
        allowEarlyUnlock = allowEarlyUnlock,
        earlyUnlockFee = earlyUnlockFee
    )

    @Test
    fun lockUpdate_enforcesMaxTenDayDurationAndMinFee_withNoUpperFeeCap() {
        val nowWall = 10_000_000L
        val nowElapsed = 500_000L
        val idle = SettingsLockState(isEnabled = false)

        val overMaxDuration = SettingsLockPolicy.validateLockUpdate(
            current = idle,
            proposedUntilWallMs = nowWall + (10 * dayMs) + 1L,
            proposedAllowEarlyUnlock = true,
            proposedEarlyUnlockFee = 25.0,
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed,
            currentBootCount = 1
        )
        assertTrue(overMaxDuration is PolicyCheckResult.Denied)

        val exactMaxDuration = SettingsLockPolicy.validateLockUpdate(
            current = idle,
            proposedUntilWallMs = nowWall + (10 * dayMs),
            proposedAllowEarlyUnlock = true,
            proposedEarlyUnlockFee = 5000.0,
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed,
            currentBootCount = 1
        )
        assertTrue(exactMaxDuration is PolicyCheckResult.Allowed)

        val belowMinFee = SettingsLockPolicy.validateLockUpdate(
            current = idle,
            proposedUntilWallMs = nowWall + dayMs,
            proposedAllowEarlyUnlock = true,
            proposedEarlyUnlockFee = 24.99,
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed,
            currentBootCount = 1
        )
        assertTrue(belowMinFee is PolicyCheckResult.Denied)
    }

    @Test
    fun activeLock_allowsTighteningAndBlocksLoosening() {
        val nowWall = 10_000_000L
        val nowElapsed = 500_000L
        val lock = activeLock(
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed,
            durationMs = 2 * dayMs,
            allowEarlyUnlock = true,
            earlyUnlockFee = 50.0
        )

        // Adding apps is always allowed
        assertTrue(SettingsLockPolicy.validateAddBlockedApp() is PolicyCheckResult.Allowed)
        // Removing apps is blocked while active
        assertTrue(
            SettingsLockPolicy.validateRemoveBlockedApp(lock, nowWall, nowElapsed, 5)
                is PolicyCheckResult.Denied
        )

        // Raising rate within 10.00 CR/min allowed; lowering blocked
        assertTrue(
            SettingsLockPolicy.validateRateChange(lock, 2.0, 5.0, nowWall, nowElapsed, 5)
                is PolicyCheckResult.Allowed
        )
        assertTrue(
            SettingsLockPolicy.validateRateChange(lock, 2.0, 1.5, nowWall, nowElapsed, 5)
                is PolicyCheckResult.Denied
        )
        assertTrue(
            SettingsLockPolicy.validateRateChange(lock, 2.0, 10.5, nowWall, nowElapsed, 5)
                is PolicyCheckResult.Denied
        )

        // Extending lock, raising fee, disabling early unlock allowed
        assertTrue(
            SettingsLockPolicy.validateLockUpdate(
                current = lock,
                proposedUntilWallMs = lock.lockedUntilWallMs + hourMs,
                proposedAllowEarlyUnlock = false,
                proposedEarlyUnlockFee = 100.0,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = 5
            ) is PolicyCheckResult.Allowed
        )

        // Shortening lock blocked
        assertTrue(
            SettingsLockPolicy.validateLockUpdate(
                current = lock,
                proposedUntilWallMs = lock.lockedUntilWallMs - hourMs,
                proposedAllowEarlyUnlock = true,
                proposedEarlyUnlockFee = 50.0,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = 5
            ) is PolicyCheckResult.Denied
        )

        // Lowering fee blocked
        assertTrue(
            SettingsLockPolicy.validateLockUpdate(
                current = lock,
                proposedUntilWallMs = lock.lockedUntilWallMs,
                proposedAllowEarlyUnlock = true,
                proposedEarlyUnlockFee = 40.0,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = 5
            ) is PolicyCheckResult.Denied
        )

        // Re-enabling early unlock blocked once false
        val strictLock = lock.copy(allowEarlyUnlock = false)
        assertTrue(
            SettingsLockPolicy.validateLockUpdate(
                current = strictLock,
                proposedUntilWallMs = strictLock.lockedUntilWallMs,
                proposedAllowEarlyUnlock = true,
                proposedEarlyUnlockFee = 50.0,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = 5
            ) is PolicyCheckResult.Denied
        )
    }

    @Test
    fun sameBoot_clockJumpForwardCannotUnlockEarly() {
        val nowWall = 1_000_000L
        val nowElapsed = 100_000L
        val lock = activeLock(nowWallMs = nowWall, nowElapsedMs = nowElapsed, durationMs = hourMs, bootCount = 7)

        val jumpedWallMs = nowWall + (30 * dayMs)
        assertTrue(SettingsLockPolicy.isLockActive(lock, jumpedWallMs, nowElapsed + 1_000L, 7))
        assertEquals(
            hourMs - 1_000L,
            SettingsLockPolicy.remainingMillis(lock, jumpedWallMs, nowElapsed + 1_000L, 7)
        )
    }

    @Test
    fun afterReboot_backwardWallClockJumpIsIgnored() {
        val nowWall = 10_000_000L
        val lock = activeLock(nowWallMs = nowWall, nowElapsedMs = 500_000L, durationMs = 2 * hourMs, bootCount = 7)

        // Rebooted (bootCount 8) and clock jumped backwards
        val backwardWallMs = nowWall - dayMs
        assertTrue(SettingsLockPolicy.isLockActive(lock, backwardWallMs, 10_000L, 8))
        assertEquals(
            2 * hourMs,
            SettingsLockPolicy.remainingMillis(lock, backwardWallMs, 10_000L, 8)
        )

        // After reboot and real wall time passes beyond lock end
        val expiredWallMs = lock.lockedUntilWallMs + 1_000L
        assertFalse(SettingsLockPolicy.isLockActive(lock, expiredWallMs, 10_000L, 8))
        assertEquals(0L, SettingsLockPolicy.remainingMillis(lock, expiredWallMs, 10_000L, 8))
    }

    @Test
    fun expiredLock_allowsEditingAgain() {
        val nowWall = 1_000_000L
        val nowElapsed = 100_000L
        val lock = activeLock(nowWallMs = nowWall, nowElapsedMs = nowElapsed, durationMs = hourMs, bootCount = 3)

        val expiredElapsed = lock.lockedUntilElapsedMs + 1L
        assertFalse(SettingsLockPolicy.isLockActive(lock, nowWall + hourMs + 1L, expiredElapsed, 3))
        assertTrue(
            SettingsLockPolicy.validateRemoveBlockedApp(lock, nowWall + hourMs + 1L, expiredElapsed, 3)
                is PolicyCheckResult.Allowed
        )
        assertTrue(
            SettingsLockPolicy.validateRateChange(lock, 5.0, 1.0, nowWall + hourMs + 1L, expiredElapsed, 3)
                is PolicyCheckResult.Allowed
        )
    }
}
