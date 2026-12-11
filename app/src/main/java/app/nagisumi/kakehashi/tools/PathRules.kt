package app.nagisumi.kakehashi.tools

/**
 * Every workspace tool path goes through here. Paths are relative to the
 * user-selected SAF tree; absolute paths, `..` traversal (including the
 * backslash form), drive/colon segments and control characters are
 * rejected before any document lookup happens.
 */
object PathRules {
    fun validate(path: String, allowRoot: Boolean = true): String {
        require(!path.startsWith('/') && !path.startsWith('\\')) {
            "Use a relative path inside the workspace"
        }
        require(path.none { it.code < 0x20 || it == '\u007f' }) { "Invalid path" }
        val normalized = path.replace('\\', '/').trim().trimEnd('/')
        val parts = normalized.split('/').filter { it.isNotBlank() }
        require(parts.none { it == "." || it == ".." }) { "Path traversal is not allowed" }
        require(parts.none { it.contains(':') }) { "Invalid path segment" }
        require(allowRoot || parts.isNotEmpty()) { "A file path is required" }
        require(normalized.length <= 500) { "Path is too long" }
        return parts.joinToString("/")
    }

    /** True when [path] is [ancestor] itself or lives underneath it. */
    fun isWithin(path: String, ancestor: String): Boolean {
        val safePath = validate(path)
        val safeAncestor = validate(ancestor)
        if (safeAncestor.isEmpty()) return true
        return safePath == safeAncestor || safePath.startsWith("$safeAncestor/")
    }
}
