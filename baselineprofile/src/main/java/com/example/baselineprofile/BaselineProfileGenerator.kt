package com.example.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the classes and methods on Pulse's startup path (cold start -> lock gate ->
 * BiometricPrompt) so ART compiles them ahead of time.
 *
 * Biometric unlock can't be scripted from on-device instrumentation, so the post-unlock part of
 * the critical path (unlock -> Overview -> session) is kept as hand-maintained rules in
 * app/src/main/baseline-prof.txt. Merge this generator's output into that file.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generateStartupProfile() {
        val targetPackage = InstrumentationRegistry.getArguments().getString("targetAppId")
            ?: throw IllegalStateException("targetAppId not passed as instrumentation runner arg")

        rule.collect(packageName = targetPackage, includeInStartupProfile = true) {
            pressHome()
            startActivityAndWait()
            // The lock gate is the first frame and raises the biometric prompt automatically.
            device.wait(Until.hasObject(By.textContains("Pulse")), 5_000)
            device.waitForIdle()
        }
    }
}
