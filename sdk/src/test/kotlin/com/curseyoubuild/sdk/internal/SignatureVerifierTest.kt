package com.curseyoubuild.sdk.internal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class SignatureVerifierTest {

    private val message = "curseyoubuild/v1/pair\nLPJNul-wow4\nnonce".toByteArray(Charsets.UTF_8)

    private fun p256(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun sign(keyPair: KeyPair, payload: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private)
            update(payload)
            sign()
        }

    @Test
    fun `a valid signature verifies`() {
        val pair = p256()

        assertTrue(SignatureVerifier.supported())
        assertTrue(SignatureVerifier.verify(pair.public.encoded, message, sign(pair, message)))
    }

    @Test
    fun `a tampered message does not verify`() {
        val pair = p256()
        val signature = sign(pair, message)

        assertFalse(SignatureVerifier.verify(pair.public.encoded, message + "!".toByteArray(), signature))
    }

    @Test
    fun `another key does not verify`() {
        val signature = sign(p256(), message)

        assertFalse(SignatureVerifier.verify(p256().public.encoded, message, signature))
    }

    @Test
    fun `malformed input is a denial, not an exception`() {
        val pair = p256()

        assertFalse(SignatureVerifier.verify(pair.public.encoded, message, byteArrayOf(1, 2, 3)))
        assertFalse(SignatureVerifier.verify(ByteArray(64) { it.toByte() }, message, sign(pair, message)))
        assertFalse(SignatureVerifier.verify(null, message, sign(pair, message)))
        assertFalse(SignatureVerifier.verify(pair.public.encoded, message, null))
        assertFalse(SignatureVerifier.verify(pair.public.encoded, message, ByteArray(0)))
    }
}
