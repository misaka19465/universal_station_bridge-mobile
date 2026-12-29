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

import com.bg5geb.usbmobile.shared.bridge.Adc
import com.bg5geb.usbmobile.shared.bridge.Dac
import com.bg5geb.usbmobile.shared.bridge.DeviceConfig
import com.bg5geb.usbmobile.shared.bridge.DeviceSnapshot
import com.bg5geb.usbmobile.shared.bridge.DeviceStatus
import com.bg5geb.usbmobile.shared.bridge.Gain
import com.bg5geb.usbmobile.shared.bridge.KeyBinding
import com.bg5geb.usbmobile.shared.bridge.KeyMode
import com.bg5geb.usbmobile.shared.bridge.LineCoding
import com.bg5geb.usbmobile.shared.bridge.Mapping
import com.bg5geb.usbmobile.shared.bridge.Meters
import com.bg5geb.usbmobile.shared.bridge.Port
import com.bg5geb.usbmobile.shared.bridge.PortStatus
import com.bg5geb.usbmobile.shared.bridge.Preset
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.bridge.ResultCode
import com.bg5geb.usbmobile.shared.bridge.Rs232
import com.bg5geb.usbmobile.shared.bridge.SerialTarget
import com.bg5geb.usbmobile.shared.bridge.TargetKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioProfilesTest {
    private fun snapshotFor(
        radioName: RadioName,
        defaultA: TargetKind,
        defaultB: TargetKind = TargetKind.NONE,
        rs232: Rs232 = Rs232.GENERAL,
        stopMask: Int = 0,
        baudRates: List<Int> = emptyList(),
        portA: PortStatus,
        portB: PortStatus = PortStatus(SerialTarget(TargetKind.NONE), false, 0L, 0, ResultCode.OK),
    ): DeviceSnapshot {
        val model = RadioModel(
            id = radioName.ordinal,
            targetMask = 0x1F,
            defaultA = defaultA,
            defaultB = defaultB,
            dac = Dac.DATA,
            contacts = 3,
            rs232 = rs232,
            stopMask = stopMask,
            handshake = false,
            baudRates = baudRates,
        )
        val status = DeviceStatus(
            slot = 7,
            model = model.id,
            flags = 2,
            modelMask = 1L shl model.id,
            readyKeys = 3,
            outputs = 0,
            timedOut = 0,
            a = portA,
            b = portB,
            meters = Meters(Adc.NORMAL, null, null, 0L, 0L),
            storageCode = 0L,
        )
        val config = DeviceConfig(
            slot = 7,
            model = model.id,
            a = portA.target,
            b = portB.target,
            ptt = KeyBinding(Mapping.OFF, Mapping.OFF, 0, 180),
            cw = KeyBinding(Mapping.OFF, Mapping.OFF, 0, 30),
            keyMode = KeyMode.STRAIGHT,
            wpm = 20,
            swap = false,
            preset = Preset.DIGITAL,
            adc = Adc.NORMAL,
            voice = Gain(0, 0, false, false),
            digital = Gain(0, 0, false, false),
        )
        return DeviceSnapshot(Any(), 1L, status, config, listOf(model))
    }

    @Test
    fun everyRadioNameHasDefinedProfileAndExpectedProtocols() {
        for (name in RadioName.entries) {
            val profile = RadioRigProfiles.forName(name)
            assertEquals(name, profile.radioName)
            if (name == RadioName.UNKNOWN || name == RadioName.AUX) {
                assertFalse(profile.supportsFrequencyControl)
                assertNull(profile.defaultCoding)
            } else {
                assertTrue(profile.supportsFrequencyControl, "$name should support frequency control")
                assertTrue(profile.defaultCoding != null, "$name should define defaultCoding")
                assertTrue(profile.availableBaudRates.isNotEmpty(), "$name should define baud rates")
            }
        }

        // 核对各 Icom / Xiegu 默认 CI-V 地址与 BCD 长度。
        assertEquals(0x3E, RadioRigProfiles.forName(RadioName.IC707).defaultCivAddress)
        assertEquals(0x28, RadioRigProfiles.forName(RadioName.IC725).defaultCivAddress)
        assertEquals(0x5E, RadioRigProfiles.forName(RadioName.IC718).defaultCivAddress)
        assertEquals(0x04, RadioRigProfiles.forName(RadioName.IC735).defaultCivAddress)
        assertEquals(4, RadioRigProfiles.forName(RadioName.IC735).civBcdBytes)
        assertEquals(0x70, RadioRigProfiles.forName(RadioName.IC7000).defaultCivAddress)
        assertEquals(5, RadioRigProfiles.forName(RadioName.IC7000).civBcdBytes)
        assertEquals(0x70, RadioRigProfiles.forName(RadioName.G90S).defaultCivAddress)
        assertEquals(listOf(0x70, 0x88, 0xA4), RadioRigProfiles.forName(RadioName.G90S).suggestedCivAddresses)
        assertEquals(0x70, RadioRigProfiles.forName(RadioName.G106C).defaultCivAddress)
        assertEquals(0x70, RadioRigProfiles.forName(RadioName.X5105).defaultCivAddress)
        assertEquals(0x70, RadioRigProfiles.forName(RadioName.G1M).defaultCivAddress)
        assertFalse(RadioRigProfiles.forName(RadioName.FT891).supportsCivAddress)
        assertTrue(RadioRigProfiles.forName(RadioName.IC7000).supportsCivAddress)
        assertEquals(listOf(0x70), RadioRigProfiles.forName(RadioName.IC7000).suggestedCivAddresses)
        assertTrue(RadioRigProfiles.forName(RadioName.FT891).suggestedCivAddresses.isEmpty())
    }

    @Test
    fun civAddressHelperValidatesParsesAndFormatsForUiSettings() {
        assertTrue(CivAddress.isValid(0x01))
        assertTrue(CivAddress.isValid(0x70))
        assertTrue(CivAddress.isValid(0xDF))
        assertFalse(CivAddress.isValid(0x00))
        assertFalse(CivAddress.isValid(0xE0))
        assertFalse(CivAddress.isValid(0xFA))
        assertFalse(CivAddress.isValid(0xFE))
        assertFalse(CivAddress.isValid(0xFF))

        assertEquals(0x04, CivAddress.parseHex("4"))
        assertEquals(0x04, CivAddress.parseHex("04"))
        assertEquals(0x70, CivAddress.parseHex("70"))
        assertEquals(0x70, CivAddress.parseHex(" 0x70 "))
        assertEquals(0xA4, CivAddress.parseHex("a4h"))
        assertEquals(0xDF, CivAddress.parseHex("DFH"))
        assertNull(CivAddress.parseHex(""))
        assertNull(CivAddress.parseHex("00"))
        assertNull(CivAddress.parseHex("E0"))
        assertNull(CivAddress.parseHex("FE"))
        assertNull(CivAddress.parseHex("0x70h"))
        assertNull(CivAddress.parseHex("100"))
        assertNull(CivAddress.parseHex("ZZ"))

        assertEquals("04", CivAddress.formatHex(0x04))
        assertEquals("70", CivAddress.formatHex(0x70))
        assertEquals("0xA4", CivAddress.formatPrefixedHex(0xA4))

        assertFailsWith<IllegalArgumentException> { RigControlConfig(civAddressOverride = 0x00) }
        assertFailsWith<IllegalArgumentException> { RigControlConfig(civAddressOverride = 0xE0) }
        assertFailsWith<IllegalArgumentException> { RigControlConfig(civAddressOverride = 0xFE) }
    }

    @Test
    fun portResolutionHandlesAuxFt891DualPortsAndRebindingToPortB() {
        val rs232Ready = PortStatus(SerialTarget(TargetKind.RS232), true, 0L, 6, ResultCode.OK)
        val nonePort = PortStatus(SerialTarget(TargetKind.NONE), false, 0L, 0, ResultCode.OK)
        val cpEnhancedReady = PortStatus(
            SerialTarget(TargetKind.USB_CP2105, 0, 0, 0x10C4, 0xEA70), true, 0L, 7, ResultCode.OK,
        )
        val cpEnhancedNotReady = cpEnhancedReady.copy(ready = false)
        val cpStandardReady = PortStatus(
            SerialTarget(TargetKind.USB_CP2105, 0, 1, 0x10C4, 0xEA70), true, 0L, 3, ResultCode.OK,
        )

        // AUX 即使绑了 RS-232 也不启用串口频率控制。
        val auxSnap = snapshotFor(RadioName.AUX, TargetKind.NONE, portA = rs232Ready)
        assertNull(RadioRigProfiles.resolveControlPort(auxSnap))

        // FT-891 默认 A=Enhanced, B=Standard -> 选 Port.A。
        val ft891Normal = snapshotFor(
            RadioName.FT891, TargetKind.USB_CP2105, TargetKind.USB_CP2105,
            portA = cpEnhancedReady, portB = cpStandardReady,
        )
        assertEquals(Port.A, RadioRigProfiles.resolveControlPort(ft891Normal))

        // FT-891 对调 A/B（A=Standard, B=Enhanced）-> 选 Port.B。
        val ft891Swapped = snapshotFor(
            RadioName.FT891, TargetKind.USB_CP2105, TargetKind.USB_CP2105,
            portA = cpStandardReady, portB = cpEnhancedReady,
        )
        assertEquals(Port.B, RadioRigProfiles.resolveControlPort(ft891Swapped))

        // FT-891 Enhanced 暂未就绪时，仍锁定 Enhanced 口，不误把 CAT 发给 Standard 副口。
        val ft891EnhancedOffline = snapshotFor(
            RadioName.FT891, TargetKind.USB_CP2105, TargetKind.USB_CP2105,
            portA = cpEnhancedNotReady, portB = cpStandardReady,
        )
        assertEquals(Port.A, RadioRigProfiles.resolveControlPort(ft891EnhancedOffline))

        // FT-450D 改绑到 Port.B -> 自动跟随到 Port.B。
        val ft450Rebound = snapshotFor(
            RadioName.FT450D, TargetKind.RS232, rs232 = Rs232.FT450D,
            portA = nonePort, portB = rs232Ready,
        )
        assertEquals(Port.B, RadioRigProfiles.resolveControlPort(ft450Rebound))

        // IC-718 改绑到隔离 USB CDC ACM -> 回退选择可用串口。
        val acmReady = PortStatus(
            SerialTarget(TargetKind.USB_ACM, 1, 0, 0x0483, 0x5740), true, 0L, 3, ResultCode.OK,
        )
        val ic718Custom = snapshotFor(
            RadioName.IC718, TargetKind.SLOT_UART,
            portA = nonePort, portB = acmReady,
        )
        assertEquals(Port.B, RadioRigProfiles.resolveControlPort(ic718Custom))
    }

    @Test
    fun ts480SatDesiredCodingAdjustsStopBitsForBaudRatePerFirmwareSpec() {
        val rs232Ready = PortStatus(SerialTarget(TargetKind.RS232), true, 0L, 6, ResultCode.OK)
        val ts480Snap = snapshotFor(
            RadioName.TS480SAT, TargetKind.RS232, rs232 = Rs232.TS480SAT, portA = rs232Ready,
        )
        val profile = RadioRigProfiles.forName(RadioName.TS480SAT)

        assertEquals(
            LineCoding(4800, 8, 0, 2),
            RadioRigProfiles.resolveDesiredCoding(ts480Snap, Port.A, profile),
        )
        assertEquals(
            LineCoding(57600, 8, 0, 1),
            RadioRigProfiles.resolveDesiredCoding(ts480Snap, Port.A, profile, baudRateOverride = 57600),
        )
        assertEquals(
            LineCoding(115200, 8, 0, 1),
            RadioRigProfiles.resolveDesiredCoding(ts480Snap, Port.A, profile, baudRateOverride = 115200),
        )
    }
}
