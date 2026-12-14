// A plain JVM build of Actual Light's sync and budget code, for tests and the balance checker.
// The Light Phone build ignores this folder; it only reads tool/.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement { repositories { mavenCentral() } }

rootProject.name = "actual-light-jvm"
