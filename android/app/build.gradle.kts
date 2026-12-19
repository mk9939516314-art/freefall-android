plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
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
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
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
            install("msgpack")
            install("Pillow")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.15.0")
}
