package com.curseyoubuild.sdk.internal

import android.content.Context
import com.curseyoubuild.protocol.CybProtocol
import java.security.SecureRandom

/**
 * Stores the pairing token in app-private preferences.
 *
 * The token is a 32-byte random value rendered as hex; it is rotated on every successful pairing
 * and on `unpair`, so an old client cannot come back after the developer revoked access.
 */
internal class CybTokenStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val random = SecureRandom()

    fun token(): String? = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotEmpty() }

    fun isPaired(): Boolean = token() != null

    fun issue(keyId: String? = null): String {
        val bytes = ByteArray(CybProtocol.TOKEN_BYTES)
        random.nextBytes(bytes)
        val token = bytes.toHex()
        val editor = prefs.edit().putString(KEY_TOKEN, token)
        if (keyId != null) editor.putString(KEY_KEY_ID, keyId) else editor.remove(KEY_KEY_ID)
        editor.apply()
        return token
    }

    /** The key id the current token was issued for; null for a PIN-issued token. */
    fun pairedKeyId(): String? = prefs.getString(KEY_KEY_ID, null)?.takeIf { it.isNotEmpty() }

    fun revoke() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_KEY_ID).apply()
    }

    /** Constant-time comparison so a wrong token cannot be recovered by timing. */
    fun matches(candidate: String?): Boolean {
        val expected = token() ?: return false
        val given = candidate ?: return false
        if (expected.length != given.length) return false
        var diff = 0
        for (i in expected.indices) {
            diff = diff or (expected[i].code xor given[i].code)
        }
        return diff == 0
    }

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (byte in this) {
            val value = byte.toInt() and 0xFF
            out.append(HEX[value shr 4])
            out.append(HEX[value and 0x0F])
        }
        return out.toString()
    }

    private companion object {
        const val PREFS_NAME = "com.curseyoubuild.sdk.pairing"
        const val KEY_TOKEN = "token"
        const val KEY_KEY_ID = "key_id"
        val HEX = "0123456789abcdef".toCharArray()
    }
}
