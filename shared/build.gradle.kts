// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published
// by the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

import org.gradle.internal.os.OperatingSystem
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

val nativeFt8Dir = rootDir.resolve("native/ft8")
val hostNativeOutDir = layout.buildDirectory.dir("native-host")
val hostOs = OperatingSystem.current()
val hostLibName = if (hostOs.isMacOsX) "libft8core.dylib" else "libft8core.so"

val buildHostFt8Native = tasks.register<Exec>("buildHostFt8Native") {
    val sources = listOf(
        "ft8_lib/ft8/encode.c",
        "ft8_lib/ft8/decode.c",
        "ft8_lib/ft8/ldpc.c",
        "ft8_lib/ft8/osd.c",
        "ft8_lib/ft8/crc.c",
        "ft8_lib/ft8/message.c",
        "ft8_lib/ft8/pack.c",
        "ft8_lib/ft8/unpack.c",
        "ft8_lib/ft8/text.c",
        "ft8_lib/ft8/constants.c",
        "ft8_lib/common/monitor.c",
        "ft8_lib/fft/kiss_fft.c",
        "ft8_lib/fft/kiss_fftr.c",
        "ft8af_glue/gfsk.c",
        "ft8af_glue/fft_display.c",
        "ft8af_glue/ft8_subtract.c",
        "ft8af_glue/ft8_fine.c",
        "ft8af_glue/ft8_xslot.c",
        "src/ft8_core.c",
        "src/ft8_resample.c",
        "src/ft8_jni.c",
    ).map { nativeFt8Dir.resolve(it) }

    inputs.files(sources)
    inputs.dir(nativeFt8Dir.resolve("include"))
    inputs.dir(nativeFt8Dir.resolve("ft8_lib"))
    inputs.dir(nativeFt8Dir.resolve("ft8af_glue"))
    val outFile = hostNativeOutDir.map { it.file(hostLibName) }
    outputs.file(outFile)

    doFirst {
        hostNativeOutDir.get().asFile.mkdirs()
        val javaHome = File(System.getenv("JAVA_HOME") ?: System.getProperty("java.home"))
        val jniInclude = javaHome.resolve("include")
        val jniPlatformInclude = jniInclude.resolve(if (hostOs.isMacOsX) "darwin" else "linux")
        val cmd = mutableListOf(
            System.getenv("CC") ?: "cc",
            "-std=c11",
            "-O2",
            "-fPIC",
            if (hostOs.isMacOsX) "-dynamiclib" else "-shared",
            "-D_GNU_SOURCE",
            "-Wno-unused-function",
            "-Wno-deprecated-non-prototype",
            "-I${nativeFt8Dir.resolve("include").absolutePath}",
            "-I${nativeFt8Dir.resolve("ft8_lib").absolutePath}",
            "-I${nativeFt8Dir.resolve("ft8af_glue").absolutePath}",
            "-I${jniInclude.absolutePath}",
            "-I${jniPlatformInclude.absolutePath}",
        )
        cmd.addAll(sources.map { it.absolutePath })
        cmd.addAll(listOf("-lm", "-o", outFile.get().asFile.absolutePath))
        commandLine(cmd)
    }
}

tasks.withType<Test>().configureEach {
    inputs.files(buildHostFt8Native).withPropertyName("ft8NativeLibrary").withPathSensitivity(PathSensitivity.NAME_ONLY)
    inputs.dir(nativeFt8Dir.resolve("tests/testdata")).withPropertyName("ft8Fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("java.library.path", hostNativeOutDir.get().asFile.absolutePath)
    systemProperty("ft8.testdata", nativeFt8Dir.resolve("tests/testdata").absolutePath)

    val firmware = providers.environmentVariable("BRIDGE_ELF")
    if (firmware.isPresent) {
        inputs.file(firmware)
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("Local firmware process") { true }
        systemProperty("bridge.fixtures", providers.environmentVariable("BRIDGE_FIXTURES")
            .getOrElse(rootDir.resolve("../universal_station_bridge-firmware/tests/esp32").absolutePath))
    }
}
