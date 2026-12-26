// The gallery app: it serves the content in ../content from a store and draws the component `app` with Conjure.
// The JSON files are the only source of what it shows; they are embedded as they are, at build time.
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val content = layout.projectDirectory.dir("../content")
val embedded = layout.buildDirectory.dir("generated/content/kotlin")

val embedContent by tasks.registering {
    inputs.dir(content)
    outputs.dir(embedded)
    doLast {
        val files = content.asFile.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }
        val entries = files.joinToString(",\n") { f ->
            val text = f.readText().replace("$", "\${'$'}")
            require("\"\"\"" !in text) { "${f.name} holds three quotes in a row, which can't be embedded" }
            "    \"${f.nameWithoutExtension}\" to \"\"\"$text\"\"\""
        }
        val out = embedded.get().file("conjure/gallery/Content.kt").asFile
        out.parentFile.mkdirs()
        out.writeText("package conjure.gallery\n\n// Generated from ../content at build time: edit the JSON there, not this.\ninternal val content: Map<String, String> = mapOf(\n$entries,\n)\n")
    }
}

kotlin {
    jvmToolchain(17)
    jvm()
    android {
        namespace = "conjure.gallery.shared"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(embedContent)
            dependencies {
                api(project(":conjure"))
                implementation("io.github.ghosalmartin:anysubscripts:${property("anysubscripts.version").toString().removePrefix("v")}")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
            }
        }
    }
}
