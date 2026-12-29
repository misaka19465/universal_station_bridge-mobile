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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigDraftTest {
    private val base = DeviceSnapshot(
        Any(), 7, decodeStatus(statusBytes), decodeConfig(configBytes), decodeCatalog(catalogBytes).models,
    )

    @Test
    fun numericInputsUseProtocolUnitsAndRejectInvalidHidOrFractionalValues() {
        for (value in -900..240) assertEquals(value, ConfigNumber.GAIN.parse(ConfigNumber.GAIN.format(value)))
        assertEquals(-3, ConfigNumber.GAIN.parse("−0,3"))
        assertEquals(240, ConfigNumber.GAIN.parse("+24"))
        for (text in listOf("", ".", "1.01", "24.1", "-90.1", "1e0")) assertNull(ConfigNumber.GAIN.parse(text))
        assertEquals("000A", ConfigNumber.PID.format(10))
        assertEquals(0x10c4, ConfigNumber.VID.parse(" 0X10c4 "))
        assertEquals(0, ConfigNumber.PID.parse("0000"))
        assertNull(ConfigNumber.VID.parse("0"))
        assertNull(ConfigNumber.VID.parse("FFFF"))
        assertNull(ConfigNumber.PID.parse("10000"))
        assertNull(ConfigNumber.INTERFACE.parse("256"))
        assertNull(ConfigNumber.SECONDS.parse("0"))
        assertNull(ConfigNumber.SECONDS.parse("3601"))
        assertNull(ConfigNumber.WPM.parse("61"))
        assertNull(ConfigNumber.WPM.parse("4"))
        for (usage in 0..255) {
            val expected = usage == 0 || usage in 0x39..0x4a || usage == 0x4c || usage == 0x4d ||
                usage == 0x53 || usage == 0x65 || (usage in 0xe0..0xe7 && usage != 0xe1 && usage != 0xe5)
            assertEquals(expected, validUsage(usage))
            assertEquals(expected, KeyboardKey.fromUsage(usage) != null)
        }
        assertEquals(KeyboardKey.entries.size, KeyboardKey.entries.map { it.usage }.toSet().size)
        for (disallowed in listOf(0x04, 0x1d, 0x1e, 0x27, 0x28, 0x29, 0x2a, 0x2c, 0x38, 0x4b, 0x4e, 0x4f, 0x50, 0x51, 0x52, 0x59, 0xe1, 0xe5)) {
            assertEquals(ConfigProblem.INVALID, base.settings.withUsage(Contact.PTT, disallowed).problem)
            assertEquals(ConfigProblem.INVALID, base.settings.withUsage(Contact.CW, disallowed).problem)
        }
    }

    @Test
    fun muteAndPresetEditsAreIndependentAndDoNotChangeOtherGroups() {
        val draft = base.settings.withDb10(Preset.DIGITAL, true, -13).withMute(Preset.DIGITAL, true, true)
            .withDb10(Preset.VOICE, false, -900).withPreset(Preset.DIGITAL)
        assertEquals(-13, draft.config.gain.txDb10)
        assertTrue(draft.config.gain.txMuted)
        assertEquals(-900, draft.config.voice.rxDb10)
        assertFalse(draft.config.voice.rxMuted)
        assertEquals(base.config, draft.config.copy(voice = base.config.voice, digital = base.config.digital, preset = base.config.preset))
        assertNull(draft.problem)
        assertEquals(-13, draft.withMute(Preset.DIGITAL, true, false).config.digital.txDb10)
        assertFalse(draft.affectsComputer)
    }

    @Test
    fun assigningPortsPreservesMappingsButRejectsOverlapAndUnboundLines() {
        val draft = base.settings
        assertFalse(TargetKind.SLOT_UART in draft.targets)
        assertEquals(Mapping.entries, draft.mappings)
        val overlap = draft.withInterface(Port.A, 1)
        assertEquals(ConfigProblem.OVERLAP, overlap.withHub(Port.A, 1).problem)
        assertNull(overlap.withHub(Port.A, 1).withHub(Port.B, 2).problem)
        val rs232 = draft.withKind(Port.B, TargetKind.RS232)
        assertNull(rs232.problem)
        assertEquals(draft.config.ptt, rs232.config.ptt)
        assertEquals(Mapping.entries, rs232.mappings)
        val off = draft.withKind(Port.B, TargetKind.NONE)
        assertEquals(listOf(Mapping.OFF, Mapping.A_DTR, Mapping.A_RTS), off.mappings)
        assertTrue(off.affectsComputer)
        assertEquals(SerialTarget(TargetKind.NONE), off.config.b)
        assertEquals(ConfigProblem.LINE, off.problem)
        assertEquals(draft.config.b, off.withKind(Port.B, TargetKind.USB_CP2105).config.b)
        val acm = draft.withKind(Port.A, TargetKind.USB_ACM)
        assertEquals(ConfigProblem.TARGET, acm.problem)
        assertEquals(ConfigProblem.TARGET, acm.withVid(Port.A, 0x10c4).withPid(Port.A, 0xea70).problem)
        assertNull(acm.withVid(Port.A, 0x1234).withPid(Port.A, 0xfffe).withInterface(Port.A, 255).problem)
    }

    @Test
    fun rtsIsAvailableForEitherContactAndSourceOnHandshakePorts() {
        val model = requireNotNull(base.currentModel)
        val slot = model.copy(targetMask = model.targetMask or (1 shl TargetKind.SLOT_UART.ordinal), handshake = true)
        val drafts = listOf(
            base.settings,
            base.settings.withKind(Port.A, TargetKind.RS232),
            base.copy(models = listOf(slot)).settings.withKind(Port.A, TargetKind.SLOT_UART),
        )
        for (draft in drafts) {
            assertTrue(Mapping.A_RTS in draft.mappings)
            for (contact in Contact.entries) for (source in LineSource.entries) {
                val mapped = draft.withMapping(contact, source, Mapping.A_RTS)
                assertNull(mapped.problem)
                assertTrue(mapped.affectsComputer)
                assertEquals(ConfigProblem.LINE, mapped.withKind(Port.A, TargetKind.NONE).problem)
            }
        }
    }

    @Test
    fun keyLinesAreUniquePerSourceAndContactsDependOnPreset() {
        val draft = base.settings
        val duplicate = draft.withMapping(Contact.CW, LineSource.USB, Mapping.B_RTS)
        assertEquals(ConfigProblem.DUPLICATE_LINE, duplicate.problem)
        val distinct = duplicate.withMapping(Contact.PTT, LineSource.USB, Mapping.A_DTR)
        assertNull(distinct.problem)
        assertTrue(distinct.affectsComputer)
        assertEquals(ConfigProblem.DUPLICATE_KEY, distinct.withUsage(Contact.PTT, 0x3b).problem)
        assertNull(distinct.withUsage(Contact.PTT, 0).withUsage(Contact.CW, 0).problem)
        assertEquals(ConfigProblem.INVALID, distinct.withLimit(Contact.CW, 0).problem)
        val noCw = base.copy(models = listOf(requireNotNull(base.currentModel).copy(contacts = PTT))).settings
        assertFalse(noCw.supports(Contact.CW))
        assertEquals(ConfigProblem.INVALID, noCw.problem)
        assertFalse(Contact.CW.closed(base.status))
        assertTrue(Contact.PTT.ready(base.status))
        assertTrue(Contact.CW.timedOut(base.status.copy(timedOut = CW)))
    }

    @Test
    fun serialChangesMergeFieldsWithinTheSameTargetType() {
        val acm = base.settings.withKind(Port.A, TargetKind.USB_ACM).withVid(Port.A, 0x1234)
        val original = base.copy(config = acm.config)
        val phone = original.settings.withHub(Port.A, 2).withPid(Port.A, 0x4321)
        val device = original.settings.withHub(Port.A, 1).withVid(Port.A, 0x6789).withInterface(Port.A, 7)
        val merged = phone.merged(base.copy(epoch = 9, config = device.config))
        assertEquals(SerialTarget(TargetKind.USB_ACM, 2, 7, 0x6789, 0x4321), merged.config.a)
        assertNull(merged.problem)
        assertEquals(phone.config.a, phone.merged(base).config.a)
    }

    @Test
    fun modelAndSlotChangesPreventCarryingEditsAcrossPresets() {
        val edited = base.settings.withSpeed(15)
        val connected = SessionState(
            connection = Connection.CONNECTED, control = EndpointState(Connection.CONNECTED), draft = edited,
        )
        for ((slot, model) in listOf(7 to 2, 1 to 4)) {
            val state = connected.copy(snapshot = base.copy(
                status = base.status.copy(slot = slot, model = model),
                config = base.config.copy(slot = slot, model = model),
            ))
            assertFalse(state.canEdit || state.canApply)
            assertEquals(state.snapshot?.config, state.syncEdits().settings?.config)
            assertEquals(edited, state.syncEdits().draft)
        }
    }
}
