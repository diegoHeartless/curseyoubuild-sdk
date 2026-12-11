package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.Json
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds running SDK instances by probing the loopback port range.
 *
 * Only the app that owns the SDK can see it: the server binds `127.0.0.1`, so an agent running on
 * the same device (or in the same emulator) is the only possible caller. Nothing is broadcast and
 * nothing is scanned beyond ports [CybProtocol.PORTS].
 */
object CybDiscovery {

    private const val SERVICE_NAME = "curseyoubuild"

    /** Probes a single port; returns null when nothing answers or the answer is not an SDK. */
    fun probe(port: Int, timeoutMs: Int = 400): CybDevice? {
        val http = CybHttp("http://${CybProtocol.LOOPBACK_HOST}:$port", { null }, timeoutMs)
        val response = try {
            http.get(CybProtocol.PATH_HEALTH)
        } catch (_: CybException) {
            return null
        }
        if (response.status != 200) return null
        val json = response.jsonOrNull() ?: return null
        if (json["service"] != SERVICE_NAME) return null
        return fromHealth(json, port)
    }

    /** Scans the whole port range sequentially — cheap, but only for one or two ports of interest. */
    fun scan(ports: IntRange = CybProtocol.PORTS, timeoutMs: Int = 400): List<CybDevice> =
        ports.mapNotNull { probe(it, timeoutMs) }

    /** Scans the port range on a small thread pool so a full sweep stays under a second. */
    fun scanParallel(
        ports: IntRange = CybProtocol.PORTS,
        timeoutMs: Int = 400,
        parallelism: Int = 4,
    ): List<CybDevice> {
        if (ports.isEmpty()) return emptyList()
        val executor = Executors.newFixedThreadPool(parallelism.coerceIn(1, 8))
        try {
            val tasks = ports.map { port -> Callable { probe(port, timeoutMs) } }
            return executor.invokeAll(tasks, timeoutMs + 1000L, TimeUnit.MILLISECONDS)
                .mapNotNull { future -> runCatching { future.get() }.getOrNull() }
                .sortedBy { it.port }
        } finally {
            executor.shutdownNow()
        }
    }

    /** Builds a [CybDevice] from a `/health` payload. */
    fun fromHealth(health: Map<String, Any?>, port: Int): CybDevice = CybDevice(
        packageName = health["package"] as? String,
        label = health["label"] as? String,
        port = (health["port"] as? Number)?.toInt() ?: port,
        paired = health["paired"] == true,
        pairingActive = health["pairing_active"] == true,
        deviceModel = health["device_model"] as? String,
        appVersionName = health["app_version_name"] as? String,
        deviceSdk = (health["device_sdk"] as? Number)?.toInt(),
        toolCount = (health["tools"] as? Number)?.toInt() ?: 0,
        auth = health["auth"] as? String ?: CybProtocol.AUTH_PIN,
        keyIds = (health["keyIds"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
    )

    /** Raw `/health` payload, for diagnostics screens. */
    fun health(port: Int, timeoutMs: Int = 2000): Map<String, Any?> {
        val http = CybHttp("http://${CybProtocol.LOOPBACK_HOST}:$port", { null }, timeoutMs)
        return http.get(CybProtocol.PATH_HEALTH).requireSuccess().json()
    }

    /** Pretty-prints discovery results; handy for `adb logcat`-free debugging. */
    fun describe(devices: List<CybDevice>): String =
        if (devices.isEmpty()) {
            "no Curse You Build instance found on ${CybProtocol.PORTS.first}..${CybProtocol.PORTS.last}"
        } else {
            devices.joinToString("\n") { device ->
                "${device.describe()} tools=${device.toolCount} version=${device.appVersionName ?: "?"}"
            }
        }

    internal fun encode(device: CybDevice): String = Json.write(
        mapOf(
            "package" to device.packageName,
            "label" to device.label,
            "port" to device.port,
            "paired" to device.paired,
        ),
    )
}
