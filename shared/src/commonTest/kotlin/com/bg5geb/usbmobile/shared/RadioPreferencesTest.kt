package com.bg5geb.usbmobile.shared

import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Direction
import com.bg5geb.usbmobile.shared.bridge.EndpointState
import com.bg5geb.usbmobile.shared.bridge.Reception
import com.bg5geb.usbmobile.shared.bridge.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioPreferencesTest {
    @Test
    fun widthAcceptsWholeHertzWithinDisplayRange() {
        assertEquals(3500, SpectrumWidth.defaultHz)
        for (width in listOf(2500, 3123, 5000)) {
            assertEquals(width, SpectrumWidth.parseHz(" $width "))
        }
        for (input in listOf("", "2499", "5001", "-5", "3.5", "3500 Hz", "999999999999")) {
            assertNull(SpectrumWidth.parseHz(input))
        }
    }

    @Test
    fun onlyAnActiveRxStreamCanKeepTheDisplayAwake() {
        val stream = SessionState(
            connection = Connection.CONNECTED,
            audio = EndpointState(Connection.CONNECTED),
            direction = Direction.RX,
            reception = Reception.RECEIVING,
        )
        assertFalse(SessionState().receivingAudio)
        assertFalse(stream.copy(direction = Direction.TX).receivingAudio)
        assertFalse(stream.copy(direction = Direction.OFF).receivingAudio)
        assertFalse(stream.copy(audio = EndpointState(Connection.RETRYING)).receivingAudio)
        assertFalse(stream.copy(reception = Reception.WAITING).receivingAudio)
        assertFalse(stream.copy(reception = Reception.IDLE).receivingAudio)
        assertTrue(stream.receivingAudio)
        assertTrue(stream.copy(reception = Reception.MUTED).receivingAudio)
        assertTrue(stream.copy(reception = Reception.SILENT).receivingAudio)
    }
}
