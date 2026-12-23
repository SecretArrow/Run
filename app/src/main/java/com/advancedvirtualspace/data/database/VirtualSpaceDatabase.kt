package com.advancedvirtualspace.data.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.DiagnosticDao
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.DiagnosticEntity

@Database(
    entities = [
        InstanceEntity::class,
        AppEntity::class,
        BackupEntity::class,
        CrashLogEntity::class,
        DiagnosticEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class VirtualSpaceDatabase : RoomDatabase() {
    abstract fun instanceDao(): InstanceDao
    abstract fun appDao(): AppDao
    abstract fun backupDao(): BackupDao
    abstract fun crashLogDao(): CrashLogDao
    abstract fun diagnosticDao(): DiagnosticDao
}
