import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.bodi"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.bodi"
        minSdk = 29
        targetSdk = 36
        versionCode = 11
        versionName = "11.0"
        // Real phones. `-Pemulator` adds the processor that emulators have.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") + if (providers.gradleProperty("emulator").isPresent) listOf("x86_64") else emptyList() }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // For trying on your own phone. A store release needs its own private key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1,*.version}" }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

/** The models for "Hey Bodi". Fetched while building and checked, rather than kept in git. */
val wakeModels: Configuration by configurations.creating { isTransitive = false }

abstract class WakeModels : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val downloads: ConfigurableFileCollection
    @get:Input abstract val sha256: MapProperty<String, String>
    @get:OutputDirectory abstract val into: DirectoryProperty
    @get:Inject abstract val archives: ArchiveOperations
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun run() {
        for (f in downloads) {
            val sum = f.inputStream().use { s -> MessageDigest.getInstance("SHA-256").also { d -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }.digest() }.joinToString("") { "%02x".format(it) }
            check(sha256.get().values.contains(sum)) { "${f.name} is not the file it should be: $sum" }
        }
        files.sync {
            into(this@WakeModels.into.dir("wake"))
            downloads.filter { it.name.endsWith(".onnx") }.forEach { f -> from(f) { rename { "voice.onnx" } } }
            from(archives.tarTree(archives.bzip2(downloads.first { it.name.endsWith(".bz2") }))) {
                include("*/tokens.txt", "*/encoder-*.int8.onnx", "*/decoder-epoch-12-avg-2-chunk-16-left-64.onnx", "*/joiner-*.int8.onnx")
                eachFile { path = if (name == "tokens.txt") name else "${name.substringBefore('-')}.onnx" }
                includeEmptyDirs = false
            }
        }
    }
}

val fetchWakeModels = tasks.register<WakeModels>("wakeModels") {
    downloads.from(wakeModels)
    sha256.put("words", "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a")
    // Nothing is taken from this one here, but it is code, so it is checked with the others.
    sha256.put("library", "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087")
    sha256.put("voices", "98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5")
}
androidComponents { onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(fetchWakeModels, WakeModels::into) } }

dependencies {
    val library = "k2-fsa:sherpa-onnx-static-link-onnxruntime:2.0.4@aar"
    implementation(library)
    wakeModels(library)
    wakeModels("k2-fsa:sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01:kws-models@tar.bz2")
    wakeModels("k2-fsa:3dspeaker_speech_campplus_sv_en_voxceleb_16k:speaker-recongition-models@onnx")
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}
