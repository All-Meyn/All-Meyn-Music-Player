// PrismalAGSL for Android, from our copy (README.vendored).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.styropyr0.prismal"
    compileSdk { version = release(37) { minorApiLevel = 1 } }  // as the app
    defaultConfig { minSdk = 26 }

    sourceSets.named("main") {
        kotlin.directories.clear()
        kotlin.directories += listOf("common/kotlin", "android/kotlin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint { abortOnError = false }  // not our code
}

kotlin {
    compilerOptions { optIn.add("kotlin.time.ExperimentalTime") }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui.util)
}
