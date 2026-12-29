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

import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.LineCoding
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.bridge.Rs232
import com.bg5geb.usbmobile.shared.bridge.SerialTarget
import com.bg5geb.usbmobile.shared.bridge.TargetKind

/** 电台串口频率控制协议族。 */
enum class RigProtocolFamily {
    /** 无串口频率控制协议（如 AUX 通用音频或未知机型），频率完全以手动选择为准。 */
    NONE,

    /** 八重洲新版 ASCII CAT（FT-450D 为 8 位 Hz，FT-891 为 9 位 Hz，以 `;` 结尾）。 */
    YAESU_NEWCAT,

    /** 八重洲老款 5 字节定长二进制 CAT（FT-817ND/FT-818、FT-857D/FT-897D，大端 10 Hz BCD）。 */
    YAESU_BINARY_5BYTE,

    /** 建伍 ASCII CAT（TS-480SAT、TS-50S、TS-440S、TS-450S，11 位 Hz，以 `;` 结尾）。 */
    KENWOOD_ASCII,

    /** 艾可慕 CI-V 与协谷兼容 CI-V（`FE FE <to> <from> <cmd> [data...] FD`，小端 BCD）。 */
    ICOM_CIV,
}

/**
 * 单个电台机型的串口频率控制与波段能力描述。
 *
 * 串口默认参数与可选波特率与 USB 固件 `catalog.c` / `coding.c` 保持一致。
 */
data class RadioRigProfile(
    val radioName: RadioName,
    val protocol: RigProtocolFamily,
    /** 该机型硬件覆盖的核心频段大类（短波 / 6m / 2m / 70cm），供后续界面显隐预设频段。 */
    val supportedSegments: Set<BandSegment>,
    /** 串口未初始化时的默认线路编码；无控制协议机型为 null。 */
    val defaultCoding: LineCoding? = null,
    /** 固件允许的串口波特率列表，首项为默认速率。 */
    val availableBaudRates: List<Int> = emptyList(),
    /** 协议频率分辨率（Hz）：ASCII 与 CI-V 为 1 Hz，FT-817/FT-857 二进制 CAT 为 10 Hz。 */
    val frequencyResolutionHz: Long = 1L,
    /** ASCII `FA` / `IF` 指令中的频率位数（FT-450D=8，FT-891=9，建伍=11，其余=0）。 */
    val asciiFreqDigits: Int = 0,
    /** CI-V 默认电台地址（如 IC-7000 为 `0x70`，IC-718 为 `0x5E`）。 */
    val defaultCivAddress: Int? = null,
    /**
     * 未显式指定自定义地址时，首次建链无应答可轮试的备选 CI-V 地址。
     * 仅用于不同固件版本存在多个默认模拟地址的协谷机型（如 G90S / G106C / X5105 / G1M）。
     */
    val alternateCivAddresses: List<Int> = emptyList(),
    /** CI-V 频率 BCD 字节长度（IC-735 为 4 字节，其余为 5 字节）。 */
    val civBcdBytes: Int = 0,
    /** 是否优先使用 CP2105 Enhanced（接口 0）作为 CAT 控制口（FT-891 双串口专用）。 */
    val prefersCp2105Enhanced: Boolean = false,
) {
    /** 当前机型是否具备串口频率控制与回读能力。 */
    val supportsFrequencyControl: Boolean get() = protocol != RigProtocolFamily.NONE

    /** 当前机型是否使用 CI-V 地址。 */
    val supportsCivAddress: Boolean get() = protocol == RigProtocolFamily.ICOM_CIV

    /** 频率比对允许的四舍五入误差上限（1 Hz 协议为 0 Hz，10 Hz 协议为 5 Hz）。 */
    val frequencyMatchToleranceHz: Long get() = frequencyResolutionHz / 2L

    /** 去重后的建议 CI-V 地址列表（默认地址在前，随后为备选地址）。 */
    val suggestedCivAddresses: List<Int>
        get() = if (!supportsCivAddress) {
            emptyList()
        } else {
            buildList {
                defaultCivAddress?.let { add(it and 0xFF) }
                alternateCivAddresses.forEach { addr ->
                    val masked = addr and 0xFF
                    if (masked !in this) add(masked)
                }
            }
        }

    /** 判断该机型是否覆盖指定频段大类。 */
    fun supportsSegment(segment: BandSegment): Boolean = segment in supportedSegments

    /** 返回该机型可展示的 FT8 预设频率列表。 */
    fun ft8Frequencies(primaryOnly: Boolean = false, includeOther: Boolean = false): List<Ft8Frequency> {
        val segments = if (includeOther) supportedSegments + BandSegment.OTHER else supportedSegments
        return Ft8Frequencies.forSegments(segments, primaryOnly = primaryOnly)
    }
}

