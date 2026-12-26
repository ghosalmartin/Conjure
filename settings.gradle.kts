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

// GitHub Packages asks for a token even to read a public package, so Spellbook's and AnySubscripts' come with whichever
// there is:
// GITHUB_TOKEN, as in CI; gpr.user and gpr.key in ~/.gradle/gradle.properties; or the GitHub CLI's login, which needs
// the read:packages scope (gh auth refresh -s read:packages). None is ever kept in this repository.
val githubToken: String? = System.getenv("GITHUB_TOKEN")
    ?: providers.gradleProperty("gpr.key").orNull
    ?: runCatching {
        providers.exec { commandLine("gh", "auth", "token"); isIgnoreExitValue = true }.standardOutput.asText.get().trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal()
        // JitPack serves only its own com.github groups; asked for anything else it refuses, and the build stops there.
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..*") } }
        // Spellbook's releases, and AnySubscripts' for the gallery.
        for (repository in listOf("Spellbook", "AnySubscripts")) maven("https://maven.pkg.github.com/ghosalmartin/$repository") {
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: providers.gradleProperty("gpr.user").orNull ?: "token"
                password = githubToken
            }
            content { includeGroup("io.github.ghosalmartin") }
        }
    }
}

rootProject.name = "Conjure"

// Spellbook from a checkout beside this one, when there is one, to work on both at once; otherwise its release from
// GitHub Packages, at spellbook.version in gradle.properties.
if (file("../Spellbook/settings.gradle.kts").exists()) includeBuild("../Spellbook")

// The framework.
include(":conjure")
// Optional: remote notifications through Firebase Cloud Messaging, for Android apps that want it.
include(":conjure-push-fcm")
// A gallery of everything Conjure draws, for Android, iOS and desktop, made entirely of content in gallery/content.
include(":gallery:shared", ":gallery:desktopApp", ":gallery:androidApp")
