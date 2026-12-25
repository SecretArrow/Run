package com.advancedvirtualspace.virtualization.container

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import com.advancedvirtualspace.virtualization.container.hooks.EngineLaunchController
import com.advancedvirtualspace.virtualization.container.hooks.HiddenApiBypass
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.CompatReport
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.virtualization.model.InstallProgress
import com.advancedvirtualspace.virtualization.model.InstanceSpec
import com.advancedvirtualspace.virtualization.model.LaunchOptions
import com.advancedvirtualspace.virtualization.model.LaunchOutcome
import com.advancedvirtualspace.virtualization.model.ParsedApk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Non-root backend: in-process application containerization.
 *
 * Each instance gets its own APK copy, own data directory, odex dir and
 * native lib dir inside the instance storage tree. Launches route through
 * the stub activity pipeline of [EngineLaunchController].
 *
 * Honest limitations (also encoded in [capabilities]):
 *  - activities: supported;
 *  - services / content providers / receivers: not supported (no binder hooks for them yet);
 *  - one live instance per package at a time (the framework package cache is
 *    keyed by package name);
 *  - Android Keystore is shared with the host uid (reported unsupported);
 *  - directory-scoped separation inside one process — NOT kernel-level
 *    sandboxing; this is surfaced everywhere it matters.
 */
