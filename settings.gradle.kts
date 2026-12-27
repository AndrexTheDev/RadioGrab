pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "RadioGrab"

// Der JVM-Kern bleibt eigenständig testbar (`./tools/run-selftest.sh` läuft ohne Gradle),
// ist hier aber als Gradle-Modul eingebunden, damit die App ihn direkt nutzt.
include(":core-capture")
include(":app")
