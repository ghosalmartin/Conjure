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
            // On JitPack, the Spellbook release in gradle.properties, from JitPack too; otherwise the build beside this one.
            api(
                if (System.getenv("JITPACK") == "true") "com.github.ghosalmartin.Spellbook:spellbook-reactive:${property("spellbook.version")}"
                else "io.github.ghosalmartin:spellbook-reactive:0.1.0-SNAPSHOT",
            )
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            // Images: Coil, fetching over Ktor, with each platform's engine below.
            implementation("io.coil-kt.coil3:coil-compose:3.7.0")
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.7.0")
            implementation("io.ktor:ktor-client-core:3.6.2")
            implementation("io.ktor:ktor-client-websockets:3.6.2")
            // Lifecycle, for app.foreground and app.background; Compose UI brings it already.
            implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
            // Lottie animations, for the `animation` primitive.
            implementation("io.github.alexzhirkevich:compottie:2.4.0")
        }
        androidMain.dependencies {
            // For asking for the notification permission from the activity.
            implementation("androidx.activity:activity-ktx:1.13.0")
            implementation("io.ktor:ktor-client-okhttp:3.6.2")
            // Video and audio: Media3's ExoPlayer, and its view for the picture and controls.
            implementation("androidx.media3:media3-exoplayer:1.11.1")
            implementation("androidx.media3:media3-ui:1.11.1")
            // Payments: Google Pay's PaymentsClient, its official button, and Activity Result launchers for its sheet.
            implementation("com.google.android.gms:play-services-wallet:20.0.0")
            implementation("com.google.pay.button:compose-pay-button:1.3.0")
            implementation("androidx.activity:activity:1.13.0")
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

// The gallery's content is checked by a JVM test, so changing it runs the test again.
tasks.named<Test>("jvmTest") { inputs.dir(rootProject.file("gallery/content")).withPropertyName("galleryContent") }
