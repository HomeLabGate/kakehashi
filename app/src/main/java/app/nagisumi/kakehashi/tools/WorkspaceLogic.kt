package app.nagisumi.kakehashi.tools

/**
 * Pure, Android-free logic behind the workspace tools, kept separate from
 * [WorkspaceTools] so glob matching, grep limits, edit uniqueness, diffs,
 * command limits and the approval policy can be unit tested on the JVM.
 */

/** Which tools mutate the workspace or run code and so need per-call approval. */
object ToolPolicy {
    val APPROVAL_REQUIRED: Set<String> = setOf(
        "write_file",
        "append_file",
        "delete_file",
        "edit_file",
        "move_file",
        "copy_file",
        "make_dir",
        "undo_snapshot",
        "run_command",
    )

    fun requiresApproval(name: String): Boolean = name in APPROVAL_REQUIRED
}

/**
 * Name/path glob matching for `search_files` and the `grep` file filter.
 *
 * A pattern without `/` matches the file name only (`*.kt` finds Kotlin
 * files at any depth). A pattern with `/` matches the whole workspace
 * relative path. Single-star and `?` do not cross `/`; double-star
 * crosses directories; `{a,b}` is alternation and
 * `[...]` is a character class.
 */
object GlobRules {
    const val MAX_PATTERN_LENGTH = 200

    fun validate(pattern: String): String {
        val trimmed = pattern.trim()
        require(trimmed.isNotEmpty()) { "A search pattern is required" }
        require(trimmed.length <= MAX_PATTERN_LENGTH) { "Search pattern is too long" }
        require(!trimmed.startsWith('/') && !trimmed.startsWith('\\')) {
            "Use a relative pattern inside the workspace"
        }
        require(trimmed.none { it.code < 0x20 || it == '\u007f' }) { "Invalid search pattern" }
        val normalized = trimmed.replace('\\', '/')
        require(normalized.split('/').none { it == ".." }) { "Path traversal is not allowed" }
        return normalized
    }

    fun matches(pattern: String, path: String, ignoreCase: Boolean = false): Boolean {
        val safePattern = validate(pattern)
        val target = if (safePattern.contains('/')) path else path.substringAfterLast('/')
        return compile(safePattern, ignoreCase).matches(target)
    }

    fun compile(pattern: String, ignoreCase: Boolean = false): Regex {
        val safePattern = validate(pattern)
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return Regex(toRegex(safePattern), options)
    }

