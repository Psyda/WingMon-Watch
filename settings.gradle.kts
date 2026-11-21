pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "WingMon"

// Declarative Watch Face Format face (resource-only APK, no code).
include(":watchface")
// Wear OS app that feeds todo data to the face through complication data sources.
include(":datasource")
