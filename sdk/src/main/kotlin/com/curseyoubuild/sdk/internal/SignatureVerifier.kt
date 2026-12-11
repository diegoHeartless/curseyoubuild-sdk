package com.curseyoubuild.sdk.internal

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * ECDSA P-256 signature verification, `java.security` only.
 *
 * P-256 rather than Ed25519 because `Signature.getInstance("Ed25519")` is only reliably present from
 * API 28 (via Conscrypt) while P-256 exists on every API level this SDK supports. Every method is
 * fail-closed: an unknown curve, a malformed key or a malformed DER signature is a denial, and no
 * exception text reaches the caller.
 */
internal object SignatureVerifier {

    private const val ALGORITHM = "SHA256withECDSA"
    private const val KEY_ALGORITHM = "EC"
    private const val P256_FIELD_BITS = 256

    /** False on a JVM/device without ECDSA; the server then refuses to start signature pairing. */
    fun supported(): Boolean = runCatching {
        Signature.getInstance(ALGORITHM)
        KeyFactory.getInstance(KEY_ALGORITHM)
        true
    }.getOrDefault(false)

    /**
     * True when [signature] (DER-encoded ECDSA) is a valid signature of [message] by [publicKey]
     * (X.509 SubjectPublicKeyInfo). Any error means false.
     */
    fun verify(publicKey: ByteArray?, message: ByteArray, signature: ByteArray?): Boolean {
        if (publicKey == null || publicKey.isEmpty()) return false
        if (signature == null || signature.isEmpty()) return false
        return runCatching {
            val key = KeyFactory.getInstance(KEY_ALGORITHM)
                .generatePublic(X509EncodedKeySpec(publicKey))
            if (!isP256(key)) return false
            Signature.getInstance(ALGORITHM).run {
                initVerify(key)
                update(message)
                verify(signature)
            }
        }.getOrDefault(false)
    }

    /** Checks the curve; a wrong curve would never verify a P-256 signature anyway. */
    private fun isP256(key: PublicKey): Boolean {
        val params = (key as? ECPublicKey)?.params ?: return false
        return params.curve.field.fieldSize == P256_FIELD_BITS
    }
}
