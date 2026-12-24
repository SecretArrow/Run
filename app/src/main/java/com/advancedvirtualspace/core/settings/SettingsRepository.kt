package com.advancedvirtualspace.core.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.advancedvirtualspace.virtualization.model.BackendIds
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "avs_settings")

/** Theme preference. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * User settings persisted via DataStore. All virtualization behaviour that
 * the user can configure lives here so that UI, engines and background
 * workers read the same source of truth.
 */
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private object Keys {
        val PREFERRED_BACKEND = stringPreferencesKey("preferred_backend")
        val AUTO_BACKEND = booleanPreferencesKey("auto_backend")
        val THEME = stringPreferencesKey("theme")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val AUTO_BACKUP_INTERVAL_HOURS = intPreferencesKey("auto_backup_interval_hours")
        val BACKUP_RETENTION_COUNT = intPreferencesKey("backup_retention_count")
        val PRE_OP_BACKUP = booleanPreferencesKey("pre_op_backup")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
    }

    private val defaults = Settings()

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            preferredBackend = p[Keys.PREFERRED_BACKEND] ?: defaults.preferredBackend,
            autoBackend = p[Keys.AUTO_BACKEND] ?: defaults.autoBackend,
            theme = runCatching { ThemeMode.valueOf(p[Keys.THEME] ?: "") }.getOrDefault(defaults.theme),
            autoBackupEnabled = p[Keys.AUTO_BACKUP_ENABLED] ?: defaults.autoBackupEnabled,
            autoBackupIntervalHours = p[Keys.AUTO_BACKUP_INTERVAL_HOURS] ?: defaults.autoBackupIntervalHours,
            backupRetentionCount = p[Keys.BACKUP_RETENTION_COUNT] ?: defaults.backupRetentionCount,
            preOperationBackup = p[Keys.PRE_OP_BACKUP] ?: defaults.preOperationBackup,
            notificationsEnabled = p[Keys.NOTIFICATIONS_ENABLED] ?: defaults.notificationsEnabled
        )
    }

    suspend fun current(): Settings = settings.first()

    suspend fun setPreferredBackend(backendId: String) =
        context.dataStore.edit { it[Keys.PREFERRED_BACKEND] = backendId }

    suspend fun setAutoBackend(auto: Boolean) =
        context.dataStore.edit { it[Keys.AUTO_BACKEND] = auto }

    suspend fun setTheme(mode: ThemeMode) =
        context.dataStore.edit { it[Keys.THEME] = mode.name }

    suspend fun setAutoBackupEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.AUTO_BACKUP_ENABLED] = enabled }

    suspend fun setAutoBackupIntervalHours(hours: Int) =
        context.dataStore.edit { it[Keys.AUTO_BACKUP_INTERVAL_HOURS] = hours.coerceIn(1, 168) }

    suspend fun setBackupRetentionCount(count: Int) =
        context.dataStore.edit { it[Keys.BACKUP_RETENTION_COUNT] = count.coerceIn(1, 50) }

    suspend fun setPreOperationBackup(enabled: Boolean) =
        context.dataStore.edit { it[Keys.PRE_OP_BACKUP] = enabled }

    suspend fun setNotificationsEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
}

/** Immutable snapshot of user settings. */
data class Settings(
    val preferredBackend: String = BackendIds.CONTAINER,
    val autoBackend: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val autoBackupEnabled: Boolean = false,
    val autoBackupIntervalHours: Int = 24,
    val backupRetentionCount: Int = 5,
    val preOperationBackup: Boolean = true,
    val notificationsEnabled: Boolean = true
)
