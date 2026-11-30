plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.energy2027.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.energy2027.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "2.1"
    }

    signingConfigs {
        create("permanent") {
            storeFile = file("energy2027-signing.jks")
            storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: "Energy2027@Tanta"
            keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "energy2027"
            keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: "Energy2027@Tanta"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("permanent")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("permanent")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
