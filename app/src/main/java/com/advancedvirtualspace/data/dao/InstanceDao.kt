package com.advancedvirtualspace.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.InstanceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface InstanceDao {
    @Query("SELECT * FROM instances ORDER BY lastModified DESC")
    fun getAllInstances(): Flow<List<InstanceEntity>>

    @Query("SELECT * FROM instances WHERE instanceId = :instanceId")
    suspend fun getInstanceById(instanceId: String): InstanceEntity?

    @Query("SELECT * FROM instances WHERE appId = :appId ORDER BY displayName")
    fun getInstancesByAppId(appId: String): Flow<List<InstanceEntity>>

    @Query("SELECT * FROM instances WHERE state = :state ORDER BY displayName")
    fun getInstancesByState(state: InstanceState): Flow<List<InstanceEntity>>

    @Query("SELECT * FROM instances WHERE displayName LIKE '%' || :query || '%' ORDER BY displayName")
    fun searchInstances(query: String): Flow<List<InstanceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInstance(instance: InstanceEntity): Long

    @Update
    suspend fun updateInstance(instance: InstanceEntity)

    @Delete
    suspend fun deleteInstance(instance: InstanceEntity)

    @Query("DELETE FROM instances WHERE instanceId = :instanceId")
    suspend fun deleteInstanceById(instanceId: String)

    @Query("DELETE FROM instances WHERE appId = :appId")
    suspend fun deleteInstancesByAppId(appId: String)

    @Query("SELECT COUNT(*) FROM instances WHERE appId = :appId")
    suspend fun getInstanceCountByAppId(appId: String): Int

    @Query("SELECT COALESCE(SUM(storageUsed), 0) FROM instances WHERE appId = :appId")
    suspend fun getTotalStorageByAppId(appId: String): Long

    @Query("SELECT COALESCE(SUM(ramUsage), 0) FROM instances WHERE appId = :appId")
    suspend fun getTotalRamByAppId(appId: String): Long

    @Query("SELECT * FROM instances WHERE state = :state LIMIT :limit OFFSET :offset")
    fun getInstancesByStatePaginated(
        state: InstanceState,
        limit: Int,
        offset: Int
    ): Flow<List<InstanceEntity>>

    @Query("SELECT * FROM instances WHERE displayName LIKE '%' || :query || '%' LIMIT :limit OFFSET :offset")
    fun searchInstancesPaginated(
        query: String,
        limit: Int,
        offset: Int
    ): Flow<List<InstanceEntity>>

    @Query("SELECT instanceId FROM instances ORDER BY lastModified DESC LIMIT 1")
    suspend fun getLastInstanceId(): String?

    @Query("SELECT instanceId FROM instances ORDER BY createdAt DESC LIMIT 1")
    suspend fun getFirstInstanceId(): String?

    @Query("SELECT * FROM instances WHERE id = :id")
    suspend fun getInstanceById(id: Long): InstanceEntity?

    @Query("SELECT COUNT(*) FROM instances")
    suspend fun getTotalInstanceCount(): Int

    @Query("SELECT COALESCE(SUM(storageUsed), 0) FROM instances")
    suspend fun getTotalStorageUsed(): Long

    @Query("SELECT COALESCE(SUM(ramUsage), 0) FROM instances")
    suspend fun getTotalRamUsage(): Long

    @Query("SELECT COUNT(*) FROM instances WHERE state = :state")
    suspend fun getInstanceCountByState(state: InstanceState): Int

    // --- v2 one-shot helpers used by the orchestrator ---

    @Query("SELECT * FROM instances WHERE appId = :appId ORDER BY displayName")
    suspend fun getInstancesByAppIdOnce(appId: String): List<InstanceEntity>

    @Query("SELECT * FROM instances ORDER BY lastModified DESC")
    suspend fun getAllInstancesOnce(): List<InstanceEntity>

    @Query("SELECT * FROM instances WHERE state = :state")
    suspend fun getInstancesByStateOnce(state: InstanceState): List<InstanceEntity>

    @Query("SELECT instanceId FROM instances WHERE appId = :appId")
    suspend fun getUuidsByAppId(appId: String): List<String>
}
