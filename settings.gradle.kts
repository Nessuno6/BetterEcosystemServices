pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "Better Ecosystem Services"
include(
    ":app",
    ":plugin-api",
    ":plugin-ui",
    ":plugin-notifications",
    ":plugin-calendar",
    ":plugin-sharing",
    ":plugin-second-screen",
    ":plugin-storage",
    ":plugin-connected-devices",
    ":plugin-intelligence",
    ":wear",
)
