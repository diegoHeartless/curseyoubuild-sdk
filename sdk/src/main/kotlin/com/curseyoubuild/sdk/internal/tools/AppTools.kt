package com.curseyoubuild.sdk.internal.tools

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.CybToolDispatcher
import com.curseyoubuild.sdk.internal.MainThread
import com.curseyoubuild.sdk.internal.ToolResult
import com.curseyoubuild.sdk.internal.ui.UiNode
import com.curseyoubuild.sdk.internal.ui.ViewTree
import java.io.File

/** `app.*` tools: identity, state, deep links and restart. */
internal class AppTools(private val installation: CybInstallation) {

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.APP_INFO -> info()
        ToolCatalog.Names.APP_STATE -> state(args)
        ToolCatalog.Names.APP_OPEN -> open(args)
        ToolCatalog.Names.APP_RESTART -> restart(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled app tool '$name'")
    }

    private fun info(): ToolResult {
        val context = installation.context
        val packageInfo = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val appInfo = context.applicationInfo

        val data = linkedMapOf<String, Any?>(
            "package" to installation.packageName,
            "label" to runCatching {
                context.packageManager.getApplicationLabel(appInfo).toString()
            }.getOrDefault(installation.packageName),
            "version_name" to packageInfo?.versionName,
            "version_code" to packageInfo?.let {
                @Suppress("DEPRECATION")
                it.versionCode
            },
            "debuggable" to ((appInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0),
            "process" to currentProcessName(),
            "pid" to Process.myPid(),
            "threads" to Thread.activeCount(),
            "installed_at" to packageInfo?.firstInstallTime,
            "updated_at" to packageInfo?.lastUpdateTime,
            "device" to linkedMapOf(
                "sdk" to Build.VERSION.SDK_INT,
                "release" to Build.VERSION.RELEASE,
                "manufacturer" to Build.MANUFACTURER,
                "model" to Build.MODEL,
                "abi" to Build.SUPPORTED_ABIS.toList(),
                "is_emulator" to isProbablyEmulator(),
            ),
            "locale" to java.util.Locale.getDefault().toLanguageTag(),
            "uptime_ms" to (System.currentTimeMillis() - installation.startedAtMs),
            "memory" to memorySnapshot(),
        )
        return ToolResult(data)
    }

    private fun state(args: ToolArgs): ToolResult {
        val activity = installation.activities.currentActivity()
        val responsive = probeMainThread()

        val data = linkedMapOf<String, Any?>(
            "screen" to installation.activities.currentScreen(),
            "foreground" to installation.activities.isForeground(),
            "last_transition_ms" to (System.currentTimeMillis() - installation.activities.lastTransitionMs()),
            "activity_history" to installation.activities.history(5),
            "main_thread" to responsive,
            "counts" to linkedMapOf(
                "logs" to installation.logs.size(),
                "crashes" to installation.crashes.count(),
                "stalls" to installation.stalls.count(),
                "network" to installation.network.count(),
            ),
            "window" to windowSnapshot(activity),
        )

        if (args.bool("include_tree", false) && activity != null) {
            val maxDepth = args.int("tree_max_depth", 6)
            val items = MainThread.run { ViewTree.collect(activity, includeInvisible = false, maxDepth = maxDepth) }
            val forest = ViewTree.buildForest(items)
            data["tree"] = forest.map { it.toJson(includeBounds = false) }
            data["tree_nodes"] = items.size
        }

        if (args.bool("include_logs", true)) {
            val limit = args.int("log_limit", 20)
            val entries = installation.logs.query(limit = limit)
            data["logs"] = entries.map { it.toJson() }
            data["log_last_seq"] = installation.logs.lastSeq()
        }

        return ToolResult(data)
    }

    private fun open(args: ToolArgs): ToolResult {
        val uri = args.requiredString("uri")
        val packageName = args.string("package")
        val waitMs = args.int("wait_ms", 0)
        val context = installation.context

        MainThread.run {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (packageName != null) intent.setPackage(packageName)
            val resolvers = context.packageManager.queryIntentActivities(intent, 0)
            if (resolvers.isEmpty()) {
                throw CybToolException(
                    CybError.NOT_SUPPORTED,
                    "no activity handles the URI '$uri'" + (packageName?.let { " inside $it" } ?: ""),
                )
            }
            context.startActivity(intent)
            resolvers.map { it.activityInfo.name }
        }.let { targets ->
            if (waitMs > 0) Thread.sleep(waitMs.coerceIn(0, 30_000).toLong())
            return ToolResult(
                linkedMapOf(
                    "opened" to uri,
                    "handled_by" to targets,
                    "screen" to installation.activities.currentScreen(),
                ),
            )
        }
    }

    private fun restart(args: ToolArgs): ToolResult {
        val delayMs = args.int("delay_ms", 300).coerceIn(0, 10_000).toLong()
        val clearData = args.bool("clear_data", false)
        val context = installation.context

        val launch = context.packageManager.getLaunchIntentForPackage(installation.packageName)
            ?: throw CybToolException(
                CybError.NOT_SUPPORTED,
                "the app has no launcher activity, so it cannot be restarted automatically",
            )
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)

        val pendingIntent = PendingIntent.getActivity(
            context,
            RESTART_REQUEST_CODE,
            launch,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = context.getSystemService(AlarmManager::class.java)
            ?: throw CybToolException(CybError.NOT_SUPPORTED, "AlarmManager is unavailable")

        val wiped = if (clearData) wipeSandbox() else emptyList()
        alarm.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pendingIntent)

        // Answer before dying so the client sees a real response instead of a reset connection.
        MainThread.postDelayed(delayMs) {
            Process.killProcess(Process.myPid())
        }

        return ToolResult(
            linkedMapOf(
                "restarting" to true,
                "delay_ms" to delayMs,
                "cleared" to wiped,
                "note" to "the process will restart; reconnect after a moment",
            ),
        )
    }