@Singleton
class ContainerEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: InstanceStorage,
    private val controller: EngineLaunchController,
    private val inspector: ApkInspector,
    private val installer: InstanceInstaller,
    private val compat: CompatAnalyzer
) : VirtualizationEngine {

    override val backendId: String = BackendIds.CONTAINER
    override val displayName: String = "Container (non-root)"

    override suspend fun isAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        // Hidden API exemptions must be grantable for the launch pipeline.
        return HiddenApiBypass.exemptAll()
    }

    override suspend fun capabilities(): EngineCapabilities {
        val hiddenOk = HiddenApiBypass.exemptAll()
        val sdk = Build.VERSION.SDK_INT
        val available = hiddenOk && sdk in MIN_SDK..MAX_SDK
        return EngineCapabilities(
            backendId = backendId,
            displayName = displayName,
            available = available,
            availabilityNote = when {
                hiddenOk -> "Ready on Android $sdk"
                else -> "Hidden API exemptions are rejected on this framework build" +
                    " (${HiddenApiBypass.lastError?.let { e -> e.javaClass.simpleName + ": " + e.message } ?: "no error captured"})"
            },
            requiresRoot = false,
            supportsActivities = available,
            supportsServices = false,
            supportsContentProviders = false,
            supportsBroadcastReceivers = false,
            supportsMultiProcess = false,
            supportsNotifications = false,
            isolationLevel = "Directory-scoped, in-process (no kernel sandbox)",
            minSupportedSdk = MIN_SDK,
            maxTestedSdk = MAX_SDK,
            notes = listOf(
                "Runs the app inside this app's own process.",
                "Apps that require their own services, providers or multiple processes are reported unsupported.",
                "Clones share the Android Keystore namespace of this uid — security-sensitive apps are flagged.",
                "One clone of a package can be live at a time."
            )
        )
    }

    override suspend fun install(
        apk: ParsedApk,
        instance: InstanceSpec,
        progress: (InstallProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            progress(InstallProgress("copy-apk", 1, 4))
            val baseSource = File(apk.apkPaths.first())
            val splitSources = apk.apkPaths.drop(1).map(::File)
            val apkDir = storage.apkDir(instance.uuid)
            val baseDest = File(apkDir, "base.apk")
            val splitDests = splitSources.mapIndexed { i, _ -> File(apkDir, "split-$i.apk") }

            if (!installer.copyApkInto(baseSource, splitSources, baseDest, splitDests)) {
                return@withContext Result.failure(
                    IllegalStateException("APK copy into instance storage failed")
                )
            }

            progress(InstallProgress("extract-native", 2, 4))
            val nativeRoot = storage.nativeDir(instance.uuid)
            val chosenAbi = installer.extractNativeLibs(baseDest, splitDests, nativeRoot)
            if (chosenAbi == null && apk.abis.isNotEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Native library extraction failed for ${apk.abis}")
                )
            }

            progress(InstallProgress("prepare-dirs", 3, 4))
            storage.odexDir(instance.uuid).mkdirs()
            storage.dataDir(instance.uuid).mkdirs()

            progress(InstallProgress("verify", 4, 4))
            // We run INSIDE InstanceManager's open "install" journal — the
            // in-flight transaction must not count as an interrupted one.
            val verify = storage.verifyIntegrity(instance.uuid, ongoingOperation = "install")
            if (!verify.healthy) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Instance storage failed integrity check: ${verify.problems.joinToString()}"
                    )
                )
            }

            EngineLog.i(
                "ContainerEngine",
                "Installed ${apk.packageName} v${apk.versionName ?: "?"} into ${instance.uuid}"
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            EngineLog.e("ContainerEngine", "install failed for ${instance.uuid}", t)
            Result.failure(t)
        }
    }

    override suspend fun launch(
        instance: InstanceSpec,
        options: LaunchOptions
    ): Result<LaunchOutcome> = withContext(Dispatchers.IO) {
        try {
            val apkDir = storage.apkDir(instance.uuid)
            val apkFiles = apkDir.listFiles()
                ?.filter { it.isFile }
                ?.sortedBy { if (it.name == "base.apk") 0 else 1 }
                ?: emptyList()
            val baseApk = apkFiles.firstOrNull { it.name == "base.apk" }
                ?: apkFiles.firstOrNull()
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Instance ${instance.uuid} has no APK")
                )

            if (!controller.ensureHooksInstalled()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Engine hooks could not be installed on this device; " +
                            "container launches are unavailable"
                    )
                )
            }

            // One live clone per package: the framework package cache is keyed
            // by package name, so a second live clone would resolve contexts
            // against the wrong instance. Refuse honestly instead of leaking
            // data between instances.
            if (controller.runningPackages().contains(instance.packageName)) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Another clone of ${instance.packageName} is already running. " +
                            "Stop it before launching this clone."
                    )
                )
            }

            val packageInfo: PackageInfo = inspector.parsePackageInfo(baseApk)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Cannot re-parse instance APK: $baseApk")
                )

            val manifest = inspector.parseManifest(baseApk)
            // Native libs are extracted under native/<abi>/ (see
            // InstanceInstaller); the loader must search the ABI directory.
            val nativeRoot = storage.nativeDir(instance.uuid)
            val nativeDir = nativeRoot.listFiles()
                ?.filter { it.isDirectory }
                ?.firstOrNull()
                ?: nativeRoot
            val runtime = controller.prepareRuntime(
                spec = instance,
                packageInfo = packageInfo,
                apkPaths = apkFiles.map { it.absolutePath },
                dataDir = storage.dataDir(instance.uuid),
                nativeDir = nativeDir,
                odexDir = storage.odexDir(instance.uuid)
            ) ?: return@withContext Result.failure(
                IllegalStateException(
                    "LoadedApk injection failed (see diagnostics). The container " +
                        "backend cannot run this app here."
                )
            )

            manifest.launcherActivities.firstOrNull()?.let {
                controller.setLauncherComponent(instance.uuid, it)
            }

            // Stub-first: the engine's own launch never relies on binder
            // interception — the stub is always resolvable and the
            // ActivityThreadHook swaps the real component back on the main
            // thread (AtmHook stays as the path for plugin-initiated calls).
            val stubIntent = controller.buildStubLaunchIntent(
                runtime,
                explicitComponent = options.component,
                extras = options.extras
            ) ?: return@withContext Result.failure(
                IllegalArgumentException(
                    "No launchable activity found in the plugin manifest"
                )
            )

            EngineLog.i(
                "ContainerEngine",
                "Launching via stub for ${stubIntent.getStringExtra(
                    "com.advancedvirtualspace.STUB_TOKEN"
                )?.take(8)}… (instance ${instance.uuid})"
            )
            val runningComponent = options.component ?: runtime.launcherComponent
                ?: runtime.activityInfos.keys.firstOrNull()
            // Re-assert the main-thread swap hook ON THE MAIN THREAD right
            // before the launch: it can be replaced between launches, and a
            // background-thread re-install races the main looper.
            withContext(Dispatchers.Main) { controller.ensureHooksInstalled() }
            context.startActivity(stubIntent)

            // Wait (bounded) until the activity actually reports creation, so
            // launch success always means the app really executed.
            val startedAt = System.currentTimeMillis()
            var confirmed = false
            while (System.currentTimeMillis() - startedAt < LAUNCH_CONFIRM_TIMEOUT_MS) {
                if (controller.isRunning(instance.uuid)) {
                    confirmed = true
                    break
                }
                delay(50)
            }
            if (!confirmed) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Activity did not start within " +
                            "${LAUNCH_CONFIRM_TIMEOUT_MS / 1000}s — the app may have " +
                            "crashed; see Diagnostics for details."
                    )
                )
            }

            Result.success(
                LaunchOutcome(
                    runningComponent = runningComponent,
                    pid = android.os.Process.myPid(),
                    backendNote = "Running inside host process (container backend)",
                    warnings = if (manifest.launcherActivities.isEmpty()) {
                        listOf("No MAIN/LAUNCHER activity declared; launched the first available activity.")
                    } else {
                        emptyList()
                    }
                )
            )
        } catch (t: Throwable) {
            EngineLog.e("ContainerEngine", "launch failed for ${instance.uuid}", t)
            Result.failure(t)
        }
    }

    override suspend fun stop(instance: InstanceSpec, force: Boolean): Result<Unit> {
        // Graceful only: finish live activities. The engine never kills the
        // host process (plugins run inside it).
        val finished = controller.finishActivities(instance.uuid)
        EngineLog.i("ContainerEngine", "stop(${instance.uuid}): finished $finished activities")
        return Result.success(Unit)
    }

    override suspend fun uninstall(instance: InstanceSpec): Result<Unit> {
        controller.dropRuntime(instance.uuid)
        return Result.success(Unit)
    }

    override suspend fun isRunning(instance: InstanceSpec): Boolean =
        controller.isRunning(instance.uuid)

    override suspend fun analyze(apk: ParsedApk): CompatReport =
        compat.analyze(apk, Build.SUPPORTED_ABIS)

    companion object {
        const val MIN_SDK = 29
        const val MAX_SDK = 35
        const val LAUNCH_CONFIRM_TIMEOUT_MS = 15_000L
    }
}
