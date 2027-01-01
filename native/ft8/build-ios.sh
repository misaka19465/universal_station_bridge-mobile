#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-or-later
set -eu
cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:$PATH"
case "$PLATFORM_NAME" in
    iphoneos) target=aarch64-apple-ios ;;
    iphonesimulator) target=aarch64-apple-ios-sim ;;
    *) exit 1 ;;
esac
cargo rustc --release --locked --target "$target" --target-dir target --lib --crate-type staticlib
cp "target/$target/release/libft8core.a" "$BUILT_PRODUCTS_DIR/libft8core.a"
