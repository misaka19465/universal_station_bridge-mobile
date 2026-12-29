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

/** 电台当前激活的频率源（主要用于 ASCII CAT 区分 VFO A / VFO B / 存储信道）。 */
enum class ActiveVfo {
    UNKNOWN,
    VFO_A,
    VFO_B,
    MEMORY,
}

/** 串口协议层解析出的单个电台事件。 */
internal sealed interface RigEvent {
    /**
     * 从电台回读或监听到的频率值。
     *
     * @property fromActiveStatus 为 `true` 表示来自电台当前工作状态（如 `IF;`、CI-V `0x03`/`0x00`、
     *   FT-817/857 `0x03`）；为 `false` 表示仅代表单个 VFO 寄存器（如 `FA;` / `FB;`），
     *   当已知电台处于非对应 VFO（例如存储信道或另一 VFO）时，不应盲目覆盖当前实际频率。
     */
    data class FrequencyReading(
        val freqHz: Long,
        val activeVfo: ActiveVfo = ActiveVfo.UNKNOWN,
        val fromActiveStatus: Boolean = true,
        val sourceCivAddress: Int? = null,
    ) : RigEvent

    /** 电台明确确认上一条控制命令（如 CI-V `0xFB` OK）。 */
    data class CommandAck(val sourceCivAddress: Int? = null) : RigEvent

    /** 电台明确拒绝上一条命令（如 ASCII `?;`、CI-V `0xFA` NG）。 */
    data class CommandRejected(val sourceCivAddress: Int? = null) : RigEvent
}

/**
 * 单类电台协议的频率命令编码器与流式响应解析器。
 *
 * 所有实现均维护独立字节缓冲以处理任意串口分块，路由切换或重连时须调用 [resetBuffer]。
 */
internal interface RigProtocolCodec {
    /** 协议频率步进分辨率（Hz）。 */
    val resolutionHz: Long

    /** 写频回读判定一致时允许的四舍五入半步进容差（1 Hz 协议为 0 Hz，10 Hz 协议为 5 Hz）。 */
    val matchToleranceHz: Long get() = resolutionHz / 2L

    /** 是否支持在无主动查询时被动解析电台发出的频率帧（如 CI-V Transceive 或共享串口上的电脑轮询）。 */
    val supportsPassiveFrequencyUpdates: Boolean

    /** 下发设置频率后电台是否会返回显式确认帧（CI-V `0xFB` / `0xFA`）。 */
    val expectsWriteAck: Boolean

    /** 构造读取当前工作频率的命令字节。 */
    fun encodeReadFrequency(): ByteArray

    /** 主读取命令（如 `IF;`）被电台拒绝时的备选读取命令（如 `FA;`）；无备选时返回 null。 */
    fun encodeFallbackReadFrequency(): ByteArray?

    /** 构造设置工作频率的命令字节；目标频率超出协议编码范围时返回 null。 */
    fun encodeSetFrequency(freqHz: Long, activeVfo: ActiveVfo = ActiveVfo.VFO_A): ByteArray?

    /** 喂入一段异步到达的串口字节流，返回本次解析出的全部完整事件。 */
    fun parseIncoming(bytes: ByteArray, awaitingReadReply: Boolean): List<RigEvent>

    /** 清空半包缓冲（串口断连、路由切换或定长二进制查询前调用）。 */
    fun resetBuffer()
}

internal object RigProtocolCodecs {
    const val CIV_CONTROLLER_ADDRESS: Int = 0xE0

    fun create(
        profile: RadioRigProfile,
        civAddress: Int? = null,
        acceptedCivRigAddresses: Set<Int> = emptySet(),
    ): RigProtocolCodec? = when (profile.protocol) {
        RigProtocolFamily.NONE -> null
        RigProtocolFamily.YAESU_NEWCAT -> YaesuNewCatCodec(profile.asciiFreqDigits)
        RigProtocolFamily.YAESU_BINARY_5BYTE -> YaesuBinary5ByteCodec()
        RigProtocolFamily.KENWOOD_ASCII -> KenwoodAsciiCodec()
        RigProtocolFamily.ICOM_CIV -> {
            val addr = (civAddress ?: profile.defaultCivAddress ?: return null) and 0xFF
            CivProtocolCodec(
                rigAddress = addr,
                bcdBytes = profile.civBcdBytes.coerceIn(4, 5),
                controllerAddress = CIV_CONTROLLER_ADDRESS,
                acceptedRigAddresses = acceptedCivRigAddresses,
            )
        }
    }
}

