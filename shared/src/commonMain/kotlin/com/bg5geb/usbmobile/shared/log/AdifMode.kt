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

package com.bg5geb.usbmobile.shared.log

/** 规范化后的 ADIF 模式与子模式对。 */
data class AdifModePair(
    val mode: String,
    val submode: String = "",
) {
    /** 用于展示与 B4 判重的有效模式名（优先子模式，如 FT4、USB、PSK31）。 */
    val effectiveMode: String
        get() = submode.ifBlank { mode }
}

/**
 * ADIF 3.1.5 MODE / SUBMODE 规范化工具。
 * 兼容把常见子模式（如 FT4、JS8、USB、LSB、PSK31）直接写入 MODE 字段的第三方日志。
 */
object AdifModeNormalizer {
    /** ADIF 3.1.5 常用子模式到父级 MODE 的映射表。 */
    private val submodeToParent: Map<String, String> = mapOf(
        // MFSK 子模式
        "FT4" to "MFSK",
        "FST4" to "MFSK",
        "FST4W" to "MFSK",
        "JS8" to "MFSK",
        "Q65" to "MFSK",
        "MFSK4" to "MFSK",
        "MFSK8" to "MFSK",
        "MFSK11" to "MFSK",
        "MFSK16" to "MFSK",
        "MFSK22" to "MFSK",
        "MFSK31" to "MFSK",
        "MFSK32" to "MFSK",
        "MFSK64" to "MFSK",
        "MFSK64L" to "MFSK",
        "MFSK128" to "MFSK",
        "MFSK128L" to "MFSK",
        "FSQCALL" to "MFSK",
        "SCAMP_FAST" to "MFSK",
        "SCAMP_SLOW" to "MFSK",
        "SCAMP_VSLOW" to "MFSK",
        "SCAMP_OO" to "MFSK",
        "SCAMP_OO_SLW" to "MFSK",
        // SSB 子模式
        "USB" to "SSB",
        "LSB" to "SSB",
        // CW 子模式
        "PCW" to "CW",
        // PSK 子模式
        "PSK31" to "PSK",
        "PSK63" to "PSK",
        "PSK63F" to "PSK",
        "PSK63RC4" to "PSK",
        "PSK63RC5" to "PSK",
        "PSK63RC10" to "PSK",
        "PSK63RC20" to "PSK",
        "PSK63RC32" to "PSK",
        "PSK125" to "PSK",
        "PSK250" to "PSK",
        "PSK500" to "PSK",
        "PSK1000" to "PSK",
        "BPSK31" to "PSK",
        "BPSK63" to "PSK",
        "BPSK125" to "PSK",
        "QPSK31" to "PSK",
        "QPSK63" to "PSK",
        "QPSK125" to "PSK",
        "QPSK250" to "PSK",
        "QPSK500" to "PSK",
        "8PSK125" to "PSK",
        "8PSK250" to "PSK",
        "8PSK500" to "PSK",
        "8PSK1000" to "PSK",
        "SIM31" to "PSK",
        // 数字语音子模式
        "C4FM" to "DIGITALVOICE",
        "DMR" to "DIGITALVOICE",
        "DSTAR" to "DIGITALVOICE",
        "FREEDV" to "DIGITALVOICE",
        "M17" to "DIGITALVOICE",
        // 其它常见子模式
        "JT9-1" to "JT9",
        "JT9-2" to "JT9",
        "JT9-5" to "JT9",
        "JT9-10" to "JT9",
        "JT9-30" to "JT9",
        "JT9A" to "JT9",
        "JT9B" to "JT9",
        "JT9C" to "JT9",
        "JT9D" to "JT9",
        "JT9E" to "JT9",
        "JT9E FAST" to "JT9",
        "JT9F" to "JT9",
        "JT9F FAST" to "JT9",
        "JT9G" to "JT9",
        "JT9G FAST" to "JT9",
        "JT9H" to "JT9",
        "JT9H FAST" to "JT9",
        "JT65A" to "JT65",
        "JT65B" to "JT65",
        "JT65B2" to "JT65",
        "JT65C" to "JT65",
        "JT65C2" to "JT65",
        "VARA HF" to "DYNAMIC",
        "VARA SATELLITE" to "DYNAMIC",
        "VARA FM 1200" to "DYNAMIC",
        "VARA FM 9600" to "DYNAMIC",
        "ASCI" to "RTTY",
        "OLIVIA 4/125" to "OLIVIA",
        "OLIVIA 4/250" to "OLIVIA",
        "OLIVIA 8/250" to "OLIVIA",
        "OLIVIA 8/500" to "OLIVIA",
        "OLIVIA 16/500" to "OLIVIA",
        "OLIVIA 16/1000" to "OLIVIA",
        "OLIVIA 32/1000" to "OLIVIA",
        "THOR4" to "THOR",
        "THOR5" to "THOR",
        "THOR8" to "THOR",
        "THOR11" to "THOR",
        "THOR16" to "THOR",
        "THOR22" to "THOR",
        "DOMINOEX" to "DOMINO",
        "DOMINOF" to "DOMINO",
        "DOM-M" to "DOMINO",
        "DOM4" to "DOMINO",
        "DOM5" to "DOMINO",
        "DOM8" to "DOMINO",
        "DOM11" to "DOMINO",
        "DOM16" to "DOMINO",
        "DOM22" to "DOMINO",
        "DOM44" to "DOMINO",
        "DOM88" to "DOMINO",
        "FMHELL" to "HELL",
        "FSKHELL" to "HELL",
        "HELL80" to "HELL",
        "HFSK" to "HELL",
        "PSKHELL" to "HELL",
        "SLOWHELL" to "HELL",
        "APRS" to "PKT",
        "ROS-EME" to "ROS",
        "ROS-HF" to "ROS",
        "ROS-MF" to "ROS",
    )

    /**
     * 将任意输入规范为符合 ADIF 3.1.5 的 `(mode, submode)`。
     * - 仅传入 `mode = "FT4"` 时自动规范为 `AdifModePair("MFSK", "FT4")`；
     * - 仅传入 `mode = "USB"` 时自动规范为 `AdifModePair("SSB", "USB")`；
     * - `mode = "FT8"` 保持为 `AdifModePair("FT8", "")`；
     * - 未知扩展模式（如 `"FT2"`）原样保留大写。
     */
    fun normalize(mode: String?, submode: String? = null): AdifModePair {
        val m = mode?.trim()?.uppercase().orEmpty()
        val s = submode?.trim()?.uppercase().orEmpty()

        if (m.isEmpty() && s.isEmpty()) return AdifModePair("", "")

        if (s.isNotEmpty()) {
            if (m.isEmpty()) {
                val parent = submodeToParent[s] ?: s
                return if (parent == s) AdifModePair(s, "") else AdifModePair(parent, s)
            }
            // NOTE: 部分工具同时写出 MODE=FT4 与 SUBMODE=FT4，避免重复。
            if (m == s) {
                val parent = submodeToParent[s]
                return if (parent != null) AdifModePair(parent, s) else AdifModePair(m, "")
            }
            return AdifModePair(m, s)
        }

        val parent = submodeToParent[m]
        return if (parent != null) AdifModePair(parent, m) else AdifModePair(m, "")
    }

    /** 计算展示与检索使用的有效模式名（子模式优先）。 */
    fun effectiveMode(mode: String?, submode: String? = null): String =
        normalize(mode, submode).effectiveMode
}
