package com.advancedvirtualspace.data.repository

import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import kotlinx.coroutines.flow.Flow

class InstanceRepository(
    private val instanceDao: InstanceDao,
    private val appDao: AppDao,
    private val backupDao: BackupDao
) {
    fun getAllInstances(): Flow<List<InstanceEntity>> = instanceDao.getAllInstances()

    suspend fun getInstanceById(instanceId: String): InstanceEntity? =
        instanceDao.getInstanceById(instanceId)

    suspend fun getInstanceById(id: Long): InstanceEntity? = instanceDao.getInstanceById(id)

    fun getInstancesByAppId(appId: String): Flow<List<InstanceEntity>> =
        instanceDao.getInstancesByAppId(appId)

    suspend fun getInstancesByAppIdOnce(appId: String): List<InstanceEntity> =
        instanceDao.getInstancesByAppIdOnce(appId)

    suspend fun getAllInstancesOnce(): List<InstanceEntity> =
        instanceDao.getAllInstancesOnce()

    suspend fun getRunningInstancesOnce(): List<InstanceEntity> =
        instanceDao.getInstancesByStateOnce(InstanceState.RUNNING)

    fun getInstancesByState(state: InstanceState): Flow<List<InstanceEntity>> =
        instanceDao.getInstancesByState(state)

    fun searchInstances(query: String): Flow<List<InstanceEntity>> =
        instanceDao.searchInstances(query)

    suspend fun insertInstance(instance: InstanceEntity): Long =
        instanceDao.insertInstance(instance)

    suspend fun updateInstance(instance: InstanceEntity) = instanceDao.updateInstance(instance)

    suspend fun deleteInstance(instance: InstanceEntity) = instanceDao.deleteInstance(instance)

    suspend fun deleteInstanceById(instanceId: String) = instanceDao.deleteInstanceById(instanceId)

    suspend fun deleteInstancesByAppId(appId: String) = instanceDao.deleteInstancesByAppId(appId)

    suspend fun getInstanceCountByAppId(appId: String): Int =
        instanceDao.getInstanceCountByAppId(appId)

    suspend fun getTotalStorageByAppId(appId: String): Long =
        instanceDao.getTotalStorageByAppId(appId)

    suspend fun getTotalRamByAppId(appId: String): Long =
        instanceDao.getTotalRamByAppId(appId)

    suspend fun getTotalStorageUsed(): Long = instanceDao.getTotalStorageUsed()

    suspend fun getTotalRamUsage(): Long = instanceDao.getTotalRamUsage()

    suspend fun getTotalInstanceCount(): Int = instanceDao.getTotalInstanceCount()

    suspend fun getInstanceCountByState(state: InstanceState): Int =
        instanceDao.getInstanceCountByState(state)

    suspend fun saveInstance(instance: InstanceEntity) {
        val existing = instanceDao.getInstanceById(instance.instanceId)
        if (existing != null) {
            instanceDao.updateInstance(instance.copy(id = existing.id))
        } else {
            instanceDao.insertInstance(instance)
        }
    }
}

class AppRepository(private val appDao: AppDao) {
    fun getAllApps(): Flow<List<AppEntity>> = appDao.getAllApps()

    suspend fun getAppByPackageName(packageName: String): AppEntity? =
        appDao.getAppByPackageName(packageName)

    suspend fun getAppById(id: Long): AppEntity? = appDao.getAppById(id)

    fun searchApps(query: String): Flow<List<AppEntity>> = appDao.searchApps(query)

    fun getAppsByInstallStatus(isInstalled: Boolean): Flow<List<AppEntity>> =
        appDao.getAppsByInstallStatus(isInstalled)

    fun getSystemApps(isSystemApp: Boolean): Flow<List<AppEntity>> =
        appDao.getSystemApps(isSystemApp)

    fun getVirtualizableApps(isVirtualizable: Boolean): Flow<List<AppEntity>> =
        appDao.getVirtualizableApps(isVirtualizable)

    suspend fun insertApp(app: AppEntity): Long = appDao.insertApp(app)

    suspend fun updateApp(app: AppEntity) = appDao.updateApp(app)

    suspend fun deleteApp(app: AppEntity) = appDao.deleteApp(app)

    suspend fun deleteAppByPackageName(packageName: String) =
        appDao.deleteAppByPackageName(packageName)

    suspend fun getTotalAppCount(): Int = appDao.getTotalAppCount()

    /** Upserts and returns the entity carrying its database id. */
    suspend fun saveApp(app: AppEntity): AppEntity {
        val existing = appDao.getAppByPackageName(app.packageName)
        return if (existing != null) {
            val updated = app.copy(id = existing.id)
            appDao.updateApp(updated)
            updated
        } else {
            val id = appDao.insertApp(app)
            app.copy(id = id)
        }
    }
}

class BackupRepository(private val backupDao: BackupDao) {
    fun getAllBackups(): Flow<List<BackupEntity>> = backupDao.getAllBackups()

    fun getBackupsByInstanceId(instanceId: String): Flow<List<BackupEntity>> =
        backupDao.getBackupsByInstanceId(instanceId)

    fun searchBackups(query: String): Flow<List<BackupEntity>> = backupDao.searchBackups(query)

    fun getBackupsByStatus(isComplete: Boolean): Flow<List<BackupEntity>> =
        backupDao.getBackupsByStatus(isComplete)

    suspend fun insertBackup(backup: BackupEntity): Long = backupDao.insertBackup(backup)

    suspend fun updateBackup(backup: BackupEntity) = backupDao.updateBackup(backup)

    suspend fun deleteBackup(backup: BackupEntity) = backupDao.deleteBackup(backup)

    suspend fun deleteBackupsByInstanceId(instanceId: String) =
        backupDao.deleteBackupsByInstanceId(instanceId)

    suspend fun getBackupCountByInstanceId(instanceId: String): Int =
        backupDao.getBackupCountByInstanceId(instanceId)

    suspend fun getTotalBackupSizeByInstanceId(instanceId: String): Long =
        backupDao.getTotalBackupSizeByInstanceId(instanceId)

    suspend fun getTotalBackupCount(): Int = backupDao.getTotalBackupCount()
}
