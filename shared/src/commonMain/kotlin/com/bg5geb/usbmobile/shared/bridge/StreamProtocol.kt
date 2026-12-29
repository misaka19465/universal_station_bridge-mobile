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

data class LineCoding(val baud: Int, val bits: Int, val parity: Int, val stop: Int) {
    internal fun valid() = baud in 1..10_000_000 && bits in 5..8 && parity in 0..2 && stop in 1..2
    internal fun command(): String {
        if (!valid()) reject(ResultCode.INVALID)
        return "coding $baud $bits $parity $stop"
    }
}

data class Lines(
    val coding: LineCoding?,
    val usb: Int,
    val webSocket: Int,
    val outputs: Int,
    val uartState: Int,
    val credit: Int,
)

private fun String.decimal(max: Int = Int.MAX_VALUE): Int {
    expectFrame(isNotEmpty() && all { it in '0'..'9' })
    return toIntOrNull()?.takeIf { it <= max } ?: throw BridgeException(Failure.MALFORMED)
}

internal fun serialReply(text: String, command: String, length: Int = 0): Lines? {
    val fields = text.split(' ')
    expectFrame(fields.size >= 2 && (fields[0] == command || fields[0] == "error"))
    val rc = enumValue<ResultCode>(fields[1].decimal())
    if (fields[0] == "write") {
        expectFrame(fields.size == 3)
        val count = fields[2].decimal(length)
        if (rc != ResultCode.OK) throw BridgeException(Failure.REJECTED, rc, count)
        expectFrame(count == length)
    } else if (fields[0] == "lines" && rc == ResultCode.OK) {
        expectFrame(fields.size == 11)
        val coding = LineCoding(fields[2].decimal(), fields[3].decimal(), fields[4].decimal(), fields[5].decimal())
        expectFrame(coding.valid() || coding == LineCoding(0, 0, 0, 0))
        val outputs = fields[8].decimal(31)
        expectFrame(outputs and 4 == 0 || outputs and 8 != 0)
        return Lines(coding.takeIf { it.baud != 0 }, fields[6].decimal(3), fields[7].decimal(3),
            outputs, fields[9].decimal(127), fields[10].decimal(123))
    } else {
        expectFrame(fields.size == 2 && !(fields[0] == "error" && rc == ResultCode.OK))
        if (rc != ResultCode.OK) reject(rc)
    }
    return null
}

internal fun audioReply(text: String): Direction {
    val fields = text.split(' ')
    if (fields.size == 2 && fields[0] in listOf("pcm", "error")) {
        val code = enumValue<ResultCode>(fields[1].decimal())
        expectFrame(code != ResultCode.OK)
        reject(code)
    }
    expectFrame(fields.size == 3 && fields[0] == "direction")
    val direction = Direction.entries.firstOrNull { it.name.lowercase() == fields[1] }
        ?: throw BridgeException(Failure.MALFORMED)
    val code = enumValue<ResultCode>(fields[2].decimal())
    if (code != ResultCode.OK) reject(code)
    return direction
}

const val SAMPLE_RATE = 48_000
internal const val BLOCK_SAMPLES = SAMPLE_RATE / 100

internal fun decodePcm(bytes: ByteArray): ShortArray {
    expectFrame(bytes.size == BLOCK_SAMPLES * 2)
    return ShortArray(BLOCK_SAMPLES) { bytes.u16(it * 2).toShort() }
}

internal fun encodePcm(samples: ShortArray, offset: Int): ByteArray {
    // NOTE: 尾包补零至 10 ms，避免最后一块不满 DMA 周期。
    val bytes = ByteArray(2 * BLOCK_SAMPLES)
    repeat((samples.size - offset).coerceIn(0, BLOCK_SAMPLES)) { bytes.put16(2 * it, samples[offset + it].toInt()) }
    return bytes
}
