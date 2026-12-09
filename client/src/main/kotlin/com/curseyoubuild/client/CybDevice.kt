package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybProtocol

/** One running SDK instance discovered on the loopback interface. */
data class CybDevice(
    val packageName: String,
    val label: String?,
    val port: Int,
    val paired: Boolean,
    val pairingActive: Boolean,
    val deviceModel: String? = null,
    val appVersionName: String? = null,
    val deviceSdk: Int? = null,
    val toolCount: Int = 0,
) {
    val endpoint: String get() = "http://${CybProtocol.LOOPBACK_HOST}:$port"

    /** Human-readable one-liner for pickers and logs. */
    fun describe(): String = buildString {
        append(label ?: packageName)
        append(" (").append(packageName).append(')')
        append(" on port ").append(port)
        if (deviceModel != null) append(" — ").append(deviceModel)
        append(if (paired) " [paired]" else " [not paired]")
    }
}
