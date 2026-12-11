package app.nagisumi.kakehashi.tools

import android.content.Context
import java.io.File
import java.io.InputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pre-write snapshots in app-private storage, so a tool run can be undone.
 *
 * Before any mutating workspace tool runs, the previous state of every
 * path it will touch is copied here: file contents as blobs, directories
 * and absent paths as markers. `undo_snapshot` restores those states.
 * Snapshots are tied to the workspace tree they came from and pruned to
 * [SnapshotRules.MAX_SNAPSHOTS] entries / [SnapshotRules.MAX_TOTAL_BYTES].
 * They never leave the device and are excluded from backup with the rest
 * of the app's private storage.
 */
class WorkspaceSnapshots(context: Context) {
    data class PathState(
        val path: String,
        val existed: Boolean,
        val directory: Boolean,
        /** Blob file name inside the snapshot directory, for files. */
        val blob: String?,
        val size: Long,
    )

    data class Entry(
        val id: String,
        val createdAtMs: Long,
        val operation: String,
        val workspaceTreeUri: String,
        val states: List<PathState>,
        val restoredAtMs: Long,
    ) {
        val totalBytes: Long get() = states.sumOf { it.size }
    }

    /** One path to capture: [open] is non-null only for an existing file. */
    class Capture(
        val path: String,
        val existed: Boolean,
        val directory: Boolean,
        val size: Long,
        val open: (() -> InputStream?)?,
    )

    private val root = File(context.filesDir, "workspace-snapshots")

    /**
     * Writes a snapshot and returns it. Throws before anything is mutated
     * if the capture exceeds the snapshot caps, so a write never proceeds
     * without an undo path.
     */
    fun create(operation: String, workspaceTreeUri: String, captures: List<Capture>): Entry {
        require(captures.size <= SnapshotRules.MAX_SNAPSHOT_FILES) {
            "Too many files to snapshot for undo (limit " +
                "${SnapshotRules.MAX_SNAPSHOT_FILES}); refusing to run $operation"
        }
        val declaredBytes = captures.sumOf { it.size }
        require(declaredBytes <= SnapshotRules.MAX_SNAPSHOT_BYTES) {
            "Files are too large to snapshot for undo (limit " +
                "${SnapshotRules.MAX_SNAPSHOT_BYTES / (1024 * 1024)} MiB); " +
                "refusing to run $operation"
        }
        val id = System.currentTimeMillis().toString(36) + "-" +
            UUID.randomUUID().toString().take(8)
        val dir = File(root, id)
        check(dir.mkdirs() || dir.isDirectory) { "Could not create snapshot storage" }
        try {
            val states = captures.mapIndexed { index, capture ->
                val blob = if (capture.existed && !capture.directory) {
                    val name = "$index.bin"
                    val open = capture.open
                        ?: throw IllegalStateException("Cannot read ${capture.path} to snapshot it")
                    val input = open()
                        ?: throw IllegalStateException("Cannot read ${capture.path} to snapshot it")
                    input.use { stream ->
                        File(dir, name).outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            var copied = 0L
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                copied += count
                                check(copied <= SnapshotRules.MAX_SNAPSHOT_BYTES) {
                                    "File grew past the snapshot limit: ${capture.path}"
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    name
                } else {
                    null
                }
                PathState(
                    path = capture.path,
                    existed = capture.existed,
                    directory = capture.directory,
                    blob = blob,
                    size = if (blob == null) 0 else File(dir, blob).length(),
                )
            }
            val entry = Entry(
                id = id,
                createdAtMs = System.currentTimeMillis(),
                operation = operation,
                workspaceTreeUri = workspaceTreeUri,
                states = states,
                restoredAtMs = 0,
            )
            check(entry.totalBytes <= SnapshotRules.MAX_SNAPSHOT_BYTES) {
                "Snapshot exceeds the size limit; refusing to run $operation"
            }
            writeMeta(entry)
            prune()
            return entry
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    fun list(): List<Entry> {
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { readMeta(it.name) }.sortedByDescending { it.createdAtMs }
    }

    fun get(id: String): Entry? {
        if (!SnapshotRules.isValidId(id)) return null
        return readMeta(id)
    }

    /** Most recent snapshot that has not been restored yet, if any. */
    fun latestUnrestored(): Entry? = list().firstOrNull { it.restoredAtMs == 0L }

    fun blobFile(entry: Entry, state: PathState): File? =
        state.blob?.let { File(File(root, entry.id), it) }

    fun markRestored(entry: Entry) {
        writeMeta(entry.copy(restoredAtMs = System.currentTimeMillis()))
    }

    private fun prune() {
        val metas = list().map {
            SnapshotRules.Meta(it.id, it.createdAtMs, it.totalBytes)
        }
        SnapshotRules.pruneIds(metas).forEach { id ->
            if (SnapshotRules.isValidId(id)) File(root, id).deleteRecursively()
        }
    }

    private fun writeMeta(entry: Entry) {
        val states = JSONArray()
        entry.states.forEach { state ->
            states.put(
                JSONObject()
                    .put("path", state.path)
                    .put("existed", state.existed)
                    .put("directory", state.directory)
                    .put("blob", state.blob ?: JSONObject.NULL)
                    .put("size", state.size),
            )
        }
        val meta = JSONObject()
            .put("id", entry.id)
            .put("created_at_ms", entry.createdAtMs)
            .put("operation", entry.operation)
            .put("workspace_tree_uri", entry.workspaceTreeUri)
            .put("restored_at_ms", entry.restoredAtMs)
            .put("states", states)
        File(File(root, entry.id), "meta.json").writeText(meta.toString(), Charsets.UTF_8)
    }

    private fun readMeta(id: String): Entry? {
        if (!SnapshotRules.isValidId(id)) return null
        val file = File(File(root, id), "meta.json")
        if (!file.isFile) return null
        return try {
            val meta = JSONObject(file.readText(Charsets.UTF_8))
            val statesJson = meta.getJSONArray("states")
            val states = (0 until statesJson.length()).map { index ->
                val state = statesJson.getJSONObject(index)
                PathState(
                    path = PathRules.validate(state.getString("path"), allowRoot = false),
                    existed = state.getBoolean("existed"),
                    directory = state.getBoolean("directory"),
                    blob = state.optString("blob").takeIf {
                        it.isNotEmpty() && it != "null" &&
                            it.all { c -> c.isLetterOrDigit() || c == '.' }
                    },
                    size = state.optLong("size", 0),
                )
            }
            Entry(
                id = meta.getString("id"),
                createdAtMs = meta.getLong("created_at_ms"),
                operation = meta.optString("operation", "unknown"),
                workspaceTreeUri = meta.optString("workspace_tree_uri", ""),
                states = states,
                restoredAtMs = meta.optLong("restored_at_ms", 0),
            )
        } catch (error: Exception) {
            null
        }
    }
}
