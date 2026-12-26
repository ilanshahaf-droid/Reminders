plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.ilan.reminders"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ilan.reminders"
        minSdk = 26
        targetSdk = 34
        versionCode = 291
        versionName = "291"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // on-device voice transcription (whisper.cpp): 64-bit phones only, always optimized (a debug build of it would be ~20x slower)
        externalNativeBuild {
            cmake {
                abiFilters += listOf("arm64-v8a")
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Fixed keystore so every CI build has the same signature (updates install over the old version, data kept)
    signingConfigs {
        getByName("debug") {
            // private signing key, given by the CI from GitHub secrets (never stored in the repository).
            // Without it (local builds) Android's own per-computer debug key is used.
            System.getenv("ILAN_KEYSTORE")?.let { ks ->
                storeFile = file(ks)
                storePassword = System.getenv("ILAN_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ILAN_KEY_ALIAS") ?: "ilanapps"
                keyPassword = System.getenv("ILAN_KEYSTORE_PASSWORD")
            }
        }
    }

    // release: R8 shrinking + resource shrinking. It is signed with the SAME fixed key as the debug builds on purpose: another key would make Android
    // refuse to install it over the installed app (the user would have to uninstall and lose the data). Pass -PreleaseKeystore=... (+ passwords) to use another key.
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val ks = (findProperty("releaseKeystore") as String?)?.let { file(it) }
            signingConfig = if (ks != null && ks.exists()) signingConfigs.create("release") {
                storeFile = ks
                storePassword = findProperty("releaseStorePassword") as String?
                keyAlias = findProperty("releaseKeyAlias") as String?
                keyPassword = findProperty("releaseKeyPassword") as String?
                enableV2Signing = true; enableV3Signing = true
            } else signingConfigs.getByName("debug").also { it.enableV2Signing = true; it.enableV3Signing = true }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources { excludes += setOf("DebugProbesKt.bin", "META-INF/*.version", "kotlin-tooling-metadata.json") } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.7.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    // encrypted database (AES-256, key kept in the Android Keystore)
    implementation("net.zetetic:sqlcipher-android:4.9.0@aar")
    implementation("androidx.sqlite:sqlite:2.4.0")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
}
