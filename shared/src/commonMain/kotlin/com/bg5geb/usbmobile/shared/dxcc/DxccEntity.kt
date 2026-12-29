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

package com.bg5geb.usbmobile.shared.dxcc

import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.reception.ReceptionSession

/**
 * 现行 ARRL DXCC 实体元数据（语言无关；各语言实体名称由两端原生 i18n 资源目录提供）。
 *
 * @property code ADIF/ARRL 标准 DXCC 实体编号（1..522）。
 * @property primaryPrefix 标准主前缀（如 `BY`、`JA`、`K`、`UA9`）。
 * @property continent 所属大洲二字码（`AF`/`AN`/`AS`/`EU`/`NA`/`OC`/`SA`）。
 * @property cqZone 实体默认 CQ 分区。
 * @property ituZone 实体默认 ITU 分区。
 */
data class DxccEntity(
    val code: Int,
    val primaryPrefix: String,
    val continent: String,
    val cqZone: Int,
    val ituZone: Int,
) {
    /** 两端 i18n 资源表共用的实体词条键（如 `dxcc_318`、`dxcc_339`）。 */
    val localizationKey: String get() = "dxcc_$code"
}

/**
 * 离线呼号前缀 DXCC 解析器（覆盖全部 340 个现行 ARRL DXCC 实体，无需联网查询）。
 * 支持标准呼号、异地便携前后缀（如 `BV2/BG5GEB`、`BG5GEB/KH6`、`W1AW/VP2E`）、
 * 呼号分区后缀（如 `OH1ABC/0`、`SV1ABC/9`、`UA1ABC/9`）与特殊斜杠前缀（如 `SV2RSG/A`、`KH8/S`）。
 */
object DxccResolver {
    private const val CODE_ANTARCTICA = 13
    private const val CODE_GUANTANAMO_BAY = 105
    private const val CODE_MOUNT_ATHOS = 180
    private const val CODE_UNITED_STATES = 291

    private val NON_DXCC_MOBILE_SUFFIXES = setOf("MM", "AM")
    private val NON_LOCATION_SUFFIXES = setOf(
        "P", "M", "A", "B", "R", "T",
        "QRP", "QRPP", "LH", "LGT", "FF",
        "SOTA", "POTA", "IOTA", "JOTA", "YL",
        "AG", "AE", "KT", "ND",
    )
    private val NON_CALLSIGN_TOKENS = setOf(
        "CQ", "DE", "QRZ", "RR73", "R73", "RRR", "73", "RO", "TU", "TNX",
    )
    private val GRID4_REGEX = Regex("[A-R]{2}[0-9]{2}")

    /** 全部 340 个现行 ARRL DXCC 实体。 */
    val entities: List<DxccEntity> get() = DxccTable.entities

    /** 按 ADIF/ARRL 实体编号查询。 */
    fun byCode(code: Int): DxccEntity? = DxccTable.byCode[code]

