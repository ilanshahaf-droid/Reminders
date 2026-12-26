plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ilan.reminders.wear"
    compileSdk = 34

    defaultConfig {
        // must equal the phone app's applicationId and signature for the Data Layer to connect them
        applicationId = "com.ilan.reminders"
        minSdk = 30
        targetSdk = 34
        versionCode = 2
        versionName = "1.0"
    }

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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("androidx.wear.tiles:tiles:1.4.0")
    implementation("androidx.wear.protolayout:protolayout:1.2.0")
    implementation("com.google.guava:guava:33.0.0-android")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
}
