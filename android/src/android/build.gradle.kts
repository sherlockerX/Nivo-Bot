// nanoMuse: AGP 9 compiles Kotlin itself (built-in Kotlin) and brings KGP 2.2.10; KSP 2.3 wants
// KGP 2.3.20 or later, so the classpath names 2.3.21, as
// developer.android.com/build/migrate-to-built-in-kotlin describes.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false // nanoMuse: AGP 9.5 for compileSdk 37.1
    // nanoMuse: no org.jetbrains.kotlin.android under AGP 9 (built-in Kotlin); the two compiler
    // plugins below and KSP follow the Kotlin version above.
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21" apply false
    id("com.google.devtools.ksp") version "2.3.12" apply false
}
