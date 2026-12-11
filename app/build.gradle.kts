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

// The voice command rules (docs/voice-commands.md): native/voxcommands, the
// JNI layer over VoxCtrl's voxctrl-commands crate (fetched by
// :core:fetchVoxctrlCommands), built with cargo for each ABI and linked with
// the NDK's clang. Needs Rust; rustup adds the Android targets on first use.
val voxcommandsDir = rootProject.file("native/voxcommands")
val voxcommandsJniLibs = layout.buildDirectory.dir("voxcommands-jni").get().asFile
val voxcommandsMinSdk = 29
val voxcommandsAbis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")

val buildVoxcommands by tasks.registering {
    description = "Builds libvoxcommands.so for the phone's ABIs."
    dependsOn(":core:fetchVoxctrlCommands")
    inputs.dir(voxcommandsDir.resolve("src"))
    inputs.file(voxcommandsDir.resolve("Cargo.toml"))
    inputs.file(voxcommandsDir.resolve("Cargo.lock"))
    inputs.dir(rootProject.layout.buildDirectory.dir("voxctrl-commands"))
    outputs.dir(voxcommandsJniLibs)
    val ndk = androidComponents.sdkComponents.ndkDirectory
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
        val targetDir = layout.buildDirectory.dir("voxcommands-target").get().asFile
        // Already there on a machine that has built before; quick when it is.
        runCatching { run("rustup", "target", "add", *voxcommandsAbis.values.toTypedArray()) }
        for ((abi, triple) in voxcommandsAbis) {
            val clang = bin.resolve("$triple$voxcommandsMinSdk-clang" + if (host.startsWith("windows")) ".cmd" else "")
            val prefix = "CARGO_TARGET_${triple.uppercase().replace('-', '_')}"
            run(
                "cargo", "build", "--release", "--locked", "--target", triple,
                "--manifest-path", voxcommandsDir.resolve("Cargo.toml").path,
                "--target-dir", targetDir.path,
                env = mapOf(
                    "${prefix}_LINKER" to clang.path,
                    // 16 KB pages, as for the on-device engine (CMakeLists.txt).
                    "${prefix}_RUSTFLAGS" to "-C link-arg=-Wl,-z,max-page-size=16384",
                    "CC_$triple" to clang.path,
                    "AR_$triple" to bin.resolve("llvm-ar").path,
                ),
            )
            val out = voxcommandsJniLibs.resolve(abi).apply { mkdirs() }
            targetDir.resolve("$triple/release/libvoxcommands.so").copyTo(out.resolve("libvoxcommands.so"), overwrite = true)
        }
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
        getByName("main").jniLibs.srcDir(voxcommandsJniLibs)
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
    dependsOn(buildVoxcommands)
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
