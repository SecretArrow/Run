package com.advancedvirtualspace.data.dao

import androidx.room.*
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.DiagnosticStatus
import com.advancedvirtualspace.data.entity.DiagnosticType
import kotlinx.coroutines.flow.Flow

@Dao
interface DiagnosticDao {
    @Query("SELECT * FROM diagnostics ORDER BY createdAt DESC")
    fun getAllDiagnostics(): Flow<List<DiagnosticEntity>>

    @Query("SELECT * FROM diagnostics WHERE instanceId = :instanceId ORDER BY createdAt DESC")
    fun getDiagnosticsByInstanceId(instanceId: String): Flow<List<DiagnosticEntity>>

    @Query("SELECT * FROM diagnostics WHERE diagnosticType = :diagnosticType ORDER BY createdAt DESC")
    fun getDiagnosticsByType(diagnosticType: DiagnosticType): Flow<List<DiagnosticEntity>>

    @Query("SELECT * FROM diagnostics WHERE status = :status ORDER BY createdAt DESC")
    fun getDiagnosticsByStatus(status: DiagnosticStatus): Flow<List<DiagnosticEntity>>

    @Query("SELECT * FROM diagnostics WHERE createdAt >= :startTime AND createdAt <= :endTime ORDER BY createdAt DESC")
    fun getDiagnosticsByTimeRange(startTime: Long, endTime: Long): Flow<List<DiagnosticEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDiagnostic(diagnostic: DiagnosticEntity): Long

    @Update
    suspend fun updateDiagnostic(diagnostic: DiagnosticEntity)

    @Delete
    suspend fun deleteDiagnostic(diagnostic: DiagnosticEntity)

    @Query("DELETE FROM diagnostics WHERE instanceId = :instanceId")
    suspend fun deleteDiagnosticsByInstanceId(instanceId: String)

    @Query("SELECT COUNT(*) FROM diagnostics WHERE instanceId = :instanceId")
    suspend fun getDiagnosticCountByInstanceId(instanceId: String): Int

    @Query("SELECT COUNT(*) FROM diagnostics WHERE status = :status")
    suspend fun getDiagnosticCountByStatus(status: DiagnosticStatus): Int

    @Query("SELECT * FROM diagnostics WHERE id = :id")
    suspend fun getDiagnosticById(id: Long): DiagnosticEntity?

    @Query("SELECT COUNT(*) FROM diagnostics")
    suspend fun getTotalDiagnosticCount(): Int

    @Query("SELECT * FROM diagnostics ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getDiagnosticsPaginated(limit: Int, offset: Int): Flow<List<DiagnosticEntity>>

    @Query("SELECT * FROM diagnostics WHERE diagnosticType = :diagnosticType ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun getDiagnosticsByTypePaginated(diagnosticType: DiagnosticType, limit: Int, offset: Int): Flow<List<DiagnosticEntity>>

    // --- v2 one-shot helpers used by the orchestrator ---

    @Query("SELECT * FROM diagnostics ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentDiagnosticsOnce(limit: Int): List<DiagnosticEntity>

    @Query("SELECT * FROM diagnostics WHERE instanceId = :instanceId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getDiagnosticsForInstanceOnce(instanceId: String, limit: Int): List<DiagnosticEntity>
}
