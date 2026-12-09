package com.curseyoubuild.sdk.internal.tools

import android.content.Context
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import java.io.File
import java.io.IOException

/**
 * Confines file reads to the app sandbox.
 *
 * Paths are resolved against a small set of named roots and then verified with canonical paths, so
 * `../../../etc/hosts`, absolute paths and symlink tricks are all rejected before any I/O happens.
 */
internal class FileSandbox(private val context: Context) {

    private val roots: Map<String, File> by lazy {
        val databases = context.getDatabasePath("placeholder.db").parentFile
            ?: File(context.applicationInfo.dataDir, "databases")
        linkedMapOf(
            "files" to context.filesDir,
            "cache" to context.cacheDir,
            "no_backup" to context.noBackupFilesDir,
            "databases" to databases,
        )
    }

    fun roots(): Map<String, String> = roots.mapValues { it.value.absolutePath }

    fun resolve(path: String?): File {
        val raw = path?.replace('\\', '/')?.trim()?.takeIf { it.isNotEmpty() && it != "." } ?: "files"

        val (rootName, relative) = when {
            raw.startsWith("/") || raw.contains(":") -> throw CybToolException(
                CybError.FORBIDDEN,
                "absolute paths are not allowed; use a path like `files/reports/latest.json`",
            )
            else -> {
                val prefix = raw.substringBefore('/')
                if (roots.containsKey(prefix)) prefix to raw.substringAfter('/', "")
                else "files" to raw
            }
        }

        val root = roots.getValue(rootName).canonicalFile
        val target = if (relative.isEmpty()) root else File(root, relative).canonicalFile

        val rootPath = root.path
        if (target.path != rootPath && !target.path.startsWith(rootPath + File.separator)) {
            throw CybToolException(
                CybError.FORBIDDEN,
                "path escapes the sandbox: '$path' resolves outside $rootName/",
            )
        }
        return target
    }

    fun list(path: String?, recursive: Boolean, limit: Int): Map<String, Any?> {
        val target = resolve(path)
        if (!target.exists()) {
            throw CybToolException(CybError.NOT_FOUND, "no such path: ${display(target)}")
        }
        val entries = ArrayList<Map<String, Any?>>()
        var truncated = false

        fun visit(file: File, depth: Int) {
            if (entries.size >= limit) {
                truncated = true
                return
            }
            val item = linkedMapOf<String, Any?>(
                "name" to file.name,
                "path" to display(file),
                "type" to if (file.isDirectory) "dir" else "file",
                "size" to if (file.isFile) file.length() else null,
                "modified" to file.lastModified(),
            )
            entries.add(item)
            if (recursive && file.isDirectory && depth < 6) {
                file.listFiles()?.sortedBy { it.name }?.forEach { child -> visit(child, depth + 1) }
            }
        }

        if (target.isDirectory) {
            target.listFiles()?.sortedBy { it.name }?.forEach { visit(it, 0) } ?: throw IOException("cannot list")
        } else {
            visit(target, 0)
        }

        return linkedMapOf(
            "path" to display(target),
            "entries" to entries,
            "truncated" to truncated,
            "roots" to roots(),
        )
    }

    fun read(path: String?, maxBytes: Int, asBase64: Boolean): Map<String, Any?> {
        val target = resolve(path)
        if (!target.exists()) throw CybToolException(CybError.NOT_FOUND, "no such file: ${display(target)}")
        if (target.isDirectory) throw CybToolException(CybError.INVALID_ARGS, "${display(target)} is a directory")

        val length = target.length()
        val limit = maxBytes.coerceIn(1, MAX_READ_BYTES)
        val bytes = target.inputStream().use { stream ->
            val buffer = ByteArray(minOf(length, limit.toLong()).toInt().coerceAtLeast(1))
            var offset = 0
            while (offset < buffer.size) {
                val read = stream.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == buffer.size) buffer else buffer.copyOf(offset)
        }

        val binary = asBase64 || looksBinary(bytes)
        val payload = if (binary) {
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } else {
            String(bytes, Charsets.UTF_8)
        }

        return linkedMapOf(
            "path" to display(target),
            "size" to length,
            "read_bytes" to bytes.size,
            "truncated" to (length > bytes.size),
            "encoding" to if (binary) "base64" else "text",
            "content" to payload,
        )
    }

    private fun display(file: File): String {
        val canonical = runCatching { file.canonicalPath }.getOrElse { file.path }
        for ((name, root) in roots) {
            val rootPath = runCatching { root.canonicalPath }.getOrElse { root.path }
            if (canonical == rootPath) return name
            if (canonical.startsWith(rootPath + File.separator)) {
                return "$name/" + canonical.substring(rootPath.length + 1).replace('\\', '/')
            }
        }
        return canonical.replace('\\', '/')
    }

    private fun looksBinary(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        var suspicious = 0
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value == 0) return true
            if (value < 0x09 || (value in 0x0E..0x1F)) suspicious += 1
        }
        return suspicious > bytes.size / 10
    }

    private companion object {
        const val MAX_READ_BYTES = 4 * 1024 * 1024
    }
}
