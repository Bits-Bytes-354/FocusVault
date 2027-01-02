package com.focusvault.wallet.data.repository

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.room.withTransaction
import com.focusvault.wallet.BuildConfig
import com.focusvault.wallet.data.local.FocusVaultDatabase
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.data.local.entity.SettingsLockEntity
import com.focusvault.wallet.data.local.entity.TransactionEntity
import com.focusvault.wallet.data.local.entity.TransactionType
import com.focusvault.wallet.data.local.entity.VirtualCardEntity
import com.focusvault.wallet.data.local.entity.WalletEntity
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.domain.PolicyCheckResult
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState
import com.focusvault.wallet.service.MediaStopper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

import java.util.Calendar

sealed interface OperationResult {
    data object Success : OperationResult
    data class Error(val message: String) : OperationResult
}

data class RelockResult(
    val refundedCredits: Double,
    val appName: String
)

class WalletRepository(
    private val database: FocusVaultDatabase,
    private val context: Context? = null
) {
    private val walletDao = database.walletDao()
    private val cardDao = database.virtualCardDao()
    private val blockedAppDao = database.blockedAppDao()
    private val transactionDao = database.transactionDao()
    private val settingsLockDao = database.settingsLockDao()

    val walletFlow: Flow<WalletEntity> = walletDao.observeWallet().map { it ?: WalletEntity() }
    val cardsFlow: Flow<List<VirtualCardEntity>> = cardDao.observeCards()
    val blockedAppsFlow: Flow<List<BlockedAppEntity>> = blockedAppDao.observeAll()
    val transactionsFlow: Flow<List<TransactionEntity>> = transactionDao.observeAll()
    val settingsLockFlow: Flow<SettingsLockState> = settingsLockDao.observeLock().map {
        (it ?: SettingsLockEntity()).toState()
    }

    private fun readBootCount(): Int {
        return try {
            val resolver = context?.contentResolver ?: return 0
            Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Throwable) {
            0
        }
    }

    suspend fun getSettingsLockState(): SettingsLockState {
        val entity = settingsLockDao.getLock() ?: return SettingsLockState()
        val nowWall = System.currentTimeMillis()
        // Advance lastSeenWallMs only when wall time moves forward meaningfully (>= 1 minute)
        if (nowWall - entity.lastSeenWallMs >= 60_000L) {
            val updated = entity.copy(lastSeenWallMs = nowWall)
            settingsLockDao.upsert(updated)
            return updated.toState()
        }
        return entity.toState()
    }

    suspend fun enableOrUpdateSettingsLock(
        lockedUntilWallMs: Long,
        allowEarlyUnlock: Boolean,
        earlyUnlockFee: Double
    ): OperationResult {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = readBootCount()
        val normalizedFee = EconomyCalculator.roundCredits(earlyUnlockFee)

        return database.withTransaction {
            val currentEntity = settingsLockDao.getLock() ?: SettingsLockEntity()
            val check = SettingsLockPolicy.validateLockUpdate(
                current = currentEntity.toState(),
                proposedUntilWallMs = lockedUntilWallMs,
                proposedAllowEarlyUnlock = allowEarlyUnlock,
                proposedEarlyUnlockFee = normalizedFee,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = bootCount
            )
            if (check is PolicyCheckResult.Denied) {
                return@withTransaction OperationResult.Error(check.reason)
            }

            val remainingDurationMs = (lockedUntilWallMs - nowWall).coerceAtLeast(0L)
            settingsLockDao.upsert(
                SettingsLockEntity(
                    id = 1,
                    isEnabled = true,
                    lockedUntilWallMs = lockedUntilWallMs,
                    lockedUntilElapsedMs = nowElapsed + remainingDurationMs,
                    bootCount = bootCount,
                    lastSeenWallMs = maxOf(currentEntity.lastSeenWallMs, nowWall),
                    allowEarlyUnlock = allowEarlyUnlock,
                    earlyUnlockFee = normalizedFee
                )
            )
            OperationResult.Success
        }
    }

    suspend fun unlockSettingsEarly(): OperationResult {
        ensureSeeded()
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = readBootCount()

        return database.withTransaction {
            val lockEntity = settingsLockDao.getLock()
                ?: return@withTransaction OperationResult.Error("Settings Lock is not active.")
            val lockState = lockEntity.toState()
            if (!SettingsLockPolicy.isLockActive(lockState, nowWall, nowElapsed, bootCount)) {
                return@withTransaction OperationResult.Error("Settings Lock is not active.")
            }
            if (!lockState.allowEarlyUnlock) {
                return@withTransaction OperationResult.Error("Early unlock is disabled for this Settings Lock.")
            }

            val wallet = walletDao.getWallet()
                ?: return@withTransaction OperationResult.Error("Wallet not initialized.")
            val fee = EconomyCalculator.roundCredits(lockState.earlyUnlockFee)
            if (wallet.availableCredits < fee) {
                return@withTransaction OperationResult.Error(
                    "Need ${EconomyCalculator.formatCredits(fee)} to unlock settings early."
                )
            }

            walletDao.upsert(
                wallet.copy(
                    availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits - fee),
                    totalSpentCredits = EconomyCalculator.roundCredits(wallet.totalSpentCredits + fee)
                )
            )
            transactionDao.insert(
                TransactionEntity(
                    type = TransactionType.FEE_UNBLOCK_APP,
                    title = "Early Block Lock Buyout",
                    amount = -fee,
                    timestamp = nowWall,
                    cardLast4 = null
                )
            )
            settingsLockDao.upsert(
                lockEntity.copy(
                    isEnabled = false,
                    lockedUntilWallMs = 0L,
                    lockedUntilElapsedMs = 0L,
                    lastSeenWallMs = maxOf(lockEntity.lastSeenWallMs, nowWall)
                )
            )
            OperationResult.Success
        }
    }

    suspend fun ensureSeeded() {
        val initialCredits = if (BuildConfig.QA_MODE) 1000.0 else 15.0
        database.withTransaction {
            if (walletDao.getWallet() == null) {
                walletDao.upsert(
                    WalletEntity(
                        id = 1,
                        availableCredits = initialCredits,
                        totalEarnedCredits = initialCredits,
                        totalSpentCredits = 0.0,
                        creditsPerFocusMinute = 1.0,
                        creditsPerUnlockMinute = 1.0,
                        blockListRemovalFee = 25.0
                    )
                )
            }
            if (cardDao.getCards().isEmpty()) {
                cardDao.insertAll(
                    listOf(
                        VirtualCardEntity(
                            id = 1,
                            cardName = "Focus Debit",
                            last4 = "4092",
                            rateMultiplier = 1.0,
                            themeStyle = "OBSIDIAN",
                            isSelected = true
                        ),
                        VirtualCardEntity(
                            id = 2,
                            cardName = "Emergency Reserve",
                            last4 = "8814",
                            rateMultiplier = 1.0,
                            themeStyle = "GOLD",
                            isSelected = false
                        )
                    )
                )
            }
            if (transactionDao.count() == 0) {
                transactionDao.insert(
                    TransactionEntity(
                        type = TransactionType.BONUS_COUPON,
                        title = "Welcome Bonus",
                        amount = initialCredits,
                        timestamp = System.currentTimeMillis(),
                        cardLast4 = "4092"
                    )
                )
            }
        }
    }

    suspend fun grantQaTestCredits(amount: Double = 500.0) {
        if (!BuildConfig.QA_MODE) return
        ensureSeeded()
        val credited = EconomyCalculator.roundCredits(amount.coerceAtLeast(0.0))
        if (credited <= 0.0) return
        database.withTransaction {
            val wallet = walletDao.getWallet() ?: return@withTransaction
            walletDao.upsert(
                wallet.copy(
                    availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits + credited),
                    totalEarnedCredits = EconomyCalculator.roundCredits(wallet.totalEarnedCredits + credited)
                )
            )
            transactionDao.insert(
                TransactionEntity(
                    type = TransactionType.BONUS_COUPON,
                    title = "QA Test Credits",
                    amount = credited,
                    timestamp = System.currentTimeMillis(),
                    cardLast4 = null
                )
            )
        }
    }

    suspend fun getWalletSnapshot(): WalletEntity {
        ensureSeeded()
        return walletDao.getWallet() ?: WalletEntity()
    }

    suspend fun selectCard(cardId: Int) {
        cardDao.selectCard(cardId)
    }

    suspend fun getBlockedApp(packageName: String): BlockedAppEntity? {
        return blockedAppDao.getByPackage(packageName)
    }

    fun observeBlockedApp(packageName: String): Flow<BlockedAppEntity?> {
        return blockedAppDao.observeByPackage(packageName)
    }

    suspend fun addBlockedApp(packageName: String, appName: String) {
        val wallet = getWalletSnapshot()
        val existing = blockedAppDao.getByPackage(packageName)
        if (existing == null) {
            blockedAppDao.upsert(
                BlockedAppEntity(
                    packageName = packageName,
                    appName = appName,
                    costPerMinute = wallet.creditsPerUnlockMinute,
                    unlockedUntilElapsedRealtime = 0L,
                    activeSessionTotalMinutes = 0
                )
            )
        }
    }

    suspend fun updateAppCostPerMinute(packageName: String, costPerMinute: Double): OperationResult {
        val rounded = EconomyCalculator.roundCredits(costPerMinute.coerceAtLeast(0.5))
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = readBootCount()

        return database.withTransaction {
            val app = blockedAppDao.getByPackage(packageName)
                ?: return@withTransaction OperationResult.Error("App is not on the blocklist.")
            val lockState = (settingsLockDao.getLock() ?: SettingsLockEntity()).toState()
            val check = SettingsLockPolicy.validateRateChange(
                state = lockState,
                currentRate = app.costPerMinute,
                newRate = rounded,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = bootCount
            )
            if (check is PolicyCheckResult.Denied) {
                return@withTransaction OperationResult.Error(check.reason)
            }
            blockedAppDao.updateCostPerMinute(packageName, rounded)
            OperationResult.Success
        }
    }

    suspend fun removeBlockedAppWithFee(packageName: String): OperationResult {
        ensureSeeded()
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = readBootCount()
        return database.withTransaction {
            val lockState = (settingsLockDao.getLock() ?: SettingsLockEntity()).toState()
            val check = SettingsLockPolicy.validateRemoveBlockedApp(
                state = lockState,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                currentBootCount = bootCount
            )
            if (check is PolicyCheckResult.Denied) {
                return@withTransaction OperationResult.Error(check.reason)
            }
            val wallet = walletDao.getWallet() ?: return@withTransaction OperationResult.Error("Wallet not initialized.")
            val app = blockedAppDao.getByPackage(packageName)
                ?: return@withTransaction OperationResult.Error("App is not on the blocklist.")
            val fee = wallet.blockListRemovalFee
            if (wallet.availableCredits < fee) {
                return@withTransaction OperationResult.Error(
                    "Need ${EconomyCalculator.formatCredits(fee)} to remove ${app.appName}."
                )
            }
            walletDao.upsert(
                wallet.copy(
                    availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits - fee),
                    totalSpentCredits = EconomyCalculator.roundCredits(wallet.totalSpentCredits + fee)
                )
            )
            transactionDao.insert(
                TransactionEntity(
                    type = TransactionType.FEE_UNBLOCK_APP,
                    title = "Removed ${app.appName} from Vault",
                    amount = -fee,
                    timestamp = System.currentTimeMillis(),
                    cardLast4 = null
                )
            )
            blockedAppDao.deleteByPackage(packageName)
            context?.let { MediaStopper.releaseBlockedPackage(it, packageName) }
            OperationResult.Success
        }
    }

    suspend fun unlockApp(
        packageName: String,
        minutes: Int,
        cardLast4: String,
        cardRateMultiplier: Double,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime()
    ): Result<Long> {
        ensureSeeded()
        return database.withTransaction {
            val wallet = walletDao.getWallet()
                ?: return@withTransaction Result.failure(IllegalStateException("Wallet missing"))
            val app = blockedAppDao.getByPackage(packageName)
                ?: return@withTransaction Result.failure(IllegalStateException("Blocked app not found"))

            val totalCost = EconomyCalculator.calculateUnlockCost(
                durationMinutes = minutes,
                costPerMinute = app.costPerMinute,
                cardRateMultiplier = cardRateMultiplier
            )
            if (wallet.availableCredits < totalCost) {
                return@withTransaction Result.failure(IllegalStateException("Insufficient credits"))
            }

            val baseElapsed = maxOf(nowElapsedRealtime, app.unlockedUntilElapsedRealtime)
            val newUnlockedUntil = baseElapsed + (minutes * 60_000L)
            val previousRemainingMinutes = if (app.unlockedUntilElapsedRealtime > nowElapsedRealtime) {
                ((app.unlockedUntilElapsedRealtime - nowElapsedRealtime) / 60_000.0).toInt()
            } else {
                0
            }
            val newTotalMinutes = previousRemainingMinutes + minutes

            walletDao.upsert(
                wallet.copy(
                    availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits - totalCost),
                    totalSpentCredits = EconomyCalculator.roundCredits(wallet.totalSpentCredits + totalCost)
                )
            )
            blockedAppDao.updateUnlockWindow(
                packageName = packageName,
                unlockedUntilElapsedRealtime = newUnlockedUntil,
                totalMinutes = newTotalMinutes
            )
            transactionDao.insert(
                TransactionEntity(
                    type = TransactionType.SPEND_UNLOCK,
                    title = "Unlocked ${app.appName} (${minutes}m)",
                    amount = -totalCost,
                    timestamp = System.currentTimeMillis(),
                    cardLast4 = cardLast4
                )
            )
            Result.success(newUnlockedUntil).also {
                context?.let { ctx ->
                    MediaStopper.releaseBlockedPackage(ctx, packageName)
                    val unlockedIntent = Intent(ACTION_APP_UNLOCKED)
                        .setPackage(ctx.packageName)
                        .putExtra(EXTRA_UNLOCKED_PACKAGE, packageName)
                        .putExtra(EXTRA_UNLOCKED_UNTIL_ELAPSED, newUnlockedUntil)
                    try { ctx.sendBroadcast(unlockedIntent) } catch (_: Throwable) { }
                }
            }
        }
    }

    suspend fun relockAndRefundApp(
        packageName: String,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime()
    ): Result<RelockResult> {
        ensureSeeded()
        return database.withTransaction {
            val wallet = walletDao.getWallet()
                ?: return@withTransaction Result.failure(IllegalStateException("Wallet missing"))
            val app = blockedAppDao.getByPackage(packageName)
                ?: return@withTransaction Result.failure(IllegalStateException("App not found"))

            val remainingMillis = (app.unlockedUntilElapsedRealtime - nowElapsedRealtime).coerceAtLeast(0L)
            val refund = EconomyCalculator.calculateRelockRefund(
                remainingMillis = remainingMillis,
                activeSessionTotalMinutes = app.activeSessionTotalMinutes,
                costPerMinute = app.costPerMinute
            )

            blockedAppDao.updateUnlockWindow(
                packageName = packageName,
                unlockedUntilElapsedRealtime = 0L,
                totalMinutes = 0
            )

            if (refund > 0.0) {
                walletDao.upsert(
                    wallet.copy(
                        availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits + refund),
                        totalSpentCredits = EconomyCalculator.roundCredits(
                            (wallet.totalSpentCredits - refund).coerceAtLeast(0.0)
                        )
                    )
                )
                transactionDao.insert(
                    TransactionEntity(
                        type = TransactionType.REFUND_RELOCK,
                        title = "Early Re-lock Refund (${app.appName})",
                        amount = refund,
                        timestamp = System.currentTimeMillis(),
                        cardLast4 = null
                    )
                )
            }
            Result.success(RelockResult(refundedCredits = refund, appName = app.appName))
        }
    }

    suspend fun clearExpiredUnlockIfNeeded(
        packageName: String,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime()
    ) {
        val app = blockedAppDao.getByPackage(packageName) ?: return
        if (app.unlockedUntilElapsedRealtime in 1L..nowElapsedRealtime) {
            blockedAppDao.updateUnlockWindow(packageName, 0L, 0)
        }
    }

    suspend fun getTodayFocusBonusCouponCount(): Int {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, 1)
        val endOfDay = cal.timeInMillis
        return transactionDao.countFocusBonusCouponsInRange(startOfDay, endOfDay)
    }

    suspend fun recordFocusCompletion(
        durationMinutes: Int,
        baseCredits: Double,
        bonusCredits: Double,
        cardLast4: String? = "4092"
    ) {
        ensureSeeded()
        database.withTransaction {
            val wallet = walletDao.getWallet() ?: return@withTransaction
            val totalPayout = EconomyCalculator.roundCredits(baseCredits + bonusCredits)
            val now = System.currentTimeMillis()

            walletDao.upsert(
                wallet.copy(
                    availableCredits = EconomyCalculator.roundCredits(wallet.availableCredits + totalPayout),
                    totalEarnedCredits = EconomyCalculator.roundCredits(wallet.totalEarnedCredits + totalPayout)
                )
            )
            transactionDao.insert(
                TransactionEntity(
                    type = TransactionType.EARN_FOCUS,
                    title = "Deep Focus (${durationMinutes}m)",
                    amount = EconomyCalculator.roundCredits(baseCredits),
                    timestamp = now,
                    cardLast4 = cardLast4
                )
            )
            if (bonusCredits > 0.0) {
                transactionDao.insert(
                    TransactionEntity(
                        type = TransactionType.BONUS_COUPON,
                        title = "Bonus Coupon",
                        amount = EconomyCalculator.roundCredits(bonusCredits),
                        timestamp = now + 1L,
                        cardLast4 = cardLast4
                    )
                )
            }
        }
    }

    companion object {
        const val ACTION_APP_UNLOCKED = "com.focusvault.wallet.action.APP_UNLOCKED"
        const val EXTRA_UNLOCKED_PACKAGE = "extra_unlocked_package"
        const val EXTRA_UNLOCKED_UNTIL_ELAPSED = "extra_unlocked_until_elapsed"
    }
}
