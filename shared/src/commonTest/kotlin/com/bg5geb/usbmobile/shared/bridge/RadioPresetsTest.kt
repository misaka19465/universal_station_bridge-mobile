package com.bg5geb.usbmobile.shared.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioPresetsTest {
    private val models = decodeCatalog(catalogBytes).models

    private fun unselected(slot: Int, flags: Int = 1, choices: List<RadioModel> = models): DeviceSnapshot {
        val status = decodeStatus(statusBytes).copy(slot = slot, model = 0, flags = flags)
        val config = decodeConfig(configBytes).copy(slot = slot, model = 0)
        return DeviceSnapshot(Any(), 7, status, config, choices)
    }

    @Test
    fun stableBoardsRequireManualSelectionFromTheReturnedDirectory() {
        val boards = listOf(Daughterboard.YAESU, Daughterboard.ICOM, Daughterboard.KENWOOD, Daughterboard.XIEGU)
        boards.forEachIndexed { index, board ->
            val snapshot = unselected(index + 1, choices = listOf(models.first().copy(id = 23)))
            assertEquals(board, snapshot.status.board)
            assertEquals(PresetState.REQUIRED, snapshot.presetState)
            assertTrue(snapshot.presetState.selectable)
            assertNull(snapshot.currentModel)
            assertEquals(RadioName.UNKNOWN, snapshot.models.single().radioName)
        }
        val empty = unselected(7)
        assertEquals(Daughterboard.EMPTY, empty.status.board)
        assertEquals(PresetState.OPTIONAL, empty.presetState)
        assertTrue(empty.presetState.selectable)
        assertEquals(listOf(1, 2, 3, 4), empty.models.map { it.id })
    }

    @Test
    fun unstableInvalidAndFaultedBoardsDoNotOfferPresets() {
        for (slot in listOf(0, 5, 6)) {
            val snapshot = unselected(slot)
            assertEquals(Daughterboard.INVALID, snapshot.status.board)
            assertEquals(PresetState.INVALID, snapshot.presetState)
            assertFalse(snapshot.presetState.selectable)
        }
        assertEquals(PresetState.UNSTABLE, unselected(8).presetState)
        assertEquals(PresetState.FAULT, unselected(3, flags = 0x41).presetState)
        assertEquals(PresetState.UNAVAILABLE, unselected(7, choices = emptyList()).presetState)
        for (snapshot in listOf(unselected(8), unselected(3, 0x41), unselected(7, choices = emptyList()))) {
            assertFalse(SessionState(connection = Connection.CONNECTED, snapshot = snapshot).canChooseModel)
        }
    }

    @Test
    fun namesFollowFirmwareIdsIncludingSharedWiringAndBothTs50sVariants() {
        fun name(id: Int) = models.first().copy(id = id).radioName
        assertEquals(RadioName.AUX, name(1))
        assertEquals("FT-817ND / FT-818", name(5).designation)
        assertEquals("FT-857D / FT-897D", name(6).designation)
        assertEquals("IC-7000", name(11).designation)
        assertEquals(RadioName.DIRECT, name(12))
        assertEquals(RadioName.ADAPTER, name(13))
        assertEquals("G1M", name(19).designation)
        assertEquals(RadioName.UNKNOWN, name(31))
    }
}
