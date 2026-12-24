package com.advancedvirtualspace.data.dao

import androidx.room.*
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.CrashType
import kotlinx.coroutines.flow.Flow

@Dao
interface CrashLogDao {
    @Query("SELECT * FROM crash_logs ORDER BY crashTime DESC")
    fun getAllCrashLogs(): Flow<List<CrashLogEntity>>

    @Query("SELECT * FROM crash_logs WHERE instanceId = :instanceId ORDER BY crashTime DESC")
    fun getCrashLogsByInstanceId(instanceId: String): Flow<List<CrashLogEntity>>

    @Query("SELECT * FROM crash_logs WHERE crashType = :crashType ORDER BY crashTime DESC")
    fun getCrashLogsByType(crashType: CrashType): Flow<List<CrashLogEntity>>

    @Query("SELECT * FROM crash_logs WHERE isResolved = :isResolved ORDER BY crashTime DESC")
    fun getUnresolvedCrashLogs(isResolved: Boolean): Flow<List<CrashLogEntity>>

    @Query("SELECT * FROM crash_logs WHERE crashTime >= :startTime AND crashTime <= :endTime ORDER BY crashTime DESC")
    fun getCrashLogsByTimeRange(startTime: Long, endTime: Long): Flow<List<CrashLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCrashLog(crashLog: CrashLogEntity): Long

    @Update
    suspend fun updateCrashLog(crashLog: CrashLogEntity)

    @Delete
    suspend fun deleteCrashLog(crashLog: CrashLogEntity)

    @Query("DELETE FROM crash_logs WHERE instanceId = :instanceId")
    suspend fun deleteCrashLogsByInstanceId(instanceId: String)

    @Query("UPDATE crash_logs SET isResolved = :isResolved WHERE id = :id")
    suspend fun resolveCrashLog(id: Long, isResolved: Boolean)

    @Query("SELECT COUNT(*) FROM crash_logs WHERE instanceId = :instanceId")
    suspend fun getCrashLogCountByInstanceId(instanceId: String): Int

    @Query("SELECT COUNT(*) FROM crash_logs WHERE isResolved = :isResolved")
    suspend fun getUnresolvedCrashLogCount(isResolved: Boolean): Int

    @Query("SELECT * FROM crash_logs WHERE id = :id")
    suspend fun getCrashLogById(id: Long): CrashLogEntity?

    @Query("SELECT COUNT(*) FROM crash_logs")
    suspend fun getTotalCrashLogCount(): Int

    @Query("SELECT * FROM crash_logs ORDER BY crashTime DESC LIMIT :limit OFFSET :offset")
    fun getCrashLogsPaginated(limit: Int, offset: Int): Flow<List<CrashLogEntity>>

    @Query("SELECT * FROM crash_logs WHERE crashType = :crashType ORDER BY crashTime DESC LIMIT :limit OFFSET :offset")
    fun getCrashLogsByTypePaginated(crashType: CrashType, limit: Int, offset: Int): Flow<List<CrashLogEntity>>

    // --- v2 one-shot helpers used by the orchestrator ---

    @Query("SELECT * FROM crash_logs ORDER BY crashTime DESC LIMIT :limit")
    suspend fun getRecentCrashLogsOnce(limit: Int): List<CrashLogEntity>
}
