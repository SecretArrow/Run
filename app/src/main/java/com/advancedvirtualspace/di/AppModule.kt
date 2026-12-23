package com.advancedvirtualspace.di

import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.DiagnosticDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.BackupRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import com.advancedvirtualspace.virtualization.impl.BaseVirtualizationEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideVirtualizationEngine(): VirtualizationEngine = BaseVirtualizationEngine()

    @Provides
    @Singleton
    fun provideInstanceRepository(
        instanceDao: InstanceDao,
        appDao: AppDao,
        backupDao: BackupDao
    ): InstanceRepository = InstanceRepository(instanceDao, appDao, backupDao)

    @Provides
    @Singleton
    fun provideAppRepository(appDao: AppDao): AppRepository = AppRepository(appDao)

    @Provides
    @Singleton
    fun provideBackupRepository(backupDao: BackupDao): BackupRepository = BackupRepository(backupDao)
}
