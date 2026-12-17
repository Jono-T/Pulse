package com.example

import com.example.security.CryptoPrimitives
import com.example.security.PasswordStrengthEvaluator
import com.example.security.RecoveryCodeUtil
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class CryptoPrimitivesTest {

    @Test
    fun `hkdfSha256 is deterministic and context-separated`() {
        val ikm = ByteArray(32) { it.toByte() }
        val k1 = CryptoPrimitives.hkdfSha256(ikm, "salt".toByteArray(), "pulse-db-v1".toByteArray(), 32)
        val k2 = CryptoPrimitives.hkdfSha256(ikm, "salt".toByteArray(), "pulse-db-v1".toByteArray(), 32)
        val k3 = CryptoPrimitives.hkdfSha256(ikm, "salt".toByteArray(), "pulse-photo-v1".toByteArray(), 32)

        assertArrayEquals(k1, k2)
        assertFalse(k1.contentEquals(k3))
        assertEquals(32, k1.size)
    }

    @Test
    fun `toRawSqlCipherKeyBytes produces x-quoted 64 hex chars`() {
        val key = ByteArray(32) { i -> (0xA0 + (i % 16)).toByte() }
        val raw = String(CryptoPrimitives.toRawSqlCipherKeyBytes(key), Charsets.US_ASCII)
        assertEquals(67, raw.length)
        assertTrue(raw.startsWith("x'"))
        assertTrue(raw.endsWith("'"))
        assertTrue(raw.substring(2, 66).all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `aesGcmEncrypt and decrypt verifies AAD`() {
        val key = CryptoPrimitives.randomBytes(32)
        val msg = "vault secret payload".toByteArray()
        val aad = "entry-1:photo-1".toByteArray()
        val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(key, msg, aad)

        val pt = CryptoPrimitives.aesGcmDecrypt(key, iv, ct, aad)
        assertArrayEquals(msg, pt)

        assertThrows(AEADBadTagException::class.java) {
            CryptoPrimitives.aesGcmDecrypt(key, iv, ct, "entry-1:photo-2".toByteArray())
        }
    }

    @Test
    fun `recovery code generation has 32 unambiguous chars grouped by 4`() {
        val code = RecoveryCodeUtil.generateRecoveryCode()
        val normalized = RecoveryCodeUtil.normalizeCode(code)
        assertEquals(32, normalized.length)
        assertEquals(39, code.length) // 32 chars + 7 hyphens
        assertFalse(normalized.contains('0'))
        assertFalse(normalized.contains('O'))
        assertFalse(normalized.contains('1'))
        assertFalse(normalized.contains('I'))
    }

    @Test
    fun `password strength evaluator scores weak vs strong passphrases`() {
        assertEquals(0, PasswordStrengthEvaluator.evaluate("password123").score)
        assertEquals(0, PasswordStrengthEvaluator.evaluate("12345678").score)
        assertTrue(PasswordStrengthEvaluator.evaluate("Correct-Horse!92-Battery").score >= 3)
    }
}
