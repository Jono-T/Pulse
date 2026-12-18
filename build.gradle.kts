// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.test) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
}

// Supply-chain hardening: every resolved configuration is pinned by a lockfile
// (gradle.lockfile / buildscript-gradle.lockfile) and every artifact is checked against
// gradle/verification-metadata.xml. Refresh both after a dependency change with:
//   ./gradlew --write-locks --write-verification-metadata sha256 \
//       :app:assembleDebug :app:assembleRelease :app:assembleBenchmark :app:testDebugUnitTest \
//       :baselineprofile:assemble
// (CI does this automatically on a PR when gradle/verification-metadata.xml has no components.)
// The metadata trusts only IDE -sources/-javadoc jars and aapt2, whose OS-specific classifier
// (linux/osx/windows) can't be checksummed from a single machine.
buildscript {
  configurations.classpath {
    resolutionStrategy.activateDependencyLocking()
  }
}

allprojects {
  dependencyLocking {
    lockAllConfigurations()
  }
}
