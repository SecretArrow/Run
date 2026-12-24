package com.advancedvirtualspace.di

import com.advancedvirtualspace.core.backup.BackupManager
import com.advancedvirtualspace.core.backup.BackupManagerImpl
import com.advancedvirtualspace.core.recovery.RecoveryEngine
import com.advancedvirtualspace.core.recovery.RecoveryEngineImpl
import com.advancedvirtualspace.core.storage.FileInstanceStorage
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.data.dao.AppDao
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.BackupRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import com.advancedvirtualspace.virtualization.root.RootShell
import com.advancedvirtualspace.virtualization.root.SuRootShell
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Interface → implementation bindings. Engines (ContainerEngine,
 * RootMultiUserEngine) and orchestrators (InstanceManager) are discovered
 * through their own @Inject constructors.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {

    @Binds
    @Singleton
    abstract fun bindInstanceStorage(impl: FileInstanceStorage): InstanceStorage

    @Binds
    @Singleton
    abstract fun bindBackupManager(impl: BackupManagerImpl): BackupManager

    @Binds
    @Singleton
    abstract fun bindRecoveryEngine(impl: RecoveryEngineImpl): RecoveryEngine

    @Binds
    @Singleton
    abstract fun bindRootShell(impl: SuRootShell): RootShell
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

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
