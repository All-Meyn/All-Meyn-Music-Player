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
        // Trial only: PrismalAGSL isn't on Maven Central. Nothing else may come from here.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroupByRegex("com\\.github\\.styropyr0.*") }
        }
    }
}

rootProject.name = "All-Meyn-Music-Player"
include(":app")
