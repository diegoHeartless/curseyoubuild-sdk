package com.curseyoubuild.sdk.internal.tools

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.ToolResult
import java.io.File

/** `prefs.*`, `db.*` and `files.*` — reading the app's own persisted state. */
internal class DataTools(private val installation: CybInstallation) {

    private val context: Context = installation.context
    private val sandbox = FileSandbox(context)

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.PREFS_LIST -> listPrefs(args)
        ToolCatalog.Names.PREFS_GET -> getPref(args)
        ToolCatalog.Names.DB_TABLES -> listTables(args)
        ToolCatalog.Names.DB_QUERY -> queryDb(args)
        ToolCatalog.Names.FILES_LIST -> listFiles(args)
        ToolCatalog.Names.FILES_READ -> readFile(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled data tool '$name'")
    }

    // ---- prefs ----------------------------------------------------------

    private fun listPrefs(args: ToolArgs): ToolResult {
        val only = args.string("name")
        val includeValues = args.bool("include_values", true)
        val includeSystem = args.bool("include_system", false)

        val files = prefsDirectory().listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.map { it.name.removeSuffix(".xml") }
            ?.filter { only == null || it == only }
            ?.filter { includeSystem || !it.startsWith("android.") }
            ?.sorted()
            ?: throw CybToolException(CybError.TOOL_FAILED, "cannot read the shared_prefs directory")

        if (only != null && files.isEmpty()) {
            throw CybToolException(CybError.NOT_FOUND, "no SharedPreferences file named '$only'")
        }

        val entries = files.map { name ->
            val map = linkedMapOf<String, Any?>("name" to name)
            if (includeValues) {
                val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                map["values"] = prefs.all.mapValues { (_, value) -> jsonValue(value) }
                map["count"] = prefs.all.size
            }
            map
        }

        return ToolResult(linkedMapOf("count" to entries.size, "files" to entries))
    }

    private fun getPref(args: ToolArgs): ToolResult {
        val name = args.requiredString("name")
        val key = args.requiredString("key")
        val prefs = try {
            context.getSharedPreferences(name, Context.MODE_PRIVATE)
        } catch (e: Exception) {
            throw CybToolException(CybError.TOOL_FAILED, "cannot open SharedPreferences '$name': ${e.message}")
        }
        val all = prefs.all
        if (!all.containsKey(key)) {
            throw CybToolException(
                CybError.NOT_FOUND,
                "preference '$name' has no key '$key'; known keys: ${all.keys.sorted().take(20).joinToString(", ")}",
            )
        }
        return ToolResult(
            linkedMapOf(
                "name" to name,
                "key" to key,
                "value" to jsonValue(all[key]),
                "type" to (all[key]?.javaClass?.simpleName ?: "null"),
            ),
        )
    }

    private fun prefsDirectory(): File = File(context.applicationInfo.dataDir, "shared_prefs")

    private fun jsonValue(value: Any?): Any? = when (value) {
        null -> null
        is String, is Boolean, is Int, is Long, is Double, is Float -> value
        is Set<*> -> value.map { it?.toString() }
        is Array<*> -> value.map { it?.toString() }
        else -> value.toString()
    }

    // ---- databases ------------------------------------------------------

    private fun listTables(args: ToolArgs): ToolResult {
        val name = args.string("database")
        return withDatabase(name) { db, file ->
            val tables = query(db, "SELECT name, type, sql FROM sqlite_master WHERE type IN ('table','view') ORDER BY name", emptyList(), 200)
            val rows = tables.map { row ->
                val table = row["name"] as? String
                linkedMapOf<String, Any?>(
                    "name" to table,
                    "type" to row["type"],
                    "sql" to row["sql"],
                    "rows" to runCatching { countRows(db, table) }.getOrNull(),
                )
            }
            ToolResult(
                linkedMapOf(
                    "database" to file.absolutePath,
                    "count" to rows.size,
                    "tables" to rows,
                ),
            )
        }
    }

    private fun queryDb(args: ToolArgs): ToolResult {
        val sql = SqlGuard.validate(args.requiredString("sql"))
        val limit = args.int("limit", 100).coerceIn(1, 1000)
        val bindArgs = args.rawList("args")?.map { render(it) } ?: emptyList()
        val name = args.string("database")

        return withDatabase(name) { db, file ->
            val started = System.currentTimeMillis()
            val rows = query(db, SqlGuard.withLimit(sql, limit), bindArgs, limit)
            ToolResult(
                linkedMapOf(
                    "database" to file.absolutePath,
                    "sql" to sql,
                    "row_count" to rows.size,
                    "rows" to rows,
                    "elapsed_ms" to (System.currentTimeMillis() - started),
                    "truncated" to (rows.size >= limit),
                ),
            )
        }
    }

