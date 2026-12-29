plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.deangelis.bes.wear"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        // Must match :plugin-notifications applicationId + signing key for Wearable Data Layer pairing.
        applicationId = "com.deangelis.betterecosystemservices.plugin.notifications"
        minSdk = 30
        targetSdk = 36
        versionCode = 42
        versionName = "4.1.3"
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add("protocol")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "DebugProbesKt.bin",
            )
        }
    }
}

base.archivesName.set("BesWear")

dependencies {
    implementation(libs.wear.core.ktx)
    implementation(libs.wear.activity.ktx)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.play.services.wearable)
    implementation(libs.wear.coroutines.android)
}
