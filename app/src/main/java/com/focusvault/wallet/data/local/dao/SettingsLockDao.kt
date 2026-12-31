package com.focusvault.wallet.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.focusvault.wallet.data.local.entity.SettingsLockEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SettingsLockDao {
    @Query("SELECT * FROM settings_lock WHERE id = 1")
    fun observeLock(): Flow<SettingsLockEntity?>

    @Query("SELECT * FROM settings_lock WHERE id = 1")
    suspend fun getLock(): SettingsLockEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(lock: SettingsLockEntity)
}
