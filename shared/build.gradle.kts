import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    android {
        namespace = "com.bg5geb.usbmobile.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
        withHostTest {}
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            binaryOption("bundleId", "com.bg5geb.usbmobile.shared")
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            implementation(libs.ktor.client.cio)
            implementation(libs.ktor.client.websockets)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

tasks.withType<Test>().configureEach {
    val firmware = providers.environmentVariable("BRIDGE_ELF")
    if (firmware.isPresent) {
        inputs.file(firmware)
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("Local firmware process") { true }
        systemProperty("bridge.fixtures", providers.environmentVariable("BRIDGE_FIXTURES")
            .getOrElse(rootDir.resolve("../universal_station_bridge-firmware/tests/esp32").absolutePath))
    }
}
