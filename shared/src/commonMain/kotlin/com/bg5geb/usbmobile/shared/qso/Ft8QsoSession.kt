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

package com.bg5geb.usbmobile.shared.qso

import com.bg5geb.usbmobile.shared.bridge.BridgeException
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.Subscription
import com.bg5geb.usbmobile.shared.ft8.Ft8Constants
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.ft8.Ft8MessagePacker
import com.bg5geb.usbmobile.shared.ft8.PlatformFt8Dsp
import com.bg5geb.usbmobile.shared.log.QsoCallsign
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RadioFrequencySession
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeHighlighter
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.reception.MessagePress
import com.bg5geb.usbmobile.shared.reception.MessageRedirect
import com.bg5geb.usbmobile.shared.reception.MessageTouches
import com.bg5geb.usbmobile.shared.reception.ReceptionModeId
import com.bg5geb.usbmobile.shared.reception.ReceptionSession
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal val RigFrequencyState.confirmedDial: Long?
    get() = effectiveFreqHz?.takeIf {
        active && !changingFrequency && it > 0 &&
            (source == FrequencySource.RIG || (source == FrequencySource.MANUAL && !supportsFrequencyControl))
    }

private val SessionState.readyForContact: Boolean
    get() = connection == Connection.CONNECTED && audio.connection == Connection.CONNECTED &&
        control.connection == Connection.CONNECTED && canEdit && draft == null && snapshot?.config?.gain?.txMuted == false

/** 选中报文后，界面同步选频并在双击或需要提示失败原因时进入通联页。 */
class MessageReply internal constructor(val tuning: Ft8Tuning?, val openQso: Boolean)

