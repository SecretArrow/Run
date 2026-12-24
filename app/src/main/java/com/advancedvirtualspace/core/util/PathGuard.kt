package com.advancedvirtualspace.core.util

import java.io.File
import java.io.IOException

/**
 * Guards all file operations against path traversal: every derived path must
 * stay inside the given root directory.
 */
object PathGuard {

    /**
     * Resolves [child] under [root] and fails unless the result is inside
     * root. Handles "..", absolute paths and symlink tricks via
     * canonical path comparison.
     */
    @Throws(IOException::class)
    fun resolveInside(root: File, child: String): File {
        require(child.isNotBlank()) { "blank path" }
        if (child.startsWith(File.separator)) {
            // File(root, "/abs") silently resolves "/abs" UNDER root on Linux;
            // that happens to stay inside, but absolute input is never a
            // legitimate managed-tree name — reject it explicitly.
            throw SecurityException("Absolute path not allowed: $child")
        }
        val rootCanonical = root.canonicalFile
        val candidate = File(rootCanonical, child).canonicalFile
        if (candidate != rootCanonical && !candidate.path.startsWith(rootCanonical.path + File.separator)) {
            throw SecurityException("Path escapes managed root: $child")
        }
        return candidate
    }

    /** UUIDs are used as directory names — strict format check first. */
    fun requireSafeUuid(uuid: String): String {
        require(uuid.matches(Regex("^[0-9a-fA-F-]{8,64}$"))) { "Illegal instance id: $uuid" }
        return uuid
    }

    /** True when [dir] is (or would be, after creation) inside root. */
    fun isInside(root: File, dir: File): Boolean = try {
        val r = root.canonicalFile
        val c = dir.canonicalFile
        c == r || c.path.startsWith(r.path + File.separator)
    } catch (e: IOException) {
        false
    }
}
