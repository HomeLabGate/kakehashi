package app.nagisumi.kakehashi.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WorkspaceLogicTest {
    // -- Glob -------------------------------------------------------------

    @Test fun `glob without slash matches name at any depth`() {
        assertTrue(GlobRules.matches("*.kt", "src/main/Test.kt"))
        assertTrue(GlobRules.matches("*.kt", "Test.kt"))
        assertFalse(GlobRules.matches("*.kt", "src/main/Test.java"))
    }

    @Test fun `glob with slash matches whole path and star stays in segment`() {
        assertTrue(GlobRules.matches("src/*.kt", "src/Test.kt"))
        assertFalse(GlobRules.matches("src/*.kt", "src/main/Test.kt"))
        assertTrue(GlobRules.matches("src/**/Test*.kt", "src/main/TestFoo.kt"))
        assertTrue(GlobRules.matches("src/**/Test*.kt", "src/TestFoo.kt"))
        assertTrue(GlobRules.matches("**/README.md", "README.md"))
        assertTrue(GlobRules.matches("**/README.md", "docs/guide/README.md"))
        assertTrue(GlobRules.matches("docs/**", "docs"))
        assertTrue(GlobRules.matches("docs/**", "docs/a/b.md"))
        assertFalse(GlobRules.matches("docs/**", "other/a.md"))
    }

    @Test fun `glob question mark classes alternation and case`() {
        assertTrue(GlobRules.matches("Test?.kt", "src/Test1.kt"))
        assertFalse(GlobRules.matches("Test?.kt", "src/Test12.kt"))
        assertTrue(GlobRules.matches("*.{kt,java}", "src/Test.java"))
        assertTrue(GlobRules.matches("[A-Z]*.kt", "src/Test.kt"))
        assertFalse(GlobRules.matches("[A-Z]*.kt", "src/test.kt"))
        assertTrue(GlobRules.matches("*.KT", "src/Test.kt", ignoreCase = true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `glob rejects traversal`() { GlobRules.validate("../*.kt") }

    @Test(expected = IllegalArgumentException::class)
    fun `glob rejects absolute pattern`() { GlobRules.validate("/etc/*") }

    @Test(expected = IllegalArgumentException::class)
    fun `glob rejects empty pattern`() { GlobRules.validate("  ") }

    // -- Edit -------------------------------------------------------------

    @Test fun `edit replaces a unique occurrence`() {
        val result = EditRules.apply("hello world", "world", "there")
        assertEquals("hello there", result.content)
        assertEquals(1, result.replacements)
    }

    @Test fun `edit rejects ambiguous occurrence`() {
        try {
            EditRules.apply("a a a", "a", "b")
            fail("expected ambiguity error")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("3 times"))
        }
    }

    @Test fun `edit replace all replaces every occurrence`() {
        val result = EditRules.apply("a a a", "a", "b", replaceAll = true)
        assertEquals("b b b", result.content)
        assertEquals(3, result.replacements)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `edit rejects missing old text`() { EditRules.apply("hello", "bye", "hi") }

    @Test(expected = IllegalArgumentException::class)
    fun `edit rejects empty old text`() { EditRules.apply("hello", "", "hi") }

    @Test(expected = IllegalArgumentException::class)
    fun `edit rejects identical replacement`() { EditRules.apply("hello", "hello", "hello") }

    @Test fun `diff shows removed and added lines with context`() {
        val diff = EditRules.diff(
            "a.txt",
            "one\ntwo\nthree\nfour\nfive",
            "one\ntwo\nTHREE\nfour\nfive",
        )
        assertTrue(diff.contains("--- a.txt"))
        assertTrue(diff.contains("-three"))
        assertTrue(diff.contains("+THREE"))
        assertTrue(diff.contains(" two"))
    }

    @Test fun `diff is capped`() {
        val before = (1..200).joinToString("\n") { "line $it" }
        val after = (1..200).joinToString("\n") { "changed $it" }
        assertTrue(EditRules.diff("a.txt", before, after, maxChars = 500).length <= 520)
    }

    // -- Grep -------------------------------------------------------------

    @Test fun `grep finds lines with numbers`() {
        val scan = GrepRules.scan(
            "a.txt",
            "alpha\nbeta\nalphabet\n".toByteArray(),
            GrepRules.compile("alpha"),
            maxMatches = 10,
        )
        assertEquals(2, scan.matches.size)
        assertEquals(1, scan.matches[0].lineNumber)
        assertEquals(3, scan.matches[1].lineNumber)
        assertFalse(scan.truncated)
        assertFalse(scan.binary)
    }

    @Test fun `grep enforces match cap`() {
        val content = (1..50).joinToString("\n") { "hit $it" }
        val scan = GrepRules.scan(
            "a.txt",
            content.toByteArray(),
            GrepRules.compile("hit"),
            maxMatches = 5,
        )
        assertEquals(5, scan.matches.size)
        assertTrue(scan.truncated)
    }

    @Test fun `grep skips binary content`() {
        val scan = GrepRules.scan(
            "a.bin",
            byteArrayOf(0x41, 0, 0x42),
            GrepRules.compile("A"),
            maxMatches = 10,
        )
        assertTrue(scan.binary)
        assertTrue(scan.matches.isEmpty())
    }

    @Test fun `grep truncates long lines`() {
        val line = "hit " + "x".repeat(1_000)
        val scan = GrepRules.scan(
            "a.txt",
            line.toByteArray(),
            GrepRules.compile("hit"),
            maxMatches = 10,
        )
        assertEquals(1, scan.matches.size)
        assertTrue(scan.matches[0].line.length <= GrepRules.MAX_LINE_CHARS + 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `grep rejects oversized file`() {
        GrepRules.scan(
            "a.txt",
            ByteArray(GrepRules.MAX_FILE_BYTES + 1) { 'a'.code.toByte() },
            GrepRules.compile("a"),
            maxMatches = 1,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `grep rejects invalid regex`() { GrepRules.compile("[unclosed") }

    @Test fun `grep ignore case`() {
        val scan = GrepRules.scan(
            "a.txt",
            "Alpha\n".toByteArray(),
            GrepRules.compile("alpha", ignoreCase = true),
            maxMatches = 10,
        )
        assertEquals(1, scan.matches.size)
    }

    // -- Command rules ----------------------------------------------------

    @Test fun `command timeout is clamped`() {
        assertEquals(CommandRules.DEFAULT_TIMEOUT_SECONDS, CommandRules.clampTimeout(0))
        assertEquals(1, CommandRules.clampTimeout(1))
        assertEquals(120, CommandRules.clampTimeout(10_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `command rejects blank`() { CommandRules.validateCommand("   ") }

    @Test fun `command output is capped`() {
        val (capped, truncated) = CommandRules.capOutput("x".repeat(100), maxChars = 10)
        assertTrue(truncated)
        assertTrue(capped.startsWith("x".repeat(10)))
        val (kept, keptTruncated) = CommandRules.capOutput("short", maxChars = 10)
        assertEquals("short", kept)
        assertFalse(keptTruncated)
    }

    @Test fun `shell quote escapes single quotes`() {
        assertEquals("'a'\\''b'", CommandRules.shellQuote("a'b"))
    }

    // -- Approval policy and snapshots ------------------------------------

    @Test fun `writes and commands require approval, reads do not`() {
        listOf(
            "write_file", "append_file", "delete_file", "edit_file",
            "move_file", "copy_file", "make_dir", "undo_snapshot", "run_command",
        ).forEach { assertTrue(it, ToolPolicy.requiresApproval(it)) }
        listOf(
            "list_files", "read_file", "search_files", "grep",
            "list_snapshots", "web_fetch",
        ).forEach { assertFalse(it, ToolPolicy.requiresApproval(it)) }
    }

    @Test fun `snapshot ids are validated`() {
        assertTrue(SnapshotRules.isValidId("abc12345-def"))
        assertFalse(SnapshotRules.isValidId("../escape"))
        assertFalse(SnapshotRules.isValidId("short"))
        assertFalse(SnapshotRules.isValidId("has/slash-in-it"))
    }

    @Test fun `snapshot pruning drops oldest beyond count and size`() {
        val metas = (1..5).map {
            SnapshotRules.Meta("id-$it", createdAtMs = it.toLong(), totalBytes = 100)
        }
        assertEquals(listOf("id-1", "id-2"), SnapshotRules.pruneIds(metas, maxCount = 3))
        assertEquals(
            listOf("id-1", "id-2", "id-3"),
            SnapshotRules.pruneIds(metas, maxCount = 50, maxTotalBytes = 250),
        )
        // The newest snapshot is never pruned.
        assertEquals(
            listOf("id-1", "id-2", "id-3", "id-4"),
            SnapshotRules.pruneIds(metas, maxCount = 50, maxTotalBytes = 1),
        )
        assertTrue(SnapshotRules.pruneIds(metas.take(1), maxCount = 50, maxTotalBytes = 1).isEmpty())
    }

    // -- Staging folder ---------------------------------------------------

    @Test fun `staging path maps primary and removable volumes`() {
        assertEquals(
            "/storage/emulated/0/Documents/Kakehashi",
            StagingRules.sharedStoragePath("primary:Documents/Kakehashi"),
        )
        assertEquals("/storage/emulated/0", StagingRules.sharedStoragePath("primary:"))
        assertEquals(
            "/storage/1234-5678/Backups",
            StagingRules.sharedStoragePath("1234-5678:Backups"),
        )
        assertEquals(
            "/storage/emulated/0/Documents/Kakehashi/kakehashi-workspace",
            StagingRules.stagingWorkDir("/storage/emulated/0/Documents/Kakehashi"),
        )
    }

    @Test fun `staging path rejects app-specific and unsafe folders`() {
        // Termux cannot read other apps' Android/data or Android/obb
        // folders since Android 11.
        assertNull(StagingRules.sharedStoragePath("primary:Android/data/app.nagisumi.kakehashi/files"))
        assertNull(StagingRules.sharedStoragePath("primary:android/DATA/com.termux"))
        assertNull(StagingRules.sharedStoragePath("primary:Android/obb/com.termux"))
        assertNull(StagingRules.sharedStoragePath("primary:Documents/../Android/data/x"))
        assertNull(StagingRules.sharedStoragePath("primary:Documents//Kakehashi"))
        assertNull(StagingRules.sharedStoragePath("primary:Documents\\Kakehashi"))
        assertNull(StagingRules.sharedStoragePath("Documents/Kakehashi"))
        assertNull(StagingRules.sharedStoragePath(":Documents/Kakehashi"))
        assertNull(StagingRules.sharedStoragePath(""))
    }

    @Test fun `staging folder must not overlap the workspace`() {
        val staging = "/storage/emulated/0/Documents/Kakehashi"
        assertTrue(StagingRules.pathsOverlap(staging, staging))
        assertTrue(StagingRules.pathsOverlap("$staging/inner", staging))
        assertTrue(StagingRules.pathsOverlap(staging, "$staging/inner"))
        assertFalse(
            StagingRules.pathsOverlap(
                staging,
                "/storage/emulated/0/Documents/Workspace",
            ),
        )
        assertFalse(
            StagingRules.pathsOverlap(
                "/storage/emulated/0/Documents/Kakehashi2",
                staging,
            ),
        )
    }
}
