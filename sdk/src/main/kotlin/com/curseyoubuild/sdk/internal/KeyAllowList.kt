package com.curseyoubuild.sdk.internal

import java.util.Base64

/**
 * Public keys the build accepts for pairing: `keyId:base64url(X.509 SubjectPublicKeyInfo)`.
 *
 * Only public material lives here, so the list may be committed, copied to `local.properties` or
 * inspected in a decompiled APK without weakening anything. Entries tolerate blank lines, `#`
 * comments and comma separation so the same text can come from a resource or a Gradle property.
 */
internal class KeyAllowList(entries: Collection<String>) {

    private val keys: Map<String, ByteArray>

    init {
        val parsed = LinkedHashMap<String, ByteArray>()
        for (entry in split(entries.joinToString("\n"))) {
            val (keyId, encoded) = parseEntry(entry) ?: continue
            parsed.putIfAbsent(keyId, encoded)
        }
        keys = parsed
    }

    fun isEmpty(): Boolean = keys.isEmpty()

    fun isNotEmpty(): Boolean = keys.isNotEmpty()

    fun size(): Int = keys.size

    /** Key ids in declaration order; identifiers, never secrets. */
    fun keyIds(): List<String> = keys.keys.toList()

    /** Public key bytes (X.509) for [keyId], or `null` when the id is not provisioned. */
    fun lookup(keyId: String): ByteArray? = keys[keyId]

    override fun toString(): String = "KeyAllowList(${keys.size} keys)"

    companion object {

        /** Splits a raw whitelist blob into trimmed entries, dropping blanks and `#` comments. */
        fun split(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            // Android collapses whitespace in string resources, so a multi-line whitelist arrives as
            // one space-separated line; base64 and key ids never contain whitespace, so it is safe.
            val text = raw.lineSequence().map { it.substringBefore('#') }.joinToString(" ")
            return text.split(',', ';', ' ', '\t', '\r', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        private fun parseEntry(entry: String): Pair<String, ByteArray>? {
            val separator = entry.indexOf(':')
            if (separator <= 0 || separator == entry.lastIndex) return null
            val keyId = entry.substring(0, separator).trim()
            if (keyId.isEmpty() || keyId.any { it.isWhitespace() }) return null
            val encoded = decodeBase64Flexible(entry.substring(separator + 1)) ?: return null
            if (encoded.isEmpty()) return null
            return keyId to encoded
        }
    }
}

/**
 * Decodes base64 in either alphabet, with or without padding.
 *
 * The whitelist uses base64url, but agents and `openssl` keep producing standard base64; accepting
 * both here removes a class of "my key does not work" support questions. It is not a security
 * boundary: a wrongly decoded blob simply fails verification.
 */
internal fun decodeBase64Flexible(text: String): ByteArray? {
    val cleaned = text.filterNot { it.isWhitespace() }
    if (cleaned.isEmpty()) return null
    val standard = cleaned.replace('-', '+').replace('_', '/')
    val unpadded = standard.trimEnd('=')
    val padded = unpadded + "=".repeat((4 - unpadded.length % 4) % 4)
    return runCatching { Base64.getDecoder().decode(padded) }.getOrNull()
}

/** Base64url without padding, the encoding used on the wire for public keys and signatures. */
internal fun encodeBase64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
