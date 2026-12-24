package com.advancedvirtualspace.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.advancedvirtualspace.data.entity.RecoveryRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecoveryDao {

    @Insert
    suspend fun insert(record: RecoveryRecordEntity): Long

    @Query("SELECT * FROM recovery_records ORDER BY createdAt DESC LIMIT :limit")
    fun recentRecords(limit: Int): Flow<List<RecoveryRecordEntity>>

    @Query("SELECT * FROM recovery_records WHERE instanceUuid = :uuid ORDER BY createdAt DESC")
    fun recordsForInstance(uuid: String): Flow<List<RecoveryRecordEntity>>

    @Query("SELECT * FROM recovery_records WHERE instanceUuid = :uuid ORDER BY createdAt DESC")
    suspend fun recordsForInstanceOnce(uuid: String): List<RecoveryRecordEntity>

    @Query("SELECT COUNT(*) FROM recovery_records")
    suspend fun count(): Int
}