/**
 * 全部固件已知机型的频率控制配置表及串口路由解析规则。
 */
object RadioRigProfiles {
    private val HF_ONLY = setOf(BandSegment.HF)
    private val HF_6M = setOf(BandSegment.HF, BandSegment.BAND_6M)
    private val HF_VU = setOf(BandSegment.HF, BandSegment.BAND_6M, BandSegment.BAND_2M, BandSegment.BAND_70CM)

    private val YAESU_NEWCAT_BAUDS = listOf(4800, 9600, 19200, 38400)
    private val YAESU_CAT_BAUDS = listOf(4800, 9600, 38400)
    private val TS480_BAUDS = listOf(4800, 9600, 19200, 38400, 57600, 115200)
    private val KENWOOD_SLOT_BAUDS = listOf(4800)
    private val CIV_AUTO_BAUDS = listOf(9600, 1200, 4800, 19200)
    private val XIEGU_BAUDS = listOf(19200)

    private val profiles: Map<RadioName, RadioRigProfile> = mapOf(
        // NOTE: 未选机型或 AUX 通用音频可接入任意外部电台，因此默认展示全部四个核心频段大类，但不发送串口 CAT。
        RadioName.UNKNOWN to RadioRigProfile(
            radioName = RadioName.UNKNOWN,
            protocol = RigProtocolFamily.NONE,
            supportedSegments = HF_VU,
        ),
        RadioName.AUX to RadioRigProfile(
            radioName = RadioName.AUX,
            protocol = RigProtocolFamily.NONE,
            supportedSegments = HF_VU,
        ),

        // 八重洲新版 ASCII CAT
        RadioName.FT450D to RadioRigProfile(
            radioName = RadioName.FT450D,
            protocol = RigProtocolFamily.YAESU_NEWCAT,
            supportedSegments = HF_6M,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = YAESU_NEWCAT_BAUDS,
            asciiFreqDigits = 8,
        ),
        RadioName.FT891 to RadioRigProfile(
            radioName = RadioName.FT891,
            protocol = RigProtocolFamily.YAESU_NEWCAT,
            supportedSegments = HF_6M,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = YAESU_NEWCAT_BAUDS,
            asciiFreqDigits = 9,
            prefersCp2105Enhanced = true,
        ),

        // 八重洲 5 字节二进制 CAT（10 Hz 分辨率，全波段 HF + 6m + 2m + 70cm）
        RadioName.FT817ND to RadioRigProfile(
            radioName = RadioName.FT817ND,
            protocol = RigProtocolFamily.YAESU_BINARY_5BYTE,
            supportedSegments = HF_VU,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = YAESU_CAT_BAUDS,
            frequencyResolutionHz = 10L,
        ),
        RadioName.FT857D to RadioRigProfile(
            radioName = RadioName.FT857D,
            protocol = RigProtocolFamily.YAESU_BINARY_5BYTE,
            supportedSegments = HF_VU,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = YAESU_CAT_BAUDS,
            frequencyResolutionHz = 10L,
        ),

        // 建伍 ASCII CAT（11 位 Hz）
        RadioName.TS480SAT to RadioRigProfile(
            radioName = RadioName.TS480SAT,
            protocol = RigProtocolFamily.KENWOOD_ASCII,
            supportedSegments = HF_6M,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = TS480_BAUDS,
            asciiFreqDigits = 11,
        ),
        RadioName.DIRECT to RadioRigProfile(
            radioName = RadioName.DIRECT,
            protocol = RigProtocolFamily.KENWOOD_ASCII,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = KENWOOD_SLOT_BAUDS,
            asciiFreqDigits = 11,
        ),
        RadioName.ADAPTER to RadioRigProfile(
            radioName = RadioName.ADAPTER,
            protocol = RigProtocolFamily.KENWOOD_ASCII,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = KENWOOD_SLOT_BAUDS,
            asciiFreqDigits = 11,
        ),
        RadioName.TS440S to RadioRigProfile(
            radioName = RadioName.TS440S,
            protocol = RigProtocolFamily.KENWOOD_ASCII,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = KENWOOD_SLOT_BAUDS,
            asciiFreqDigits = 11,
        ),
        RadioName.TS450S to RadioRigProfile(
            radioName = RadioName.TS450S,
            protocol = RigProtocolFamily.KENWOOD_ASCII,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(4800, 8, 0, 2),
            availableBaudRates = KENWOOD_SLOT_BAUDS,
            asciiFreqDigits = 11,
        ),

        // 艾可慕 CI-V（单线半双工，总线会回显发出的字节）
        RadioName.IC707 to RadioRigProfile(
            radioName = RadioName.IC707,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(1200, 8, 0, 1),
            availableBaudRates = listOf(1200, 4800, 9600),
            defaultCivAddress = 0x3E,
            civBcdBytes = 5,
        ),
        RadioName.IC725 to RadioRigProfile(
            radioName = RadioName.IC725,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(1200, 8, 0, 1),
            availableBaudRates = listOf(1200, 9600),
            defaultCivAddress = 0x28,
            civBcdBytes = 5,
        ),
        RadioName.IC718 to RadioRigProfile(
            radioName = RadioName.IC718,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(9600, 8, 0, 1),
            availableBaudRates = CIV_AUTO_BAUDS,
            defaultCivAddress = 0x5E,
            civBcdBytes = 5,
        ),
        // NOTE: IC-735 沿用早期 4 字节小端 BCD 频率格式（1 Hz 分辨率，最高 99.999999 MHz）。
        RadioName.IC735 to RadioRigProfile(
            radioName = RadioName.IC735,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(1200, 8, 0, 1),
            availableBaudRates = listOf(1200),
            defaultCivAddress = 0x04,
            civBcdBytes = 4,
        ),
        RadioName.IC7000 to RadioRigProfile(
            radioName = RadioName.IC7000,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_VU,
            defaultCoding = LineCoding(9600, 8, 0, 1),
            availableBaudRates = CIV_AUTO_BAUDS,
            defaultCivAddress = 0x70,
            civBcdBytes = 5,
        ),

        // 协谷 COMM（独立收发线兼容 CI-V，19200 8N1）
        // NOTE: 不同批次/固件版本的协谷电台常见模拟地址为 0x70 / 0x88（部分固件支持 0xA4），未显式覆盖时按序轮试。
        RadioName.G90S to RadioRigProfile(
            radioName = RadioName.G90S,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(19200, 8, 0, 1),
            availableBaudRates = XIEGU_BAUDS,
            defaultCivAddress = 0x70,
            alternateCivAddresses = listOf(0x88, 0xA4),
            civBcdBytes = 5,
        ),
        RadioName.G106C to RadioRigProfile(
            radioName = RadioName.G106C,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(19200, 8, 0, 1),
            availableBaudRates = XIEGU_BAUDS,
            defaultCivAddress = 0x70,
            alternateCivAddresses = listOf(0x88, 0xA4),
            civBcdBytes = 5,
        ),
        RadioName.X5105 to RadioRigProfile(
            radioName = RadioName.X5105,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_6M,
            defaultCoding = LineCoding(19200, 8, 0, 1),
            availableBaudRates = XIEGU_BAUDS,
            defaultCivAddress = 0x70,
            alternateCivAddresses = listOf(0x88, 0xA4),
            civBcdBytes = 5,
        ),
        RadioName.G1M to RadioRigProfile(
            radioName = RadioName.G1M,
            protocol = RigProtocolFamily.ICOM_CIV,
            supportedSegments = HF_ONLY,
            defaultCoding = LineCoding(19200, 8, 0, 1),
            availableBaudRates = XIEGU_BAUDS,
            defaultCivAddress = 0x70,
            alternateCivAddresses = listOf(0x88, 0xA4),
            civBcdBytes = 5,
        ),
    )

