plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.deangelis.bes.plugin.connecteddevices"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.deangelis.betterecosystemservices.plugin.connecteddevices"
        minSdk = 36
        targetSdk = 37
        versionCode = 31
        versionName = "3.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":plugin-api"))
}
