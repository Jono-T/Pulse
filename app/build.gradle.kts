plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
}

// The Compose compiler's mapping file only de-obfuscates Compose frames in crash stack traces
// uploaded to a crash reporter. Pulse has no crash reporting and never sends anything off the
// device, so the file has no use here. Its producer (produce/report<Variant>ComposeMapping)
// re-reads every dependency class with a bundled ASM and fails the release build on toolchains
// whose bytecode that ASM can't parse (as seen in AI Studio). Turn it off.
composeCompiler {
  includeComposeMappingFile.set(false)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.ready.pulse"
    minSdk = 24
    targetSdk = 36
    versionCode = 7
    versionName = "7.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      isDebuggable = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
    // Release-equivalent (R8, non-debuggable) build used only to generate the Baseline Profile.
    create("benchmark") {
      initWith(getByName("release"))
      signingConfig = signingConfigs.getByName("debugConfig")
      matchingFallbacks += listOf("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = false
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { test ->
        val cachedRobolectricDir = file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7")
        if (cachedRobolectricDir.exists()) {
          test.systemProperty("robolectric.offline", "true")
          test.systemProperty("robolectric.dependency.dir", cachedRobolectricDir.absolutePath)
        }
      }
    }
  }
  bundle {
    abi { enableSplit = true }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Lean dependency set: no network stacks (Retrofit/OkHttp/Firebase), no
// material-icons-extended, no Moshi. kotlinx.serialization handles JSON. argon2kt is used only
// for portable .pulsevault/.pulseroutine exports and the Partner Challenge PIN, never for unlock.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.paging)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.paging.runtime)
  implementation(libs.androidx.paging.compose)
  implementation(libs.sqlcipher.android)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.fragment.ktx)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.argon2kt)
  // On-device speech recognition for "Sync to audio" (runs in AICore / Play services, no
  // model in the APK). Its usage-telemetry uploader (Firelog CCT backend) is unregistered in
  // AndroidManifest.xml, so the only network traffic Pulse makes is the opt-in Gemini request.
  implementation(libs.mlkit.genai.speech.recognition)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  "ksp"(libs.androidx.room.compiler)
}

/**
 * Fails the build if the merged manifest gains a network-state/Bluetooth/location/health/storage
 * permission or exports a component that isn't on the allow-list (e.g. from a transitive library).
 */
abstract class VerifyMergedManifestSecurityTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val manifestFile: RegularFileProperty

  @get:Input
  abstract val variantName: Property<String>

  @get:Input
  abstract val allowedExported: SetProperty<String>

  @get:OutputFile
  abstract val reportFile: RegularFileProperty

  @TaskAction
  fun verify() {
    val file = manifestFile.get().asFile
    val text = file.readText()
    val failures = mutableListOf<String>()

    val permissionPattern = Regex("""<uses-permission(?:-sdk-23)?\s[^>]*android:name="([^"]+)"""")
    val requested = permissionPattern.findAll(text).map { it.groupValues[1] }.toSortedSet()
    // INTERNET is the one network permission Pulse holds: it is used only by the opt-in
    // Gemini context analysis (security/NetworkGate.kt pins the host and is off by default).
    val forbiddenPrefixes = listOf(
      "android.permission.ACCESS_NETWORK_STATE",
      "android.permission.ACCESS_WIFI_STATE",
      "android.permission.CHANGE_NETWORK_STATE",
      "android.permission.NEARBY_WIFI_DEVICES",
      "android.permission.BLUETOOTH",
      "android.permission.ACCESS_FINE_LOCATION",
      "android.permission.ACCESS_COARSE_LOCATION",
      "android.permission.ACCESS_BACKGROUND_LOCATION",
      "android.permission.health.",
      "android.permission.BODY_SENSORS",
      "android.permission.ACTIVITY_RECOGNITION",
      "android.permission.READ_EXTERNAL_STORAGE",
      "android.permission.WRITE_EXTERNAL_STORAGE",
      "android.permission.READ_MEDIA_",
      "android.permission.RECORD_AUDIO",
      "android.permission.FOREGROUND_SERVICE",
      "android.permission.POST_NOTIFICATIONS",
      "com.google.android.c2dm.permission.RECEIVE",
      "com.google.android.gms.permission.AD_ID"
    )
    requested.filter { perm -> forbiddenPrefixes.any { perm.startsWith(it) } }
      .forEach { failures += "forbidden permission '$it'" }

    val componentPattern = Regex("""<(activity|activity-alias|service|receiver|provider)\s[^>]*>""")
    val namePattern = Regex("""android:name="([^"]+)"""")
    componentPattern.findAll(text).forEach { match ->
      val tag = match.value
      if (!tag.contains("""android:exported="true"""")) return@forEach
      val name = namePattern.find(tag)?.groupValues?.get(1).orEmpty()
      if (name !in allowedExported.get()) failures += "unexpected exported component '$name'"
    }

    if (!variantName.get().startsWith("debug")) {
      if (text.contains("""android:debuggable="true"""")) failures += "android:debuggable=true outside debug"
      if (text.contains("""android:allowBackup="true"""")) failures += "android:allowBackup=true"
    }

    val report = reportFile.get().asFile
    report.parentFile.mkdirs()
    report.writeText(
      buildString {
        appendLine("variant=${variantName.get()}")
        appendLine("permissions=${requested.joinToString(",")}")
        appendLine("result=${if (failures.isEmpty()) "PASS" else "FAIL"}")
        failures.forEach { appendLine("failure=$it") }
      }
    )
    if (failures.isNotEmpty()) {
      throw GradleException(
        "Merged-manifest security audit failed for ${variantName.get()} ($file):\n - " +
          failures.joinToString("\n - ")
      )
    }
  }
}

androidComponents {
  onVariants { variant ->
    val capName = variant.name.replaceFirstChar { it.uppercase() }
    val verifyTask = tasks.register<VerifyMergedManifestSecurityTask>("verify${capName}ManifestSecurity") {
      group = "verification"
      description = "Audits the ${variant.name} merged manifest for forbidden permissions and exports."
      manifestFile.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
      variantName.set(variant.name)
      allowedExported.set(
        buildSet {
          add("com.example.MainActivity")
          add("com.example.AliasPulse")
          add("com.example.AliasLedger")
          add("com.example.AliasNotes")
          add("androidx.profileinstaller.ProfileInstallReceiver")
        }
      )
      reportFile.set(layout.buildDirectory.file("reports/manifest-audit/${variant.name}.txt"))
    }
    tasks.matching { it.name == "assemble$capName" || it.name == "bundle$capName" || it.name == "check" }
      .configureEach { dependsOn(verifyTask) }
  }
}
