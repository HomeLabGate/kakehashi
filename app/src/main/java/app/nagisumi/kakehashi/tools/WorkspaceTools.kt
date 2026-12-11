package app.nagisumi.kakehashi.tools

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.nagisumi.kakehashi.net.ToolDefinition
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * File and command tools scoped to the user-selected SAF workspace tree.
 *
 * Reads (`list_files`, `read_file`, `search_files`, `grep`,
 * `list_snapshots`) run without approval. Everything that writes or runs
 * a command is in [ToolPolicy.APPROVAL_REQUIRED] and the agent loop asks
 * the user before each call. Before a mutation, the previous state of
 * the touched paths is snapshotted to app-private storage
 * ([WorkspaceSnapshots]) so `undo_snapshot` can revert the run.
 * All paths go through [PathRules]; all results are JSON.
 */
class WorkspaceTools(private val context: Context) {
    private val preferences = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val snapshots = WorkspaceSnapshots(context)
    private val termux = TermuxBridge(context)

    fun setWorkspace(uri: Uri) = preferences.edit().putString("tree_uri", uri.toString()).apply()
    fun workspaceUri(): Uri? = preferences.getString("tree_uri", null)?.let(Uri::parse)

    /**
     * Shared folder the user picked for `run_command` staging (see
     * [StagingRules]). Persisted separately from the workspace; the
     * workspace copy lives in a subfolder of it that is cleared per run.
     */
    fun setStagingFolder(uri: Uri) =
        preferences.edit().putString("staging_tree_uri", uri.toString()).apply()

    fun clearStagingFolder() = preferences.edit().remove("staging_tree_uri").apply()

    fun stagingUri(): Uri? =
        preferences.getString("staging_tree_uri", null)?.let(Uri::parse)

    fun stagingLabel(): String =
        stagingUri()?.let { labelFor(it) } ?: "No staging folder selected"

