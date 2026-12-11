package com.curseyoubuild.client

import java.io.File
import java.util.Properties

/**
 * Persists pairing tokens so a device is paired once per machine.
 *
 * Tokens live in `~/.curseyoubuild/tokens.properties` with owner-only permissions. The file is a
 * plain properties file on purpose: it is a debugging tool, and a developer may want to inspect or
 * delete it by hand (`adb`-free revocation is `POST /unpair` from the client).
 *
 * Keys are `packageName:port`, so two apps (or two devices forwarded to different ports) keep
 * separate tokens.
 */
class CybTokenStore(private val file: File = defaultFile()) {

    private val lock = Any()

    fun get(device: CybDevice): String? = get(key(device))

    fun put(device: CybDevice, token: String) = put(key(device), token)

    fun remove(device: CybDevice) = remove(key(device))

    fun get(key: String): String? = synchronized(lock) {
        read()[key] as? String
    }

    fun put(key: String, token: String) = synchronized(lock) {
        val properties = read()
        properties[key] = token
        write(properties)
    }

    fun remove(key: String) = synchronized(lock) {
        val properties = read()
        if (properties.remove(key) != null) write(properties)
    }

    fun keys(): List<String> = synchronized(lock) { read().keys.map { it.toString() }.sorted() }

    fun clear() = synchronized(lock) {
        if (file.exists()) file.delete()
        Unit
    }

    private fun read(): Properties {
        val properties = Properties()
        if (!file.isFile) return properties
        runCatching { file.inputStream().use { properties.load(it) } }
        return properties
    }

    private fun write(properties: Properties) {
        val directory = file.parentFile
        if (directory != null && !directory.exists()) directory.mkdirs()
        file.outputStream().use { properties.store(it, "Curse You Build pairing tokens") }
        restrictPermissions()
    }

    private fun restrictPermissions() {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
        }
    }

    companion object {
        /**
         * `packageName:port`; signature builds hide the package, so the port identifies the device
         * there — which is still stable enough for loopback debugging.
         */
        fun key(device: CybDevice): String = "${device.packageName ?: "unknown"}:${device.port}"

        /** `~/.curseyoubuild/tokens.properties`, overridable with `-Dcurseyoubuild.home`. */
        fun defaultFile(): File {
            val home = System.getProperty("curseyoubuild.home")
                ?: (System.getProperty("user.home") ?: ".").let { "$it/.curseyoubuild" }
            return File(home, "tokens.properties")
        }
    }
}
