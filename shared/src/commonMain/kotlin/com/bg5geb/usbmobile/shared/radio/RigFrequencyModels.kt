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

import com.bg5geb.usbmobile.shared.bridge.LineCoding
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.log.AdifBand
import com.bg5geb.usbmobile.shared.log.AdifFrequency
import kotlin.math.abs

private val frequencyKhzPattern = Regex("""\+?([0-9]+)(?:[.,]([0-9]{1,3}))?""")

/**
 * Icom / 协谷 CI-V 电台地址校验、解析与十六进制格式化工具，供 Android Compose 与 iOS SwiftUI 设置界面共用。
 *
 * 合法电台地址范围为 `0x01..0xDF`（排除广播 `0x00`、控制器保留段 `0xE0..0xEF` 及帧定界/应答字节 `0xF0..0xFF`）。
 */
object CivAddress {
    const val MIN: Int = 0x01
    const val MAX: Int = 0xDF

    /** 判断整数值是否为合法的 CI-V 电台地址。 */
    fun isValid(address: Int): Boolean = address in MIN..MAX

    /**
     * 解析用户输入的十六进制 CI-V 地址（支持 `"70"`、`"0x70"`、`"70h"`、`"70H"`，忽略前后空白与大小写）。
     * 非法格式或超出 `0x01..0xDF` 返回 null。
     */
    fun parseHex(input: String?): Int? {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val hex = when {
            trimmed.startsWith("0x", ignoreCase = true) -> trimmed.substring(2)
            trimmed.endsWith("h", ignoreCase = true) -> trimmed.dropLast(1)
            else -> trimmed
        }
        if (hex.length !in 1..2 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return null
        }
        val value = hex.toIntOrNull(16) ?: return null
        return value.takeIf(::isValid)
    }

    /** 格式化为两位大写十六进制文本（如 `0x04` -> `"04"`、`0x70` -> `"70"`），适合输入框与本地存储。 */
    fun formatHex(address: Int): String =
        (address and 0xFF).toString(16).uppercase().padStart(2, '0')

    /** 格式化为带 `0x` 前缀的展示文本（如 `"0x70"`）。 */
    fun formatPrefixedHex(address: Int): String = "0x${formatHex(address)}"
}

/**
 * 当前对外有效频率（[RigFrequencyState.effectiveFreqHz]）的权威来源。
 *
 * NOTE: 后续频率显示、通联日志入库（`QsoDraftBuilder`）、已通联（B4）波段查询及发射前核频
 * 均应直接以 [RigFrequencyState.effectiveFreqHz] / [RigFrequencyState.effectiveBand] 为准，
 * 忠实反映电台上的实际频率，而不是直接读取 [RigFrequencyState.selectedFreqHz]。
 */
enum class FrequencySource {
    /** 既无电台实时回读，也无手动选择频率（`effectiveFreqHz == null`）。 */
    NONE,

    /** 来自电台串口实时回读，忠实代表电台当前实际频率。 */
    RIG,

    /** 当前电台型号不支持串口频率控制（如 AUX 通用音频或未选机型），以手动选择为准。 */
    MANUAL,

    /** 当前机型支持频率控制，但离线、串口未就绪或控制/回读失败，暂时回退至手动选择。 */
    MANUAL_FALLBACK,
}

/** 电台串口频率控制与定时回读链路状态。 */
enum class RigControlStatus {
    /** USB 未连接或设备快照尚未同步完成。 */
    DISCONNECTED,

    /** 当前机型不支持串口频率控制（如 AUX 通用音频或未知机型）。 */
    UNSUPPORTED,

    /** 当前机型支持频率控制，但对应控制串口未绑定或未就绪。 */
    PORT_NOT_READY,

    /** 控制串口已就绪，正在等待首次电台频率回读。 */
    SYNCING,

    /** 定时回读正常，已实时同步电台频率。 */
    SYNCED,

    /** 频率下发或连续回读失败，已回退至手动选择频率，并继续按周期尝试恢复。 */
    CONTROL_FAILED,
}

/** 单次调用 [RadioFrequencySession.selectFrequency] 的执行结果分类。 */
enum class FrequencyControlOutcome {
    /** 命令已下发且电台回读确认到达目标频率（在协议分辨率允许误差内）。 */
    APPLIED,

    /** 当前机型无串口频率控制（如 AUX），仅更新手动选择频率。 */
    MANUAL_ONLY,

    /** 离线、串口未就绪或串口通信失败，已回退至手动选择频率。 */
    FALLBACK_MANUAL,

    /** 电台串口在线，但电台明确拒绝了该频率（如超出频段或处于存储信道），保留电台实际频率。 */
    REJECTED_BY_RADIO,

