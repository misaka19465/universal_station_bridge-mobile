// swift-tools-version: 6.0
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
