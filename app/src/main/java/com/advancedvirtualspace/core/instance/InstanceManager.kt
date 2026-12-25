package com.advancedvirtualspace.core.instance

import android.content.Context
import android.os.Bundle
import com.advancedvirtualspace.core.backup.BackupHandle
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.backup.BackupManager
import com.advancedvirtualspace.core.backup.BackupPreview
import com.advancedvirtualspace.core.backup.RestoreHandle
import com.advancedvirtualspace.core.recovery.RecoveryEngine
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.storage.InstanceMeta
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.storage.StorageInspection
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.DiagnosticDao
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.CrashType
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.DiagnosticStatus
import com.advancedvirtualspace.data.entity.DiagnosticType
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import com.advancedvirtualspace.virtualization.EngineRegistry
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.CompatReport
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.virtualization.model.InstallProgress
import com.advancedvirtualspace.virtualization.model.InstanceSpec
import com.advancedvirtualspace.virtualization.model.LaunchOutcome
import com.advancedvirtualspace.virtualization.model.LaunchOptions
import com.advancedvirtualspace.virtualization.model.ParsedApk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** One line of the dashboard recent-activities feed. */
data class ActivityEntry(
    val timestampMs: Long,
    val title: String,
    val detail: String,
    val kind: String
)

/** Aggregated numbers for the Dashboard. */
data class DashboardCore(
    val totalApps: Int,
    val totalInstances: Int,
    val runningInstances: Int,
    val usedStorageBytes: Long,
    val availableStorageBytes: Long
)

/** Result of a health inspection. */
data class HealthInspection(
    val uuid: String,
    val displayName: String,
    val healthy: Boolean,
    val problems: List<String>,
    val storage: StorageInspection,
    val recentCrashes: Int
)

/** A trashed instance shown in the trash list. */
data class TrashedInstance(
    val uuid: String,
    val packageName: String,
    val displayName: String,
    val sizeBytes: Long
)

/**
 * The single orchestrator used by the UI. Every instance lifecycle operation
 * (create, duplicate, launch, stop, delete, backup, restore, upgrade) flows
 * through here, so journals, DB state and engine calls stay consistent.
 */