/**
 * 八重洲新版 ASCII CAT 编解码器（FT-450D 为 8 位 Hz，FT-891 为 9 位 Hz）。
 *
 * - 读取优先发送 `IF;`（在 VFO 与存储信道模式下均返回屏幕实际频率），若被拒可退回 `FA;`；
 * - 设置发送 `FA<定长 Hz>;`（无显式 ACK，仅出错返回 `?;`，由上层回读核实实际频率）。
 */
internal class YaesuNewCatCodec(
    private val freqDigits: Int,
) : RigProtocolCodec {
    init {
        require(freqDigits in 8..9) { "Unsupported Yaesu NewCAT digit count: $freqDigits" }
    }

    private val maxFreqHz: Long = pow10(freqDigits) - 1L
    private val buffer = StringBuilder(64)

    override val resolutionHz: Long = 1L
    override val supportsPassiveFrequencyUpdates: Boolean = true
    override val expectsWriteAck: Boolean = false

    override fun encodeReadFrequency(): ByteArray = "IF;".encodeToByteArray()

    override fun encodeFallbackReadFrequency(): ByteArray = "FA;".encodeToByteArray()

    override fun encodeSetFrequency(freqHz: Long, activeVfo: ActiveVfo): ByteArray? {
        if (freqHz !in 1L..maxFreqHz) return null
        val digits = freqHz.toString().padStart(freqDigits, '0')
        return "FA$digits;".encodeToByteArray()
    }

    override fun parseIncoming(bytes: ByteArray, awaitingReadReply: Boolean): List<RigEvent> {
        val events = mutableListOf<RigEvent>()
        for (raw in bytes) {
            val ch = raw.toInt() and 0xFF
            if (ch == ';'.code) {
                if (buffer.isNotEmpty()) {
                    parseFrame(buffer.toString())?.let(events::add)
                    buffer.setLength(0)
                }
            } else if (ch in 0x20..0x7E) {
                if (buffer.length >= MAX_ASCII_BUFFER) {
                    buffer.setLength(0)
                }
                buffer.append(ch.toChar())
            }
        }
        return events
    }

    override fun resetBuffer() {
        buffer.setLength(0)
    }

    private fun parseFrame(frame: String): RigEvent? {
        if (frame == "?") return RigEvent.CommandRejected()

        // IF + P1(3 位存储号) + P2(8 或 9 位频率) + P3(+/- 开头 5 位微调) + P4 + P5 + P6 + P7(VFO/存储) ...
        if (frame.startsWith("IF")) {
            val signIndex = 5 + freqDigits
            if (frame.length > signIndex && (frame[signIndex] == '+' || frame[signIndex] == '-')) {
                val freqStr = frame.substring(5, signIndex)
                val freqHz = parsePositiveAsciiDigits(freqStr) ?: return null
                val vfoIndex = 13 + freqDigits
                val vfo = if (frame.length > vfoIndex) {
                    when (frame[vfoIndex]) {
                        '0' -> ActiveVfo.VFO_A
                        in '1'..'5' -> ActiveVfo.MEMORY
                        else -> ActiveVfo.UNKNOWN
                    }
                } else {
                    ActiveVfo.UNKNOWN
                }
                return RigEvent.FrequencyReading(freqHz = freqHz, activeVfo = vfo, fromActiveStatus = true)
            }
            return null
        }

        if (frame.startsWith("FA")) {
            val payload = frame.substring(2)
            if (payload.length in 8..11) {
                val freqHz = parsePositiveAsciiDigits(payload) ?: return null
                return RigEvent.FrequencyReading(freqHz = freqHz, activeVfo = ActiveVfo.VFO_A, fromActiveStatus = false)
            }
        }

        return null
    }
}

/**
 * 建伍 ASCII CAT 编解码器（TS-480SAT、TS-50S、TS-440S、TS-450S，11 位 Hz）。
 *
 * - 读取优先发送 `IF;`（固定 38 字节，P1 为当前工作频率，偏移 30 为 VFO A / VFO B / Memory 标志）；
 * - 设置根据当前激活 VFO 发送 `FA<11 位 Hz>;` 或 `FB<11 位 Hz>;`，由上层回读核实结果。
 */
internal class KenwoodAsciiCodec : RigProtocolCodec {
    private val buffer = StringBuilder(64)

    override val resolutionHz: Long = 1L
    override val supportsPassiveFrequencyUpdates: Boolean = true
    override val expectsWriteAck: Boolean = false

    override fun encodeReadFrequency(): ByteArray = "IF;".encodeToByteArray()

    override fun encodeFallbackReadFrequency(): ByteArray = "FA;".encodeToByteArray()

