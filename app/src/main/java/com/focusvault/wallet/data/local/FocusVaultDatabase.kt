package com.focusvault.wallet.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.focusvault.wallet.data.local.dao.BlockedAppDao
import com.focusvault.wallet.data.local.dao.SettingsLockDao
import com.focusvault.wallet.data.local.dao.TransactionDao
import com.focusvault.wallet.data.local.dao.VirtualCardDao
import com.focusvault.wallet.data.local.dao.WalletDao
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.data.local.entity.SettingsLockEntity
import com.focusvault.wallet.data.local.entity.TransactionEntity
import com.focusvault.wallet.data.local.entity.VirtualCardEntity
import com.focusvault.wallet.data.local.entity.WalletEntity

@Database(
    entities = [
        WalletEntity::class,
        VirtualCardEntity::class,
        BlockedAppEntity::class,
        TransactionEntity::class,
        SettingsLockEntity::class
    ],
    version = 2,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class FocusVaultDatabase : RoomDatabase() {
    abstract fun walletDao(): WalletDao
    abstract fun virtualCardDao(): VirtualCardDao
    abstract fun blockedAppDao(): BlockedAppDao
    abstract fun transactionDao(): TransactionDao
    abstract fun settingsLockDao(): SettingsLockDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `settings_lock` (
                        `id` INTEGER NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        `lockedUntilWallMs` INTEGER NOT NULL,
                        `lockedUntilElapsedMs` INTEGER NOT NULL,
                        `bootCount` INTEGER NOT NULL,
                        `lastSeenWallMs` INTEGER NOT NULL,
                        `allowEarlyUnlock` INTEGER NOT NULL,
                        `earlyUnlockFee` REAL NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: FocusVaultDatabase? = null

        fun getInstance(context: Context): FocusVaultDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    FocusVaultDatabase::class.java,
                    "focusvault_wallet.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