/** 两端均在主线程编辑和观察。同一通联可跨接收页面，离开接收页面或进入后台必须调用 stop。 */
class Ft8QsoSession internal constructor(
    private val device: DeviceSession,
    private val reception: StateFlow<ReceptionState>,
    private val radio: StateFlow<RigFrequencyState>,
    dispatcher: CoroutineDispatcher,
    private val worker: CoroutineDispatcher,
    private val sender: (Ft8Message) -> String,
    private val clock: () -> Long,
    private val encode: (Ft8Message) -> ShortArray?,
) : AutoCloseable {
    constructor(device: DeviceSession, reception: ReceptionSession, radio: RadioFrequencySession) : this(
        device, reception.state, radio.state, Dispatchers.Main.immediate, Dispatchers.Default,
        sender = reception::resolveSenderCallsign,
        clock = { Clock.System.now().toEpochMilliseconds() },
        encode = { msg ->
            PlatformFt8Dsp.current()?.let { Ft8MessagePacker.encodeWaveform48kPcm16(msg, msg.freqHz, it) }
        },
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val contact = MutableStateFlow(Ft8Contact())
    private var operation: Job? = null
    private val touches = MessageTouches(sender, { reception.value.activeFt8Slots })
    private var pendingRedirect: MessageRedirect? = null
    private val pendingTxHz = MutableStateFlow(0)
    val state = contact.asStateFlow()
    val currentState get() = state.value

    fun observe(observer: (Ft8Contact) -> Unit): Subscription =
        Subscription(scope.launch { state.collect(observer) })

    /** 在主线程同步频谱和通联页。观察开始前的历史报文不触发跳频。 */
    fun observeDx(tuning: () -> Ft8Tuning, apply: (Ft8Tuning) -> Unit): Subscription {
        val follower = DxFollower(reception.value.activeFt8Slots.firstOrNull())
        return Subscription(scope.launch {
            reception.map { it.activeFt8Slots.firstOrNull() }.distinctUntilChanged().collect { slot ->
                val hz = follower.update(slot, currentState, sender) ?: return@collect
                val current = tuning()
                val next = current.tune(tx = false, hz = hz)
                if (next.rxHz != hz || next == current) return@collect
                if (currentState.armed && next.linked && !device.currentState.transmitting) pendingTxHz.value = next.txHz
                apply(next)
            }
        })
    }

    fun setStation(callsign: String, grid: String) {
        val call = callsign.trim().uppercase()
        val locator = grid.trim().uppercase()
        if (call == currentState.ownCall && locator == currentState.ownGrid) return
        stop()
        touches.reset()
        contact.value = Ft8Contact(ownCall = call, ownGrid = locator)
    }

    private inline fun edit(change: Ft8Contact.() -> Ft8Contact) {
        if (!currentState.armed) contact.value = currentState.change().copy(problem = null)
    }

    fun setTarget(call: String, grid: String) = edit { target(call, grid) }
    fun clearDx() = edit { target("", "") }
    fun setReport(db: Int) = edit { copy(report = db.coerceIn(-50, 50)) }
    fun setAutomatic(enabled: Boolean) = edit { copy(automatic = enabled) }
    fun switchPeriod() = edit { copy(even = !even) }
    fun selectCustom(text: String) = edit { custom(text) ?: this }
    fun selectTx(number: Int) = edit {
        if (number == 6 || (number in 1..5 && dxCall.isNotBlank())) copy(txNumber = number) else this
    }

    /** fraction 为手指在原行从上往下的比例。仅传可见的紧邻报文，精确选择时两侧均传 null。 */
    fun press(
        row: MessageEntry,
        above: MessageEntry?,
        below: MessageEntry?,
        fraction: Double,
        highlighter: DecodeHighlighter,
    ): MessagePress? {
        val c = currentState
        val press = touches.press(row, above, below, fraction, highlighter, c.ownCall, c.dxCall, c.armed)
        return press?.takeIf { !c.armed || canCorrect(it) }
    }

    private fun canCorrect(press: MessagePress): Boolean =
        press.correction != null && pendingRedirect === press.correction && operation?.isActive == true &&
            !currentState.listening && device.currentState.let { it.direction == Direction.RX && !it.transmitting }

    /** 点击和双击合并提交一次。纠正待发目标只能撤销本次预判产生的任务，不能切走正在发送的电台。 */
    fun reply(first: MessagePress, second: MessagePress?, tuning: Ft8Tuning): MessageReply? {
        val last = second ?: first
        val message = last.target.message ?: return null
        if (QsoCallsign.normalize(sender(message)) != last.call) return null
        val correcting = currentState.armed
        if (correcting) {
            if (!canCorrect(last)) return null
            stop()
            contact.value = currentState.copy(armed = false)
        }
        val next = prepare(message, last.target.utcMillis, tuning) ?: return MessageReply(null, true)
        val redirect = touches.commit(first, second)
        val send = !correcting && !last.immediate && touches.starts(first, second)
        if (send) start(next, redirect)
        return MessageReply(next, send)
    }

    private fun prepare(message: Ft8Message, utc: Long, tuning: Ft8Tuning): Ft8Tuning? {
        if (!message.freqHz.isFinite() || message.freqHz.roundToInt() !in Ft8Constants.MIN_FREQ_HZ..Ft8Constants.MAX_FREQ_HZ) {
            contact.value = currentState.copy(problem = Ft8Problem.FREQUENCY)
            return null
        }
        val next = currentState.reply(message, utc, sender(message))
        if (next == null) {
            contact.value = currentState.copy(problem = Ft8Problem.TARGET)
            return null
        }
        val hz = message.freqHz.roundToInt()
        val selected = tuning.tune(tx = false, hz = hz)
        if (selected.rxHz != hz) {
            contact.value = next.copy(problem = Ft8Problem.FREQUENCY)
            return null
        }
        contact.value = next
        return selected
    }

    fun setGain(db10: Int) {
        val s = device.currentState
        if (currentState.armed || s.transmitting || !s.canEdit || s.draft != null || db10 !in -900..240) return
        val base = s.snapshot ?: return
        if (base.config.gain.txDb10 == db10) return
        val draft = base.settings.withDb10(base.config.preset, tx = true, value = db10)
        device.editConfig(draft)
        device.submitConfig(draft)
    }

    fun start(tuning: Ft8Tuning) = start(tuning, null)

    private fun start(tuning: Ft8Tuning, redirect: MessageRedirect?) {
        if (operation?.isCompleted == false || currentState.armed) return
        val s = device.currentState
        val base = s.snapshot
        val dial = radio.value.confirmedDial
        val current = currentState
        val error = when {
            !current.validStation -> Ft8Problem.STATION
            !current.ready -> Ft8Problem.TARGET
            base == null || !s.readyForContact || s.direction != Direction.RX || s.transmitting ||
                reception.value.activeModeId != ReceptionModeId.FT8 -> Ft8Problem.DEVICE
            dial == null || tuning != tuning.normalized() -> Ft8Problem.FREQUENCY
            else -> null
        }
        if (error != null || base == null || dial == null) {
            contact.value = current.copy(problem = error)
            return
        }

        val first = nextFt8Start(clock(), current.even)
        pendingRedirect = redirect
        pendingTxHz.value = tuning.txHz
        contact.value = current.copy(armed = true, problem = null)
        operation = scope.launch {
            try {
                coroutineScope {
                    // NOTE: 等待期间也监控拨盘和设备代次。变化后撤销原任务，不得在重连或切回时恢复发射。
                    val guard = launch {
                        combine(device.state, radio, reception) { usb, rig, rx ->
                            usb.readyForContact && usb.snapshot?.matches(base) == true &&
                                rig.confirmedDial == dial && rx.activeModeId == ReceptionModeId.FT8
                        }.first { !it }
                        throw ContactFailure(Ft8Problem.INTERRUPTED)
                    }
                    try {
                        exchange(base, first)
                    } finally {
                        guard.cancel()
                    }
                }
            } catch (failure: ContactFailure) {
                contact.value = currentState.copy(problem = failure.problem)
            } catch (_: BridgeException) {
                contact.value = currentState.copy(problem = Ft8Problem.INTERRUPTED)
            } finally {
                pendingRedirect = null
                contact.value = currentState.copy(armed = false, listening = false)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun exchange(base: DeviceSnapshot, first: Long) {
        var start = first
        while (true) {
            val current = currentState
            // NOTE: 同频等待时 DX 移频，先取消旧波形再编码，保留原定发射时间。已开始播放的波形不跟调。
            val message = pendingTxHz.mapLatest { hz ->
                val outgoing = current.message().copy(utcMillis = start, freqHz = hz.toFloat())
                withContext(worker) {
                    val samples = encode(outgoing) ?: throw ContactFailure(Ft8Problem.ENCODING)
                    device.transmitFt8(base, samples, start)
                }
                outgoing
            }.first()
            val sent = current.copy(sent = (current.sent + message).takeLast(30))
            contact.value = sent
            if (sent.txNumber !in 1..3) return

            // NOTE: 一次只等紧随其后的接收周期。没有匹配应答就停止，不重发，不顺延到更晚的周期。
            val receiveAt = start + Ft8Constants.SLOT_MILLIS
            start = receiveAt + Ft8Constants.SLOT_MILLIS
            contact.value = sent.copy(listening = true)
            val next = withTimeoutOrNull(start + 350L - clock()) {
                reception.mapNotNull { rx ->
                    rx.activeFt8Slots.firstOrNull { it.slotUtcMillis == receiveAt }?.messages
                        ?.firstNotNullOfOrNull { sent.advance(it, receiveAt) }
                }.first()
            } ?: return
            contact.value = next
            if (!next.automatic) return
        }
    }

    fun stop() {
        pendingRedirect = null
        operation?.cancel()
    }

    override fun close() = scope.cancel()

    private class ContactFailure(val problem: Ft8Problem) : Exception()
}
