package com.advancedvirtualspace

import com.advancedvirtualspace.core.util.PathGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * Unit tests for [PathGuard]: traversal containment and UUID validation.
 */
class PathGuardTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun assertSecurityException(block: () -> Unit) {
        try {
            block()
            fail("expected SecurityException")
        } catch (expected: SecurityException) {
        }
    }

    private fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // ------------------------------------------------------------------
    // resolveInside
    // ------------------------------------------------------------------

    @Test
    fun resolveInsideAllowsPlainChild() {
        val root = folder.newFolder("root")
        val resolved = PathGuard.resolveInside(root, "sub/file.txt")
        assertEquals(File(root, "sub/file.txt").canonicalFile, resolved)
        assertTrue(resolved.path.startsWith(root.canonicalPath + File.separator))
    }

    @Test
    fun resolveInsideAllowsRootItself() {
        val root = folder.newFolder("root")
        assertEquals(root.canonicalFile, PathGuard.resolveInside(root, "."))
    }

    @Test
    fun resolveInsideRejectsParentEscape() {
        val root = folder.newFolder("root")
        assertSecurityException { PathGuard.resolveInside(root, "../escape") }
        assertSecurityException { PathGuard.resolveInside(root, "sub/../../escape") }
    }

    @Test
    fun resolveInsideRejectsAbsoluteChild() {
        // File(rootCanonical, absolutePath) lets the absolute child override
        // the root entirely — the guard must catch it.
        val root = folder.newFolder("root")
        assertSecurityException { PathGuard.resolveInside(root, "/etc/passwd") }
    }

    @Test
    fun resolveInsideRejectsBlankPath() {
        val root = folder.newFolder("root")
        assertIllegalArgument { PathGuard.resolveInside(root, "") }
        assertIllegalArgument { PathGuard.resolveInside(root, "   ") }
    }

    @Test
    fun resolveInsideRejectsSymlinkEscape() {
        // Linux can create real symlinks; skip gracefully where it cannot.
        val root = folder.newFolder("root")
        val outside = folder.newFolder("outside")
        val outsideFile = File(outside, "innocent.txt").apply { writeText("x") }
        val link = File(root, "link")
        val created = runCatching {
            Files.createSymbolicLink(link.toPath(), outsideFile.toPath())
        }
        assumeTrue("symlinks not creatable in this environment", created.isSuccess)

        assertSecurityException { PathGuard.resolveInside(root, "link/innocent.txt") }
        assertSecurityException { PathGuard.resolveInside(root, "link") }
    }

    @Test
    fun isInsideHandlesMissingPaths() {
        val root = folder.newFolder("root")
        assertTrue(PathGuard.isInside(root, File(root, "a/b")))
        assertEquals(false, PathGuard.isInside(root, File(root.parentFile, "b")))
    }

    // ------------------------------------------------------------------
    // requireSafeUuid
    // ------------------------------------------------------------------

    @Test
    fun requireSafeUuidAcceptsValidUuids() {
        val uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        assertSame(uuid, PathGuard.requireSafeUuid(uuid))
        val short = "deadbeef" // 8 hex chars
        assertSame(short, PathGuard.requireSafeUuid(short))
        val max = "a".repeat(64) // boundary
        assertSame(max, PathGuard.requireSafeUuid(max))
    }

    @Test
    fun requireSafeUuidRejectsTraversalAndSlashes() {
        assertIllegalArgument { PathGuard.requireSafeUuid("..") }
        assertIllegalArgument { PathGuard.requireSafeUuid("../evil") }
        assertIllegalArgument { PathGuard.requireSafeUuid("a/b") }
    }

    @Test
    fun requireSafeUuidRejectsEmptyAndShort() {
        assertIllegalArgument { PathGuard.requireSafeUuid("") }
        assertIllegalArgument { PathGuard.requireSafeUuid("abc") } // < 8 chars
    }

    @Test
    fun requireSafeUuidRejectsOverlong() {
        assertIllegalArgument { PathGuard.requireSafeUuid("a".repeat(65)) }
    }
}
