plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // HPKE with the X-Wing KEM and ChaCha20-Poly1305, for a hosted agent's
    // sealed transport (VoxagentCrypto). The lightweight API only; no JCA provider.
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}

tasks.test {
    // The typing tests decode swipes against the real bundled word list, word pairs and misspellings.
    val wordList = rootProject.file("app/src/main/assets/words_en.txt")
    val wordPairs = rootProject.file("app/src/main/assets/bigrams_en.txt")
    val misspellings = rootProject.file("app/src/main/assets/misspellings_en.txt")
    inputs.file(wordList)
    inputs.file(wordPairs)
    inputs.file(misspellings)
    systemProperty("voxkeys.wordlist", wordList.absolutePath)
    systemProperty("voxkeys.wordpairs", wordPairs.absolutePath)
    systemProperty("voxkeys.misspellings", misspellings.absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
