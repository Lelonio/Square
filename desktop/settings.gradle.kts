// A build of its own, beside the Android one, so that building for a PC needs
// no Android SDK and nothing here can change what the phone app is made of.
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
        maven("https://jitpack.io")
    }
}

rootProject.name = "square-desktop"
