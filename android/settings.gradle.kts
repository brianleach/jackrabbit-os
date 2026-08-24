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
        // LiveKit (pulled in by io.elevenlabs:elevenlabs-android) resolves
        // com.github.davidliu:audioswitch from JitPack only. Scoped to that
        // single group so nothing else can be sourced from JitPack.
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.davidliu") }
        }
    }
}

rootProject.name = "ReSonoR1"
include(
    ":app",
    ":core:design",
    ":core:input",
    ":core:power",
    ":core:motor",
    ":feature:settings",
    ":feature:voice",
    ":feature:voice-eleven",
    ":feature:cards",
    ":feature:calendar",
    ":feature:tasks",
    ":feature:camera",
    ":feature:creation-import",
    ":feature:background-run",
    ":runtime-host",
    ":system:motor-service",
)