    /**
     * 按呼号前缀离线解析 DXCC 实体。
     * `/MM`（海事移动）、`/AM`（航空移动）、空值、占位符 `<...>` 与非呼号令牌均返回 null。
     */
    fun lookup(callsign: String?): DxccEntity? {
        val clean = normalizeCallsign(callsign) ?: return null
        val parts = clean.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        // 1. 按 ARRL DXCC 规则，海事移动（/MM）与航空移动（/AM）不计入任何 DXCC 实体。
        for (i in 1 until parts.size) {
            if (parts[i] in NON_DXCC_MOBILE_SUFFIXES) return null
        }

        // 2. 先匹配带斜杠的特殊 DXCC 前缀（如 SV/A、SV2RSG/A、KH8/S、FT/W、VP8/G、3D2/R、FO/M）。
        if (parts.size >= 2) {
            resolveSpecialSlash(parts)?.let { return it }
        }

        // 3. 剥离不改变 DXCC 实体的操作后缀（如 /P、/M、/QRP、/LH），始终保留首段。
        val coreParts = ArrayList<String>(parts.size)
        coreParts.add(parts[0])
        for (i in 1 until parts.size) {
            if (parts[i] !in NON_LOCATION_SUFFIXES) {
                coreParts.add(parts[i])
            }
        }

        // 4. 处理单数字异地分区后缀（如 OH1ABC/0 -> OH0、SV1ABC/9 -> SV9、UA1ABC/9 -> UA9）。
        // NOTE: 按 FCC/ARRL 规则，美国及属地呼号（K/N/W/AA..AL）带单数字 `/0`..`/9` 表示美国本土对应呼号区（291），
        // 不能替换前缀数字（否则 KH6ABC/4 会误判为中途岛 KH4、KG4ABC/4 会误判为关塔那摩湾 KG4）。
        if (coreParts.size == 2 && coreParts[1].length == 1 && coreParts[1][0] in '0'..'9') {
            val base = coreParts[0]
            if (isUsFccCallsign(base)) {
                return DxccTable.byCode[CODE_UNITED_STATES]
            }
            val shifted = replaceCallAreaDigit(base, coreParts[1][0])
            if (shifted != null) {
                matchToken(shifted, barePrefixAllowed = false)?.let { return it.entity }
            }
            return matchToken(base, barePrefixAllowed = false)?.entity
        }

        // 5. 处理两段及以上复合呼号（PREFIX/CALL 或 CALL/PREFIX），优先取便携地前缀段。
        if (coreParts.size >= 2) {
            return resolveCompound(coreParts[0], coreParts[1])
        }

        // 6. 单段呼号：排除网格、协议短语与纯字母/纯数字令牌后执行最长前缀匹配。
        val single = coreParts[0]
        if (!isPlausibleSingleCallsign(single)) return null
        return matchToken(single, barePrefixAllowed = false)?.entity
    }

    /**
     * 解析单条 FT8 报文发方电台的 DXCC 实体。
     * 传入 [reception] 时同时支持 DXpedition（Fox/Hound `i3=0, n3=1`）已解析哈希呼号。
     */
    fun lookupFt8Message(
        message: Ft8Message,
        reception: ReceptionSession? = null,
    ): DxccEntity? {
        val sender = reception?.resolveSenderCallsign(message) ?: message.plainCallsignFrom
        return lookup(sender)
    }

    private fun normalizeCallsign(raw: String?): String? {
        val stripped = raw?.trim()?.uppercase()?.removeSurrounding("<", ">")?.trim().orEmpty()
        if (stripped.length < 2 || stripped == "...") return null
        var hasLetter = false
        for (c in stripped) {
            val valid = (c in 'A'..'Z') || (c in '0'..'9') || c == '/'
            if (!valid) return null
            if (c in 'A'..'Z') hasLetter = true
        }
        return if (hasLetter) stripped else null
    }

    private fun resolveSpecialSlash(parts: List<String>): DxccEntity? {
        for (i in 0 until parts.lastIndex) {
            val pair = "${parts[i]}/${parts[i + 1]}"
            DxccTable.slashMap[pair]?.let { return it }
        }
        // NOTE: 阿索斯山电台常用 `SV2RSG/A`、`SV2ASP/A` 等带 `/A` 的 SV 呼号。
        if (parts.size >= 2 && parts[0].startsWith("SV") && parts[1] == "A") {
            return DxccTable.byCode[CODE_MOUNT_ATHOS]
        }
        return null
    }

    private fun resolveCompound(first: String, second: String): DxccEntity? {
        val mFirst = matchToken(first, barePrefixAllowed = true)
        val mSecond = matchToken(second, barePrefixAllowed = true)
        if (mFirst == null) return mSecond?.entity
        if (mSecond == null) return mFirst.entity

        val firstPrefixLike = mFirst.isExact || !hasLettersAfterCallDigit(first)
        val secondPrefixLike = mSecond.isExact || !hasLettersAfterCallDigit(second)
        if (firstPrefixLike && !secondPrefixLike) return mFirst.entity
        if (secondPrefixLike && !firstPrefixLike) return mSecond.entity

        return when {
            first.length < second.length -> mFirst.entity
            second.length < first.length -> mSecond.entity
            else -> mFirst.entity
        }
    }

    private data class PrefixMatch(
        val entity: DxccEntity,
        val isExact: Boolean,
    )

