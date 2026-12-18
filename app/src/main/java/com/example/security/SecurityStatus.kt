package com.example.security

/**
 * Security Status: turns raw facts about the install (permissions, manifest flags, key
 * storage, vault config) into a short list of pass / warn / fail checks for Settings.
 * Pure JVM so each rule is unit-tested; the view model gathers the inputs off the main thread.
 */
enum class CheckLevel { PASS, INFO, WARN, FAIL }

data class SecurityCheck(val title: String, val level: CheckLevel, val detail: String)

data class SecurityInputs(
    val requestedPermissions: List<String>,
    val allowBackupDisabled: Boolean,
    val debuggable: Boolean,
    val overlayProtection: Boolean,
    val screenshotsAllowed: Boolean,
    val keyExists: Boolean,
    val keyHardwareBacked: Boolean,
    val keyStrongBox: Boolean,
    val strongBiometricEnrolled: Boolean,
    val keyHierarchyVersion: Int,
    val hasRecoveryKey: Boolean,
    val sqlCipherVersion: String,
    val onlineAiEnabled: Boolean = false
)

object SecurityStatus {

    /**
     * Permissions Pulse must never hold: network state, Bluetooth, location, health/body sensors
     * and broad storage. INTERNET is allowed only for the opt-in Gemini pacing feature, and
     * [NetworkGate] restricts it to that one HTTPS host. Matched by suffix so platform and androidx/health prefixes both count.
     */
    private val forbiddenSuffixes = listOf(
        ".ACCESS_NETWORK_STATE", ".ACCESS_WIFI_STATE", ".CHANGE_NETWORK_STATE",
        ".BLUETOOTH", ".BLUETOOTH_ADMIN", ".BLUETOOTH_CONNECT", ".BLUETOOTH_SCAN", ".BLUETOOTH_ADVERTISE",
        ".ACCESS_FINE_LOCATION", ".ACCESS_COARSE_LOCATION", ".ACCESS_BACKGROUND_LOCATION",
        ".BODY_SENSORS", ".BODY_SENSORS_BACKGROUND", ".ACTIVITY_RECOGNITION",
        ".READ_EXTERNAL_STORAGE", ".WRITE_EXTERNAL_STORAGE", ".MANAGE_EXTERNAL_STORAGE",
        ".READ_MEDIA_IMAGES", ".READ_MEDIA_VIDEO", ".READ_MEDIA_AUDIO",
        ".RECORD_AUDIO", ".READ_CONTACTS", ".GET_ACCOUNTS"
    )

    fun forbiddenPermissions(requested: List<String>): List<String> =
        requested.filter { p -> p.startsWith("android.permission.health.") || forbiddenSuffixes.any { p.endsWith(it) } }
            .sorted()

    fun evaluate(i: SecurityInputs): List<SecurityCheck> {
        val checks = mutableListOf<SecurityCheck>()
        val forbidden = forbiddenPermissions(i.requestedPermissions)
        checks += if (forbidden.isEmpty()) {
            SecurityCheck("No Bluetooth, location or health access", CheckLevel.PASS, "Pulse can't see your location, sensors or nearby devices.")
        } else {
            SecurityCheck("Unexpected permissions", CheckLevel.FAIL, forbidden.joinToString { it.substringAfterLast('.') })
        }
        val hasInternet = i.requestedPermissions.any { it.endsWith(".INTERNET") }
        checks += when {
            !hasInternet -> SecurityCheck("No network access", CheckLevel.PASS, "Nothing can leave the device from Pulse.")
            i.onlineAiEnabled -> SecurityCheck(
                "Online pacing on", CheckLevel.INFO,
                "Only audio you pick for Sync to audio (or its transcript) goes to Gemini or your backup AI over HTTPS. Your vault never leaves the device."
            )
            else -> SecurityCheck(
                "Network off until you turn on online pacing", CheckLevel.PASS,
                "Pulse only connects to Gemini (or a backup AI you add), and only for Sync to audio."
            )
        }
        checks += if (i.allowBackupDisabled) {
            SecurityCheck("Cloud and device backup off", CheckLevel.PASS, "The vault is never copied into backups.")
        } else {
            SecurityCheck("Backup is allowed", CheckLevel.FAIL, "allowBackup should be false.")
        }
        if (i.debuggable) {
            checks += SecurityCheck("Debug build", CheckLevel.WARN, "Install a release build for real use.")
        }
        checks += if (i.overlayProtection) {
            SecurityCheck("Overlay and tapjacking protection", CheckLevel.PASS, "Other apps can't draw over or click through Pulse.")
        } else {
            SecurityCheck("Overlay protection off", CheckLevel.FAIL, "Touches under overlays aren't being filtered.")
        }
        if (i.screenshotsAllowed) {
            checks += SecurityCheck("Screenshots allowed", CheckLevel.INFO, "By design: screenshots and Recents previews work.")
        }
        checks += when {
            !i.keyExists -> SecurityCheck("Hardware key missing", CheckLevel.FAIL, "Unlock with your Recovery Key to create a new one.")
            i.keyStrongBox -> SecurityCheck("Key in StrongBox", CheckLevel.PASS, "The vault key lives in a dedicated secure chip.")
            i.keyHardwareBacked -> SecurityCheck("Key in secure hardware (TEE)", CheckLevel.PASS, "This device has no StrongBox; the TEE is used instead.")
            else -> SecurityCheck("Key is software-backed", CheckLevel.WARN, "This device has no secure hardware for keys.")
        }
        checks += if (i.strongBiometricEnrolled) {
            SecurityCheck("Strong biometric enrolled", CheckLevel.PASS, "Unlock needs a Class 3 fingerprint or face.")
        } else {
            SecurityCheck("No strong biometric", CheckLevel.WARN, "Enroll a fingerprint or face, or use your Recovery Key.")
        }
        checks += if (i.hasRecoveryKey) {
            SecurityCheck("Recovery Key set", CheckLevel.PASS, "Keep it offline; it's the only way in if biometrics change.")
        } else {
            SecurityCheck("No Recovery Key", CheckLevel.FAIL, "Reset the vault to create one.")
        }
        checks += if (i.keyHierarchyVersion >= KeyHierarchy.VERSION) {
            SecurityCheck("Key hierarchy up to date (v${i.keyHierarchyVersion})", CheckLevel.PASS, "HKDF-derived database and photo keys.")
        } else {
            SecurityCheck("Key hierarchy v${i.keyHierarchyVersion}", CheckLevel.WARN, "Upgrades automatically on the next biometric unlock.")
        }
        val cipher = i.sqlCipherVersion
        checks += if (cipher.isNotBlank() && cipher != "Locked" && cipher != "Unknown") {
            SecurityCheck("Database encrypted (SQLCipher $cipher)", CheckLevel.PASS, "AES-256 with a raw key from the key hierarchy.")
        } else {
            SecurityCheck("Database status unknown", CheckLevel.WARN, "SQLCipher version couldn't be read ($cipher).")
        }
        return checks
    }

    /** The worst level present, for the card's headline. */
    fun overall(checks: List<SecurityCheck>): CheckLevel =
        checks.maxOfOrNull { it.level } ?: CheckLevel.INFO
}
