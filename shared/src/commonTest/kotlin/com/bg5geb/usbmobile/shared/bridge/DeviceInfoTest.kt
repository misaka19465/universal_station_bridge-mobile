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

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceInfoTest {
    private val other = testDeviceInfo.copy(apMac = "06:A0:05:00:1A:2B")
    private val json = """
        {"product":"USB", "ap_mac":"02:a0:05:00:1a:2b", "api_version":1,
         "ssid":"USB-001A2B", "chip":"esp32c3", "firmware_version":"dev",
         "config_version":3, "firmware_build":"1234abcd", "extra":{"ap_mac":"ignore"}}
    """.trimIndent()

    @Test
    fun parsesV1ByNameAndUsesAllSixBytes() {
        val info = decodeDeviceInfo(json.encodeToByteArray())
        assertEquals(testDeviceInfo, info)
        assertEquals("dev (1234abcd)", info.firmwareLabel)
        assertEquals("1234abcd", decodeDeviceInfo(json.replace("dev", "").encodeToByteArray()).firmwareLabel)
    }

    @Test
    fun malformedOrUnsupportedInfoCannotActAsLegacyFirmware() {
        val invalid = listOf(
            "{}", json.dropLast(1), json + " trailing", json + " ".repeat(MAX_DEVICE_INFO_BYTES),
            json.replace("02:a0:05:", ""), json.replace("02:a0", "01:a0"), json.replace("02:a0", "02:XX"),
            json.replace("USB-001A2B", "USB-AABBCC"), json.replace("\"USB\"", "\"other\""),
            json.replace(":1,", ":2,"), json.replace(":1,", ":true,"), json.replace(":1,", ":\"1\","),
            json.replace("1234abcd", "1234"), json.replace("\"ap_mac\"", "\"missing\""),
        )
        for (body in invalid) {
            val error = assertFailsWith<BridgeException>(body) { decodeDeviceInfo(body.encodeToByteArray()) }
            assertEquals(Failure.DEVICE_INFO_UNAVAILABLE, error.failure)
        }
    }

    @Test
    fun switchingBetweenInitialQueryAndSocketSetupClosesAllBeforeUse() = runTest {
        val network = Network()
        network.onQuery = {
            if (it == 1) assertTrue(network.attempts.isEmpty()) else network.info = other
        }
        val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
        try {
            session.connect()
            val failed = session.state.first { it.connection == Connection.FAILED }
            assertEquals(Failure.DEVICE_CHANGED, failed.failure)
            assertNull(failed.deviceInfo)
            assertNull(failed.snapshot)
            assertEquals(4, network.attempts.size)
            assertTrue(network.sockets.values.all { it.closed && it.sent.isEmpty() })
        } finally {
            session.close()
            session.awaitClosed()
        }
    }

    @Test
    fun everyEndpointChecksBeforeRetryAndRejectsIdenticalHotspotNames() = runTest {
        for (endpoint in Endpoint.entries) device { session, network ->
            assertEquals(testDeviceInfo, session.currentState.deviceInfo)
            network.info = other
            network.sockets.getValue(endpoint).close()
            val failed = session.state.first { it.connection == Connection.FAILED }
            assertEquals(Failure.DEVICE_CHANGED, failed.failure, endpoint.name)
            assertEquals(4, network.attempts.size)
            assertTrue(network.sockets.values.all { it.closed })
            assertNull(failed.snapshot)
            assertNull(failed.deviceInfo)
        }
    }

    @Test
    fun switchDuringSerialHandshakeNeverDrainsOldWrites() = runTest {
        device { session, network ->
            val old = network.sockets.getValue(Endpoint.A)
            old.close()
            session.state.first { it.a.connection == Connection.RETRYING }
            val write = async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<BridgeException> { session.write(Port.A, byteArrayOf(42)) }
            }
            network.onQuery = { if (network.sockets[Endpoint.A] !== old) network.info = other }
            val failed = session.state.first { it.connection == Connection.FAILED }
            assertEquals(Failure.DEVICE_CHANGED, failed.failure)
            assertEquals(Failure.DISCONNECTED, write.await().failure)
            val replaced = network.sockets.getValue(Endpoint.A)
            assertTrue(replaced !== old && replaced.closed && replaced.sent.isEmpty())
            session.connect()
            val manual = session.state.first { it.connection == Connection.CONNECTED }
            assertEquals(other, manual.deviceInfo)
            assertTrue(network.sockets.getValue(Endpoint.A).sent.isEmpty())
        }
    }

    @Test
    fun foregroundPinsOriginalMacEvenIfBackgroundTransitionWasConflated() = runTest {
        for (conflated in listOf(false, true)) device { session, network ->
            session.setForeground(false)
            if (!conflated) session.state.first { it.connection == Connection.CLOSED }
            network.info = other
            session.setForeground(true)
            val failed = session.state.first { it.connection == Connection.FAILED }
            assertEquals(Failure.DEVICE_CHANGED, failed.failure)
            assertEquals(4, network.attempts.size)
            session.connect()
            assertEquals(other, session.state.first { it.connection == Connection.CONNECTED }.deviceInfo)
            session.disconnect()
            session.state.first { it.connection == Connection.CLOSED }
            network.info = testDeviceInfo
            session.connect()
            assertEquals(testDeviceInfo, session.state.first { it.connection == Connection.CONNECTED }.deviceInfo)
        }
    }

    @Test
    fun unchangedMacAllowsNewFirmwareAndMissingIdentityStopsResume() = runTest {
        device { session, network ->
            session.setForeground(false)
            session.state.first { it.connection == Connection.CLOSED }
            network.info = testDeviceInfo.copy(firmwareVersion = "v2")
            session.setForeground(true)
            assertEquals(network.info, session.state.first { it.connection == Connection.CONNECTED }.deviceInfo)
            network.info = testDeviceInfo.copy(firmwareBuild = "5678efab")
            network.sockets.getValue(Endpoint.B).close()
            session.state.first { it.connection == Connection.RETRYING }
            assertEquals(network.info, session.state.first { it.connection == Connection.CONNECTED }.deviceInfo)
            network.info = null
            session.setForeground(false)
            session.setForeground(true)
            val failed = session.state.first { it.connection == Connection.FAILED }
            assertEquals(Failure.DEVICE_INFO_UNAVAILABLE, failed.failure)
            assertEquals(9, network.attempts.size)
        }
    }

    @Test
    fun legacyDeviceRequiresManualConnectionAfterLossOrBackground() = runTest {
        val network = Network().apply { info = null }
        val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
        try {
            session.connect()
            assertNull(session.state.first { it.connection == Connection.CONNECTED }.deviceInfo)
            session.setForeground(false)
            session.setForeground(true)
            runCurrent()
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(1, network.queries)
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            network.sockets.getValue(Endpoint.AUDIO).close()
            assertEquals(Failure.DEVICE_INFO_UNAVAILABLE, session.state.first { it.connection == Connection.FAILED }.failure)
            assertEquals(8, network.attempts.size)
            assertEquals(2, network.queries)
        } finally {
            session.close()
            session.awaitClosed()
        }
    }

    @Test
    fun timeoutAndCancellationNeverFallBackToUnverifiedSockets() = runTest {
        val network = Network().apply { onQuery = { awaitCancellation() } }
        val session = DeviceSession(network, StandardTestDispatcher(testScheduler))
        try {
            session.connect()
            assertEquals(Failure.TIMEOUT, session.state.first { it.connection == Connection.FAILED }.failure)
            session.connect()
            runCurrent()
            session.setForeground(false)
            session.setForeground(true)
            runCurrent()
            assertEquals(Connection.CLOSED, session.currentState.connection)
            assertEquals(2, network.queries)
            assertTrue(network.attempts.isEmpty())
        } finally {
            session.close()
            session.awaitClosed()
        }
    }
}
