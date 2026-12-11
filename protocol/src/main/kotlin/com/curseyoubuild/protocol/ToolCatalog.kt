package com.curseyoubuild.protocol

/**
 * A single tool exposed over MCP (`tools/list` entry) and the REST alias.
 *
 * [inputSchema] is a JSON Schema object as described by MCP.
 */
data class ToolSpec(
    val name: String,
    val title: String,
    val description: String,
    val inputSchema: Map<String, Any?>,
    val readOnly: Boolean = true,
) {
    fun toJson(): Map<String, Any?> = mapOf(
        "name" to name,
        "title" to title,
        "description" to description,
        "inputSchema" to inputSchema,
        "annotations" to mapOf("readOnlyHint" to readOnly),
    )
}

/**
 * The complete tool surface. Shared by the SDK (to build `tools/list`) and the client
 * (to build model-facing tool descriptors without a round trip).
 */
object ToolCatalog {

    object Names {
        const val APP_INFO = "app.info"
        const val APP_STATE = "app.state"
        const val APP_OPEN = "app.open"
        const val APP_RESTART = "app.restart"

        const val UI_TREE = "ui.tree"
        const val UI_FIND = "ui.find"
        const val UI_SCREENSHOT = "ui.screenshot"

        const val INPUT_TAP = "input.tap"
        const val INPUT_TYPE = "input.type"
        const val INPUT_KEY = "input.key"
        const val WAIT_FOR = "wait.for"

        const val LOG_QUERY = "log.query"
        const val LOG_CLEAR = "log.clear"

        const val CRASH_LIST = "crash.list"
        const val STALL_LIST = "stall.list"
        const val NETWORK_LIST = "network.list"

        const val PREFS_LIST = "prefs.list"
        const val PREFS_GET = "prefs.get"

        const val DB_TABLES = "db.tables"
        const val DB_QUERY = "db.query"

        const val FILES_LIST = "files.list"
        const val FILES_READ = "files.read"

        const val CHECKS_LIST = "checks.list"
        const val CHECKS_RUN = "checks.run"

        const val HEALTH = "health"
        const val AUTH_WHOAMI = "auth.whoami"
        const val RESET = "reset"
    }

    // ---- schema helpers -------------------------------------------------

    private fun obj(
        description: String,
        required: List<String> = emptyList(),
        properties: Map<String, Map<String, Any?>> = emptyMap(),
        additional: Boolean = false,
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "type" to "object",
        "description" to description,
        "properties" to properties,
    ).also {
        if (required.isNotEmpty()) it["required"] = required
        it["additionalProperties"] = additional
    }

    private fun str(description: String, vararg enum: String): Map<String, Any?> = linkedMapOf<String, Any?>(
        "type" to "string",
        "description" to description,
    ).also { if (enum.isNotEmpty()) it["enum"] = enum.toList() }

    private fun int(description: String, default: Int? = null, min: Int? = null, max: Int? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "integer", "description" to description).also {
            if (default != null) it["default"] = default
            if (min != null) it["minimum"] = min
            if (max != null) it["maximum"] = max
        }

