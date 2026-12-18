package com.example

import com.example.security.KeyHierarchy
import com.example.security.RecoveryCodeUtil
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyHierarchyTest {

    private val secret = ByteArray(32) { it.toByte() }
    private val installSalt = ByteArray(16) { (0x10 + it).toByte() }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Test
    fun `derivation labels are frozen (known-answer vectors)`() {
        // Vectors computed independently with RFC 5869 HKDF-SHA256. If these change, every
        // existing vault's database and photos become unreadable.
        val master = KeyHierarchy.deriveMasterKey(secret, installSalt)
        assertEquals("73a38bd2ba921d12fee8fb72b3b824aa28743ce5232b22fd6bfd49b0ab59463a", master.hex())
        assertEquals("f2077f1fc5ad2d9d10b0533a915d4edf3acc81a0ae42c9350553809e13645313", KeyHierarchy.deriveDbKey(master).hex())
        assertEquals("22f97729c73380b7e7ea4e1d8d68f3da4bf1b6b673ddc0d6f2ded5d33579a77e", KeyHierarchy.derivePhotoWrapKey(master).hex())
    }

    @Test
    fun `db raw key is SQLCipher x-quoted hex of the HKDF db key`() {
        val master = KeyHierarchy.deriveMasterKey(secret, installSalt)
        val raw = String(KeyHierarchy.deriveDbRawHexKey(master), Charsets.US_ASCII)
        assertEquals("x'f2077f1fc5ad2d9d10b0533a915d4edf3acc81a0ae42c9350553809e13645313'", raw)
    }

    @Test
    fun `master key depends on install salt`() {
        val a = KeyHierarchy.deriveMasterKey(secret, installSalt)
        val b = KeyHierarchy.deriveMasterKey(secret, ByteArray(16) { 7 })
        assertFalse(a.contentEquals(b))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `master key rejects short secrets`() {
        KeyHierarchy.deriveMasterKey(ByteArray(16), installSalt)
    }

    @Test
    fun `recovery key round-trips and tolerates formatting`() {
        val code = RecoveryCodeUtil.generateRecoveryCode()
        val salt = KeyHierarchy.newRecoverySalt()
        val blob = KeyHierarchy.wrapWithRecoveryCode(secret, code, salt)

        assertArrayEquals(secret, KeyHierarchy.unwrapWithRecoveryCode(blob, code, salt))
        val sloppy = " " + code.lowercase().replace("-", "") + "\n"
        assertArrayEquals(secret, KeyHierarchy.unwrapWithRecoveryCode(blob, sloppy, salt))
    }

    @Test
    fun `wrong recovery key, salt or tampered blob fails closed`() {
        val code = RecoveryCodeUtil.generateRecoveryCode()
        val salt = KeyHierarchy.newRecoverySalt()
        val blob = KeyHierarchy.wrapWithRecoveryCode(secret, code, salt)

        assertNull(KeyHierarchy.unwrapWithRecoveryCode(blob, RecoveryCodeUtil.generateRecoveryCode(), salt))
        assertNull(KeyHierarchy.unwrapWithRecoveryCode(blob, code, KeyHierarchy.newRecoverySalt()))
        assertNull(KeyHierarchy.unwrapWithRecoveryCode(blob, "ABCD-EFGH", salt))
        val tampered = blob.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull(KeyHierarchy.unwrapWithRecoveryCode(tampered, code, salt))
        assertNull(KeyHierarchy.unwrapWithRecoveryCode(ByteArray(10), code, salt))
    }

    @Test
    fun `recovery blobs are randomized per wrap`() {
        val code = RecoveryCodeUtil.generateRecoveryCode()
        val salt = KeyHierarchy.newRecoverySalt()
        val a = KeyHierarchy.wrapWithRecoveryCode(secret, code, salt)
        val b = KeyHierarchy.wrapWithRecoveryCode(secret, code, salt)
        assertFalse(a.contentEquals(b))
        assertNotNull(KeyHierarchy.unwrapWithRecoveryCode(b, code, salt))
    }

    @Test
    fun `recovery backoff escalates`() {
        assertEquals(0L, KeyHierarchy.recoveryBackoffSeconds(2))
        assertEquals(10L, KeyHierarchy.recoveryBackoffSeconds(3))
        assertEquals(300L, KeyHierarchy.recoveryBackoffSeconds(9))
        assertTrue(KeyHierarchy.recoveryBackoffSeconds(5) > KeyHierarchy.recoveryBackoffSeconds(4))
    }
}
