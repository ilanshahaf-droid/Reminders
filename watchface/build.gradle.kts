plugins { id("com.android.application") }

android {
    namespace = "com.ilan.reminders.face"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.ilan.reminders.face"
        minSdk = 33
        targetSdk = 34
        versionCode = 1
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
    buildTypes { debug { signingConfig = signingConfigs.getByName("debug") } }
}
