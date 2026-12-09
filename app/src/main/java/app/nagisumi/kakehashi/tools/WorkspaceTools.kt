package app.nagisumi.kakehashi.tools

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.nagisumi.kakehashi.net.ToolDefinition
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

class WorkspaceTools(private val context: Context) {
    private val preferences = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun setWorkspace(uri: Uri) = preferences.edit().putString("tree_uri", uri.toString()).apply()
    fun workspaceUri(): Uri? = preferences.getString("tree_uri", null)?.let(Uri::parse)
    fun isConnected(): Boolean {
        val tree = workspaceUri() ?: return false
        return resolver.persistedUriPermissions.any { permission ->
            permission.uri == tree && permission.isReadPermission && permission.isWritePermission
        }
    }

    fun workspaceLabel(): String {
        val tree = workspaceUri() ?: return "No workspace selected"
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
        ToolDefinition("list_files", "List files and directories in the connected workspace. Call this first for any workspace question. Use an empty path for the root.", schema("path" to "string")),
        ToolDefinition("read_file", "Read a UTF-8 text file inside the selected workspace, up to 256 KiB.", schema("path" to "string", required = true)),
        ToolDefinition("write_file", "Create or replace a UTF-8 text file inside the selected workspace. Parent directories are created.", schema("path" to "string", "content" to "string", required = true)),
        ToolDefinition("append_file", "Append UTF-8 text to a file inside the selected workspace, creating it if needed.", schema("path" to "string", "content" to "string", required = true)),
        ToolDefinition("delete_file", "Delete a file or directory inside the selected workspace. The workspace root cannot be deleted.", schema("path" to "string", required = true)),
    )

    fun execute(name: String, args: JSONObject): String = try {
        val result = when (name) {
            "list_files" -> list(args.optString("path"))
            "read_file" -> read(args.getString("path"))
            "write_file" -> write(args.getString("path"), args.getString("content"), false)
            "append_file" -> write(args.getString("path"), args.getString("content"), true)
            "delete_file" -> delete(args.getString("path"))
            else -> JSONObject().put("success", false).put("error", "Unknown workspace tool: $name")
        }
        result.toString()
    } catch (error: Exception) {
        JSONObject().put("success", false).put("error", error.message ?: "Workspace operation failed").toString()
    }

    private fun root(): Uri {
        val tree = workspaceUri() ?: throw IllegalStateException("Select a workspace folder before using file tools")
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    }

    private fun list(path: String): JSONObject {
        val safePath = PathRules.validate(path)
        val directory = resolve(safePath, false)
        if (!isDirectory(directory)) throw IllegalArgumentException("Not a directory: $safePath")
        val files = JSONArray()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory))
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            while (cursor.moveToNext() && files.length() < MAX_LIST) {
                val name = cursor.getString(1) ?: "unnamed"
                val directoryEntry = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                files.put(JSONObject().put("name", name).put("path", if (safePath.isEmpty()) name else "$safePath/$name").put("type", if (directoryEntry) "directory" else "file"))
            }
        } ?: throw IllegalStateException("Workspace provider could not list this folder")
        return JSONObject().put("success", true).put("path", safePath).put("files", files).put("truncated", files.length() >= MAX_LIST)
    }

    private fun read(path: String): JSONObject {
        val safePath = PathRules.validate(path, false)
        val file = resolve(safePath, false)
        if (isDirectory(file)) throw IllegalArgumentException("Cannot read a directory")
        val output = ByteArrayOutputStream()
        resolver.openInputStream(file)?.use { input ->
            val buffer = ByteArray(8192)
            while (output.size() <= MAX_READ) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        } ?: throw IllegalStateException("Cannot open file")
        val bytes = output.toByteArray()
        if (bytes.size > MAX_READ) throw IllegalArgumentException("File exceeds the 256 KiB tool limit")
        return JSONObject().put("success", true).put("path", safePath).put("content", String(bytes, Charsets.UTF_8))
    }

    private fun write(path: String, content: String, append: Boolean): JSONObject {
        val safePath = PathRules.validate(path, false)
        if (content.toByteArray(Charsets.UTF_8).size > MAX_WRITE) throw IllegalArgumentException("Content exceeds the 1 MiB tool limit")
        val parts = safePath.split('/')
        val parent = if (parts.size == 1) root() else resolve(parts.dropLast(1).joinToString("/"), true)
        if (!isDirectory(parent)) throw IllegalArgumentException("Parent is not a directory")
        var file = findChild(parent, parts.last())
        if (file == null) file = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", parts.last())
            ?: throw IllegalStateException("Could not create file")
        if (isDirectory(file)) throw IllegalArgumentException("Cannot write to a directory")
        resolver.openOutputStream(file, if (append) "wa" else "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(content) }
            ?: throw IllegalStateException("Could not open file for writing")
        return JSONObject().put("success", true).put("path", safePath).put("bytes", content.toByteArray(Charsets.UTF_8).size).put("appended", append)
    }

    private fun delete(path: String): JSONObject {
        val safePath = PathRules.validate(path, false)
        val file = resolve(safePath, false)
        if (!DocumentsContract.deleteDocument(resolver, file)) throw IllegalStateException("The document provider refused deletion")
        return JSONObject().put("success", true).put("deleted", safePath)
    }

    private fun resolve(path: String, createDirectories: Boolean): Uri {
        var current = root()
        if (path.isEmpty()) return current
        path.split('/').forEach { segment ->
            val child = findChild(current, segment)
            current = when {
                child != null -> child
                createDirectories -> DocumentsContract.createDocument(resolver, current, DocumentsContract.Document.MIME_TYPE_DIR, segment)
                    ?: throw IllegalStateException("Could not create directory: $segment")
                else -> throw IllegalArgumentException("Path not found: $path")
            }
        }
        return current
    }

    private fun findChild(parent: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0))
            }
        }
        return null
    }

    private fun isDirectory(uri: Uri): Boolean = resolver.getType(uri) == DocumentsContract.Document.MIME_TYPE_DIR

    private fun schema(vararg properties: Pair<String, String>, required: Boolean = false): JSONObject {
        val values = JSONObject()
        val names = mutableListOf<String>()
        properties.forEach { (name, type) -> values.put(name, JSONObject().put("type", type)); names.add(name) }
        val result = JSONObject().put("type", "object").put("properties", values).put("additionalProperties", false)
        if (required) result.put("required", JSONArray(names))
        return result
    }

    companion object {
        private const val MAX_READ = 256 * 1024
        private const val MAX_WRITE = 1024 * 1024
        private const val MAX_LIST = 200
    }
}