    private fun matchToken(token: String, barePrefixAllowed: Boolean): PrefixMatch? {
        if (token.isEmpty()) return null

        // NOTE: 美国南极科考站仅使用 `KC4AAA`..`KC4AAF`、`KC4USA`..`KC4USZ` 或裸便携前缀 `KC4`；
        // 普通 `KC4` 呼号（如 `KC4ABC`、`KC4TVZ`）属于美国本土（291）。
        if (token.startsWith("KC4")) {
            val isAntarctica = (barePrefixAllowed && token == "KC4") ||
                (token.length == 6 && token.startsWith("KC4AA") && token[5] in 'A'..'F') ||
                (token.length == 6 && token.startsWith("KC4US") && token[5] in 'A'..'Z')
            val code = if (isAntarctica) CODE_ANTARCTICA else CODE_UNITED_STATES
            val entity = DxccTable.byCode[code] ?: return null
            return PrefixMatch(entity = entity, isExact = token == "KC4")
        }

        // NOTE: 美国关塔那摩湾（KG4）按规则仅限 2×2 呼号（如 KG4AA）或裸便携前缀 `KG4`；
        // 1 字母或 3 字母后缀（如 KG4A、KG4ABC）属于美国本土（291）。
        if (token.startsWith("KG4")) {
            val isGuantanamo = (barePrefixAllowed && token == "KG4") ||
                (token.length == 5 && token[3] in 'A'..'Z' && token[4] in 'A'..'Z')
            val code = if (isGuantanamo) CODE_GUANTANAMO_BAY else CODE_UNITED_STATES
            val entity = DxccTable.byCode[code] ?: return null
            return PrefixMatch(entity = entity, isExact = token == "KG4")
        }

        val maxLen = minOf(token.length, DxccTable.maxPrefixLength)
        for (len in maxLen downTo 1) {
            val key = token.substring(0, len)
            val entity = DxccTable.prefixMap[key]
            if (entity != null) {
                return PrefixMatch(entity = entity, isExact = len == token.length)
            }
        }
        return null
    }

    private fun isPlausibleSingleCallsign(token: String): Boolean {
        if (token.length < 3) return false
        if (token in NON_CALLSIGN_TOKENS) return false
        if (token.length == 4 && GRID4_REGEX.matches(token)) return false
        var hasLetter = false
        var hasDigit = false
        for (c in token) {
            if (c in 'A'..'Z') hasLetter = true
            else if (c in '0'..'9') hasDigit = true
        }
        return hasLetter && hasDigit
    }

    /** 判断呼号是否属于美国 FCC 分配段（`K`/`N`/`W`/`AA`..`AL`）且包含分区数字。 */
    private fun isUsFccCallsign(token: String): Boolean {
        if (token.length < 3) return false
        val first = token[0]
        val usPrefix = first == 'K' || first == 'N' || first == 'W' ||
            (first == 'A' && token[1] in 'A'..'L')
        if (!usPrefix) return false
        return token.any { it in '0'..'9' }
    }

    /** 将呼号中位于字母之后的第一个分区数字替换为 [newDigit]，用于解析 `OH1ABC/0`、`9M2ABC/6` 等。 */
    private fun replaceCallAreaDigit(callsign: String, newDigit: Char): String? {
        var seenLetter = false
        for (i in callsign.indices) {
            val c = callsign[i]
            if (c in 'A'..'Z') {
                seenLetter = true
            } else if (c in '0'..'9' && seenLetter) {
                return callsign.substring(0, i) + newDigit
            }
        }
        return null
    }

    /** 判断呼号段在分区数字后是否仍跟有后缀字母（标准完整呼号通常为真，而裸前缀如 `BV2`/`KH6`/`DL` 为假）。 */
    private fun hasLettersAfterCallDigit(token: String): Boolean {
        var seenLetter = false
        var seenCallDigit = false
        for (c in token) {
            if (c in 'A'..'Z') {
                if (seenCallDigit) return true
                seenLetter = true
            } else if (c in '0'..'9' && seenLetter) {
                seenCallDigit = true
            }
        }
        return false
    }
}
