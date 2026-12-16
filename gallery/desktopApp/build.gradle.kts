plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":gallery:shared"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    // FFmpeg's native libraries for this system, so video and audio play.
    runtimeOnly("org.bytedeco:ffmpeg:8.1.2-1.5.14:${ffmpegPlatform()}")
    runtimeOnly("org.bytedeco:javacpp:1.5.14:${ffmpegPlatform()}")
}

compose.desktop {
    application {
        mainClass = "conjure.gallery.desktop.MainKt"
    }
}

/** JavaCV's name for the system building this: macosx-arm64, linux-x86_64, windows-x86_64 and so on. */
fun ffmpegPlatform(): String {
    val os = System.getProperty("os.name").lowercase()
    val arch = if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "arm64" else "x86_64"
    return when {
        "mac" in os -> "macosx-$arch"
        "win" in os -> "windows-$arch"
        else -> "linux-$arch"
    }
}