    override fun encodeSetFrequency(freqHz: Long, activeVfo: ActiveVfo): ByteArray? {
        if (freqHz !in 1L..MAX_KENWOOD_FREQ_HZ) return null
        val prefix = if (activeVfo == ActiveVfo.VFO_B) "FB" else "FA"
        val digits = freqHz.toString().padStart(11, '0')
        return "$prefix$digits;".encodeToByteArray()
    }

    override fun parseIncoming(bytes: ByteArray, awaitingReadReply: Boolean): List<RigEvent> {
        val events = mutableListOf<RigEvent>()
        for (raw in bytes) {
            val ch = raw.toInt() and 0xFF
            if (ch == ';'.code) {
                if (buffer.isNotEmpty()) {
                    parseFrame(buffer.toString())?.let(events::add)
                    buffer.setLength(0)
                }
            } else if (ch in 0x20..0x7E) {
                if (buffer.length >= MAX_ASCII_BUFFER) {
                    buffer.setLength(0)
                }
                buffer.append(ch.toChar())
            }
        }
        return events
    }

    override fun resetBuffer() {
        buffer.setLength(0)
    }

    private fun parseFrame(frame: String): RigEvent? {
        if (frame == "?" || frame == "E" || frame == "O") {
            return RigEvent.CommandRejected()
        }

        // 标准 38 字节 Kenwood IF 应答（不含结尾 ';' 时 37 字节）：IF + 11 位频率 + ... + idx 30 为 VFO/存储标志
        if (frame.startsWith("IF") && frame.length >= 13) {
            val freqHz = parsePositiveAsciiDigits(frame.substring(2, 13)) ?: return null
            val vfo = if (frame.length > 30) {
                when (frame[30]) {
                    '0' -> ActiveVfo.VFO_A
                    '1' -> ActiveVfo.VFO_B
                    '2' -> ActiveVfo.MEMORY
                    else -> ActiveVfo.UNKNOWN
                }
            } else {
                ActiveVfo.UNKNOWN
            }
            return RigEvent.FrequencyReading(freqHz = freqHz, activeVfo = vfo, fromActiveStatus = true)
        }

        if (frame.startsWith("FA") && frame.length == 13) {
            val freqHz = parsePositiveAsciiDigits(frame.substring(2, 13)) ?: return null
            return RigEvent.FrequencyReading(freqHz = freqHz, activeVfo = ActiveVfo.VFO_A, fromActiveStatus = false)
        }

        if (frame.startsWith("FB") && frame.length == 13) {
            val freqHz = parsePositiveAsciiDigits(frame.substring(2, 13)) ?: return null
            return RigEvent.FrequencyReading(freqHz = freqHz, activeVfo = ActiveVfo.VFO_B, fromActiveStatus = false)
        }

        return null
    }

    private companion object {
        const val MAX_KENWOOD_FREQ_HZ: Long = 99_999_999_999L
    }
}

/**
 * 八重洲 5 字节二进制 CAT 编解码器（FT-817ND / FT-818、FT-857D / FT-897D）。
 *
 * - 读取命令：`00 00 00 00 03`，应答 5 字节 = 4 字节大端压缩 BCD（10 Hz 步进）+ 1 字节模式码；
 * - 设置命令：`[B0, B1, B2, B3, 0x01]`（四舍五入至最近 10 Hz）。部分固件不回 ACK，部分回单字节 `0x00`；
 * - NOTE: 该协议没有帧边界分隔符，仅在主动等待 `0x03` 回读时消费字节，避免杂散 ACK 字节导致永久错位。
 */
internal class YaesuBinary5ByteCodec : RigProtocolCodec {
    private val buffer = ByteArray(5)
    private var count = 0

    override val resolutionHz: Long = 10L
    override val supportsPassiveFrequencyUpdates: Boolean = false
    override val expectsWriteAck: Boolean = false

