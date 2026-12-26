import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// One version, from gradle.properties. versionCode is derived from it
// (0.1.0 -> 100, 1.4.12 -> 10412) so the two cannot drift apart: Android
// installs an update only when versionCode has gone up.
val versionNameValue = providers.gradleProperty("VERSION_NAME").get()
val versionCodeValue = versionNameValue.substringBefore('-').split('.').let { parts ->
    require(parts.size == 3 && parts.all { it.toIntOrNull() != null } && parts[1].toInt() < 100 && parts[2].toInt() < 100) {
        "VERSION_NAME must be MAJOR.MINOR.PATCH with MINOR and PATCH below 100, got '$versionNameValue'"
    }
    parts[0].toInt() * 10_000 + parts[1].toInt() * 100 + parts[2].toInt()
}

// The release signing key never lives in the repository. A release build is
// signed only when these are set (the release workflow sets them from
// repository secrets; see docs/release-signing.md). Without them,
// assembleRelease still compiles but its APK is unsigned and cannot be
// installed.
val releaseKeystore: String? = System.getenv("VOXKEYS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

// transcribe.cpp, the speech library for on-device transcription
// (app/src/main/cpp, docs/on-device.md): the release the VoxCtrl desktop app
// uses, fetched once into the build folder and checked against its commit
// before CMake builds it for each ABI.
val transcribeTag = "v0.6.0"
val transcribeCommit = "fcdf11ce393741db1bf7a84c9d3b6d74c6684866"
val transcribeDir = layout.buildDirectory.dir("transcribe.cpp-$transcribeTag").get().asFile
val fetchTranscribe by tasks.registering {
    description = "Clones transcribe.cpp $transcribeTag for the on-device speech engine."
    outputs.dir(transcribeDir)
    doLast {
        fun git(vararg args: String, dir: File? = null): String {
            val process = ProcessBuilder("git", *args).directory(dir).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed:\n$out" }
            return out.trim()
        }
        val head = if (File(transcribeDir, ".git").exists()) git("rev-parse", "HEAD", dir = transcribeDir) else ""
        if (head != transcribeCommit) {
            transcribeDir.deleteRecursively()
            git(
                "-c", "advice.detachedHead=false", "clone", "--depth", "1", "--branch", transcribeTag,
                "https://github.com/handy-computer/transcribe.cpp.git", transcribeDir.path,
            )
            val cloned = git("rev-parse", "HEAD", dir = transcribeDir)
            check(cloned == transcribeCommit) { "transcribe.cpp $transcribeTag is $cloned, expected $transcribeCommit" }
        }
    }
}

// The Rust JNI libraries in native/: each is built with cargo for every ABI
// and linked with the NDK's clang into build/rust-jni/<abi>, which the APK
// packs. Needs Rust; rustup adds the Android targets on first use.
val rustJniLibs = layout.buildDirectory.dir("rust-jni").get().asFile
val rustMinSdk = 29
val rustAbis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")

/**
 * Builds lib[lib].so from native/[lib] for the phone's ABIs. [extraRustflags]
 * adds target flags per ABI.
 */
fun registerRustJni(task: String, lib: String, extraRustflags: Map<String, String> = emptyMap()) =
    tasks.register(task) {
        description = "Builds lib$lib.so for the phone's ABIs."
        val crate = rootProject.file("native/$lib")
        inputs.dir(crate.resolve("src"))
        inputs.file(crate.resolve("Cargo.toml"))
        inputs.file(crate.resolve("Cargo.lock"))
        outputs.files(rustAbis.keys.map { rustJniLibs.resolve("$it/lib$lib.so") })
        val ndk = androidComponents.sdkComponents.ndkDirectory
        val targetDir = layout.buildDirectory.dir("$lib-target").get().asFile
        doLast {
            fun run(vararg args: String, env: Map<String, String> = emptyMap()) {
                val builder = ProcessBuilder(*args).redirectErrorStream(true)
                builder.environment().putAll(env)
                val process = builder.start()
                val out = process.inputStream.bufferedReader().readText()
                check(process.waitFor() == 0) { "${args.joinToString(" ")} failed:\n$out" }
            }
            val os = System.getProperty("os.name").lowercase()
            val host = when {
                os.contains("mac") -> "darwin-x86_64" // the NDK ships x86-64 host tools only, run by Rosetta on Apple silicon
                os.contains("win") -> "windows-x86_64"
                else -> "linux-x86_64"
            }
            val bin = ndk.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
            // Already there on a machine that has built before; quick when it is.
            runCatching { run("rustup", "target", "add", *rustAbis.values.toTypedArray()) }
            for ((abi, triple) in rustAbis) {
                val clang = bin.resolve("$triple$rustMinSdk-clang" + if (host.startsWith("windows")) ".cmd" else "")
                val prefix = "CARGO_TARGET_${triple.uppercase().replace('-', '_')}"
                // 16 KB pages, as for the on-device engine (CMakeLists.txt).
                val rustflags = listOfNotNull("-C link-arg=-Wl,-z,max-page-size=16384", extraRustflags[abi]).joinToString(" ")
                run(
                    "cargo", "build", "--release", "--locked", "--target", triple,
                    "--manifest-path", crate.resolve("Cargo.toml").path,
                    "--target-dir", targetDir.path,
                    env = mapOf(
                        "${prefix}_LINKER" to clang.path,
                        "${prefix}_RUSTFLAGS" to rustflags,
                        "CC_$triple" to clang.path,
                        "AR_$triple" to bin.resolve("llvm-ar").path,
                    ),
                )
                val out = rustJniLibs.resolve(abi).apply { mkdirs() }
                targetDir.resolve("$triple/release/lib$lib.so").copyTo(out.resolve("lib$lib.so"), overwrite = true)
            }
        }
    }

// The voice command rules (docs/voice-commands.md): native/voxcommands, the
// JNI layer over VoxCtrl's voxctrl-commands crate (fetched by
// :core:fetchVoxctrlCommands).
val buildVoxcommands = registerRustJni("buildVoxcommands", "voxcommands")
buildVoxcommands.configure {
    dependsOn(":core:fetchVoxctrlCommands")
    inputs.dir(rootProject.layout.buildDirectory.dir("voxctrl-commands"))
}

// The on-phone reply voice (docs/on-device.md): native/voxphonon, Gradium's
// Phonon runtime. Its math kernels are chosen when it is compiled, so arm64
// is built for the dot-product and half-float instructions every phone with
// Android 10 and a 64-bit ARM v8.2 core has (the transcription engine makes
// the same choice). The x86_64 build (emulators) stays generic.
val buildVoxphonon = registerRustJni(
    "buildVoxphonon", "voxphonon",
    extraRustflags = mapOf("arm64-v8a" to "-C target-feature=+neon,+dotprod,+fp16"),
)

// The experimental NeuTTS reply voice (docs/on-device.md, "NeuTTS"):
// native/voxneutts, Neuphonic's C++ runtime with a JNI layer, and the voices,
// word lists and licences it needs in the APK. A CMake project of its own,
// because its ggml and transcribe.cpp's can't be in one. Not on Windows:
// its ICU is built by a shell script.
abstract class BuildVoxneutts @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory abstract val source: DirectoryProperty
    @get:Internal abstract val ndk: DirectoryProperty
    @get:Internal abstract val sdk: DirectoryProperty
    @get:Internal abstract val work: DirectoryProperty
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val jni: DirectoryProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction
    fun build() {
        exec.exec {
            environment("ANDROID_NDK", ndk.get().asFile.path)
            // The CMake the Android build installs, else the computer's own.
            environment("CMAKE", sdk.get().file("cmake/3.22.1/bin/cmake").asFile.path)
            commandLine(
                listOf("bash", source.get().file("build.sh").asFile.path, work.get().asFile.path, jni.get().asFile.path, assets.get().asFile.path) +
                    abis.get(),
            )
        }
    }
}
val buildVoxneutts = tasks.register<BuildVoxneutts>("buildVoxneutts") {
    description = "Builds libvoxneutts.so for the phone's ABIs, and its assets."
    source = rootProject.layout.projectDirectory.dir("native/voxneutts")
    ndk = androidComponents.sdkComponents.ndkDirectory
    sdk = androidComponents.sdkComponents.sdkDirectory
    work = layout.buildDirectory.dir("voxneutts")
    abis = rustAbis.keys.toList()
}
androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildVoxneutts, BuildVoxneutts::jni)
        variant.sources.assets?.addGeneratedSourceDirectory(buildVoxneutts, BuildVoxneutts::assets)
    }
}

