plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.solarpa.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.solarpa.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    // Même clé de signature fixe qu'EcoSolar (ECOSOLAR_KEYSTORE fourni par le build GitHub) :
    // les mises à jour s'installent par-dessus et gardent les réglages.
    signingConfigs {
        getByName("debug") {
            val ks = System.getenv("ECOSOLAR_KEYSTORE")
            if (!ks.isNullOrBlank() && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("debug") }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
