plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

// VoxCtrl's voice command rules (docs/voice-commands.md): the `voxctrl-commands`
// and `voxctrl-segments` crates from the VoxCtrl repository at the commit
// pinned in gradle.properties, fetched (those two folders only) into
// build/voxctrl-commands, where
// native/voxcommands/Cargo.toml looks for it. app/build.gradle.kts builds the
// same JNI library for the phone.
val voxctrlCommit = providers.gradleProperty("VOXCTRL_COMMANDS_COMMIT").get()
val voxctrlDir = rootProject.layout.buildDirectory.dir("voxctrl-commands").get().asFile
val voxcommandsDir = rootProject.file("native/voxcommands")

val fetchVoxctrlCommands by tasks.registering {
    description = "Checks out VoxCtrl's crates/voxctrl-commands and crates/voxctrl-segments at $voxctrlCommit."
    inputs.property("commit", voxctrlCommit)
    outputs.dir(voxctrlDir)
    doLast {
        fun git(vararg args: String): String {
            val process = ProcessBuilder("git", *args).directory(voxctrlDir).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed:\n$out" }
            return out.trim()
        }
        val head = if (File(voxctrlDir, ".git").exists()) runCatching { git("rev-parse", "HEAD") }.getOrDefault("") else ""
        if (head != voxctrlCommit) {
            voxctrlDir.deleteRecursively()
            voxctrlDir.mkdirs()
            git("init", "-q")
            git("remote", "add", "origin", "https://github.com/JRufer/VoxCtrl.git")
            git("sparse-checkout", "set", "--no-cone", "/crates/voxctrl-commands/", "/crates/voxctrl-segments/")
            git("fetch", "-q", "--depth", "1", "--filter=blob:none", "origin", voxctrlCommit)
            git("-c", "advice.detachedHead=false", "checkout", "-q", "FETCH_HEAD")
            check(git("rev-parse", "HEAD") == voxctrlCommit) { "VoxCtrl checkout is not $voxctrlCommit" }
        }
    }
}

// The JNI library for the computer running the tests, so they exercise the
// real rules. Needs Rust (cargo) on the PATH.
val hostVoxcommandsTarget = rootProject.layout.buildDirectory.dir("voxcommands-host").get().asFile
val buildVoxcommandsHost by tasks.registering(Exec::class) {
    description = "Builds libvoxcommands for this computer, for the core tests."
    dependsOn(fetchVoxctrlCommands)
    inputs.dir(voxcommandsDir.resolve("src"))
    inputs.file(voxcommandsDir.resolve("Cargo.toml"))
    inputs.file(voxcommandsDir.resolve("Cargo.lock"))
    inputs.dir(voxctrlDir)
    outputs.dir(hostVoxcommandsTarget.resolve("release"))
    commandLine(
        "cargo", "build", "--release", "--locked",
        "--manifest-path", voxcommandsDir.resolve("Cargo.toml").path,
        "--target-dir", hostVoxcommandsTarget.path,
    )
}

dependencies {
    // HPKE with the X-Wing KEM and ChaCha20-Poly1305, for a hosted agent's
    // sealed transport (VoxagentCrypto). The lightweight API only; no JCA provider.
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}

tasks.test {
    dependsOn(buildVoxcommandsHost)
    // VoxCommands loads libvoxcommands from here.
    systemProperty("java.library.path", hostVoxcommandsTarget.resolve("release").absolutePath)
    // The typing tests decode swipes against the real bundled word list, word pairs and misspellings.
    val wordList = rootProject.file("app/src/main/assets/words_en.txt")
    val wordPairs = rootProject.file("app/src/main/assets/bigrams_en.txt")
    val misspellings = rootProject.file("app/src/main/assets/misspellings_en.txt")
    inputs.file(wordList)
    inputs.file(wordPairs)
    inputs.file(misspellings)
    // HandsFreeTest runs the desktop's hands-free corpus, from the pinned VoxCtrl checkout.
    systemProperty(
        "voxkeys.handsfreecorpus",
        voxctrlDir.resolve("crates/voxctrl-commands/tests/hands_free_corpus.txt").absolutePath,
    )
    systemProperty("voxkeys.wordlist", wordList.absolutePath)
    systemProperty("voxkeys.wordpairs", wordPairs.absolutePath)
    systemProperty("voxkeys.misspellings", misspellings.absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