android {
    namespace = "ai.voxctrl.keys"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.voxctrl.keys"
        // Android 10. The keyboard relies on switchToPreviousInputMethod (28)
        // and the system day/night theme (29); fold awareness needs 30 and is
        // skipped below that.
        minSdk = 29
        targetSdk = 36
        versionCode = versionCodeValue
        versionName = versionNameValue
        // Only for the README screenshots (src/androidTest); see .github/workflows/screenshots.yml.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Phones (every Galaxy Z Fold) and the x86-64 emulator the screenshots run on.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DFETCHCONTENT_SOURCE_DIR_TRANSCRIBE=${transcribeDir.path}",
                    "-DFETCHCONTENT_FULLY_DISCONNECTED=ON",
                )
                // Optimised even in debug builds: an unoptimised model runs many times slower.
                cFlags += "-O3"
                cppFlags += "-O3"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        releaseKeystore?.let { keystore ->
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("VOXKEYS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VOXKEYS_KEY_ALIAS")
                keyPassword = System.getenv("VOXKEYS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            // Bouncy Castle's classes for newer Java (a multi-release jar):
            // Android uses the base classes, so these would only add size.
            excludes += "META-INF/versions/**"
        }
    }

    sourceSets {
        getByName("main").java.srcDirs("src/main/kotlin")
        getByName("main").jniLibs.srcDir(rustJniLibs)
        getByName("androidTest").java.srcDirs("src/androidTest/kotlin")
    }
}

kotlin {
    jvmToolchain(17)
}

tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach {
    dependsOn(fetchTranscribe)
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildVoxcommands, buildVoxphonon)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.window)
    implementation(libs.androidx.window.java)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
