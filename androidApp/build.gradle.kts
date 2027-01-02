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

import org.gradle.api.provider.Provider

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

@Suppress("UNCHECKED_CAST")
val appVersionPrefix = rootProject.extra["appVersionPrefix"] as Provider<String>
@Suppress("UNCHECKED_CAST")
val appVersionCode = rootProject.extra["appVersionCode"] as Provider<Int>
@Suppress("UNCHECKED_CAST")
val appCommitHash = rootProject.extra["appCommitHash"] as Provider<String>
@Suppress("UNCHECKED_CAST")
val appCommitDirty = rootProject.extra["appCommitDirty"] as Provider<Boolean>

abstract class CargoNdk : Exec() {
    @get:OutputDirectory abstract val output: DirectoryProperty
}

val ndk = androidComponents.sdkComponents.ndkDirectory
val buildAndroidFt8 = tasks.register<CargoNdk>("buildAndroidFt8") {
    val crate = rootDir.resolve("native/ft8")
    output.set(layout.buildDirectory.dir("generated/ft8/jniLibs"))
    val minSdk = libs.versions.android.minSdk.get()
    val ndkVersion = libs.versions.android.ndk.get()
    // NOTE: Cargo 不跟踪 NDK 链接器的环境变化，按工具链和 API 隔离缓存，避免复用旧动态库。
    val cargoTargetDir = layout.buildDirectory.dir("native/ft8/ndk-$ndkVersion/api-$minSdk")
    inputs.files(crate.resolve("Cargo.toml"), crate.resolve("Cargo.lock"), crate.resolve("rust-toolchain.toml"))
    inputs.dir(crate.resolve("src"))
    inputs.property("minSdk", minSdk)
    inputs.property("ndkVersion", ndkVersion)
    doFirst {
        val ndkHome = ndk.get().asFile
        environment("ANDROID_NDK_HOME", ndkHome)
        environment("ANDROID_NDK_ROOT", ndkHome)
    }
    workingDir(crate)
    commandLine(
        "cargo", "ndk", "-P", minSdk, "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86", "-t", "x86_64",
        "-o", output.get().asFile, "build", "--locked", "--release", "--target-dir", cargoTargetDir.get().asFile,
    )
}

android {
    namespace = "com.bg5geb.usbmobile"
    ndkVersion = libs.versions.android.ndk.get()
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.bg5geb.usbmobile"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = appVersionCode.get()
        versionName = "${appVersionPrefix.get()}+android-${appCommitHash.get()}${if (appCommitDirty.get()) "-dirty" else ""}"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "b+zh+Hans")
    }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildAndroidFt8, CargoNdk::output)
}

dependencies {
    implementation(project(":shared"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    testImplementation(kotlin("test-junit"))
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