@Singleton
class InstanceManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appRepository: AppRepository,
    private val instanceRepository: com.advancedvirtualspace.data.repository.InstanceRepository,
    private val appDao: AppDao,
    private val diagnosticDao: DiagnosticDao,
    private val crashDao: CrashLogDao,
    private val registry: EngineRegistry,
    private val storage: InstanceStorage,
    private val backupManager: BackupManager,
    private val recovery: RecoveryEngine,
    private val settings: SettingsRepository
) {

    // ------------------------------------------------------------------
    // Observables
    // ------------------------------------------------------------------

    fun instancesFlow(): Flow<List<InstanceEntity>> = instanceRepository.getAllInstances()

    fun appsFlow(): Flow<List<AppEntity>> = appRepository.getAllApps()

    fun dashboardFlow(): Flow<DashboardCore> = combine(
        appRepository.getAllApps(),
        instanceRepository.getAllInstances()
    ) { apps, instances ->
        DashboardCore(
            totalApps = apps.size,
            totalInstances = instances.size,
            runningInstances = instances.count { it.state == InstanceState.RUNNING },
            usedStorageBytes = instances.sumOf { it.storageUsed },
            availableStorageBytes = storage.availableBytes()
        )
    }.flowOn(Dispatchers.IO)

    // ------------------------------------------------------------------
    // Lookup helpers
    // ------------------------------------------------------------------

    suspend fun instanceByUuid(uuid: String): InstanceEntity? =
        instanceRepository.getInstanceById(uuid)

    suspend fun appById(appId: Long): AppEntity? =
        appRepository.getAppById(appId)

    suspend fun instancesForPackage(packageName: String): List<InstanceEntity> =
        instanceRepository.getInstancesByAppIdOnce(packageName)

    suspend fun capabilities(): List<EngineCapabilities> = registry.capabilities()

    // ------------------------------------------------------------------
    // Instance lifecycle
    // ------------------------------------------------------------------

    suspend fun createInstance(
        appId: Long,
        displayName: String?,
        backendId: String?
    ): Result<InstanceEntity> = withContext(Dispatchers.IO) {
        val app = appDao.getAppById(appId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown app id $appId"))
        val parsed = runCatching { ParsedApk.fromJson(app.metadata ?: "") }.getOrNull()
            ?: return@withContext Result.failure(
                IllegalStateException("App metadata missing for ${app.packageName}")
            )

        val engine = if (backendId != null) registry.engine(backendId) else registry.resolveBackend()
        if (!engine.isAvailable()) {
            return@withContext Result.failure(
                IllegalStateException("${engine.displayName} is not available on this device")
            )
        }

        val uuid = UUID.randomUUID().toString()
        val name = displayName?.takeIf { it.isNotBlank() } ?: defaultCloneName(app.appName)
        val journal = storage.journalFor(uuid, OP_INSTALL)
        val now = System.currentTimeMillis()

        try {
            journal.begin(listOf("skeleton", "install-apk", "verify"))

            val meta = InstanceMeta(
                uuid = uuid,
                packageName = app.packageName,
                displayName = name,
                versionName = parsed.versionName,
                versionCode = parsed.versionCode,
                backendId = engine.backendId,
                abi = parsed.abis.firstOrNull() ?: "none",
                createdAtMs = now
            )
            storage.createInstanceSkeleton(uuid, meta)
            journal.stepDone("skeleton")

            val spec = specOf(app, uuid, name, parsed, engine.backendId)
            val installResult = engine.install(parsed, spec) { }
            if (installResult.isFailure) {
                throw installResult.exceptionOrNull()
                    ?: IllegalStateException("install failed")
            }
            journal.stepDone("install-apk")

            // Exclude our own open journal: this check validates the TREE,
            // not the transaction that is still in progress.
            val integrity = storage.verifyIntegrity(uuid, OP_INSTALL)
            if (!integrity.healthy) {
                throw IllegalStateException("Integrity check failed: ${integrity.problems.joinToString()}")
            }
            journal.stepDone("verify")
            journal.commit()

            val entity = InstanceEntity(
                instanceId = uuid,
                appId = app.packageName,
                appName = app.appName,
                appIcon = app.appIcon,
                displayName = name,
                state = InstanceState.IDLE,
                storageUsed = storage.usedBytes(uuid),
                createdAt = java.util.Date(now),
                lastModified = java.util.Date(now),
                isRootMode = engine.backendId == BackendIds.ROOT_MULTIUSER,
                backendId = engine.backendId,
                healthState = "OK",
                appVersionCode = parsed.versionCode,
                appVersionName = parsed.versionName
            )
            val id = instanceRepository.insertInstance(entity)
            recordDiagnostic(
                type = DiagnosticType.HEALTH_CHECK,
                instanceUuid = uuid,
                displayName = name,
                appId = app.packageName,
                result = "Instance created (${engine.displayName})"
            )
            Result.success(entity.copy(id = id))
        } catch (t: Throwable) {
            journal.abort()
            // A brand-new instance has no user data; failing creation cleans up.
            runCatching { storage.deleteInstanceTree(uuid) }
            recordCrash(
                CrashType.INSTALLATION_FAILURE, "Instance creation failed: ${t.message}", uuid, name, app.packageName
            )
            EngineLog.e(TAG, "createInstance failed", t)
            Result.failure(t)
        }
    }

    suspend fun duplicateInstance(uuid: String, newName: String?): Result<InstanceEntity> =
        withContext(Dispatchers.IO) {
            val source = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val newUuid = UUID.randomUUID().toString()
            val name = newName?.takeIf { it.isNotBlank() } ?: defaultCloneName(source.displayName)
            val journal = storage.journalFor(newUuid, OP_DUPLICATE)
            try {
                journal.begin(listOf("copy", "verify", "register"))
                storage.duplicateInstance(uuid, newUuid)
                journal.stepDone("copy")

                storage.readInstanceMeta(newUuid)?.let {
                    storage.writeInstanceMeta(
                        newUuid,
                        it.copy(uuid = newUuid, displayName = name, createdAtMs = System.currentTimeMillis())
                    )
                }
                val integrity = storage.verifyIntegrity(newUuid, OP_DUPLICATE)
                if (!integrity.healthy) {
                    throw IllegalStateException("Copy failed integrity: ${integrity.problems.joinToString()}")
                }
                journal.stepDone("verify")

                val entity = source.copy(
                    id = 0,
                    instanceId = newUuid,
                    displayName = name,
                    state = InstanceState.IDLE,
                    storageUsed = storage.usedBytes(newUuid),
                    createdAt = java.util.Date(),
                    lastModified = java.util.Date(),
                    backendId = source.backendId,
                    healthState = "OK",
                    lastError = null
                )
                val id = instanceRepository.insertInstance(entity)
                journal.stepDone("register")
                journal.commit()
                recordDiagnostic(
                    DiagnosticType.HEALTH_CHECK, newUuid, name, source.appId,
                    "Duplicated from $uuid"
                )
                Result.success(entity.copy(id = id))
            } catch (t: Throwable) {
                journal.abort()
                runCatching { storage.deleteInstanceTree(newUuid) }
                recordCrash(CrashType.STORAGE_ERROR, "Duplicate failed: ${t.message}", newUuid, name, source.appId)
                Result.failure(t)
            }
        }

    suspend fun renameInstance(uuid: String, newName: String): Result<InstanceEntity> =
        withContext(Dispatchers.IO) {
            val entity = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val updated = entity.copy(
                displayName = newName.trim(),
                lastModified = java.util.Date()
            )
            instanceRepository.updateInstance(updated)
            storage.readInstanceMeta(uuid)?.let {
                storage.writeInstanceMeta(uuid, it.copy(displayName = newName.trim()))
            }
            Result.success(updated)
        }

    suspend fun launchInstance(
        uuid: String,
        extras: Bundle? = null
    ): Result<LaunchOutcome> = withContext(Dispatchers.IO) {
        val entity = instanceRepository.getInstanceById(uuid)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
        val app = appRepository.getAppByPackageName(entity.appId)
            ?: return@withContext Result.failure(IllegalStateException("Imported app missing for ${entity.appId}"))
        val engine = registry.engineFor(entity)

        if (!engine.isAvailable()) {
            return@withContext Result.failure(
                IllegalStateException("${engine.displayName} is not available; check Virtualization Settings")
            )
        }
        if (engine.isRunning(specOf(app, entity))) {
            return@withContext Result.success(
                LaunchOutcome(
                    runningComponent = null,
                    pid = android.os.Process.myPid(),
                    backendNote = "Instance already running"
                )
            )
        }

        // Mark intent before launching so recovery sees the attempt.
        instanceRepository.updateInstance(
            entity.copy(state = InstanceState.RUNNING, lastModified = java.util.Date())
        )
        val result = engine.launch(specOf(app, entity), LaunchOptions(extras = extras))
        if (result.isSuccess) {
            val outcome = result.getOrThrow()
            bumpLaunchStats(entity)
            recordDiagnostic(
                DiagnosticType.HEALTH_CHECK, uuid, entity.displayName, entity.appId,
                "Launched ${outcome.runningComponent ?: "?"}"
            )
        } else {
            val error = result.exceptionOrNull()
            instanceRepository.updateInstance(
                entity.copy(
                    state = InstanceState.IDLE,
                    lastModified = java.util.Date(),
                    healthState = "WARN",
                    lastError = error?.message
                )
            )
            recordCrash(
                CrashType.VIRTUALIZATION_ENGINE_CRASH,
                "Launch failed: ${error?.message}",
                uuid,
                entity.displayName,
                entity.appId
            )
        }
        result
    }

    suspend fun stopInstance(uuid: String, force: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            val entity = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val engine = registry.engineFor(entity)
            val result = engine.stop(specOf(entity), force)
            instanceRepository.updateInstance(
                entity.copy(
                    state = InstanceState.STOPPED,
                    lastModified = java.util.Date()
                )
            )
            result
        }

    suspend fun isInstanceRunning(uuid: String): Boolean {
        val entity = instanceRepository.getInstanceById(uuid) ?: return false
        return registry.engineFor(entity).isRunning(specOf(entity))
    }

    /**
     * Soft delete: stops the instance if needed, then moves it to trash.
     * No data is destroyed until [purgeInstance].
     */
    suspend fun deleteInstance(uuid: String): Result<Unit> = withContext(Dispatchers.IO) {
        val entity = instanceRepository.getInstanceById(uuid)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
        try {
            if (registry.engineFor(entity).isRunning(specOf(entity))) {
                registry.engineFor(entity).stop(specOf(entity), force = false)
            }
            registry.engineFor(entity).uninstall(specOf(entity))
            storage.moveToTrash(uuid)
            instanceRepository.deleteInstance(entity)
            recordDiagnostic(
                DiagnosticType.HEALTH_CHECK, uuid, entity.displayName, entity.appId,
                "Moved to trash (recoverable)"
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            recordCrash(CrashType.STORAGE_ERROR, "Delete failed: ${t.message}", uuid, entity.displayName, entity.appId)
            Result.failure(t)
        }
    }

    suspend fun listTrashed(): List<TrashedInstance> = withContext(Dispatchers.IO) {
        storage.listTrashed().mapNotNull { uuid ->
            val meta = storage.readInstanceMeta(uuid) ?: return@mapNotNull null
            TrashedInstance(
                uuid = uuid,
                packageName = meta.packageName,
                displayName = meta.displayName,
                sizeBytes = storage.usedBytes(uuid)
            )
        }
    }

    suspend fun restoreTrashedInstance(uuid: String): Result<InstanceEntity> =
        withContext(Dispatchers.IO) {
            if (!storage.restoreFromTrash(uuid)) {
                return@withContext Result.failure(IllegalArgumentException("Nothing to restore for $uuid"))
            }
            val meta = storage.readInstanceMeta(uuid)
                ?: return@withContext Result.failure(IllegalStateException("Trashed instance lost its meta"))
            val entity = InstanceEntity(
                instanceId = uuid,
                appId = meta.packageName,
                appName = meta.packageName,
                displayName = meta.displayName,
                state = InstanceState.IDLE,
                storageUsed = storage.usedBytes(uuid),
                createdAt = java.util.Date(meta.createdAtMs),
                lastModified = java.util.Date(),
                backendId = meta.backendId,
                healthState = "OK",
                appVersionCode = meta.versionCode,
                appVersionName = meta.versionName
            )
            val id = instanceRepository.insertInstance(entity)
            recordDiagnostic(
                DiagnosticType.HEALTH_CHECK, uuid, meta.displayName, meta.packageName,
                "Restored from trash"
            )
            Result.success(entity.copy(id = id))
        }

    suspend fun purgeInstance(uuid: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { storage.purgeFromTrash(uuid) }
            .onFailure { return@withContext Result.failure(it) }
        recordDiagnostic(DiagnosticType.HEALTH_CHECK, uuid, "", "", "Purged permanently")
        Result.success(Unit)
    }

    // ------------------------------------------------------------------
    // Backups
    // ------------------------------------------------------------------

    suspend fun backupInstance(uuid: String, kind: BackupKind): Result<BackupHandle> =
        withContext(Dispatchers.IO) {
            val result = backupManager.createBackup(uuid, kind) { }
            if (result.isSuccess) {
                markBackupAvailable(uuid)
                recordDiagnostic(
                    DiagnosticType.STORAGE_INTEGRITY, uuid, "", "",
                    "Backup created (${kind.name.lowercase()})"
                )
            } else {
                recordCrash(
                    CrashType.STORAGE_ERROR,
                    "Backup failed: ${result.exceptionOrNull()?.message}", uuid, "", ""
                )
            }
            result
        }

    suspend fun restoreBackup(backupId: Long, newUuid: String? = null): Result<RestoreHandle> =
        withContext(Dispatchers.IO) {
            val result = backupManager.restoreBackup(backupId, newUuid)
            if (result.isSuccess) {
                recordDiagnostic(
                    DiagnosticType.RECOVERY_TEST, result.getOrThrow().uuid, "", "",
                    "Restored backup #$backupId"
                )
            } else {
                recordCrash(
                    CrashType.STORAGE_ERROR,
                    "Restore failed: ${result.exceptionOrNull()?.message}", newUuid ?: "", "", ""
                )
            }
            result
        }

    suspend fun backupPreview(backupId: Long): Result<BackupPreview> =
        backupManager.restorePreview(backupId)

    suspend fun backupsFlow() = backupManager.observeBackups()

    suspend fun deleteBackup(backupId: Long): Result<Unit> = backupManager.deleteBackup(backupId)

    suspend fun enforceRetention() = backupManager.enforceRetention()

    // ------------------------------------------------------------------
    // Upgrade
    // ------------------------------------------------------------------

    /**
     * Upgrades the app APK of an instance, keeping the instance data intact.
     * Takes a pre-upgrade backup first when enabled.
     */
    suspend fun upgradeInstanceApp(uuid: String, newApk: ParsedApk): Result<Unit> =
        withContext(Dispatchers.IO) {
            val entity = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val engine = registry.engineFor(entity)
            val journal = storage.journalFor(uuid, OP_UPGRADE)
            try {
                if (settings.current().preOperationBackup) {
                    backupManager.createBackup(uuid, BackupKind.PRE_UPGRADE) { }
                        .onFailure {
                            // A failed pre-upgrade backup must abort the upgrade.
                            throw IllegalStateException("Pre-upgrade backup failed: ${it.message}")
                        }
                }
                journal.begin(listOf("replace-apk", "verify", "update-meta"))
                val install = engine.install(newApk, specOf(entity, newApk.versionCode, newApk.versionName)) { }
                if (install.isFailure) throw install.exceptionOrNull()!!
                journal.stepDone("replace-apk")

                val integrity = storage.verifyIntegrity(uuid, OP_UPGRADE)
                if (!integrity.healthy) {
                    throw IllegalStateException("Integrity check after upgrade failed")
                }
                journal.stepDone("verify")

                storage.readInstanceMeta(uuid)?.let {
                    storage.writeInstanceMeta(
                        uuid,
                        it.copy(
                            versionName = newApk.versionName,
                            versionCode = newApk.versionCode,
                            lastLaunchAtMs = it.lastLaunchAtMs
                        )
                    )
                }
                instanceRepository.updateInstance(
                    entity.copy(
                        appVersionName = newApk.versionName,
                        appVersionCode = newApk.versionCode,
                        lastModified = java.util.Date(),
                        healthState = "OK"
                    )
                )
                journal.stepDone("update-meta")
                journal.commit()
                recordDiagnostic(
                    DiagnosticType.HEALTH_CHECK, uuid, entity.displayName, entity.appId,
                    "Upgraded app to v${newApk.versionName ?: "?"}"
                )
                Result.success(Unit)
            } catch (t: Throwable) {
                runCatching { journal.abort() }
                    .onFailure { EngineLog.w(TAG, "upgrade journal abort failed", it) }
                recordCrash(
                    CrashType.INSTALLATION_FAILURE,
                    "Upgrade failed: ${t.message}", uuid, entity.displayName, entity.appId
                )
                Result.failure(t)
            }
        }

    // ------------------------------------------------------------------
    // Inspection & diagnostics
    // ------------------------------------------------------------------

    suspend fun inspectStorage(uuid: String): Result<StorageInspection> =
        withContext(Dispatchers.IO) {
            val entity = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val integrity = storage.verifyIntegrity(uuid)
            val apkDir = storage.apkDir(uuid)
            val dataDir = storage.dataDir(uuid)
            val nativeDir = storage.nativeDir(uuid)
            val inspection = StorageInspection(
                uuid = uuid,
                apkBytes = dirSize(apkDir),
                dataBytes = integrity.dataBytes,
                nativeBytes = dirSize(nativeDir),
                otherBytes = 0,
                totalBytes = dirSize(storage.instanceDir(uuid)),
                fileCount = integrity.fileCount,
                healthy = integrity.healthy,
                problems = integrity.problems
            )
            if (!integrity.healthy) {
                instanceRepository.updateInstance(
                    entity.copy(healthState = "WARN", lastError = integrity.problems.firstOrNull())
                )
            }
            Result.success(inspection)
        }

    suspend fun inspectHealth(uuid: String): Result<HealthInspection> =
        withContext(Dispatchers.IO) {
            val entity = instanceRepository.getInstanceById(uuid)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown instance $uuid"))
            val storageResult = inspectStorage(uuid)
            val crashes = crashDao.getCrashLogCountByInstanceId(uuid)
            val storageInspection = storageResult.getOrNull()
            val problems = storageInspection?.problems ?: listOf("storage inspection failed")
            val recoveryProblems = recovery.scanIntegrity(uuid).problems
            val allProblems = problems + recoveryProblems
            Result.success(
                HealthInspection(
                    uuid = uuid,
                    displayName = entity.displayName,
                    healthy = allProblems.isEmpty(),
                    problems = allProblems,
                    storage = storageInspection ?: StorageInspection(
                        uuid, 0, 0, 0, 0, 0, 0, false, listOf("storage inspection failed")
                    ),
                    recentCrashes = crashes
                )
            )
        }

    suspend fun diagnosticEntries(uuid: String?, limit: Int = 100): List<DiagnosticEntity> =
        withContext(Dispatchers.IO) {
            if (uuid == null) diagnosticDao.getRecentDiagnosticsOnce(limit)
            else diagnosticDao.getDiagnosticsForInstanceOnce(uuid, limit)
        }

    suspend fun recentActivities(limit: Int = 20): List<ActivityEntry> =
        withContext(Dispatchers.IO) {
            val diags = diagnosticDao.getRecentDiagnosticsOnce(limit)
            val crashes = crashDao.getRecentCrashLogsOnce(limit)
            val merged = diags.map {
                ActivityEntry(it.createdAt.time, "Diagnostics", it.result ?: "", it.diagnosticType.name)
            } + crashes.map {
                ActivityEntry(it.crashTime.time, "Crash", it.errorMessage, it.crashType.name)
            }
            merged.sortedByDescending { it.timestampMs }.take(limit)
        }

    suspend fun compatReportForApp(appId: Long): Result<CompatReport> =
        withContext(Dispatchers.IO) {
            val app = appDao.getAppById(appId)
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown app $appId"))
            val parsed = runCatching { ParsedApk.fromJson(app.metadata ?: "") }.getOrNull()
                ?: return@withContext Result.failure(IllegalStateException("App metadata missing"))
            Result.success(registry.resolveBackend().analyze(parsed))
        }

    /**
     * Re-syncs DB state with the engine's live view — call from a periodic
     * UI refresh; detects instances that ended without our involvement.
     */
    suspend fun refreshRunningStates() = withContext(Dispatchers.IO) {
        val running = instanceRepository.getRunningInstancesOnce()
        for (entity in running) {
            val engine = registry.engineFor(entity)
            if (!engine.isRunning(specOf(entity))) {
                instanceRepository.updateInstance(
                    entity.copy(state = InstanceState.STOPPED, lastModified = java.util.Date())
                )
            }
        }
    }

    suspend fun recoverInstance(uuid: String) = recovery.recoverInstance(uuid)

    suspend fun startupRecovery() = recovery.runStartupRecovery()

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun specOf(app: AppEntity, uuid: String, name: String, parsed: ParsedApk, backendId: String) =
        InstanceSpec(
            uuid = uuid,
            packageName = app.packageName,
            displayName = name,
            versionName = parsed.versionName,
            versionCode = parsed.versionCode,
            backendId = backendId
        )

    private fun specOf(entity: InstanceEntity) = InstanceSpec(
        uuid = entity.instanceId,
        packageName = entity.appId,
        displayName = entity.displayName,
        versionName = entity.appVersionName,
        versionCode = entity.appVersionCode,
        backendId = entity.backendId
    )

    private fun specOf(app: AppEntity, entity: InstanceEntity) = InstanceSpec(
        uuid = entity.instanceId,
        packageName = app.packageName,
        displayName = entity.displayName,
        versionName = entity.appVersionName,
        versionCode = entity.appVersionCode,
        backendId = entity.backendId
    )

    private fun specOf(entity: InstanceEntity, versionCode: Long?, versionName: String?) = InstanceSpec(
        uuid = entity.instanceId,
        packageName = entity.appId,
        displayName = entity.displayName,
        versionName = versionName,
        versionCode = versionCode,
        backendId = entity.backendId
    )

    private suspend fun bumpLaunchStats(entity: InstanceEntity) {
        val meta = storage.readInstanceMeta(entity.instanceId)
        if (meta != null) {
            storage.writeInstanceMeta(
                entity.instanceId,
                meta.copy(
                    lastLaunchAtMs = System.currentTimeMillis(),
                    launchCount = meta.launchCount + 1
                )
            )
        }
        instanceRepository.updateInstance(
            entity.copy(
                state = InstanceState.RUNNING,
                lastModified = java.util.Date(),
                storageUsed = storage.usedBytes(entity.instanceId)
            )
        )
    }

    private suspend fun markBackupAvailable(uuid: String) {
        val entity = instanceRepository.getInstanceById(uuid) ?: return
        instanceRepository.updateInstance(
            entity.copy(isBackupAvailable = true, lastModified = java.util.Date())
        )
    }

    private suspend fun recordDiagnostic(
        type: DiagnosticType,
        instanceUuid: String,
        displayName: String,
        appId: String,
        result: String
    ) {
        EngineLog.i(TAG, "$type: $result ($instanceUuid)")
        runCatching {
            diagnosticDao.insertDiagnostic(
                DiagnosticEntity(
                    instanceId = instanceUuid,
                    instanceDisplayName = displayName,
                    appId = appId,
                    diagnosticType = type,
                    status = DiagnosticStatus.COMPLETED,
                    result = result,
                    completedAt = java.util.Date()
                )
            )
        }.onFailure { EngineLog.w(TAG, "diagnostic insert failed", it) }
    }

    private suspend fun recordCrash(
        type: CrashType,
        message: String,
        instanceUuid: String,
        displayName: String,
        appId: String
    ) {
        EngineLog.e(TAG, "$type: $message")
        runCatching {
            crashDao.insertCrashLog(
                CrashLogEntity(
                    instanceId = instanceUuid,
                    instanceDisplayName = displayName,
                    appId = appId,
                    crashType = type,
                    errorMessage = message.take(400),
                    isResolved = false
                )
            )
        }.onFailure { EngineLog.w(TAG, "crash insert failed", it) }
    }

    private fun dirSize(dir: java.io.File): Long =
        dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    private suspend fun defaultCloneName(base: String): String {
        val existing = instanceRepository.getAllInstancesOnce()
        var i = existing.size + 1
        while (existing.any { it.displayName == "$base #$i" }) i++
        return "$base #$i"
    }

    companion object {
        private const val TAG = "InstanceManager"
        const val OP_INSTALL = "install"
        const val OP_DUPLICATE = "duplicate"
        const val OP_UPGRADE = "upgrade"
    }
}
