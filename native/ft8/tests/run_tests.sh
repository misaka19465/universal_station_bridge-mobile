#!/usr/bin/env bash

# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU Affero General Public License as published
# by the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU Affero General Public License for more details.
#
# You should have received a copy of the GNU Affero General Public License
# along with this program.  If not, see <https://www.gnu.org/licenses/>.

set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(dirname "$here")"
ft8="$root/ft8_lib"
glue="$root/ft8af_glue"
CC="${CC:-cc}"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

allocation_flags=()
if [[ "$(uname -s)" == Linux ]]; then
    allocation_flags=(-DTEST_ALLOC_FAILURE -Wl,--wrap=malloc,--wrap=calloc)
fi

"$CC" "${allocation_flags[@]}" -std=c11 -O2 -D_GNU_SOURCE -Wall -Wextra \
    -Wno-unused-function -Wno-deprecated-non-prototype -Wno-sign-compare -Wno-unused-parameter \
    -I "$root/include" -I "$ft8" -I "$glue" \
    "$here/test_ft8_core.c" \
    "$root/src/ft8_core.c" \
    "$root/src/ft8_resample.c" \
    "$ft8/ft8/encode.c" \
    "$ft8/ft8/decode.c" \
    "$ft8/ft8/ldpc.c" \
    "$ft8/ft8/osd.c" \
    "$ft8/ft8/crc.c" \
    "$ft8/ft8/message.c" \
    "$ft8/ft8/pack.c" \
    "$ft8/ft8/unpack.c" \
    "$ft8/ft8/text.c" \
    "$ft8/ft8/constants.c" \
    "$ft8/common/monitor.c" \
    "$ft8/common/wave.c" \
    "$ft8/fft/kiss_fft.c" \
    "$ft8/fft/kiss_fftr.c" \
    "$glue/gfsk.c" \
    "$glue/fft_display.c" \
    "$glue/ft8_subtract.c" \
    "$glue/ft8_fine.c" \
    "$glue/ft8_xslot.c" \
    -lm -o "$tmp/test_ft8_core"

"$tmp/test_ft8_core" "$here/testdata/websdr_test1.wav"
