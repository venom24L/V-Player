plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.dagger.hilt)
}

android {
  namespace = "com.vplayer.core.data"
  compileSdk { version = release(37) { minorApiLevel = 0 } }

  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  implementation(libs.androidx.core.ktx)
  api(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.android)

  // Local SQLite database (Room via KSP)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)

  // Audio metadata tagging (MP3, M4A, OPUS)
  implementation(libs.taglib)

  // Dependency injection
  implementation(libs.hilt.android)
  ksp(libs.hilt.compiler)
}
