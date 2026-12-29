import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.deangelis.bes.plugin.notifications"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.deangelis.betterecosystemservices.plugin.notifications"
        minSdk = 36
        targetSdk = 37
        versionCode = 46
        versionName = "4.1.5"
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add("../wear/protocol")
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "org/bouncycastle/pqc/**",
                "org/bouncycastle/x509/CertPathReviewerMessages*.properties",
                "org/bouncycastle/pkix/CertPathReviewerMessages*.properties",
            )
            pickFirsts += setOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE.md",
            )
        }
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
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.mlkit.genai.prompt)

    // Wear OS companion Data Layer + in-app Wireless ADB watch installer
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.wear.remote.interactions)
    implementation(libs.libadb.android) {
        exclude(group = "org.bouncycastle")
    }
    implementation(libs.conscrypt.android)
    implementation(libs.bcpkix)

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
}

abstract class BundleWearApk : DefaultTask() {
    @get:InputFiles
    abstract val apks: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val apk = apks.asFileTree.files.singleOrNull { it.extension == "apk" }
            ?: throw GradleException("Expected exactly one Wear OS APK in ${apks.files}")
        val out = outputDir.get().asFile.resolve("wear").apply { mkdirs() }
        val target = out.resolve("BesWear.apk")
        apk.copyTo(target, overwrite = true)

        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        out.resolve("BesWear.sha256")
            .writeText(digest.digest().joinToString("") { "%02x".format(it) })
    }
}

if (providers.gradleProperty("bes.bundleWear").orNull != "false" && findProject(":wear") != null) {
    androidComponents.onVariants { variant ->
        val buildType = variant.buildType ?: return@onVariants
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val bundle = tasks.register<BundleWearApk>("bundleWearApk$cap") {
            dependsOn(":wear:assemble$cap")
            apks.from(rootProject.layout.projectDirectory.dir("wear/build/outputs/apk/$buildType"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(bundle, BundleWearApk::outputDir)
    }
}