    /** 命令已发送且串口回读正常，但电台实际停留在另一频率（如按键锁定或存储模式），保留电台实际频率。 */
    READBACK_MISMATCH,

    /** 目标频率超出当前协议可编码范围，未下发无效帧。 */
    OUT_OF_RANGE,

    /** 当前处于发射状态（TX），为避免发射中改频已跳过本次串口下发。 */
    DEFERRED_TX,
}

/** 最近一次主动选频 / 调频操作的回执摘要。 */
data class FrequencyControlResult(
    val requestedFreqHz: Long,
    val actualRigFreqHz: Long?,
    val outcome: FrequencyControlOutcome,
    val atUtcMillis: Long,
)

/** 频率变化记录条目的触发原因。 */
enum class FrequencyRecordReason {
    /** 定时回读或被动监听发现电台实际频率变化。 */
    RIG_READBACK,

    /** 主动调频下发并经电台回读确认。 */
    RIG_SET_CONFIRMED,

    /** 无串口控制机型下的手动选频。 */
    MANUAL_SELECTED,

    /** 控制失败、离线或端口未就绪后回退到手动选择频率。 */
    FALLBACK_TO_MANUAL,
}

/**
 * 单条有效频率变化快照，供日志记录与解码时隙按时间戳回溯当时的真实电台频率。
 */
data class FrequencyRecord(
    /** 单调递增记录序号。 */
    val sequenceId: Long,
    /** 当时生效的频率（Hz）。 */
    val freqHz: Long,
    /** 由 [freqHz] 推导的 ADIF 标准波段；落在业余频段外时为 null。 */
    val band: AdifBand?,
    /** 该记录的频率来源（电台实测或手动回退）。 */
    val source: FrequencySource,
    /** 记录发生时连接的电台机型。 */
    val radioName: RadioName,
    /** 记录生效的 UTC 毫秒时间戳。 */
    val recordedAtUtcMillis: Long,
    val reason: FrequencyRecordReason,
    /** 失效时刻（不含），null 表示当前仍有效。 */
    val validUntilUtcMillis: Long? = null,
) {
    val bandName: String get() = band?.adifName.orEmpty()
    val displayMhz: String get() = AdifFrequency.formatHzToMhz(freqHz, minFractionDigits = 3)
}

/**
 * 电台频率控制与定时回读内核配置。
 *
 * 除默认参数外，保留波特率、停止位与 CI-V 地址覆盖项，供后续设置界面按需接入。
 */
data class RigControlConfig(
    /** 定时回读周期（毫秒），默认 1 秒。 */
    val pollIntervalMillis: Long = 1_000L,
    /** 单次串口读取/应答超时（毫秒）。 */
    val commandTimeoutMillis: Long = 600L,
    /** 无显式 ACK 协议（八重洲/建伍 CAT）写频后等待电台稳定再回读的间隔（毫秒）。 */
    val settleDelayMillis: Long = 120L,
    /** 已同步后允许连续回读失败的次数，达到阈值后判定控制失败并回退至手动选择。 */
    val maxConsecutivePollFailures: Int = 3,
    /** 内存中保留的频率变化历史上限条数。 */
    val maxHistorySize: Int = 200,
    /** 可选自定义串口波特率（为空时沿用当前已确认编码或机型默认速率）。 */
    val baudRateOverride: Int? = null,
    /** 可选自定义停止位（1 或 2；为空时按固件机型规则自动决定）。 */
    val stopBitsOverride: Int? = null,
    /** 可选自定义 CI-V 地址（`0x01..0xDF`；为空时使用机型默认地址并在协谷多地址机型上自动探测）。 */
    val civAddressOverride: Int? = null,
    /** 是否在串口编码未初始化或存在覆盖项时自动调用 `setCoding` / 硬件握手 `setSignals`。 */
    val autoConfigureSerial: Boolean = true,
) {
    init {
        require(pollIntervalMillis >= 50L) { "pollIntervalMillis must be >= 50: $pollIntervalMillis" }
        require(commandTimeoutMillis >= 50L) { "commandTimeoutMillis must be >= 50: $commandTimeoutMillis" }
        require(settleDelayMillis >= 0L) { "settleDelayMillis must be >= 0: $settleDelayMillis" }
        require(maxConsecutivePollFailures >= 1) { "maxConsecutivePollFailures must be >= 1: $maxConsecutivePollFailures" }
        require(maxHistorySize >= 1) { "maxHistorySize must be >= 1: $maxHistorySize" }
        require(baudRateOverride == null || baudRateOverride > 0) { "Invalid baudRateOverride: $baudRateOverride" }
        require(stopBitsOverride == null || stopBitsOverride in 1..2) { "Invalid stopBitsOverride: $stopBitsOverride" }
        require(civAddressOverride == null || CivAddress.isValid(civAddressOverride)) {
            "Invalid civAddressOverride: $civAddressOverride"
        }
    }

    companion object {
        val DEFAULT = RigControlConfig()
    }
}

