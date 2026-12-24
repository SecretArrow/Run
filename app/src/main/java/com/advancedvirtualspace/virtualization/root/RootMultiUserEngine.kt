package com.advancedvirtualspace.virtualization.root

import android.content.Context
import android.os.Build
import android.os.UserManager
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.storage.writeAtomic
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import com.advancedvirtualspace.virtualization.container.ManifestAxmlReader
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.CompatFeature
import com.advancedvirtualspace.virtualization.model.CompatItem
import com.advancedvirtualspace.virtualization.model.CompatLevel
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
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Root backend: every instance is a SEPARATE ANDROID OS USER PROFILE.
 *
 * The engine drives the platform through [RootShell]:
 *  - `pm create-user avs-<uuid prefix>` gives each instance its own OS user
 *    with its own kernel-enforced uid, sandbox, data directory and permission
 *    state — real isolation, not directory scoping;
 *  - `pm install --user N -r` installs a single APK into that profile, split
 *    sets go through an `install-create` / `install-write` / `install-commit`
 *    session (root can read the library files wherever they live);
 *  - `am start --user N -n pkg/activity` launches it;
 *  - `pm uninstall --user N` + `pm remove-user N` tear the profile down again.
 *
 * The instance storage tree is still used for bookkeeping: `apk/` holds a
 * staged copy of the APK set (so backups, manifest analysis and integrity
 * checks work uniformly with the container backend) and `root/user.json`
 * records which OS user id belongs to the instance. Only users whose recorded
 * name matches this engine's `avs-` namespace are ever removed.
 *
 * Honest limitations (also encoded in [capabilities]):
 *  - stopping an instance is ALWAYS `am force-stop`; a graceful cross-user
 *    close does not exist, so stop(force = false) is logged and still executed
 *    as force-stop;
 *  - launch extras are not forwarded (an `am` shell command cannot carry
 *    arbitrary Bundles) — callers are warned;
 *  - `pidof` is not user-scoped: launch confirmation and [isRunning] can
 *    observe the same package running in ANOTHER user profile. Acceptable
 *    because the host rarely runs the same package elsewhere;
 *  - Google services need per-profile sign-in and attestation generally fails;
 *  - creating a user adds a real OS profile — device user limits apply and
 *    `pm create-user` failures (limit reached) are reported as install errors;
 *  - a duplicated or restored instance tree carries a copied `root/user.json`
 *    that belongs to another instance; this engine refuses to act on such a
 *    foreign profile instead of silently sharing it (see [requireOwnUserRecord]).
 */
