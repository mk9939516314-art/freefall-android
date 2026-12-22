plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.freefall.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.freefall.android"
        minSdk = 30            // AccessibilityService.takeScreenshot, gesture dispatch improvements
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Private builds only: the keys are given by the build environment (CI secrets) and are empty everywhere else.
        for ((field, env) in listOf("SEED_GEMINI" to "FREEFALL_SEED_GEMINI", "SEED_GROQ" to "FREEFALL_SEED_GROQ")) {
            val v = (System.getenv(env) ?: "").filter { it.isLetterOrDigit() || it in "_-." }
            buildConfigField("String", field, "\"$v\"")
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

chaquopy {
    sourceSets {
        getByName("main") { srcDir("../../src") }   // the unchanged upstream brain (src/freefall)
    }
    defaultConfig {
        version = "3.12"
        pip {
            install("websockets==15.0.1")
            install("httpx==0.29.0")
            install("anyio")
            install("certifi")
            install("h11")
            install("httpcore")
            install("idna")
            install("typing-extensions")
            install("Pillow")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}
