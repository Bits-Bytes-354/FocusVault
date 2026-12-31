package com.focusvault.wallet.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState

@Entity(tableName = "settings_lock")
data class SettingsLockEntity(
    @PrimaryKey val id: Int = 1,
    val isEnabled: Boolean = false,
    val lockedUntilWallMs: Long = 0L,
    val lockedUntilElapsedMs: Long = 0L,
    val bootCount: Int = 0,
    val lastSeenWallMs: Long = 0L,
    val allowEarlyUnlock: Boolean = true,
    val earlyUnlockFee: Double = SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE
) {
    fun toState(): SettingsLockState = SettingsLockState(
        isEnabled = isEnabled,
        lockedUntilWallMs = lockedUntilWallMs,
        lockedUntilElapsedMs = lockedUntilElapsedMs,
        bootCount = bootCount,
        lastSeenWallMs = lastSeenWallMs,
        allowEarlyUnlock = allowEarlyUnlock,
        earlyUnlockFee = earlyUnlockFee
    )
}
