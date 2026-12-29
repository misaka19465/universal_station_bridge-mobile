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

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// NOTE: 统一从 gradle.properties 与 Git 推导两端版本元数据，避免 Android 与 iOS 各自维护漂移。
val appVersionPrefix = providers.gradleProperty("app.version")
    .map { it.trim() }
    .orElse("0.1.0")

val appVersionCode = providers.exec {
    workingDir = rootDir
    commandLine("git", "rev-list", "--count", "HEAD")
    isIgnoreExitValue = true
}.let { exec ->
    exec.result.zip(exec.standardOutput.asText) { result, stdout ->
        if (result.exitValue == 0) stdout.trim().toIntOrNull()?.takeIf { it > 0 } ?: 1 else 1
    }
}

val appCommitHash = providers.exec {
    workingDir = rootDir
    commandLine("git", "rev-parse", "--short", "HEAD")
    isIgnoreExitValue = true
}.let { exec ->
    exec.result.zip(exec.standardOutput.asText) { result, stdout ->
        if (result.exitValue == 0) stdout.trim().ifEmpty { "unknown" } else "unknown"
    }
}

val appCommitDirty = providers.exec {
    workingDir = rootDir
    commandLine("git", "status", "--porcelain")
    isIgnoreExitValue = true
}.let { exec ->
    exec.result.zip(exec.standardOutput.asText) { result, stdout ->
        result.exitValue == 0 && stdout.trim().isNotEmpty()
    }
}

extra["appVersionPrefix"] = appVersionPrefix
extra["appVersionCode"] = appVersionCode
extra["appCommitHash"] = appCommitHash
extra["appCommitDirty"] = appCommitDirty
