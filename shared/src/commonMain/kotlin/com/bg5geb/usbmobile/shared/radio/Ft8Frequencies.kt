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

package com.bg5geb.usbmobile.shared.radio

import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.log.AdifBand
import com.bg5geb.usbmobile.shared.log.AdifFrequency

/**
 * 电台频段大类。
 *
 * 用于按电台型号能力显隐预设频率列表（如仅短波机型只展示 [HF]，短波+6M 机型展示 [HF] 与 [BAND_6M]，
 * 全波段机型展示 [HF]、[BAND_6M]、[BAND_2M]、[BAND_70CM]）。
 */
enum class BandSegment {
    /** 短波大类（含业余习惯归入短波的 160m，以及 80m–10m）。 */
    HF,

    /** 6 米波段（50 MHz）。 */
    BAND_6M,

    /** 2 米波段（144 MHz）。 */
    BAND_2M,

    /** 70 厘米波段（430/432 MHz）。 */
    BAND_70CM,

    /** 非常规、区域性或变频/微波频段（630m、8m、4m、1.25m、23cm 及以上）。 */
    OTHER,
}

/** FT8 预设频率的用途分类。 */
enum class Ft8FrequencyUsage {
    /** 全球通用主频。 */
    GLOBAL_PRIMARY,

    /** 洲际 DX 常用频点（如 6m 50.323 MHz）。 */
    INTERCONTINENTAL_DX,

    /** 日本（JA）区域常用频点。 */
    REGIONAL_JA,

    /** 辅助或特定地区频点。 */
    ALTERNATE,
}

/**
 * 单条 FT8 预设频率（USB / DATA-USB 抑制载波频率，单位 Hz）。
 *
 * 每个 [band] 在 [Ft8Frequencies.all] 中有且仅有一条 [primary] 为 `true` 的主频。
 */
data class Ft8Frequency(
    val freqHz: Long,
    val band: AdifBand,
    val segment: BandSegment,
    val primary: Boolean,
    val usage: Ft8FrequencyUsage,
) {
    /** ADIF 标准波段名（如 `"20m"`、`"6m"`、`"2m"`、`"70cm"`）。 */
    val bandName: String get() = band.adifName

    /** 精确 MHz 展示文本（无浮点漂移，至少保留 3 位小数，如 `"14.074"`、`"0.4742"`）。 */
    val displayMhz: String get() = AdifFrequency.formatHzToMhz(freqHz, minFractionDigits = 3)

    /** 选频行沿用 JTDX 的主频星号和三位分组，预留三位整数以对齐等宽字体的小数点。 */
    val pickerMhz: String
        get() {
            val digits = AdifFrequency.formatHzToMhz(freqHz, minFractionDigits = 6)
            val marker = if (primary) "*" else " "
            return (marker + digits.dropLast(3) + "\u00A0" + digits.takeLast(3)).padStart(12)
        }
}

/**
 * FT8 标准工作频率目录。
 *
 * 覆盖短波（160m–10m）、6m、2m、70cm 及扩展波段的常用 FT8 频率，
 * 并为每个波段明确标记唯一主频（[Ft8Frequency.primary]）。
 */
object Ft8Frequencies {
    /** 常规界面默认按机型显隐的四个核心频段大类：短波 / 6m / 2m / 70cm。 */
    val standardSegments: Set<BandSegment> = setOf(
        BandSegment.HF,
        BandSegment.BAND_6M,
        BandSegment.BAND_2M,
        BandSegment.BAND_70CM,
    )

