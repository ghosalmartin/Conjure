// Conjure: UI made of content, for Compose Multiplatform. Content describes everything on screen as data, computed by
// Spellbook from an AnySubscripts store; Conjure draws it with a handful of primitives and the theme's tokens.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal()
        maven("https://jitpack.io")
        // Spellbook's releases, for the release job; GitHub Packages asks for a token even to read.
        if (System.getenv("GITHUB_TOKEN") != null) maven("https://maven.pkg.github.com/ghosalmartin/Spellbook") {
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
            content { includeGroup("io.github.ghosalmartin") }
        }
    }
}

rootProject.name = "Conjure"

// Spellbook from a checkout beside this one, when there is one; otherwise from the local Maven repository.
if (file("../Spellbook/settings.gradle.kts").exists()) includeBuild("../Spellbook")

// The framework.
include(":conjure")
// Optional: remote notifications through Firebase Cloud Messaging, for Android apps that want it.
include(":conjure-push-fcm")
// A gallery of everything Conjure draws, for Android, iOS and desktop, made entirely of content in gallery/content.
include(":gallery:shared", ":gallery:desktopApp", ":gallery:androidApp")
