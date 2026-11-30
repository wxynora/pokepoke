// Platform-free core: touch gestures, kiss detection, regions, heat map and the chat connector contract.
// Only a JVM target for now (the Android app consumes it); an iOS target can be added later with
// iosArm64() / iosSimulatorArm64() without touching commonMain.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
        }
    }
}
