package app.nagisumi.kakehashi.tools

object PathRules {
    fun validate(path: String, allowRoot: Boolean = true): String {
        require(!path.startsWith('/') && !path.startsWith('\\')) { "Use a relative path inside the workspace" }
        require(!path.contains('\u0000')) { "Invalid path" }
        val normalized = path.replace('\\', '/').trim().trimEnd('/')
        val parts = normalized.split('/').filter { it.isNotBlank() }
        require(parts.none { it == "." || it == ".." }) { "Path traversal is not allowed" }
        require(parts.none { it.contains(':') }) { "Invalid path segment" }
        require(allowRoot || parts.isNotEmpty()) { "A file path is required" }
        require(normalized.length <= 500) { "Path is too long" }
        return parts.joinToString("/")
    }
}