/**
 * 电台频率控制与记录内核的统一对外状态快照，供 Android Compose 与 iOS SwiftUI 共用订阅。
 *
 * **下游接入约定（后续接入频率显示、解码上下文与通联日志时必须遵守）：**
 * - 频率显示、日志入库（如 `QsoDraftBuilder.forFt8(dialFreqHz = state.effectiveFreqHz, ...)`）和
 *   B4 波段判定（`QsoLogSession.checkWorked(..., band = state.effectiveBandName)`）**必须读取
 *   [effectiveFreqHz] / [effectiveBand]**，而不得直接读取 [selectedFreqHz]；
 * - 当串口回读有效时（[source] == [FrequencySource.RIG]），[effectiveFreqHz] 始终忠实反映电台当前实际频率
 *   （即使用户手动旋转电台飞梭或电台拒绝了选频指令）；
 * - 当电台不支持频率控制（如 AUX 通用音频）或串口控制/回读失败时，[effectiveFreqHz] 自动回退至 [selectedFreqHz]。
 */
data class RigFrequencyState(
    val active: Boolean = false,
    /** 当前连接和电台状态是否允许用户选频，包括仅作手动标记的机型。 */
    val canSelectFrequency: Boolean = false,
    /** 已受理选频，尚未完成写入及回读。 */
    val changingFrequency: Boolean = false,
    val radioName: RadioName = RadioName.UNKNOWN,
    val modelId: Int = 0,
    val protocol: RigProtocolFamily = RigProtocolFamily.NONE,
    val supportsFrequencyControl: Boolean = false,
    val controlPort: Port? = null,
    val activeCoding: LineCoding? = null,
    val baudRateOverride: Int? = null,
    val stopBitsOverride: Int? = null,
    /** 当前生效的 CI-V 地址（覆盖值、已锁定的探测值或当前探针地址）；非 CI-V 机型为 null。 */
    val activeCivAddress: Int? = null,
    /** 当前机型的原厂默认 CI-V 地址（供设置界面展示默认值/占位提示）；非 CI-V 机型为 null。 */
    val defaultCivAddress: Int? = null,
    /** 用户在设置中显式指定的 CI-V 地址覆盖值；null 表示跟随机型默认或自动探测。 */
    val civAddressOverride: Int? = null,
    /** 当前机型建议的 CI-V 候选地址列表（如协谷常见地址，供界面快捷选择）；非 CI-V 机型为空。 */
    val suggestedCivAddresses: List<Int> = emptyList(),
    val controlStatus: RigControlStatus = RigControlStatus.DISCONNECTED,
    /**
     * 界面显示与日志记录共用的当前频率（Hz）。
     * 串口回读有效时等于 [rigFreqHz]；无频率控制或控制/回读失败时回退为 [selectedFreqHz]。
     */
    val effectiveFreqHz: Long? = null,
    val source: FrequencySource = FrequencySource.NONE,
    /** 最近一次经串口回读确认的电台实际频率（Hz）；断连、切机型或未读到时为 null。 */
    val rigFreqHz: Long? = null,
    /** 最近一次确认 [rigFreqHz] 的 UTC 毫秒时间戳。 */
    val rigFreqUpdatedAtUtcMillis: Long? = null,
    /** 操作员手动选择的目标频率（Hz）；仅作控制目标与失败回退使用，不可直接替代 [effectiveFreqHz] 显示或记日志。 */
    val selectedFreqHz: Long? = null,
    val activeVfo: ActiveVfo = ActiveVfo.UNKNOWN,
    val consecutivePollFailures: Int = 0,
    val lastControlResult: FrequencyControlResult? = null,
    /** 当前机型支持的频段大类（短波 / 6m / 2m / 70cm），供后续界面按机型显隐频段。 */
    val supportedSegments: Set<BandSegment> = Ft8Frequencies.standardSegments,
    val availableBaudRates: List<Int> = emptyList(),
    /** 按时间倒序排列（最新在前）的有效频率变化记录，便于回溯通联开始时刻的真实频率。 */
    val history: List<FrequencyRecord> = emptyList(),
) {
    /** 由 [effectiveFreqHz] 推导的权威 ADIF 标准波段（供日志与 B4 查询使用）。 */
    val effectiveBand: AdifBand? get() = effectiveFreqHz?.let(AdifBand::fromFreqHz)

    /** 权威波段小写名（如 `"20m"`），未落入标准波段或无频率时为空串。 */
    val effectiveBandName: String get() = effectiveBand?.adifName.orEmpty()

    /** 权威频率的精确 MHz 文本（如 `"14.074"`、`"14.07425"`）。 */
    val effectiveFreqMhzString: String?
        get() = effectiveFreqHz?.takeIf { it > 0L }?.let { AdifFrequency.formatHzToMhz(it) }

    /** 回读失败时不勾选回退值，允许重选同一频率重试。 */
    fun isCurrentFrequency(freqHz: Long): Boolean =
        source != FrequencySource.MANUAL_FALLBACK && effectiveFreqHz == freqHz

    /** FT8 选频列表。旋钮调到非预设频点时，临时插入当前频率。 */
    val ft8DialOptions: List<Ft8Frequency>
        get() = Ft8Frequencies.dialOptions(radioName, effectiveFreqHz?.takeIf(::isCurrentFrequency))

    /** 手动选频以 kHz 输入，最多三位小数。格式无效或机型不支持该波段时返回 null。 */
    fun parseFrequencyKhz(input: String): Ft8Frequency? {
        val (whole, fraction) = frequencyKhzPattern.matchEntire(input.trim())?.destructured ?: return null
        val hz = (whole + fraction.padEnd(3, '0')).toLongOrNull() ?: return null
        return Ft8Frequencies.dialEntry(radioName, hz)
    }

    val rigBand: AdifBand? get() = rigFreqHz?.let(AdifBand::fromFreqHz)
    val rigFreqMhzString: String?
        get() = rigFreqHz?.takeIf { it > 0L }?.let { AdifFrequency.formatHzToMhz(it) }

    val selectedBand: AdifBand? get() = selectedFreqHz?.let(AdifBand::fromFreqHz)
    val selectedFreqMhzString: String?
        get() = selectedFreqHz?.takeIf { it > 0L }?.let { AdifFrequency.formatHzToMhz(it) }

    /** 当前机型是否使用 CI-V 地址（用于界面决定是否展示 CI-V 地址设置项）。 */
    val supportsCivAddress: Boolean get() = protocol == RigProtocolFamily.ICOM_CIV

    /** 当前生效 CI-V 地址的两位十六进制文本（如 `"70"`）。 */
    val activeCivAddressHex: String? get() = activeCivAddress?.let(CivAddress::formatHex)

    /** 当前机型默认 CI-V 地址的两位十六进制文本（如 `"70"`）。 */
    val defaultCivAddressHex: String? get() = defaultCivAddress?.let(CivAddress::formatHex)

    /** 当前自定义 CI-V 覆盖地址的两位十六进制文本；未覆盖时为 null。 */
    val civAddressOverrideHex: String? get() = civAddressOverride?.let(CivAddress::formatHex)

    /** 当前有效频率是否由电台实时回读背书。 */
    val isRigFrequencyAuthoritative: Boolean
        get() = source == FrequencySource.RIG && effectiveFreqHz != null

    /** 当前有效频率是否与手动选择的频率一致（容忍当前协议四舍五入半步进误差，如 FT-817/857 的 ±5 Hz）。 */
    val matchesSelection: Boolean
        get() {
            val eff = effectiveFreqHz ?: return false
            val sel = selectedFreqHz ?: return false
            val tolerance = RadioRigProfiles.forName(radioName).frequencyMatchToleranceHz
            return abs(eff - sel) <= tolerance
        }

    /** 若当前有效频率恰好命中某条 FT8 预设频率，返回对应条目。 */
    val matchedFt8Frequency: Ft8Frequency?
        get() = effectiveFreqHz?.let(Ft8Frequencies::findByFreqHz)

    /** 返回适合当前电台机型展示的 FT8 预设频率列表（自动按短波 / 6m / 2m / 70cm 过滤）。 */
    fun visibleFt8Frequencies(
        primaryOnly: Boolean = false,
        includeOther: Boolean = false,
    ): List<Ft8Frequency> = Ft8Frequencies.forModel(
        radioName = radioName,
        primaryOnly = primaryOnly,
        includeOther = includeOther,
    )

    /**
     * 查询指定 UTC 时刻正在生效的频率。失联且无手动回退时返回 null。
     * 用于通联结束写日志时回溯通联开始时刻的真实电台频率。
     */
    fun frequencyAt(utcMillis: Long): FrequencyRecord? =
        history.firstOrNull { it.recordedAtUtcMillis <= utcMillis }
            ?.takeIf { it.validUntilUtcMillis == null || utcMillis < it.validUntilUtcMillis }

    /** 回溯指定 UTC 时刻生效的波段名；历史为空时沿用当前有效波段。 */
    fun bandNameAt(utcMillis: Long): String =
        if (history.isEmpty()) effectiveBandName else frequencyAt(utcMillis)?.bandName.orEmpty()
}
