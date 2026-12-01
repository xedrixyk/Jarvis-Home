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
        // Hosts the ADB-pairing library (libadb-android), which isn't on
        // Google's or Maven's own servers.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "JarvisHome"
include(":app")
