// Optional: remote notifications through Firebase Cloud Messaging, for Android apps that use it. Conjure itself knows no
// push provider; this hands FCM's token, messages and taps to it. An app enables Firebase itself: it adds its own
// google-services.json and applies the com.google.gms.google-services plugin. Nothing here reads any Firebase config.
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    jvmToolchain(17)
    android {
        namespace = "conjure.push.fcm"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26
    }

    sourceSets {
        androidMain.dependencies {
            api(project(":conjure"))
            implementation("com.google.firebase:firebase-messaging:23.4.1")
        }
    }
}
