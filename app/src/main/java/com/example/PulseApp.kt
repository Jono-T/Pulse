package com.example

import android.app.Application
import com.example.data.PulseDatabaseManager
import com.example.data.PulseRepository
import com.example.media.PhotoVaultManager
import com.example.security.KeyHierarchySession
import com.example.security.KeystoreManager
import com.example.security.VaultConfigStore

/**
 * Strictly lazy Application container: before unlock, only lightweight Keystore and DataStore
 * handles exist. Room, SQLCipher, PhotoVault, ProfileInstaller, and Edge engines instantiate
 * lazily only after cryptographic unlock succeeds.
 */
class PulseApp : Application() {

    val vaultConfigStore: VaultConfigStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        VaultConfigStore(applicationContext)
    }

    val keystoreManager: KeystoreManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        KeystoreManager(applicationContext)
    }

    val keySession: KeyHierarchySession by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        KeyHierarchySession(applicationContext, vaultConfigStore, keystoreManager)
    }

    val databaseManager: PulseDatabaseManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PulseDatabaseManager(applicationContext, keySession)
    }

    val photoVaultManager: PhotoVaultManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PhotoVaultManager(applicationContext, keySession)
    }

    val repository: PulseRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PulseRepository(databaseManager, photoVaultManager)
    }

    @Volatile
    var profileWritten = false
}