    /** 按固件机型名查询频率控制与波段能力配置。 */
    fun forName(radioName: RadioName): RadioRigProfile =
        profiles[radioName] ?: profiles.getValue(RadioName.UNKNOWN)

    /** 按设备快照中的当前 [RadioModel] 查询配置。 */
    fun forModel(model: RadioModel?): RadioRigProfile =
        forName(model?.radioName ?: RadioName.UNKNOWN)

    /**
     * 根据当前设备快照和机型预设，解析应发送频率控制命令的逻辑串口（A 或 B）。
     *
     * 规则：
     * - 无频率控制协议的机型（如 AUX）返回 `null`；
     * - FT-891 优先匹配绑定到 CP2105 Enhanced（接口 0）的端口，避免误向 Standard（接口 1）发送 CAT；
     * - 其余机型优先匹配固件默认目标类型（如 RS-232 或子板串口），用户将目标改绑到串口 B 时自动跟随；
     * - 若用户改绑为其他自定义串口目标（如隔离 USB CDC ACM），回退到首个已绑定的非 Standard 控制口。
     */
    fun resolveControlPort(
        snapshot: DeviceSnapshot,
        profile: RadioRigProfile = forModel(snapshot.currentModel),
    ): Port? {
        if (!profile.supportsFrequencyControl) return null
        val model = snapshot.currentModel ?: return null
        val ports = listOf(Port.A to snapshot.status.a, Port.B to snapshot.status.b)

        fun isPreferred(target: SerialTarget): Boolean = when {
            profile.prefersCp2105Enhanced ->
                target.kind == TargetKind.USB_CP2105 && target.interfaceNumber == 0
            model.defaultA != TargetKind.NONE ->
                target.kind == model.defaultA
            else -> false
        }

        // 1. 优先选择匹配机型默认目标且已就绪的端口；若已配置了默认目标但暂未就绪，仍锁定该口以免误发到副串口。
        val preferredMatches = ports.filter { (_, status) -> isPreferred(status.target) }
        if (preferredMatches.isNotEmpty()) {
            return preferredMatches.firstOrNull { (_, status) -> status.ready }?.first
                ?: preferredMatches.first().first
        }

        // 2. 用户改绑为自定义目标（如 CDC ACM / 通用 RS-232）时，排除 CP2105 Standard 副口后按就绪优先选取。
        val fallbackCandidates = ports.filter { (_, status) ->
            val t = status.target
            t.kind != TargetKind.NONE && !(t.kind == TargetKind.USB_CP2105 && t.interfaceNumber == 1)
        }
        return fallbackCandidates.firstOrNull { (_, status) -> status.ready }?.first
            ?: fallbackCandidates.firstOrNull()?.first
    }

