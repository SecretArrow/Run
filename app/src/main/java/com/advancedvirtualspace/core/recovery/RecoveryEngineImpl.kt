package com.advancedvirtualspace.core.recovery

import android.content.Context
import com.advancedvirtualspace.core.backup.BackupManager
import com.advancedvirtualspace.core.storage.InstanceMeta
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.storage.JournalRecord
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.PathGuard
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.RecoveryDao
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.entity.RecoveryRecordEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real [RecoveryEngine] implementation.
 *
 * Core principle: NEVER DELETE VALID DATA. Interrupted operations are decided
 * from their journals — operations that create a fresh tree (install /
 * duplicate) whose result clearly never materialised are rolled back by
 * MOVING the partial tree aside into `staging/orphan-<uuid>` (never deleted);
 * operations on an existing tree (upgrade) keep the tree and, when the APK is
 * gone, restore the newest VERIFIED backup. Any tree that looks valid is left
 * exactly where it is.
 *
 * The startup pass never throws: every step is guarded, failures become
 * problems in the [RecoverySummary]. Every action (including non-actions such
 * as degraded marks) is recorded as a [RecoveryRecordEntity] with the trigger
 * reason. Because the engine itself cannot distinguish a boot-triggered pass
 * from an ordinary app start, `runStartupRecovery` always records with the
 * "app_start" trigger; the "boot" reason from the contract stays reserved for
 * callers that can pass that context.
 *
 * Summary counting semantics: `checked` counts distinct instance UUIDs seen
 * (live trees, DB rows, journal owners); `repaired` counts instances whose
 * state was actively fixed (journal roll forward/back, DB state reset);
 * `restoredFromBackup` counts backup restores; `untouched` is the remainder.
 * Orphan-directory moves are recorded and surfaced as problems, not counted
 * as instance repairs.
 */
