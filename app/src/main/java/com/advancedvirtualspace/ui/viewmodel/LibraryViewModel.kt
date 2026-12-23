package com.advancedvirtualspace.ui.viewmodel

import android.content.Context
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appRepository: AppRepository,
    private val instanceRepository: InstanceRepository
) : ViewModel() {

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _apps = MutableStateFlow<List<AppEntity>>(emptyList())
    val apps: StateFlow<List<AppEntity>> = _apps

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting

    init {
        loadApps()
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun loadApps() {
        viewModelScope.launch {
            try {
                _isLoading.value = true
                _error.value = null

                appRepository.getAllApps().collectLatest { appList ->
                    _apps.value = appList
                    _isLoading.value = false
                }
            } catch (e: Exception) {
                _error.value = e.message
                _isLoading.value = false
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun importApk(uri: Uri) {
        viewModelScope.launch {
            try {
                _isImporting.value = true
                _error.value = null

                val packageInfo = withContext(Dispatchers.IO) {
                    copyApkToInternalStorage(uri)
                }

                val appEntity = buildAppEntity(packageInfo)
                appRepository.saveApp(appEntity)

                _isImporting.value = false
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to import APK"
                _isImporting.value = false
            }
        }
    }

    private suspend fun copyApkToInternalStorage(uri: Uri): PackageInfo =
        withContext(Dispatchers.IO) {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open the selected file")

            val destDir = File(context.filesDir, "imported_apks")
            destDir.mkdirs()

            val displayName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.apk"
            val destFile = File(destDir, sanitizeFileName(displayName))

            destFile.outputStream().use { output ->
                input.use { it.copyTo(output) }
            }

            val packageInfo = context.packageManager.getPackageArchiveInfo(
                destFile.absolutePath,
                0
            ) ?: throw IllegalStateException("The selected file is not a valid APK")

            packageInfo
        }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun buildAppEntity(packageInfo: PackageInfo): AppEntity {
        val pm = context.packageManager
        val label = packageInfo.applicationInfo?.let { appInfo ->
            appInfo.sourceDir = packageInfo.applicationInfo?.sourceDir
            appInfo.publicSourceDir = packageInfo.applicationInfo?.publicSourceDir
            appInfo.loadLabel(pm)?.toString()
        } ?: packageInfo.packageName

        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }

        return AppEntity(
            packageName = packageInfo.packageName,
            appName = label,
            versionName = packageInfo.versionName,
            versionCode = versionCode,
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        )
    }
}
