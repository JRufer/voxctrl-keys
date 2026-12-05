plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // The typing tests decode swipes against the real bundled word list and word pairs.
    val wordList = rootProject.file("app/src/main/assets/words_en.txt")
    val wordPairs = rootProject.file("app/src/main/assets/bigrams_en.txt")
    inputs.file(wordList)
    inputs.file(wordPairs)
    systemProperty("voxkeys.wordlist", wordList.absolutePath)
    systemProperty("voxkeys.wordpairs", wordPairs.absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
