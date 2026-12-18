plugins {
  alias(libs.plugins.android.test)
}

// Generates the Baseline Profile for the startup path (cold launch -> lock gate -> biometric
// prompt). Run on a device/emulator with an enrolled fingerprint:
//   ./gradlew :baselineprofile:connectedBenchmarkAndroidTest \
//       -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=BaselineProfile
// then copy the emitted *-baseline-prof.txt into app/src/main/baseline-prof.txt.
android {
  namespace = "com.example.baselineprofile"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 28
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildTypes {
    create("benchmark") {
      isDebuggable = true
      signingConfig = getByName("debug").signingConfig
      matchingFallbacks += listOf("release")
    }
  }

  targetProjectPath = ":app"
  experimentalProperties["android.experimental.self-instrumenting"] = true
}

dependencies {
  implementation(libs.androidx.junit)
  implementation(libs.androidx.uiautomator)
  implementation(libs.androidx.benchmark.macro.junit4)
}

androidComponents {
  beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
}
