package com.advancedvirtualspace.virtualization.root

import com.advancedvirtualspace.core.util.EngineLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [RootShell] on top of the system `su` binary.
 *
 * Probing: candidates are tried in order — `/system/bin/su`, `/system/xbin/su`,
 * `/sbin/su`, then bare `su` from PATH — each with `su -c id`. A candidate only
 * counts as working when the process exits 0 within the probe timeout AND its
 * output contains `uid=0`. The first working binary is remembered as
 * [suPath]; the availability verdict itself is memoized after the first check
 * (probing repeatedly is expensive and a mid-session root grant is not an
 * expected event — restart the app process after granting root).
 *
 * Execution: commands run as `<su> -c <command>` with a hard timeout
 * (destroyForcibly on expiry). stdout and stderr are captured fully and
 * returned in the [RootResult], so callers decide what to do with the output.
 *
 * Logging (security contract of [RootShell]): command output never reaches the
 * log at INFO or above. Successes log only the command NAME plus exit code at
 * debug level; failures add at most the first 120 characters of stderr at
 * WARN. stdout is never logged at all — it can contain user data.
 *
 * Thread-safe: probing is guarded by a lock, results are volatile, and
 * [exec] itself is stateless (one Process per call).
 */
@Singleton
class SuRootShell @Inject constructor() : RootShell {

    /** Memoized isRootAvailable() answer; null until the first probe ran. */
    @Volatile
    private var rootAvailable: Boolean? = null

    /** The su binary that answered `su -c id` with uid=0, once found. */
    @Volatile
    private var suPathFound: String? = null

    private val probeLock = Any()

    override fun isRootAvailable(): Boolean {
        rootAvailable?.let { return it }
        synchronized(probeLock) {
            rootAvailable?.let { return it }
            var working: String? = null
            for (candidate in SU_CANDIDATES) {
                if (probeCandidate(candidate)) {
                    working = candidate
                    break
                }
            }
            suPathFound = working
            rootAvailable = working != null
            if (working == null) {
                EngineLog.w(TAG, "no working su binary found on this device")
            } else {
                EngineLog.i(TAG, "root available via $working")
            }
            return working != null
        }
    }

    override fun suPath(): String? {
        if (rootAvailable == null) isRootAvailable()
        return suPathFound
    }

    override suspend fun exec(command: String, timeoutMs: Long): RootResult =
        withContext(Dispatchers.IO) {
            val su = suPath()
                ?: return@withContext RootResult(command, -1, "", "su unavailable")
            runAsRoot(su, command, timeoutMs)
        }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Runs one command through `su -c`, captures both streams fully and
     * enforces the timeout. Never throws for command failures — the outcome
     * travels in the returned [RootResult].
     */
    private fun runAsRoot(su: String, command: String, timeoutMs: Long): RootResult {
        val process = try {
            ProcessBuilder(su, "-c", command).start()
        } catch (t: IOException) {
            return RootResult(command, -1, "", "cannot start $su: ${t.message}")
        }

        val stdout = StringBuilder()
        val stderr = StringBuilder()
        // Both streams are drained concurrently, so a process that writes to
        // stderr while we wait on stdout cannot deadlock on full pipes.
        val outDrain = drainInto(process.inputStream, stdout)
        val errDrain = drainInto(process.errorStream, stderr)

        val finished = process.waitFor(timeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            // Give the kill a moment to land so exitValue() is usually valid.
            process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS)
        }
        outDrain.join(DRAIN_JOIN_MS)
        errDrain.join(DRAIN_JOIN_MS)
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        val name = commandName(command)

        if (!finished) {
            EngineLog.w(TAG, "su $name timed out after ${timeoutMs}ms (killed)")
            return RootResult(
                command = command,
                exitCode = exit,
                stdout = stdout.toString(),
                stderr = stderr.toString().let {
                    if (it.isBlank()) "(timed out after ${timeoutMs}ms)"
                    else "$it (timed out after ${timeoutMs}ms)"
                }
            )
        }
        if (exit == 0) {
            EngineLog.d(TAG, "su $name: exit 0")
        } else {
            EngineLog.w(TAG, "su $name failed: exit $exit, stderr: ${stderrSnippet(stderr.toString())}")
        }
        return RootResult(command, exit, stdout.toString(), stderr.toString())
    }

    /** One su availability probe: `suPath -c id` must exit 0 printing uid=0. */
    private fun probeCandidate(suPath: String): Boolean {
        val output = StringBuilder()
        return try {
            val process = ProcessBuilder(suPath, "-c", "id")
                .redirectErrorStream(true)
                .start()
            val drain = drainInto(process.inputStream, output)
            val finished = process.waitFor(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS)
                EngineLog.w(TAG, "su probe timed out for '$suPath'")
                return false
            }
            drain.join(DRAIN_JOIN_MS)
            val ok = process.exitValue() == 0 && output.contains("uid=0")
            EngineLog.d(TAG, "su probe '$suPath': ${if (ok) "grants root" else "rejected"}")
            ok
        } catch (t: Exception) {
            // Missing binary, execute permission denied, or su died on start.
            EngineLog.d(TAG, "su candidate '$suPath' unusable (${t.javaClass.simpleName})")
            false
        }
    }

    /** Drains [stream] into [sink] on a daemon thread until EOF or kill. */
    private fun drainInto(stream: InputStream, sink: StringBuilder): Thread {
        val thread = Thread({
            try {
                stream.bufferedReader().useLines { lines ->
                    lines.forEach { sink.append(it).append('\n') }
                }
            } catch (_: IOException) {
                // Process was killed before the stream ended: keep whatever
                // was read until then.
            }
        }, "SuRootShell-drain")
        thread.isDaemon = true
        thread.start()
        return thread
    }

    /** First whitespace-delimited token — commands are never logged in full. */
    private fun commandName(command: String): String =
        command.trim().split(Regex("\\s+")).firstOrNull()?.take(64) ?: "(empty)"

    /** At most the first [STDERR_LOG_CHARS] chars of stderr, one line, WARN only. */
    private fun stderrSnippet(stderr: String): String {
        val compact = stderr.replace('\n', ' ').replace('\r', ' ').trim()
        return if (compact.isEmpty()) "(none)" else compact.take(STDERR_LOG_CHARS)
    }

    companion object {
        private const val TAG = "SuRootShell"

        /** su locations, most specific first; bare "su" relies on PATH. */
        private val SU_CANDIDATES = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "su"
        )

        private const val PROBE_TIMEOUT_MS = 5_000L
        private const val KILL_GRACE_MS = 1_000L
        private const val DRAIN_JOIN_MS = 2_000L
        private const val STDERR_LOG_CHARS = 120
    }
}
