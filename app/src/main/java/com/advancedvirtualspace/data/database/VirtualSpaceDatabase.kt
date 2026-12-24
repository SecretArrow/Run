package com.advancedvirtualspace.data.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.DiagnosticDao
import com.advancedvirtualspace.data.dao.RecoveryDao
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.RecoveryRecordEntity

@Database(
    entities = [
        InstanceEntity::class,
        AppEntity::class,
        BackupEntity::class,
        CrashLogEntity::class,
        DiagnosticEntity::class,
        RecoveryRecordEntity::class
    ],
    version = 2,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class VirtualSpaceDatabase : RoomDatabase() {
    abstract fun instanceDao(): InstanceDao
    abstract fun appDao(): AppDao
    abstract fun backupDao(): BackupDao
    abstract fun crashLogDao(): CrashLogDao
    abstract fun diagnosticDao(): DiagnosticDao
    abstract fun recoveryDao(): RecoveryDao

    companion object {
        const val DATABASE_NAME = "virtual_space_database"

        /**
         * v1 → v2: adds engine bookkeeping columns (all with safe defaults so
         * existing rows survive) and the recovery_records table. Data is
         * never destroyed by this migration.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN apkPaths TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE apps ADD COLUMN abis TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE apps ADD COLUMN hasSplits INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN launcherActivities TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE apps ADD COLUMN requestedPermissions TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE apps ADD COLUMN extractNativeLibs INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE apps ADD COLUMN isDebuggable INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN sizeBytes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN processCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE apps ADD COLUMN applicationName TEXT")

                db.execSQL("ALTER TABLE instances ADD COLUMN backendId TEXT NOT NULL DEFAULT 'container'")
                db.execSQL("ALTER TABLE instances ADD COLUMN healthState TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE instances ADD COLUMN lastError TEXT")
                db.execSQL("ALTER TABLE instances ADD COLUMN appVersionCode INTEGER")
                db.execSQL("ALTER TABLE instances ADD COLUMN appVersionName TEXT")

                db.execSQL("ALTER TABLE backups ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE backups ADD COLUMN verified INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE backups ADD COLUMN kind TEXT NOT NULL DEFAULT 'MANUAL'")
                db.execSQL("ALTER TABLE backups ADD COLUMN entryCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE backups ADD COLUMN appVersionName TEXT")
                db.execSQL("ALTER TABLE backups ADD COLUMN appVersionCode INTEGER")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recovery_records` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`instanceUuid` TEXT NOT NULL, " +
                        "`instanceDisplayName` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`triggerReason` TEXT NOT NULL, " +
                        "`action` TEXT NOT NULL, " +
                        "`outcome` TEXT NOT NULL, " +
                        "`dataPreserved` INTEGER NOT NULL, " +
                        "`detail` TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recovery_instance_uuid` " +
                        "ON `recovery_records` (`instanceUuid`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recovery_created_at` " +
                        "ON `recovery_records` (`createdAt`)"
                )
            }
        }

        val ALL_MIGRATIONS = arrayOf<Migration>(MIGRATION_1_2)
    }
}