    override fun encodeReadFrequency(): ByteArray = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x03)

    override fun encodeFallbackReadFrequency(): ByteArray? = null

    override fun encodeSetFrequency(freqHz: Long, activeVfo: ActiveVfo): ByteArray? {
        if (freqHz <= 0L) return null
        val units10Hz = (freqHz + 5L) / 10L
        if (units10Hz !in 1L..99_999_999L) return null
        val frame = ByteArray(5)
        var rem = units10Hz
        for (i in 3 downTo 0) {
            val low = (rem % 10L).toInt()
            rem /= 10L
            val high = (rem % 10L).toInt()
            rem /= 10L
            frame[i] = ((high shl 4) or low).toByte()
        }
        frame[4] = 0x01
        return frame
    }

    override fun parseIncoming(bytes: ByteArray, awaitingReadReply: Boolean): List<RigEvent> {
        if (!awaitingReadReply) return emptyList()
        val events = mutableListOf<RigEvent>()
        for (b in bytes) {
            buffer[count++] = b
            if (count == 5) {
                count = 0
                decodeReply(buffer)?.let(events::add)
            }
        }
        return events
    }

    override fun resetBuffer() {
        count = 0
    }

    private fun decodeReply(frame: ByteArray): RigEvent.FrequencyReading? {
        val units10Hz = decodeBigEndianBcd(frame, 0, 4) ?: return null
        if (units10Hz <= 0L) return null
        // FT-817/857/897 模式码低 7 位落在 0x00..0x0C（含 LSB/USB/CW/CWR/AM/WFM/FM/DIG/PKT），最高位可为窄带标志
        val modeCode = frame[4].toInt() and 0x7F
        if (modeCode > 0x0F) return null
        return RigEvent.FrequencyReading(freqHz = units10Hz * 10L, activeVfo = ActiveVfo.UNKNOWN, fromActiveStatus = true)
    }
}

/**
 * 艾可慕 CI-V 与协谷兼容 CI-V 协议编解码器。
 *
 * - 帧格式：`FE FE <to> <from> <cmd> [data...] FD`；
 * - 读取命令：`0x03`，设置命令：`0x05`（成功应答 `0xFB`，拒绝应答 `0xFA`）；
 * - 兼容电台主动推送的 Transceive 帧（`to == 0x00`、`cmd == 0x00`）、多字节 `0xFE` 唤醒前导与 `0xFC` 冲突中止；
 * - 自动过滤源地址等于主机地址（默认 `0xE0`）的单线总线回显帧。
 */
