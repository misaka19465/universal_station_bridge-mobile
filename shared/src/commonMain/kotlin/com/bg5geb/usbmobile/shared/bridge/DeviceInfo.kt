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

package com.bg5geb.usbmobile.shared.bridge

internal const val MAX_DEVICE_INFO_BYTES = 1024

/** USB 的 HTTP 设备信息。自动重连只比对完整 [apMac]，热点名仅包含后三个字节。 */
data class DeviceInfo(
    val apiVersion: Int,
    val product: String,
    val chip: String,
    val apMac: String,
    val ssid: String,
    val firmwareVersion: String,
    val firmwareBuild: String,
    val configVersion: Int,
) {
    val firmwareLabel get() = if (firmwareVersion.isEmpty()) firmwareBuild else "$firmwareVersion ($firmwareBuild)"
}

internal expect fun deviceInfoJson(bytes: ByteArray): Map<*, *>?

private val macFormat = Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")
private val buildFormat = Regex("[0-9a-fA-F]{8}")

internal fun decodeDeviceInfo(bytes: ByteArray): DeviceInfo {
    fun invalid(): Nothing = throw BridgeException(Failure.DEVICE_INFO_UNAVAILABLE)
    if (bytes.size !in 1..MAX_DEVICE_INFO_BYTES) invalid()
    val fields = deviceInfoJson(bytes) ?: invalid()
    fun text(key: String): String = fields[key] as? String ?: invalid()
    fun number(key: String): Int = (fields[key] as? Number)?.toString()?.toIntOrNull() ?: invalid()

    val version = number("api_version")
    val product = text("product")
    val mac = text("ap_mac")
    val ssid = text("ssid")
    val chip = text("chip")
    val firmware = text("firmware_version")
    val build = text("firmware_build")
    val config = number("config_version")
    if (version != 2 || product != "USB" || !macFormat.matches(mac) ||
        mac == "00:00:00:00:00:00" || mac[1].digitToInt(16) and 1 != 0 ||
        ssid != "USB-" + mac.takeLast(8).replace(":", "").uppercase() ||
        chip.length !in 1..32 || chip.any { it !in '!'..'~' } ||
        firmware.length > 31 || firmware.any { it !in ' '..'~' } ||
        !buildFormat.matches(build) || config != CONFIG_VERSION
    ) invalid()
    return DeviceInfo(version, product, chip, mac.uppercase(), ssid, firmware, build, config)
}
