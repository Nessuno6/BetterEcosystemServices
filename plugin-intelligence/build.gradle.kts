plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.deangelis.bes.plugin.intelligence"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.deangelis.betterecosystemservices.plugin.intelligence"
        minSdk = 36
        targetSdk = 37
        versionCode = 43
        versionName = "4.2.0"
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
    implementation(project(":plugin-ui"))
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
}