    private fun num(description: String): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "number", "description" to description)

    private fun bool(description: String, default: Boolean): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "boolean", "description" to description, "default" to default)

    private fun arr(description: String, items: Map<String, Any?>, default: List<String>? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("type" to "array", "description" to description, "items" to items).also {
            if (default != null) it["default"] = default
        }

    private fun objectProp(description: String, properties: Map<String, Map<String, Any?>>): Map<String, Any?> =
        obj(description, properties = properties)

    /** Selector used by `ui.find`, `input.tap`, `input.type` and `input.key`. */
    val SELECTOR_SCHEMA: Map<String, Any?> = objectProp(
        "Matches widgets by id, text, content description, tag or class. " +
            "All provided criteria must match; `index` picks among matches.",
        linkedMapOf(
            "id" to str("View id without the package prefix, e.g. `submit` or `R.id.submit`."),
            "text" to str("Exact visible text."),
            "text_contains" to str("Case-insensitive substring of the visible text."),
            "content_desc" to str("Content description (accessibility label)."),
            "tag" to str("View tag."),
            "class" to str("View class name; suffix match is accepted, e.g. `Button`."),
            "clickable" to bool("Only widgets that accept taps.", false),
            "enabled" to bool("Only enabled widgets.", false),
            "index" to int("Zero-based index among the matches.", 0, 0),
        ),
    )

    // ---- catalog --------------------------------------------------------

    val ALL: List<ToolSpec> = listOf(
        ToolSpec(
            Names.HEALTH,
            "Health",
            "Liveness probe. Reports the package, protocol version, pairing state and whether the " +
                "server accepts tool calls. Answers without a token.",
            obj("No arguments."),
        ),
        ToolSpec(
            Names.AUTH_WHOAMI,
            "Who am I",
            "Reports which credential the current token was issued for: the key id used to pair (null " +
                "in PIN mode), the auth mode of this build and the pairing state.",
            obj("No arguments."),
        ),
        ToolSpec(
            Names.APP_INFO,
            "App info",
            "Build and process identity of the host app: package, version name/code, debug flag, " +
                "SDK level, ABI, process name and pid.",
            obj("No arguments."),
        ),
        ToolSpec(
            Names.APP_STATE,
            "App state",
            "Snapshot of what the app is doing right now: resumed activity or current screen, " +
                "fragments/dialogs, whether the main thread is blocked, recent crashes, and optionally " +
                "a trimmed UI tree and the tail of the log buffer. Start here after `checks.run` fails.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "include_tree" to bool("Embed a depth-limited UI tree.", false),
                    "tree_max_depth" to int("Depth limit for the embedded tree.", 6, 1, 32),
                    "include_logs" to bool("Embed the tail of the log buffer.", true),
                    "log_limit" to int("Number of log entries to embed.", 20, 0, 500),
                ),
            ),
        ),
        ToolSpec(
            Names.UI_TREE,
            "UI tree",
            "Hierarchical snapshot of the current screen (View hierarchy, or Compose semantics when " +
                "the screen is Compose-only). Each node carries id, class, text, content description, " +
                "clickable/enabled state and bounds in screen pixels.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "source" to str("Which hierarchy to read.", "auto", "view", "compose"),
                    "max_depth" to int("Depth limit.", 12, 1, 64),
                    "max_nodes" to int("Node budget; the tree is truncated past it.", 500, 1, 5000),
                    "include_bounds" to bool("Include pixel bounds.", true),
                    "include_invisible" to bool("Include nodes with zero size or `GONE` visibility.", false),
                ),
            ),
        ),
        ToolSpec(
            Names.UI_FIND,
            "Find widgets",
            "Locates widgets matching a selector and returns their ids, text, bounds and a center point " +
                "usable with `input.tap`.",
            obj(
                "A selector is required.",
                required = listOf("selector"),
                properties = linkedMapOf(
                    "selector" to SELECTOR_SCHEMA,
                    "limit" to int("Maximum number of matches.", 10, 1, 100),
                    "source" to str("Which hierarchy to read.", "auto", "view", "compose"),
                ),
            ),
        ),
        ToolSpec(
            Names.UI_SCREENSHOT,
            "Screenshot",
            "Captures the screen as a PNG (or JPEG) image. The image is downscaled to " +
                "`max_width`/`max_height` so it fits comfortably in a model context.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "max_width" to int("Maximum width in pixels.", 1280, 64, 4096),
                    "max_height" to int("Maximum height in pixels.", 2560, 64, 4096),
                    "format" to str("Image format.", "png", "jpeg"),
                    "quality" to int("JPEG quality, ignored for PNG.", 80, 30, 100),
                ),
            ),
        ),
        ToolSpec(
            Names.INPUT_TAP,
            "Tap",
            "Taps a widget found by `selector`, or raw screen coordinates. Prefer selectors: they " +
                "survive layout changes and report a clear error when the widget is missing.",
            obj(
                "Either `selector` or both `x` and `y` are required.",
                properties = linkedMapOf(
                    "selector" to SELECTOR_SCHEMA,
                    "x" to num("Screen X in pixels."),
                    "y" to num("Screen Y in pixels."),
                    "long_press" to bool("Hold the pointer down before releasing.", false),
                    "duration_ms" to int("Hold duration for `long_press`.", 600, 100, 10000),
                ),
            ),
            readOnly = false,
        ),
        ToolSpec(
            Names.INPUT_TYPE,
            "Type text",
            "Enters text into the focused field, or into the field matched by `selector`.",
            obj(
                "`text` is required.",
                required = listOf("text"),
                properties = linkedMapOf(
                    "text" to str("Text to enter."),
                    "selector" to SELECTOR_SCHEMA,
                    "clear" to bool("Clear the field before typing.", false),
                    "submit" to bool("Press the IME action (search/go/done) afterwards.", false),
                ),
            ),
            readOnly = false,
        ),
        ToolSpec(
            Names.INPUT_KEY,
            "Press key",
            "Sends a system key event: back, home, recents, enter, tab, escape or delete.",
            obj(
                "`key` is required.",
                required = listOf("key"),
                properties = linkedMapOf(
                    "key" to str("Key to press.", "back", "home", "recents", "enter", "tab", "escape", "delete"),
                ),
            ),
            readOnly = false,
        ),
        ToolSpec(
            Names.WAIT_FOR,
            "Wait for",
            "Polls until a condition holds: a screen/activity name, visible text, a matching widget, a " +
                "log line or main-thread idleness. Returns the elapsed time; fails on timeout.",
            obj(
                "`kind` is required.",
                required = listOf("kind"),
                properties = linkedMapOf(
                    "kind" to str("Condition to wait for.", "activity", "text", "selector", "log", "idle"),
                    "value" to str("Expected value: activity name, text, log substring; unused for `idle`."),
                    "selector" to SELECTOR_SCHEMA,
                    "timeout_ms" to int("Give up after this long.", 30000, 100, 60000),
                    "poll_ms" to int("Polling interval.", 200, 50, 5000),
                ),
            ),
        ),
        ToolSpec(
            Names.LOG_QUERY,
            "Query logs",
            "Reads the in-process log buffer written through `CybLog` (and mirrored `android.util.Log` " +
                "calls the host opts into). Supports incremental reads via `since_seq`.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "since_seq" to int("Return entries with a sequence number greater than this.", null, 0),
                    "min_level" to str("Minimum severity.", "verbose", "debug", "info", "warn", "error"),
                    "tag" to str("Exact tag match."),
                    "contains" to str("Case-insensitive substring of message or tag."),
                    "limit" to int("Maximum entries, newest last.", 200, 1, 2000),
                ),
            ),
        ),
        ToolSpec(
            Names.LOG_CLEAR,
            "Clear logs",
            "Drops every buffered log entry. Useful to isolate the logs produced by one action.",
            obj("No arguments."),
            readOnly = false,
        ),
        ToolSpec(
            Names.CRASH_LIST,
            "List crashes",
            "Crashes and uncaught exceptions captured since the app started, newest first, with stack traces.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "limit" to int("Maximum records.", 20, 1, 100),
                    "include_stacktrace" to bool("Include the formatted stack trace.", true),
                ),
            ),
        ),
        ToolSpec(
            Names.STALL_LIST,
            "List stalls",
            "Main-thread stalls (ANR-like freezes) detected by the watchdog, with the stack trace of the " +
                "blocked main thread.",
            obj(
                "No required arguments.",
                properties = linkedMapOf("limit" to int("Maximum records.", 20, 1, 100)),
            ),
        ),
        ToolSpec(
            Names.NETWORK_LIST,
            "List network calls",
            "HTTP calls recorded by the OkHttp interceptor (`CybNetwork.record`) or reported manually: " +
                "method, url, status, duration, sizes and failures.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "since_seq" to int("Return entries with a sequence number greater than this.", null, 0),
                    "url_contains" to str("Case-insensitive substring of the URL."),
                    "only_failures" to bool("Only failed calls and non-2xx responses.", false),
                    "limit" to int("Maximum entries, newest last.", 50, 1, 500),
                ),
            ),
        ),
        ToolSpec(
            Names.PREFS_LIST,
            "List prefs",
            "Lists SharedPreferences files and their key/value pairs.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "name" to str("Preference file name; all files when omitted."),
                    "include_values" to bool("Include the stored values.", true),
                    "include_system" to bool("Include framework-owned files.", false),
                ),
            ),
        ),
        ToolSpec(
            Names.PREFS_GET,
            "Read pref",
            "Reads a single SharedPreferences value.",
            obj(
                "`name` and `key` are required.",
                required = listOf("name", "key"),
                properties = linkedMapOf(
                    "name" to str("Preference file name."),
                    "key" to str("Preference key."),
                ),
            ),
        ),
        ToolSpec(
            Names.DB_TABLES,
            "List tables",
            "Lists tables and views of an app database (via `getDatabasePath`), including the statement " +
                "that created each one.",
            obj(
                "No required arguments.",
                properties = linkedMapOf("database" to str("Database file name; `default` means `<package>.db`.")),
            ),
        ),
        ToolSpec(
            Names.DB_QUERY,
            "Query database",
            "Runs a read-only SQL query (`SELECT`/`PRAGMA`/`WITH`) against an app database. " +
                "Writes, attachments and multi-statement scripts are rejected.",
            obj(
                "`sql` is required.",
                required = listOf("sql"),
                properties = linkedMapOf(
                    "sql" to str("A single read-only statement."),
                    "database" to str("Database file name; `default` means `<package>.db`."),
                    "limit" to int("Maximum rows returned.", 100, 1, 1000),
                    "args" to arr("Bind arguments for `?` placeholders.", str("Value.")),
                ),
            ),
        ),
        ToolSpec(
            Names.FILES_LIST,
            "List files",
            "Lists files under the app sandbox (`filesDir`, `cacheDir`, `noBackupFilesDir`, `databases`). " +
                "Paths outside the sandbox are rejected.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "path" to str("Path relative to `files/`, `cache/`, `no_backup/` or `databases/`.", "."),
                    "recursive" to bool("Walk into subdirectories.", false),
                    "limit" to int("Maximum entries.", 200, 1, 2000),
                ),
            ),
        ),
        ToolSpec(
            Names.FILES_READ,
            "Read file",
            "Reads a text or binary file from the app sandbox. Binary content is base64-encoded.",
            obj(
                "`path` is required.",
                required = listOf("path"),
                properties = linkedMapOf(
                    "path" to str("Path relative to `files/`, `cache/`, `no_backup/` or `databases/`."),
                    "max_bytes" to int("Read at most this many bytes.", 262144, 1, 4194304),
                    "as" to str("Decoding.", "text", "base64"),
                ),
            ),
        ),
        ToolSpec(
            Names.CHECKS_LIST,
            "List checks",
            "Lists the built-in verification checks and what each one asserts.",
            obj("No arguments."),
        ),
        ToolSpec(
            Names.CHECKS_RUN,
            "Run checks",
            "Runs verification checks and reports pass/fail with details. Defaults to every check; " +
                "use this as the last step of a change to prove the app is still healthy.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "checks" to arr("Check names to run; all checks when omitted.", str("Check name.")),
                    "fail_fast" to bool("Stop at the first failing check.", false),
                ),
            ),
        ),
        ToolSpec(
            Names.APP_OPEN,
            "Open link",
            "Fires an `ACTION_VIEW` intent with the given URI — use it to jump straight to a deep link " +
                "instead of tapping through the UI.",
            obj(
                "`uri` is required.",
                required = listOf("uri"),
                properties = linkedMapOf(
                    "uri" to str("Absolute URI to open, e.g. `app://profile/42`."),
                    "package" to str("Restrict the intent to this package."),
                    "wait_ms" to int("Wait afterwards for the new screen to settle.", 0, 0, 30000),
                ),
            ),
            readOnly = false,
        ),
        ToolSpec(
            Names.APP_RESTART,
            "Restart app",
            "Kills the process and relaunches the launcher activity, which also resets the log buffer " +
                "and recorded crashes. Use it when state is beyond repair.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "delay_ms" to int("Restart delay.", 300, 0, 10000),
                    "clear_data" to bool("Wipe the app sandbox before relaunching.", false),
                ),
            ),
            readOnly = false,
        ),
        ToolSpec(
            Names.RESET,
            "Reset recordings",
            "Clears recorded crashes, stalls, network calls and logs so the next scenario starts clean.",
            obj(
                "No required arguments.",
                properties = linkedMapOf(
                    "logs" to bool("Clear the log buffer.", true),
                    "crashes" to bool("Clear recorded crashes.", true),
                    "stalls" to bool("Clear recorded stalls.", true),
                    "network" to bool("Clear recorded network calls.", true),
                ),
            ),
            readOnly = false,
        ),
    )

    val BY_NAME: Map<String, ToolSpec> = ALL.associateBy { it.name }

    fun find(name: String): ToolSpec? = BY_NAME[name]

    fun names(): List<String> = ALL.map { it.name }

    /** `tools/list` payload. */
    fun listJson(): Map<String, Any?> = mapOf("tools" to ALL.map { it.toJson() })
}
