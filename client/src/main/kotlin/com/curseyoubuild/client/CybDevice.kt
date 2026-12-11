package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybProtocol

/**
 * One running SDK instance discovered on the loopback interface.
 *
 * [packageName] and the app metadata are `null` in signature builds: `/health` deliberately stops
 * disclosing the host app once the whitelist replaces the PIN, so only the port identifies it.
 */
data class CybDevice(
    val packageName: String?,
    val label: String?,
    val port: Int,
    val paired: Boolean,
    val pairingActive: Boolean,
    val deviceModel: String? = null,
    val appVersionName: String? = null,
    val deviceSdk: Int? = null,
    val toolCount: Int = 0,
    val auth: String = CybProtocol.AUTH_PIN,
    val keyIds: List<String> = emptyList(),
) {
    val endpoint: String get() = "http://${CybProtocol.LOOPBACK_HOST}:$port"

    /** True when this build only accepts challenge–response pairing. */
    val signatureMode: Boolean get() = auth == CybProtocol.AUTH_SIGNATURE

    /** Human-readable one-liner for pickers and logs. */
    fun describe(): String = buildString {
        append(label ?: packageName ?: "unnamed app")
        packageName?.let { append(" (").append(it).append(')') }
        append(" on port ").append(port)
        deviceModel?.let { append(" — ").append(it) }
        append(if (paired) " [paired]" else " [not paired]")
        if (signatureMode) append(" auth=signature keys=").append(keyIds.size)
    }
}
