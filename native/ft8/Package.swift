// swift-tools-version: 6.0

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

import PackageDescription

let package = Package(
    name: "FT8Core",
    platforms: [
        .iOS(.v16),
        .macOS(.v13),
    ],
    products: [
        .library(name: "CFt8Core", targets: ["CFt8Core"]),
    ],
    targets: [
        .target(
            name: "CFt8Core",
            path: ".",
            exclude: [
                "CMakeLists.txt",
                "LICENSE",
                "ft8_lib/LICENSE",
                "ft8_lib/fft/COPYING",
                "ft8_lib/common/wave.c",
                "ft8_lib/common/wave.h",
                "src/ft8_jni.c",
                "tests",
            ],
            sources: [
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
            ],
            publicHeadersPath: "include",
            cSettings: [
                .headerSearchPath("ft8_lib"),
                .headerSearchPath("ft8af_glue"),
                .headerSearchPath("include"),
                .define("_GNU_SOURCE"),
            ],
            linkerSettings: [
                .linkedLibrary("m"),
            ]
        ),
    ],
    cLanguageStandard: .c11
)
