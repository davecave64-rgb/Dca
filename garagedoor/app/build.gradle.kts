plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.dca.garagedoor"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.dca.garagedoor"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
    }

    // Même clé de signature fixe qu'EcoSolar : les mises à jour gardent les réglages.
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

dependencies {
    implementation("androidx.car.app:app:1.4.0")
    // MQTT (pilotage par le cloud Meross)
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    // tâche de fond (journal des ouvertures)
    implementation("androidx.work:work-runtime:2.9.1")
}
