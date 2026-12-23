package com.advancedvirtualspace.data.dao

import androidx.room.*
import com.advancedvirtualspace.data.entity.AppEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT * FROM apps ORDER BY appName")
    fun getAllApps(): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps WHERE packageName = :packageName")
    suspend fun getAppByPackageName(packageName: String): AppEntity?

    @Query("SELECT * FROM apps WHERE appName LIKE '%' || :query || '%' ORDER BY appName")
    fun searchApps(query: String): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps WHERE isInstalled = :isInstalled ORDER BY appName")
    fun getAppsByInstallStatus(isInstalled: Boolean): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps WHERE isSystemApp = :isSystemApp ORDER BY appName")
    fun getSystemApps(isSystemApp: Boolean): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps WHERE isVirtualizable = :isVirtualizable ORDER BY appName")
    fun getVirtualizableApps(isVirtualizable: Boolean): Flow<List<AppEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApp(app: AppEntity): Long

    @Update
    suspend fun updateApp(app: AppEntity)

    @Delete
    suspend fun deleteApp(app: AppEntity)

    @Query("DELETE FROM apps WHERE packageName = :packageName")
    suspend fun deleteAppByPackageName(packageName: String)

    @Query("SELECT COUNT(*) FROM apps WHERE isInstalled = :isInstalled")
    suspend fun getAppCountByInstallStatus(isInstalled: Boolean): Int

    @Query("SELECT COUNT(*) FROM apps WHERE isSystemApp = :isSystemApp")
    suspend fun getSystemAppCount(isSystemApp: Boolean): Int

    @Query("SELECT COUNT(*) FROM apps WHERE isVirtualizable = :isVirtualizable")
    suspend fun getVirtualizableAppCount(isVirtualizable: Boolean): Int

    @Query("SELECT * FROM apps WHERE packageName = :packageName LIMIT 1")
    suspend fun getAppByPackageName(packageName: String): AppEntity?

    @Query("SELECT COUNT(*) FROM apps")
    suspend fun getTotalAppCount(): Int

    @Query("SELECT * FROM apps ORDER BY appName LIMIT :limit OFFSET :offset")
    fun getAppsPaginated(limit: Int, offset: Int): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps WHERE appName LIKE '%' || :query || '%' LIMIT :limit OFFSET :offset")
    fun searchAppsPaginated(query: String, limit: Int, offset: Int): Flow<List<AppEntity>>
}
