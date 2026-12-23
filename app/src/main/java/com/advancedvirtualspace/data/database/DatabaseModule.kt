package com.advancedvirtualspace.data.database

import android.content.Context
import androidx.room.Room
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.DiagnosticDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    private const val DATABASE_NAME = "virtual_space_database"

    @Provides
    @Singleton
    fun provideVirtualSpaceDatabase(
        @ApplicationContext context: Context
    ): VirtualSpaceDatabase {
        return Room.databaseBuilder(
            context,
            VirtualSpaceDatabase::class.java,
            DATABASE_NAME
        )
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideInstanceDao(database: VirtualSpaceDatabase): InstanceDao {
        return database.instanceDao()
    }

    @Provides
    fun provideAppDao(database: VirtualSpaceDatabase): AppDao {
        return database.appDao()
    }

    @Provides
    fun provideBackupDao(database: VirtualSpaceDatabase): BackupDao {
        return database.backupDao()
    }

    @Provides
    fun provideCrashLogDao(database: VirtualSpaceDatabase): CrashLogDao {
        return database.crashLogDao()
    }

    @Provides
    fun provideDiagnosticDao(database: VirtualSpaceDatabase): DiagnosticDao {
        return database.diagnosticDao()
    }
}
