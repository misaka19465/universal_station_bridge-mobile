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

import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryTest {
    @Test
    fun onlyFailedEndpointQueuesAndDrainsInOrder() = runTest {
        device { session, network ->
            val original = network.sockets.toMap()
            original.getValue(Endpoint.A).close()
            session.state.first { it.a.connection == Connection.RETRYING }
            val bytes = byteArrayOf(1)
            val writes = (1..3).map {
                bytes[0] = it.toByte()
                async(start = CoroutineStart.UNDISPATCHED) { session.write(Port.A, bytes) }
            }
            bytes[0] = 4
            assertEquals(1, session.write(Port.B, bytes))
            assertEquals(7L, session.refresh().epoch)
            assertEquals(Direction.RX, session.audioDirection())
            assertTrue(writes.none { it.isCompleted })
            writes.forEach { assertEquals(1, it.await()) }
            val frames = network.sockets.getValue(Endpoint.A).sent
            assertEquals(listOf(1, 2, 3), frames.map { it.data.u8(0) })
            assertEquals(Connection.CONNECTED, session.currentState.connection)
            for (id in listOf(Endpoint.B, Endpoint.AUDIO, Endpoint.CONTROL)) {
                assertTrue(original[id] === network.sockets[id])
            }
        }
    }

    @Test
    fun controlAndAudioDrainSeparatelyWhileBothSerialPortsStayOnline() = runTest {
        device { session, network ->
            val originals = network.sockets.toMap()
            network.blocked.add(Endpoint.CONTROL)
            originals.getValue(Endpoint.CONTROL).close()
            originals.getValue(Endpoint.AUDIO).close()
            session.state.first { it.control.connection == Connection.RETRYING && it.audio.connection == Connection.RETRYING }
            val status = async(start = CoroutineStart.UNDISPATCHED) { session.refresh() }
            val audio = async(start = CoroutineStart.UNDISPATCHED) { session.audioDirection() }
            assertNull(session.currentState.snapshot)
            for (port in Port.entries) assertEquals(1, session.write(port, byteArrayOf(42)))
            advanceTimeBy(300)
            assertTrue(audio.isCompleted)
            assertEquals(Direction.RX, audio.await())
            assertFalse(status.isCompleted)
            assertEquals(Connection.RETRYING, session.currentState.connection)
            network.blocked.clear()
            assertEquals(7L, status.await().epoch)
            assertEquals(Connection.CONNECTED, session.currentState.connection)
            for (id in listOf(Endpoint.A, Endpoint.B)) assertTrue(originals[id] === network.sockets[id])
        }
    }

    @Test
    fun waitingForControlDoesNotReserveAudioOrPressPttAfterCancellation() = runTest {
        device { session, network ->
            val snapshot = session.refresh()
            network.sockets.getValue(Endpoint.CONTROL).close()
            session.state.first { it.control.connection == Connection.RETRYING }
            val tx = async {
                assertFailsWith<BridgeException> { session.transmit(snapshot, ShortArray(480)) }.failure
            }
            runCurrent()
            assertEquals(Direction.RX, session.audioDirection())
            assertEquals(Connection.RETRYING, session.currentState.control.connection)
            session.stopTransmission()
            assertEquals(Failure.INTERRUPTED, tx.await())
            session.state.first { it.connection == Connection.CONNECTED }
            assertFalse(network.sockets.getValue(Endpoint.CONTROL).pressed)
            assertTrue(network.sockets.getValue(Endpoint.AUDIO).sent.none { it is Frame.Binary })
        }
    }

    @Test
    fun rapidResumeStartsFreshAndManualDisconnectStaysClosed() = runTest {
        device { session, network ->
            val originals = network.sockets.toMap()
            val before = session.refresh()
            originals.getValue(Endpoint.A).close()
            session.state.first { it.a.connection == Connection.RETRYING }
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<BridgeException> { session.write(Port.A, byteArrayOf(42)) }
            }
            session.setForeground(false)
            session.setForeground(true)
            assertEquals(Failure.DISCONNECTED, pending.await().failure)
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(originals.values.all { it.closed })
            assertTrue(network.sockets.getValue(Endpoint.A).sent.isEmpty())
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.transmit(before, ShortArray(480)) }.code)
            session.disconnect()
            session.state.first { it.connection == Connection.CLOSED }
            session.setForeground(false)
            session.setForeground(true)
            advanceTimeBy(2000)
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(2 * Endpoint.entries.size, network.attempts.size)
        }
    }

    @Test
    fun modelConfirmationUsesTheOriginalCatalogAndDoesNotReplayOnStaleOrRejection() = runTest {
        device { session, network ->
            val control = network.sockets.getValue(Endpoint.CONTROL)
            val base = session.refresh()
            assertTrue(session.currentState.canChooseModel)
            session.confirmModel(base, 4)
            assertEquals(ChangeState.IDLE, session.currentState.modelChange)
            assertEquals(ResultCode.UNSUPPORTED, assertFailsWith<BridgeException> { session.selectModel(base, 8) }.code)
            assertTrue(control.sent.none { it.data.u8(0) == Op.SELECT.id })

            session.confirmModel(base, 2)
            session.confirmModel(base, 3)
            assertEquals(ChangeState.APPLYING, session.currentState.modelChange)
            assertFalse(session.currentState.canChooseModel)
            val stale = session.state.first { it.modelChange == ChangeState.STALE }
            val latest = requireNotNull(stale.snapshot)
            assertEquals(8L, latest.epoch)
            assertEquals(4, latest.status.model)
            assertContentEquals("41070000000702".hexToByteArray(), control.sent.single { it.data.u8(0) == Op.SELECT.id }.data)
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.selectModel(base, 2) }.code)

            control.selectionResult = ResultCode.NOT_READY
            session.confirmModel(latest, 2)
            val rejected = session.state.first { it.modelChange == ChangeState.REJECTED }
            assertEquals(9L, rejected.snapshot?.epoch)
            assertEquals(4, rejected.snapshot?.currentModel?.id)
            assertEquals(2, control.sent.count { it.data.u8(0) == Op.SELECT.id })
            assertTrue(control.sent.none { it.data.u8(0) in listOf(Op.APPLY.id, Op.KEYS.id) })
        }
    }

    @Test
    fun selectionTimeoutAndSameEpochReconnectRequireNewConfirmation() = runTest {
        device { session, network ->
            val first = network.sockets.getValue(Endpoint.CONTROL)
            val base = session.refresh()
            first.noReply = true
            session.confirmModel(base, 2)
            session.state.first { it.control.connection == Connection.RETRYING }
            session.state.first { it.modelChange == ChangeState.UNCONFIRMED && it.connection == Connection.CONNECTED }
            val second = network.sockets.getValue(Endpoint.CONTROL)
            assertTrue(second !== first)
            assertEquals(base.epoch, session.currentState.snapshot?.epoch)
            session.confirmModel(base, 2)
            session.state.first { it.modelChange == ChangeState.STALE }
            assertEquals(1, first.sent.count { it.data.u8(0) == Op.SELECT.id })
            assertTrue(second.sent.none { it.data.u8(0) == Op.SELECT.id })
        }
    }

    @Test
    fun transmitRequiresCurrentEpochEvenBeforeNextPoll() = runTest {
        device { session, network ->
            val base = session.refresh()
            val control = network.sockets.getValue(Endpoint.CONTROL)
            control.epoch++
            assertEquals(ResultCode.STALE, assertFailsWith<BridgeException> { session.transmit(base, ShortArray(480)) }.code)
            assertEquals(8L, session.currentState.snapshot?.epoch)
            assertTrue(control.sent.none { it.data.u8(0) == Op.KEYS.id })
        }
    }

    @Test
    fun threeFailuresCloseEverythingAndClearPendingAndCancelledWork() = runTest {
        device { session, network ->
            network.blocked.add(Endpoint.B)
            network.sockets.getValue(Endpoint.B).close()
            session.state.first { it.b.connection == Connection.RETRYING }
            val pending = (1..31).map {
                async(start = CoroutineStart.UNDISPATCHED) {
                    assertFailsWith<BridgeException> { session.write(Port.B, byteArrayOf(1)) }.failure
                }
            }
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { session.lines(Port.B) }
            assertEquals(Failure.OVERFLOW, assertFailsWith<BridgeException> { session.lines(Port.B) }.failure)
            cancelled.cancel()
            advanceTimeBy(900)
            assertEquals(1, session.write(Port.A, byteArrayOf(0)))
            assertTrue(cancelled.isCancelled)
            assertTrue(pending.none { it.isCompleted })
            session.state.first { it.connection == Connection.FAILED && it.snapshot == null }
            assertEquals(4, network.attempts.count { it == Endpoint.B })
            assertTrue(network.sockets.values.all { it.closed })
            pending.forEach { assertEquals(Failure.DISCONNECTED, it.await()) }
            network.blocked.clear()
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(network.sockets.getValue(Endpoint.B).sent.isEmpty())
        }
    }

    @Test
    fun audioFailureDisconnectsAllFourEndpoints() = runTest {
        val initial = Network().apply { blocked.add(Endpoint.AUDIO) }
        val rejected = DeviceSession(initial, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        try {
            rejected.connect()
            val failed = rejected.state.first { it.connection == Connection.FAILED }
            assertEquals(Connection.FAILED, failed.audio.connection)
            assertNull(failed.snapshot)
            assertTrue(initial.sockets.values.all { it.closed })
        } finally {
            rejected.close()
            rejected.awaitClosed()
        }

        device { session, network ->
            network.blocked.add(Endpoint.AUDIO)
            network.sockets.getValue(Endpoint.AUDIO).close()
            session.state.first { it.connection == Connection.RETRYING && it.audio.connection == Connection.RETRYING }
            val failed = session.state.first { it.connection == Connection.FAILED && it.snapshot == null }
            assertEquals(Connection.FAILED, failed.audio.connection)
            assertEquals(4, network.attempts.count { it == Endpoint.AUDIO })
            assertTrue(network.sockets.values.all { it.closed })
        }
    }

    @Test
    fun noReplayOnTimeoutAndExplicitDisconnectCancelsRecovery() = runTest {
        device { session, network ->
            val a = network.sockets.getValue(Endpoint.A)
            a.noReply = true
            val error = assertFailsWith<BridgeException> { session.write(Port.A, byteArrayOf(2)) }
            assertEquals(Failure.TIMEOUT, error.failure)
            assertNull(error.confirmedBytes)
            session.state.first { it.connection == Connection.RETRYING }
            session.state.first { it.connection == Connection.CONNECTED }
            assertTrue(network.sockets.getValue(Endpoint.A).sent.isEmpty())
            network.sockets.getValue(Endpoint.CONTROL).close()
            session.state.first { it.control.connection == Connection.RETRYING }
            assertNull(session.currentState.outputs)
            assertEquals(9600, session.lines(Port.A).coding?.baud)
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<BridgeException> { session.refresh() }
            }
            session.disconnect()
            advanceTimeBy(3000)
            assertEquals(Failure.DISCONNECTED, pending.await().failure)
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(1, network.attempts.count { it == Endpoint.CONTROL })
        }
    }

    @Test
    fun losingAudioReleasesPttAndLosingControlLeavesTxOnSurvivor() = runTest {
        for (lost in listOf(Endpoint.AUDIO, Endpoint.CONTROL)) {
            device { session, network ->
                val control = network.sockets.getValue(Endpoint.CONTROL)
                val audio = network.sockets.getValue(Endpoint.AUDIO)
                val result = async {
                    assertFailsWith<BridgeException> { session.transmit(session.refresh(), ShortArray(48000)) }
                }
                session.state.first { it.transmitting }
                assertTrue(control.pressed)
                network.sockets.getValue(lost).close()
                runCurrent()
                result.await()
                if (lost == Endpoint.AUDIO) {
                    assertFalse(control.pressed)
                    assertEquals(0, session.currentState.outputs)
                } else {
                    assertEquals("direction rx", (audio.sent.last() as Frame.Text).readText())
                    assertNull(session.currentState.outputs)
                }
                session.state.first { it.connection == Connection.CONNECTED && it.audio.connection == Connection.CONNECTED }
                assertFalse(session.currentState.transmitting)
                assertFalse(network.sockets.getValue(Endpoint.CONTROL).pressed)
            }
        }
    }
}
