package com.example

import com.example.security.CheckLevel
import com.example.security.SecurityInputs
import com.example.security.SecurityStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityStatusTest {

    private val good = SecurityInputs(
        requestedPermissions = listOf("android.permission.VIBRATE", "android.permission.CAMERA", "android.permission.HIDE_OVERLAY_WINDOWS"),
        allowBackupDisabled = true,
        debuggable = false,
        overlayProtection = true,
        screenshotsAllowed = true,
        keyExists = true,
        keyHardwareBacked = true,
        keyStrongBox = false,
        strongBiometricEnrolled = true,
        keyHierarchyVersion = 2,
        hasRecoveryKey = true,
        sqlCipherVersion = "4.6.1 community"
    )

    @Test
    fun healthyReleaseInstallHasNoWarnings() {
        val checks = SecurityStatus.evaluate(good)
        assertTrue(checks.none { it.level == CheckLevel.WARN || it.level == CheckLevel.FAIL })
        assertEquals(CheckLevel.INFO, SecurityStatus.overall(checks)) // screenshots note
    }

    @Test
    fun forbiddenPermissionsAreNamed() {
        val perms = good.requestedPermissions + listOf(
            "android.permission.ACCESS_NETWORK_STATE", "android.permission.BLUETOOTH_CONNECT",
            "android.permission.ACCESS_FINE_LOCATION", "android.permission.health.READ_HEART_RATE"
        )
        assertEquals(
            listOf(
                "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.BLUETOOTH_CONNECT", "android.permission.health.READ_HEART_RATE"
            ),
            SecurityStatus.forbiddenPermissions(perms)
        )
        val checks = SecurityStatus.evaluate(good.copy(requestedPermissions = perms))
        assertEquals(CheckLevel.FAIL, SecurityStatus.overall(checks))
        // CAMERA, VIBRATE and HIDE_OVERLAY_WINDOWS are expected.
        assertTrue(SecurityStatus.forbiddenPermissions(good.requestedPermissions).isEmpty())
    }

    @Test
    fun weakerSetupsWarnOrFail() {
        fun worst(i: SecurityInputs) = SecurityStatus.overall(SecurityStatus.evaluate(i))
        assertEquals(CheckLevel.WARN, worst(good.copy(debuggable = true)))
        assertEquals(CheckLevel.WARN, worst(good.copy(keyHardwareBacked = false)))
        assertEquals(CheckLevel.WARN, worst(good.copy(keyHierarchyVersion = 1)))
        assertEquals(CheckLevel.WARN, worst(good.copy(strongBiometricEnrolled = false)))
        assertEquals(CheckLevel.WARN, worst(good.copy(sqlCipherVersion = "Locked")))
        assertEquals(CheckLevel.FAIL, worst(good.copy(keyExists = false)))
        assertEquals(CheckLevel.FAIL, worst(good.copy(hasRecoveryKey = false)))
        assertEquals(CheckLevel.FAIL, worst(good.copy(overlayProtection = false)))
        assertEquals(CheckLevel.FAIL, worst(good.copy(allowBackupDisabled = false)))
    }

    @Test
    fun internetIsOnlyForOptInGemini() {
        val withNet = good.copy(requestedPermissions = good.requestedPermissions + "android.permission.INTERNET")
        assertTrue(SecurityStatus.forbiddenPermissions(withNet.requestedPermissions).isEmpty())
        val off = SecurityStatus.evaluate(withNet)
        assertTrue(off.none { it.level == CheckLevel.FAIL || it.level == CheckLevel.WARN })
        val on = SecurityStatus.evaluate(withNet.copy(onlineAiEnabled = true))
        assertTrue(on.any { it.title.startsWith("Online pacing") && it.level == CheckLevel.INFO })
    }
}
