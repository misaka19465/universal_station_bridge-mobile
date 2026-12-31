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

package com.bg5geb.usbmobile.shared.reception

/** JTDX 2.2.159 Configuration.cpp 的接收报文配色。RGB 不含透明度，浅色和深色分别保存。 */
enum class DecodeColorRule(val lightRgb: Int, val darkRgb: Int, val defaultEnabled: Boolean) {
    MY_CALL(0xFF0000, 0xBF0000, true),
    CQ(0x000000, 0xE6DCD2, true),
    STANDARD(0x707070, 0x96ACA2, false),
    WORKED(0x00FF00, 0x00BF00, false),

    NEW_CQ_ZONE(0xC08000, 0x804000, false),
    NEW_ITU_ZONE(0x90B000, 0x507000, false),
    NEW_DXCC(0xC000C0, 0x800080, true),
    NEW_GRID(0x00A0A0, 0x006060, false),
    NEW_PREFIX(0x00A040, 0x006000, false),
    NEW_CALL(0xA0A030, 0x606000, true),

    BAND_CQ_ZONE(0xC0A080, 0x806040, false),
    BAND_ITU_ZONE(0xC0D0A0, 0x809060, false),
    BAND_DXCC(0xD080D0, 0x904090, true),
    BAND_GRID(0x80D0D0, 0x409090, false),
    BAND_PREFIX(0x50E090, 0x10A050, false),
    BAND_CALL(0xE0E070, 0xA0A030, true);

    fun defaultRgb(dark: Boolean): Int = if (dark) darkRgb else lightRgb
}

/** 仅存储与默认设置不同的项。键按规则名保存，新增或调整规则顺序不会改变既有配色。 */
class DecodeColors private constructor(private val overrides: Map<String, String>) {
    constructor(encoded: String) : this(
        encoded.lineSequence().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    )

    val encoded: String get() = overrides.entries.joinToString("\n") { "${it.key}=${it.value}" }
    val signOffAsCq: Boolean = flag("SIGN_OFF", true)
    val strikeWorked: Boolean = flag("strikeWorked", true)
    val markStandard: Boolean = !enabled(DecodeColorRule.STANDARD) && flag("markStandard", true)
    val invertColors: Boolean = flag("invertColors", false)

    fun enabled(rule: DecodeColorRule): Boolean = flag(rule.name, rule.defaultEnabled)

    fun rgb(rule: DecodeColorRule, dark: Boolean): Int =
        overrides[key(rule, dark)]?.toIntOrNull(16)?.takeIf { it in 0..0xFFFFFF } ?: rule.defaultRgb(dark)

    fun withEnabled(rule: DecodeColorRule, enabled: Boolean): DecodeColors {
        // NOTE: JTDX 的其他标准报文整行高亮和末尾标记互斥，也允许同时关闭。
        val palette = if (rule == DecodeColorRule.STANDARD && enabled) updated("markStandard", "false") else this
        return palette.updated(rule.name, enabled.takeUnless { it == rule.defaultEnabled }?.toString())
    }

    fun withRgb(rule: DecodeColorRule, dark: Boolean, rgb: Int): DecodeColors {
        if (rgb !in 0..0xFFFFFF) return this
        return updated(key(rule, dark), rgb.takeUnless { it == rule.defaultRgb(dark) }?.toString(16))
    }

    fun withSignOffAsCq(enabled: Boolean) = updated("SIGN_OFF", if (enabled) null else "false")
    fun withStrikeWorked(enabled: Boolean) = updated("strikeWorked", if (enabled) null else "false")
    fun withMarkStandard(enabled: Boolean): DecodeColors {
        val palette = if (enabled) withEnabled(DecodeColorRule.STANDARD, false) else this
        return palette.updated("markStandard", if (enabled) null else "false")
    }
    fun withInvertColors(enabled: Boolean) = updated("invertColors", if (enabled) "true" else null)

    private fun key(rule: DecodeColorRule, dark: Boolean) = rule.name + if (dark) ".dark" else ".light"
    private fun flag(key: String, default: Boolean) = overrides[key]?.toBooleanStrictOrNull() ?: default
    private fun updated(key: String, value: String?) =
        DecodeColors(if (value == null) overrides - key else overrides + (key to value))
}

/** 设置页分组，同组按 JTDX 的判定优先级排列。 */
object DecodeColorGroups {
    val global = DecodeColorRule.entries.filter { it.name.startsWith("NEW_") }
    val band = DecodeColorRule.entries.filter { it.name.startsWith("BAND_") }
}
