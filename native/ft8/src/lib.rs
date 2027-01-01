// SPDX-License-Identifier: AGPL-3.0-or-later

#[cfg(not(target_os = "ios"))]
mod android;
#[cfg(any(target_os = "ios", test))]
mod apple;
mod audio;
mod codec;
mod decoder;
mod spectrum;
