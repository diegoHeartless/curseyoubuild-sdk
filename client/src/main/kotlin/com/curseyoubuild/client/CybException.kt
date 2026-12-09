package com.curseyoubuild.client

/**
 * Failure raised by the client.
 *
 * [code] is the stable server-side code (`not_paired`, `invalid_pin`, `unknown_tool`, …) so a caller
 * can react to a specific condition without parsing messages; [status] is the HTTP status when the
 * failure came from the transport.
 */
class CybException(
    message: String,
    val code: String? = null,
    val status: Int = 0,
    val data: Map<String, Any?>? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {

    /** True when the device has to be paired again (`not_paired`, `unauthorized`, `pin_expired`). */
    val isAuthFailure: Boolean
        get() = code == "not_paired" || code == "unauthorized" || code == "pin_expired" || status == 401

    override fun toString(): String = "CybException(code=$code, status=$status): ${message}"
}
