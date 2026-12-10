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
        // obd-java is published on JitPack (added when the real ObdClient is implemented).
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "odb2-android-bridge"

include(":app")
