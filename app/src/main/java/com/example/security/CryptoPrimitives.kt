package com.example.security

import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.log2

object CryptoPrimitives {
    private val csprng = SecureRandom()

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { csprng.nextBytes(it) }

    fun zeroize(bytes: ByteArray?) {
        bytes?.fill(0)
    }

    fun zeroize(chars: CharArray?) {
        chars?.fill('\u0000')
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun charsToUtf8Bytes(chars: CharArray): ByteArray {
        val bb = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
        val out = ByteArray(bb.remaining())
        bb.get(out)
        if (bb.hasArray()) bb.array().fill(0)
        return out
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prkMac = Mac.getInstance("HmacSHA256")
        prkMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = prkMac.doFinal(ikm)
        val out = ByteArray(length)
        var offset = 0
        var counter = 1
        var t = ByteArray(0)
        try {
            while (offset < length) {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                t = mac.doFinal()
                val copyLen = minOf(t.size, length - offset)
                System.arraycopy(t, 0, out, offset, copyLen)
                offset += copyLen
                counter++
            }
            return out
        } finally {
            prk.fill(0)
            t.fill(0)
        }
    }

    fun recommendedArgonParallelism(): Int =
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    suspend fun deriveArgon2id(
        passwordBytes: ByteArray,
        salt: ByteArray,
        tCostIterations: Int = 3,
        mCostInKibibytes: Int = 65536,
        parallelism: Int = recommendedArgonParallelism(),
        hashLengthBytes: Int = 32
    ): ByteArray = withContext(Dispatchers.Default) {
        val argon2Kt = Argon2Kt()
        val result = argon2Kt.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = passwordBytes,
            salt = salt,
            tCostInIterations = tCostIterations,
            mCostInKibibyte = mCostInKibibytes,
            parallelism = parallelism,
            hashLengthInBytes = hashLengthBytes
        )
        result.rawHashAsByteArray().copyOf()
    }

    fun pbkdf2Sha512(passwordChars: CharArray, salt: ByteArray, iterations: Int = 210_000, keyLengthBits: Int = 256): ByteArray {
        val spec = PBEKeySpec(passwordChars, salt, iterations, keyLengthBits)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun aesGcmEncrypt(
        key: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null,
        iv: ByteArray = randomBytes(12)
    ): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        if (aad != null && aad.isNotEmpty()) cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return iv to ciphertext
    }

    fun aesGcmDecrypt(
        key: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        if (aad != null && aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun toRawSqlCipherKeyBytes(key32: ByteArray): ByteArray {
        require(key32.size == 32) { "Expected 32-byte key" }
        val hexChars = CharArray(67)
        hexChars[0] = 'x'
        hexChars[1] = '\''
        val digits = "0123456789abcdef"
        for (i in 0 until 32) {
            val b = key32[i].toInt() and 0xFF
            hexChars[2 + i * 2] = digits[b ushr 4]
            hexChars[2 + i * 2 + 1] = digits[b and 0x0F]
        }
        hexChars[66] = '\''
        val out = ByteArray(67)
        for (i in 0 until 67) out[i] = hexChars[i].code.toByte()
        hexChars.fill('\u0000')
        return out
    }

    fun intToBigEndian(value: Int): ByteArray =
        ByteBuffer.allocate(4).putInt(value).array()
}

object RecoveryCodeUtil {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // 32-char unambiguous Base32

    fun generateRecoveryCode(): String {
        val bytes = CryptoPrimitives.randomBytes(20) // 160-bit recovery secret
        return try {
            val sb = StringBuilder()
            var buffer = 0
            var bitsLeft = 0
            var count = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bitsLeft += 8
                while (bitsLeft >= 5) {
                    val index = (buffer shr (bitsLeft - 5)) and 0x1F
                    bitsLeft -= 5
                    if (count > 0 && count % 4 == 0) sb.append('-')
                    sb.append(ALPHABET[index])
                    count++
                }
            }
            sb.toString()
        } finally {
            bytes.fill(0)
        }
    }

    fun normalizeCode(input: String): String =
        input.uppercase().filter { it in ALPHABET }
}

data class PasswordStrength(
    val score: Int, // 0..4
    val label: String,
    val feedback: String,
    val entropyBits: Double
)

object PasswordStrengthEvaluator {
    private val commonWeak = setOf(
        "password", "123456", "12345678", "qwerty", "letmein", "welcome",
        "pulse", "admin", "iloveyou", "passphrase", "abcdef", "000000"
    )

    fun evaluate(password: String): PasswordStrength {
        if (password.isEmpty()) return PasswordStrength(0, "Empty", "Enter a passphrase", 0.0)
        val lower = password.lowercase()
        if (lower in commonWeak || commonWeak.any { lower == it + "1" || lower == it + "123" }) {
            return PasswordStrength(0, "Very Weak", "Avoid common dictionary passwords", 8.0)
        }
        var pool = 0
        if (password.any { it.isLowerCase() }) pool += 26
        if (password.any { it.isUpperCase() }) pool += 26
        if (password.any { it.isDigit() }) pool += 10
        if (password.any { !it.isLetterOrDigit() }) pool += 32
        val uniqueRatio = password.toSet().size.toDouble() / password.length.coerceAtLeast(1)
        var effectiveLen = password.length * (0.45 + 0.55 * uniqueRatio)

        // Penalize simple keyboard/number sequences and repeats
        var sequentialRuns = 0
        for (i in 1 until password.length) {
            val diff = password[i].code - password[i - 1].code
            if (diff == 1 || diff == -1 || diff == 0) sequentialRuns++
        }
        if (sequentialRuns > password.length / 2) {
            effectiveLen *= 0.55
        }
        val entropy = if (pool > 0) effectiveLen * log2(pool.toDouble()) else 0.0
        val score = when {
            password.length < 8 || entropy < 32.0 -> 0
            entropy < 46.0 -> 1
            entropy < 60.0 -> 2
            entropy < 78.0 -> 3
            else -> 4
        }
        val label = when (score) {
            0 -> "Weak"
            1 -> "Fair"
            2 -> "Good"
            3 -> "Strong"
            else -> "Vault-Grade"
        }
        val hint = when {
            password.length < 12 -> "Use at least 12 characters or 4 random words"
            score < 3 -> "Mix uppercase, numbers, or symbols to harden offline resistance"
            else -> "Strong resistance against offline Argon2id cracking"
        }
        return PasswordStrength(score, label, hint, entropy)
    }
}
