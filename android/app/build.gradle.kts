import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** The GitHub release holding the model files, made by .github/workflows/android-models.yml. */
val modelsUrl = "https://github.com/" +
    (System.getenv("GITHUB_REPOSITORY") ?: "Lludion/LiveTranslate") + "/releases/download/" +
    (System.getenv("MODELS_TAG") ?: "models-v1")

val sherpaVersion = "2.0.4"
val sherpaSha256 = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
val sherpaAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaVersion.aar").asFile
val vadSha256 = "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"
val vadModel = layout.projectDirectory.file("src/main/assets/silero_vad_v5.onnx").asFile
val modelList = layout.projectDirectory.file("src/main/assets/models.json").asFile

/** Downloads what is not in Maven or git: the sherpa-onnx library, the voice detector and the model checksums. */
val fetchFiles by tasks.registering {
    val all = listOf(sherpaAar, vadModel, modelList)
    outputs.files(all)
    onlyIf { all.any { !it.exists() } }
    doLast {
        fun fetch(url: String, target: File) {
            if (target.exists()) return
            logger.lifecycle("Downloading $url")
            target.parentFile.mkdirs()
            val part = File(target.path + ".part")
            URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            check(part.renameTo(target)) { "Cannot write $target" }
        }
        fetch("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/" +
            "sherpa-onnx-static-link-onnxruntime-$sherpaVersion.aar", sherpaAar)
        fetch("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx", vadModel)
        for ((file, expected) in listOf(sherpaAar to sherpaSha256, vadModel to vadSha256)) {
            val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            if (sha != expected) {
                file.delete()
                error("${file.name} has SHA-256 $sha instead of $expected")
            }
        }
        fetch("$modelsUrl/models.json", modelList)
        // The list is published by another workflow: do not build an app that lacks files it needs.
        for (folder in listOf("detector", "cohere-nano", "whisper-hu-small", "whisper-hu", "parakeet", "fr-hu", "hu-fr")) {
            if ("\"$folder/" !in modelList.readText()) {
                modelList.delete()
                error("$folder is not in $modelsUrl yet: run the \"Android models\" workflow first")
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchFiles) }

android {
    namespace = "io.github.livetranslate"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.livetranslate"
        minSdk = 29
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.$versionCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
            // For the emulator on a PC: ./gradlew … -Pemulator
            if (project.hasProperty("emulator")) abiFilters += "x86_64"
        }
        // Unoptimised, speech recognition would be dozens of times slower, even in the debug app used for tests.
        externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        buildConfigField("String", "MODELS_URL", "\"$modelsUrl\"")
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }

    signingConfigs {
        // Android only installs an update signed with the same key. The key in the repository is
        // public, which is fine for personal use; docs/ANDROID.md explains how to use a private one.
        create("release") {
            val own = System.getenv("ANDROID_KEYSTORE")?.takeIf { it.isNotEmpty() }
            storeFile = file(own ?: "public.keystore")
            storePassword = if (own != null) System.getenv("ANDROID_KEYSTORE_PASSWORD") else "livetranslate"
            keyAlias = if (own != null) System.getenv("ANDROID_KEY_ALIAS") else "livetranslate"
            keyPassword = storePassword
        }
    }

    buildTypes {
        // No code shrinking: the native library looks up Kotlin classes by name.
        release { signingConfig = signingConfigs.getByName("release") }
        debug { signingConfig = signingConfigs.getByName("release") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // Google-readable, encrypted list of dependencies: useless outside the Play Store.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // sherpa-onnx brings its own ONNX Runtime for 32-bit x86 (only there), which clashes with ours.
    packaging { jniLibs.excludes += "lib/x86/*" }

    lint { abortOnError = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(files(sherpaAar).builtBy(fetchFiles))
    implementation(libs.onnxruntime.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}
