package com.example.security

import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-hard Argon2id, reserved strictly for user-chosen secrets that leave the hardware
 * boundary: portable `.pulsevault` / `.pulseroutine` export passwords and the optional
 * Partner Challenge PIN. Vault unlock never touches this: the vault key comes from the
 * Keystore-wrapped secret via HKDF (see [KeyHierarchy]).
 */
object Argon2Kdf {

    fun recommendedParallelism(): Int =
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    suspend fun deriveArgon2id(
        passwordBytes: ByteArray,
        salt: ByteArray,
        tCostIterations: Int = 3,
        mCostInKibibytes: Int = 65536,
        parallelism: Int = recommendedParallelism(),
        hashLengthBytes: Int = 32
    ): ByteArray = withContext(Dispatchers.Default) {
        val result = Argon2Kt().hash(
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
}