@Singleton
class RootMultiUserEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shell: RootShell,
    private val storage: InstanceStorage
) : VirtualizationEngine {

    override val backendId: String = BackendIds.ROOT_MULTIUSER
    override val displayName: String = "Root multi-user"

    override suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        if (!shell.isRootAvailable()) return@withContext false
        // The framework must support multiple users at all.
        val supportsMultipleUsers =
            context.getSystemService(UserManager::class.java)?.supportsMultipleUsers() == true
        if (!supportsMultipleUsers) return@withContext false
        // A pm that cannot list users cannot drive a per-user backend.
        listOsUsers() != null
    }

    override suspend fun capabilities(): EngineCapabilities = withContext(Dispatchers.IO) {
        EngineCapabilities(
            backendId = backendId,
            displayName = displayName,
            available = isAvailable(),
            availabilityNote = "Requires root and multi-user support",
            requiresRoot = true,
            supportsActivities = true,
            supportsServices = true,
            supportsContentProviders = true,
            supportsBroadcastReceivers = true,
            supportsMultiProcess = true,
            supportsNotifications = true,
            isolationLevel = "Separate Android user profile (kernel-enforced per-user uid)",
            minSupportedSdk = MIN_SDK,
            maxTestedSdk = MAX_SDK,
            notes = listOf(
                "Each instance is a real OS user with its own uid and sandbox.",
                "Stopping an instance always uses force-stop; graceful close is not available across users.",
                "Creating a user adds a real OS user profile — device user limits apply.",
                "Per-user GMS sign-in required for Google services.",
                "Launch extras are not forwarded; instances always start with a clean intent."
            )
        )
    }

    override suspend fun install(
        apk: ParsedApk,
        instance: InstanceSpec,
        progress: (InstallProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (apk.apkPaths.isEmpty()) {
                return@withContext Result.failure(
                    IllegalArgumentException("ParsedApk carries no APK files")
                )
            }
            val packageName = safePackageOrThrow(apk.packageName)

            // 1. Ensure the instance owns an OS user profile (creates it on
            //    first install; reuses the recorded one on upgrades).
            progress(InstallProgress("create-user", 1, 4))
            val userId = ensureUserProfile(instance.uuid)

            // 2. Stage APK copies into the instance tree. The app's real data
            //    lives in the OS profile, but backups, manifest analysis and
            //    the shared integrity check expect the files in apk/.
            progress(InstallProgress("stage-apk", 2, 4))
            stageApkCopies(apk, instance.uuid)

            // 3. Install into the OS profile — plain install for a single APK,
            //    session flow for split sets.
            progress(InstallProgress("install", 3, 4))
            if (apk.apkPaths.size == 1) {
                installSingleApk(apk.apkPaths.first(), userId)
            } else {
                installSplitSet(apk, userId, progress)
            }

            // 4. Verify the package is really present for the profile.
            progress(InstallProgress("verify", 4, 4))
            when (isPackageInstalledForUser(userId, packageName)) {
                false -> return@withContext Result.failure(
                    IllegalStateException(
                        "pm reported success but $packageName is not installed for user $userId"
                    )
                )
                null -> EngineLog.w(
                    TAG,
                    "install(${instance.uuid}): could not verify the package list for user $userId"
                )
                true -> Unit // confirmed
            }

            EngineLog.i(
                TAG,
                "Installed $packageName v${apk.versionName ?: "?"} into OS user $userId (instance ${instance.uuid})"
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "install failed for ${instance.uuid}", t)
            Result.failure(t)
        }
    }

    override suspend fun launch(
        instance: InstanceSpec,
        options: LaunchOptions
    ): Result<LaunchOutcome> = withContext(Dispatchers.IO) {
        try {
            if (userIdOf(instance.uuid) == null) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Instance ${instance.uuid} has no OS user profile; install the app into it first"
                    )
                )
            }
            val record = requireOwnUserRecord(instance.uuid)
            val packageName = safePackageOrThrow(instance.packageName)

            val activity = when {
                !options.component.isNullOrBlank() -> options.component!!.trim()
                else -> resolveLauncherActivity(instance.uuid)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException(
                            "No MAIN/LAUNCHER activity found in the instance APK; " +
                                "pass an explicit component instead"
                        )
                    )
            }
            if (!COMPONENT_NAME.matches(activity)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Invalid activity class name: $activity")
                )
            }

            val start = shell.exec("am start --user ${record.userId} -n $packageName/$activity")
            if (!start.success) {
                return@withContext Result.failure(
                    IllegalStateException("am start failed: ${errorTail(start)}")
                )
            }

            // Confirm the app really started. pidof is not user-scoped (see
            // class KDoc) — this is the documented approximation.
            val startedAt = System.currentTimeMillis()
            var pid = -1
            while (System.currentTimeMillis() - startedAt < LAUNCH_CONFIRM_TIMEOUT_MS) {
                pid = pidOf(packageName) ?: -1
                if (pid > 0) break
                delay(POLL_INTERVAL_MS)
            }
            if (pid <= 0) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Process for $packageName did not appear within " +
                            "${LAUNCH_CONFIRM_TIMEOUT_MS / 1000}s — the activity may have crashed " +
                            "or is not exported; see Diagnostics."
                    )
                )
            }

            val warnings = mutableListOf<String>()
            val extras = options.extras
            if (extras != null && extras.size() > 0) {
                warnings.add("Launch extras are not supported by the root backend and were ignored.")
                EngineLog.w(
                    TAG,
                    "launch(${instance.uuid}): ${extras.size()} launch extras ignored (not supported)"
                )
            }

            EngineLog.i(
                TAG,
                "Launched $packageName/$activity as OS user ${record.userId} " +
                    "(instance ${instance.uuid}, pid $pid)"
            )
            Result.success(
                LaunchOutcome(
                    runningComponent = activity,
                    pid = pid,
                    backendNote = "Separate OS user (uid per profile)",
                    warnings = warnings
                )
            )
        } catch (t: Throwable) {
            EngineLog.e(TAG, "launch failed for ${instance.uuid}", t)
            Result.failure(t)
        }
    }

    /**
     * Always `am force-stop --user N <pkg>`. A graceful (non-force) stop is
     * not achievable across users — when [force] is false the request is still
     * executed as force-stop and a warning is recorded, so callers can see
     * the semantics they actually got.
     */
    override suspend fun stop(instance: InstanceSpec, force: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val record = requireOwnUserRecord(instance.uuid)
                val packageName = safePackageOrThrow(instance.packageName)
                val result = shell.exec("am force-stop --user ${record.userId} $packageName")
                if (!result.success) {
                    return@withContext Result.failure(
                        IllegalStateException("am force-stop failed: ${errorTail(result)}")
                    )
                }
                if (!force) {
                    EngineLog.w(
                        TAG,
                        "stop(${instance.uuid}): graceful stop requested but cross-user graceful " +
                            "stop is not available; executed force-stop"
                    )
                }
                EngineLog.i(
                    TAG,
                    "stop(${instance.uuid}): force-stopped $packageName in OS user ${record.userId}"
                )
                Result.success(Unit)
            } catch (t: Throwable) {
                EngineLog.e(TAG, "stop failed for ${instance.uuid}", t)
                Result.failure(t)
            }
        }

    /**
     * Engine-level teardown: removes the package from the profile, removes the
     * OS user itself (only if the recorded user name matches this engine's
     * `avs-` namespace AND the live `pm list users` entry still carries our
     * recorded name) and deletes the `root/` bookkeeping directory.
     *
     * Honest reporting rules:
     *  - package uninstall failure → Result.failure (bookkeeping is kept so a
     *    retry can find the profile);
     *  - user removal failure → Result.success with a loud EngineLog.w naming
     *    the user id that remains on the device (the package is gone; only an
     *    empty profile leaked — user.json is kept so a retry can remove it);
     *  - no recorded profile → success (idempotent, e.g. after a restore).
     */
    override suspend fun uninstall(instance: InstanceSpec): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val record = readUserRecord(instance.uuid)
                val rootDir = rootBookkeepingDir(instance.uuid)
                if (record == null) {
                    rootDir.deleteRecursively()
                    EngineLog.i(
                        TAG,
                        "uninstall(${instance.uuid}): no user profile recorded; nothing to remove"
                    )
                    return@withContext Result.success(Unit)
                }
                // Safety contract: never remove users we did not create.
                if (!record.userName.startsWith(USER_PREFIX) ||
                    record.userName != expectedUserName(instance.uuid)
                ) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            "Refusing to remove OS user ${record.userId} " +
                                "('${record.userName}') — it was not created for this instance"
                        )
                    )
                }
                val packageName = safePackageOrThrow(instance.packageName)
                val userId = record.userId

                // 1. Remove the package from the profile (idempotent: skip when
                //    it is already gone for that user).
                when (isPackageInstalledForUser(userId, packageName)) {
                    null -> EngineLog.w(
                        TAG,
                        "uninstall(${instance.uuid}): cannot list packages for user $userId; " +
                            "attempting pm uninstall anyway"
                    )
                    false -> EngineLog.i(
                        TAG,
                        "uninstall(${instance.uuid}): $packageName not installed for user $userId; " +
                            "skipping pm uninstall"
                    )
                    true -> {
                        val uninstall = shell.exec(
                            "pm uninstall --user $userId $packageName",
                            UNINSTALL_TIMEOUT_MS
                        )
                        if (!uninstall.success || !isPmSuccess(uninstall.stdout)) {
                            return@withContext Result.failure(
                                IllegalStateException("pm uninstall failed: ${errorTail(uninstall)}")
                            )
                        }
                    }
                }

                // 2. Remove the OS user itself — only after re-checking that
                //    the live user entry is still ours.
                val users = listOsUsers()
                val currentName = users?.get(userId)
                when {
                    users != null && currentName == null -> {
                        // Already gone (removed from device settings).
                        EngineLog.i(
                            TAG,
                            "uninstall(${instance.uuid}): OS user $userId already removed from the device"
                        )
                    }
                    users != null && currentName != record.userName -> {
                        return@withContext Result.failure(
                            IllegalStateException(
                                "OS user $userId now belongs to '$currentName' instead of " +
                                    "'${record.userName}'; refusing to remove it"
                            )
                        )
                    }
                    else -> {
                        // users == null (cannot verify — our own durable user.json
                        // record is the source of truth) or the live entry
                        // matches our recorded name: safe to remove.
                        val remove = shell.exec("pm remove-user $userId", USER_REMOVE_TIMEOUT_MS)
                        if (!remove.success || !isPmSuccess(remove.stdout)) {
                            // Package is gone; only the empty profile leaked.
                            // Honest success with a loud, explicit warning.
                            EngineLog.w(
                                TAG,
                                "OS user $userId ('${record.userName}') REMAINS on the device: " +
                                    "pm remove-user failed (${errorTail(remove)}); user.json kept for retry"
                            )
                            return@withContext Result.success(Unit)
                        }
                    }
                }

                // 3. Bookkeeping dir goes only once the OS user is really gone.
                rootDir.deleteRecursively()
                EngineLog.i(
                    TAG,
                    "uninstall(${instance.uuid}): removed OS user $userId ('${record.userName}') and bookkeeping"
                )
                Result.success(Unit)
            } catch (t: Throwable) {
                EngineLog.e(TAG, "uninstall failed for ${instance.uuid}", t)
                Result.failure(t)
            }
        }

    /**
     * Whether the instance currently has a live process. [pidof] cannot scope
     * per user, so this reports true when the package runs in ANY user — an
     * acceptable approximation because the host device rarely runs the same
     * package in another profile at the same time.
     */
    override suspend fun isRunning(instance: InstanceSpec): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val record = readUserRecord(instance.uuid)
                    ?: return@withContext false // userIdOf == null -> no profile -> not running
                if (record.userName != expectedUserName(instance.uuid)) {
                    EngineLog.w(
                        TAG,
                        "isRunning(${instance.uuid}): user bookkeeping belongs to " +
                            "'${record.userName}'; reporting not running"
                    )
                    return@withContext false
                }
                pidOf(safePackageOrThrow(instance.packageName)) != null
            } catch (t: Throwable) {
                EngineLog.w(TAG, "isRunning(${instance.uuid}) failed", t)
                false
            }
        }

    override suspend fun analyze(apk: ParsedApk): CompatReport = withContext(Dispatchers.IO) {
        val deviceAbis = Build.SUPPORTED_ABIS.toList()
        fun nativeLevel(abi: String): CompatLevel =
            if (abi in apk.abis && abi in deviceAbis) CompatLevel.SUPPORTED
            else CompatLevel.UNSUPPORTED
        val arm64 = nativeLevel("arm64-v8a")
        val arm32 = nativeLevel("armeabi-v7a")

        val items = listOf(
            CompatItem(
                CompatFeature.STANDARD_APK, CompatLevel.SUPPORTED,
                "Installed with pm into the instance's own OS user profile."
            ),
            CompatItem(
                CompatFeature.SPLIT_APK, CompatLevel.SUPPORTED,
                "Split sets install through a pm install-create/-write/-commit session."
            ),
            CompatItem(
                CompatFeature.ARM64_NATIVE, arm64,
                "arm64-v8a native code runs natively — supported when the ABI is in the APK set and on the device."
            ),
            CompatItem(
                CompatFeature.ARM32_NATIVE, arm32,
                "armeabi-v7a native code runs natively — supported when the ABI is in the APK set and on the device."
            ),
            CompatItem(
                CompatFeature.WEBVIEW, CompatLevel.SUPPORTED,
                "The user profile keeps its own WebView data and cookies."
            ),
            CompatItem(
                CompatFeature.GOOGLE_PLAY_SERVICES, CompatLevel.PARTIAL,
                "GMS must be signed in per user profile; SafetyNet/Play Integrity attestation generally fails."
            ),
            CompatItem(
                CompatFeature.NOTIFICATIONS, CompatLevel.SUPPORTED,
                "Apps post notifications through the normal per-user notification manager."
            ),
            CompatItem(
                CompatFeature.BACKGROUND_SERVICES, CompatLevel.SUPPORTED,
                "Services run in the app's own per-user uid under normal OS background limits."
            ),
            CompatItem(
                CompatFeature.NETWORK_ACCESS, CompatLevel.SUPPORTED,
                "Normal Android networking inside the per-user sandbox."
            ),
            CompatItem(
                CompatFeature.CAMERA, CompatLevel.PARTIAL,
                "Each user profile must grant its own runtime permissions through the app's normal dialogs."
            ),
            CompatItem(
                CompatFeature.MICROPHONE, CompatLevel.PARTIAL,
                "Each user profile must grant its own runtime permissions through the app's normal dialogs."
            ),
            CompatItem(
                CompatFeature.LOCATION, CompatLevel.PARTIAL,
                "Each user profile must grant its own runtime permissions through the app's normal dialogs."
            ),
            CompatItem(
                CompatFeature.BLUETOOTH, CompatLevel.PARTIAL,
                "Each user profile must grant its own runtime permissions through the app's normal dialogs."
            ),
            CompatItem(
                CompatFeature.ANDROID_KEYSTORE, CompatLevel.PARTIAL,
                "Keystore is profile-scoped; hardware-backed keys are device-global and shared across users."
            ),
            CompatItem(
                CompatFeature.APP_UPDATES, CompatLevel.SUPPORTED,
                "pm install -r replaces the app while preserving the profile's data."
            ),
            CompatItem(
                CompatFeature.MULTI_INSTANCE, CompatLevel.SUPPORTED,
                "Each instance is a distinct OS user, so identical packages never collide."
            ),
            CompatItem(
                CompatFeature.DATA_PERSISTENCE, CompatLevel.SUPPORTED,
                "Profile data is managed by the OS and survives reboots."
            )
        )
        val overall = when {
            items.any { it.level == CompatLevel.UNSUPPORTED } -> CompatLevel.UNSUPPORTED
            items.any { it.level == CompatLevel.PARTIAL } -> CompatLevel.PARTIAL
            else -> CompatLevel.SUPPORTED
        }
        val nativeSentence = when {
            apk.abis.isEmpty() ->
                "The APK set ships no native libraries."
            arm64 == CompatLevel.SUPPORTED && arm32 == CompatLevel.SUPPORTED ->
                "Both arm64-v8a and armeabi-v7a native code run natively on this device."
            arm64 == CompatLevel.SUPPORTED ->
                "arm64-v8a native code runs natively; armeabi-v7a is missing from the APK set or the device."
            arm32 == CompatLevel.SUPPORTED ->
                "armeabi-v7a native code runs natively; arm64-v8a is missing from the APK set or the device."
            else ->
                "The ABIs shipped by this APK (${apk.abis.joinToString()}) are not all available " +
                    "on this device, so its native code cannot run."
        }
        val summary =
            "Each instance of this app runs as a real Android user profile with its own uid, " +
                "sandbox and data directory, so activities, services, providers, receivers and " +
                "notifications behave like on a primary profile. $nativeSentence Google Play " +
                "Services must be signed in per profile and attestation generally fails; runtime " +
                "permissions must be re-granted inside each profile."
        CompatReport(
            packageName = apk.packageName,
            generatedAtMs = System.currentTimeMillis(),
            overall = overall,
            items = items,
            summary = summary
        )
    }

    // ------------------------------------------------------------------
    // OS user profile bookkeeping (root/user.json)
    // ------------------------------------------------------------------

    /** The id of the OS user recorded for this instance, or null. */
    private fun userIdOf(uuid: String): Int? = readUserRecord(uuid)?.userId

    /** Durable record of the OS user this engine created for an instance. */
    private data class UserRecord(
        val userId: Int,
        val userName: String,
        val createdAtMs: Long
    )

    private fun rootBookkeepingDir(uuid: String): File =
        File(storage.instanceDir(uuid), "root")

    private fun readUserRecord(uuid: String): UserRecord? = try {
        val file = File(rootBookkeepingDir(uuid), USER_FILE)
        if (!file.isFile) null
        else {
            val o = JSONObject(file.readText())
            UserRecord(
                userId = o.getInt("userId"),
                userName = o.getString("userName"),
                createdAtMs = o.optLong("createdAtMs")
            )
        }
    } catch (t: Throwable) {
        EngineLog.w(TAG, "user.json unreadable for $uuid", t)
        null
    }

    private fun writeUserRecord(uuid: String, record: UserRecord) {
        val file = File(rootBookkeepingDir(uuid), USER_FILE)
        file.parentFile?.mkdirs()
        val o = JSONObject()
        o.put("userId", record.userId)
        o.put("userName", record.userName)
        o.put("createdAtMs", record.createdAtMs)
        writeAtomic(file, o.toString())
    }

    /**
     * The user name this engine derives for an instance: "avs-" + the first 8
     * hex characters of its uuid. Instances that share a uuid prefix share a
     * name only in theory (8 hex chars of a random uuid); the id, not the
     * name, is what the bookkeeping relies on.
     */
    private fun expectedUserName(uuid: String): String {
        val hex = uuid.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
        require(hex.length >= 8) { "instance id does not identify a user profile: $uuid" }
        return USER_PREFIX + hex.take(8)
    }

    /**
     * The record for an instance that is provably OURS: a profile exists and
     * its recorded name matches what this engine would derive for this uuid.
     * A mismatch means the instance tree was duplicated or restored from a
     * backup and the copied user.json belongs to the source instance — acting
     * on that user would silently share a profile between instances, so the
     * engine refuses instead.
     */
    private fun requireOwnUserRecord(uuid: String): UserRecord {
        val record = readUserRecord(uuid)
            ?: throw IllegalStateException("Instance $uuid has no OS user profile")
        if (record.userName != expectedUserName(uuid)) {
            throw IllegalStateException(
                "OS user ${record.userId} ('${record.userName}') does not belong to this " +
                    "instance — the tree was probably duplicated or restored. Reinstall to " +
                    "get an isolated profile."
            )
        }
        return record
    }

    /**
     * Returns the OS user id for this instance, creating the profile when
     * needed. An existing record is reused only when its name matches this
     * instance AND the user still exists on the device; a fresh profile is
     * created (and recorded) otherwise.
     */
    private fun ensureUserProfile(uuid: String): Int {
        val expected = expectedUserName(uuid)
        val existing = readUserRecord(uuid)
        if (existing != null && existing.userName == expected && existing.userId > 0) {
            // userId > 0 guards against a corrupted record: user 0 is the
            // main system user, which this engine must never touch.
            val users = listOsUsers()
            if (users == null || users.containsKey(existing.userId)) {
                // Record intact and (verifiably) still alive — reuse.
                return existing.userId
            }
            EngineLog.w(
                TAG,
                "recorded OS user ${existing.userId} for $uuid no longer exists on the device; " +
                    "creating a fresh profile"
            )
        } else if (existing != null) {
            EngineLog.w(
                TAG,
                "user bookkeeping '${existing.userName}' does not match this instance " +
                    "(duplicated or restored tree); creating a separate OS user"
            )
        }

        val created = shell.exec("pm create-user $expected")
        val userId = parseCreatedUserId(created)
            ?: throw IllegalStateException(
                "pm create-user failed (device user limit reached, or su/pm rejected): " +
                    "${errorTail(created)}"
            )
        // Full OS users never get id 0 (the main system user); treat anything
        // lower as an untrustworthy answer rather than installing into user 0.
        require(userId > 0) {
            "pm create-user returned an implausible user id $userId; refusing to use it"
        }
        writeUserRecord(uuid, UserRecord(userId, expected, System.currentTimeMillis()))
        EngineLog.i(TAG, "created OS user $userId ('$expected') for instance $uuid")
        return userId
    }

    // ------------------------------------------------------------------
    // Install helpers
    // ------------------------------------------------------------------

    /** Stages the APK set into apk/ as base.apk + split-i.apk. */
    private fun stageApkCopies(apk: ParsedApk, uuid: String) {
        val apkDir = storage.apkDir(uuid)
        check(apkDir.isDirectory || apkDir.mkdirs()) { "cannot create apk dir: $apkDir" }
        // The staged set fully replaces the previous one so a smaller APK set
        // never leaves stale splits behind (backups would carry dead files).
        apkDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".apk") }
            ?.forEach { it.delete() }
        apk.apkPaths.forEachIndexed { index, path ->
            val source = File(path)
            if (!source.isFile) {
                throw FileNotFoundException("APK file missing in library: $path")
            }
            val dest = File(apkDir, if (index == 0) "base.apk" else "split-${index - 1}.apk")
            source.copyTo(dest, overwrite = true)
            check(dest.length() > 0L) { "staged APK is empty: $dest" }
        }
    }

    /** Single (base) APK: plain pm install with replace. */
    private fun installSingleApk(apkPath: String, userId: Int) {
        runPm("pm install --user $userId -r ${shellQuote(apkPath)}", "pm install", INSTALL_TIMEOUT_MS)
    }

    /**
     * Split set: one pm session — install-create (carrying --user and -r),
     * one install-write per APK (root can read the library paths directly),
     * then install-commit. The base APK is detected by pm at commit time from
     * the staged manifests, so the write names are only labels.
     */
    private fun installSplitSet(
        apk: ParsedApk,
        userId: Int,
        progress: (InstallProgress) -> Unit
    ) {
        val create = runPm("pm install-create --user $userId -r", "pm install-create", INSTALL_TIMEOUT_MS)
        val sessionId = extractSessionId(create.stdout)
            ?: throw IllegalStateException(
                "pm install-create succeeded but returned no session id: ${errorTail(create)}"
            )
        try {
            apk.apkPaths.forEachIndexed { index, path ->
                val name = if (index == 0) "base.apk" else "split-${index - 1}.apk"
                progress(InstallProgress("install ${index + 1}/${apk.apkPaths.size}", 3, 4))
                runPm(
                    "pm install-write $sessionId $name ${shellQuote(path)}",
                    "pm install-write $name",
                    INSTALL_TIMEOUT_MS
                )
            }
            progress(InstallProgress("install commit", 3, 4))
            runPm("pm install-commit $sessionId", "pm install-commit", INSTALL_TIMEOUT_MS)
        } catch (t: Throwable) {
            // Never leak the session on failure — abandon it best-effort.
            runCatching { shell.exec("pm install-abandon $sessionId", LIST_TIMEOUT_MS) }
                .onFailure { EngineLog.w(TAG, "install-abandon of session $sessionId failed") }
            throw t
        }
    }

    /** Runs a pm command; success requires exit 0 AND "Success" in stdout. */
    private fun runPm(command: String, what: String, timeoutMs: Long): RootResult {
        val r = shell.exec(command, timeoutMs)
        if (!r.success || !isPmSuccess(r.stdout)) {
            throw IllegalStateException("$what failed: ${errorTail(r)}")
        }
        return r
    }

    private fun isPmSuccess(stdout: String): Boolean =
        stdout.lineSequence().any { it.trim().startsWith("Success") }

    private fun extractSessionId(stdout: String): Int? {
        // "Success: created install session [123]" (also tolerates older forms)
        Regex("\\[(\\d+)\\]").find(stdout)?.let { return it.groupValues[1].toIntOrNull() }
        Regex("session\\s+(\\d+)").find(stdout)?.let { return it.groupValues[1].toIntOrNull() }
        return null
    }

    private fun parseCreatedUserId(r: RootResult): Int? {
        if (!r.success) return null
        return CREATED_USER_ID.find(r.stdout)?.groupValues?.get(1)?.toIntOrNull()
    }

    // ------------------------------------------------------------------
    // Device queries
    // ------------------------------------------------------------------

    /**
     * Live OS users as id -> name from `pm list users`, or null when the
     * command failed or printed nothing parseable (caller decides whether
     * that is "unavailable" or "cannot verify").
     */
    private fun listOsUsers(): Map<Int, String>? {
        val r = shell.exec("pm list users", LIST_TIMEOUT_MS)
        if (!r.success) return null
        val users = HashMap<Int, String>()
        USER_INFO_LINE.findAll(r.stdout).forEach { match ->
            val id = runCatching { match.groupValues[1].toInt() }.getOrNull()
            if (id != null) users[id] = match.groupValues[2]
        }
        return if (users.isEmpty()) null else users
    }

    /**
     * Whether the package is installed for the given user via
     * `pm list packages --user N <pkg>`; null when the query itself failed.
     */
    private fun isPackageInstalledForUser(userId: Int, packageName: String): Boolean? {
        val r = shell.exec("pm list packages --user $userId $packageName", LIST_TIMEOUT_MS)
        if (!r.success) return null
        return r.stdout.lineSequence().map { it.trim() }.any { it == "package:$packageName" }
    }

    /**
     * First pid of the package reported by pidof, or null when it runs
     * nowhere. Not user-scoped — see the class KDoc for the approximation.
     */
    private fun pidOf(packageName: String): Int? {
        val r = shell.exec("pidof $packageName", PIDOF_TIMEOUT_MS)
        if (!r.success) return null
        return PID.find(r.stdout)?.value?.toIntOrNull()
    }

    /**
     * The instance's launcher activity, re-parsed from the staged base.apk
     * via [ManifestAxmlReader]; falls back to the only other staged APK when
     * base.apk is missing or undecodable. (The launch path receives no
     * ParsedApk, so the original apkPaths are not available here.)
     */
    private fun resolveLauncherActivity(uuid: String): String? {
        val apkDir = storage.apkDir(uuid)
        val baseApk = File(apkDir, "base.apk")
        if (baseApk.isFile) {
            runCatching { ManifestAxmlReader.parseFromApk(baseApk) }
                .onFailure { EngineLog.w(TAG, "cannot re-parse ${baseApk.name} (${it.javaClass.simpleName})") }
                .getOrNull()
                ?.launcherActivities
                ?.firstOrNull()
                ?.let { return it }
        }
        val others = apkDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".apk") }
            .orEmpty()
        if (others.size == 1) {
            runCatching { ManifestAxmlReader.parseFromApk(others[0]) }
                .onFailure { EngineLog.w(TAG, "cannot re-parse ${others[0].name} (${it.javaClass.simpleName})") }
                .getOrNull()
                ?.launcherActivities
                ?.firstOrNull()
                ?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------------
    // Command hygiene
    // ------------------------------------------------------------------

    /**
     * Package names and activity names come from (possibly hostile) parsed
     * manifests; they are embedded into commands that run as ROOT, so they
     * are validated against a conservative character set first.
     */
    private fun safePackageOrThrow(packageName: String): String {
        require(PACKAGE_NAME.matches(packageName)) { "illegal package name: '$packageName'" }
        return packageName
    }

    /**
     * su -c hands the whole command to a shell; file paths stay bare when
     * they are plain tokens and are single-quoted (POSIX-safe) otherwise.
     */
    private fun shellQuote(value: String): String =
        if (SAFE_TOKEN.matches(value)) value
        else "'" + value.replace("'", "'\\''") + "'"

    /** stderr tail (200 chars) for user-presentable failures. */
    private fun errorTail(r: RootResult): String {
        val raw = r.stderr.ifBlank { r.stdout }.trim()
        if (raw.isEmpty()) return "exit ${r.exitCode}"
        return raw.takeLast(ERROR_TAIL_CHARS).replace('\n', ' ').replace('\r', ' ').trim()
    }

    companion object {
        const val TAG = "RootMultiUserEngine"
        const val MIN_SDK = 29
        const val MAX_SDK = 35
        private const val USER_PREFIX = "avs-"
        private const val USER_FILE = "user.json"

        private const val LAUNCH_CONFIRM_TIMEOUT_MS = 10_000L
        private const val POLL_INTERVAL_MS = 500L
        private const val INSTALL_TIMEOUT_MS = 120_000L
        private const val UNINSTALL_TIMEOUT_MS = 30_000L
        private const val USER_REMOVE_TIMEOUT_MS = 30_000L
        private const val LIST_TIMEOUT_MS = 10_000L
        private const val PIDOF_TIMEOUT_MS = 5_000L
        private const val ERROR_TAIL_CHARS = 200

        /** "UserInfo{0:Owner:cwc} running" → id and name. */
        private val USER_INFO_LINE = Regex("UserInfo\\{(\\d+):([^:}]*)")
        private val CREATED_USER_ID = Regex("Success: created user id (\\d+)")
        private val PID = Regex("\\d+")
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
        private val COMPONENT_NAME = Regex("[A-Za-z0-9_.$]+")
        private val SAFE_TOKEN = Regex("[A-Za-z0-9_./=:-]+")
    }
}
