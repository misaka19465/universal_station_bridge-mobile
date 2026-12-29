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

/**
 * ADIF 3.1.5 标准业余无线电波段枚举及频率上下界（单位 Hz）。
 */
enum class AdifBand(
    val adifName: String,
    val lowerHz: Long,
    val upperHz: Long,
) {
    BAND_2190M("2190m", 135_700L, 137_800L),
    BAND_630M("630m", 472_000L, 479_000L),
    BAND_560M("560m", 501_000L, 504_000L),
    BAND_160M("160m", 1_800_000L, 2_000_000L),
    BAND_80M("80m", 3_500_000L, 4_000_000L),
    BAND_60M("60m", 5_060_000L, 5_450_000L),
    BAND_40M("40m", 7_000_000L, 7_300_000L),
    BAND_30M("30m", 10_100_000L, 10_150_000L),
    BAND_20M("20m", 14_000_000L, 14_350_000L),
    BAND_17M("17m", 18_068_000L, 18_168_000L),
    BAND_15M("15m", 21_000_000L, 21_450_000L),
    BAND_12M("12m", 24_890_000L, 24_990_000L),
    BAND_10M("10m", 28_000_000L, 29_700_000L),
    BAND_8M("8m", 40_000_000L, 45_000_000L),
    BAND_6M("6m", 50_000_000L, 54_000_000L),
    BAND_5M("5m", 54_000_001L, 69_900_000L),
    BAND_4M("4m", 70_000_000L, 71_000_000L),
    BAND_2M("2m", 144_000_000L, 148_000_000L),
    BAND_1_25M("1.25m", 222_000_000L, 225_000_000L),
    BAND_70CM("70cm", 420_000_000L, 450_000_000L),
    BAND_33CM("33cm", 902_000_000L, 928_000_000L),
    BAND_23CM("23cm", 1_240_000_000L, 1_300_000_000L),
    BAND_13CM("13cm", 2_300_000_000L, 2_450_000_000L),
    BAND_9CM("9cm", 3_300_000_000L, 3_500_000_000L),
    BAND_6CM("6cm", 5_650_000_000L, 5_925_000_000L),
    BAND_3CM("3cm", 10_000_000_000L, 10_500_000_000L),
    BAND_1_25CM("1.25cm", 24_000_000_000L, 24_250_000_000L),
    BAND_6MM("6mm", 47_000_000_000L, 47_200_000_000L),
    BAND_4MM("4mm", 75_500_000_000L, 81_000_000_000L),
    BAND_2_5MM("2.5mm", 119_980_000_000L, 123_000_000_000L),
    BAND_2MM("2mm", 134_000_000_000L, 149_000_000_000L),
    BAND_1MM("1mm", 241_000_000_000L, 250_000_000_000L),
    BAND_SUBMM("submm", 300_000_000_000L, 7_500_000_000_000L);

    fun containsHz(freqHz: Long): Boolean = freqHz in lowerHz..upperHz

    companion object {
        private val byLowerName: Map<String, AdifBand> = entries.associateBy { it.adifName }

        /** 按 ADIF 波段名（忽略大小写和前后空白）解析标准波段。 */
        fun parse(text: String?): AdifBand? {
            val clean = text?.trim()?.lowercase().orEmpty()
            if (clean.isEmpty()) return null
            return byLowerName[clean]
        }

        /** 将波段文本规范为标准小写形式；未知但非空波段保留小写以便兼容扩展频段。 */
        fun normalize(text: String?): String {
            val clean = text?.trim()?.lowercase().orEmpty()
            if (clean.isEmpty()) return ""
            return byLowerName[clean]?.adifName ?: clean
        }

        /** 根据精确频率（Hz）反推对应的 ADIF 标准波段；落在业余频段外返回 null。 */
        fun fromFreqHz(freqHz: Long): AdifBand? {
            if (freqHz <= 0L) return null
            return entries.firstOrNull { it.containsHz(freqHz) }
        }
    }
}

/**
 * 频率（整数 Hz）与 ADIF `FREQ`（MHz 十进制字符串）的无损转换工具。
 * 避免二进制浮点转换造成的 `14.074000000000001` 精度漂移。
 */
object AdifFrequency {
    private const val HZ_PER_MHZ = 1_000_000L
    private const val MAX_MHZ_WHOLE = Long.MAX_VALUE / HZ_PER_MHZ - 1L

    /**
     * 解析 ADIF MHz 频率字符串为整数 Hz（亚赫兹位按四舍五入取整）。
     * 仅接受正数值，非法或非正输入返回 null。
     */
    fun parseMhzToHz(mhzText: String?): Long? {
        val raw = mhzText?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val text = if (raw.startsWith("+")) raw.substring(1) else raw
        if (text.isEmpty() || text.startsWith("-")) return null

        val dotIndex = text.indexOf('.')
        if (dotIndex != -1 && text.indexOf('.', dotIndex + 1) != -1) return null

        val wholePart = if (dotIndex == -1) text else text.substring(0, dotIndex)
        val fracPart = if (dotIndex == -1) "" else text.substring(dotIndex + 1)
        if (wholePart.isEmpty() && fracPart.isEmpty()) return null
        if (!wholePart.all { it in '0'..'9' } || !fracPart.all { it in '0'..'9' }) return null

        val wholeMhz = if (wholePart.isEmpty()) 0L else wholePart.toLongOrNull() ?: return null
        if (wholeMhz > MAX_MHZ_WHOLE) return null

        var fracHz = 0L
        var scale = 100_000L
        val limit = minOf(fracPart.length, 6)
        for (i in 0 until limit) {
            fracHz += (fracPart[i] - '0') * scale
            scale /= 10L
        }
        val roundUp = fracPart.length > 6 && fracPart[6] >= '5'
        val totalHz = wholeMhz * HZ_PER_MHZ + fracHz + if (roundUp) 1L else 0L
        return totalHz.takeIf { it > 0L }
    }

    /**
     * 将整数 Hz 格式化为 ADIF MHz 字符串。
     * 例如：`14_074_000L` -> `"14.074"`，`14_075_500L` -> `"14.0755"`，`7_074_125L` -> `"7.074125"`。
     */
    fun formatHzToMhz(freqHz: Long, minFractionDigits: Int = 3): String {
        require(freqHz > 0L) { "Frequency must be positive: $freqHz" }
        val minDigits = minFractionDigits.coerceIn(0, 6)
        val whole = freqHz / HZ_PER_MHZ
        val frac = (freqHz % HZ_PER_MHZ).toString().padStart(6, '0')
        var end = 6
        while (end > minDigits && frac[end - 1] == '0') {
            end--
        }
        return if (end == 0) whole.toString() else "$whole.${frac.substring(0, end)}"
    }
}
