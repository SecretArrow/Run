package com.advancedvirtualspace.data.dao

import androidx.room.*
import com.advancedvirtualspace.data.entity.BackupEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupDao {
    @Query("SELECT * FROM backups ORDER BY createdAt DESC")
    fun getAllBackups(): Flow<List<BackupEntity>>

    @Query("SELECT * FROM backups WHERE instanceId = :instanceId ORDER BY createdAt DESC")
    fun getBackupsByInstanceId(instanceId: String): Flow<List<BackupEntity>>

    @Query("SELECT * FROM backups WHERE backupName LIKE '%' || :query || '%' ORDER BY createdAt DESC")
    fun searchBackups(query: String): Flow<List<BackupEntity>>

    @Query("SELECT * FROM backups WHERE isComplete = :isComplete ORDER BY createdAt DESC")
    fun getBackupsByStatus(isComplete: Boolean): Flow<List<BackupEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackup(backup: BackupEntity): Long

    @Update
    suspend fun updateBackup(backup: BackupEntity)

    @Delete
    suspend fun deleteBackup(backup: BackupEntity)

    @Query("DELETE FROM backups WHERE instanceId = :instanceId")
    suspend fun deleteBackupsByInstanceId(instanceId: String)

    @Query("SELECT COUNT(*) FROM backups WHERE instanceId = :instanceId")
    suspend fun getBackupCountByInstanceId(instanceId: String): Int

    @Query("SELECT COALESCE(SUM(size), 0) FROM backups WHERE instanceId = :instanceId")
    suspend fun getTotalBackupSizeByInstanceId(instanceId: String): Long

    @Query("SELECT * FROM backups WHERE id = :id")
    suspend fun getBackupById(id: Long): BackupEntity?

    @Query("SELECT * FROM backups WHERE backupName = :backupName AND instanceId = :instanceId LIMIT 1")
    suspend fun getBackupByNameAndInstanceId(
        backupName: String,
        instanceId: String
    ): BackupEntity?

    @Query("SELECT COUNT(*) FROM backups")
    suspend fun getTotalBackupCount(): Int

    @Query("SELECT * FROM backups ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getBackupsPaginated(limit: Int, offset: Int): Flow<List<BackupEntity>>

    @Query("SELECT * FROM backups WHERE backupName LIKE '%' || :query || '%' LIMIT :limit OFFSET :offset")
    fun searchBackupsPaginated(query: String, limit: Int, offset: Int): Flow<List<BackupEntity>>

    @Query("SELECT * FROM backups WHERE isComplete = :isComplete ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getBackupsByStatusPaginated(isComplete: Boolean, limit: Int, offset: Int): Flow<List<BackupEntity>>
}