    private fun wipeSandbox(): List<String> {
        val context = installation.context
        val targets = listOf(
            "files" to context.filesDir,
            "cache" to context.cacheDir,
            "no_backup" to context.noBackupFilesDir,
            "databases" to (context.getDatabasePath("x.db").parentFile ?: File(context.applicationInfo.dataDir, "databases")),
            "shared_prefs" to File(context.applicationInfo.dataDir, "shared_prefs"),
        )
        val wiped = ArrayList<String>()
        for ((name, dir) in targets) {
            val contents = dir.listFiles() ?: continue
            if (contents.isEmpty()) continue
            contents.forEach { it.deleteRecursively() }
            wiped.add(name)
        }
        installation.logs.clear()
        return wiped
    }

    private fun probeMainThread(): Map<String, Any?> = try {
        val started = System.nanoTime()
        MainThread.run(timeoutMs = 1500) { Unit }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        linkedMapOf("responsive" to true, "latency_ms" to elapsed)
    } catch (e: CybToolException) {
        linkedMapOf(
            "responsive" to false,
            "error" to (e.message ?: "main thread is blocked"),
            "stacktrace" to Looper_stacks(),
        )
    }

    private fun Looper_stacks(): String =
        android.os.Looper.getMainLooper().thread.stackTrace.joinToString("\n") { "\tat $it" }

    private fun windowSnapshot(activity: Activity?): Map<String, Any?>? {
        val decor = activity?.window?.decorView ?: return null
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        return linkedMapOf(
            "width" to decor.width,
            "height" to decor.height,
            "x" to location[0],
            "y" to location[1],
            "density" to activity.resources.displayMetrics.density,
        )
    }

    private fun memorySnapshot(): Map<String, Any?> {
        val runtime = Runtime.getRuntime()
        return linkedMapOf(
            "heap_used_kb" to (runtime.totalMemory() - runtime.freeMemory()) / 1024,
            "heap_max_kb" to runtime.maxMemory() / 1024,
        )
    }

    private fun currentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return android.app.Application.getProcessName()
        }
        val pid = Process.myPid()
        return runCatching {
            File("/proc/$pid/cmdline").readText().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun isProbablyEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT
        return fingerprint.startsWith("generic") ||
            fingerprint.contains("emulator", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu")
    }

    private companion object {
        const val RESTART_REQUEST_CODE = 4242
    }
}
