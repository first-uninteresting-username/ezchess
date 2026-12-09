plugins {
    id("com.android.application")
}

// Release signing for the fork's GitHub releases (Obtainium). Unset (e.g. F-Droid): unsigned release.
val releaseKeystore: String? = System.getenv("RELEASE_KEYSTORE")

android {
    namespace = "de.ezchess"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.ezchess"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.2"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Stockfish is shipped as an executable named lib*.so; it must be extracted to disk to run.
    packaging { jniLibs { useLegacyPackaging = true } }
    // The NNUE net is ~100 MB of incompressible data: store it uncompressed.
    androidResources { noCompress += listOf("nnue") }
}


dependencies {
    testImplementation("junit:junit:4.13.2")
}
