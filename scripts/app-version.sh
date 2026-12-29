#!/bin/sh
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

# NOTE: 输出可供 POSIX shell 求值的版本变量，供 Xcode 构建阶段与 CI 复用。
set -eu

repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
prefix=$(awk -F= '/^app\.version=/{gsub(/[[:space:]]/, "", $2); print $2; exit}' "$repo_root/gradle.properties")
: "${prefix:=0.1.0}"

count=$(git -C "$repo_root" rev-list --count HEAD 2>/dev/null || echo 1)
case "$count" in
  ''|*[!0-9]*|0) count=1 ;;
esac

hash=$(git -C "$repo_root" rev-parse --short HEAD 2>/dev/null || echo unknown)
: "${hash:=unknown}"

dirty=""
if [ -n "$(git -C "$repo_root" status --porcelain 2>/dev/null || true)" ]; then
  dirty="-dirty"
fi

printf 'APP_VERSION_PREFIX=%s\n' "$prefix"
printf 'APP_VERSION_CODE=%s\n' "$count"
printf 'APP_COMMIT_HASH=%s\n' "$hash"
printf 'APP_DIRTY_SUFFIX=%s\n' "$dirty"
printf 'ANDROID_VERSION_NAME=%s+android-%s%s\n' "$prefix" "$hash" "$dirty"
printf 'IOS_VERSION_NAME=%s+ios-%s%s\n' "$prefix" "$hash" "$dirty"