    /**
     * Null when [uri] (default: the saved staging folder) is usable for
     * `run_command`, otherwise a setup explanation. Checks the persisted
     * SAF grant, that the folder is plain shared storage Termux can
     * reach (not `Android/data`, not a cloud provider), and that it
     * does not overlap the workspace.
     */
    fun stagingProblem(
        uri: Uri? = stagingUri(),
        checkGrant: Boolean = true,
    ): String? {
        if (uri == null) return STAGING_SETUP
        // checkGrant is false while the user is still picking the folder,
        // before the persistable permission has been taken.
        val granted = !checkGrant ||
            resolver.persistedUriPermissions.any { permission ->
                permission.uri == uri && permission.isReadPermission &&
                    permission.isWritePermission
            }
        if (!granted) {
            return "Kakehashi no longer has access to the staging folder. " +
                "Pick it again in Settings > Termux commands."
        }
        if (uri.authority != StagingRules.EXTERNAL_STORAGE_AUTHORITY) {
            return "The staging folder must be a local shared-storage folder " +
                "(for example Documents/Kakehashi) that Termux can also " +
                "read and write, not a cloud or app folder. Pick another " +
                "folder in Settings > Termux commands."
        }
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }
            .getOrNull()
        val pickedPath = documentId?.let { StagingRules.sharedStoragePath(it) }
            ?: return "The staging folder must be a local shared-storage " +
                "folder outside Android/data and Android/obb (Termux cannot " +
                "read those since Android 11), for example " +
                "Documents/Kakehashi. Pick another folder in Settings > " +
                "Termux commands."
        if (uri == workspaceUri()) {
            return "The staging folder cannot be the workspace folder itself. " +
                "Pick a different shared folder in Settings > Termux commands."
        }
        val workspacePath = workspaceUri()
            ?.takeIf { it.authority == StagingRules.EXTERNAL_STORAGE_AUTHORITY }
            ?.let {
                runCatching { DocumentsContract.getTreeDocumentId(it) }.getOrNull()
            }
            ?.let { StagingRules.sharedStoragePath(it) }
        if (workspacePath != null &&
            StagingRules.pathsOverlap(pickedPath, workspacePath)
        ) {
            return "The staging folder ($pickedPath) overlaps the workspace " +
                "folder ($workspacePath). Pick a shared folder outside the " +
                "workspace in Settings > Termux commands."
        }
        return null
    }
    fun isConnected(): Boolean {
        val tree = workspaceUri() ?: return false
        return resolver.persistedUriPermissions.any { permission ->
            permission.uri == tree && permission.isReadPermission && permission.isWritePermission
        }
    }

    fun workspaceLabel(): String {
        val tree = workspaceUri() ?: return "No workspace selected"
        return labelFor(tree)
    }

    private fun labelFor(tree: Uri): String {
        val displayName = runCatching {
            val document = DocumentsContract.buildDocumentUriUsingTree(
                tree,
                DocumentsContract.getTreeDocumentId(tree),
            )
            resolver.query(
                document,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
        return displayName?.takeIf { it.isNotBlank() }
            ?: WorkspaceLabel.fromDocumentId(
                runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull(),
            )
    }

    fun definitions(): List<ToolDefinition> = listOf(
        ToolDefinition(
            "list_files",
            "List files and directories in the connected workspace. Call this first for " +
                "any workspace question. Use an empty path for the root.",
            schema(Prop("path", "string", required = false)),
        ),
        ToolDefinition(
            "read_file",
            "Read a UTF-8 text file inside the selected workspace, up to 256 KiB.",
            schema(Prop("path", "string", required = true)),
        ),
        ToolDefinition(
            "search_files",
            "Find files and directories by name glob, recursively. A pattern without " +
                "'/' matches the name at any depth (e.g. '*.kt'); a pattern with '/' " +
                "matches the workspace-relative path (e.g. 'src/**/Test*.kt').",
            schema(
                Prop("pattern", "string", required = true),
                Prop("path", "string", required = false, description = "Directory to search under; empty for root"),
                Prop("max_results", "integer", required = false),
                Prop("ignore_case", "boolean", required = false),
            ),
        ),
        ToolDefinition(
            "grep",
            "Search text file contents with a regular expression, recursively. " +
                "Binary files and files over 256 KiB are skipped; results are capped.",
            schema(
                Prop("pattern", "string", required = true, description = "Regular expression"),
                Prop("path", "string", required = false, description = "File or directory to search; empty for root"),
                Prop("file_pattern", "string", required = false, description = "Optional name glob filter, e.g. '*.kt'"),
                Prop("max_results", "integer", required = false),
                Prop("ignore_case", "boolean", required = false),
            ),
        ),
        ToolDefinition(
            "write_file",
            "Create or replace a UTF-8 text file inside the selected workspace. " +
                "Parent directories are created. The previous version is snapshotted " +
                "for undo_snapshot. Prefer edit_file for small changes.",
            schema(
                Prop("path", "string", required = true),
                Prop("content", "string", required = true),
            ),
        ),
        ToolDefinition(
            "append_file",
            "Append UTF-8 text to a file inside the selected workspace, creating it if needed.",
            schema(
                Prop("path", "string", required = true),
                Prop("content", "string", required = true),
            ),
        ),
        ToolDefinition(
            "edit_file",
            "Replace an exact string in a UTF-8 text file. old_text must occur exactly " +
                "once unless replace_all is true. The user sees a diff before approving.",
            schema(
                Prop("path", "string", required = true),
                Prop("old_text", "string", required = true),
                Prop("new_text", "string", required = true),
                Prop("replace_all", "boolean", required = false),
            ),
        ),
        ToolDefinition(
            "move_file",
            "Move or rename a file or directory inside the workspace. Refuses to " +
                "overwrite unless overwrite is true.",
            schema(
                Prop("source", "string", required = true),
                Prop("destination", "string", required = true),
                Prop("overwrite", "boolean", required = false),
            ),
        ),
        ToolDefinition(
            "copy_file",
            "Copy a file or directory inside the workspace. Refuses to overwrite " +
                "unless overwrite is true.",
            schema(
                Prop("source", "string", required = true),
                Prop("destination", "string", required = true),
                Prop("overwrite", "boolean", required = false),
            ),
        ),
        ToolDefinition(
            "make_dir",
            "Create a directory (and parents) inside the workspace.",
            schema(Prop("path", "string", required = true)),
        ),
        ToolDefinition(
            "delete_file",
            "Delete a file or directory inside the selected workspace. The workspace " +
                "root cannot be deleted. The deleted content is snapshotted for undo.",
            schema(Prop("path", "string", required = true)),
        ),
        ToolDefinition(
            "list_snapshots",
            "List pre-write snapshots available for undo_snapshot, newest first.",
            schema(),
        ),
        ToolDefinition(
            "undo_snapshot",
            "Restore the workspace paths captured in a snapshot (the most recent " +
                "unrestored one when snapshot_id is omitted).",
            schema(Prop("snapshot_id", "string", required = false)),
        ),
        ToolDefinition(
            "run_command",
            "Run a shell command in Termux. The workspace is copied to a shared " +
                "staging folder the user picked, the command runs there, and " +
                "changed files sync back afterwards. The staging folder only " +
                "sets the working directory: the command runs with Termux's " +
                "full access. Needs Termux with allow-external-apps enabled, a " +
                "staging folder chosen in Settings, and the user's approval on " +
                "every run. Timeout is capped at 120 seconds and output is capped.",
            schema(
                Prop("command", "string", required = true),
                Prop("timeout_seconds", "integer", required = false),
            ),
        ),
    )

    fun execute(name: String, args: JSONObject): String = try {
        val result = when (name) {
            "list_files" -> list(args.optString("path"))
            "read_file" -> read(args.getString("path"))
            "search_files" -> searchFiles(args)
            "grep" -> grep(args)
            "write_file" -> write(args.getString("path"), args.getString("content"), false)
            "append_file" -> write(args.getString("path"), args.getString("content"), true)
            "edit_file" -> editFile(args)
            "move_file" -> moveOrCopy(args, move = true)
            "copy_file" -> moveOrCopy(args, move = false)
            "make_dir" -> makeDir(args.getString("path"))
            "delete_file" -> delete(args.getString("path"))
            "list_snapshots" -> listSnapshots()
            "undo_snapshot" -> undoSnapshot(args.optString("snapshot_id"))
            "run_command" -> runCommand(args)
            else -> JSONObject().put("success", false).put("error", "Unknown workspace tool: $name")
        }
        result.toString()
    } catch (error: Exception) {
        JSONObject().put("success", false)
            .put("error", error.message ?: "Workspace operation failed").toString()
    }

    /**
     * Human-readable detail for the approval card, computed without
     * mutating anything. For `edit_file` this is the diff the user is
     * approving; for `run_command` the exact command and limits.
     */
    fun approvalPreview(name: String, args: JSONObject): String? = try {
        when (name) {
            "edit_file" -> {
                val path = PathRules.validate(args.getString("path"), allowRoot = false)
                val uri = resolve(path, createDirectories = false)
                val before = String(readBytes(uri, MAX_WRITE), Charsets.UTF_8)
                val edited = EditRules.apply(
                    before,
                    args.getString("old_text"),
                    args.getString("new_text"),
                    args.optBoolean("replace_all", false),
                )
                "Edit $path (${edited.replacements} replacement" +
                    (if (edited.replacements == 1) "" else "s") + "):\n" +
                    EditRules.diff(path, before, edited.content)
            }
            "run_command" -> {
                val command = CommandRules.validateCommand(args.getString("command"))
                val timeout = CommandRules.clampTimeout(args.optInt("timeout_seconds", 0))
                val problem = stagingProblem()
                if (problem != null) {
                    "Run in Termux (${timeout}s timeout) will fail: $problem\n$command"
                } else {
                    val workDir = StagingRules.stagingWorkDir(
                        StagingRules.sharedStoragePath(
                            DocumentsContract.getTreeDocumentId(stagingUri()!!),
                        )!!,
                    )
                    "Run in Termux (working directory $workDir, a copy of the " +
                        "workspace; ${timeout}s timeout; changed files sync " +
                        "back). The folder only sets the working directory: " +
                        "the command can do anything Termux can.\n$command"
                }
            }
            "write_file", "append_file" ->
                "${if (name == "write_file") "Write" else "Append to"} " +
                    "${PathRules.validate(args.getString("path"), allowRoot = false)} " +
                    "(${args.getString("content").toByteArray(Charsets.UTF_8).size} bytes). " +
                    "Previous version is snapshotted for undo."
            "delete_file" ->
                "Delete ${PathRules.validate(args.getString("path"), allowRoot = false)}. " +
                    "Deleted content is snapshotted for undo."
            "move_file", "copy_file" ->
                "${if (name == "move_file") "Move" else "Copy"} " +
                    "${PathRules.validate(args.getString("source"), allowRoot = false)} -> " +
                    PathRules.validate(args.getString("destination"), allowRoot = false) +
                    if (args.optBoolean("overwrite", false)) " (overwrite)" else ""
            "make_dir" ->
                "Create directory ${PathRules.validate(args.getString("path"), allowRoot = false)}"
            "undo_snapshot" -> {
                val id = args.optString("snapshot_id")
                val entry = if (id.isBlank()) snapshots.latestUnrestored() else snapshots.get(id)
                if (entry == null) {
                    "Undo snapshot: none available"
                } else {
                    "Undo ${entry.operation} snapshot ${entry.id}, restoring: " +
                        entry.states.joinToString(", ") { it.path }
                }
            }
            else -> null
        }
    } catch (error: Exception) {
        "This call will fail: ${error.message ?: "invalid arguments"}"
    }

    // -- Read tools -------------------------------------------------------

    private fun list(path: String): JSONObject {
        val safePath = PathRules.validate(path)
        val directory = resolve(safePath, createDirectories = false)
        if (!isDirectory(directory)) throw IllegalArgumentException("Not a directory: $safePath")
        val files = JSONArray()
        val children = children(directory)
        children.take(MAX_LIST).forEach { child ->
            files.put(
                JSONObject()
                    .put("name", child.name)
                    .put("path", joinPath(safePath, child.name))
                    .put("type", if (child.directory) "directory" else "file"),
            )
        }
        return JSONObject().put("success", true).put("path", safePath)
            .put("files", files).put("truncated", children.size > MAX_LIST)
    }

    private fun read(path: String): JSONObject {
        val safePath = PathRules.validate(path, allowRoot = false)
        val file = resolve(safePath, createDirectories = false)
        if (isDirectory(file)) throw IllegalArgumentException("Cannot read a directory")
        val bytes = readBytes(file, MAX_READ)
        return JSONObject().put("success", true).put("path", safePath)
            .put("content", String(bytes, Charsets.UTF_8))
    }

    private fun searchFiles(args: JSONObject): JSONObject {
        val pattern = GlobRules.validate(args.getString("pattern"))
        val basePath = PathRules.validate(args.optString("path"))
        val maxResults = args.optInt("max_results", 100).coerceIn(1, 500)
        val ignoreCase = args.optBoolean("ignore_case", false)
        val base = resolve(basePath, createDirectories = false)
        val matches = JSONArray()
        var scanned = 0
        var truncated = false
        if (!isDirectory(base)) {
            scanned = 1
            if (GlobRules.matches(pattern, basePath, ignoreCase)) {
                matches.put(JSONObject().put("path", basePath).put("type", "file"))
            }
        } else {
            val walk = walk(basePath)
            truncated = walk.truncated
            for (entry in walk.entries) {
                scanned++
                if (!GlobRules.matches(pattern, entry.path, ignoreCase)) continue
                if (matches.length() >= maxResults) {
                    truncated = true
                    break
                }
                matches.put(
                    JSONObject().put("path", entry.path)
                        .put("type", if (entry.directory) "directory" else "file"),
                )
            }
        }
        return JSONObject().put("success", true).put("pattern", pattern)
            .put("path", basePath).put("matches", matches)
            .put("scanned", scanned).put("truncated", truncated)
    }

    private fun grep(args: JSONObject): JSONObject {
        val regex = GrepRules.compile(
            args.getString("pattern"),
            args.optBoolean("ignore_case", false),
        )
        val basePath = PathRules.validate(args.optString("path"))
        val filePattern = args.optString("file_pattern").takeIf { it.isNotBlank() }
            ?.let { GlobRules.validate(it) }
        val maxResults = args.optInt("max_results", 100).coerceIn(1, GrepRules.MAX_MATCHES)
        val base = resolve(basePath, createDirectories = false)
        var walkTruncated = false
        val candidates: List<Entry> = if (isDirectory(base)) {
            val walk = walk(basePath)
            walkTruncated = walk.truncated
            walk.entries.filter { !it.directory }
        } else {
            listOf(
                Entry(
                    basePath,
                    basePath.substringAfterLast('/'),
                    base,
                    false,
                    sizeOf(base),
                    mimeOf(base),
                ),
            )
        }
        val matches = JSONArray()
        var scannedFiles = 0
        var skippedLarge = 0
        var skippedBinary = 0
        var totalBytes = 0L
        var truncated = walkTruncated
        for (entry in candidates) {
            if (matches.length() >= maxResults) {
                truncated = true
                break
            }
            if (filePattern != null && !GlobRules.matches(filePattern, entry.path)) continue
            if (entry.size > GrepRules.MAX_FILE_BYTES) {
                skippedLarge++
                continue
            }
            if (totalBytes > GrepRules.MAX_TOTAL_BYTES) {
                truncated = true
                break
            }
            val bytes = try {
                readBytes(entry.uri, GrepRules.MAX_FILE_BYTES)
            } catch (error: IllegalArgumentException) {
                skippedLarge++
                continue
            }
            totalBytes += bytes.size
            val scan = GrepRules.scan(
                entry.path,
                bytes,
                regex,
                maxResults - matches.length(),
            )
            if (scan.binary) {
                skippedBinary++
                continue
            }
            scannedFiles++
            scan.matches.forEach { match ->
                matches.put(
                    JSONObject().put("path", match.path)
                        .put("line_number", match.lineNumber)
                        .put("line", match.line),
                )
            }
            if (scan.truncated) truncated = true
        }
        return JSONObject().put("success", true).put("pattern", args.getString("pattern"))
            .put("path", basePath).put("matches", matches)
            .put("scanned_files", scannedFiles)
            .put("skipped_large_files", skippedLarge)
            .put("skipped_binary_files", skippedBinary)
            .put("truncated", truncated)
    }

    // -- Write tools ------------------------------------------------------

    private fun write(path: String, content: String, append: Boolean): JSONObject {
        val safePath = PathRules.validate(path, allowRoot = false)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_WRITE) {
            throw IllegalArgumentException("Content exceeds the 1 MiB tool limit")
        }
        checkParent(safePath)
        val existing = resolveOrNull(safePath)
        if (existing != null && isDirectory(existing)) {
            throw IllegalArgumentException("Cannot write to a directory")
        }
        val snapshot = snapshotBefore(
            if (append) "append_file" else "write_file",
            listOf(safePath),
        )
        val file = existing ?: createFile(
            ensureParent(safePath),
            safePath.substringAfterLast('/'),
            OCTET_STREAM,
        )
        writeBytes(file, bytes, append)
        return JSONObject().put("success", true).put("path", safePath)
            .put("bytes", bytes.size).put("appended", append)
            .put("snapshot_id", snapshot.id)
    }

    private fun editFile(args: JSONObject): JSONObject {
        val safePath = PathRules.validate(args.getString("path"), allowRoot = false)
        val file = resolve(safePath, createDirectories = false)
        if (isDirectory(file)) throw IllegalArgumentException("Cannot edit a directory")
        val beforeBytes = readBytes(file, MAX_WRITE)
        val before = String(beforeBytes, Charsets.UTF_8)
        if (!before.toByteArray(Charsets.UTF_8).contentEquals(beforeBytes)) {
            throw IllegalArgumentException("File is not valid UTF-8 text: $safePath")
        }
        val edited = EditRules.apply(
            before,
            args.getString("old_text"),
            args.getString("new_text"),
            args.optBoolean("replace_all", false),
        )
        val afterBytes = edited.content.toByteArray(Charsets.UTF_8)
        if (afterBytes.size > MAX_WRITE) {
            throw IllegalArgumentException("Edited file would exceed the 1 MiB tool limit")
        }
        val snapshot = snapshotBefore("edit_file", listOf(safePath))
        writeBytes(file, afterBytes, append = false)
        return JSONObject().put("success", true).put("path", safePath)
            .put("replacements", edited.replacements)
            .put("diff", EditRules.diff(safePath, before, edited.content))
            .put("snapshot_id", snapshot.id)
    }

    private fun makeDir(path: String): JSONObject {
        val safePath = PathRules.validate(path, allowRoot = false)
        val existing = resolveOrNull(safePath)
        if (existing != null) {
            if (!isDirectory(existing)) {
                throw IllegalArgumentException("A file exists at: $safePath")
            }
            return JSONObject().put("success", true).put("path", safePath)
                .put("existed", true)
        }
        checkParent(safePath)
        val snapshot = snapshotBefore("make_dir", listOf(safePath))
        ensureDirectory(safePath)
        return JSONObject().put("success", true).put("path", safePath)
            .put("existed", false).put("snapshot_id", snapshot.id)
    }

    private fun moveOrCopy(args: JSONObject, move: Boolean): JSONObject {
        val operation = if (move) "move_file" else "copy_file"
        val source = PathRules.validate(args.getString("source"), allowRoot = false)
        val destination = PathRules.validate(args.getString("destination"), allowRoot = false)
        val overwrite = args.optBoolean("overwrite", false)
        require(source != destination) { "Source and destination are the same" }
        val sourceUri = resolve(source, createDirectories = false)
        val sourceIsDirectory = isDirectory(sourceUri)
        if (sourceIsDirectory && PathRules.isWithin(destination, source)) {
            throw IllegalArgumentException("Cannot move or copy a directory into itself")
        }
        val destinationUri = resolveOrNull(destination)
        if (destinationUri != null && !overwrite) {
            throw IllegalArgumentException(
                "Destination already exists: $destination " +
                    "(set overwrite to true to replace it)",
            )
        }
        if (destinationUri != null && isDirectory(destinationUri) != sourceIsDirectory) {
            throw IllegalArgumentException(
                "Destination exists with a different type: $destination",
            )
        }
        checkParent(destination)
        // Snapshot the source (for move), the destination, and every
        // planned destination path, so undo removes created files too.
        val planned = plannedDestinationPaths(source, destination, sourceIsDirectory)
        val snapshotPaths = (if (move) listOf(source) else emptyList()) + planned
        val snapshot = snapshotBefore(operation, snapshotPaths)
        val copied = copyTree(sourceUri, source, destination)
        if (move) {
            val sourceDeleted = DocumentsContract.deleteDocument(resolver, sourceUri)
            if (!sourceDeleted) {
                throw IllegalStateException(
                    "Copied to $destination but the provider refused to delete the " +
                        "source $source; snapshot ${snapshot.id} can undo the copy",
                )
            }
        }
        return JSONObject().put("success", true).put("source", source)
            .put("destination", destination)
            .put("files", copied.files).put("bytes", copied.bytes)
            .put("moved", move).put("snapshot_id", snapshot.id)
    }

    private fun delete(path: String): JSONObject {
        val safePath = PathRules.validate(path, allowRoot = false)
        val file = resolve(safePath, createDirectories = false)
        val snapshot = snapshotBefore("delete_file", listOf(safePath))
        if (!DocumentsContract.deleteDocument(resolver, file)) {
            throw IllegalStateException("The document provider refused deletion")
        }
        return JSONObject().put("success", true).put("deleted", safePath)
            .put("snapshot_id", snapshot.id)
    }

    // -- Snapshots --------------------------------------------------------

    private fun listSnapshots(): JSONObject {
        val entries = JSONArray()
        snapshots.list().forEach { entry ->
            entries.put(
                JSONObject().put("snapshot_id", entry.id)
                    .put("operation", entry.operation)
                    .put("created_at_ms", entry.createdAtMs)
                    .put("paths", JSONArray(entry.states.map { it.path }))
                    .put("bytes", entry.totalBytes)
                    .put("restored", entry.restoredAtMs != 0L),
            )
        }
        return JSONObject().put("success", true).put("snapshots", entries)
    }

    private fun undoSnapshot(requestedId: String): JSONObject {
        val entry = if (requestedId.isBlank()) {
            snapshots.latestUnrestored()
                ?: throw IllegalStateException("No unrestored snapshot to undo")
        } else {
            snapshots.get(requestedId.trim())
                ?: throw IllegalArgumentException("Unknown snapshot: $requestedId")
        }
        val tree = workspaceUri()?.toString()
            ?: throw IllegalStateException("Select a workspace folder before using file tools")
        if (entry.workspaceTreeUri != tree) {
            throw IllegalStateException(
                "Snapshot ${entry.id} belongs to a different workspace folder",
            )
        }
        // Snapshot the current state first, so the undo itself is undoable.
        val preUndo = snapshotBefore("undo_snapshot", entry.states.map { it.path })
        val warnings = JSONArray()
        // Remove paths that did not exist before, deepest first.
        entry.states.filter { !it.existed }
            .sortedByDescending { state -> state.path.count { it == '/' } }
            .forEach { state ->
                val uri = resolveOrNull(state.path) ?: return@forEach
                if (isDirectory(uri) && children(uri).isNotEmpty()) {
                    warnings.put(
                        "Kept non-empty directory created after the snapshot: ${state.path}",
                    )
                } else if (!DocumentsContract.deleteDocument(resolver, uri)) {
                    warnings.put("Provider refused to delete: ${state.path}")
                }
            }
        // Recreate directories, shallowest first.
        entry.states.filter { it.existed && it.directory }
            .sortedBy { state -> state.path.count { it == '/' } }
            .forEach { state ->
                val uri = resolveOrNull(state.path)
                if (uri != null && !isDirectory(uri)) {
                    DocumentsContract.deleteDocument(resolver, uri)
                }
                ensureDirectory(state.path)
            }
        // Restore file contents.
        entry.states.filter { it.existed && !it.directory }.forEach { state ->
            val blob = snapshots.blobFile(entry, state)
                ?: throw IllegalStateException("Snapshot data missing for ${state.path}")
            var uri = resolveOrNull(state.path)
            if (uri != null && isDirectory(uri)) {
                DocumentsContract.deleteDocument(resolver, uri)
                uri = null
            }
            val target = uri ?: createFile(
                ensureParent(state.path),
                state.path.substringAfterLast('/'),
                OCTET_STREAM,
            )
            blob.inputStream().use { input -> writeStream(target, input, append = false) }
        }
        snapshots.markRestored(entry)
        return JSONObject().put("success", true).put("snapshot_id", entry.id)
            .put("operation", entry.operation)
            .put("restored_paths", JSONArray(entry.states.map { it.path }))
            .put("warnings", warnings)
            .put("pre_undo_snapshot_id", preUndo.id)
    }

    /**
     * Captures the current state of [paths] (expanding directories) into
     * app-private storage. Throws before any mutation when the capture
     * exceeds the snapshot caps.
     */
    private fun snapshotBefore(
        operation: String,
        paths: List<String>,
    ): WorkspaceSnapshots.Entry {
        val tree = workspaceUri()?.toString()
            ?: throw IllegalStateException("Select a workspace folder before using file tools")
        val captures = mutableListOf<WorkspaceSnapshots.Capture>()
        val seen = mutableSetOf<String>()
        fun add(capture: WorkspaceSnapshots.Capture) {
            if (seen.add(capture.path)) captures.add(capture)
        }
        for (path in paths) {
            val safePath = PathRules.validate(path, allowRoot = false)
            val uri = resolveOrNull(safePath)
            when {
                uri == null -> add(
                    WorkspaceSnapshots.Capture(
                        safePath,
                        existed = false,
                        directory = false,
                        size = 0,
                        open = null,
                    ),
                )
                isDirectory(uri) -> {
                    add(
                        WorkspaceSnapshots.Capture(
                            safePath,
                            existed = true,
                            directory = true,
                            size = 0,
                            open = null,
                        ),
                    )
                    val walk = walk(safePath)
                    check(!walk.truncated) {
                        "Directory is too large to snapshot for undo: $safePath"
                    }
                    walk.entries.forEach { entry ->
                        if (entry.directory) {
                            add(
                                WorkspaceSnapshots.Capture(
                                    entry.path,
                                    existed = true,
                                    directory = true,
                                    size = 0,
                                    open = null,
                                ),
                            )
                        } else {
                            add(fileCapture(entry.path, entry.uri, entry.size))
                        }
                    }
                }
                else -> add(fileCapture(safePath, uri, sizeOf(uri)))
            }
        }
        return snapshots.create(operation, tree, captures)
    }

    private fun fileCapture(
        path: String,
        uri: Uri,
        size: Long,
    ): WorkspaceSnapshots.Capture = WorkspaceSnapshots.Capture(
        path = path,
        existed = true,
        directory = false,
        size = if (size < 0) 0 else size,
        open = { resolver.openInputStream(uri) },
    )

    // -- Termux command ---------------------------------------------------

    private data class Staging(val rootUri: Uri, val workDirPath: String)

    /**
     * The staging copy's SAF root (the [StagingRules.STAGING_SUBDIR]
     * subfolder of the user-picked shared folder, created if needed) and
     * the real path Termux is started in. The folder only sets the
     * working directory; it does not confine the command, which runs
     * with Termux's full privileges.
     */
    private fun staging(): Staging {
        stagingProblem()?.let { throw IllegalStateException(it) }
        val tree = stagingUri()!!
        val documentId = DocumentsContract.getTreeDocumentId(tree)
        val pickedPath = StagingRules.sharedStoragePath(documentId)
            ?: throw IllegalStateException(STAGING_SETUP)
        val pickedRoot = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        val existing = findChild(pickedRoot, StagingRules.STAGING_SUBDIR)
        val rootUri = when {
            existing == null -> DocumentsContract.createDocument(
                resolver,
                pickedRoot,
                DocumentsContract.Document.MIME_TYPE_DIR,
                StagingRules.STAGING_SUBDIR,
            ) ?: throw IllegalStateException(
                "Could not create the ${StagingRules.STAGING_SUBDIR} folder " +
                    "inside the staging folder",
            )
            existing.directory -> existing.uri
            else -> throw IllegalStateException(
                "A file named ${StagingRules.STAGING_SUBDIR} already exists in " +
                    "the staging folder; remove or rename it, or pick another " +
                    "staging folder in Settings > Termux commands.",
            )
        }
        return Staging(rootUri, StagingRules.stagingWorkDir(pickedPath))
    }

    private fun runCommand(args: JSONObject): JSONObject {
        val command = CommandRules.validateCommand(args.getString("command"))
        val timeout = CommandRules.clampTimeout(args.optInt("timeout_seconds", 0))
        termux.unavailableReason()?.let { throw IllegalStateException(it) }
        val staging = staging()
        val manifest = syncWorkspaceToStaging(staging.rootUri)
        val startedAt = System.currentTimeMillis()
        val result = termux.run(command, staging.workDirPath, timeout)
        val durationMs = System.currentTimeMillis() - startedAt
        val json = JSONObject()
            .put("exit_code", result.exitCode)
            .put("stdout", result.stdout)
            .put("stderr", result.stderr)
            .put("timed_out", result.timedOut)
            .put("output_truncated", result.outputTruncated)
            .put("timeout_seconds", timeout)
            .put("duration_ms", durationMs)
            .put("workdir", staging.workDirPath)
        if (result.errorCode != -1) {
            return json.put("success", false)
                .put(
                    "error",
                    "Termux error ${result.errorCode}: ${result.errorMessage}. " +
                        "Check allow-external-apps = true in " +
                        "~/.termux/termux.properties, that Termux has storage " +
                        "access (run termux-setup-storage in Termux), and that " +
                        "it can read and write the staging folder " +
                        "${staging.workDirPath}. Workspace changes were not " +
                        "synced back.",
                )
                .put("synced_back", false)
        }
        if (result.timedOut) {
            return json.put("success", false)
                .put(
                    "error",
                    "Command timed out after ${timeout}s and was killed in Termux. " +
                        "Partial workspace changes were not synced back.",
                )
                .put("synced_back", false)
        }
        val sync = syncStagingBack(staging.rootUri, manifest)
        json.put("synced_back", true)
            .put("changed_files", JSONArray(sync.changed))
            .put("deleted_files", JSONArray(sync.deleted))
        if (sync.snapshotId != null) json.put("snapshot_id", sync.snapshotId)
        return json.put("success", result.exitCode == 0)
    }

    private data class StagingManifest(
        val fileHashes: Map<String, String>,
        val directories: Set<String>,
    )

    /**
     * Replaces the staging copy with the current workspace, through SAF,
     * and returns the SHA-256 manifest used to detect changes after the
     * run. Only the staging subfolder's contents are deleted; the rest
     * of the picked folder is never touched.
     */
    private fun syncWorkspaceToStaging(stagingRoot: Uri): StagingManifest {
        children(stagingRoot).forEach { child ->
            if (!DocumentsContract.deleteDocument(resolver, child.uri)) {
                throw IllegalStateException(
                    "Could not clear ${child.name} from the staging folder",
                )
            }
        }
        val walk = walk("")
        check(!walk.truncated) {
            "Workspace is too large to stage for run_command (limit $MAX_WALK entries)"
        }
        val files = walk.entries.filter { !it.directory }
        check(files.size <= MAX_STAGING_FILES) {
            "Workspace has too many files to stage for run_command " +
                "(limit $MAX_STAGING_FILES)"
        }
        val hashes = mutableMapOf<String, String>()
        val directories = mutableSetOf<String>()
        var totalBytes = 0L
        walk.entries.forEach { entry ->
            if (entry.directory) {
                ensureDirectoryIn(stagingRoot, entry.path)
                directories.add(entry.path)
            } else {
                val target = createFile(
                    ensureParentIn(stagingRoot, entry.path),
                    entry.name,
                    OCTET_STREAM,
                )
                val digest = MessageDigest.getInstance("SHA-256")
                val input = resolver.openInputStream(entry.uri)
                    ?: throw IllegalStateException(
                        "Cannot read ${entry.path} for staging",
                    )
                val output = resolver.openOutputStream(target, "wt")
                    ?: throw IllegalStateException(
                        "Cannot write ${entry.path} to the staging folder",
                    )
                input.use { stream ->
                    output.use { sink ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            totalBytes += count
                            check(totalBytes <= MAX_STAGING_BYTES) {
                                "Workspace is too large to stage for run_command " +
                                    "(limit ${MAX_STAGING_BYTES / (1024 * 1024)} MiB)"
                            }
                            digest.update(buffer, 0, count)
                            sink.write(buffer, 0, count)
                        }
                    }
                }
                hashes[entry.path] = hex(digest.digest())
            }
        }
        return StagingManifest(hashes, directories)
    }

    private data class SyncBackResult(
        val changed: List<String>,
        val deleted: List<String>,
        val snapshotId: String?,
    )

    private fun syncStagingBack(
        stagingRoot: Uri,
        manifest: StagingManifest,
    ): SyncBackResult {
        val walk = walkIn(stagingRoot, "")
        check(!walk.truncated) {
            "Command produced too many files to sync back (limit $MAX_WALK entries)"
        }
        val stagedFiles = walk.entries.filter { !it.directory }
        check(stagedFiles.size <= MAX_STAGING_FILES) {
            "Command produced too many files to sync back " +
                "(limit $MAX_STAGING_FILES)"
        }
        val stagedDirs = walk.entries.filter { it.directory }
            .map { it.path }.toSet()
        // Staged paths come from the filesystem (via the provider), so
        // re-validate each one before it can touch the SAF workspace.
        stagedFiles.forEach { PathRules.validate(it.path, allowRoot = false) }
        var totalBytes = 0L
        val stagedHashes = stagedFiles.associate { entry ->
            val (hash, bytes) = sha256(entry.uri)
            totalBytes += bytes
            check(totalBytes <= MAX_STAGING_BYTES) {
                "Command produced too much data to sync back " +
                    "(limit ${MAX_STAGING_BYTES / (1024 * 1024)} MiB)"
            }
            entry.path to hash
        }
        val changed = stagedHashes.entries.filter { (path, hash) ->
            manifest.fileHashes[path] != hash
        }.map { it.key }.sorted()
        val deleted = (manifest.fileHashes.keys - stagedHashes.keys).sorted()
        if (changed.isEmpty() && deleted.isEmpty()) {
            return SyncBackResult(emptyList(), emptyList(), null)
        }
        val stagedByPath = stagedFiles.associateBy { it.path }
        val snapshot = snapshotBefore("run_command", changed + deleted)
        deleted.forEach { path ->
            resolveOrNull(path)?.let { DocumentsContract.deleteDocument(resolver, it) }
        }
        changed.forEach { path ->
            var uri = resolveOrNull(path)
            if (uri != null && isDirectory(uri)) {
                DocumentsContract.deleteDocument(resolver, uri)
                uri = null
            }
            val existing = uri
            val target = existing ?: createFile(
                ensureParent(path),
                path.substringAfterLast('/'),
                OCTET_STREAM,
            )
            val input = resolver.openInputStream(stagedByPath.getValue(path).uri)
                ?: throw IllegalStateException("Cannot read staged file: $path")
            input.use { stream -> writeStream(target, stream, append = false) }
        }
        // Remove directories the command deleted, deepest first, only
        // when they are empty now.
        (manifest.directories - stagedDirs)
            .sortedByDescending { path -> path.count { it == '/' } }
            .forEach { path ->
                val uri = resolveOrNull(path)
                if (uri != null && isDirectory(uri) && children(uri).isEmpty()) {
                    DocumentsContract.deleteDocument(resolver, uri)
                }
            }
        return SyncBackResult(changed, deleted, snapshot.id)
    }

    /** SHA-256 hex digest and byte count of a document's contents. */
    private fun sha256(uri: Uri): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val input = resolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot read staged file")
        input.use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                digest.update(buffer, 0, count)
            }
        }
        return hex(digest.digest()) to total
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    // -- SAF plumbing -----------------------------------------------------

    private data class Child(
        val uri: Uri,
        val name: String,
        val mimeType: String?,
        val size: Long,
    ) {
        val directory: Boolean
            get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private data class Entry(
        val path: String,
        val name: String,
        val uri: Uri,
        val directory: Boolean,
        val size: Long,
        val mimeType: String?,
    )

    private data class WalkResult(val entries: List<Entry>, val truncated: Boolean)

    private fun root(): Uri {
        val tree = workspaceUri()
            ?: throw IllegalStateException("Select a workspace folder before using file tools")
        return DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
    }

    private fun children(parent: Uri): List<Child> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            parent,
            DocumentsContract.getDocumentId(parent),
        )
        val result = mutableListOf<Child>()
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    Child(
                        uri = DocumentsContract.buildDocumentUriUsingTree(
                            parent,
                            cursor.getString(0),
                        ),
                        name = cursor.getString(1) ?: "unnamed",
                        mimeType = cursor.getString(2),
                        size = if (cursor.isNull(3)) -1 else cursor.getLong(3),
                    ),
                )
            }
        } ?: throw IllegalStateException("Workspace provider could not list this folder")
        return result.sortedBy { it.name.lowercase() }
    }

    private fun findChild(parent: Uri, name: String): Child? =
        children(parent).firstOrNull { it.name == name }

    private fun resolve(path: String, createDirectories: Boolean): Uri =
        resolveIn(root(), path, createDirectories)

    private fun resolveIn(treeRoot: Uri, path: String, createDirectories: Boolean): Uri {
        var current = treeRoot
        if (path.isEmpty()) return current
        val parts = path.split('/')
        parts.forEachIndexed { index, segment ->
            if (!isDirectory(current)) {
                throw IllegalArgumentException(
                    "Not a directory: ${parts.take(index).joinToString("/")}",
                )
            }
            val child = findChild(current, segment)
            current = when {
                child != null -> child.uri
                createDirectories -> DocumentsContract.createDocument(
                    resolver,
                    current,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    segment,
                ) ?: throw IllegalStateException("Could not create directory: $segment")
                else -> throw IllegalArgumentException("Path not found: $path")
            }
        }
        return current
    }

    private fun resolveOrNull(path: String): Uri? = resolveOrNullIn(root(), path)

    private fun resolveOrNullIn(treeRoot: Uri, path: String): Uri? {
        var current = treeRoot
        if (path.isEmpty()) return current
        for (segment in path.split('/')) {
            if (!isDirectory(current)) return null
            current = findChild(current, segment)?.uri ?: return null
        }
        return current
    }

    private fun walk(basePath: String): WalkResult = walkIn(root(), basePath)

    private fun walkIn(treeRoot: Uri, basePath: String): WalkResult {
        val entries = mutableListOf<Entry>()
        var truncated = false
        fun visit(dirUri: Uri, dirPath: String, depth: Int) {
            if (depth > MAX_WALK_DEPTH) {
                truncated = true
                return
            }
            for (child in children(dirUri)) {
                if (entries.size >= MAX_WALK) {
                    truncated = true
                    return
                }
                val childPath = joinPath(dirPath, child.name)
                entries.add(
                    Entry(
                        childPath,
                        child.name,
                        child.uri,
                        child.directory,
                        child.size,
                        child.mimeType,
                    ),
                )
                if (child.directory) visit(child.uri, childPath, depth + 1)
            }
        }
        visit(resolveIn(treeRoot, basePath, createDirectories = false), basePath, 0)
        return WalkResult(entries, truncated)
    }

    private fun plannedDestinationPaths(
        source: String,
        destination: String,
        sourceIsDirectory: Boolean,
    ): List<String> {
        if (!sourceIsDirectory) return listOf(destination)
        val walk = walk(source)
        check(!walk.truncated) { "Directory is too large to copy safely: $source" }
        return listOf(destination) + walk.entries.map { entry ->
            destination + entry.path.removePrefix(source)
        }
    }

    private data class CopyResult(val files: Int, val bytes: Long)

    private fun copyTree(
        sourceUri: Uri,
        sourcePath: String,
        destinationPath: String,
    ): CopyResult {
        if (!isDirectory(sourceUri)) {
            val existingTarget = resolveOrNull(destinationPath)
            if (existingTarget != null && isDirectory(existingTarget)) {
                throw IllegalArgumentException(
                    "Destination is a directory: $destinationPath",
                )
            }
            val target = existingTarget ?: createFile(
                ensureParent(destinationPath),
                destinationPath.substringAfterLast('/'),
                mimeOf(sourceUri) ?: OCTET_STREAM,
            )
            val input = resolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("Cannot read $sourcePath")
            val bytes = input.use { stream -> writeStream(target, stream, append = false) }
            return CopyResult(files = 1, bytes = bytes)
        }
        ensureDirectory(destinationPath)
        var files = 0
        var bytes = 0L
        for (child in children(sourceUri)) {
            val copied = copyTree(
                child.uri,
                joinPath(sourcePath, child.name),
                joinPath(destinationPath, child.name),
            )
            files += copied.files
            bytes += copied.bytes
            check(files <= MAX_COPY_FILES) {
                "Too many files to copy (limit $MAX_COPY_FILES)"
            }
            check(bytes <= MAX_COPY_BYTES) {
                "Too much data to copy (limit ${MAX_COPY_BYTES / (1024 * 1024)} MiB)"
            }
        }
        return CopyResult(files, bytes)
    }

    private fun checkParent(path: String) {
        val parentPath = path.substringBeforeLast('/', "")
        if (parentPath.isEmpty()) return
        val parent = resolveOrNull(parentPath)
        if (parent != null && !isDirectory(parent)) {
            throw IllegalArgumentException("Parent is not a directory: $parentPath")
        }
    }

    private fun ensureParent(path: String): Uri = ensureParentIn(root(), path)

    private fun ensureParentIn(treeRoot: Uri, path: String): Uri {
        val parentPath = path.substringBeforeLast('/', "")
        return if (parentPath.isEmpty()) {
            treeRoot
        } else {
            ensureDirectoryIn(treeRoot, parentPath)
        }
    }

    private fun ensureDirectory(path: String): Uri = ensureDirectoryIn(root(), path)

    private fun ensureDirectoryIn(treeRoot: Uri, path: String): Uri {
        val uri = resolveIn(treeRoot, path, createDirectories = true)
        if (!isDirectory(uri)) throw IllegalArgumentException("Not a directory: $path")
        return uri
    }

    private fun createFile(parent: Uri, name: String, mimeType: String): Uri =
        DocumentsContract.createDocument(resolver, parent, mimeType, name)
            ?: throw IllegalStateException("Could not create file: $name")

    private fun readBytes(uri: Uri, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            while (output.size() <= maxBytes) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        } ?: throw IllegalStateException("Cannot open file")
        val bytes = output.toByteArray()
        if (bytes.size > maxBytes) {
            throw IllegalArgumentException(
                "File exceeds the ${maxBytes / 1024} KiB tool limit",
            )
        }
        return bytes
    }

    private fun writeBytes(uri: Uri, bytes: ByteArray, append: Boolean) {
        resolver.openOutputStream(uri, if (append) "wa" else "wt")?.use { output ->
            output.write(bytes)
        } ?: throw IllegalStateException("Could not open file for writing")
    }

    private fun writeStream(uri: Uri, input: InputStream, append: Boolean): Long {
        val output = resolver.openOutputStream(uri, if (append) "wa" else "wt")
            ?: throw IllegalStateException("Could not open file for writing")
        return output.use { stream -> input.copyTo(stream) }
    }

    private fun isDirectory(uri: Uri): Boolean =
        resolver.getType(uri) == DocumentsContract.Document.MIME_TYPE_DIR

    private fun mimeOf(uri: Uri): String? = resolver.getType(uri)

    private fun sizeOf(uri: Uri): Long = try {
        resolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1
        } ?: -1
    } catch (error: Exception) {
        -1
    }

    private fun joinPath(parent: String, name: String): String =
        if (parent.isEmpty()) name else "$parent/$name"

    private data class Prop(
        val name: String,
        val type: String,
        val required: Boolean,
        val description: String = "",
    )

    private fun schema(vararg properties: Prop): JSONObject {
        val values = JSONObject()
        val required = JSONArray()
        properties.forEach { prop ->
            val definition = JSONObject().put("type", prop.type)
            if (prop.description.isNotEmpty()) {
                definition.put("description", prop.description)
            }
            values.put(prop.name, definition)
            if (prop.required) required.put(prop.name)
        }
        val result = JSONObject().put("type", "object").put("properties", values)
            .put("additionalProperties", false)
        if (required.length() > 0) result.put("required", required)
        return result
    }

    companion object {
        private const val STAGING_SETUP =
            "run_command needs a staging folder: in Settings > Termux " +
                "commands, pick a shared folder Termux can read and write " +
                "(for example Documents/Kakehashi). The workspace is copied " +
                "into a ${StagingRules.STAGING_SUBDIR} subfolder there for " +
                "each run; Termux also needs storage access " +
                "(termux-setup-storage)."
        private const val OCTET_STREAM = "application/octet-stream"
        private const val MAX_READ = 256 * 1024
        private const val MAX_WRITE = 1024 * 1024
        private const val MAX_LIST = 200
        private const val MAX_WALK = 5_000
        private const val MAX_WALK_DEPTH = 16
        private const val MAX_COPY_FILES = 500
        private const val MAX_COPY_BYTES = 64L * 1024 * 1024
        private const val MAX_STAGING_FILES = 2_000
        private const val MAX_STAGING_BYTES = 64L * 1024 * 1024
    }
}