@Singleton
class RecoveryEngineImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: InstanceStorage,
    private val instanceDao: InstanceDao,
    private val recoveryDao: RecoveryDao,
    private val backupDao: BackupDao,
    private val backupManager: BackupManager
) : RecoveryEngine {

    // ------------------------------------------------------------------
    // Startup recovery
    // ------------------------------------------------------------------

    override suspend fun runStartupRecovery(): RecoverySummary = withContext(Dispatchers.IO) {
        val problems = mutableListOf<String>()
        var repaired = 0
        var restored = 0
        val checked = mutableSetOf<String>()

        val scan = runCatching { storage.scanStorage() }.getOrElse { t ->
            EngineLog.e(TAG, "scanStorage failed", t)
            problems.add("storage scan failed: ${t.message ?: t.javaClass.simpleName}")
            null
        }

        if (scan != null) {
            checked += scan.liveUuids

            // 1. Torn journals (operations interrupted mid-flight).
            for ((uuid, journals) in scan.tornJournals.groupBy { it.uuid }) {
                checked += uuid
                val outcome = runCatching { resolveTornJournals(uuid, journals, TRIGGER_APP_START) }
                    .getOrElse { t ->
                        EngineLog.e(TAG, "torn journal handling failed for $uuid", t)
                        problems.add(
                            "recovery of torn journals failed for $uuid: " +
                                (t.message ?: t.javaClass.simpleName)
                        )
                        null
                    }
                if (outcome != null) {
                    val (action, problem) = outcome
                    if (problem != null) problems.add(problem)
                    when (action) {
                        RecoveryAction.ROLLED_BACK, RecoveryAction.ROLLED_FORWARD -> repaired++
                        RecoveryAction.RESTORED_FROM_BACKUP -> restored++
                        else -> Unit
                    }
                }
            }

            // 2. DB resync: the process died — transient states are lies.
            val rows = runCatching { instanceDao.getAllInstancesOnce() }.getOrElse { t ->
                EngineLog.e(TAG, "instance query failed", t)
                emptyList()
            }
            for (row in rows) {
                checked += row.instanceId
                if (row.state in TRANSIENT_STATES) {
                    runCatching {
                        instanceDao.updateInstance(
                            row.copy(state = InstanceState.STOPPED, lastModified = Date())
                        )
                    }.onSuccess {
                        record(
                            uuid = row.instanceId,
                            displayName = row.displayName,
                            trigger = TRIGGER_APP_START,
                            action = RecoveryAction.NONE,
                            outcome = OUTCOME_OK,
                            dataPreserved = true,
                            detail = "state reset after shutdown (${row.state.name} -> STOPPED); data untouched"
                        )
                        repaired++
                    }.onFailure {
                        EngineLog.e(TAG, "state reset failed for ${row.instanceId}", it)
                    }
                }
            }

            // 3. Orphan directories (no meta.json): move aside, never delete.
            for (name in scan.orphanDirs) {
                val src = File(storage.instancesRoot, name)
                if (!src.isDirectory) continue
                val moved = runCatching { moveAside(src, "orphan-$name") }.getOrNull()
                if (moved == null) {
                    problems.add("orphan directory could not be moved aside: $name")
                    continue
                }
                record(
                    uuid = name,
                    displayName = "",
                    trigger = TRIGGER_APP_START,
                    action = RecoveryAction.ROLLED_BACK,
                    outcome = OUTCOME_OK,
                    dataPreserved = true,
                    detail = "orphan directory moved aside (${moved.name}), never deleted"
                )
                problems.add("orphan directory moved aside: $name")
            }

            // 4. Trashed instances that lost their meta (and stale staging
            //    entries): surface the scan problems, leave the data alone.
            for (problem in scan.problems) {
                if (problem !in problems) problems.add(problem)
            }
        }

        val checkedCount = checked.size
        RecoverySummary(
            checked = checkedCount,
            repaired = repaired,
            restoredFromBackup = restored,
            untouched = (checkedCount - repaired - restored).coerceAtLeast(0),
            problems = problems
        )
    }

    // ------------------------------------------------------------------
    // Manual repair
    // ------------------------------------------------------------------

    override suspend fun recoverInstance(uuid: String): RecoveryResult = withContext(Dispatchers.IO) {
        val guard = runCatching { PathGuard.requireSafeUuid(uuid) }
        if (guard.isFailure) {
            val detail = "illegal instance id: $uuid"
            record(uuid, "", TRIGGER_MANUAL, RecoveryAction.FAILED, OUTCOME_FAILED, true, detail)
            return@withContext RecoveryResult(uuid, RecoveryAction.FAILED, detail, true, listOf(detail))
        }

        val problems = mutableListOf<String>()
        val details = mutableListOf<String>()
        var action = RecoveryAction.NONE

        val integrity = try {
            storage.verifyIntegrity(uuid)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "verifyIntegrity failed for $uuid", t)
            val detail = "integrity check failed: ${t.message ?: t.javaClass.simpleName}"
            record(uuid, "", TRIGGER_MANUAL, RecoveryAction.FAILED, OUTCOME_FAILED, true, detail)
            return@withContext RecoveryResult(uuid, RecoveryAction.FAILED, detail, true, listOf(detail))
        }
        val meta = try {
            storage.readInstanceMeta(uuid)
        } catch (t: Throwable) {
            EngineLog.w(TAG, "meta read failed for $uuid", t)
            null
        }
        val row = try {
            instanceDao.getInstanceById(uuid)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "db read failed for $uuid", t)
            null
        }

        // A. Identity reconciliation (meta vs DB row).
        when {
            meta != null && row == null -> {
                try {
                    instanceDao.insertInstance(entityFromMeta(uuid, meta, meta.displayName))
                    details += "rebuilt instance row from meta.json"
                    record(
                        uuid, meta.displayName, TRIGGER_MANUAL,
                        RecoveryAction.ROLLED_FORWARD, OUTCOME_OK, true,
                        "DB row rebuilt from meta.json"
                    )
                    action = mergeAction(action, RecoveryAction.ROLLED_FORWARD)
                } catch (t: Throwable) {
                    EngineLog.e(TAG, "row rebuild failed for $uuid", t)
                    val reason = t.message ?: t.javaClass.simpleName
                    problems += "row rebuild failed: $reason"
                    record(
                        uuid, meta.displayName, TRIGGER_MANUAL,
                        RecoveryAction.FAILED, OUTCOME_FAILED, true,
                        "DB row rebuild failed: $reason"
                    )
                    action = mergeAction(action, RecoveryAction.FAILED)
                }
            }
            meta == null && row != null -> {
                // The tree lost its identity — never delete it.
                markDegraded(row, "meta.json missing", HEALTH_ERROR)
                problems += "meta.json missing"
                details += "meta.json missing; tree kept untouched"
                record(
                    uuid, row.displayName, TRIGGER_MANUAL,
                    RecoveryAction.MARKED_DEGRADED, OUTCOME_PARTIAL, true,
                    "meta.json missing; tree kept untouched"
                )
                action = mergeAction(action, RecoveryAction.MARKED_DEGRADED)
            }
            meta == null && row == null -> {
                val detail = if (storage.instanceDir(uuid).isDirectory) {
                    "no meta.json and no DB row; tree left untouched — nothing to recover from"
                } else {
                    "instance directory missing"
                }
                problems += detail
                record(uuid, "", TRIGGER_MANUAL, RecoveryAction.FAILED, OUTCOME_FAILED, true, detail)
                return@withContext RecoveryResult(uuid, RecoveryAction.FAILED, detail, true, problems)
            }
            else -> Unit // identity consistent — continue with the repairs
        }

        // B. Torn journals, decided exactly like the startup pass.
        val torn = try {
            storage.readJournals(uuid).filter { !it.committed && !it.aborted }
        } catch (t: Throwable) {
            EngineLog.e(TAG, "journal read failed for $uuid", t)
            emptyList()
        }
        if (torn.isNotEmpty()) {
            val (journalAction, journalProblem) = try {
                resolveTornJournals(uuid, torn, TRIGGER_MANUAL)
            } catch (t: Throwable) {
                EngineLog.e(TAG, "torn journal handling failed for $uuid", t)
                RecoveryAction.MARKED_DEGRADED to
                    "recovery of torn journals failed: ${t.message ?: t.javaClass.simpleName}"
            }
            if (journalProblem != null) problems += journalProblem
            if (journalAction != RecoveryAction.NONE) {
                action = mergeAction(action, journalAction)
                details += "journals resolved (${journalAction.name.lowercase()})"
            }
        }

        // C. Broken APK: restore the newest verified backup over the broken
        //    tree (restore-over-original moves the current data aside first).
        val integrityNow = try {
            storage.verifyIntegrity(uuid)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "re-verify failed for $uuid", t)
            null
        }
        val apkBroken = integrityNow?.problems?.any { p ->
            p.contains("base.apk") || p.contains("APK files") || p == "instance directory missing"
        } ?: false
        if (apkBroken) {
            val backup = newestVerifiedBackup(uuid)
            if (backup != null) {
                val restore = try {
                    backupManager.restoreBackup(backup.id)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                if (restore.isSuccess) {
                    details += "restored from backup #${backup.id}"
                    record(
                        uuid, row?.displayName ?: meta?.displayName ?: "", TRIGGER_MANUAL,
                        RecoveryAction.RESTORED_FROM_BACKUP, OUTCOME_OK, true,
                        "base.apk missing; restored from backup #${backup.id}"
                    )
                    action = mergeAction(action, RecoveryAction.RESTORED_FROM_BACKUP)
                } else {
                    val reason = restore.exceptionOrNull()?.message ?: "unknown error"
                    problems += "restore failed: $reason"
                    val currentRow = try {
                        instanceDao.getInstanceById(uuid)
                    } catch (t: Throwable) {
                        EngineLog.e(TAG, "db read failed for $uuid", t)
                        null
                    }
                    markDegraded(currentRow, "base.apk missing; restore failed", HEALTH_ERROR)
                    record(
                        uuid, row?.displayName ?: meta?.displayName ?: "", TRIGGER_MANUAL,
                        RecoveryAction.MARKED_DEGRADED, OUTCOME_FAILED, true,
                        "restore from backup #${backup.id} failed: $reason"
                    )
                    action = mergeAction(action, RecoveryAction.MARKED_DEGRADED)
                }
            } else {
                problems += "base.apk missing and no verified backup"
                record(
                    uuid, row?.displayName ?: meta?.displayName ?: "", TRIGGER_MANUAL,
                    RecoveryAction.MARKED_DEGRADED, OUTCOME_PARTIAL, true,
                    "base.apk missing; no verified backup available"
                )
                action = mergeAction(action, RecoveryAction.MARKED_DEGRADED)
            }
        }

        // D. Final state after all repairs.
        val finalProblems = try {
            storage.verifyIntegrity(uuid).problems
        } catch (t: Throwable) {
            EngineLog.e(TAG, "final verify failed for $uuid", t)
            listOf("final integrity check failed")
        }
        val detail = (if (details.isEmpty()) "no repairs needed" else details.joinToString("; "))
            .take(400)
        RecoveryResult(uuid, action, detail, dataPreserved = true, problems = (problems + finalProblems).distinct())
    }

    // ------------------------------------------------------------------
    // Integrity scan (read-only)
    // ------------------------------------------------------------------

    override suspend fun scanIntegrity(uuid: String): RecoveryResult = withContext(Dispatchers.IO) {
        val problems = mutableListOf<String>()
        try {
            problems += storage.verifyIntegrity(uuid).problems
        } catch (t: Throwable) {
            EngineLog.e(TAG, "verifyIntegrity failed for $uuid", t)
            problems += "integrity check failed: ${t.message ?: t.javaClass.simpleName}"
        }
        val row = try {
            instanceDao.getInstanceById(uuid)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "db read failed for $uuid", t)
            null
        }
        if (row == null) problems += "no InstanceEntity row in database"
        val detail = if (problems.isEmpty()) {
            "scan only; instance healthy"
        } else {
            "scan only; no changes applied"
        }
        record(
            uuid, row?.displayName ?: "", TRIGGER_SCAN,
            RecoveryAction.NONE,
            if (problems.isEmpty()) OUTCOME_OK else OUTCOME_PARTIAL,
            true, detail
        )
        RecoveryResult(uuid, RecoveryAction.NONE, detail, dataPreserved = true, problems = problems)
    }

    override suspend fun isInterrupted(uuid: String): Boolean = try {
        storage.readJournals(uuid).any { !it.committed && !it.aborted }
    } catch (t: Throwable) {
        EngineLog.e(TAG, "isInterrupted failed for $uuid", t)
        false
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Decides every torn journal of one instance. Creating operations
     * (install/duplicate): a DB row means the data is registered and valid
     * (roll forward); no row and no base.apk means the operation never
     * finished (partial tree MOVED aside, never deleted); a complete tree
     * without a row is surfaced for manual repair. Existing-tree operations
     * (upgrade and anything else): the tree is always kept — a missing
     * base.apk triggers a restore from the newest verified backup when one
     * exists, otherwise the instance is marked degraded.
     *
     * Returns the aggregate action plus an optional problem line.
     */
    private suspend fun resolveTornJournals(
        uuid: String,
        journals: List<JournalRecord>,
        trigger: String
    ): Pair<RecoveryAction, String?> {
        var aggregate = RecoveryAction.NONE
        var problem: String? = null
        var allRolledForward = true

        for (journal in journals) {
            // A failed read must NOT be interpreted as a missing row —
            // that would misclassify valid data. Let it propagate to the
            // outer handler which records a problem and touches nothing.
            val row = instanceDao.getInstanceById(uuid)
            val displayName = row?.displayName ?: ""
            val hasBaseApk = File(storage.apkDir(uuid), "base.apk").isFile
            val allStepsDone = journal.completedSteps.containsAll(journal.steps)
            val creatingNewTree =
                journal.operation == OP_INSTALL || journal.operation == OP_DUPLICATE

            val action: RecoveryAction = if (creatingNewTree) {
                if (row != null) {
                    record(
                        uuid, displayName, trigger,
                        RecoveryAction.ROLLED_FORWARD, OUTCOME_OK, true,
                        "torn '${journal.operation}' journal; data is registered and valid; journals cleaned"
                    )
                    RecoveryAction.ROLLED_FORWARD
                } else if (!hasBaseApk) {
                    val dir = storage.instanceDir(uuid)
                    var asideName: String? = null
                    var moveFailed: Throwable? = null
                    if (dir.exists()) {
                        try {
                            asideName = moveAside(dir, "orphan-$uuid").name
                        } catch (t: Throwable) {
                            EngineLog.e(TAG, "cannot move partial tree aside for $uuid", t)
                            moveFailed = t
                        }
                    }
                    if (moveFailed != null) {
                        if (problem == null) {
                            problem = "partial tree of $uuid could not be moved aside: " +
                                (moveFailed.message ?: moveFailed.javaClass.simpleName)
                        }
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.MARKED_DEGRADED, OUTCOME_FAILED, true,
                            "interrupted '${journal.operation}' never finished; " +
                                "partial tree could not be moved aside"
                        )
                        RecoveryAction.MARKED_DEGRADED
                    } else {
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.ROLLED_BACK, OUTCOME_OK, true,
                            "interrupted '${journal.operation}' never finished; partial tree " +
                                (asideName?.let { "moved aside ($it), never deleted" } ?: "already absent")
                        )
                        RecoveryAction.ROLLED_BACK
                    }
                } else {
                    // Complete tree (meta.json + base.apk) with a lost DB row:
                    // rebuild the row from meta.json — valid data is never
                    // sidelined or deleted over bookkeeping loss.
                    if (rebuildRowFromMeta(uuid)) {
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.ROLLED_FORWARD, OUTCOME_OK, true,
                            "torn '${journal.operation}' journal; tree complete; " +
                                "DB row rebuilt from meta.json"
                        )
                        RecoveryAction.ROLLED_FORWARD
                    } else {
                        if (problem == null) {
                            problem = "interrupted '${journal.operation}' left a complete tree without a DB row or readable meta: $uuid"
                        }
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.MARKED_DEGRADED, OUTCOME_PARTIAL, true,
                            "torn '${journal.operation}' journal; tree complete but unregistered and meta unreadable; " +
                                "manual repair recommended"
                        )
                        RecoveryAction.MARKED_DEGRADED
                    }
                }
            } else {
                if (hasBaseApk) {
                    if (allStepsDone) {
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.ROLLED_FORWARD, OUTCOME_OK, true,
                            "torn '${journal.operation}' journal; every step had completed; journals cleaned"
                        )
                        RecoveryAction.ROLLED_FORWARD
                    } else {
                        markDegraded(row, "interrupted ${journal.operation}", HEALTH_WARN)
                        if (problem == null) {
                            problem = "interrupted '${journal.operation}' left a usable but journaled tree: $uuid"
                        }
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.MARKED_DEGRADED, OUTCOME_PARTIAL, true,
                            "torn '${journal.operation}' journal; tree kept (base.apk present); " +
                                "manual repair recommended"
                        )
                        RecoveryAction.MARKED_DEGRADED
                    }
                } else {
                    val backup = newestVerifiedBackup(uuid)
                    if (backup != null) {
                        val restore = try {
                            backupManager.restoreBackup(backup.id)
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        if (restore.isSuccess) {
                            record(
                                uuid, displayName, trigger,
                                RecoveryAction.RESTORED_FROM_BACKUP, OUTCOME_OK, true,
                                "base.apk missing after interrupted '${journal.operation}'; " +
                                    "restored from backup #${backup.id}"
                            )
                            RecoveryAction.RESTORED_FROM_BACKUP
                        } else {
                            val reason = restore.exceptionOrNull()?.message ?: "unknown error"
                            markDegraded(row, "base.apk missing; restore failed", HEALTH_ERROR)
                            if (problem == null) {
                                problem = "restore from backup #${backup.id} failed after " +
                                    "interrupted '${journal.operation}': $reason"
                            }
                            record(
                                uuid, displayName, trigger,
                                RecoveryAction.MARKED_DEGRADED, OUTCOME_FAILED, true,
                                "restore from backup #${backup.id} failed: $reason"
                            )
                            RecoveryAction.MARKED_DEGRADED
                        }
                    } else {
                        markDegraded(row, "base.apk missing after interrupted ${journal.operation}", HEALTH_ERROR)
                        if (problem == null) {
                            problem = "base.apk missing after interrupted '${journal.operation}' " +
                                "and no verified backup: $uuid"
                        }
                        record(
                            uuid, displayName, trigger,
                            RecoveryAction.MARKED_DEGRADED, OUTCOME_PARTIAL, true,
                            "base.apk missing; no verified backup available"
                        )
                        RecoveryAction.MARKED_DEGRADED
                    }
                }
            }

            if (action != RecoveryAction.ROLLED_FORWARD) allRolledForward = false
            aggregate = mergeAction(aggregate, action)
        }

        // Journals are only cleaned when every torn operation of this
        // instance was resolved as fully reflected; otherwise they stay on
        // disk so later passes keep seeing the interruption.
        if (journals.isNotEmpty() && allRolledForward) {
            runCatching { storage.cleanupJournals(uuid) }
                .onFailure { EngineLog.e(TAG, "cleanupJournals failed for $uuid", it) }
        }
        return aggregate to problem
    }

    /**
     * Builds an [InstanceEntity] from meta, mirroring how
     * InstanceManager.restoreTrashedInstance registers a recovered tree.
     */
    private fun entityFromMeta(uuid: String, meta: InstanceMeta, displayName: String): InstanceEntity =
        InstanceEntity(
            instanceId = uuid,
            appId = meta.packageName,
            appName = meta.packageName,
            displayName = displayName,
            state = InstanceState.IDLE,
            storageUsed = storage.usedBytes(uuid),
            createdAt = Date(meta.createdAtMs),
            lastModified = Date(),
            backendId = meta.backendId,
            healthState = "OK",
            appVersionCode = meta.versionCode,
            appVersionName = meta.versionName
        )

    /** Sets the health marker on the DB row; missing rows are a no-op. */
    private suspend fun markDegraded(row: InstanceEntity?, reason: String, health: String) {
        if (row == null) return
        runCatching {
            instanceDao.updateInstance(
                row.copy(healthState = health, lastError = reason, lastModified = Date())
            )
        }.onFailure {
            EngineLog.e(TAG, "markDegraded failed for ${row.instanceId}", it)
        }
    }

    /** Newest verified backup whose archive still exists on disk. */
    private suspend fun newestVerifiedBackup(uuid: String): BackupEntity? = try {
        backupDao.getBackupsByInstanceId(uuid).first()
            .filter { it.verified && !it.backupPath.isNullOrBlank() && File(it.backupPath).isFile }
            .maxByOrNull { it.createdAt }
    } catch (t: Throwable) {
        EngineLog.e(TAG, "backup query failed for $uuid", t)
        null
    }

    /**
     * Rebuilds a lost DB row for [uuid] from its meta.json (the same
     * construction InstanceManager uses when restoring from trash).
     * Returns false when meta is missing/unreadable or the insert fails —
     * the caller then degrades honestly instead.
     */
    private suspend fun rebuildRowFromMeta(uuid: String): Boolean {
        val meta = runCatching { storage.readInstanceMeta(uuid) }.getOrNull()
            ?: return false
        return try {
            instanceDao.insertInstance(
                InstanceEntity(
                    instanceId = uuid,
                    appId = meta.packageName,
                    appName = meta.packageName,
                    displayName = meta.displayName,
                    state = InstanceState.IDLE,
                    storageUsed = storage.usedBytes(uuid),
                    createdAt = Date(meta.createdAtMs),
                    lastModified = Date(),
                    backendId = meta.backendId,
                    healthState = "OK",
                    appVersionCode = meta.versionCode,
                    appVersionName = meta.versionName
                )
            )
            EngineLog.i(TAG, "rebuilt DB row for $uuid from meta.json")
            true
        } catch (t: Throwable) {
            EngineLog.e(TAG, "row rebuild failed for $uuid", t)
            false
        }
    }

    /**
     * Moves [src] under stagingRoot as [baseName] (de-duplicated). Moving is
     * the only way recovery "removes" anything — data is never deleted.
     */
    private fun moveAside(src: File, baseName: String): File {
        storage.stagingRoot.mkdirs()
        var target = File(storage.stagingRoot, baseName)
        var suffix = 1
        while (target.exists()) {
            target = File(storage.stagingRoot, "$baseName-$suffix")
            suffix++
        }
        if (!src.renameTo(target)) {
            throw IOException("cannot move ${src.absolutePath} aside")
        }
        return target
    }

    private fun mergeAction(current: RecoveryAction, next: RecoveryAction): RecoveryAction =
        when {
            next == RecoveryAction.NONE -> current
            current == RecoveryAction.NONE -> next
            else -> if (ACTION_RANK.getValue(next) > ACTION_RANK.getValue(current)) next else current
        }

    private suspend fun record(
        uuid: String,
        displayName: String,
        trigger: String,
        action: RecoveryAction,
        outcome: String,
        dataPreserved: Boolean,
        detail: String
    ) {
        runCatching {
            recoveryDao.insert(
                RecoveryRecordEntity(
                    instanceUuid = uuid,
                    instanceDisplayName = displayName,
                    triggerReason = trigger,
                    action = action.name,
                    outcome = outcome,
                    dataPreserved = dataPreserved,
                    detail = detail.take(400)
                )
            )
        }.onFailure { EngineLog.e(TAG, "recovery record insert failed", it) }
    }

    companion object {
        private const val TAG = "Recovery"
        private const val TRIGGER_APP_START = "app_start"
        private const val TRIGGER_MANUAL = "manual"
        private const val TRIGGER_SCAN = "scan"
        private const val OUTCOME_OK = "OK"
        private const val OUTCOME_PARTIAL = "PARTIAL"
        private const val OUTCOME_FAILED = "FAILED"
        private const val HEALTH_WARN = "WARN"
        private const val HEALTH_ERROR = "ERROR"

        /** Operation names used by InstanceManager's journals. */
        private const val OP_INSTALL = "install"
        private const val OP_DUPLICATE = "duplicate"

        /** States that die with the process and are meaningless after restart. */
        private val TRANSIENT_STATES = setOf(
            InstanceState.RUNNING,
            InstanceState.INSTALLING,
            InstanceState.BACKING_UP,
            InstanceState.RESTORING
        )

        /** Severity of the aggregate action (highest wins). */
        private val ACTION_RANK = mapOf(
            RecoveryAction.NONE to 0,
            RecoveryAction.ROLLED_FORWARD to 1,
            RecoveryAction.ROLLED_BACK to 2,
            RecoveryAction.MARKED_DEGRADED to 3,
            RecoveryAction.RESTORED_FROM_BACKUP to 4,
            RecoveryAction.FAILED to 5
        )
    }
}
