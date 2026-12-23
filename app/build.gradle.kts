plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing key lives OUTSIDE the repo (~/workspace/muse-command-signing/)
// so the public repo never carries the keystore or its passwords.
// Env vars point the build at it; without them the debug key is used.
val releaseKeystorePath: String? =
    System.getenv("MUSECOMMAND_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.kuro.musecommand"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kuro.musecommand"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.3"
    }

    signingConfigs {
        if (releaseKeystorePath != null) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storeType = "PKCS12"
                storePassword = System.getenv("MUSECOMMAND_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MUSECOMMAND_KEY_ALIAS") ?: "musecommand"
                keyPassword = System.getenv("MUSECOMMAND_KEY_PASSWORD")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseKeystorePath != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.webkit:webkit:1.12.1")
}
