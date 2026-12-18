plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
    id("com.android.application") version "9.5.3" apply false
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
}

// On JitPack, published as com.github.ghosalmartin.Conjure, at the version of the tag or commit it builds; otherwise as
// io.github.ghosalmartin, for the local Maven repository and builds beside this one, or at RELEASE_VERSION, as 1.2.3,
// when the release job publishes a version to GitHub Packages: see .github/release.sh.
val jitpack = System.getenv("JITPACK") == "true"
allprojects {
    group = if (jitpack) "com.github.ghosalmartin.Conjure" else "io.github.ghosalmartin"
    version = System.getenv("RELEASE_VERSION") ?: System.getenv("VERSION")?.takeIf { jitpack } ?: "0.1.0-SNAPSHOT"
    plugins.withId("maven-publish") {
        extensions.configure<PublishingExtension> {
            repositories {
                maven("https://maven.pkg.github.com/ghosalmartin/Conjure") {
                    name = "GitHubPackages"
                    credentials {
                        username = System.getenv("GITHUB_ACTOR")
                        password = System.getenv("GITHUB_TOKEN")
                    }
                }
            }
        }
    }
}
