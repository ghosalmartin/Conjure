// The framework: primitives, components drawn from templates in content, actions, the theme and the inspector.
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    `maven-publish`
}

kotlin {
    jvmToolchain(17)
    jvm()
    android {
        namespace = "conjure"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api("io.github.ghosalmartin:spellbook-reactive:0.1.0-SNAPSHOT")
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            // Images: Coil, fetching over Ktor, with each platform's engine below.
            implementation("io.coil-kt.coil3:coil-compose:3.7.0")
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.7.0")
        }
        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.6.2")
        }
        jvmMain.dependencies {
            implementation("io.ktor:ktor-client-java:3.6.2")
        }
        iosMain.dependencies {
            implementation("io.ktor:ktor-client-darwin:3.6.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}