    /**
     * 计算目标端口应使用的期望串口编码，严格遵循固件 `coding.c` 的硬件和机型约束。
     */
    fun resolveDesiredCoding(
        snapshot: DeviceSnapshot,
        port: Port,
        profile: RadioRigProfile,
        baudRateOverride: Int? = null,
        stopBitsOverride: Int? = null,
    ): LineCoding? {
        if (!profile.supportsFrequencyControl) return null
        val target = snapshot.status.port(port).target
        if (target.kind == TargetKind.NONE) return null
        val model = snapshot.currentModel

        val defaultBaud = when {
            target.kind == TargetKind.SLOT_UART && model != null && model.baudRates.isNotEmpty() ->
                model.baudRates.first()
            target.kind == TargetKind.RS232 && model?.rs232 == Rs232.GENERAL ->
                9600
            else -> profile.defaultCoding?.baud ?: 9600
        }
        val baud = baudRateOverride ?: defaultBaud

        val defaultStop = when {
            target.kind == TargetKind.SLOT_UART && model != null && model.stopMask != 0 ->
                if (model.stopMask and 1 != 0) 1 else 2
            target.kind == TargetKind.RS232 && model?.rs232 == Rs232.TS480SAT ->
                // NOTE: 固件 coding.c 规定 TS-480SAT 在 4800 波特使用 2 位停止位，其余速率使用 1 位停止位。
                if (baud == 4800) 2 else 1
            target.kind == TargetKind.RS232 && model?.rs232 == Rs232.GENERAL ->
                1
            target.kind == TargetKind.USB_CP2105 && target.interfaceNumber == 1 ->
                1
            else -> profile.defaultCoding?.stop ?: 1
        }
        val stop = stopBitsOverride ?: defaultStop
        return LineCoding(baud = baud, bits = 8, parity = 0, stop = stop)
    }

    /** 返回当前连接机型与端口支持的波特率选项列表（供后续设置界面使用）。 */
    fun availableBaudRates(
        snapshot: DeviceSnapshot?,
        port: Port?,
        profile: RadioRigProfile,
    ): List<Int> {
        if (!profile.supportsFrequencyControl) return emptyList()
        val model = snapshot?.currentModel
        val targetKind = if (snapshot != null && port != null) snapshot.status.port(port).target.kind else null
        return when {
            targetKind == TargetKind.SLOT_UART && model != null && model.baudRates.isNotEmpty() -> model.baudRates
            targetKind == TargetKind.RS232 && model?.rs232 == Rs232.GENERAL ->
                listOf(2400, 4800, 9600, 19200, 38400, 57600, 115200)
            else -> profile.availableBaudRates
        }
    }
}