    private fun countRows(db: SQLiteDatabase, table: String?): Int? {
        if (table == null) return null
        val safe = table.replace("\"", "\"\"")
        db.rawQuery("SELECT COUNT(*) FROM \"$safe\"", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else null
        }
    }

    private fun query(
        db: SQLiteDatabase,
        sql: String,
        bindArgs: List<String?>,
        limit: Int,
    ): List<Map<String, Any?>> {
        val args = if (bindArgs.isEmpty()) null else bindArgs.toTypedArray()
        val cursor = try {
            db.rawQuery(sql, args)
        } catch (e: Exception) {
            throw CybToolException(CybError.TOOL_FAILED, "query failed: ${e.message}")
        }
        cursor.use { c ->
            val columns = c.columnNames
            val rows = ArrayList<Map<String, Any?>>(minOf(c.count, limit))
            while (c.moveToNext() && rows.size < limit) {
                val row = LinkedHashMap<String, Any?>(columns.size)
                for (i in columns.indices) {
                    row[columns[i]] = when (c.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> null
                        android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        android.database.Cursor.FIELD_TYPE_BLOB -> "<blob ${c.getBlob(i)?.size ?: 0} bytes>"
                        else -> c.getString(i)
                    }
                }
                rows.add(row)
            }
            return rows
        }
    }

    /** Opens an app database read-only; `default` picks the only database when there is exactly one. */
    private fun withDatabase(name: String?, block: (SQLiteDatabase, File) -> ToolResult): ToolResult {
        val file = resolveDatabaseFile(name)
        if (!file.exists()) {
            throw CybToolException(CybError.NOT_FOUND, "database '${file.name}' does not exist")
        }
        val db = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (e: Exception) {
            throw CybToolException(CybError.TOOL_FAILED, "cannot open database '${file.name}': ${e.message}")
        }
        return db.use { block(it, file) }
    }

    private fun resolveDatabaseFile(name: String?): File {
        val directory = databasesDirectory()
        if (name == null || name == "default") {
            val candidates = directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".db") && !it.name.endsWith("-journal") }
                ?.sortedBy { it.name }
                .orEmpty()
            return when (candidates.size) {
                0 -> throw CybToolException(
                    CybError.NOT_FOUND,
                    "no databases in ${directory.absolutePath}; pass `database` explicitly",
                )

                1 -> candidates.first()
                else -> {
                    val named = candidates.firstOrNull { it.name == installation.packageName + ".db" }
                    named ?: throw CybToolException(
                        CybError.INVALID_ARGS,
                        "several databases exist (${candidates.joinToString(", ") { it.name }}); " +
                            "pass `database` explicitly",
                    )
                }
            }
        }

        if (name.contains('/') || name.contains('\\') || name.contains("..")) {
            throw CybToolException(CybError.FORBIDDEN, "`database` must be a file name without a path")
        }
        val file = File(directory, name).canonicalFile
        if (!file.path.startsWith(directory.canonicalFile.path + File.separator)) {
            throw CybToolException(CybError.FORBIDDEN, "`database` escapes the databases directory")
        }
        return file
    }

    private fun databasesDirectory(): File {
        val fromContext = context.getDatabasePath("placeholder.db").parentFile
        return fromContext ?: File(context.applicationInfo.dataDir, "databases")
    }

    private fun render(value: Any?): String? = when (value) {
        null -> null
        is String -> value
        is Boolean -> if (value) "1" else "0"
        else -> value.toString()
    }

    // ---- files ----------------------------------------------------------

    private fun listFiles(args: ToolArgs): ToolResult {
        val result = sandbox.list(
            path = args.string("path"),
            recursive = args.bool("recursive", false),
            limit = args.int("limit", 200).coerceIn(1, 2000),
        )
        return ToolResult(result)
    }

    private fun readFile(args: ToolArgs): ToolResult {
        val asBase64 = when (val asFormat = args.string("as")) {
            null -> false
            "text" -> false
            "base64" -> true
            else -> throw args.invalid("as", "'$asFormat' is not one of text, base64")
        }
        return ToolResult(
            sandbox.read(
                path = args.requiredString("path"),
                maxBytes = args.int("max_bytes", 262_144),
                asBase64 = asBase64,
            ),
        )
    }
}