    /** 全部预设 FT8 频率，按频率升序排列。 */
    val all: List<Ft8Frequency> = listOf(
        // 630m（扩展中波）
        Ft8Frequency(474_200L, AdifBand.BAND_630M, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),

        // 短波（160m–10m）
        Ft8Frequency(1_810_000L, AdifBand.BAND_160M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(1_840_000L, AdifBand.BAND_160M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(1_908_000L, AdifBand.BAND_160M, BandSegment.HF, primary = false, Ft8FrequencyUsage.REGIONAL_JA),

        Ft8Frequency(3_531_000L, AdifBand.BAND_80M, BandSegment.HF, primary = false, Ft8FrequencyUsage.REGIONAL_JA),
        Ft8Frequency(3_567_000L, AdifBand.BAND_80M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(3_573_000L, AdifBand.BAND_80M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(3_585_000L, AdifBand.BAND_80M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        Ft8Frequency(5_126_000L, AdifBand.BAND_60M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(5_357_000L, AdifBand.BAND_60M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(5_362_000L, AdifBand.BAND_60M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        Ft8Frequency(7_041_000L, AdifBand.BAND_40M, BandSegment.HF, primary = false, Ft8FrequencyUsage.REGIONAL_JA),
        Ft8Frequency(7_056_000L, AdifBand.BAND_40M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(7_071_000L, AdifBand.BAND_40M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(7_074_000L, AdifBand.BAND_40M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(7_080_000L, AdifBand.BAND_40M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        Ft8Frequency(10_131_000L, AdifBand.BAND_30M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(10_133_000L, AdifBand.BAND_30M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(10_136_000L, AdifBand.BAND_30M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(10_143_000L, AdifBand.BAND_30M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        Ft8Frequency(14_071_000L, AdifBand.BAND_20M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(14_074_000L, AdifBand.BAND_20M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(14_090_000L, AdifBand.BAND_20M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        Ft8Frequency(18_095_000L, AdifBand.BAND_17M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(18_100_000L, AdifBand.BAND_17M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(21_074_000L, AdifBand.BAND_15M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(21_091_000L, AdifBand.BAND_15M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(24_911_000L, AdifBand.BAND_12M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(24_915_000L, AdifBand.BAND_12M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(28_074_000L, AdifBand.BAND_10M, BandSegment.HF, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(28_095_000L, AdifBand.BAND_10M, BandSegment.HF, primary = false, Ft8FrequencyUsage.ALTERNATE),

        // 8m（扩展地区频段）
        Ft8Frequency(40_680_000L, AdifBand.BAND_8M, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),

        // 6m
        Ft8Frequency(50_310_000L, AdifBand.BAND_6M, BandSegment.BAND_6M, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(50_313_000L, AdifBand.BAND_6M, BandSegment.BAND_6M, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(50_323_000L, AdifBand.BAND_6M, BandSegment.BAND_6M, primary = false, Ft8FrequencyUsage.INTERCONTINENTAL_DX),

        // 4m（IARU 1 区部分国家开放）
        Ft8Frequency(70_100_000L, AdifBand.BAND_4M, BandSegment.OTHER, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(70_154_000L, AdifBand.BAND_4M, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),

        // 2m
        Ft8Frequency(144_174_000L, AdifBand.BAND_2M, BandSegment.BAND_2M, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(144_460_000L, AdifBand.BAND_2M, BandSegment.BAND_2M, primary = false, Ft8FrequencyUsage.REGIONAL_JA),

        // 1.25m（IARU 2 区）
        Ft8Frequency(222_065_000L, AdifBand.BAND_1_25M, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(222_174_000L, AdifBand.BAND_1_25M, BandSegment.OTHER, primary = false, Ft8FrequencyUsage.ALTERNATE),

        // 70cm
        Ft8Frequency(430_510_000L, AdifBand.BAND_70CM, BandSegment.BAND_70CM, primary = false, Ft8FrequencyUsage.REGIONAL_JA),
        Ft8Frequency(432_065_000L, AdifBand.BAND_70CM, BandSegment.BAND_70CM, primary = false, Ft8FrequencyUsage.ALTERNATE),
        Ft8Frequency(432_174_000L, AdifBand.BAND_70CM, BandSegment.BAND_70CM, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),

        // 微波 / 变频频段
        Ft8Frequency(1_296_174_000L, AdifBand.BAND_23CM, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(2_320_174_000L, AdifBand.BAND_13CM, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(3_400_174_000L, AdifBand.BAND_9CM, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(5_760_174_000L, AdifBand.BAND_6CM, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
        Ft8Frequency(10_368_174_000L, AdifBand.BAND_3CM, BandSegment.OTHER, primary = true, Ft8FrequencyUsage.GLOBAL_PRIMARY),
    )

    private val byFreqHz: Map<Long, Ft8Frequency> = all.associateBy { it.freqHz }
    private val primaryByBandMap: Map<AdifBand, Ft8Frequency> = all.filter { it.primary }.associateBy { it.band }

    /** 短波 / 6m / 2m / 70cm 四个常规大类的全部 FT8 频率。 */
    val standard: List<Ft8Frequency> = all.filter { it.segment in standardSegments }

    /** 全部波段的主频列表（每波段一条）。 */
    val primary: List<Ft8Frequency> = all.filter { it.primary }

    /** 短波 / 6m / 2m / 70cm 四个常规大类的主频列表（每波段一条）。 */
    val standardPrimary: List<Ft8Frequency> = standard.filter { it.primary }

    /** 默认参考频点：20m 全球主频 14.074 MHz。 */
    val defaultFrequency: Ft8Frequency = checkNotNull(byFreqHz[14_074_000L])

    /** 按频段大类筛选 FT8 频率列表。 */
    fun forSegments(segments: Set<BandSegment>, primaryOnly: Boolean = false): List<Ft8Frequency> =
        all.filter { it.segment in segments && (!primaryOnly || it.primary) }

    /**
     * 按电台型号能力筛选可展示的 FT8 频率列表。
     *
     * 默认仅返回该机型支持的短波 / 6m / 2m / 70cm 频段；传入 [includeOther] = `true` 可额外包含
     * 630m、4m、1.25m、微波等扩展频段（例如外接变频器或 AUX 通用音频场景）。
     */
    fun forModel(
        radioName: RadioName,
        primaryOnly: Boolean = false,
        includeOther: Boolean = false,
    ): List<Ft8Frequency> {
        val base = RadioRigProfiles.forName(radioName).supportedSegments
        val segments = if (includeOther) base + BandSegment.OTHER else base
        return forSegments(segments, primaryOnly = primaryOnly)
    }

    /** 返回指定波段下的全部 FT8 频率（按频率升序）。 */
    fun forBand(band: AdifBand): List<Ft8Frequency> = all.filter { it.band == band }

    /** 返回指定波段的主 FT8 频率；未收录该波段时返回 null。 */
    fun primaryForBand(band: AdifBand): Ft8Frequency? = primaryByBandMap[band]

    /** 按频率（Hz）精确匹配预设条目，非预设频点返回 null。 */
    fun findByFreqHz(freqHz: Long): Ft8Frequency? = byFreqHz[freqHz]

    // NOTE: JTDX 2.2.159 的 FT8 表不含 432.065。区域预设仍可用于识别外部调谐的频率。
    internal fun dialOptions(radioName: RadioName, currentHz: Long?): List<Ft8Frequency> {
        val options = forModel(radioName).filter {
            it.usage != Ft8FrequencyUsage.REGIONAL_JA && it.freqHz != 432_065_000L
        }
        if (currentHz == null || options.any { it.freqHz == currentHz }) return options
        val current = dialEntry(radioName, currentHz) ?: return options
        if (current.usage == Ft8FrequencyUsage.REGIONAL_JA) return options
        return (options + current).sortedBy { it.freqHz }
    }

    internal fun dialEntry(radioName: RadioName, hz: Long): Ft8Frequency? {
        val band = AdifBand.fromFreqHz(hz) ?: return null
        val segment = primaryForBand(band)?.segment ?: return null
        if (segment !in RadioRigProfiles.forName(radioName).supportedSegments) return null
        return findByFreqHz(hz) ?: Ft8Frequency(hz, band, segment, false, Ft8FrequencyUsage.ALTERNATE)
    }
}