internal class CivProtocolCodec(
    rigAddress: Int,
    private val bcdBytes: Int,
    private val controllerAddress: Int = RigProtocolCodecs.CIV_CONTROLLER_ADDRESS,
    acceptedRigAddresses: Set<Int> = emptySet(),
) : RigProtocolCodec {
    init {
        require(bcdBytes == 4 || bcdBytes == 5) { "Unsupported CI-V BCD byte length: $bcdBytes" }
    }

    var rigAddress: Int = rigAddress and 0xFF
        private set
    private var allowedRigAddresses: Set<Int> = acceptedRigAddresses.mapTo(mutableSetOf()) { it and 0xFF }

    private enum class ParseState { WAIT_FE1, WAIT_FE2, IN_FRAME }

    private val maxFreqHz: Long = pow10(bcdBytes * 2) - 1L
    private var state = ParseState.WAIT_FE1
    private val payload = ByteArray(MAX_CIV_PAYLOAD)
    private var payloadSize = 0

    override val resolutionHz: Long = 1L
    override val supportsPassiveFrequencyUpdates: Boolean = true
    override val expectsWriteAck: Boolean = true

    /** 原地更新探测目标与白名单地址，保留串口流中尚未拼完的半帧缓冲。 */
    fun reconfigureAddresses(targetAddress: Int, acceptedAddresses: Set<Int>) {
        rigAddress = targetAddress and 0xFF
        allowedRigAddresses = acceptedAddresses.mapTo(mutableSetOf()) { it and 0xFF }
    }

    /** 轮换探测目标地址而不清空接收缓冲。 */
    fun selectTargetAddress(targetAddress: Int) {
        rigAddress = targetAddress and 0xFF
    }

    /** 锁定已确认应答的电台地址而不清空接收缓冲。 */
    fun lockRigAddress(address: Int) {
        rigAddress = address and 0xFF
        allowedRigAddresses = emptySet()
    }

    override fun encodeReadFrequency(): ByteArray = byteArrayOf(
        0xFE.toByte(),
        0xFE.toByte(),
        rigAddress.toByte(),
        controllerAddress.toByte(),
        0x03,
        0xFD.toByte(),
    )

    override fun encodeFallbackReadFrequency(): ByteArray? = null

    override fun encodeSetFrequency(freqHz: Long, activeVfo: ActiveVfo): ByteArray? {
        if (freqHz !in 1L..maxFreqHz) return null
        val frame = ByteArray(6 + bcdBytes)
        frame[0] = 0xFE.toByte()
        frame[1] = 0xFE.toByte()
        frame[2] = rigAddress.toByte()
        frame[3] = controllerAddress.toByte()
        frame[4] = 0x05
        var rem = freqHz
        for (i in 0 until bcdBytes) {
            val low = (rem % 10L).toInt()
            rem /= 10L
            val high = (rem % 10L).toInt()
            rem /= 10L
            frame[5 + i] = ((high shl 4) or low).toByte()
        }
        frame[5 + bcdBytes] = 0xFD.toByte()
        return frame
    }

    override fun parseIncoming(bytes: ByteArray, awaitingReadReply: Boolean): List<RigEvent> {
        val events = mutableListOf<RigEvent>()
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            when (state) {
                ParseState.WAIT_FE1 -> {
                    if (b == 0xFE) state = ParseState.WAIT_FE2
                }
                ParseState.WAIT_FE2 -> {
                    if (b == 0xFE) {
                        payloadSize = 0
                        state = ParseState.IN_FRAME
                    } else {
                        state = ParseState.WAIT_FE1
                    }
                }
                ParseState.IN_FRAME -> when (b) {
                    0xFE -> {
                        if (payloadSize > 0) {
                            // NOTE: 未见 FD 即出现新的 FE，说明前一帧被截断，将本字节视为新帧的第一个 FE。
                            payloadSize = 0
                            state = ParseState.WAIT_FE2
                        }
                        // payloadSize == 0 表示额外前导 0xFE（1200 波特唤醒用），保持 IN_FRAME。
                    }
                    0xFC -> {
                        // CI-V 总线冲突码：丢弃当前半帧并等待下一次 FE FE。
                        payloadSize = 0
                        state = ParseState.WAIT_FE1
                    }
                    0xFD -> {
                        parsePayload(payload, payloadSize)?.let(events::add)
                        payloadSize = 0
                        state = ParseState.WAIT_FE1
                    }
                    else -> {
                        if (payloadSize >= MAX_CIV_PAYLOAD) {
                            payloadSize = 0
                            state = ParseState.WAIT_FE1
                        } else {
                            payload[payloadSize++] = raw
                        }
                    }
                }
            }
        }
        return events
    }

    override fun resetBuffer() {
        payloadSize = 0
        state = ParseState.WAIT_FE1
    }

    private fun parsePayload(data: ByteArray, length: Int): RigEvent? {
        if (length < 3) return null
        val to = data[0].toInt() and 0xFF
        val from = data[1].toInt() and 0xFF
        val cmd = data[2].toInt() and 0xFF

        // 忽略本端发出的单线总线回显帧。
        if (from == controllerAddress) return null
        // 只接受发往本主机或全局广播（0x00）的应答/推送帧。
        if (to != controllerAddress && to != 0x00) return null
        val addressAllowed = if (allowedRigAddresses.isEmpty()) {
            from == rigAddress
        } else {
            from in allowedRigAddresses
        }
        if (!addressAllowed) return null

        return when (cmd) {
            0xFB -> if (length == 3) RigEvent.CommandAck(sourceCivAddress = from) else null
            0xFA -> if (length == 3) RigEvent.CommandRejected(sourceCivAddress = from) else null
            0x03, 0x00 -> {
                val dataLen = length - 3
                if (dataLen != 4 && dataLen != 5) return null
                val freqHz = decodeLittleEndianBcd(data, 3, dataLen) ?: return null
                if (freqHz <= 0L) return null
                RigEvent.FrequencyReading(
                    freqHz = freqHz,
                    activeVfo = ActiveVfo.UNKNOWN,
                    fromActiveStatus = true,
                    sourceCivAddress = from,
                )
            }
            else -> null
        }
    }

    private companion object {
        const val MAX_CIV_PAYLOAD = 64
    }
}

private const val MAX_ASCII_BUFFER = 512

private fun pow10(exponent: Int): Long {
    var result = 1L
    repeat(exponent) { result *= 10L }
    return result
}

private fun parsePositiveAsciiDigits(text: String): Long? {
    if (text.isEmpty() || !text.all { it in '0'..'9' }) return null
    return text.toLongOrNull()?.takeIf { it > 0L }
}

private fun decodeBigEndianBcd(bytes: ByteArray, offset: Int, length: Int): Long? {
    var value = 0L
    for (i in 0 until length) {
        val b = bytes[offset + i].toInt() and 0xFF
        val high = b ushr 4
        val low = b and 0x0F
        if (high > 9 || low > 9) return null
        value = value * 100L + high * 10L + low
    }
    return value
}

private fun decodeLittleEndianBcd(bytes: ByteArray, offset: Int, length: Int): Long? {
    var value = 0L
    var multiplier = 1L
    for (i in 0 until length) {
        val b = bytes[offset + i].toInt() and 0xFF
        val low = b and 0x0F
        val high = b ushr 4
        if (low > 9 || high > 9) return null
        value += low * multiplier
        multiplier *= 10L
        value += high * multiplier
        multiplier *= 10L
    }
    return value
}