    private fun toRegex(pattern: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '*' && pattern.startsWith("**/", i) -> {
                    // Zero or more leading directories.
                    out.append("(?:.*/)?")
                    i += 3
                }
                c == '/' && pattern.startsWith("/**/", i) -> {
                    // Zero or more directories between two segments.
                    out.append("/(?:.*/)?")
                    i += 4
                }
                c == '/' && pattern.startsWith("/**", i) && i + 3 == pattern.length -> {
                    // Trailing "/**": the directory itself and all below it.
                    out.append("(?:/.*)?")
                    i += 3
                }
                c == '*' && pattern.startsWith("**", i) -> {
                    out.append(".*")
                    i += 2
                }
                c == '*' -> {
                    out.append("[^/]*")
                    i += 1
                }
                c == '?' -> {
                    out.append("[^/]")
                    i += 1
                }
                c == '[' -> {
                    val end = pattern.indexOf(']', i + 1)
                    require(end > i + 1) { "Unclosed character class in search pattern" }
                    var body = pattern.substring(i + 1, end)
                    val negated = body.startsWith('!') || body.startsWith('^')
                    if (negated) body = body.substring(1)
                    require(body.isNotEmpty() && !body.contains('/')) {
                        "Invalid character class in search pattern"
                    }
                    out.append('[')
                    if (negated) out.append('^')
                    out.append(body.replace("\\", "\\\\"))
                    out.append(']')
                    i = end + 1
                }
                c == '{' -> {
                    val end = matchingBrace(pattern, i)
                    require(end > i) { "Unclosed alternation in search pattern" }
                    val alternatives = splitAlternatives(pattern.substring(i + 1, end))
                    require(alternatives.size > 1) { "Alternation needs at least two options" }
                    out.append("(?:")
                    out.append(alternatives.joinToString("|") { toRegex(it) })
                    out.append(')')
                    i = end + 1
                }
                else -> {
                    out.append(Regex.escape(c.toString()))
                    i += 1
                }
            }
        }
        return out.toString()
    }

    private fun matchingBrace(pattern: String, start: Int): Int {
        var depth = 0
        for (i in start until pattern.length) {
            when (pattern[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun splitAlternatives(body: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var last = 0
        for (i in body.indices) {
            when (body[i]) {
                '{' -> depth++
                '}' -> depth--
                ',' -> if (depth == 0) {
                    parts.add(body.substring(last, i))
                    last = i + 1
                }
            }
        }
        parts.add(body.substring(last))
        return parts
    }
}

/** Exact-string editing for `edit_file`. */
object EditRules {
    data class Result(val content: String, val replacements: Int)

    fun countOccurrences(content: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = content.indexOf(needle)
        while (index >= 0) {
            count++
            index = content.indexOf(needle, index + needle.length)
        }
        return count
    }

    /**
     * Replaces [oldText] with [newText]. Without [replaceAll] the old text
     * must occur exactly once, so an ambiguous edit fails instead of
     * silently changing the wrong place.
     */
    fun apply(
        content: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
    ): Result {
        require(oldText.isNotEmpty()) { "old_text must not be empty" }
        require(oldText != newText) { "old_text and new_text are identical" }
        val occurrences = countOccurrences(content, oldText)
        require(occurrences > 0) { "old_text was not found in the file" }
        require(replaceAll || occurrences == 1) {
            "old_text occurs $occurrences times; add surrounding context to make it " +
                "unique or set replace_all to true"
        }
        return if (replaceAll) {
            Result(content.replace(oldText, newText), occurrences)
        } else {
            Result(content.replaceFirst(oldText, newText), 1)
        }
    }

    /**
     * Small unified-style diff: the changed line block with a few context
     * lines either side, capped so an approval card stays readable.
     */
    fun diff(
        path: String,
        before: String,
        after: String,
        contextLines: Int = 3,
        maxChars: Int = 4_000,
    ): String {
        if (before == after) return "--- $path\n+++ $path\n(no changes)"
        val oldLines = before.split('\n')
        val newLines = after.split('\n')
        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size &&
            oldLines[prefix] == newLines[prefix]
        ) {
            prefix++
        }
        var suffix = 0
        while (suffix < oldLines.size - prefix && suffix < newLines.size - prefix &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }
        val out = StringBuilder()
        out.append("--- ").append(path).append('\n')
        out.append("+++ ").append(path).append('\n')
        val contextStart = maxOf(0, prefix - contextLines)
        for (i in contextStart until prefix) out.append(' ').append(oldLines[i]).append('\n')
        val removed = oldLines.subList(prefix, oldLines.size - suffix)
        val added = newLines.subList(prefix, newLines.size - suffix)
        appendCapped(out, '-', removed)
        appendCapped(out, '+', added)
        val contextEnd = minOf(oldLines.size, oldLines.size - suffix + contextLines)
        for (i in oldLines.size - suffix until contextEnd) {
            out.append(' ').append(oldLines[i]).append('\n')
        }
        val text = out.toString().trimEnd('\n')
        return if (text.length <= maxChars) {
            text
        } else {
            text.take(maxChars) + "\n… diff truncated"
        }
    }

    private fun appendCapped(out: StringBuilder, marker: Char, lines: List<String>) {
        val cap = 40
        lines.take(cap).forEach { out.append(marker).append(it).append('\n') }
        if (lines.size > cap) {
            out.append(marker).append("… ").append(lines.size - cap)
                .append(" more lines\n")
        }
    }
}

/** Regex search over text files for `grep`, with hard size/result caps. */
object GrepRules {
    const val MAX_PATTERN_LENGTH = 500
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_TOTAL_BYTES = 4 * 1024 * 1024
    const val MAX_MATCHES = 500
    const val MAX_LINE_CHARS = 300

    data class Match(val path: String, val lineNumber: Int, val line: String)

    data class ScanResult(
        val matches: List<Match>,
        val truncated: Boolean,
        val binary: Boolean,
    )

    fun compile(pattern: String, ignoreCase: Boolean = false): Regex {
        require(pattern.isNotEmpty()) { "A grep pattern is required" }
        require(pattern.length <= MAX_PATTERN_LENGTH) { "Grep pattern is too long" }
        val options = mutableSetOf(RegexOption.MULTILINE)
        if (ignoreCase) options.add(RegexOption.IGNORE_CASE)
        return try {
            Regex(pattern, options)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid grep pattern: ${error.message}")
        }
    }

    fun isProbablyText(bytes: ByteArray): Boolean {
        val probe = minOf(bytes.size, 8_192)
        for (i in 0 until probe) {
            if (bytes[i].toInt() == 0) return false
        }
        return true
    }

    /**
     * Scans one file's bytes. Files over [MAX_FILE_BYTES] and binary files
     * are skipped by the caller using [isProbablyText]; this still enforces
     * the match cap and per-line truncation.
     */
    fun scan(
        path: String,
        bytes: ByteArray,
        regex: Regex,
        maxMatches: Int,
    ): ScanResult {
        require(bytes.size <= MAX_FILE_BYTES) { "File exceeds the grep size limit" }
        if (!isProbablyText(bytes)) return ScanResult(emptyList(), truncated = false, binary = true)
        val limit = maxMatches.coerceIn(1, MAX_MATCHES)
        val matches = mutableListOf<Match>()
        var truncated = false
        val lines = String(bytes, Charsets.UTF_8).split('\n')
        for ((index, rawLine) in lines.withIndex()) {
            val line = rawLine.removeSuffix("\r")
            if (!regex.containsMatchIn(line)) continue
            if (matches.size >= limit) {
                truncated = true
                break
            }
            val shown = if (line.length > MAX_LINE_CHARS) {
                line.take(MAX_LINE_CHARS) + "…"
            } else {
                line
            }
            matches.add(Match(path, index + 1, shown))
        }
        return ScanResult(matches, truncated, binary = false)
    }
}

/** Limits and helpers for the Termux `run_command` tool. */
object CommandRules {
    const val MAX_COMMAND_CHARS = 8_000
    const val DEFAULT_TIMEOUT_SECONDS = 30
    const val MIN_TIMEOUT_SECONDS = 1
    const val MAX_TIMEOUT_SECONDS = 120
    const val MAX_OUTPUT_CHARS = 32 * 1024

    fun validateCommand(command: String): String {
        val trimmed = command.trim()
        require(trimmed.isNotEmpty()) { "A command is required" }
        require(trimmed.length <= MAX_COMMAND_CHARS) { "Command is too long" }
        require(!trimmed.contains('\u0000')) { "Invalid command" }
        return trimmed
    }

    fun clampTimeout(requestedSeconds: Int): Int = when {
        requestedSeconds <= 0 -> DEFAULT_TIMEOUT_SECONDS
        else -> requestedSeconds.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
    }

    /** Caps captured output, keeping the head and marking the truncation. */
    fun capOutput(text: String, maxChars: Int = MAX_OUTPUT_CHARS): Pair<String, Boolean> {
        if (text.length <= maxChars) return text to false
        return (text.take(maxChars) + "\n… output truncated") to true
    }

    fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}

/**
 * Where `run_command` stages its copy of the workspace.
 *
 * The staging folder is a shared-storage folder the user picks with SAF
 * (persisted URI permission), e.g. `Documents/Kakehashi`. Kakehashi
 * writes the copy through SAF; Termux reads and writes the same folder
 * through its storage access, so the folder must be somewhere both can
 * reach. That rules out app-specific external storage
 * (`Android/data/<app>/...`): since Android 11 other apps, Termux
 * included, cannot read it. It also rules out Termux's private home,
 * which Kakehashi cannot write to. The copy lives in a
 * [STAGING_SUBDIR] subfolder of the picked folder, which Kakehashi
 * clears before every run, so nothing else in the picked folder is
 * touched.
 *
 * The staging folder only sets the command's working directory. It is
 * not isolation: a command runs with Termux's full privileges and can
 * reach anything Termux can (other shared files, the network, Termux's
 * home), whether or not it is inside the staging folder.
 */
object StagingRules {
    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    const val STAGING_SUBDIR = "kakehashi-workspace"

    /**
     * Real filesystem path for an ExternalStorageProvider tree document
     * id (`primary:Documents/Kakehashi`, `1234-5678:Backups`), or null
     * when the id is not a plain shared-storage path Termux can reach:
     * malformed ids, traversal segments, and anything under
     * `Android/data` or `Android/obb` (blocked for other apps since
     * Android 11) are all rejected.
     */
    fun sharedStoragePath(documentId: String): String? {
        val colon = documentId.indexOf(':')
        if (colon <= 0) return null
        val volume = documentId.substring(0, colon)
        val relative = documentId.substring(colon + 1)
        if (volume.any { it == '/' || it == '\\' || it.isISOControl() }) return null
        val segments = if (relative.isEmpty()) emptyList() else relative.split('/')
        if (segments.any {
                it.isEmpty() || it == "." || it == ".." ||
                    it.contains('\\') || it.any { ch -> ch.isISOControl() }
            }
        ) {
            return null
        }
        if (segments.size >= 2 &&
            segments[0].equals("Android", ignoreCase = true) &&
            (segments[1].equals("data", ignoreCase = true) ||
                segments[1].equals("obb", ignoreCase = true))
        ) {
            return null
        }
        val base = if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"
        return if (segments.isEmpty()) base else base + "/" + segments.joinToString("/")
    }

    /** Working directory Termux is started in: the staging copy itself. */
    fun stagingWorkDir(pickedFolderPath: String): String =
        pickedFolderPath.trimEnd('/') + "/" + STAGING_SUBDIR

    /**
     * True when two shared-storage paths are the same folder or one
     * contains the other. The staging folder must not overlap the
     * workspace, or the copy would be mirrored into itself.
     */
    fun pathsOverlap(first: String, second: String): Boolean {
        val a = first.trimEnd('/')
        val b = second.trimEnd('/')
        return a == b || a.startsWith("$b/") || b.startsWith("$a/")
    }
}

/** Snapshot retention: which old snapshots to prune. */
object SnapshotRules {
    const val MAX_SNAPSHOTS = 50
    const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
    const val MAX_SNAPSHOT_BYTES = 16L * 1024 * 1024
    const val MAX_SNAPSHOT_FILES = 500

    data class Meta(val id: String, val createdAtMs: Long, val totalBytes: Long)

    fun isValidId(id: String): Boolean =
        id.length in 8..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    /**
     * Ids to delete so at most [maxCount] snapshots and [maxTotalBytes]
     * remain, oldest first. The newest snapshot is never pruned, so the
     * undo the user was just offered cannot disappear under them.
     */
    fun pruneIds(
        metas: List<Meta>,
        maxCount: Int = MAX_SNAPSHOTS,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): List<String> {
        val sorted = metas.sortedBy { it.createdAtMs }
        val prune = mutableListOf<String>()
        var remainingCount = sorted.size
        var remainingBytes = sorted.sumOf { it.totalBytes }
        for (meta in sorted) {
            if (remainingCount <= 1) break
            if (remainingCount <= maxCount && remainingBytes <= maxTotalBytes) break
            prune.add(meta.id)
            remainingCount--
            remainingBytes -= meta.totalBytes
        }
        return prune
    }
}
